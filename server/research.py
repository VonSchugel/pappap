"""Read-only literature and dataset discovery. No journal or report store access."""
import hashlib
import json
import re
import socket
import time
from collections import OrderedDict
from concurrent.futures import ThreadPoolExecutor, wait
from datetime import datetime, timezone
from html import unescape
from threading import BoundedSemaphore, Lock
from unicodedata import normalize
from urllib.error import HTTPError, URLError
from urllib.parse import quote, urlencode
from urllib.request import HTTPRedirectHandler, Request, build_opener

CROSSREF = "Crossref"
DATACITE = "DataCite"
SOURCES = {CROSSREF: "https://api.crossref.org/works", DATACITE: "https://api.datacite.org/dois"}
MAX_BYTES = 2_000_000


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        return None


def dataset_query(query):
    # DataCite treats bare terms as optional. Short topics should match together
    # in a title or creator name. Leave longer passages open to partial matches.
    words = re.findall(r"\w+", normalize("NFC", query))
    terms = [w for w in words if w.casefold() not in
             {"dataset", "datasets", "données", "بيانات", "البيانات", "de", "des", "for", "of"}]
    if terms and terms[-1].casefold() == "data":
        terms.pop()
    if not terms:
        terms = words
    # Only insert our own operators. User-provided tokens are always quoted.
    joiner = " AND " if len(terms) <= 4 else " "
    expression = joiner.join('"' + word + '"' for word in terms)
    return f"(titles.title:({expression}) OR creators.name:({expression}))"


def download(source, query):
    if source == CROSSREF:
        params = {"query.bibliographic": query, "rows": 12,
                  "select": "DOI,title,published,author,type,publisher"}
    else:
        params = {"query": dataset_query(query),
                  "fields[dois]": "doi,titles,creators,publicationYear,publisher,types",
                  "page[size]": 12, "resource-type-id": "Dataset"}
    request = Request(SOURCES[source] + "?" + urlencode(params),
                      headers={"User-Agent": "Marqicci/0.5 (https://github.com/VonSchugel/pappap)",
                               "Accept": "application/json"})
    with build_opener(NoRedirect()).open(request, timeout=8) as response:
        raw = response.read(MAX_BYTES + 1)
    if len(raw) > MAX_BYTES:
        raise ValueError("Oversize metadata response")
    return json.loads(raw)


def plain(value, limit=240):
    if not isinstance(value, str):
        return ""
    value = re.sub(r"<[^>]*>", " ", unescape(value[:2000]))
    return " ".join(value.split())[:limit]


def records(source, payload):
    items = payload["message"]["items"] if source == CROSSREF else payload["data"]
    if not isinstance(items, list):
        raise ValueError("Invalid registry response")
    results = []
    for row in items[:12]:
        try:
            if source == CROSSREF:
                title = plain(row["title"][0]) if isinstance(row["title"], list) else ""
                doi = row["DOI"]
                dates = (row.get("published") or {}).get("date-parts") or [[]]
                year = dates[0][0] if dates[0] else None
                authors = row.get("author") or []
                creator = plain(authors[0].get("family") or authors[0].get("name"), 90) if authors else ""
                kind = plain(row.get("type"), 40).replace("-", " ") or "work"
                publisher = plain(row.get("publisher"), 90)
            else:
                data = row["attributes"]
                if data["types"]["resourceTypeGeneral"] != "Dataset":
                    continue
                title = plain(data["titles"][0]["title"])
                doi = data.get("doi") or row["id"]
                year = data.get("publicationYear")
                authors = data.get("creators") or []
                creator = plain(authors[0].get("name"), 90) if authors else ""
                kind = "dataset"
                publisher = plain(data.get("publisher"), 90)
            if not title or not isinstance(doi, str) or not re.fullmatch(r"10\.\d{4,9}/[^\s\x00-\x1f]{1,220}", doi):
                continue
            by = creator + (" et al." if creator and len(authors) > 1 else "")
            results.append({"title": title, "source": source, "kind": kind,
                            "year": str(year) if re.fullmatch(r"[1-9]\d{3}", str(year)) else "",
                            "by": by or publisher, "doi": doi,
                            "url": "https://doi.org/" + quote(doi, safe="/")})
        except (KeyError, TypeError, ValueError, IndexError, AttributeError):
            continue
    if items and not results:
        raise ValueError("No usable records in a nonempty response")
    return results


def plan(query, mode):
    dataset = re.search(r"\b(data|datasets?|measurements?|données|mesures|(?:ال)?(?:بيانات|قياسات))\b",
                        normalize("NFC", query), re.I)
    if mode == "both":
        return [CROSSREF, DATACITE]
    return [DATACITE if mode == "datasets" or (mode == "auto" and dataset) else CROSSREF]


def rank(query, batches, limit):
    # Reward matches on displayed metadata, then alternate registries at equal rank.
    terms = set(re.findall(r"\w+", query.casefold()))
    candidates = []
    for batch in batches:
        for position, item in enumerate(batch["items"]):
            tokens = set(re.findall(r"\w+", (item["title"] + " " + item["by"]).casefold()))
            candidates.append((-len(terms & tokens), position, item))
    # Keep versions with different DOIs, but surface distinct titles first at
    # the same score so a family of releases cannot fill the first page.
    unique, titles = {}, set()
    for score, _, item in sorted(candidates, key=lambda x: x[:2]):
        doi, title = item["doi"].casefold(), item["title"].casefold()
        if doi not in unique:
            unique[doi] = score, title in titles, item
            titles.add(title)
    return [item for _, _, item in sorted(unique.values(), key=lambda x: x[:2])[:limit]]


class Research:
    def __init__(self, read=download, clock=time.monotonic, budget=12):
        self.read, self.clock, self.budget = read, clock, budget
        self.pool = ThreadPoolExecutor(max_workers=len(SOURCES), thread_name_prefix="registry")
        self.slots = {source: BoundedSemaphore(1) for source in SOURCES}
        self.lock = Lock()
        self.cache = OrderedDict()
        self.retry = {}

    def _lookup(self, source, query, key):
        try:
            items = records(source, self.read(source, query))
            stamp = datetime.now(timezone.utc).isoformat(timespec="seconds")
            with self.lock:
                self.cache[key] = self.clock(), items, stamp
                self.cache.move_to_end(key)
                while len(self.cache) > 64:
                    self.cache.popitem(last=False)
            return self._batch(source, "live", items, stamp)
        except HTTPError as exc:
            if exc.code == 429:
                seconds = (exc.headers or {}).get("Retry-After", "")
                delay = int(seconds) if re.fullmatch(r"\d{1,5}", seconds) else 60
                with self.lock:
                    self.retry[source] = self.clock() + max(1, min(delay, 3600))
                return self._failure(source, key, "rate limited")
            return self._failure(source, key, "unavailable")
        except (TimeoutError, socket.timeout):
            return self._failure(source, key, "timeout")
        except URLError as exc:
            status = "timeout" if isinstance(exc.reason, (TimeoutError, socket.timeout)) else "unavailable"
            return self._failure(source, key, status)
        except (OSError, ValueError, KeyError, TypeError, UnicodeError):
            return self._failure(source, key, "unavailable")
        finally:
            self.slots[source].release()

    @staticmethod
    def _batch(source, status, items=(), stamp=""):
        return {"source": source, "status": status, "count": len(items), "retrieved": stamp, "items": items}

    def _cached(self, key, ttl):
        with self.lock:
            entry = self.cache.get(key)
            if entry and self.clock() - entry[0] < ttl:
                self.cache.move_to_end(key)
                return entry[1:]

    def _failure(self, source, key, status):
        old = self._cached(key, 21600)
        if old and old[0]:
            return self._batch(source, "stale", *old)
        return self._batch(source, status)

    def _run(self, sources, query, deadline):
        pending, batches = {}, {}
        for source in sources:
            key = source, hashlib.sha256(query.encode("utf-8")).digest()
            cached = self._cached(key, 900)
            with self.lock:
                blocked = self.retry.get(source, 0) > self.clock()
            if cached:
                batches[source] = self._batch(source, "cached", *cached)
            elif blocked:
                batches[source] = self._failure(source, key, "rate limited")
            elif not self.slots[source].acquire(blocking=False):
                batches[source] = self._failure(source, key, "busy")
            else:
                pending[self.pool.submit(self._lookup, source, query, key)] = (source, key)
        done, late = wait(pending, timeout=max(0, deadline - self.clock()))
        for job in done:
            source, key = pending[job]
            try:
                batches[source] = job.result()
            except Exception:
                # A malformed upstream response must not expose the query in an error.
                batches[source] = self._failure(source, key, "unavailable")
        for job in late:
            source, key = pending[job]
            batches[source] = self._failure(source, key, "timeout")
        return [batches[source] for source in sources]

    def search(self, query, mode="auto", limit=6):
        query = normalize("NFC", " ".join(query.split()))
        deadline = self.clock() + self.budget
        sources = plan(query, mode)
        batches = self._run(sources, query, deadline)
        fallback = mode == "auto" and not batches[0]["count"] and self.clock() < deadline
        if fallback:
            batches += self._run([s for s in SOURCES if s not in sources], query, deadline)
        results = rank(query, batches, limit)
        steps = [{k: v for k, v in batch.items() if k != "items"} for batch in batches]
        degraded = any(step["status"] not in ("live", "cached") for step in steps)
        return {"steps": steps, "fallback": fallback, "degraded": degraded, "results": results}
