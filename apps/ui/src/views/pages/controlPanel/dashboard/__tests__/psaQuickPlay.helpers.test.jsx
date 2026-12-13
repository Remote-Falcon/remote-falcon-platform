import { describe, it, expect } from 'vitest';

import { pendingPsaName, visibleEnabledPsas } from '../psaQuickPlay.helpers';

// visibleEnabledPsas decides which PSAs the dashboard quick-play card shows.
// It must drop disabled / nameless PSAs (a disabled PSA no-ops the override)
// and present them in operator-defined `order`, without mutating the source.
describe('visibleEnabledPsas', () => {
  it('returns an empty array for null / undefined / empty input', () => {
    expect(visibleEnabledPsas(null)).toEqual([]);
    expect(visibleEnabledPsas(undefined)).toEqual([]);
    expect(visibleEnabledPsas([])).toEqual([]);
  });

  it('keeps enabled PSAs (true / null / undefined) and drops explicit false', () => {
    const input = [
      { name: 'A', enabled: true, order: 0 },
      { name: 'B', enabled: false, order: 1 },
      { name: 'C', order: 2 }, // undefined enabled => enabled
      { name: 'D', enabled: null, order: 3 } // null enabled => enabled
    ];
    expect(visibleEnabledPsas(input).map((p) => p.name)).toEqual(['A', 'C', 'D']);
  });

  it('drops null entries and entries without a name', () => {
    const input = [null, { enabled: true, order: 0 }, { name: '', order: 1 }, { name: 'Keep', order: 2 }];
    expect(visibleEnabledPsas(input).map((p) => p.name)).toEqual(['Keep']);
  });

  it('sorts by order ascending, treating missing order as 0', () => {
    const input = [
      { name: 'third', order: 5 },
      { name: 'first' }, // no order => 0
      { name: 'second', order: 2 }
    ];
    expect(visibleEnabledPsas(input).map((p) => p.name)).toEqual(['first', 'second', 'third']);
  });

  it('does not mutate the input array', () => {
    const input = [
      { name: 'B', order: 2 },
      { name: 'A', order: 1 }
    ];
    const snapshot = [...input];
    visibleEnabledPsas(input);
    expect(input).toEqual(snapshot);
  });
});

// #212: setNextPsaOverride clears nextPsaOverride in the same call that queues
// the PSA, so the next poll returned null and the pending chip and its Cancel
// vanished before the PSA played. The server's pendingPsaOverride reads the
// queued row instead.
describe('pendingPsaName', () => {
  it('uses pendingPsaOverride when the poll has cleared nextPsaOverride', () => {
    expect(pendingPsaName({ pendingPsaOverride: 'Donation PSA', nextPsaOverride: null })).toBe('Donation PSA');
  });

  it('is empty once the queued PSA has played or been cancelled', () => {
    expect(pendingPsaName({ pendingPsaOverride: null, nextPsaOverride: null })).toBe('');
  });

  it('falls back to nextPsaOverride for a show payload without the new field', () => {
    expect(pendingPsaName({ nextPsaOverride: 'Donation PSA' })).toBe('Donation PSA');
  });

  it('handles a missing show', () => {
    expect(pendingPsaName(null)).toBe('');
  });
});
