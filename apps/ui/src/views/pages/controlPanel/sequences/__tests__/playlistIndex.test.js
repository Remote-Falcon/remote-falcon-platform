import { describe, expect, it } from 'vitest';

import { hasPlaylistIndex, unplayableNames } from '../playlistIndex';

describe('hasPlaylistIndex', () => {
  it('is true for a zero or positive integer index', () => {
    expect(hasPlaylistIndex({ index: 0 })).toBe(true);
    expect(hasPlaylistIndex({ index: 12 })).toBe(true);
  });

  it('is false for the values a sync leaves on unplayable sequences', () => {
    expect(hasPlaylistIndex({ index: null })).toBe(false);
    expect(hasPlaylistIndex({ index: -1 })).toBe(false);
    expect(hasPlaylistIndex({})).toBe(false);
    expect(hasPlaylistIndex(undefined)).toBe(false);
  });

  it('ignores active, which only controls viewer visibility', () => {
    expect(hasPlaylistIndex({ index: 3, active: false })).toBe(true);
  });
});

describe('unplayableNames', () => {
  const sequences = [
    { name: 'Synced', index: 1 },
    { name: 'Dropped', index: null }
  ];

  it('returns names with no index or no sequence at all, case-insensitively', () => {
    expect(unplayableNames(['synced', 'DROPPED', 'Missing', '', null], sequences)).toEqual(new Set(['dropped', 'missing']));
  });
});
