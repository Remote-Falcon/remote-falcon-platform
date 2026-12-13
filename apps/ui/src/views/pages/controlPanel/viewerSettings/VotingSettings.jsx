import { useCallback, useEffect, useState } from 'react';

import { useMutation } from '@apollo/client';
import { Grid, Divider, Switch, TextField } from '@mui/material';
import _ from 'lodash';

import IpListField from '../../../../ui-component/IpListField';
import MainCard from '../../../../ui-component/cards/MainCard';
import StickyFormBar from '../../../../ui-component/StickyFormBar';
import SettingRow from '../../../../ui-component/SettingRow';
import useAutoSave from '../../../../hooks/useAutoSave';

import { savePreferencesService } from '../../../../services/controlPanel/mutations.service';
import { useDispatch, useSelector } from '../../../../store';
import { setShow } from '../../../../store/slices/show';
import { UPDATE_PREFERENCES } from '../../../../utils/graphql/controlPanel/mutations';
import { describeRejectedIpEntries } from '../../../../utils/ipEntry';
import { showAlert } from '../../globalPageHelpers';

const VotingSettings = () => {
  const dispatch = useDispatch();
  const { show } = useSelector((state) => state.show);

  const [updatePreferencesMutation] = useMutation(UPDATE_PREFERENCES);

  const [values, setValues] = useState({
    checkIfVoted: !!show?.preferences?.checkIfVoted,
    resetVotes: !!show?.preferences?.resetVotes,
    dailyVoteLimit: show?.preferences?.dailyVoteLimit ?? 0,
    votingExemptIps: show?.preferences?.votingExemptIps || []
  });

  useEffect(() => {
    setValues({
      checkIfVoted: !!show?.preferences?.checkIfVoted,
      resetVotes: !!show?.preferences?.resetVotes,
      dailyVoteLimit: show?.preferences?.dailyVoteLimit ?? 0,
      votingExemptIps: show?.preferences?.votingExemptIps || []
    });
  }, [
    show?.preferences?.checkIfVoted,
    show?.preferences?.resetVotes,
    show?.preferences?.dailyVoteLimit,
    show?.preferences?.votingExemptIps
  ]);

  const save = useCallback(
    (snapshot) =>
      new Promise((resolve, reject) => {
        const updatedPreferences = _.cloneDeep({ ...show?.preferences, ...snapshot });
        savePreferencesService(updatedPreferences, updatePreferencesMutation, (response) => {
          if (response?.success) {
            // #181: store what was actually saved, and say what wasn't.
            dispatch(setShow({ ...show, preferences: response.preferences ?? updatedPreferences }));
            const dropped = describeRejectedIpEntries(response.rejectedIpEntries);
            if (dropped) showAlert(dispatch, { alert: 'warning', message: dropped });
            resolve();
          } else {
            showAlert(dispatch, response?.toast);
            reject(new Error('save failed'));
          }
        });
      }),
    [dispatch, show, updatePreferencesMutation]
  );

  const isValid = useCallback(() => Number.isFinite(values.dailyVoteLimit), [values]);

  const status = useAutoSave(values, save, { isValid });

  return (
    <>
      <Grid item xs={12}>
        <MainCard content={false}>
          <Divider />
          <SettingRow
            id="prevent-multiple-votes"
            title="Prevent Multiple Votes"
            docsUrl="https://docs.remotefalcon.com/docs/docs/control-panel/account/remote-falcon-settings#prevent-multiple-votes"
            description="Prevents a viewer from voting more than once during a voting round."
          >
            <Switch
              name="checkIfVoted"
              color="primary"
              checked={values.checkIfVoted}
              onChange={(_e, v) => setValues((prev) => ({ ...prev, checkIfVoted: v }))}
            />
          </SettingRow>
          <Divider />
          <SettingRow
            id="reset-votes-after-round"
            title="Reset Votes After Round"
            docsUrl="https://docs.remotefalcon.com/docs/docs/control-panel/account/remote-falcon-settings#reset-votes-after-round"
            description="Resets all sequence votes back to zero after each voting round. Otherwise, votes will persist to the next round."
          >
            <Switch
              name="resetVotes"
              color="primary"
              checked={values.resetVotes}
              onChange={(_e, v) => setValues((prev) => ({ ...prev, resetVotes: v }))}
            />
          </SettingRow>
          <Divider />
          <SettingRow
            id="daily-vote-limit"
            title="Daily Vote Limit"
            docsUrl="https://docs.remotefalcon.com/docs/docs/control-panel/account/remote-falcon-settings#daily-vote-limit"
            description="Limits how many times a viewer can vote per show night (0 = no limit). The count resets when a new show night starts. Exempt devices below are not affected."
          >
            <TextField
              type="number"
              fullWidth
              label="Votes Per Show Night"
              value={Number.isFinite(values.dailyVoteLimit) ? values.dailyVoteLimit : ''}
              onChange={(e) => setValues((prev) => ({ ...prev, dailyVoteLimit: parseInt(e.target.value, 10) }))}
            />
          </SettingRow>
          <Divider />
          <SettingRow
            id="voting-exempt-devices"
            title="Voting-Exempt Devices"
            docsUrl="https://docs.remotefalcon.com/docs/docs/control-panel/account/remote-falcon-settings#voting-exempt-devices"
            description="IP addresses exempt from the multiple-vote restriction and the daily vote limit — e.g. a shared lawn kiosk. Accepts a single address, a CIDR block (203.0.113.0/24), or a range (203.0.113.10-203.0.113.40). Type an address and press Enter."
          >
            <IpListField
              label="Exempt IPs"
              value={values.votingExemptIps}
              onChange={(v) => setValues((prev) => ({ ...prev, votingExemptIps: v }))}
            />
          </SettingRow>
          <Divider />
        </MainCard>
      </Grid>
      <StickyFormBar status={status} />
    </>
  );
};

export default VotingSettings;
