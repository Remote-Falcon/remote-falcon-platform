import { describe, it, expect, beforeAll, afterAll, beforeEach, vi } from 'vitest';
import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MockedProvider } from '@apollo/client/testing';
import { Provider } from 'react-redux';
import { MemoryRouter } from 'react-router-dom';
import { ThemeProvider, createTheme } from '@mui/material/styles';
import moment from 'moment/moment';

import SpecialRoles, { formatLastPlayed } from './SpecialRoles';
import { store } from '../../../../store';
import { setShow } from '../../../../store/slices/show';
import {
  SET_NEXT_PSA_OVERRIDE,
  SET_REQUEST_LEADER_SEQUENCE,
  SET_VOTE_LEADER_SEQUENCE,
  UPDATE_PSA_ENABLED,
  UPDATE_PSA_SEQUENCES
} from '../../../../utils/graphql/controlPanel/mutations';

// PSA-v2 PR-5 — Special Roles tab tests. The component is the only place
// the new mutations are wired up from the UI, so these tests double as
// a contract pin: if the variable names / shapes drift, every assertion
// here fires.

const theme = createTheme();

const baseShow = {
  showToken: 't',
  showName: 'Demo',
  sequences: [
    { name: 'Carol of the Bells', index: 1 },
    { name: 'Welcome Announcement', index: 2 },
    { name: 'Donation PSA', index: 3 },
    { name: 'Vote Winner Bumper', index: 4 },
    // #229: dropped out of the last playlist sync, so the server cleared its index.
    { name: 'Old Countdown', index: null, active: false }
  ],
  psaSequences: [
    { name: 'Welcome Announcement', order: 0, lastPlayed: null, enabled: true },
    { name: 'Donation PSA', order: 1, lastPlayed: '2026-05-30T19:00:00', enabled: true }
  ],
  requestLeaderSequence: null,
  voteLeaderSequence: null,
  nextPsaOverride: null
};

const renderTab = ({ mocks = [], showOverrides = {} } = {}) => {
  // Seed Redux with the show payload so the component can read it via
  // useSelector. Each test gets a fresh seed because the store is
  // module-scoped and would otherwise leak between tests.
  store.dispatch(setShow({ ...baseShow, ...showOverrides }));
  return render(
    <Provider store={store}>
      <MockedProvider mocks={mocks} addTypename={false}>
        <MemoryRouter>
          <ThemeProvider theme={theme}>
            <SpecialRoles />
          </ThemeProvider>
        </MemoryRouter>
      </MockedProvider>
    </Provider>
  );
};

describe('SpecialRoles tab', () => {
  beforeEach(() => {
    store.dispatch(setShow(null));
  });

  it('renders the PSAs section with the existing PSAs from Redux', () => {
    renderTab();
    expect(screen.getByText('PSAs')).toBeInTheDocument();
    expect(screen.getByText('Welcome Announcement')).toBeInTheDocument();
    expect(screen.getByText('Donation PSA')).toBeInTheDocument();
    expect(screen.getByTestId('psa-table')).toBeInTheDocument();
  });

  it('renders the Leaders section with empty (none) values by default', () => {
    renderTab();
    expect(screen.getByText('Leaders')).toBeInTheDocument();
    expect(screen.getByText(/Request leader sequence/i)).toBeInTheDocument();
    expect(screen.getByText(/Vote leader sequence/i)).toBeInTheDocument();
  });

  it('shows the "Next override" chip when Show.nextPsaOverride is set', () => {
    renderTab({ showOverrides: { nextPsaOverride: 'Donation PSA' } });
    const chip = screen.getByTestId('next-override-chip');
    expect(chip).toBeInTheDocument();
    expect(chip).toHaveTextContent(/Donation PSA/i);
  });

  // #212: the server clears nextPsaOverride when it queues the PSA, so the
  // chip must follow pendingPsaOverride (the queued row) instead.
  it('keeps the "Next override" chip while the queued PSA is pending', () => {
    renderTab({ showOverrides: { nextPsaOverride: null, pendingPsaOverride: 'Donation PSA' } });
    expect(screen.getByText('Next override: Donation PSA')).toBeInTheDocument();
  });

  it('calls updatePsaEnabled with the correct variables when the row Switch is toggled', async () => {
    const user = userEvent.setup();
    let calledWith = null;
    const mocks = [
      {
        request: {
          query: UPDATE_PSA_ENABLED,
          variables: { name: 'Welcome Announcement', enabled: false }
        },
        result: () => {
          calledWith = { name: 'Welcome Announcement', enabled: false };
          return { data: { updatePsaEnabled: true } };
        }
      }
    ];
    renderTab({ mocks });

    const toggle = screen.getByTestId('psa-enabled-Welcome Announcement');
    await user.click(toggle);

    await waitFor(() => expect(calledWith).not.toBeNull());
    expect(calledWith).toEqual({ name: 'Welcome Announcement', enabled: false });
  });

  it('calls setNextPsaOverride with the row name when "Play Next" is clicked', async () => {
    const user = userEvent.setup();
    let calledWith = null;
    const mocks = [
      {
        request: {
          query: SET_NEXT_PSA_OVERRIDE,
          variables: { name: 'Donation PSA' }
        },
        result: () => {
          calledWith = 'Donation PSA';
          return { data: { setNextPsaOverride: true } };
        }
      }
    ];
    renderTab({ mocks });

    const playNext = screen.getByTestId('psa-play-next-Donation PSA');
    await user.click(playNext);
    await waitFor(() => expect(calledWith).toBe('Donation PSA'));
  });

  it('calls setRequestLeaderSequence when a leader is picked from the dropdown', async () => {
    const user = userEvent.setup();
    let calledWith = null;
    const mocks = [
      {
        request: {
          query: SET_REQUEST_LEADER_SEQUENCE,
          variables: { name: 'Carol of the Bells' }
        },
        result: () => {
          calledWith = 'Carol of the Bells';
          return { data: { setRequestLeaderSequence: true } };
        }
      }
    ];
    renderTab({ mocks });

    const input = screen.getByTestId('request-leader-input');
    await user.click(input);
    await user.type(input, 'Carol');
    // Pick the option from the dropdown listbox.
    const option = await screen.findByRole('option', { name: 'Carol of the Bells' });
    await user.click(option);

    await waitFor(() => expect(calledWith).toBe('Carol of the Bells'));
  });

  it('calls setVoteLeaderSequence when a vote leader is picked', async () => {
    const user = userEvent.setup();
    let calledWith = null;
    const mocks = [
      {
        request: {
          query: SET_VOTE_LEADER_SEQUENCE,
          variables: { name: 'Vote Winner Bumper' }
        },
        result: () => {
          calledWith = 'Vote Winner Bumper';
          return { data: { setVoteLeaderSequence: true } };
        }
      }
    ];
    renderTab({ mocks });

    const input = screen.getByTestId('vote-leader-input');
    await user.click(input);
    await user.type(input, 'Vote');
    const option = await screen.findByRole('option', { name: 'Vote Winner Bumper' });
    await user.click(option);

    await waitFor(() => expect(calledWith).toBe('Vote Winner Bumper'));
  });
  // #225: the browser must not stamp lastPlayed. Its local clock has no zone
  // and the server stores it as UTC, which put new PSAs 10 hours in the
  // future for a UTC+10 show and pinned the round-robin on one PSA. The
  // server owns lastPlayed now; the new entry goes up without one.
  it('adds a PSA without sending a lastPlayed for the new entry', async () => {
    const user = userEvent.setup();
    let calledWith = null;
    const expected = [
      { name: 'Welcome Announcement', order: 0, lastPlayed: null, enabled: true },
      { name: 'Donation PSA', order: 1, lastPlayed: '2026-05-30T19:00:00', enabled: true },
      { name: 'Carol of the Bells', order: 2, enabled: true }
    ];
    const mocks = [
      {
        request: { query: UPDATE_PSA_SEQUENCES, variables: { psaSequences: expected } },
        result: () => {
          calledWith = expected;
          return { data: { updatePsaSequences: true } };
        }
      }
    ];
    renderTab({ mocks });

    const input = screen.getByLabelText('Add a PSA from your sequences');
    await user.click(input);
    await user.type(input, 'Carol');
    await user.click(await screen.findByRole('option', { name: 'Carol of the Bells' }));
    await user.click(screen.getByRole('button', { name: 'Add PSA' }));

    await waitFor(() => expect(calledWith).toEqual(expected));
  });

  // #229: FPP plays the first playlist item for a sequence with no index.
  it('leaves sequences without a playlist index out of the PSA picker', async () => {
    const user = userEvent.setup();
    renderTab();
    const input = screen.getByLabelText('Add a PSA from your sequences');
    await user.click(input);
    expect(await screen.findByRole('option', { name: 'Carol of the Bells' })).toBeInTheDocument();
    expect(screen.queryByRole('option', { name: 'Old Countdown' })).toBeNull();
  });

  it('leaves sequences without a playlist index out of the leader pickers', async () => {
    const user = userEvent.setup();
    renderTab();
    await user.click(screen.getByTestId('request-leader-input'));
    expect(await screen.findByRole('option', { name: 'Vote Winner Bumper' })).toBeInTheDocument();
    expect(screen.queryByRole('option', { name: 'Old Countdown' })).toBeNull();
  });

  it('keeps a hidden (inactive) sequence that still has an index in the picker', async () => {
    const user = userEvent.setup();
    renderTab({
      showOverrides: {
        sequences: [...baseShow.sequences, { name: 'Hidden Bumper', index: 6, active: false }]
      }
    });
    await user.click(screen.getByLabelText('Add a PSA from your sequences'));
    expect(await screen.findByRole('option', { name: 'Hidden Bumper' })).toBeInTheDocument();
  });

  it('flags a PSA that is no longer in the synced playlist', () => {
    renderTab({
      showOverrides: {
        psaSequences: [
          ...baseShow.psaSequences,
          { name: 'Old Countdown', order: 2, lastPlayed: null, enabled: true }
        ]
      }
    });
    const flags = screen.getAllByTestId('psa-not-synced');
    expect(flags).toHaveLength(1);
    expect(flags[0]).toHaveTextContent(/Sync Playlists/);
  });

  it('does not flag PSAs that are synced', () => {
    renderTab();
    expect(screen.queryByTestId('psa-not-synced')).toBeNull();
    expect(screen.queryByTestId('request-leader-not-synced')).toBeNull();
    expect(screen.queryByTestId('vote-leader-not-synced')).toBeNull();
  });

  it('flags leaders that are no longer in the synced playlist', () => {
    renderTab({ showOverrides: { requestLeaderSequence: 'Old Countdown', voteLeaderSequence: 'Gone Entirely' } });
    expect(screen.getByTestId('request-leader-not-synced')).toBeInTheDocument();
    expect(screen.getByTestId('vote-leader-not-synced')).toBeInTheDocument();
  });
});

// lastPlayed arrives as a zone-less UTC string (Java LocalDateTime). Read as
// browser-local it is off by the viewer's UTC offset: a PSA the plugin just
// played showed as "10 hours ago" in Queensland (#225).
describe('formatLastPlayed', () => {
  // Pin a zone east of UTC so the test fails on a UTC CI runner too. Node
  // picks up a runtime TZ change for Date (and so moment).
  const originalTz = process.env.TZ;
  beforeAll(() => {
    process.env.TZ = 'Australia/Brisbane';
  });
  afterAll(() => {
    if (originalTz === undefined) delete process.env.TZ;
    else process.env.TZ = originalTz;
  });

  it('reads the stored value as UTC', () => {
    const twoHoursAgoUtc = moment.utc().subtract(2, 'hours').format('YYYY-MM-DDTHH:mm:ss');
    expect(formatLastPlayed(twoHoursAgoUtc)).toBe('2 hours ago');
  });

  it('shows Never for a PSA that has not played', () => {
    expect(formatLastPlayed(null)).toBe('Never');
  });
});
