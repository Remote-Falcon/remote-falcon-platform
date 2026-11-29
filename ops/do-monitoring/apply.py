#!/usr/bin/env python3
"""Reconcile DigitalOcean Monitoring alert policies against alerts.yml.

Uses the DO REST API directly. Auth via DIGITALOCEAN_ACCESS_TOKEN env var
(same token doctl uses). Idempotent: GET existing, diff against the YAML,
POST/PUT to converge. Use --apply to mutate; default is dry-run.

Slack routing: the URL named by `webhook_env:` in alerts.yml (default
SLACK_ALERTS_WEBHOOK) is a Slack incoming webhook for #rf-alerts. DO's
slack destinations POST to it directly.

Source env from ops/.env.dev before running:
    set -a; source ops/.env.dev; set +a
    ./ops/do-monitoring/apply.py --apply
"""
from __future__ import annotations

import argparse
import json
import os
import sys
import urllib.error
import urllib.request
from pathlib import Path
from typing import Any

try:
    import yaml
except ImportError:
    sys.exit("ERROR: PyYAML missing. Run via ops/do-monitoring/apply.sh.")


REPO_ROOT = Path(__file__).resolve().parent.parent.parent
ALERTS_FILE = Path(__file__).resolve().parent / "alerts.yml"
DO_API = "https://api.digitalocean.com/v2"


def _request(
    method: str, url: str, *, token: str, body: dict | None = None
) -> dict | list | None:
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(
        url,
        method=method,
        data=data,
        headers={
            "Authorization": f"Bearer {token}",
            "Content-Type": "application/json",
            "User-Agent": "rf-do-monitoring-apply/1.0",
        },
    )
    try:
        with urllib.request.urlopen(req, timeout=30) as r:
            raw = r.read()
            return json.loads(raw) if raw else None
    except urllib.error.HTTPError as e:
        detail = e.read().decode("utf-8", errors="replace")
        sys.exit(
            f"ERROR: {method} {url} -> {e.code} {e.reason}\n"
            f"Response body:\n{detail}"
        )


def list_alerts(token: str) -> list[dict]:
    url = f"{DO_API}/monitoring/alerts?per_page=200"
    resp = _request("GET", url, token=token)
    assert isinstance(resp, dict)
    return resp.get("policies", [])


def create_alert(token: str, payload: dict) -> dict:
    resp = _request("POST", f"{DO_API}/monitoring/alerts", token=token, body=payload)
    assert isinstance(resp, dict)
    return resp.get("policy", resp)


def update_alert(token: str, uuid: str, payload: dict) -> dict:
    resp = _request(
        "PUT", f"{DO_API}/monitoring/alerts/{uuid}", token=token, body=payload
    )
    assert isinstance(resp, dict)
    return resp.get("policy", resp)


def _find_id_by_name(items: list[dict], name: str, kind: str) -> str:
    matches = [i["id"] for i in items if i.get("name") == name]
    if len(matches) != 1:
        sys.exit(f"ERROR: expected exactly one {kind} named {name!r}, found {len(matches)}.")
    return matches[0]


def resolve_ids(config: dict, token: str, request=None) -> dict:
    """Fill `doks_node_tag` and `database_id` from `cluster_name` and
    `database_name` via the DO API. alerts.yml carries names only (public
    repo); explicit `doks_node_tag` / `database_id` keys still win, for
    testing against another account."""
    request = request or _request
    out = dict(config)
    if not out.get("doks_node_tag") and out.get("cluster_name"):
        body = request("GET", f"{DO_API}/kubernetes/clusters?per_page=200", token=token) or {}
        cid = _find_id_by_name(body.get("kubernetes_clusters", []), out["cluster_name"], "DOKS cluster")
        out["doks_node_tag"] = f"k8s:{cid}"
    if not out.get("database_id") and out.get("database_name"):
        body = request("GET", f"{DO_API}/databases?per_page=200", token=token) or {}
        out["database_id"] = _find_id_by_name(body.get("databases", []), out["database_name"], "database cluster")
    return out


def _target(alert: dict, config: dict) -> tuple[list[str], list[str]]:
    """Resolve an alert's `target:` to (tags, entities).

    doks_nodes: every Droplet carrying the DOKS node tag (v1/insights/droplet/*).
    dbaas:      the managed DB cluster in `database_id` (v1/dbaas/alerts/*).
                DO keys dbaas alerts on `entities` (cluster UUIDs), not tags.
    """
    target = alert.get("target", "doks_nodes")
    desc = alert["description"]
    if target == "doks_nodes":
        if not alert["type"].startswith("v1/insights/droplet/"):
            sys.exit(f"{desc!r}: target doks_nodes needs a v1/insights/droplet/* type")
        return [config["doks_node_tag"]], []
    if target == "dbaas":
        if not alert["type"].startswith("v1/dbaas/"):
            sys.exit(f"{desc!r}: target dbaas needs a v1/dbaas/* type")
        db_id = alert.get("database_id") or config.get("database_id")
        if not db_id:
            sys.exit(f"{desc!r}: target dbaas needs database_id")
        return [], [db_id]
    sys.exit(f"Unknown target type: {target!r} (supported: doks_nodes, dbaas)")


def _yaml_to_payload(alert: dict, slack_url: str, config: dict) -> dict:
    tags, entities = _target(alert, config)
    return {
        "alerts": {
            "email": [],
            "slack": [{"channel": "rf-alerts", "url": slack_url}],
        },
        "compare": alert["compare"],
        "description": alert["description"],
        "enabled": alert.get("enabled", True),
        "entities": entities,
        "tags": tags,
        "type": alert["type"],
        "value": alert["value"],
        "window": alert["window"],
    }


def _alert_drift(remote: dict, desired: dict) -> list[str]:
    drift: list[str] = []
    # Fields that should match exactly
    for k in ("compare", "enabled", "type", "value", "window"):
        if remote.get(k) != desired.get(k):
            drift.append(f"{k}: {remote.get(k)!r} -> {desired.get(k)!r}")
    # Tags and entities as set comparisons
    for k in ("tags", "entities"):
        if sorted(remote.get(k) or []) != sorted(desired.get(k) or []):
            drift.append(f"{k}: {remote.get(k)} -> {desired.get(k)}")
    # Slack destination URL
    remote_slacks = remote.get("alerts", {}).get("slack") or []
    desired_slacks = desired.get("alerts", {}).get("slack") or []
    if [s.get("url") for s in remote_slacks] != [s.get("url") for s in desired_slacks]:
        drift.append("slack destination url differs")
    return drift


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--apply", action="store_true", help="Mutate DO state.")
    parser.add_argument("--alerts-file", type=Path, default=ALERTS_FILE)
    args = parser.parse_args()

    config = yaml.safe_load(args.alerts_file.read_text())
    webhook_env = config.get("webhook_env", "SLACK_ALERTS_WEBHOOK")

    token = os.environ.get("DIGITALOCEAN_ACCESS_TOKEN")
    if not token:
        sys.exit("ERROR: DIGITALOCEAN_ACCESS_TOKEN env var missing.")

    webhook_url = os.environ.get(webhook_env)
    if not webhook_url:
        sys.exit(f"ERROR: {webhook_env} env var missing.")

    # Slack incoming webhook (#rf-alerts). DO Monitoring's slack
    # destinations POST Slack-format payloads to it directly.
    slack_url = webhook_url

    config = resolve_ids(config, token)

    mode = "APPLY" if args.apply else "DRY-RUN"
    print(f"=== DO Monitoring reconcile ({mode}) ===")
    print(f"doks_node_tag={config.get('doks_node_tag')}")
    print(f"database_id={config.get('database_id')}")
    print()

    remote_alerts = list_alerts(token)
    remote_by_desc = {a["description"]: a for a in remote_alerts}
    desired_descs: set[str] = set()

    for alert_cfg in config.get("alerts", []):
        desc = alert_cfg["description"]
        desired_descs.add(desc)
        desired = _yaml_to_payload(alert_cfg, slack_url, config)
        remote = remote_by_desc.get(desc)

        if remote is None:
            print(f"[CREATE] {desc}")
            print(
                f"         {desired['type']}  {desired['compare']} {desired['value']} "
                f"window={desired['window']}  "
                f"tags={desired['tags']} entities={desired['entities']}"
            )
            if args.apply:
                created = create_alert(token, desired)
                print(f"         -> created uuid={created.get('uuid')}")
        else:
            drift = _alert_drift(remote, desired)
            if drift:
                print(f"[UPDATE] {desc}")
                for line in drift:
                    print(f"         {line}")
                if args.apply:
                    update_alert(token, remote["uuid"], desired)
                    print("         -> updated")
            else:
                print(f"[OK]     {desc}")

    drift_remote_only = [
        a["description"]
        for a in remote_alerts
        if a["description"] not in desired_descs
        and a["description"].startswith("rf-")
    ]
    if drift_remote_only:
        print()
        print("[REMOTE-ONLY] rf-* alerts in DO not in alerts.yml (no action taken):")
        for d in drift_remote_only:
            print(f"         {d}")

    print()
    if not args.apply:
        print("Dry-run complete. Re-run with --apply to make changes.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
