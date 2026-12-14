import { useCallback, useEffect, useState } from 'react';

import { useMutation } from '@apollo/client';
import { Grid, Divider, TextField, Switch } from '@mui/material';
import _ from 'lodash';

import MainCard from '../../../../ui-component/cards/MainCard';
import StickyFormBar from '../../../../ui-component/StickyFormBar';
import SettingRow from '../../../../ui-component/SettingRow';
import useAutoSave from '../../../../hooks/useAutoSave';

import { savePreferencesService } from '../../../../services/controlPanel/mutations.service';
import { useDispatch, useSelector } from '../../../../store';
import { setShow } from '../../../../store/slices/show';
import { UPDATE_PREFERENCES } from '../../../../utils/graphql/controlPanel/mutations';
import { showAlert } from '../../globalPageHelpers';

const JukeboxSettings = () => {
  const dispatch = useDispatch();
  const { show } = useSelector((state) => state.show);

  const [updatePreferencesMutation] = useMutation(UPDATE_PREFERENCES);

  const [values, setValues] = useState({
    jukeboxDepth: show?.preferences?.jukeboxDepth ?? 0,
    jukeboxRequestLimit: show?.preferences?.jukeboxRequestLimit ?? 0,
    checkIfRequested: !!show?.preferences?.checkIfRequested
  });

  useEffect(() => {
    setValues({
      jukeboxDepth: show?.preferences?.jukeboxDepth ?? 0,
      jukeboxRequestLimit: show?.preferences?.jukeboxRequestLimit ?? 0,
      checkIfRequested: !!show?.preferences?.checkIfRequested
    });
  }, [
    show?.preferences?.jukeboxDepth,
    show?.preferences?.jukeboxRequestLimit,
    show?.preferences?.checkIfRequested
  ]);

  const save = useCallback(
    (snapshot) =>
      new Promise((resolve, reject) => {
        const updatedPreferences = _.cloneDeep({ ...show?.preferences, ...snapshot });
        savePreferencesService(updatedPreferences, updatePreferencesMutation, (response) => {
          if (response?.success) {
            dispatch(setShow({ ...show, preferences: updatedPreferences }));
            resolve();
          } else {
            showAlert(dispatch, response?.toast);
            reject(new Error('save failed'));
          }
        });
      }),
    [dispatch, show, updatePreferencesMutation]
  );

  // Numeric fields can briefly hold NaN as the user clears the input —
  // skip auto-save while that's the case so we don't write garbage.
  const isValid = useCallback(
    () => Number.isFinite(values.jukeboxDepth) && Number.isFinite(values.jukeboxRequestLimit),
    [values]
  );

  const status = useAutoSave(values, save, { isValid });

  return (
    <>
      <Grid item xs={12}>
        <MainCard content={false}>
          <Divider />
          <SettingRow
            id="jukebox-queue-depth"
            title="Jukebox Queue Depth"
            docsUrl="https://docs.remotefalcon.com/docs/docs/control-panel/account/remote-falcon-settings#jukebox-queue-depth"
            description="Controls how many sequences can be in the Jukebox Queue (use 0 for unlimited queue depth)."
          >
            <TextField
              type="number"
              fullWidth
              label="Jukebox Queue Depth"
              value={Number.isFinite(values.jukeboxDepth) ? values.jukeboxDepth : ''}
              onChange={(e) =>
                setValues((prev) => ({ ...prev, jukeboxDepth: parseInt(e.target.value, 10) }))
              }
            />
          </SettingRow>
          <Divider />
          <SettingRow
            id="jukebox-sequence-request-limit"
            title="Jukebox Sequence Request Limit"
            docsUrl="https://docs.remotefalcon.com/docs/docs/control-panel/account/remote-falcon-settings#jukebox-sequence-request-limit"
            description="Controls when a sequence can be requested if it already exists in the queue. Use 0 to allow any sequence to be requested at any time."
          >
            <TextField
              type="number"
              fullWidth
              label="Jukebox Sequence Request Limit"
              value={Number.isFinite(values.jukeboxRequestLimit) ? values.jukeboxRequestLimit : ''}
              onChange={(e) =>
                setValues((prev) => ({ ...prev, jukeboxRequestLimit: parseInt(e.target.value, 10) }))
              }
            />
          </SettingRow>
          <Divider />
          <SettingRow
            id="prevent-multiple-requests"
            title="Prevent Multiple Requests"
            docsUrl="https://docs.remotefalcon.com/docs/docs/control-panel/account/remote-falcon-settings#prevent-multiple-requests"
            description="Prevents a viewer from requesting more than one sequence while a song is currently playing."
          >
            <Switch
              name="checkIfRequested"
              color="primary"
              checked={values.checkIfRequested}
              onChange={(_e, v) => setValues((prev) => ({ ...prev, checkIfRequested: v }))}
            />
          </SettingRow>
          <Divider />
        </MainCard>
      </Grid>
      <StickyFormBar status={status} />
    </>
  );
};

export default JukeboxSettings;
