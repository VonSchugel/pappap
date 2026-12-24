import importlib.util
import os
import tempfile
import unittest
from pathlib import Path
from threading import Event
from unittest.mock import patch
from urllib.error import HTTPError
from urllib.parse import parse_qs, urlsplit

import research as r


def works(*rows):
    return {"message": {"items": list(rows)}}


def work(doi="10.1234/Foo", title="Control loops"):
    return {"DOI": doi, "title": [title], "author": [{"family": "Lee"}],
            "type": "journal-article", "published": {"date-parts": [[2025, 11]]}}


def datasets(doi="10.5555/measurements"):
    return {"data": [{"id": doi, "attributes": {"types": {"resourceTypeGeneral": "Dataset"},
            "titles": [{"title": "Motor measurements"}], "creators": [{"name": "K. Ali"}],
            "publicationYear": 2024}}]}


class DiscoveryTests(unittest.TestCase):
    def agent(self, fn, **kwargs):
        agent = r.Research(fn, **kwargs)
        self.addCleanup(agent.pool.shutdown)
        return agent

    def test_query_routing_and_recovery(self):
        calls = []
        def read(source, query):
            calls.append((source, query))
            return {"data": []} if source == r.DATACITE else works(work())
        result = self.agent(read).search("  motor   measurements ")
        self.assertEqual(calls, [(r.DATACITE, "motor measurements"), (r.CROSSREF, "motor measurements")])
        self.assertTrue(result["fallback"])
        self.assertFalse(result["degraded"])
        self.assertEqual(result["results"][0]["year"], "2025")
        self.assertEqual(r.plan("بيانات المحرك", "auto"), [r.DATACITE])

    def test_explicit_source_never_falls_back_even_on_failure(self):
        result = self.agent(lambda *_: {"data": 1}).search("test", "datasets")
        self.assertEqual([s["source"] for s in result["steps"]], [r.DATACITE])
        self.assertEqual(result["steps"][0]["status"], "unavailable")
        self.assertFalse(result["fallback"])

    def test_multilingual_dataset_intent_preserves_explicit_modes(self):
        for query in ("temperature data", "mesures de température", "donne\u0301es météo",
                      "البيانات المناخية", "القياسات الحرارية"):
            with self.subTest(query=query):
                self.assertEqual(r.plan(query, "auto"), [r.DATACITE])
                self.assertEqual(r.plan(query, "works"), [r.CROSSREF])
                self.assertEqual(r.plan(query, "both"), [r.CROSSREF, r.DATACITE])
        self.assertEqual(r.plan("metadata systems", "auto"), [r.CROSSREF])
        self.assertEqual(r.plan("metadata systems", "datasets"), [r.DATACITE])

    def test_combines_ranks_deduplicates_and_limits(self):
        def read(source, query):
            return (works(work(), work("10.1234/bar", "Measurements"), work("10.1234/baz"))
                    if source == r.CROSSREF else datasets("10.1234/foo"))
        agent = self.agent(read)
        result = agent.search("motor measurements", "both")
        self.assertEqual([it["doi"] for it in result["results"]], ["10.1234/foo", "10.1234/bar", "10.1234/baz"])
        self.assertEqual(len(agent.search("motor measurements", "both", 1)["results"]), 1)
        self.assertEqual(result["results"][0]["source"], "DataCite")

    def test_dataset_search_uses_topic_terms_and_keeps_operator_text_literal(self):
        for query in ["solar energy", "solar energy data", "dataset solar energy"]:
            self.assertEqual(r.dataset_query(query),
                             '(titles.title:("solar" AND "energy") OR creators.name:("solar" AND "energy"))')
        self.assertIn('titles.title:("مناخ")', r.dataset_query("بيانات مناخ"))
        self.assertIn('titles.title:("météo")', r.dataset_query("données de météo"))
        self.assertIn('titles.title:("data")', r.dataset_query("data"))
        self.assertIn('"OR"', r.dataset_query('sun OR +wind*'))
        self.assertNotIn('*', r.dataset_query('sun OR +wind*'))
        # A longer passage is too restrictive for an all-words title lookup.
        self.assertNotIn(" AND ", r.dataset_query("Does temperature change the lifetime of a battery?"))

    def test_equal_score_prefers_a_different_title_but_retains_distinct_dois(self):
        rows = r.records(r.CROSSREF, works(work("10.1234/v1", "Motor study"),
                                           work("10.1234/v2", "MOTOR STUDY"),
                                           work("10.1234/x", "Motor controller")))
        results = r.rank("motor", [{"items": rows}], 3)
        self.assertEqual([row["doi"] for row in results], ["10.1234/v1", "10.1234/x", "10.1234/v2"])

    def test_socket_timeout_is_distinct_from_no_results_and_other_failures(self):
        def slow(*_):
            raise TimeoutError("private query")
        report = self.agent(slow).search("private query", "works")
        self.assertEqual(report["steps"][0]["status"], "timeout")
        self.assertTrue(report["degraded"])
        self.assertNotIn("private query", repr(report))

    def test_missing_fields_and_unsafe_links(self):
        items = works(None, {}, {"title": "wrong"}, work("https://example.org"), work("10.123/test"),
                      work("10.1234/path?one#part", "<i>Wind</i> &amp; rain"))
        result = r.records(r.CROSSREF, items)
        self.assertEqual(len(result), 1)
        self.assertEqual(result[0]["url"], "https://doi.org/10.1234/path%3Fone%23part")
        self.assertEqual(result[0]["title"], "Wind & rain")

    def test_cache_is_bounded_by_time_and_query(self):
        now = [1]
        def read(source, query):
            if now[0] > 1:
                raise TimeoutError(query)
            return works(work())
        agent = self.agent(read, clock=lambda: now[0])
        def step(query="private topic"):
            return agent.search(query, "works")["steps"][0]
        first = step()
        self.assertEqual(first["status"], "live")
        self.assertNotIn("private topic", repr(agent.cache))
        self.assertEqual(step()["status"], "cached")
        now[0] += 901
        self.assertEqual(step("other")["status"], "timeout")
        self.assertEqual(step()["status"], "stale")
        self.assertEqual(step()["retrieved"], first["retrieved"])
        now[0] += 21600
        self.assertEqual(step()["count"], 0)

    def test_busy_and_timeout_release_after_slow_registry_finishes(self):
        release = Event()
        def read(*args):
            release.wait(3)
            return works(work())
        agent = self.agent(read, budget=.03)
        try:
            self.assertEqual(agent.search("a topic", "works")["steps"][0]["status"], "timeout")
            self.assertEqual(agent.search("other topic", "works")["steps"][0]["status"], "busy")
        finally:
            release.set()

    def test_rate_limit_is_per_registry_and_redacted(self):
        calls = []
        def read(source, query):
            calls.append(source)
            if source == r.CROSSREF:
                raise HTTPError("https://example.org/", 429, query, {"Retry-After": "120"}, None)
            return datasets()
        agent = self.agent(read)
        for query in ["sensitive", "unrelated"]:
            result = agent.search(query, "both")
            self.assertTrue(result["degraded"])
            self.assertNotIn(query, repr(result))
            self.assertEqual(result["steps"][0]["status"], "rate limited")
            self.assertEqual(len(result["results"]), 1)
        self.assertEqual(calls.count(r.CROSSREF), 1)

    @patch("research.build_opener")
    def test_fixed_hosts_encoded_params_and_size_limit(self, opener):
        response = opener.return_value.open.return_value.__enter__.return_value
        response.read.return_value = b"{}"
        for source in r.SOURCES:
            r.download(source, "énergie &field=abc")
            request = opener.return_value.open.call_args[0][0]
            parsed = urlsplit(request.full_url)
            self.assertEqual(parsed.hostname, urlsplit(r.SOURCES[source]).hostname)
            self.assertEqual(parsed.scheme, "https")
            self.assertNotIn("field", parse_qs(parsed.query))
            self.assertFalse(request.has_header("Authorization"))
        response.read.return_value = b" " * (r.MAX_BYTES + 1)
        with self.assertRaises(ValueError):
            r.download(r.CROSSREF, "water")

    def test_weather_throttling_expires_and_keeps_marine_independent(self):
        import sources as s
        calls = []
        def read(url, args):
            calls.append(url)
            if url == s.WEATHER:
                raise HTTPError(url,429,"limited",{"Retry-After":"120"},None)
            return {"ok":True}
        with patch.object(s,"_retry_at",{}), patch.object(s,"monotonic",return_value=100) as clock:
            with self.assertRaises(s.ForecastLimited) as first:
                s.read_model(s.WEATHER,{},read)
            self.assertEqual(first.exception.seconds,120)
            clock.return_value=200
            with self.assertRaises(s.ForecastLimited) as blocked:
                s.read_model(s.WEATHER,{},read)
            self.assertEqual(blocked.exception.seconds,20)
            self.assertEqual(s.read_model(s.MARINE,{},read),{"ok":True})
            self.assertEqual(calls,[s.WEATHER,s.MARINE])
            clock.return_value=221
            with self.assertRaises(s.ForecastLimited):
                s.read_model(s.WEATHER,{},read)
            self.assertEqual(calls.count(s.WEATHER),2)

    def test_weather_hours_include_optional_signal_data(self):
        from sources import weather
        day = "2026-12-22"
        hourly = {"time": [day+"T06:00", day+"T07:00"], "wind_gusts_10m": [44],
                  "is_day": [0, 1], "uv_index": [None, 1], "temperature_2m": [10, 11]}
        def read(url, params=None):
            if not params:
                return {}
            self.assertIn("is_day", params["hourly"])
            return {"hourly": hourly}
        with patch("sources.notices", return_value=[]):
            data = weather(day, {"zone": "Africa/Casablanca"}, read)["hourly"]
        self.assertEqual(data["wind_gusts_10m"], [44, None])
        self.assertEqual(data["uv_index"], [None, 1])
        self.assertEqual(data["is_day"], [0, 1])

    @unittest.skipUnless(importlib.util.find_spec("fastapi") and importlib.util.find_spec("httpx"), "Needs FastAPI")
    def test_authenticated_contract_rejects_unexpected_or_private_fields(self):
        from fastapi.testclient import TestClient
        with tempfile.TemporaryDirectory() as tmp, patch.dict(os.environ, {
            "APP_TOKEN": "test", "DB_PATH": str(Path(tmp)/"test.db")
        }):
            import main
            with patch.object(main, "research", self.agent(lambda *_: works(work()))), TestClient(main.app) as client:
                path = "/v1/research"
                self.assertEqual(client.post(path, json={"query": "test"}).status_code, 401)
                client.headers.update({"Authorization": "Bearer test"})
                for invalid in [{"query": "   "}, {"query": "!!"}, {"query": "x"*201},
                                {"mode": "link"}, {"limit": 0}, {"limit": True}, {"limit": 11},
                                {"journal": "private"}, {"url": "https://example.org"}]:
                    self.assertEqual(client.post(path, json={"query": "test", **invalid}).status_code, 422)
                response = client.post(path, json={"query": "control loops", "mode": "works"})
                self.assertEqual(response.status_code, 200)
                self.assertEqual(response.json()["results"][0]["by"], "Lee")
                self.assertIn(path, client.get("/openapi.json").json()["paths"])
