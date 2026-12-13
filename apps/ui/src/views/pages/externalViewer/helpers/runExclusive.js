// Runs `task` only when nothing else holds `inFlightRef`, and holds it until
// the task settles, however long that takes (a location prompt can sit open
// indefinitely). Returns false when the call was dropped.
//
// The viewer page used to release its guard as soon as the location lookup
// finished, before the vote/request was even sent, so rapid taps each fired
// their own request. The server's duplicate check reads then writes, so
// overlapping requests from one viewer all passed it.
export const runExclusive = async (inFlightRef, task) => {
  if (inFlightRef.current) {
    return false;
  }
  inFlightRef.current = true;
  try {
    await task();
  } finally {
    inFlightRef.current = false;
  }
  return true;
};

export const NETWORK_SETTLE_TIMEOUT_MS = 15000;

// Settles when `promise` does or after `timeoutMs`, whichever is first. Wrap
// only the network call with it: a request that never settles (dead
// connection) must not hold runExclusive's guard until the viewer reloads.
// The request itself is not cancelled.
export const settleWithin = (
  promise,
  timeoutMs = NETWORK_SETTLE_TIMEOUT_MS
) => {
  let timer;
  const timeout = new Promise((resolve) => {
    timer = setTimeout(resolve, timeoutMs);
  });
  return Promise.race([promise, timeout]).finally(() => clearTimeout(timer));
};
