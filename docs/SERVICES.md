# Remote Falcon — Services & Deployment Reference

**Last updated:** 2026-11-15 (season knobs, Dec 18-26 holiday freeze, gateway decommission)
**Maintainer:** Matt Shorts (taking over from prior maintainer)

This is the operator's map of the Remote Falcon stack: every service, what it does, where it runs, and the secrets / cluster prerequisites it needs.

> **Consolidation status:** The monorepo cutover is complete — every service in this catalog builds and deploys from this repo via [`/.github/workflows/deploy.yml`](../.github/workflows/deploy.yml). The next strategic surface is the 8→5 service merge (`apps/jobs`, `apps/realtime`, `apps/api`).

---

## TL;DR

- **7 production services** deploy to one DigitalOcean Kubernetes cluster (the gateway was decommissioned in Nov 2026; see [service 2](#2-remote-falcon-gateway-decommissioned)). Sizes per season come from [`ops/season/profile.conf`](../ops/season/profile.conf), see [Season knobs](#season-knobs).
- All deploy via per-repo **GitHub Actions** (`Build and Release`) on push to `main` (or manual `workflow_dispatch`). Push-triggered deploys are blocked during the season [deploy freeze](#deploy-freeze).
- All live in the `remote-falcon` namespace, behind a single nginx ingress on `remotefalcon.com`.
- **`remote-falcon-library`** is a build-time dep of 5 of the 8 services (canonical Mongo schema, pulled via JitPack at a pinned git SHA).
- **`remote-falcon-data`** holds two manually-applied k8s manifests (Datadog Operator CRD + viewer Secret template).
- **`remote-falcon-viewer-quarkus`** is a dormant experimental rewrite on a separate cluster — `workflow_dispatch` only.
- A handful of **customer-facing repos** ship code that runs *outside* the cluster (FPP plugin, viewer-page CDN scripts, page templates, maintenance HTML, deployment wizard, mobile app). None deploy to k8s; most have no CI.

---

## Cluster topology

| | |
|---|---|
| **Production cluster** | DigitalOcean DOKS cluster named `remote-falcon` (`doctl kubernetes cluster get remote-falcon` for its ID; deliberately not committed) |
| **Experimental cluster** | a separate DigitalOcean cluster, viewer-quarkus only (`doctl kubernetes cluster list`) |
| **Namespace** | `remote-falcon` |
| **Ingress** | nginx (`kubernetes.io/ingress.class: nginx`). Controller is the helm release `ingress-nginx` (namespace `ingress-nginx`, chart 4.15.1), applied by hand from [`ops/k8s/ingress-nginx/`](../ops/k8s/ingress-nginx/): replicas from the active season profile (2 fixed off-season, HPA 2-6 season, HPA 3-6 peak), PDB `minAvailable: 1`, required anti-affinity on hostname. Controller ConfigMap is empty (nginx defaults); per-service timeout/retry overrides are Ingress annotations in each `apps/<svc>/k8s/manifest.yml`. |
| **Public hosts** | `remotefalcon.com`, `*.remotefalcon.com` (UI subdomain catch-all) |
| **Image registry** | GHCR — `ghcr.io/remote-falcon/<service>:<git-sha>` |
| **Image pull secret** | `remote-falcon-ghcr` (in `remote-falcon` namespace) |
| **Disruption / spread** | Every service with a floor of 2+ replicas (ui, control-panel, external-api, viewer, plugins-api) carries a per-app `PodDisruptionBudget` (`minAvailable: 1`) and a `topologySpreadConstraints` block (hostname, `ScheduleAnyway`) in its `apps/<svc>/k8s/manifest.yml`. Single-replica services (mongo-backup, account-archive) deliberately have neither (a min-available PDB on 1 replica blocks node drains). |
| **Replica ownership** | HPA-managed Deployments (control-panel, external-api, viewer, plugins-api) have **no `replicas:` field**, so a deploy never resets a scaled-out service to the HPA minimum; deploy.yml's `replicas_min`/`replicas_max` feed only the HPA. A first-time create starts at 1 pod and the HPA raises it to `minReplicas` within ~15s. The deploy job strips `spec.replicas` from the Deployment's `last-applied-configuration` annotation before applying, otherwise client-side apply would delete the field and drop to 1 pod. |
| **Metrics** | kube-prometheus-stack (helm release **`prometheus`** in namespace `monitoring`, chart 84.0.1) runs Prometheus (10d retention), Grafana, and Alertmanager. The Prometheus CR only selects ServiceMonitors/ScrapeConfigs labelled `release: prometheus`. The viewer + plugins-api ServiceMonitors carry that label (they used the stale `kube-prometheus-stack-1768012917` label, and were not scraped, until 2026-10-13). DO Managed Mongo metrics: [`ops/k8s/mongo-metrics/`](../ops/k8s/mongo-metrics/). See [OBSERVABILITY-PLAN.md](OBSERVABILITY-PLAN.md). |
| **APM / logs** | **OTel Collector DaemonSet** (`otel-collector` in the `remote-falcon` namespace) ships container stdout + service-emitted OTLP signals to PostHog Logs. Manifests live in [`ops/k8s/otel-collector/`](../ops/k8s/otel-collector/); deployed by [`.github/workflows/deploy-collector.yml`](../.github/workflows/deploy-collector.yml). Per-service rollover via `OTEL_URI` env var pointing at `http://otel-collector.remote-falcon.svc.cluster.local:4317` — currently in place for `mongo-backup` and `account-archive` (prepositioned); other services pending their app-side OTel wiring. |

---

## Service catalog

### 1. remote-falcon-ui
| | |
|---|---|
| **Purpose** | Frontend SPA — control panel UI plus public viewer pages on per-show subdomains |
| **Stack** | Vite + React, served by Node 22 in the production image |
| **Container port** | 3000 |
| **Replicas** | 2 |
| **Resources** | req 64Mi / 20m → lim 128Mi / 100m |
| **Ingress** | Host `remotefalcon.com` (path `/`) **and** subdomain catch-all `*.remotefalcon.com` (path `/`) |
| **Health probe** | `GET /health.json` |
| **Talks to** | Control Panel API, Viewer API (URLs baked in at build time) |
| **GH Actions secrets** | `VIEWER_JWT_KEY`, `PROTOMAPS_API_KEY`, `PUBLIC_POSTHOG_KEY`, `GA_TRACKING_ID`, `MIXPANEL_KEY`, `CLARITY_PROJECT_ID`, `DIGITALOCEAN_ACCESS_TOKEN` |
| **In-cluster secrets** | none (all config is build-time `VITE_*` env) |
| **Note** | All third-party keys are **baked into the bundle at image build time** — rotate by re-running the workflow, not by restarting pods. |
| **⚠ Dead config (verified 2026-04-27)** | `MIXPANEL_KEY`, `GA_TRACKING_ID`, and `CLARITY_PROJECT_ID` are still plumbed through Dockerfile build-args, GH Actions secrets, and `VITE_*` env vars, **but nothing reads them in source**. Only `posthog-js` (`VITE_PUBLIC_POSTHOG_KEY`) is actually wired in `apps/ui/src/`. Removing the dead chain is a no-op simplification, captured in [OBSERVABILITY-PLAN.md](OBSERVABILITY-PLAN.md) Obs-2. `VIEWER_JWT_KEY` is similarly absent from source — verify intent before relying on it. |

### 2. remote-falcon-gateway (decommissioned)
| | |
|---|---|
| **Status** | Removed from deploy.yml and its k8s manifest deleted (Nov 2026, Season Prep S8c). Source stays in [`apps/gateway`](../apps/gateway) for reference and the local dev stack. |
| **Why** | It served 0 requests. Its only routes (`/remote-falcon-gateway/**` with a `Route: Control-Panel` or `Route: Viewer` header) forwarded to `https://remotefalcon.com/remote-falcon-control-panel` and `/remote-falcon-viewer`, i.e. back out through Cloudflare to the same ingress. No client in this repo or the adjacent repos calls `/remote-falcon-gateway`. Removing it frees 2 x 384Mi / 100m of requests. |
| **Was** | Spring Cloud Gateway, Java 17 JVM JAR, 2 replicas, req 384Mi / 100m, lim 1250Mi / 1000m, ingress host `remotefalcon.com` path prefix `/remote-falcon-gateway`. |
| **Prod cleanup** | Removing the manifest does not delete the live objects. Once zero traffic is confirmed, delete by hand (never the `remote-falcon` Namespace that the old manifest also declared): `kubectl -n remote-falcon delete ingress,service,pdb,deployment remote-falcon-gateway --ignore-not-found` (the manifest had exactly those four plus the shared Namespace; no HPA). |

### 3. remote-falcon-control-panel
| | |
|---|---|
| **Purpose** | Authenticated REST + GraphQL API for show owners (auth, account mgmt, sequence config, integrations) |
| **Stack** | Spring Boot 3, Java 21 GraalVM **native image** |
| **Container port** | 8080 |
| **Replicas** | HPA-owned: min 2, max 4, scale at 70% CPU, damped scale-down |
| **Resources** | req 256Mi / 200m → lim 512Mi / 500m |
| **Ingress** | Host `remotefalcon.com`, path prefix `/remote-falcon-control-panel` (proxy body size: 3 MB; `proxy-read-timeout` 60s, nginx default) |
| **Health probe** | `GET /remote-falcon-control-panel/actuator/health` |
| **Talks to** | MongoDB, GitHub (PAT), SendGrid, S3 (DigitalOcean Spaces), OpenAI / "Wattson" |
| **Scheduled tasks** | Every minute: FPP plugin-health bell alerts (enabled 2026-07-19; flood-guarded — replace-not-append, clear-on-recovery, 48h recent-outage window, platform-outage suppression; opt-in per show via Account Settings → Notifications). Hourly at :30: 24h TTL reaping of stale FPP_HEALTH bell entries (moved off the minute tick, Capacity Plan R4). Nightly 09:00 UTC: stats retention sweep + oversized-document alarm + orphaned FPP_HEALTH purge. All jobs are guarded by the Mongo-backed `SchedulerLock` |
| **GH Actions secrets** | `DIGITALOCEAN_ACCESS_TOKEN` (no build-args) |
| **In-cluster secret** | `remote-falcon-control-panel` — keys: `mongo-uri`, `github-pat`, `sendgrid-key`, `jwt-user`, `client-header`, `s3-endpoint`, `s3-accessKey`, `s3-secretKey`, `wattson-key`, `openai-model`, `max-output-tokens`, `mfa-secret-key` (optional — AES-GCM key for 2FA TOTP secrets at rest, distinct from `jwt-user`; until it's added, `startMfaEnrollment` returns `MFA_NOT_CONFIGURED` and everything else is unaffected) |

### 4. remote-falcon-viewer
| | |
|---|---|
| **Purpose** | Public viewer-facing API — current/next sequence, request/vote, page stats, geo-fencing, blocked-IP rules |
| **Stack** | Quarkus + SmallRye GraphQL + RESTEasy, Java 21 native image |
| **Container port** | 8080 |
| **Replicas** | HPA-owned: min 2, max 4, scale at 85% CPU, damped (up 1 pod/60s, down after a 300s window). PDB `minAvailable: 1` + hostname spread. Max 4 is bounded by the Mongo connection budget. |
| **Resources** | req 160Mi / 150m → lim 320Mi / 500m |
| **Ingress** | Host `remotefalcon.com`, path prefix `/remote-falcon-viewer` (forwarded headers enabled for client-IP; `proxy-read-timeout` 15s) |
| **Health probe** | `GET /remote-falcon-viewer/q/health{,/live,/ready}` |
| **Talks to** | MongoDB |
| **GH Actions secrets** | `MONGO_URI` (build-arg, baked into native image), `DIGITALOCEAN_ACCESS_TOKEN` |
| **In-cluster secret** | `mongodb-connection` — key: `MONGO_URI` |
| **Plain env** | `REMOTEFALCON_VIEWER_PUBLIC_URL=https://remotefalcon.com/remote-falcon-viewer` (manifest). Base for the inline-artwork URLs getShow returns in place of `data:` URIs (`GET /remote-falcon-viewer/artwork/<show>/<hash>.<ext>`, immutable cache). Unset = root-relative, which is right for dev and self-host, where one nginx routes `/remote-falcon-viewer` on every host. |
| **Observability** | Prometheus `ServiceMonitor` exposes `/remote-falcon-viewer/q/metrics`. Datadog log annotation present in manifest but **inert** (operator not installed — see Cluster topology). Rollover to the OTel Collector (`OTEL_URI` env + Datadog annotation removal) pending in #34. |
| **Note** | The build bakes `MONGO_URI` into the native image — rotating Mongo creds requires a rebuild, not just a Secret update. |

### 5. remote-falcon-plugins-api
| | |
|---|---|
| **Purpose** | API consumed by the FPP / show plugins — playlist sync, viewer control modes, votes, "what's playing" updates |
| **Stack** | Quarkus, Java 21 native image |
| **Container port** | 8080 |
| **Replicas** | HPA-owned: min 2, max 4, scale at 85% CPU, damped (up 1 pod/60s, down after a 300s window). PDB `minAvailable: 1` + hostname spread. Max 4 is bounded by the Mongo connection budget. |
| **Resources** | req 192Mi / 250m → lim 384Mi / 750m |
| **Ingress** | Host `remotefalcon.com`, path prefixes `/remote-falcon-plugins-api(...)` **and** `/remotefalcon/api(...)` (rewrite-target). `proxy-next-upstream: error` (never re-send on timeout: `/nextPlaylistInQueue?updateQueue=true` is a mutating GET), `proxy-read-timeout` 12s, `proxy-connect-timeout` 3s |
| **Health probe** | `GET /q/health{,/live,/ready}` |
| **Talks to** | MongoDB |
| **GH Actions secrets** | `MONGO_URI` (build-arg), `DIGITALOCEAN_ACCESS_TOKEN` |
| **In-cluster secret** | `mongodb-connection` — key: `MONGO_URI` |
| **Runtime env** | `PLUGINS_RATE_LIMIT_MODE` = `off` \| `log` (default) \| `enforce`: per-show-token, per-endpoint, per-pod rate limit (`RateLimitFilter`). `log` never rejects and writes one `RATE_LIMIT token=… endpoint=… rate=N/min` WARN per token and endpoint per minute while over the limit; `enforce` returns 429 + `Retry-After`. Limits: `plugins-api.rate-limit.*` in `application.properties`. Runtime config, so a rollout restart applies it. |
| **Observability** | Prometheus `ServiceMonitor` exposes `/q/metrics`. Datadog log annotation present in manifest but **inert** (operator not installed). Rollover to the OTel Collector (`OTEL_URI` env + Datadog annotation removal) pending in #34. |

### 6. remote-falcon-external-api
| | |
|---|---|
| **Purpose** | Third-party / external integrations API (GraphQL surface) for partners **plus** the RFPB-facing `/v1/**` REST surface (viewer-page CRUD + session exchange) |
| **Stack** | Spring Boot 3, Java 21 native image |
| **Container port** | 8080 |
| **Replicas** | HPA-owned: min 2, max 4, scale at 70% CPU |
| **Resources** | req 256Mi / 100m → lim 512Mi / 500m |
| **Ingress** | Host `remotefalcon.com`, paths `/remote-falcon-external-api(...)` **and** `/remotefalcon/api/external(...)` (rewrite-target) |
| **Health probe** | `GET /actuator/health` |
| **Talks to** | MongoDB |
| **GH Actions secrets** | `DIGITALOCEAN_ACCESS_TOKEN` (no Mongo build-arg — uses runtime env) |
| **In-cluster secret** | `remote-falcon-external-api` — key: `mongo-uri` |

#### `/v1/**` (RFPB integration)

Bearer-authenticated REST surface added 2026-05-24 for the RF Page Builder integration. Sessions are minted via the launch-JWT exchange flow; every `/v1/**` request carries `Authorization: Bearer <session-token>` and the controllers enforce scope via the `@RequiresBearer` aspect.

| Endpoint | Scope | Notes |
|---|---|---|
| `POST /v1/sessions/exchange` | (launch JWT) | One-shot launch-JWT → session-bearer exchange. Single-use JTI. |
| `GET /v1/me` | (any) | Session introspection — returns `showSubdomain`, `pageId`, `scopes`. `Cache-Control: no-store`. |
| `GET /v1/pages` | `viewer_page:read` | List all pages on the bearer's show. ETag header per page. |
| `GET /v1/pages/{pageId}` | `viewer_page:read` | Fetch one page. ETag header carries `sha256(html\|updatedAt)` so the client can use it as `If-Match` on PUT. |
| `PUT /v1/pages/{pageId}` | `viewer_page:write` | Update a page. **Default path** requires `If-Match` (412 on stale, 428 on missing). **Force path** (`?force=true`) skips the conditional check — used by RFPB's "Overwrite anyway" conflict-modal action. Both paths run sanitizer + 1 MB size cap. |

**Audit log** — every write emits one structured line via `RfpbAuditLogger` (`marker == "RFPB_AUDIT"`):

| Op | When |
|---|---|
| `page.update` | Normal PUT |
| `page.update.force` | `?force=true` PUT — security review should watch for spikes |
| `v1.unauthorized` | 401 from `V1ErrorHandler` (BearerAspect bypassed) |
| `v1.error` | 500 from `V1ErrorHandler` (uncaught exception) |

**Error envelope** — all 4xx/5xx from `/v1/**` return the canonical shape:
```json
{ "error": "<code>", "status": 4xx|5xx, "ts": "<iso8601>" }
```
Sanitized — no path echo, no header echo, no exception message. The 412 conflict response is the documented exception: it returns the current `PageResponse` body so the client can hydrate its conflict modal.

**Rate limit** — per-bearer bucket via `RfpbRateLimitFilter` (60/min, 600/hr). Force-PUTs consume the same bucket.

**Security headers** — `Referrer-Policy: no-referrer`, `X-Content-Type-Options: nosniff`, `X-Frame-Options: DENY` set on every `/v1/**` response by `V1SecurityHeadersFilter`.

**Sanitizer** — denylist on the persisted HTML: strips `<script>` except inert types (`application/json`/`application/ld+json`/`text/plain`), `on*` attrs, `javascript:`/`vbscript:` URLs (control-char-tolerant scheme detection), non-media `data:` URLs (including `data:image/svg+xml`), `<foreignObject>` in `<svg>`, `<iframe srcdoc>`, and CSS exec patterns in `<style>` blocks / `style=""` attrs (`expression(`, `-moz-binding`, `behavior:`, `url(javascript:…)`, `@import url(javascript:…)`). Byte-identical to the control-panel `ViewerPageService` sanitizer (cross-service drift test pins the contract).

### 7. remote-falcon-mongo-backup
| | |
|---|---|
| **Purpose** | Scheduled MongoDB dumps pushed to DigitalOcean Spaces (S3-compatible) |
| **Stack** | Quarkus, Java 21 native image |
| **Container port** | 8080 |
| **Replicas** | 1 |
| **Resources** | req 128Mi / 25m → lim 750Mi / 200m |
| **Ingress** | Host `remotefalcon.com`, path prefix `/remote-falcon-mongo-backup` (forwarded headers enabled — used to trigger backups manually) |
| **Health probe** | `GET /remote-falcon-mongo-backup/q/health{,/live,/ready}` |
| **Talks to** | MongoDB (read), DigitalOcean Spaces (write) |
| **GH Actions secrets** | `MONGO_URI`, `OTEL_URI`, `DIGITALOCEAN_ACCESS_TOKEN` |
| **In-cluster secrets** | `mongodb-connection` (`MONGO_URI`), `do-s3` (`AWS_ACCESS_KEY_ID`, `AWS_REGION`, `AWS_SECRET_ACCESS_KEY`), `mongo-backup-auth-token` (`BACKUP_AUTH_TOKEN`) |

### 8. remote-falcon-account-archive
| | |
|---|---|
| **Purpose** | Archives stale / inactive show accounts out of the live Mongo collections |
| **Stack** | Quarkus, Java 21 native image |
| **Container port** | 8080 |
| **Replicas** | 1 |
| **Resources** | req 64Mi / 10m → lim 384Mi / 100m |
| **Ingress** | none — internal Service only (`ClusterIP` on 8080, no Ingress resource) |
| **Health probe** | `GET /remote-falcon-account-archive/q/health{,/live,/ready}` |
| **Talks to** | MongoDB |
| **GH Actions secrets** | `MONGO_URI`, `OTEL_URI`, `DIGITALOCEAN_ACCESS_TOKEN` |
| **In-cluster secret** | `mongodb-connection` — key: `MONGO_URI` |

---

## Adjacent repos in the Remote-Falcon org

These repos do not deploy to the production cluster on their own, but they ship code that the production services depend on, that customers run, or that operators reach for during deployment / load testing / triage.

### Build-time dependency

#### remote-falcon-library
| | |
|---|---|
| **Purpose** | Shared MongoDB document/entity models, enums, and notification types — the canonical schema for `Show`, `Wattson`, `Notification`, etc. |
| **Stack** | Maven, Java 17 bytecode target (builds on JDK 21 — `lombok 1.18.34` override unblocks the JDK-21 compiler; #119 removed the separate temurin-17 build stages), Spring Data MongoDB **and** Quarkus Panache (dual-stack: parallel `documents/*.java` and `quarkus/entity/*.java` packages cover the same types) |
| **Distribution** | JitPack — `com.github.Remote-Falcon:remote-falcon-library:<git-sha>` |
| **Currently pinned at** | `a5703a28fe` (2025-09-19, "Add Wattson entity for MongoDB integration") — current `master` HEAD; all 5 Java services are on this same SHA |
| **Consumed by** | `control-panel` (pom), `external-api` (pom), `viewer` (gradle), `plugins-api` (gradle), `account-archive` (gradle) — **5 of the 8 services** |
| **CI / tests** | None. No `src/test`, no `.github/workflows`. JitPack rebuilds on demand when a service resolves a new SHA. |
| **Note** | Schema changes here ripple to 5 services. Bumping the SHA in one service without the others risks Mongo document drift, with no contract test guarding against it. |

### Cluster-touching out-of-tree

#### remote-falcon-data (private)
A grab-bag repo: load tests, kind-cluster scripts for local dev, and **two manually-applied k8s resources**:

- `k8s/datadog-agent.yaml` — `DatadogAgent` CRD (operator-managed, `datadoghq.com/v2alpha1`). Targets namespaces `remote-falcon` and `default`, env tag `local`, Java auto-instrumentation. **Requires the Datadog Operator** and a pre-existing `datadog-secret/api-key` Secret in-cluster.
- `k8s/viewer-secret.yml` — `Opaque` Secret with keys `jwt-viewer` and `mongo-uri`. **The committed values are dev-template only** (decode to `host.docker.internal`). Replace with prod values before applying.

Also includes `kind/` (kind-cluster bring-up scripts for Mac/Windows), `k6/` (k6 load scripts), `mk-load-test.sh`, a JMeter project, and a CSV of test shows. No CI in this repo. Apply manually with `kubectl apply -f` after the cluster has the Datadog Operator installed. Last commit 2025-01-25.

#### remote-falcon-viewer-quarkus (private)
Experimental Quarkus rewrite of the viewer API. Has its own `Dockerfile`, `k8s/manifest.yml`, and `Build and Release` workflow — but:

- Workflow is **`workflow_dispatch` only** (no auto-deploy on push).
- Targets a **different DigitalOcean cluster**, not the production one.
- One auto-generated test file (`ExampleResourceTest.java`); no real coverage.
- Last commit 2025-02-19; commit messages read as exploratory.

**Verdict:** dormant spike. Confirm with the prior maintainer before standing it up; safe to ignore for the production bring-up.

### Customer-facing artifacts

These ship code that runs *outside* the production cluster — on FPP show controllers, in viewer browsers, or as customer-installed tooling. A regression breaks production for end users, but no CI / no in-cluster deploy.

#### remote-falcon-plugin
| | |
|---|---|
| **Purpose** | FPP (Falcon Player) plugin customers install on their show controllers. Talks to `plugins-api`; drives playlist sync and viewer-control modes. |
| **Stack** | PHP (`remote_falcon_listener.php`, 655 LOC), HTML/JS UI (`remote_falcon_ui.html`, 318 LOC + `js/remote_falcon_core.js`, `js/remote_falcon_ui.js`), shell (`fpp_install.sh`, `pre/postStart.sh`, `pre/postStop.sh`) |
| **Distribution** | FPP plugin manifest at `https://raw.githubusercontent.com/remote-falcon/remote-falcon-plugin/master/pluginInfo.json` — customers pull whatever is on `master`. |
| **Tests / CI** | None. |
| **Last commit** | 2026-01-02 (active) |
| **Risk** | The wire format between this plugin and `plugins-api` is the only undocumented contract in the stack — and customers run *whatever version they last installed*. There is no plugin-version pinning on the API side. |

#### remote-falcon-viewer-page-js
| | |
|---|---|
| **Purpose** | JS scripts (snow effect, Christmas/Halloween/Thanksgiving/custom countdowns, dynamic menu) that show owners drop into their viewer pages. |
| **Stack** | Plain JS — repo rules require non-minified, no arguments, null-checked element access (CDN-served, statically loaded). |
| **Distribution** | Served as static files from `master`; manifest in `scripts.json` (6 scripts). |
| **Tests / CI** | None. |
| **Last commit** | 2026-01-29 (active) |
| **Risk** | Runs in every public viewer's browser. A regression breaks every show using the affected script with no rollback path other than reverting on `master`. |

#### remote-falcon-page-templates
| | |
|---|---|
| **Purpose** | Default viewer-page HTML templates offered when a show owner creates a new page (`the-og`, `lumos-light-show`, `purple-halloween`, `red-and-white`, `on-air`, `dynamic-menu`). |
| **Stack** | Static HTML. |
| **Distribution** | Read by `control-panel` when seeding a new viewer page. |
| **Tests / CI** | None. |
| **Last commit** | 2025-10-28 |

#### remote-falcon-maintenance-mode (private)
| | |
|---|---|
| **Purpose** | Static HTML page served when the stack is in maintenance. |
| **Stack** | One `index.html` + a background image. |
| **Distribution** | Mechanism not committed in this repo — likely pointed at by the ingress when a maintenance switch flips. |
| **Last commit** | 2025-12-26 |

### Operator / tooling

#### remote-falcon-deployment-wizard (private) — **NOT YET PUBLISHED 2026-04-27**
> In-development; not currently shipping to customers. Listed here so it's tracked when it does ship.

| | |
|---|---|
| **Purpose** | Customer-installable one-click deployer — Node/Express + WebSocket UI on `localhost:3030` that walks a user through a Docker / DigitalOcean deployment. |
| **Stack** | Node, Express 4, `ws`. Frontend in `wizard/index.html`. Has its own `Dockerfile.local` plus three compose files (`docker-compose.yaml`, `docker-compose.local.yml`, `docker-compose-test.yaml`) and `deploy.sh` / `redeploy.sh`. Launched via `run-wizard.sh` (Mac/Linux) or `run-wizard.bat` (Windows). |
| **Tests / CI** | None. |
| **Last commit** | 2025-10-16 |
| **Risk (when published)** | Runs on customer machines and provisions cloud resources on their account. Bugs here turn into customer-support tickets, not pages — but they still spend the customer's money. |

#### remote-falcon-deployment-electron (private)
**Empty repo** — only `LICENSE` + `.gitignore`. "Initial commit" 2025-10-17. Likely placeholder for a future Electron wrapper around the deployment wizard.

#### remote-falcon-load-tests (private)
k6 load tests targeting the viewer API (`viewer/viewer-graphql-smoke.js`) plus Node helper scripts (`check-missing-sequences.js`, `verify-data-integrity.js`, `update-preferences.js`, `verify-with-groups.js`) using the official `mongodb` driver. `random-shows-2025.json` provides test data; `load-test-results.txt` is committed output. No CI; run manually. Last commit 2025-10-01. Distinct from the older k6 / JMeter material in `remote-falcon-data`.

#### developer-files
Public companion repo to <https://docs.remotefalcon.com/docs/developer-docs/welcome> — a `do-ubuntu-droplet/` bring-up directory and a `local-docker-compose/` example. Useful for developers spinning up their own stack. Last commit 2025-11-28.

#### remote-falcon-mcp
**Empty repo** — only `LICENSE` + a 45-byte `README.md`. 2025-08-26 placeholder for a future MCP server. Nothing to deploy.

#### remote-falcon-mobile (private) — **ARCHIVED 2026-04-27**
> Repo archived; not currently maintained. Listed here for historical context so future-you doesn't wonder why a grayed-out repo with this name appears in the org.

Expo / React Native app (Expo Router, Apollo Client, Redux Toolkit, RN Paper). ~23 `.tsx` files in `app/`. Pre-build artifacts (`android/`, `ios/`) committed; distributed via EAS (`eas.json`). Not a server-side concern. Last commit 2025-04-14.

#### remote-falcon-issue-tracker
Tiny static site (`index.html` + `main.js`) plus an `external-api-sample/` folder containing `generate-jwt.php` and a sample HTML — appears to be a demo/scaffold for partners integrating against `external-api`. Last commit 2024-11-15 (oldest of the bunch).

#### 2025-project (private)
Empty remote — clones with `warning: You appear to have cloned an empty repository`. Placeholder.

---

## Cluster prerequisites (fresh bring-up checklist)

1. **DigitalOcean Kubernetes cluster** at the ID above (or update workflows if you create a new one — see "Migrating cluster IDs" below).
2. **DNS:** `remotefalcon.com` and `*.remotefalcon.com` → ingress LB.
3. **nginx ingress controller** installed: `helm install ingress-nginx ingress-nginx --repo https://kubernetes.github.io/ingress-nginx --version 4.15.1 -n ingress-nginx --create-namespace -f ops/k8s/ingress-nginx/values.yaml` (see [`ops/k8s/ingress-nginx/README.md`](../ops/k8s/ingress-nginx/README.md)).
4. **kube-prometheus-stack** installed in `monitoring` with helm release name `prometheus` (current cluster). ServiceMonitors need the label `release: prometheus` to be scraped.
5. **Datadog Operator** — **NOT installed on the current cluster** (verified 2026-04-27). The original bring-up step would have installed it, created `datadog-secret` with key `api-key`, then applied `remote-falcon-data/k8s/datadog-agent.yaml`. Per [OBSERVABILITY-PLAN.md](OBSERVABILITY-PLAN.md) the cluster will move to Grafana Cloud + PostHog instead; **do not** install Datadog as part of a fresh bring-up. The `ad.datadoghq.com/...` annotations on `viewer` and `plugins-api` manifests are inert without the operator and can be removed during the observability rollout.
6. **Namespace `remote-falcon`** created (each service's manifest also creates it idempotently).
7. **GHCR image pull secret** `remote-falcon-ghcr` created in the `remote-falcon` namespace.
8. **In-cluster Secrets** populated (see [Secrets matrix](#secrets-matrix) below).
9. **GitHub Actions secrets** populated on each repo (see [Secrets matrix](#secrets-matrix)).
10. Trigger workflows — the [`deploy-all.sh`](deploy-all.sh) script orchestrates this.

---

## Secrets matrix

### Kubernetes Secrets (in `remote-falcon` namespace)

| Secret name | Keys | Consumed by |
|---|---|---|
| `mongodb-connection` | `MONGO_URI` | viewer, plugins-api, account-archive, mongo-backup, `mongo-metrics-exporter` ([`ops/k8s/mongo-metrics/`](../ops/k8s/mongo-metrics/)) |
| `remote-falcon-control-panel` | `mongo-uri`, `github-pat`, `sendgrid-key`, `jwt-user`, `client-header`, `s3-endpoint`, `s3-accessKey`, `s3-secretKey`, `wattson-key`, `openai-model`, `max-output-tokens` | control-panel |
| `remote-falcon-external-api` | `mongo-uri` | external-api |
| `do-s3` | `AWS_ACCESS_KEY_ID`, `AWS_REGION`, `AWS_SECRET_ACCESS_KEY` | mongo-backup |
| `mongo-backup-auth-token` | `BACKUP_AUTH_TOKEN` | mongo-backup |
| `remote-falcon-ghcr` | `.dockerconfigjson` | (image pull, all services). **Expires 2026-10-23 01:15 UTC** (Thu Oct 22, 9:15pm EDT). See [GHCR pull secret](#ghcr-pull-secret) below. |
| `datadog-secret` | `api-key` | Datadog agent |

### GitHub Actions Secrets (per repo)

| Secret | Repos that need it |
|---|---|
| `DIGITALOCEAN_ACCESS_TOKEN` | **all 7 deployed services** (used to fetch kubeconfig at deploy time) |
| `MONGO_URI` | viewer, plugins-api, account-archive, mongo-backup |
| `OTEL_URI` | account-archive, mongo-backup *(viewer / plugins-api hardcode empty)* |
| `VIEWER_JWT_KEY` | ui |
| `PROTOMAPS_API_KEY` | ui |
| `PUBLIC_POSTHOG_KEY` | ui; control-panel reads the same value at runtime as `POSTHOG_API_KEY` (optional env, with optional `POSTHOG_HOST`) for the server-side email-consent scrub (PRD-013) — absent = silent no-op, so self-host needs nothing |
| `GA_TRACKING_ID` | ui |
| `MIXPANEL_KEY` | ui |
| `CLARITY_PROJECT_ID` | ui |
| `GITHUB_TOKEN` | (auto, for GHCR push) |

> **Heads-up:** `MONGO_URI` and the UI's third-party keys are **baked into the image at build time** (Docker build-args / Vite env). Rotating any of them requires a fresh build — restarting pods is not enough.

### GHCR pull secret

`remote-falcon-ghcr` is created by hand (no workflow manages it). As of 2026-10-13 it holds a **classic PAT** (`ghp_` prefix) for GitHub user `mshorts`, scope `read:packages` only, **expiring 2026-10-23 01:15:11 UTC** (Thu Oct 22, 9:15pm EDT). The Secret was last applied 2026-07-25 01:15Z, so this is a 90-day token.

When it expires, running pods keep running (images are cached on their nodes), but **every new image pull fails with `ImagePullBackOff`**: every deploy (each one pulls a new SHA), every pod rescheduled to a node without the image, and every node the autoscaler adds. That is a deploy outage and a scale-out outage during peak season.

Rotate before it expires, with an expiry past the season (Feb 2027 or later):

```sh
# 1. github.com/settings/tokens → classic token, scope read:packages only.
# 2. Apply without the token touching shell history or disk:
read -rs NEW_PAT
kubectl -n remote-falcon create secret docker-registry remote-falcon-ghcr \
  --docker-server=ghcr.io --docker-username=mshorts --docker-password="$NEW_PAT" \
  --dry-run=client -o yaml | kubectl apply -f -
unset NEW_PAT
```

Check the expiry of whatever is in the Secret now (prints the date, never the token):

```sh
kubectl -n remote-falcon get secret remote-falcon-ghcr -o jsonpath='{.data.\.dockerconfigjson}' \
  | base64 -d | jq -r '.auths["ghcr.io"].password // (.auths["ghcr.io"].auth | @base64d | split(":")[1])' \
  | sed 's/^/header = "Authorization: token /; s/$/"/' \
  | curl -sI --config - https://api.github.com/user \
  | grep -iE '^(HTTP|github-authentication-token-expiration|x-oauth-scopes)'
```

Longer term (Appendix D P2-6): mirror images to DOCR, which the cluster can pull from without a user PAT.

---

## Season knobs

Every capacity setting that changes with the season, and where to turn it. Profiles live in [`ops/season/profile.conf`](../ops/season/profile.conf) (`off-season`, `season`, `peak`); `ops/season/resolve.sh` turns a profile into per-service values and `ops/season/resolve.test.sh` runs in the `deploy-freeze` job on every PR and push. `off-season` is exactly the sizes deploy.yml hard-coded before the profiles existed.

**Calendar.** `season` is active from R1 (Mon Nov 16). `peak` goes on Mon Dec 14 morning, together with the DB standbys. Back to `season` once peak is over (Mon Jan 4, 2027), and `off-season` on Thu Jan 7, after the Jan 5-7 drop-off in last season's stats. The checked-in `active` line is `season`.

**Switching profile.** The file's `active` line is what every deploy uses, push or dispatch. To change profile: edit `active`, merge, then redeploy the services whose rows differ (a profile-only change touches no service path, so the merge itself deploys nothing):

```sh
gh workflow run deploy.yml --ref main -f service=viewer         # one at a time: deploy.yml cancels queued dispatches
gh workflow run deploy.yml --ref main -f service=plugins-api
gh workflow run deploy.yml --ref main -f service=external-api
cd ops/k8s/ingress-nginx && ./apply.sh && ./apply.sh apply      # ingress is not in CI
```

`-f profile=<name>` on a dispatch overrides `active` for that run only and logs a warning, because the next deploy without it goes back to `active`. Use it to try a profile, not to run a season on.

| Knob | Where set | off-season | season | peak |
|---|---|---|---|---|
| viewer HPA min-max | `profile.conf` -> deploy.yml -> HPA | 2-4 | 2-20 | 4-20 |
| plugins-api HPA min-max | `profile.conf` -> deploy.yml -> HPA | 2-4 | 3-8 | 3-8 |
| external-api HPA min-max | `profile.conf` -> deploy.yml -> HPA | 2-4 | 2-6 | 2-6 |
| control-panel HPA min-max | `profile.conf` -> deploy.yml -> HPA | 2-4 | 2-4 | 2-4 |
| ui / mongo-backup / account-archive replicas | `profile.conf` -> deploy.yml | 2 / 1 / 1 | same | same |
| Requests and limits (all services) | `profile.conf` -> deploy.yml | see `profile.conf` | same | same |
| ingress-nginx controller replicas | `profile.conf` -> `ops/k8s/ingress-nginx/apply.sh` (by hand) | 2 fixed, no HPA | HPA 2-6, CPU 70% | HPA 3-6, CPU 70% |
| Node pool autoscaler min-max | `doctl kubernetes cluster node-pool update` (by hand) | 3-5 | 3-8 | 3-8 (optional min 5 with the standbys) |
| DB standbys | DO console / `doctl` (by hand) | none | none | 2 (optional) |
| control-panel Mongo pool / timeouts | env `RF_MONGO_*` on the Deployment (property `rf.mongo.*`), read at startup | pool 10 (min 2), wait 2s, read 10s, select 3s, connect 3s | same | same |
| control-panel scheduled-job Mongo client | env `MONGO_MAINTENANCE_SOCKET_READ_TIMEOUT_MS` (min 60000), `MONGO_MAINTENANCE_MAX_POOL_SIZE` | pool 3, read 120s | same | same |
| external-api Mongo pool / timeouts | env `RF_MONGO_*` (property `rf.mongo.*`), read at startup | pool 10 (min 2), wait 2s, read 10s, select 3s, connect 3s | same | same |
| viewer / plugins-api Mongo pool / timeouts | env `QUARKUS_MONGODB_MAX_POOL_SIZE`, `_MIN_POOL_SIZE`, `_READ_TIMEOUT`, `_CONNECT_TIMEOUT`, `_SERVER_SELECTION_TIMEOUT`; pool wait `REMOTEFALCON_MONGODB_WAIT_QUEUE_TIMEOUT` | pool 15 (min 2), wait 1s, read 8s, select 2s, connect 2s | same | same |
| viewer / plugins-api worker threads | env `QUARKUS_THREAD_POOL_MAX_THREADS` | 48 | same | same |
| plugins-api per-token rate limit | env `PLUGINS_RATE_LIMIT_MODE` (`off`/`log`/`enforce`) in `apps/plugins-api/k8s/manifest.yml`; limits `PLUGINS_API_RATE_LIMIT_{POLL,SYNC,OTHER}_{PER_MINUTE,BURST}` | `log`; poll 120/min burst 30, sync 6/min burst 3, other 60/min burst 30 | `log` (switch to `enforce` once the `RATE_LIMIT` lines look right) | same as season |
| viewer serve-stale getShow | env `VIEWER_SERVE_STALE_ENABLED`, `_FRESH_MS`, `_MAX_AGE_MS`, `_MAX_ENTRIES` | off (fresh 2s, max age 120s, 5000 shows) | off until validated, then on | on |
| Mongo circuit breaker (viewer, plugins-api) | env `MONGO_CIRCUIT_BREAKER_ENABLED`, `_REQUEST_VOLUME`, `_FAILURE_RATIO`, `_DELAY_MS`, `_SUCCESS_THRESHOLD` | off (20 calls, 50%, 10s open, 3 to close) | off until validated, then on | on |

`RF_MONGO_*` names: `SERVER_SELECTION_TIMEOUT_MS`, `CONNECT_TIMEOUT_MS`, `SOCKET_READ_TIMEOUT_MS`, `MAX_POOL_SIZE`, `MIN_POOL_SIZE`, `MAX_WAIT_TIME_MS` (integers, ms). A bad value (non-number, max pool below 1, min above max) fails startup, so the rollout stops on the old pods.

**Runtime vs build time (native images).** All the env knobs above take effect on a pod restart, no rebuild:

- Spring (control-panel, external-api): `MongoConfig` reads `rf.mongo.*` from the `Environment` inside its unconditional `@Bean`, at runtime. Never gate it with `@Conditional` (native images evaluate conditions at build time, issue #160).
- Quarkus 3.17.7: `quarkus.mongodb.*` pool and timeout properties belong to `MongodbConfig`, and `quarkus.thread-pool.*` to `ThreadPoolConfig`; both are `@ConfigRoot(phase = RUN_TIME)` (checked in the 3.17.7 jars), so env overrides apply in native. `remotefalcon.mongodb.wait-queue-timeout` is a `@ConfigProperty` read when `MongoClientTuning` is created, also runtime. Build-time fixed, so env does nothing: `quarkus.mongodb.health.enabled` and `quarkus.mongodb.metrics.enabled`.
- Setting env: add it to the container `env:` in `apps/<svc>/k8s/manifest.yml` (checked in, applied by the next deploy). `kubectl set env` works in an emergency but is a hand change the next deploy does not know about.

**Connection budget.** Every extra pod opens its own pool. At the season and peak maxima (the same ceilings) that is viewer 20 x 15 + plugins-api 8 x 15 + control-panel 4 x 10 + external-api 6 x 10 = 520 connections plus mongo-backup/account-archive. Check that against the DB tier's connection limit before the first `season` deploy (R1), not just before peak, and lower `QUARKUS_MONGODB_MAX_POOL_SIZE` on the viewer if the HPA could exceed it.

---

## Deploy freeze

US light shows run about 5pm to 2am ET, and the busiest nights are Friday through Sunday from November on. A bad deploy or a mid-show resize during that window is what turned the 2026-10-12 DB stall into an outage (Season Capacity Plan 2026, Appendix D §5).

**Policy (every season):**

- **Oct 30 through Jan 1:** no deploys from **Fri 3pm ET to Mon 9am ET**.
- **Nov 26 through Jan 1:** also no deploys **after 3pm ET on any day**.
- **Dec 18 through Dec 26:** no deploys **at any hour** (holiday full-day freeze).
- **Hotfixes** go through `workflow_dispatch` with a named reason, viewer/plugins-api only, and never 6pm to 10pm ET.
- **Never during show hours (5pm to 2am ET), any time of year:** DB or cluster resizes, node-pool changes, DOKS upgrades.
- Keep the DO Mongo and DOKS maintenance windows out of show hours (target ~10:00 UTC).

**Enforcement:** the `deploy-freeze` job at the top of [`deploy.yml`](../.github/workflows/deploy.yml) runs [`.github/scripts/deploy-freeze.sh`](../.github/scripts/deploy-freeze.sh) on every push to `main`. Inside a frozen window it fails, which blocks the `deploy` job (merges still build and push images; nothing rolls out). The window math uses `TZ=America/New_York`, so EDT/EST is handled, and it's judged on the ET calendar date. `workflow_dispatch` is not checked; that is the hotfix path:

```sh
gh workflow run deploy.yml --ref main -f service=<svc>
```

A merge blocked by the freeze is not retried automatically. Re-dispatch it once the window opens, the same way as any path-gated deploy.

The job also self-tests the window logic on every run (`.github/scripts/deploy-freeze.test.sh`, fixed UTC instants across the DST change and around the holiday window's edges). Every window lives in the `FREEZE_WINDOWS` data block at the top of the script, one line each: kind (`weekend`, `evening` or `allday`), first and last MMDD (inclusive, ET date, may wrap the new year) and a label. Change a date there and the matching tests together.

The season starts Fri Oct 30 so the guard covers Halloween weekend (Sat Oct 31 2026).

---

## Migrating clusters

This repo is public, so it never commits DigitalOcean resource IDs (cluster, node pool, database) or database hostnames. Everything refers to resources **by name** and resolves the ID at run time:

- Workflows set `CLUSTER_NAME: remote-falcon` and run `doctl kubernetes cluster kubeconfig save ... ${{ env.CLUSTER_NAME }}` (doctl accepts a name or an ID).
- `ops/do-monitoring/apply.py` and `ops/season/gate.py` look up the cluster and the `remote-falcon-mongo` database by name through the DO API.
- Docs use `doctl kubernetes cluster get remote-falcon` / `doctl databases list` instead of literal IDs.

A new cluster with the same name needs no repo change. A different name means changing `CLUSTER_NAME` in the workflows (`git grep -n CLUSTER_NAME .github/workflows/`) and `cluster_name` in `ops/do-monitoring/alerts.yml`.

---

## Bring-up order

For a clean cluster, deploy in this order so backends are ready when the UI lands:

1. Backends in any order: `remote-falcon-control-panel`, `remote-falcon-viewer`, `remote-falcon-plugins-api`, `remote-falcon-external-api`, `remote-falcon-mongo-backup`, `remote-falcon-account-archive`
2. `remote-falcon-ui` (calls into the backends — deploy last so it gets a healthy stack)

`deploy-all.sh` triggers in this order by default.

---

## Local development stack

For end-to-end work without DigitalOcean / GitHub Actions, the repo ships a Docker Compose stack that mirrors the prod ingress paths so UI <-> API URLs are identical to production.

**See also:** [TESTING.md](TESTING.md) — full test-coverage audit and improvement roadmap across all 8 services.

**Files:**
- [docker-compose.dev.yml](docker-compose.dev.yml) — stack definition (8 services + Mongo + nginx)
- [dev-nginx.conf](dev-nginx.conf) — reverse-proxy config matching the prod nginx-ingress rules
- [.env.dev.example](.env.dev.example) — secret template (copy to `.env.dev`)
- [dev-up.sh](dev-up.sh) — wrapper for `up / down / logs / rebuild / health / shell / nuke`

**Quick start:**
```bash
./dev-up.sh up        # bootstraps .env.dev, builds, brings up the stack
./dev-up.sh health    # smoke-test every service
./dev-up.sh logs ui   # tail one service
./dev-up.sh rebuild viewer   # rebuild + restart one service
./dev-up.sh down      # stop, keep mongo data
./dev-up.sh nuke      # stop + drop mongo volume (destructive)
```

**Endpoints:**
- All-in-one (browser): `http://localhost:8080` — same paths as prod
- Mongo: `mongodb://localhost:27017/remote-falcon`
- Direct service ports (bypass nginx): control-panel 8081, viewer 8082, plugins-api 8083, external-api 8084, mongo-backup 8085, account-archive 8086, gateway 8087, ui 3000

**Caveats:**
- **Dev uses JVM, not native.** Each service has a `Dockerfile.dev` (JVM jar / Quarkus fast-jar) alongside its prod `Dockerfile` (GraalVM native). The local Compose stack builds the `.dev` variants; build time per service is ~1-3 min. Stack-wide initial build is ~5-8 min in core mode, ~10-15 min in platform mode. Native builds remain canonical for CI/prod deploys. See `ops/README.md` for the dev/prod build contract.
- **`MONGO_URI` is baked into the Quarkus native images at build time** via Docker build-args. The compose file passes `mongodb://mongo:27017/remote-falcon` so service-to-service DNS works inside the docker network. To repoint, change the compose build-args and rebuild — restarting alone won't help.
- **No Datadog / OpenTelemetry / ServiceMonitor** in the dev stack. Those run in prod via the `remote-falcon-data` repo and `kube-prometheus-stack` — out of scope for local.
- **Optional secrets** (SendGrid, OpenAI/Wattson, Google Maps, S3 backup, etc.) default to empty in `.env.dev.example`. The corresponding features just won't work in dev unless you fill them in.

**Faster per-service iteration:** for tight inner-loop work on one service, run that service natively (e.g. `./gradlew quarkusDev` for Quarkus, `npm run dev` for the UI) and have it talk to the dockerized Mongo at `localhost:27017`. Skips the native-image build entirely.
