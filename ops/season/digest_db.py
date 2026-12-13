"""Database section of the daily health digest (ops/k8s/posthog-daily-digest).

Reads last night's show window the same way gate.py does (DO Monitoring CPU
for the floor and the peak, Prometheus for WiredTiger), plus connections and
Mongo restarts from Prometheus, and renders one Slack field.

Every source is optional: a missing token or an unreachable Prometheus turns
into a note in the field, never an exception, so the rest of the digest
always posts. Stdlib only; mounted next to gate.py from a ConfigMap.
"""
from __future__ import annotations

import math
import os
from dataclasses import dataclass, field
from datetime import date, datetime, timedelta

import gate

WINDOW = "20:00-22:00"  # gate.py's show window (ET)
FLOOR_WINDOW = "14:00-16:00"  # gate.py's floor window (ET)
GATE = 2
CPU_WARN_PCT = 50.0  # runbook: on GP 4/16 the peak should sit well under 50%

CONNS_CURRENT = 'sum(mongodb_ss_connections{conn_type="current"})'
CONNS_CEILING = 'sum(mongodb_ss_connections{conn_type=~"current|available"})'
# Uptime drops to ~0 on a mongod restart; resets() counts the drops.
RESTARTS_24H = "sum(resets(mongodb_instance_uptime_seconds[24h]))"


@dataclass
class DbReading:
    night: date
    result: gate.GateResult | None
    conns_max: float | None
    conns_ceiling: float | None
    mongo_restarts: int | None
    notes: list[str] = field(default_factory=list)
    # True when no DO token is configured: CPU was never attempted, so its
    # absence is a setup gap shown as a note, not a reason to color the digest.
    cpu_skipped: bool = False


def show_night(now: datetime) -> date:
    """The ET evening the digest reports on: the day before `now` in ET."""
    return now.astimezone(gate.ET).date() - timedelta(days=1)


def _prom_scalar(prom_url: str, query: str, at: float) -> float | None:
    try:
        payload = gate.prom_get("/api/v1/query", {"query": query, "time": str(int(at))}, prom_url)
        series = gate.parse_matrix(payload)
    except (OSError, ValueError, RuntimeError):
        return None
    if not series or not series[0]:
        return None
    value = series[0][-1][1]
    return value if math.isfinite(value) else None


def collect(now: datetime, prom_url: str) -> DbReading:
    night = show_night(now)
    window = gate.parse_window(night, WINDOW)
    floor_window = gate.parse_window(night, FLOOR_WINDOW)
    notes: list[str] = []
    result = None
    cpu_skipped = not os.environ.get("RF_GATE_DO_TOKEN")

    if cpu_skipped:
        notes.append("DB CPU skipped: no DO token (repo secret DO_MONITORING_READ_TOKEN)")
    else:
        try:
            db_id = gate.resolve_db_id(gate.DEFAULT_DB_NAME)
            cpu, _ = gate.fetch_do_cpu(
                db_id, floor_window[0], window[1], "max", gate.DEFAULT_CPU_ENGINES
            )
            cache = None
            try:
                cache, prom_notes = gate.fetch_prometheus(*window, prom_url)
                notes += [n for n in prom_notes if "not checked" in n]
            except (RuntimeError, OSError, ValueError) as e:
                notes.append(f"WiredTiger unavailable: {e}")
            result = gate.evaluate(GATE, cpu, window, floor_window, cache)
        except (RuntimeError, OSError, ValueError) as e:
            notes.append(f"DB CPU unavailable: {e}")

    conns_max = _prom_scalar(prom_url, f"max_over_time({CONNS_CURRENT}[2h:1m])", window[1].timestamp())
    ceiling = _prom_scalar(prom_url, CONNS_CEILING, now.timestamp())
    restarts = _prom_scalar(prom_url, RESTARTS_24H, now.timestamp())
    if conns_max is None or ceiling is None or restarts is None:
        notes.append(f"some Prometheus reads failed ({prom_url})")
    return DbReading(
        night=night,
        result=result,
        conns_max=conns_max,
        conns_ceiling=ceiling,
        mongo_restarts=None if restarts is None else int(round(restarts)),
        notes=notes,
        cpu_skipped=cpu_skipped,
    )


def severity(r: DbReading, mongo_unavailable: int | None, warn_pct: float = CPU_WARN_PCT) -> str:
    """'red' when gate.py's upsize-regardless triggers fire, 'amber' for
    anything worth a look (peak over the warn line, a restart, outage logs,
    data that failed to load or a trigger that went unchecked), else 'ok'.
    A skipped CPU source (no token) is not amber on its own."""
    res = r.result
    if res is not None and res.flags:
        return "red"
    if res is None:
        cpu_gap = not r.cpu_skipped
    else:
        cpu_gap = not res.cache_available or any(v is None for v in res.cache_summary.values())
    if (
        cpu_gap
        or r.mongo_restarts is None
        or r.conns_max is None
        or r.conns_ceiling is None
        or (res is not None and res.peak > warn_pct)
        or r.mongo_restarts > 0
        or (mongo_unavailable or 0) > 0
    ):
        return "amber"
    return "ok"


def _one_line(note: str) -> str:
    """Slack-friendly note: one line, without gate.py's CLI advice."""
    note = note.split("\nRead the window", 1)[0]
    return " ".join(note.split())


def _n(v: float | int | None, fmt: str = "{:,.0f}") -> str:
    return "n/a" if v is None else fmt.format(v)


def format_field(r: DbReading, mongo_unavailable: int | None, warn_pct: float = CPU_WARN_PCT) -> str:
    start, end = gate.parse_window(r.night, WINDOW)
    lines = [f"Show night {start:%a %b %d}, {start:%H:%M}-{end:%H:%M} ET"]

    if r.result is None:
        lines.append("Peak CPU: n/a")
    else:
        res = r.result
        peak_at = datetime.fromtimestamp(res.peak_at, gate.ET)
        line = (
            f"Peak CPU: **{res.peak:.1f}%** at {peak_at:%H:%M} "
            f"(floor {res.floor:.1f}%, X {res.x:.1f})"
        )
        if res.peak > warn_pct:
            line += f"  ⚠ over the {warn_pct:.0f}% warn line"
        lines.append(line)
        if res.cache_available:
            s = res.cache_summary
            lines.append(
                f"Cache max {_n(s['max_cache_pct'], '{:.0f}%')} · "
                f"dirty max {_n(s['max_dirty_pct'], '{:.0f}%')} · "
                f"app-thread evictions {_n(s['max_evict_rate'], '{:.0f}/s')}"
            )
        else:
            lines.append("WiredTiger: n/a")

    if r.conns_max is None:
        lines.append("Connections: n/a")
    else:
        lines.append(f"Connections: max **{_n(r.conns_max)}** / {_n(r.conns_ceiling)}")

    lines.append(
        f"MONGO_UNAVAILABLE (24h): **{_n(mongo_unavailable)}** · "
        f"Mongo restarts (24h): **{_n(r.mongo_restarts)}**"
    )
    if r.result is not None:
        lines += [f"⚠ {f}" for f in r.result.flags]
    lines += [f"note: {_one_line(n)}" for n in r.notes]
    return "\n".join(lines)
