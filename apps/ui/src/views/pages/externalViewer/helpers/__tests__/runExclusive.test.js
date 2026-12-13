import { describe, expect, it, vi } from 'vitest';

import { runExclusive, settleWithin } from '../runExclusive';

const deferred = () => {
  let resolve;
  let reject;
  const promise = new Promise((res, rej) => {
    resolve = res;
    reject = rej;
  });
  return { promise, resolve, reject };
};

describe('runExclusive', () => {
  it('runs the task and reports that it ran', async () => {
    const ref = { current: false };
    const task = vi.fn().mockResolvedValue(undefined);
    await expect(runExclusive(ref, task)).resolves.toBe(true);
    expect(task).toHaveBeenCalledTimes(1);
    expect(ref.current).toBe(false);
  });

  // The bug this exists for: the viewer page released its guard before the
  // vote request was even sent, so every tap fired its own request and the
  // server's read-then-write check let overlapping ones through.
  it('drops a second call while the first task is still in flight', async () => {
    const ref = { current: false };
    const first = deferred();
    const task = vi.fn(() => first.promise);

    const running = runExclusive(ref, task);
    expect(ref.current).toBe(true);
    await expect(runExclusive(ref, task)).resolves.toBe(false);
    expect(task).toHaveBeenCalledTimes(1);

    first.resolve();
    await running;
    expect(ref.current).toBe(false);
  });

  // A location prompt can sit open for as long as the viewer takes to answer
  // it. The guard must hold through it, or a tap made meanwhile sends a
  // second request.
  it('holds the guard for as long as the task runs, however long', async () => {
    vi.useFakeTimers();
    try {
      const ref = { current: false };
      const first = deferred();
      const running = runExclusive(ref, () => first.promise);
      await vi.advanceTimersByTimeAsync(60000);
      expect(ref.current).toBe(true);
      first.resolve();
      await running;
      expect(ref.current).toBe(false);
    } finally {
      vi.useRealTimers();
    }
  });

  it('accepts a new call once the previous task settles', async () => {
    const ref = { current: false };
    const task = vi.fn().mockResolvedValue(undefined);
    await runExclusive(ref, task);
    await expect(runExclusive(ref, task)).resolves.toBe(true);
    expect(task).toHaveBeenCalledTimes(2);
  });

  it('releases the guard when the task throws', async () => {
    const ref = { current: false };
    await expect(
      runExclusive(ref, () => Promise.reject(new Error('boom')))
    ).rejects.toThrow('boom');
    expect(ref.current).toBe(false);
  });
});

describe('settleWithin', () => {
  it('settles with the promise when it settles first', async () => {
    await expect(settleWithin(Promise.resolve('ok'), 5000)).resolves.toBe('ok');
  });

  // A request that never settles (dead connection) must not hold the guard,
  // and so lock the viewer out, until they reload the page.
  it('settles after the timeout when the promise never does', async () => {
    vi.useFakeTimers();
    try {
      let settled = false;
      const p = settleWithin(new Promise(() => {}), 5000).then(() => {
        settled = true;
      });
      await vi.advanceTimersByTimeAsync(4999);
      expect(settled).toBe(false);
      await vi.advanceTimersByTimeAsync(1);
      await p;
      expect(settled).toBe(true);
    } finally {
      vi.useRealTimers();
    }
  });
});
