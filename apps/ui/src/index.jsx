import React from 'react';

import { ApolloClient, InMemoryCache, ApolloProvider, createHttpLink, ApolloLink } from '@apollo/client';
import { setContext } from '@apollo/client/link/context';
import { MultiAPILink } from '@habx/apollo-multi-endpoint-link';
import posthog from 'posthog-js';
import { PostHogProvider } from 'posthog-js/react';
import { createRoot } from 'react-dom/client';
import { ErrorBoundary } from 'react-error-boundary';
import { Provider } from 'react-redux';
import { BrowserRouter } from 'react-router-dom';

import App from './App';
import { ConfigProvider } from './contexts/ConfigContext';
import { buildPosthogOptions } from './utils/analytics/posthogOptions';
import { getRouterBasename, isExternalViewer } from './utils/route-guard/helpers/helpers';
import { installDomMutationGuard } from './utils/viewerTranslateGuard';
import reportWebVitals from './reportWebVitals';
import * as serviceWorker from './serviceWorker';
import { store } from './store';

import './assets/scss/style.scss';
import { Environments } from './utils/enum';

// Required VITE_* env vars: bundle is broken without these. Surfaces
// build-time misconfiguration as a loud console error rather than a silent
// runtime degrade. See docs/PHASE-C-KICKOFF.md § 7 (item C8).
const REQUIRED_ENV = [
  'VITE_CONTROL_PANEL_API',
  'VITE_VIEWER_API',
  'VITE_HOSTNAME_PARTS'
];

const missingEnv = REQUIRED_ENV.filter((key) => {
  const value = import.meta.env[key];
  return value === undefined || value === '' || value === 'undefined';
});

if (missingEnv.length > 0) {
  const message =
    `Remote Falcon UI: required build-time env vars are missing or empty: ${missingEnv.join(', ')}. ` +
    'The bundle was built without these values, which means the workflow ' +
    "is missing the corresponding secrets or the build-args weren't passed. " +
    'Check the GitHub Actions deploy workflow + org-level secret access.';
  // eslint-disable-next-line no-console
  console.error(message);
  // Throw: prevents the React tree from mounting against a broken config.
  // Browser surfaces the error; ops sees it in PostHog error tracking.
  throw new Error(message);
}

// Same-origin PostHog ingest via a Cloudflare Worker on
// remotefalcon.com/rf-relay (issue #130). Routing through our own origin
// instead of us.i.posthog.com dodges the ad-blockers / DNS filters that block
// *.posthog.com and were silently dropping ~25-30% of events. The Worker
// proxies /rf-relay/static/* to us-assets and everything else to
// us-proxy-direct (which preserves the real client IP for geo). ui_host stays
// the PostHog host — it only affects links like get_session_replay_url().
// Requires the Worker to be live (see docs/OBSERVABILITY-PLAN.md); reverting
// api_host to https://us.i.posthog.com is the rollback.
// Viewer pages get most automatic capture switched off — see posthogOptions.js
// for what and why. The split is runtime because one bundle serves both the
// apex control panel and every <show>.remotefalcon.com viewer page.
const posthogOptions = buildPosthogOptions({ onViewerPage: isExternalViewer() });

if (import.meta.env.VITE_PUBLIC_POSTHOG_KEY) {
  posthog.init(import.meta.env.VITE_PUBLIC_POSTHOG_KEY, posthogOptions);
  // Tag every event with the build's release so PostHog Error Tracking
  // can match it against source maps uploaded by `posthog-cli sourcemap
  // upload --release-name $VERSION` in the Dockerfile.
  if (import.meta.env.VITE_VERSION) {
    posthog.register({ $release: import.meta.env.VITE_VERSION });
  }
} else {
  posthog.opt_out_capturing?.();
}

// Browser translation used to crash the viewer page to the root boundary's
// "Something went wrong." screen. See viewerTranslateGuard.js. Installed
// before the first render so React's first commit already goes through it.
// The once-per-load event is how we can tell translation is still happening
// now that it no longer shows up as an exception.
if (isExternalViewer()) {
  // index.html declares lang="en" for the control panel. Viewer pages carry
  // the owner's content in whatever language they wrote it, and the declared
  // "en" made Chrome offer English-to-German translation on German shows (the
  // largest group hitting the crash). Without it the browser detects the
  // language from the page text.
  document.documentElement.removeAttribute('lang');
  installDomMutationGuard({
    onSkip: (operation) => posthog.capture?.('viewer_dom_guard_skipped', { operation })
  });
}

// Vite fires `vite:preloadError` when a lazily-imported route chunk fails to
// load — nearly always a visitor whose cached index.html points at an old
// hashed chunk (e.g. index-BE45jv83.js) that 404s after a redeploy. One hard
// reload pulls the current index.html and its chunk names. A sessionStorage
// timestamp guards against an infinite reload loop when a chunk is genuinely
// gone. Without this, the stale-chunk failure falls through to the root
// boundary's "Something went wrong / Reload" — a worse experience for a
// self-healing condition.
window.addEventListener('vite:preloadError', (event) => {
  const RELOAD_KEY = 'rf:last-chunk-reload';
  try {
    const now = Date.now();
    const last = Number(window.sessionStorage.getItem(RELOAD_KEY) || 0);
    // Still failing within 10s of our last reattempt → the chunk is genuinely
    // gone; stop and let the error surface to the boundary instead of looping.
    if (now - last < 10_000) {
      return;
    }
    window.sessionStorage.setItem(RELOAD_KEY, String(now));
  } catch {
    // Storage unavailable (hardened privacy mode). Skip the auto-reload rather
    // than risk a loop we can't guard.
    return;
  }
  event.preventDefault();
  window.location.reload();
});

const link = ApolloLink.from([
  new MultiAPILink({
    endpoints: {
      controlPanel: import.meta.env.VITE_CONTROL_PANEL_API,
      viewer: import.meta.env.VITE_VIEWER_API
    },
    createHttpLink: () => createHttpLink()
  })
]);

const client = new ApolloClient({
  cache: new InMemoryCache({
    addTypename: false
  }),
  // defaultOptions,
  link,
  connectToDevTools: import.meta.env.VITE_HOST_ENV === Environments.LOCAL
});

// eslint-disable-next-line import/prefer-default-export
export function setGraphqlHeaders(serviceToken) {
  let authLink = setContext((_, { headers }) => ({
    headers: {
      ...headers
    }
  }));
  if (serviceToken && serviceToken !== '') {
    authLink = setContext((_, { headers }) => ({
      headers: {
        ...headers,
        authorization: `Bearer ${serviceToken}`
      }
    }));
  }
  client.setLink(authLink.concat(link));
}

const container = document.getElementById('root');
const root = createRoot(container);

// Minimal root-level fallback. Sits outside the MUI theme tree, so styling
// stays inline. Single "Reload" action by design — no router nav, no API
// calls, just a hard refresh.
function RootErrorFallback() {
  return (
    <div
      role="alert"
      style={{
        minHeight: '100vh',
        display: 'flex',
        flexDirection: 'column',
        alignItems: 'center',
        justifyContent: 'center',
        gap: '1rem',
        padding: '2rem',
        fontFamily: 'system-ui, -apple-system, sans-serif',
        textAlign: 'center'
      }}
    >
      <h1 style={{ fontSize: '1.25rem', margin: 0 }}>Something went wrong.</h1>
      <p style={{ margin: 0 }}>Reload the page to try again.</p>
      <button
        type="button"
        onClick={() => window.location.reload()}
        style={{
          padding: '0.5rem 1rem',
          fontSize: '1rem',
          cursor: 'pointer',
          border: '1px solid currentColor',
          borderRadius: '4px',
          background: 'transparent'
        }}
      >
        Reload
      </button>
    </div>
  );
}

function handleRootError(error) {
  // Backstop so the root boundary always reports to PostHog, even if the
  // autocapture wiring above misses (e.g. error thrown during render before
  // posthog finishes init).
  //
  // Use captureException (NOT capture('$exception', {...})): it runs the Error
  // through posthog-js's parser and builds the normalized `$exception_list`
  // that PostHog's error-tracking ingester requires. Hand-rolling a raw
  // `$exception` event omits `$exception_list`, so every such report was
  // rejected at ingestion ("serde error: missing field `$exception_list`").
  // Pass the Error object itself so the stack/type can be extracted.
  try {
    posthog.captureException(error, { source: 'root_boundary' });
  } catch {
    // Swallow: never let observability break the fallback.
  }
}

root.render(
  <ErrorBoundary FallbackComponent={RootErrorFallback} onError={handleRootError}>
    <Provider store={store}>
      <ConfigProvider>
        <BrowserRouter basename={getRouterBasename()}>
          <ApolloProvider client={client}>
            <PostHogProvider client={posthog}>
              <App />
            </PostHogProvider>
          </ApolloProvider>
        </BrowserRouter>
      </ConfigProvider>
    </Provider>
  </ErrorBoundary>,
  document.getElementById('root')
);

// If you want your app to work offline and load faster, you can change
// unregister() to register() below. Note this comes with some pitfalls.
// Learn more about service workers: https://bit.ly/CRA-PWA
serviceWorker.unregister();

// If you want to start measuring performance in your app, pass a function
// to log results (for example: reportWebVitals(console.log))
// or send to an analytics endpoint. Learn more: https://bit.ly/CRA-vitals
reportWebVitals();
