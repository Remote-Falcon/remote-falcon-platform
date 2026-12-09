import moment from 'moment-timezone';

// The server already zero-fills every day of the requested range,
// including days that have not happened yet: a "This Christmas" range
// picked on Nov 25 runs to Jan 7. Those future zeros would read as demand
// collapsing, so every per-night view stops at tonight in the show's
// timezone.
const nightsThroughTonight = (days, timezone, now) => {
  if (!timezone) return [];
  const endOfTonight = moment.tz(now, timezone).endOf('day').valueOf();
  return (days || []).filter((day) => day?.date != null && Number(day.date) <= endOfTonight);
};

// Turns a DASHBOARD_STATS per-day block (jukeboxByDate / votingByDate /
// page) into [startOfNightMs, total] chart points.
export const buildNightlySeries = (days, timezone, now = Date.now()) =>
  nightsThroughTonight(days, timezone, now).map((day) => [Number(day.date), day.total || 0]);

// Per-night tooltip rows: the sequences requested (or voted for) that
// night as { name, total }, most first, one list per point of
// buildNightlySeries. A busy night is capped at `limit` rows plus a
// "+N more" row so the tooltip stays on screen.
export const buildNightlyLabels = (days, timezone, { now = Date.now(), limit = 15, nameFor = () => undefined } = {}) =>
  nightsThroughTonight(days, timezone, now).map((day) => {
    const sorted = [...(day.sequences || [])].sort((a, b) => (b.total || 0) - (a.total || 0));
    const rows = sorted.slice(0, limit).map((seq) => ({ name: nameFor(seq.name) || seq.name, total: seq.total || 0 }));
    const rest = sorted.slice(limit);
    if (rest.length) {
      rows.push({ name: `+${rest.length} more`, total: rest.reduce((acc, seq) => acc + (seq.total || 0), 0) });
    }
    return rows;
  });
