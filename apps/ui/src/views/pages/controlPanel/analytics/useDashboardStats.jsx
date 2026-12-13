import { useCallback, useEffect, useRef, useState } from 'react';

import { useLazyQuery } from '@apollo/client';

import { useDispatch, useSelector } from '../../../../store';
import { DASHBOARD_STATS } from '../../../../utils/graphql/controlPanel/queries';
import { showAlert } from '../../globalPageHelpers';

// Shared fetcher for the existing DASHBOARD_STATS query, keyed on a
// date range. Multiple analytics views can call this — the hook holds
// independent state per call site, but that's acceptable; the query
// payload is small and Apollo's HTTP cache handles dedup.
//
// Returns { data, loading, error, refetch }.
const useDashboardStats = (range) => {
  const dispatch = useDispatch();
  const { show } = useSelector((state) => state.show);
  const [data, setData] = useState();
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState(null);

  // Apollo 3.14 drops onCompleted / onError / fetchPolicy passed to a lazy
  // query's execute function: the query fires and the result is silently
  // discarded. fetchPolicy lives on the hook; the result is awaited.
  const [dashboardStatsQuery] = useLazyQuery(DASHBOARD_STATS, { fetchPolicy: 'network-only' });
  // Switching ranges quickly can return replies out of order; only the
  // latest request may write state.
  const latestRequest = useRef(0);

  const fetch = useCallback(async () => {
    if (!range?.start || !range?.end || !show?.timezone) return;
    const requestId = ++latestRequest.current;
    setLoading(true);
    setError(null);
    let result;
    try {
      result = await dashboardStatsQuery({
        context: { headers: { Route: 'Control-Panel' } },
        variables: { startDate: range.start, endDate: range.end, timezone: show.timezone }
      });
    } catch (err) {
      result = { error: err };
    }
    if (requestId !== latestRequest.current) return;
    if (result?.error) {
      setError(result.error);
      showAlert(dispatch, { alert: 'error' });
    } else {
      setData(result?.data?.dashboardStats);
    }
    setLoading(false);
  }, [dashboardStatsQuery, range?.start, range?.end, show?.timezone, dispatch]);

  useEffect(() => {
    fetch();
  }, [fetch]);

  return { data, loading, error, refetch: fetch };
};

export default useDashboardStats;
