import { renderHook } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';

const navigate = vi.fn();
const dispatch = vi.fn();
const onChangeMenuType = vi.fn();
const state = { show: null, navType: 'dark' };

vi.mock('react-router-dom', () => ({ useNavigate: () => navigate }));
vi.mock('@apollo/client', async (importOriginal) => ({
  ...(await importOriginal()),
  useMutation: () => [vi.fn()]
}));
vi.mock('../../../hooks/useAuth', () => ({ default: () => ({ logout: vi.fn() }) }));
vi.mock('../../../hooks/useConfig', () => ({ default: () => ({ navType: state.navType, onChangeMenuType }) }));
vi.mock('../../../store', () => ({
  useDispatch: () => dispatch,
  useSelector: (selector) => selector({ show: { show: state.show } })
}));
vi.mock('../../../utils/analytics/posthog', () => ({ trackPosthogEvent: vi.fn(), isHostedBuild: false }));

import useCommands from '../useCommands';

const byId = (commands, id) => commands.find((c) => c.id === id);

describe('useCommands', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    state.navType = 'dark';
    state.show = {
      showSubdomain: 'myshow',
      pluginVersion: '2026.12.01',
      fppVersion: '9.2',
      showRole: 'USER',
      sequences: [],
      preferences: {}
    };
  });

  it.each([
    ['Sequence Groups', '/control-panel/sequences/groups'],
    ['Categories', '/control-panel/sequences/categories'],
    ['Special Roles', '/control-panel/sequences/special-roles']
  ])('includes the %s sequences sub-tab', (label, to) => {
    const { result } = renderHook(() => useCommands());
    const cmd = byId(result.current, `nav:${to}`);
    expect(cmd).toMatchObject({ label, hint: 'Navigate · Sequences', group: 'Navigation' });
    cmd.run();
    expect(navigate).toHaveBeenCalledWith(to);
  });

  it('does not list a second "Sequences" entry for the default tab', () => {
    const { result } = renderHook(() => useCommands());
    const sequencesNav = result.current.filter((c) => c.group === 'Navigation' && c.label === 'Sequences');
    expect(sequencesNav).toHaveLength(1);
  });

  it('keeps the Settings "Viewer Page" tab alongside the top-level Viewer Page', () => {
    const { result } = renderHook(() => useCommands());
    expect(byId(result.current, 'nav:viewer-page')).toBeDefined();
    expect(byId(result.current, 'nav:/control-panel/remote-falcon-settings/viewer-page')).toBeDefined();
  });

  it('includes Report a bug, opening a pre-filled issue with show context', () => {
    const open = vi.spyOn(window, 'open').mockImplementation(() => null);
    const { result } = renderHook(() => useCommands());
    const cmd = byId(result.current, 'nav:report-bug');
    expect(cmd).toMatchObject({ label: 'Report a bug', group: 'Navigation' });
    cmd.run();
    expect(open).toHaveBeenCalledTimes(1);
    const [url, target, features] = open.mock.calls[0];
    expect(target).toBe('_blank');
    expect(features).toBe('noopener,noreferrer');
    expect(decodeURIComponent(url)).toContain('myshow');
    expect(decodeURIComponent(url)).toContain('2026.12.01');
    open.mockRestore();
  });

  it('keeps every navigation command id unique', () => {
    state.show.showRole = 'ADMIN';
    const { result } = renderHook(() => useCommands());
    const ids = result.current.map((c) => c.id);
    expect(new Set(ids).size).toBe(ids.length);
  });

  describe('settings', () => {
    const snackbarMessages = () =>
      dispatch.mock.calls.map(([action]) => action?.payload?.message).filter(Boolean);

    it('lists settings as search-only results with their area', () => {
      const { result } = renderHook(() => useCommands());
      const cmd = byId(result.current, 'set:psa-frequency');
      expect(cmd).toMatchObject({
        label: 'PSA Frequency',
        group: 'Settings',
        hint: 'Setting · Safeguards',
        searchOnly: true
      });
      expect(cmd.keywords).toContain('psa');
    });

    it('jumps straight to a visible setting', () => {
      state.show.preferences = { psaEnabled: true };
      const { result } = renderHook(() => useCommands());
      byId(result.current, 'set:psa-frequency').run();
      expect(navigate).toHaveBeenCalledWith('/control-panel/remote-falcon-settings/safeguards#psa-frequency');
      expect(snackbarMessages()).toEqual([]);
    });

    it('lands on the parent with a hint when the setting is hidden', () => {
      state.show.preferences = { psaEnabled: false };
      const { result } = renderHook(() => useCommands());
      byId(result.current, 'set:psa-frequency').run();
      expect(navigate).toHaveBeenCalledWith('/control-panel/remote-falcon-settings/safeguards#play-psa');
      expect(snackbarMessages()).toEqual(['Turn on Play PSA to see PSA Frequency']);
    });

    it('goes straight to a setting already on screen, even if saved prefs say it is hidden', () => {
      // Play PSA just toggled on, autosave not landed: the page shows PSA
      // Frequency but show.preferences still says psaEnabled: false.
      state.show.preferences = { psaEnabled: false };
      const el = document.createElement('div');
      el.id = 'psa-frequency';
      document.body.appendChild(el);
      const { result } = renderHook(() => useCommands());
      byId(result.current, 'set:psa-frequency').run();
      expect(navigate).toHaveBeenCalledWith('/control-panel/remote-falcon-settings/safeguards#psa-frequency');
      expect(snackbarMessages()).toEqual([]);
      el.remove();
    });

    it('only jumps to danger actions, labelled as actions', () => {
      const { result } = renderHook(() => useCommands());
      const cmd = byId(result.current, 'set:delete-account');
      expect(cmd.hint).toBe('Action · Account');
      cmd.run();
      expect(navigate).toHaveBeenCalledWith('/control-panel/account-settings/account#delete-account');
      expect(dispatch).not.toHaveBeenCalled();
    });
  });

  it('toggles the theme to the opposite mode', () => {
    const { result, rerender } = renderHook(() => useCommands());
    const dark = byId(result.current, 'act:toggle-theme');
    expect(dark.label).toBe('Switch to light mode');
    dark.run();
    expect(onChangeMenuType).toHaveBeenCalledWith('light');
    state.navType = 'light';
    rerender();
    expect(byId(result.current, 'act:toggle-theme').label).toBe('Switch to dark mode');
  });
});
