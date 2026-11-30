import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';

import { installDomMutationGuard } from '../viewerTranslateGuard';

// End-to-end shape of the viewer crash: React renders text, browser
// translation wraps it in <font>, the next poll re-render removes the node.

// Mimics Chrome Translate: each text node is moved inside a <font> wrapper.
const translate = (root) => {
  const walker = document.createTreeWalker(root, NodeFilter.SHOW_TEXT);
  const texts = [];
  while (walker.nextNode()) texts.push(walker.currentNode);
  texts.forEach((text) => {
    const font = document.createElement('font');
    text.parentNode.replaceChild(font, text);
    font.appendChild(text);
  });
};

// Text must sit beside other children to become its own DOM text node; a lone
// string child is written via textContent and never hits removeChild. Owner
// viewer HTML parsed by html-to-react is full of the sibling shape.
const NowPlaying = ({ playing }) => (
  <div>
    <b>Status:</b> {playing ? <span>Now playing: {playing}</span> : 'Show is idle'}
  </div>
);

describe('viewer re-render after browser translation', () => {
  let originalRemoveChild;
  let originalInsertBefore;
  let container;
  let root;
  let rootErrors;

  beforeEach(() => {
    originalRemoveChild = Node.prototype.removeChild;
    originalInsertBefore = Node.prototype.insertBefore;
    globalThis.IS_REACT_ACT_ENVIRONMENT = true;
    container = document.createElement('div');
    document.body.appendChild(container);
    rootErrors = [];
    root = createRoot(container);
  });

  afterEach(() => {
    act(() => root.unmount());
    container.remove();
    Node.prototype.removeChild = originalRemoveChild;
    Node.prototype.insertBefore = originalInsertBefore;
  });

  // React 18 rethrows a commit error out of act(); in the app the root
  // ErrorBoundary catches it at this point and shows "Something went wrong."
  const renderTranslateRerender = () => {
    act(() => root.render(<NowPlaying playing={null} />));
    translate(container);
    try {
      act(() => root.render(<NowPlaying playing="Wizards in Winter" />));
    } catch (error) {
      rootErrors.push(error);
    }
  };

  it('crashes without the guard', () => {
    renderTranslateRerender();

    expect(rootErrors.map((e) => e.name)).toContain('NotFoundError');
    // This is the screen viewers got: React unmounts the tree.
    expect(container.textContent).toBe('');
  });

  it('keeps rendering with the guard installed', () => {
    installDomMutationGuard();

    renderTranslateRerender();

    expect(rootErrors).toEqual([]);
    expect(container.textContent).toContain('Now playing: Wizards in Winter');
  });
});
