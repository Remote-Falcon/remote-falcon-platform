#!/usr/bin/env bash
# Local smoke-test for the posthog-daily-digest CronJob.
#
# Extracts the inline Python script from cronjob.yml and runs it in a
# local docker container (same image: python:3.12-alpine) against the
# real PostHog + Slack. Same pattern as
# ops/k8s/mongo-backup-watchdog/run-local.sh.
#
# Required vars in ops/.env.dev:
#   POSTHOG_API_KEY, SLACK_ALERTS_WEBHOOK
#
# Usage:
#   ./ops/k8s/posthog-daily-digest/run-local.sh             # run the digest, post to Slack
#   ./ops/k8s/posthog-daily-digest/run-local.sh --dry-print  # print embed payload, skip POST
set -euo pipefail
cd "$(git rev-parse --show-toplevel)"

ENV_FILE="${ENV_FILE:-ops/.env.dev}"
[ -f "$ENV_FILE" ] || { echo "ERROR: $ENV_FILE not found." >&2; exit 1; }

set -a
# shellcheck disable=SC1090
source "$ENV_FILE"
set +a

: "${POSTHOG_API_KEY:?missing in $ENV_FILE}"
: "${SLACK_ALERTS_WEBHOOK:?missing in $ENV_FILE}"

# If --dry-print is passed, neuter the Slack webhook so the script
# logs but doesn't POST.
WEBHOOK="$SLACK_ALERTS_WEBHOOK"
if [ "${1:-}" = "--dry-print" ]; then
  WEBHOOK="https://example.invalid/dry-print"
  echo "-> Dry-print mode: Slack POST will fail silently; nothing posted."
fi

SCRIPT=$(python3 - <<'PY'
import yaml
with open("ops/k8s/posthog-daily-digest/cronjob.yml") as f:
    doc = list(yaml.safe_load_all(f))[0]
print(doc["spec"]["jobTemplate"]["spec"]["template"]["spec"]["containers"][0]["args"][0])
PY
)

echo "-> Running daily digest locally against prod data..."
# Database section: mounts ops/season like the ConfigMap does. For real
# numbers, port-forward Prometheus and export a DO token first:
#   kubectl -n monitoring port-forward svc/prometheus-kube-prometheus-prometheus 19090:9090 &
#   export RF_GATE_DO_TOKEN=$(env -u DIGITALOCEAN_ACCESS_TOKEN doctl auth token)
# Without them the section posts with "n/a" and a note.
docker run --rm \
  -v "$PWD/ops/season:/opt/season:ro" \
  -e PROM_URL="${PROM_URL:-http://host.docker.internal:19090}" \
  -e RF_GATE_DO_TOKEN="${RF_GATE_DO_TOKEN:-}" \
  -e POSTHOG_HOST="${POSTHOG_HOST:-https://us.posthog.com}" \
  -e POSTHOG_PROJECT_ID="${POSTHOG_PROJECT_ID:-425428}" \
  -e POSTHOG_API_KEY="$POSTHOG_API_KEY" \
  -e ALERTS_WEBHOOK="$WEBHOOK" \
  python:3.12-alpine \
  /bin/sh -uec "$SCRIPT"
