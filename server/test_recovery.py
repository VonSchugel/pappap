"""Failure isolation, date boundaries and cached publication regressions."""
from concurrent.futures import ThreadPoolExecutor
from contextlib import closing
from collections import Counter
from datetime import date, datetime, time, timedelta, timezone
from itertools import product
from pathlib import Path
from tempfile import TemporaryDirectory
from threading import Event, Lock
import unittest
from unittest.mock import patch
from zoneinfo import ZoneInfo

from engine import Store
from test_core import D, prefs, fixture_story
import sources as s


class SourceRecovery(unittest.TestCase):
    def test_sparse_forecast_does_not_fill_temperatures_or_infer_changes_across_gaps(self):
        hourly = {"time": [D+"T08:00", D+"T15:00", D+"T16:00"],
                  "temperature_2m": [12, 19, 20], "wind_gusts_10m": [47, 10, 41],
                  "precipitation_probability": [None, 105, 60]}
        report = s.weather(D, prefs(), lambda url, *_: {"hourly": hourly} if url == s.WEATHER else {})
        self.assertEqual(report["blocks"][0]["lines"], ["16:00 · Gusts strengthen"])
        self.assertEqual(report["hourly"]["precipitation_probability"], [None, None, 60])
        self.assertIn("20:00 unknown", report["summary"])
        self.assertTrue(any("hours" in gap for gap in report["gaps"]))

    def test_forecast_respects_short_and_repeated_casablanca_hours(self):
        for day, hours in [("2026-03-22", [0, 1, *range(3, 24)]),
                           ("2026-09-20", [0, 1, *range(1, 24)])]:
            with self.subTest(day=day):
                hourly = {"time": [f"{day}T{h:02}:00" for h in hours],
                          "temperature_2m": [20] * len(hours),
                          "wind_gusts_10m": [10, 10] + [45] * (len(hours)-2),
                          "precipitation_probability": [0] * len(hours), "uv_index": [0] * len(hours)}
                read = lambda url, *_: {"hourly": hourly} if url == s.WEATHER else {}
                report = s.weather(day, prefs(), read)
                self.assertFalse(any("hours" in gap for gap in report["gaps"]))
                self.assertEqual(report["blocks"][0]["lines"], [f"{hours[2]:02}:00 · Gusts strengthen"])
                if len(hours) == 25:
                    hourly["time"].pop(1)
                    report = s.weather(day, prefs(), read)
                    self.assertTrue(any("hours" in gap for gap in report["gaps"]))
                    self.assertNotIn("Gusts strengthen", report["summary"])

    def test_missing_hourly_reading_does_not_announce_improvement(self):
        def read(url, args=None):
            if url != s.WEATHER:
                return {}
            return {"daily": {"sunrise": [D+"T08:00"], "sunset": [D+"T18:00"]},
                    "hourly": {"time": [D+"T08:00",D+"T09:00",D+"T10:00"],
                               "temperature_2m": [20,21,22], "wind_gusts_10m": [50,None,45]}}
        with patch.object(s,"catalog",return_value=[]):
            report=s.weather(D,prefs(),read)
        changes=report["blocks"][0]["lines"]
        self.assertFalse(any("gusts ease" in line.lower() or "gusts strengthen" in line.lower() for line in changes))
        self.assertTrue(any("unknown" in line for block in report["blocks"] if block["title"]=="Hourly forecast" for line in block["lines"]))

    def test_official_bulletin_for_a_different_area_is_a_coverage_gap(self):
        for marine,zone in [(True,"marine"),(False,"generale")]:
            raw={"ok":True,"date":D,"zone":zone,"issued":D,"areas":[{"name":"Agadir","level":0}]}
            lines,covered=s.vigilance(D,marine,lambda *_:raw)
            self.assertFalse(covered)
            self.assertTrue(lines)

    def test_missing_daylight_does_not_discard_hourly_forecast(self):
        def read(url,args=None):
            if url != s.WEATHER: return {}
            return {"hourly":{"time":[D+"T08:00"],"temperature_2m":[18]}}
        with patch.object(s,"catalog",return_value=[]):
            result=s.weather(D,prefs(),read)
        self.assertIn("18",result["summary"])
        self.assertIn("daylight"," ".join(result["gaps"]).lower())

    def test_one_incomplete_hn_record_does_not_drop_its_neighbour(self):
        def read(url):
            if url.endswith("stories.json"): return [1,2]
            if url.endswith("/1.json"): return {"type":"story","title":"Robot with missing timestamp"}
            return {"type":"story","time":int(datetime(2026,11,22,tzinfo=timezone.utc).timestamp()),"title":"Show HN: Robot demo","url":"https://example.org/robot"}
        stories,gaps=s.hackernews(prefs(),D,read)
        self.assertEqual(len(stories),1)
        self.assertTrue(gaps)
        self.assertTrue(any("item?id=2" in item["url"] for item in stories[0]["links"]))

    def test_invalid_publication_date_does_not_abort_an_edition(self):
        good=fixture_story("AI model v2","https://example.org/model","GitHub",8)
        bad={**good,"seen":"unknown","url":"https://example.org/bad"}
        report=s.edition(D,prefs(),{"github":lambda *_:([bad,good],[])})
        self.assertEqual([story["url"] for story in report["stories"]],[good["url"]])
        self.assertTrue(report["gaps"])

    def test_date_window_uses_local_midnight_and_includes_seventh_day(self):
        p=prefs();p["zone"]="Asia/Tokyo"
        base=fixture_story("AI model","https://example.org/model","GitHub",8)
        dates=["2026-11-15T14:59:59Z","2026-11-15T15:00:00Z","2026-11-22T14:59:59Z","2026-11-22T15:00:00Z"]
        rows=[{**base,"seen":stamp,"url":base["url"]+str(i),"aliases":[str(i)]} for i,stamp in enumerate(dates)]
        report=s.edition(D,p,{"github":lambda *_:(rows,[])})
        self.assertEqual({r["seen"] for r in report["stories"]},set(dates[1:3]))

    def test_discovery_with_null_location_keeps_other_events(self):
        hits=[{"url":"https://example.org/no-location","open_state":"open","displayed_location":None},
              {"title":"Robotics in Rabat","url":"https://example.org/ma","open_state":"open","displayed_location":{"location":"Rabat, Morocco"}}]
        with patch.object(s,"catalog",return_value=[]):
            report=s.hacks(D,prefs(),lambda *_:{"hackathons":hits})
        self.assertEqual([r["title"] for r in report["events"]],["Robotics in Rabat"])


class PublicationRecovery(unittest.TestCase):
    def setUp(self):
        temp=TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.store=Store(Path(temp.name)/"qa.sqlite")

    def test_daylight_alone_cannot_replace_saved_weather(self):
        hourly = {"time": [D+"T08:00"], "temperature_2m": [18], "is_day": [1]}
        read = lambda url, *_: {"hourly": hourly} if url == s.WEATHER else {}
        registry = {"weather": lambda day, p: s.weather(day, p, read)}
        saved = self.store.generate(D, "weather", prefs(), registry=registry)
        for missing in (None, float("nan"), float("inf"), False):
            hourly["temperature_2m"] = [missing]
            with self.assertRaises(ValueError):
                self.store.generate(D, "weather", prefs(), force=True, registry=registry)
            self.assertEqual(self.store.day(D), [saved])

    def test_casablanca_full_year_and_september_offset_change(self):
        zone=ZoneInfo("Africa/Casablanca")
        for utc_date,local in [("2026-09-19","2026-09-20T00:30"),("2026-09-20","2026-09-20T23:30"),
                               ("2026-11-26","2026-11-26T23:30")]:
            instant=datetime.fromisoformat(utc_date+"T23:30:00+00:00")
            self.assertEqual(instant.astimezone(zone).strftime("%Y-%m-%dT%H:%M"),local)
        p=prefs()
        p["schedule"]["tech"].update(enabled=True,time="06:00",weekdays=[1,5])
        self.store.save(p)
        expected=[]
        published=[]
        def generate(day,_):
            published.append(day)
            return {"summary":day}
        for i in range(365):
            day=date(2026,1,1)+timedelta(days=i)
            eligible=day.isoweekday() in (1,5)
            if eligible: expected.append(day.isoformat())
            for clock in (time(5,59),time(6),time(6,1)):
                utc=datetime.combine(day,clock,zone).astimezone(timezone.utc)
                result=self.store.tick(utc,{"tech":generate})
                self.assertEqual("tech" in result,eligible and clock>=time(6))
        self.assertEqual(published,expected)
        self.assertEqual(len(published),104)

    def test_repeated_concurrent_generation_across_dates_and_kinds(self):
        p=prefs()
        kinds=["tech","weather","swim","hacks"]
        pairs=list(product(["2026-11-24","2026-11-25","2026-11-26"],kinds))
        calls=Counter()
        lock=Lock()
        def producer(kind):
            def run(day,_):
                with lock:
                    calls[day,kind]+=1
                return {"summary":kind+" "+day}
            return run
        registry={kind:producer(kind) for kind in kinds}
        with ThreadPoolExecutor(max_workers=16) as pool:
            list(pool.map(lambda pair:self.store.generate(*pair,p,registry=registry),pairs*64))
        self.assertEqual(calls,Counter(pairs))
        reopened=Store(self.store.path)
        for day in sorted({day for day,_ in pairs}):
            self.assertCountEqual([r["summary"] for r in reopened.day(day)],[kind+" "+day for kind in kinds])

    def test_expired_worker_returns_committed_winner(self):
        entered=Event(); resume=Event();p=prefs()
        def slow(*_):
            entered.set()
            if not resume.wait(10): raise TimeoutError()
            return {"summary":"stale"}
        with ThreadPoolExecutor() as pool:
            first=pool.submit(self.store.generate,D,"tech",p,False,{"tech":slow})
            try:
                self.assertTrue(entered.wait(3))
                with closing(self.store.connect()) as conn:
                    conn.execute("UPDATE jobs SET until=0 WHERE day=? AND kind='tech'",(D,))
                winner=self.store.generate(D,"tech",p,registry={"tech":lambda *_:{"summary":"winner"}})
            finally:
                resume.set()
            self.assertEqual(first.result(),winner)
        self.assertEqual(self.store.day(D),[winner])

    def test_cached_news_respects_new_topic_and_length_on_outage(self):
        p=prefs()
        old=[{"title":"Model one","topic":"AI models"},{"title":"Robot one","topic":"Robotics"},{"title":"Robot two","topic":"Robotics"}]
        self.store.generate(D,"tech",p,registry={"tech":lambda *_:{"summary":"Model one","stories":old}})
        p["topics"]=["Robotics"];p["length"]=1
        retry={"tech":lambda *_:{"stories":[],"summary":"No matches","gaps":["X unavailable"]}}
        recovered=self.store.generate(D,"tech",p,True,retry)
        self.assertEqual(recovered["stories"],[old[1]])
        self.assertEqual(recovered["summary"],"Robot one")
        p["topics"]=[]
        cleared=self.store.generate(D,"tech",p,True,retry)
        self.assertEqual(cleared["stories"],[])

    def test_transient_error_releases_claim_for_next_tick(self):
        p=prefs()
        def fail(*_):raise OSError("fixture outage")
        with self.assertRaises(OSError):self.store.generate(D,"tech",p,registry={"tech":fail})
        report=self.store.generate(D,"tech",p,registry={"tech":lambda *_:{"summary":"recovered"}})
        self.assertEqual(report,self.store.day(D)[0])
        with closing(self.store.connect()) as db:
            self.assertEqual(db.execute("SELECT count(*) FROM jobs").fetchone()[0],0)
