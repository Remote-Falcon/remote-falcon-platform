import { renderHook } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';

const navigate = vi.fn();
const state = { show: null };

vi.mock('react-router-dom', () => ({ useNavigate: () => navigate }));
vi.mock('@apollo/client', async (importOriginal) => ({
  ...(await importOriginal()),
  useMutation: () => [vi.fn()]
}));
vi.mock('../../../hooks/useAuth', () => ({ default: () => ({ logout: vi.fn() }) }));
vi.mock('../../../store', () => ({
  useDispatch: () => vi.fn(),
  useSelector: (selector) => selector({ show: { show: state.show } })
}));
vi.mock('../../../utils/analytics/posthog', () => ({ trackPosthogEvent: vi.fn() }));

import useCommands from '../useCommands';

const byId = (commands, id) => commands.find((c) => c.id === id);

describe('useCommands', () => {
  beforeEach(() => {
    vi.clearAllMocks();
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
});
