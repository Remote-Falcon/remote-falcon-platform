// Keeps the viewer page alive when the browser translates it.
//
// The viewer page renders the show owner's HTML through html-to-react and
// re-renders it on every poll, so React owns every text node on the page.
// Browser translation (Chrome's built-in Translate above all) replaces those
// nodes with <font>-wrapped copies behind React's back. React's next commit
// then calls removeChild/insertBefore on a node that is no longer a child of
// the parent it remembers, the browser throws NotFoundError, and the root
// ErrorBoundary swaps the whole show page for "Something went wrong."
// (facebook/react#11538; PostHog issue 01a2140f and its Chrome-message twins).
//
// Viewer pages only: the control panel does not re-render owner HTML on a
// poll, and patching DOM prototypes there buys nothing.

const GUARD_FLAG = '__rfDomMutationGuard';

// Skipping the operation leaves the translated node where translation put it.
// That text can then go stale until the next full render, which beats a page
// that no longer works at all.
export const installDomMutationGuard = ({ onSkip } = {}) => {
  if (Node.prototype.removeChild[GUARD_FLAG]) return;

  const reported = new Set();
  const reportOnce = (operation) => {
    if (reported.has(operation)) return;
    reported.add(operation);
    try {
      onSkip?.(operation);
    } catch {
      // Observability must never turn a skipped mutation back into a crash.
    }
  };

  const originalRemoveChild = Node.prototype.removeChild;
  const guardedRemoveChild = function removeChild(child) {
    if (child && child.parentNode !== this) {
      reportOnce('removeChild');
      return child;
    }
    return originalRemoveChild.call(this, child);
  };
  guardedRemoveChild[GUARD_FLAG] = true;

  const originalInsertBefore = Node.prototype.insertBefore;
  const guardedInsertBefore = function insertBefore(newNode, referenceNode) {
    if (referenceNode && referenceNode.parentNode !== this) {
      // The reference sibling has moved, so the original position is gone.
      // Appending keeps the new node in the right parent.
      reportOnce('insertBefore');
      return originalInsertBefore.call(this, newNode, null);
    }
    return originalInsertBefore.call(this, newNode, referenceNode);
  };
  guardedInsertBefore[GUARD_FLAG] = true;

  Node.prototype.removeChild = guardedRemoveChild;
  Node.prototype.insertBefore = guardedInsertBefore;
};
