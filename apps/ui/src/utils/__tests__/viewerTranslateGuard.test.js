import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { installDomMutationGuard } from '../viewerTranslateGuard';

// Browser translation (Chrome's built-in Translate above all) swaps the text
// nodes React rendered for <font>-wrapped copies. On the viewer page, which
// re-renders the show's html-to-react tree on every poll, React's next commit
// then calls removeChild/insertBefore against a node that is no longer a child
// of the parent it remembers. The browser throws NotFoundError ("Failed to
// execute 'removeChild' on 'Node'" in Chrome, "The object can not be found
// here." in WebKit), the root ErrorBoundary catches it, and the viewer sees
// "Something went wrong." in place of the show page.

describe('installDomMutationGuard', () => {
  let originalRemoveChild;
  let originalInsertBefore;

  beforeEach(() => {
    originalRemoveChild = Node.prototype.removeChild;
    originalInsertBefore = Node.prototype.insertBefore;
  });

  afterEach(() => {
    Node.prototype.removeChild = originalRemoveChild;
    Node.prototype.insertBefore = originalInsertBefore;
  });

  const translatedTree = () => {
    // React owns `text` under `parent`; translation moves it into a <font>.
    const parent = document.createElement('div');
    const text = document.createTextNode('Now playing');
    parent.appendChild(text);
    const font = document.createElement('font');
    parent.replaceChild(font, text);
    font.appendChild(text);
    return { parent, text };
  };

  it('throws NotFoundError without the guard (the crash being fixed)', () => {
    const { parent, text } = translatedTree();
    expect(() => parent.removeChild(text)).toThrow();
    expect(() => parent.insertBefore(document.createElement('span'), text)).toThrow();
  });

  it('skips a removeChild whose child has moved to another parent', () => {
    installDomMutationGuard();
    const { parent, text } = translatedTree();

    expect(parent.removeChild(text)).toBe(text);
    expect(text.parentNode?.nodeName).toBe('FONT');
  });

  it('appends instead of throwing when the insertBefore reference has moved', () => {
    installDomMutationGuard();
    const { parent, text } = translatedTree();
    const span = document.createElement('span');

    expect(parent.insertBefore(span, text)).toBe(span);
    expect(span.parentNode).toBe(parent);
  });

  it('leaves normal removeChild and insertBefore behaviour intact', () => {
    installDomMutationGuard();
    const parent = document.createElement('div');
    const a = document.createElement('a');
    const b = document.createElement('b');
    parent.appendChild(b);

    parent.insertBefore(a, b);
    expect([...parent.childNodes]).toEqual([a, b]);

    parent.insertBefore(document.createElement('i'), null);
    expect(parent.lastChild.nodeName).toBe('I');

    parent.removeChild(a);
    expect([...parent.childNodes].includes(a)).toBe(false);
  });

  it('reports each skipped operation type once per page load', () => {
    const onSkip = vi.fn();
    installDomMutationGuard({ onSkip });

    for (let i = 0; i < 3; i += 1) {
      const { parent, text } = translatedTree();
      parent.removeChild(text);
      parent.insertBefore(document.createElement('span'), text);
    }

    expect(onSkip).toHaveBeenCalledTimes(2);
    expect(onSkip).toHaveBeenCalledWith('removeChild');
    expect(onSkip).toHaveBeenCalledWith('insertBefore');
  });

  it('never lets a throwing onSkip break the DOM operation', () => {
    installDomMutationGuard({
      onSkip: () => {
        throw new Error('analytics down');
      }
    });
    const { parent, text } = translatedTree();

    expect(() => parent.removeChild(text)).not.toThrow();
  });

  it('is idempotent: a second install does not double-wrap', () => {
    installDomMutationGuard();
    const patched = Node.prototype.removeChild;
    installDomMutationGuard();

    expect(Node.prototype.removeChild).toBe(patched);
  });
});
