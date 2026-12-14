import { describe, expect, it } from 'vitest';

import { scoreCommand } from '../score';

const psaFrequency = { label: 'PSA Frequency', keywords: ['psa', 'announcement', 'how often'] };
const checkRadius = { label: 'Check Radius', keywords: ['radius', 'distance', 'geofence', 'miles'] };

describe('scoreCommand', () => {
  it('matches on the label', () => {
    expect(scoreCommand(psaFrequency, 'frequ')).toBeGreaterThan(0);
  });

  it('matches on a keyword the label lacks', () => {
    expect(scoreCommand(psaFrequency, 'announce')).toBeGreaterThan(0);
    expect(scoreCommand(checkRadius, 'geofence')).toBeGreaterThan(0);
  });

  it('ranks a label hit above the same hit on a keyword', () => {
    const viaLabel = scoreCommand({ label: 'Code', keywords: [] }, 'code');
    const viaKeywordOnly = scoreCommand({ label: 'Something else', keywords: ['code'] }, 'code');
    expect(viaLabel).toBeGreaterThan(viaKeywordOnly);
  });

  it('does not fuzzy-match scattered letters across keywords', () => {
    // "pnc" is not in any keyword, only as scattered letters
    expect(scoreCommand({ label: 'Zzz', keywords: ['pin', 'passcode'] }, 'pnc')).toBe(0);
  });

  it('scores every command when the query is empty', () => {
    expect(scoreCommand(psaFrequency, '')).toBe(1);
  });
});
