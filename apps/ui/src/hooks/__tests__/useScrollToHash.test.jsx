import { act, renderHook } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import useScrollToHash, { HIGHLIGHT_MS, WAIT_MS } from '../useScrollToHash';

const location = { pathname: '/control-panel/x', hash: '', key: 'k0' };
vi.mock('react-router-dom', () => ({ useLocation: () => location }));

const addTarget = (id, tag = 'div') => {
  const el = document.createElement(tag);
  el.id = id;
  el.scrollIntoView = vi.fn();
  document.body.appendChild(el);
  return el;
};

describe('useScrollToHash', () => {
  beforeEach(() => {
    vi.useFakeTimers();
    document.body.innerHTML = '';
    Object.assign(location, { hash: '', key: 'k0' });
  });
  afterEach(() => vi.useRealTimers());

  it('does nothing without a hash', () => {
    const el = addTarget('psa-frequency');
    renderHook(() => useScrollToHash());
    act(() => vi.advanceTimersByTime(WAIT_MS));
    expect(el.scrollIntoView).not.toHaveBeenCalled();
  });

  it('scrolls to and highlights the target, then clears the highlight', () => {
    const el = addTarget('psa-frequency');
    Object.assign(location, { hash: '#psa-frequency', key: 'k1' });
    renderHook(() => useScrollToHash());
    act(() => vi.advanceTimersByTime(100));
    expect(el.scrollIntoView).toHaveBeenCalledWith({ behavior: 'smooth', block: 'center' });
    expect(el.dataset.rfHighlight).toBe('true');
    act(() => vi.advanceTimersByTime(HIGHLIGHT_MS));
    expect(el.dataset.rfHighlight).toBeUndefined();
  });

  it('waits for a target that renders after data loads', () => {
    Object.assign(location, { hash: '#psa-frequency', key: 'k1' });
    renderHook(() => useScrollToHash());
    act(() => vi.advanceTimersByTime(500));
    const el = addTarget('psa-frequency');
    act(() => vi.advanceTimersByTime(200));
    expect(el.scrollIntoView).toHaveBeenCalled();
  });

  it('gives up quietly when the target never appears', () => {
    Object.assign(location, { hash: '#nope', key: 'k1' });
    renderHook(() => useScrollToHash());
    act(() => vi.advanceTimersByTime(WAIT_MS + 500));
    const late = addTarget('nope');
    act(() => vi.advanceTimersByTime(500));
    expect(late.scrollIntoView).not.toHaveBeenCalled();
  });

  it('focuses a field target without scrolling twice', () => {
    const input = addTarget('first-name', 'input');
    const focus = vi.spyOn(input, 'focus');
    Object.assign(location, { hash: '#first-name', key: 'k1' });
    renderHook(() => useScrollToHash());
    act(() => vi.advanceTimersByTime(100));
    expect(focus).toHaveBeenCalledWith({ preventScroll: true });
  });

  it('runs again when the same hash is picked a second time', () => {
    const el = addTarget('psa-frequency');
    Object.assign(location, { hash: '#psa-frequency', key: 'k1' });
    const { rerender } = renderHook(() => useScrollToHash());
    act(() => vi.advanceTimersByTime(100));
    Object.assign(location, { key: 'k2' });
    rerender();
    act(() => vi.advanceTimersByTime(100));
    expect(el.scrollIntoView).toHaveBeenCalledTimes(2);
  });
});
