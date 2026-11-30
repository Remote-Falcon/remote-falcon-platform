"""Tests for digest_db.py: the Database section of the daily health digest.

Run: python3 -m unittest ops/season/test_digest_db.py
"""
import sys
import unittest
from datetime import date, datetime, timezone
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parent))
import digest_db  # noqa: E402
import gate  # noqa: E402

NIGHT = date(2026, 11, 30)


def et(h, m=0, day=NIGHT):
    return datetime(day.year, day.month, day.day, h, m, tzinfo=gate.ET).timestamp()


def minutes(start_h, count, value_at):
    return [(et(start_h) + 60 * i, float(value_at(i))) for i in range(count)]


def cpu_night(floor=15.0, window_value=30.0):
    return minutes(13, 240, lambda i: floor) + minutes(20, 120, lambda i: window_value)


def reading(peak=30.0, flags=None, restarts=0, conns_max=212.0, ceiling=25600.0, notes=None):
    result = gate.evaluate(
        2,
        cpu_night(window_value=peak),
        gate.parse_window(NIGHT, digest_db.WINDOW),
        gate.parse_window(NIGHT, digest_db.FLOOR_WINDOW),
        gate.CacheReadings(
            cache_pct=[(et(20, 30), 22.0)], dirty_pct=[(et(20, 30), 3.0)], evict_rate=[(et(20, 30), 0.0)]
        ),
    )
    if flags is not None:
        result.flags = flags
    return digest_db.DbReading(
        night=NIGHT, result=result, conns_max=conns_max, conns_ceiling=ceiling,
        mongo_restarts=restarts, notes=notes or [],
    )


class ShowNight(unittest.TestCase):
    def test_morning_run_reports_previous_et_evening(self):
        # 14:00 UTC Tue Dec 1 = 09:00 EST, so the show night is Mon Nov 30.
        now = datetime(2026, 12, 1, 14, 0, tzinfo=timezone.utc)
        self.assertEqual(digest_db.show_night(now), NIGHT)

    def test_just_after_utc_midnight_is_still_the_same_et_day(self):
        # 00:30 UTC Dec 1 = 19:30 EST Nov 30: yesterday in ET is Nov 29.
        now = datetime(2026, 12, 1, 0, 30, tzinfo=timezone.utc)
        self.assertEqual(digest_db.show_night(now), date(2026, 11, 29))


class Severity(unittest.TestCase):
    def test_quiet_night_is_ok(self):
        self.assertEqual(digest_db.severity(reading(peak=30.0), mongo_unavailable=0), "ok")

    def test_peak_over_warn_is_amber(self):
        self.assertEqual(digest_db.severity(reading(peak=55.0), mongo_unavailable=0), "amber")

    def test_peak_exactly_at_warn_is_ok(self):
        self.assertEqual(digest_db.severity(reading(peak=50.0), mongo_unavailable=0), "ok")

    def test_upsize_trigger_is_red(self):
        r = reading(peak=30.0, flags=["dirty: above 15% at 3 sample(s) (max 18.0%)"])
        self.assertEqual(digest_db.severity(r, mongo_unavailable=0), "red")

    def test_cpu_over_70_is_red_via_gate_flags(self):
        self.assertEqual(digest_db.severity(reading(peak=75.0), mongo_unavailable=0), "red")

    def test_mongo_restart_is_amber(self):
        self.assertEqual(digest_db.severity(reading(restarts=1), mongo_unavailable=0), "amber")

    def test_mongo_unavailable_logs_are_amber(self):
        self.assertEqual(digest_db.severity(reading(), mongo_unavailable=12), "amber")

    def test_missing_cpu_data_is_amber_not_red(self):
        r = digest_db.DbReading(night=NIGHT, result=None, conns_max=None, conns_ceiling=None,
                                mongo_restarts=None, notes=["DB CPU unavailable: boom"])
        self.assertEqual(digest_db.severity(r, mongo_unavailable=None), "amber")

    def test_cpu_with_wiredtiger_unchecked_is_amber(self):
        r = reading()
        r.result.cache_available = False
        self.assertEqual(digest_db.severity(r, mongo_unavailable=0), "amber")

    def test_missing_eviction_series_is_amber(self):
        r = reading()
        r.result.cache_summary["max_evict_rate"] = None
        self.assertEqual(digest_db.severity(r, mongo_unavailable=0), "amber")

    def test_missing_connections_is_amber(self):
        self.assertEqual(digest_db.severity(reading(conns_max=None), mongo_unavailable=0), "amber")

    def test_no_token_does_not_color_a_healthy_night(self):
        r = digest_db.DbReading(night=NIGHT, result=None, conns_max=212.0, conns_ceiling=25600.0,
                                mongo_restarts=0, cpu_skipped=True)
        self.assertEqual(digest_db.severity(r, mongo_unavailable=0), "ok")

    def test_no_token_still_flags_a_restart(self):
        r = digest_db.DbReading(night=NIGHT, result=None, conns_max=212.0, conns_ceiling=25600.0,
                                mongo_restarts=1, cpu_skipped=True)
        self.assertEqual(digest_db.severity(r, mongo_unavailable=0), "amber")

    def test_custom_warn_threshold(self):
        self.assertEqual(digest_db.severity(reading(peak=45.0), mongo_unavailable=0, warn_pct=40.0), "amber")


class FormatField(unittest.TestCase):
    def test_quiet_night_lines(self):
        text = digest_db.format_field(reading(peak=30.0), mongo_unavailable=0)
        self.assertIn("Mon Nov 30, 20:00-22:00 ET", text)
        self.assertIn("Peak CPU: **30.0%**", text)
        self.assertIn("floor 15.0%, X 15.0", text)
        self.assertIn("Cache max 22% · dirty max 3% · app-thread evictions 0/s", text)
        self.assertIn("Connections: max **212** / 25,600", text)
        self.assertIn("MONGO_UNAVAILABLE (24h): **0** · Mongo restarts (24h): **0**", text)
        self.assertNotIn("⚠", text)

    def test_peak_over_warn_is_called_out(self):
        text = digest_db.format_field(reading(peak=55.0), mongo_unavailable=0)
        self.assertIn("over the 50% warn line", text)

    def test_flags_are_listed(self):
        text = digest_db.format_field(reading(flags=["dirty: above 15%"]), mongo_unavailable=0)
        self.assertIn("⚠ dirty: above 15%", text)

    def test_missing_pieces_say_so(self):
        r = digest_db.DbReading(night=NIGHT, result=None, conns_max=None, conns_ceiling=None,
                                mongo_restarts=None, notes=["DB CPU unavailable: no token"])
        text = digest_db.format_field(r, mongo_unavailable=None)
        self.assertIn("Peak CPU: n/a", text)
        self.assertIn("Connections: n/a", text)
        self.assertIn("MONGO_UNAVAILABLE (24h): **n/a** · Mongo restarts (24h): **n/a**", text)
        self.assertIn("note: DB CPU unavailable: no token", text)

    def test_notes_are_one_line_without_cli_advice(self):
        r = digest_db.DbReading(night=NIGHT, result=None, conns_max=None, conns_ceiling=None,
                                mongo_restarts=None, notes=[
                                    "DB CPU unavailable: DO Monitoring API returned no DB CPU data:\n"
                                    "  /monitoring/metrics/database/mongodb/cpu_usage: empty result\n"
                                    "Read the window off DO Insights and use --from-json (see README.md)."])
        text = digest_db.format_field(r, mongo_unavailable=None)
        self.assertIn("note: DB CPU unavailable: DO Monitoring API returned no DB CPU data: "
                      "/monitoring/metrics/database/mongodb/cpu_usage: empty result", text)
        self.assertNotIn("--from-json", text)
        self.assertNotIn("_", text.replace("MONGO_UNAVAILABLE", "").replace("cpu_usage", ""))


class Collect(unittest.TestCase):
    NOW = datetime(2026, 12, 1, 14, 0, tzinfo=timezone.utc)

    def test_no_token_skips_do_but_still_reads_prometheus(self):
        with mock.patch.dict("os.environ", {}, clear=True), \
             mock.patch.object(digest_db, "_prom_scalar", side_effect=[212.0, 25600.0, 0.0]):
            r = digest_db.collect(self.NOW, "http://prom:9090")
        self.assertIsNone(r.result)
        self.assertTrue(r.cpu_skipped)
        self.assertEqual((r.conns_max, r.conns_ceiling, r.mongo_restarts), (212.0, 25600.0, 0))
        self.assertTrue(any("DO_MONITORING_READ_TOKEN" in n for n in r.notes))

    def test_full_reading(self):
        cache = gate.CacheReadings([(et(20, 30), 22.0)], [(et(20, 30), 3.0)], [(et(20, 30), 0.0)])
        with mock.patch.dict("os.environ", {"RF_GATE_DO_TOKEN": "t"}, clear=True), \
             mock.patch.object(gate, "resolve_db_id", return_value="db-uuid") as resolve, \
             mock.patch.object(gate, "fetch_do_cpu", return_value=(cpu_night(), "/x")) as fetch, \
             mock.patch.object(gate, "fetch_prometheus", return_value=(
                 cache, ["app-thread evictions from m", "no app-thread eviction metric found; cache trigger not checked"])), \
             mock.patch.object(digest_db, "_prom_scalar", side_effect=[212.0, 25600.0, 1.0]):
            r = digest_db.collect(self.NOW, "http://prom:9090")
        resolve.assert_called_once_with(gate.DEFAULT_DB_NAME)
        self.assertEqual(fetch.call_args.args[0], "db-uuid")
        self.assertEqual(r.night, NIGHT)
        self.assertAlmostEqual(r.result.peak, 30.0)
        self.assertEqual(r.mongo_restarts, 1)
        self.assertFalse(r.cpu_skipped)
        self.assertEqual(r.notes, ["no app-thread eviction metric found; cache trigger not checked"])

    def test_do_failure_is_a_note_not_an_exception(self):
        with mock.patch.dict("os.environ", {"RF_GATE_DO_TOKEN": "t"}, clear=True), \
             mock.patch.object(gate, "resolve_db_id", side_effect=RuntimeError("401")), \
             mock.patch.object(digest_db, "_prom_scalar", return_value=None):
            r = digest_db.collect(self.NOW, "http://prom:9090")
        self.assertIsNone(r.result)
        self.assertTrue(any("401" in n for n in r.notes))

    def test_prometheus_down_still_evaluates_cpu(self):
        with mock.patch.dict("os.environ", {"RF_GATE_DO_TOKEN": "t"}, clear=True), \
             mock.patch.object(gate, "resolve_db_id", return_value="db-uuid"), \
             mock.patch.object(gate, "fetch_do_cpu", return_value=(cpu_night(), "/x")), \
             mock.patch.object(gate, "fetch_prometheus", side_effect=OSError("refused")), \
             mock.patch.object(digest_db, "_prom_scalar", return_value=None):
            r = digest_db.collect(self.NOW, "http://prom:9090")
        self.assertIsNotNone(r.result)
        self.assertFalse(r.result.cache_available)
        self.assertTrue(any("refused" in n for n in r.notes))


class PromScalar(unittest.TestCase):
    def test_reads_single_value(self):
        payload = {"status": "success", "data": {"result": [{"value": [1, "212"]}]}}
        with mock.patch.object(gate, "prom_get", return_value=payload):
            self.assertEqual(digest_db._prom_scalar("http://p", "q", 1.0), 212.0)

    def test_non_finite_is_none(self):
        for raw in ("NaN", "+Inf"):
            payload = {"status": "success", "data": {"result": [{"value": [1, raw]}]}}
            with mock.patch.object(gate, "prom_get", return_value=payload):
                self.assertIsNone(digest_db._prom_scalar("http://p", "q", 1.0))

    def test_empty_or_error_is_none(self):
        with mock.patch.object(gate, "prom_get", return_value={"status": "success", "data": {"result": []}}):
            self.assertIsNone(digest_db._prom_scalar("http://p", "q", 1.0))
        with mock.patch.object(gate, "prom_get", side_effect=OSError("down")):
            self.assertIsNone(digest_db._prom_scalar("http://p", "q", 1.0))


if __name__ == "__main__":
    unittest.main()
