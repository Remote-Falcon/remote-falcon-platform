import { useEffect } from 'react';

import { useLocation } from 'react-router-dom';

// How long to wait for the target to render (lazy routes + show data load,
// e.g. Shows Map's skeleton on a slow connection), and how long the
// highlight stays on once found.
export const WAIT_MS = 10000;
export const HIGHLIGHT_MS = 2000;
const POLL_MS = 100;

const FOCUSABLE = new Set(['INPUT', 'TEXTAREA', 'SELECT', 'BUTTON']);

// Scrolls to the element named by the URL hash and briefly highlights it.
// The command palette navigates to `/page#setting-id`; React Router's
// pushState never triggers the browser's own anchor jump or `:target`, so
// this does it. Keyed on location.key so picking the same setting twice
// highlights it again. The highlight style lives in the theme's global CSS
// (`[data-rf-highlight]`).
const useScrollToHash = () => {
  const { hash, key } = useLocation();

  useEffect(() => {
    const id = decodeURIComponent(hash.replace(/^#/, ''));
    if (!id) return undefined;

    let clearTimer;
    let highlighted;
    let waited = 0;
    const poll = setInterval(() => {
      const el = document.getElementById(id);
      waited += POLL_MS;
      if (!el) {
        if (waited >= WAIT_MS) clearInterval(poll);
        return;
      }
      clearInterval(poll);
      el.scrollIntoView({ behavior: 'smooth', block: 'center' });
      if (FOCUSABLE.has(el.tagName)) el.focus({ preventScroll: true });
      el.dataset.rfHighlight = 'true';
      highlighted = el;
      clearTimer = setTimeout(() => {
        delete el.dataset.rfHighlight;
      }, HIGHLIGHT_MS);
    }, POLL_MS);

    return () => {
      clearInterval(poll);
      clearTimeout(clearTimer);
      if (highlighted) delete highlighted.dataset.rfHighlight;
    };
  }, [hash, key]);
};

export default useScrollToHash;
