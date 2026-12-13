import { beforeEach, describe, expect, it, vi } from 'vitest';
import { act, renderHook, waitFor } from '@testing-library/react';

// Apollo 3.14 drops onCompleted / onError / fetchPolicy passed to a lazy
// query's execute function, so the hook must put fetchPolicy on the hook
// and read the awaited result. The exec mock below honours nothing but
// its return value, the same as the real client: a hook that still
// relied on callbacks would never leave the loading state here.

const mocks = vi.hoisted(() => ({ exec: vi.fn(), hookOptions: null, showAlert: vi.fn(), dispatch: vi.fn() }));

vi.mock('@apollo/client', async (importOriginal) => ({
  ...(await importOriginal()),
  useLazyQuery: (_query, options) => {
    mocks.hookOptions = options;
    return [mocks.exec];
  }
}));

vi.mock('../../../../../store', () => ({
  useDispatch: () => mocks.dispatch, // stable, like the real one
  useSelector: (fn) => fn({ show: { show: { timezone: 'America/New_York' } } })
}));

vi.mock('../../../globalPageHelpers', () => ({ showAlert: mocks.showAlert }));

import useDashboardStats from '../useDashboardStats';

const RANGE_A = { start: 1000, end: 2000 };
const RANGE_B = { start: 3000, end: 4000 };

const deferred = () => {
  let resolve;
  const promise = new Promise((r) => {
    resolve = r;
  });
  return { promise, resolve };
};

describe('useDashboardStats', () => {
  beforeEach(() => {
    mocks.exec.mockReset();
    mocks.showAlert.mockReset();
  });

  it('puts fetchPolicy on the hook, not on execute', async () => {
    mocks.exec.mockResolvedValue({ data: { dashboardStats: {} } });
    renderHook(() => useDashboardStats(RANGE_A));
    await waitFor(() => expect(mocks.exec).toHaveBeenCalled());

    expect(mocks.hookOptions).toEqual({ fetchPolicy: 'network-only' });
    expect(Object.keys(mocks.exec.mock.calls[0][0]).sort()).toEqual(['context', 'variables']);
  });

  it('stores the awaited result', async () => {
    mocks.exec.mockResolvedValue({ data: { dashboardStats: { page: [1] } } });
    const { result } = renderHook(() => useDashboardStats(RANGE_A));

    await waitFor(() => expect(result.current.loading).toBe(false));
    expect(result.current.data).toEqual({ page: [1] });
    expect(result.current.error).toBeNull();
  });

  it('reports an error result instead of loading forever', async () => {
    const error = new Error('boom');
    mocks.exec.mockResolvedValue({ data: undefined, error });
    const { result } = renderHook(() => useDashboardStats(RANGE_A));

    await waitFor(() => expect(result.current.loading).toBe(false));
    expect(result.current.error).toBe(error);
    expect(mocks.showAlert).toHaveBeenCalledTimes(1);
  });

  it('reports a rejected query', async () => {
    mocks.exec.mockRejectedValue(new Error('network'));
    const { result } = renderHook(() => useDashboardStats(RANGE_A));

    await waitFor(() => expect(result.current.loading).toBe(false));
    expect(result.current.error?.message).toBe('network');
  });

  it('ignores a slow reply for a range that is no longer selected', async () => {
    const slow = deferred();
    const fast = deferred();
    mocks.exec.mockReturnValueOnce(slow.promise).mockReturnValueOnce(fast.promise);
    const { result, rerender } = renderHook(({ range }) => useDashboardStats(range), { initialProps: { range: RANGE_A } });
    await waitFor(() => expect(mocks.exec).toHaveBeenCalledTimes(1));

    rerender({ range: RANGE_B });
    await waitFor(() => expect(mocks.exec).toHaveBeenCalledTimes(2));

    await act(async () => fast.resolve({ data: { dashboardStats: { range: 'B' } } }));
    await act(async () => slow.resolve({ data: { dashboardStats: { range: 'A' } } }));

    expect(result.current.data).toEqual({ range: 'B' });
    expect(result.current.loading).toBe(false);
  });
});
