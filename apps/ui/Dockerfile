# Step 1: Create the build artifacts
FROM node:22.14.0-alpine AS build
WORKDIR /app
ENV PATH /app/node_modules/.bin:$PATH
COPY package.json ./
COPY package-lock.json ./
# .npmrc carries legacy-peer-deps=true (MUI v5 pins @types/react@17 vs RTL v16
# strict peer of @types/react@^18). Must be present before `npm ci` or it
# fails ERESOLVE under modern npm strictness.
COPY .npmrc ./
RUN npm ci --silent

COPY . ./

ARG HOST_ENV
ARG VERSION
ARG CONTROL_PANEL_API
ARG VIEWER_API
# Public shows map basemap (PRD Public-Show-Map). PROTOMAPS_API_KEY selects
# the hosted api.protomaps.com tiles (v1, non-commercial). MAP_STYLE_LIGHT/
# MAP_STYLE_DARK override with complete MapLibre style URLs — the future
# self-hosted Protomaps/R2 switch, no code changes needed (FR-35).
ARG PROTOMAPS_API_KEY
ARG MAP_STYLE_LIGHT
ARG MAP_STYLE_DARK
ARG PUBLIC_POSTHOG_KEY
ARG HOSTNAME_PARTS
ARG SWAP_CP
ARG VIEWER_PAGE_SUBDOMAIN
# Subdomain-mode control-panel label (issue #151). Blank => 'controlpanel'
# (SaaS default). Self-hosters serving the control panel on a different label
# (e.g. control.example.com) set this to that label; every other first label is
# then a show name, served at <show>.example.com with no path and no wildcard.
ARG CONTROL_PANEL_SUBDOMAIN
# 'true' for self-host builds (ops/self-host sets it). Show links (dashboard,
# QR code, map) are then built from the browser's own host instead of
# remotefalcon.com. Blank for SaaS.
ARG SELF_HOSTED
# Path-routed self-host (issue #151). Both set => control panel at
# VITE_CONTROL_HOST, viewers at VITE_VIEWER_HOST/<show>. Blank => subdomain mode.
ARG CONTROL_HOST
ARG VIEWER_HOST
ARG GITHUB_JS_PATH
ARG CDN_JS_PATH

ARG SOCIAL_META

# hog (PostHog CLI) auth for source-map upload (Obs-4 follow-up).
# Mirrored from the POSTHOG_API_KEY org secret in deploy.yml. Empty for
# local builds — the build skips the upload step in that case. The upload
# runs inside docker build, where the job's OIDC token doesn't reach, so it
# still uses a personal API key (error_tracking:write).
ARG HOG_PERSONAL_API_KEY

ENV VITE_HOST_ENV=$HOST_ENV
ENV VITE_VERSION=$VERSION
ENV VITE_CONTROL_PANEL_API=$CONTROL_PANEL_API
ENV VITE_VIEWER_API=$VIEWER_API
ENV VITE_PROTOMAPS_API_KEY=$PROTOMAPS_API_KEY
ENV VITE_MAP_STYLE_LIGHT=$MAP_STYLE_LIGHT
ENV VITE_MAP_STYLE_DARK=$MAP_STYLE_DARK
ENV VITE_PUBLIC_POSTHOG_KEY=$PUBLIC_POSTHOG_KEY
ENV VITE_HOSTNAME_PARTS=$HOSTNAME_PARTS
ENV VITE_SWAP_CP=$SWAP_CP
ENV VITE_VIEWER_PAGE_SUBDOMAIN=$VIEWER_PAGE_SUBDOMAIN
ENV VITE_CONTROL_PANEL_SUBDOMAIN=$CONTROL_PANEL_SUBDOMAIN
ENV VITE_SELF_HOSTED=$SELF_HOSTED
ENV VITE_CONTROL_HOST=$CONTROL_HOST
ENV VITE_VIEWER_HOST=$VIEWER_HOST
ENV VITE_GITHUB_JS_PATH=$GITHUB_JS_PATH
ENV VITE_CDN_JS_PATH=$CDN_JS_PATH

# hog reads these three vars from env. Project ID matches the
# org's PostHog project (also referenced in ops/posthog-alerts/,
# ops/posthog-dashboards/, ops/k8s/posthog-daily-digest/).
ENV HOG_HOST=https://us.posthog.com
ENV HOG_PROJECT_ID=425428
ENV HOG_PERSONAL_API_KEY=$HOG_PERSONAL_API_KEY

ARG VITE_SOCIAL_META=$SOCIAL_META

# Build, then inject + upload source maps so PostHog Error Tracking
# can symbolicate mangled stack traces (the SDK registers $release =
# VITE_VERSION at init time; this upload tags the maps with the
# matching --release-name). Maps are stripped from the runtime image
# before stage 2 copies dist, so they never serve publicly.
RUN npm run build && \
    if [ -n "$HOG_PERSONAL_API_KEY" ]; then \
      echo "Uploading source maps to PostHog (release: $VERSION)..." && \
      hog error-tracking inject ./dist -o text && \
      hog error-tracking upload ./dist --kind js --release-name "$VERSION" -o text; \
    else \
      echo "HOG_PERSONAL_API_KEY not set; skipping source-map upload (local build?)"; \
    fi && \
    find ./dist -name "*.map" -type f -exec rm -- {} +

# Step 2: Create the compact production image
FROM node:22.14.0-alpine AS production
WORKDIR /app
COPY --from=build /app/dist ./dist
COPY --from=build /app/serve.json ./serve.json
RUN npm install serve -g --silent

EXPOSE 3000

# start the web server
#
# -L (--no-request-logging): `serve`'s access log was 3.4M lines/week —
# 84% of ALL logs the platform shipped to PostHog (measured 2026-08-10),
# and it drowned everything else: real backend errors were 0.007% of the
# stream. It was also undiagnosable by construction:
#   * the client IP is always the ingress (10.150.0.243), never the real
#     caller, so you can't attribute or rate-limit anything;
#   * the request line carries no status code — `Returned 200 in 1 ms` is
#     a SEPARATE line, so a request and its outcome can't be correlated;
#   * ~242k lines/week are just the kubelet hitting /health.json every 10s.
# KNOWN GAP, accepted deliberately: -L silences BOTH serve log lines, so
# the `Returned <status> in Nms` line goes too and the UI now emits no HTTP
# status signal at all. There is no replacement today — the collector's
# filelog only tails /var/log/pods/remote-falcon_*, and ingress-nginx runs
# in its own namespace, so ingress access logs are NOT collected. Wiring
# that up is the real fix and is tracked in docs/observability/
# alerts-inventory.md ("Not yet covered").
#
# Judged worth it because the status line was nearly unusable on its own:
# it carries no path and no request correlation, so a 404 told you only
# that *something* 404'd. Frontend breakage still surfaces through PostHog
# Error Tracking and the post-deploy error-rate check in
# ops/release-validation/check.py, neither of which depends on these logs.
CMD ["serve", "-s", "/app/dist", "-c", "/app/serve.json", "-L"]
