import { describe, expect, it } from 'vitest';

import SETTINGS, { resolveSettingTarget } from '../settingsIndex';

// Raw page sources: the guard below checks every indexed setting still has
// an element with its id on its page, without rendering ~15 data-heavy pages.
const PAGE_SOURCES = import.meta.glob('../../../views/pages/controlPanel/**/*.jsx', {
  query: '?raw',
  import: 'default',
  eager: true
});
const ROUTES_SOURCE = Object.values(
  import.meta.glob('../../../routes/MainRoutes.jsx', { query: '?raw', import: 'default', eager: true })
)[0];
const ALL_SOURCE = Object.entries(PAGE_SOURCES)
  .filter(([path]) => !path.includes('__tests__') && !path.includes('.test.'))
  .map(([, src]) => src)
  .join('\n');

const SEQUENCES_LIST_SOURCE = Object.entries(PAGE_SOURCES).find(([p]) => p.endsWith('sequences/SequencesList.jsx'))[1];

// The id has to appear as a literal id prop. Sequences column headers build
// theirs from the column key (`sequences-col-${col.key}`).
const hasAnchor = (id) => {
  if (ALL_SOURCE.includes(`id="${id}"`) || ALL_SOURCE.includes(`id: '${id}'`)) return true;
  const col = id.match(/^sequences-col-(.+)$/);
  return !!col && SEQUENCES_LIST_SOURCE.includes(`key: '${col[1]}'`);
};

const routeExists = (path) => {
  const [, base, child] = path.match(/^(\/control-panel\/[^/]+)(?:\/([^/]+))?$/) || [];
  if (!base) return false;
  return ROUTES_SOURCE.includes(`path: '${base}'`) && (!child || ROUTES_SOURCE.includes(`path: '${child}'`));
};

describe('settingsIndex', () => {
  it.each(SETTINGS.map((s) => [s.id, s]))('%s has an anchor on its page and a real route', (id, setting) => {
    expect(hasAnchor(id), `no element with id="${id}" in any control panel page`).toBe(true);
    expect(routeExists(setting.path), `no route for ${setting.path}`).toBe(true);
  });

  it('has unique ids', () => {
    const ids = SETTINGS.map((s) => s.id);
    expect(new Set(ids).size).toBe(ids.length);
  });

  it('only depends on parents that exist on the same page', () => {
    SETTINGS.filter((s) => s.requires).forEach((s) => {
      const parent = SETTINGS.find((p) => p.id === s.requires.parent);
      expect(parent, `${s.id} → ${s.requires.parent}`).toBeDefined();
      expect(parent.path).toBe(s.path);
    });
  });
});

describe('resolveSettingTarget', () => {
  const find = (id) => SETTINGS.find((s) => s.id === id);

  it('lands on the setting itself when it is visible', () => {
    const show = { preferences: { psaEnabled: true } };
    expect(resolveSettingTarget(find('psa-frequency'), show)).toEqual({ id: 'psa-frequency', hint: null });
  });

  it('lands on the parent with a hint when the setting is hidden', () => {
    const show = { preferences: { psaEnabled: false } };
    expect(resolveSettingTarget(find('psa-frequency'), show)).toEqual({
      id: 'play-psa',
      hint: 'Turn on Play PSA to see PSA Frequency'
    });
  });

  it('walks up past a hidden parent to the first visible one', () => {
    const show = { preferences: { locationCheckMethod: 'NONE' } };
    expect(resolveSettingTarget(find('location-code'), show)).toEqual({
      id: 'check-viewer-present',
      hint: 'Turn on Check Viewer Present to see Location Code'
    });
  });

  it('stops at the mode picker when location check is on but set to the other method', () => {
    const show = { preferences: { locationCheckMethod: 'GEO' } };
    expect(resolveSettingTarget(find('location-code'), show)).toEqual({
      id: 'viewer-present-mode',
      hint: 'Set Viewer Present Mode to Code to see Location Code'
    });
  });

  it('treats a show that has not loaded as everything off', () => {
    expect(resolveSettingTarget(find('fpp-renotify-after-minutes'), null).id).toBe('fpp-plugin-health');
  });
});
