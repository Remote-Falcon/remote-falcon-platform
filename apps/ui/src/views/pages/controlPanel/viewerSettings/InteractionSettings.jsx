import { useCallback, useEffect, useState } from 'react';

import { useMutation } from '@apollo/client';
import SaveTwoToneIcon from '@mui/icons-material/SaveTwoTone';
import { Button, Grid, Divider, Typography, Switch, TextField, Autocomplete, IconButton, Tooltip, Stack } from '@mui/material';
import { IconChevronRight } from '@tabler/icons-react';
import _ from 'lodash';
import moment from 'moment/moment';
import { Link as RouterLink } from 'react-router-dom';

import ExcludeThisNetworkButton from '../../../../ui-component/ExcludeThisNetworkButton';
import IpListField from '../../../../ui-component/IpListField';
import MainCard from '../../../../ui-component/cards/MainCard';
import StickyFormBar from '../../../../ui-component/StickyFormBar';
import SettingRow from '../../../../ui-component/SettingRow';
import useAutoSave from '../../../../hooks/useAutoSave';

import { savePreferencesService } from '../../../../services/controlPanel/mutations.service';
import { useDispatch, useSelector } from '../../../../store';
import { setShow } from '../../../../store/slices/show';
import { LocationCheckMethod } from '../../../../utils/enum';
import { UPDATE_PREFERENCES } from '../../../../utils/graphql/controlPanel/mutations';
import { describeRejectedIpEntries } from '../../../../utils/ipEntry';
import { showAlert } from '../../globalPageHelpers';

const locationCheckMethods = [
  { label: 'GPS Location', id: 'GEO' },
  { label: 'Code', id: 'CODE' }
];

// Kept for backwards-compatible test coverage of the #66 chip-save
// regression guard. The list-management UI itself moved to the
// Sequences page → Special Roles tab in PSA-v2 PR-5, but the helper's
// contract (array-shape, normalized order, stamped lastPlayed) is
// still useful to keep pinned because the new tab uses the same shape
// when it persists wholesale add/remove ops.
export const buildPsaSequencesFromAutocompleteValue = (value) => {
  const safeValue = Array.isArray(value) ? value : [];
  const seqs = safeValue.map((psaSequence, index) => ({
    name: psaSequence?.label,
    order: index,
    lastPlayed: moment().format('YYYY-MM-DDTHH:mm:ss')
  }));
  const selected = safeValue.map((psaSequence) => ({
    label: psaSequence?.label,
    id: psaSequence?.label
  }));
  return { seqs, selected };
};

const InteractionSettings = () => {
  const dispatch = useDispatch();
  const { show } = useSelector((state) => state.show);

  const [updatePreferencesMutation] = useMutation(UPDATE_PREFERENCES);

  // Auto-saved preference subset. Booleans + numbers + the IP list all
  // funnel through useAutoSave; geolocation stays on explicit click-action
  // because it's a paired multi-field operation. PSA list management
  // moved to the Sequences page → Special Roles tab in PSA-v2 PR-5.
  const [values, setValues] = useState({
    psaEnabled: !!show?.preferences?.psaEnabled,
    managePsa: !!show?.preferences?.managePsa,
    psaFrequency: show?.preferences?.psaFrequency ?? 0,
    // PSA-v2 PR-5 (Q4) — toggle next to PSA Frequency. False default
    // preserves the existing single-PSA-per-tick rotation behavior.
    playAllPsas: !!show?.preferences?.playAllPsas,
    locationCheckMethod: show?.preferences?.locationCheckMethod || LocationCheckMethod.NONE,
    allowedRadius: show?.preferences?.allowedRadius ?? 0,
    locationCode: show?.preferences?.locationCode ?? 0,
    hideSequenceCount: show?.preferences?.hideSequenceCount ?? 0,
    nightlyPlayLimit: show?.preferences?.nightlyPlayLimit ?? 0,
    blockedViewerIps: show?.preferences?.blockedViewerIps || [],
    statsExcludedIps: show?.preferences?.statsExcludedIps || [],
    additionalGpsLocations: show?.preferences?.additionalGpsLocations || []
  });

  useEffect(() => {
    setValues({
      psaEnabled: !!show?.preferences?.psaEnabled,
      managePsa: !!show?.preferences?.managePsa,
      psaFrequency: show?.preferences?.psaFrequency ?? 0,
      playAllPsas: !!show?.preferences?.playAllPsas,
      locationCheckMethod: show?.preferences?.locationCheckMethod || LocationCheckMethod.NONE,
      allowedRadius: show?.preferences?.allowedRadius ?? 0,
      locationCode: show?.preferences?.locationCode ?? 0,
      hideSequenceCount: show?.preferences?.hideSequenceCount ?? 0,
      nightlyPlayLimit: show?.preferences?.nightlyPlayLimit ?? 0,
      blockedViewerIps: show?.preferences?.blockedViewerIps || [],
      statsExcludedIps: show?.preferences?.statsExcludedIps || [],
      additionalGpsLocations: show?.preferences?.additionalGpsLocations || []
    });
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [show?.preferences]);

  // Click-action state — not auto-saved.
  const [currentLatitude, setCurrentLatitude] = useState(0.0);
  const [currentLongitude, setCurrentLongitude] = useState(0.0);

  const checkViewerPresent = values.locationCheckMethod !== LocationCheckMethod.NONE;

  const refreshLocation = useCallback(() => {
    if (!('geolocation' in navigator)) {
      return;
    }
    navigator.geolocation.getCurrentPosition(
      (position) => {
        setCurrentLatitude(position.coords.latitude.toFixed(5));
        setCurrentLongitude(position.coords.longitude.toFixed(5));
      },
      () => {
        // Detection failed (permission denied / unavailable / timeout). Leave
        // the fields as-is so the inline "could not be detected" hint shows and
        // the owner can type their coordinates into the fields below.
      },
      // enableHighAccuracy requests a GPS-grade fix instead of the coarse
      // wifi/IP estimate that can land a mile off.
      { enableHighAccuracy: true, timeout: 10000, maximumAge: 0 }
    );
  }, []);

  useEffect(() => {
    refreshLocation();
  }, [refreshLocation]);

  const isValid = useCallback(
    () =>
      Number.isFinite(values.psaFrequency) &&
      Number.isFinite(values.allowedRadius) &&
      Number.isFinite(values.locationCode) &&
      Number.isFinite(values.hideSequenceCount) &&
      Number.isFinite(values.nightlyPlayLimit),
    [values]
  );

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

  const status = useAutoSave(values, save, { isValid });

  // Click-action saves — left explicit by design.
  const handleCheckViewerPresentSwitch = (_event, value) => {
    setValues((prev) => ({
      ...prev,
      locationCheckMethod: value ? LocationCheckMethod.GEO : LocationCheckMethod.NONE
    }));
  };

  const saveCustomLocation = () => {
    setValues((prev) => ({
      ...prev,
      // Folding lat/long into the auto-saved set on click means they ride
      // the next debounced UPDATE_PREFERENCES like everything else.
      // Stored on `show.preferences` not in `values` until then.
    }));
    const updatedPreferences = _.cloneDeep({
      ...show?.preferences,
      showLatitude: parseFloat(currentLatitude),
      showLongitude: parseFloat(currentLongitude)
    });
    savePreferencesService(updatedPreferences, updatePreferencesMutation, (response) => {
      if (response?.success) {
        dispatch(setShow({ ...show, preferences: response.preferences ?? updatedPreferences }));
      }
      showAlert(dispatch, response?.toast);
      const dropped = describeRejectedIpEntries(response?.rejectedIpEntries);
      if (dropped) showAlert(dispatch, { alert: 'warning', message: dropped });
    });
  };

  // #16 — additional allowed GPS locations (auto-saved with the rest of `values`).
  const addGpsLocation = () =>
    setValues((prev) => ({
      ...prev,
      additionalGpsLocations: [...(prev.additionalGpsLocations || []), { latitude: null, longitude: null }]
    }));

  const updateGpsLocation = (index, field, value) =>
    setValues((prev) => {
      const next = [...(prev.additionalGpsLocations || [])];
      next[index] = { ...next[index], [field]: value === '' ? null : parseFloat(value) };
      return { ...prev, additionalGpsLocations: next };
    });

  const removeGpsLocation = (index) =>
    setValues((prev) => ({
      ...prev,
      additionalGpsLocations: (prev.additionalGpsLocations || []).filter((_, i) => i !== index)
    }));

  const getSelectedLocationCheckMethod = () => {
    let selected = {};
    _.forEach(locationCheckMethods, (method) => {
      if (method.id === values.locationCheckMethod) selected = method;
    });
    return selected;
  };

  return (
    <>
      <Grid item xs={12}>
        <MainCard content={false}>
          <Divider />
          <SettingRow
            id="play-psa"
            title="Play PSA"
            docsUrl="https://docs.remotefalcon.com/docs/docs/control-panel/account/remote-falcon-settings#play-psa"
            description="Enables the ability to play a PSA sequence after a specified number of requests or votes."
          >
            <Switch
              name="psaEnabled"
              color="primary"
              checked={values.psaEnabled}
              onChange={(_e, v) => setValues((prev) => ({ ...prev, psaEnabled: v }))}
            />
          </SettingRow>
          {values.psaEnabled && (
            <>
              <Divider />
              <SettingRow
                id="managed-psa"
                title="Managed PSA"
                docsUrl="https://docs.remotefalcon.com/docs/docs/control-panel/account/remote-falcon-settings#managed-psa"
                description="Gives Remote Falcon the ability to fully manage your PSA and control when it plays, even if requests or votes are not being made."
                indent={1}
              >
                <Switch
                  name="managePsa"
                  color="primary"
                  checked={values.managePsa}
                  onChange={(_e, v) => setValues((prev) => ({ ...prev, managePsa: v }))}
                />
              </SettingRow>
              <Divider />
              {/*
                PSA-v2 PR-5 — the PSA list management UI (Autocomplete with
                multi-select chips) moved to the Sequences page → Special
                Roles tab. This redirect keeps the affordance discoverable
                from the old location for existing users until everyone has
                learned the new path. On ship-day a global admin bell
                notification (PRD-002) announces the move, so the redirect
                is the safety net rather than the primary path.
              */}
              <SettingRow
                id="psa-sequences"
                title="PSA Sequences"
                docsUrl="https://docs.remotefalcon.com/docs/docs/control-panel/account/remote-falcon-settings#psa-sequences"
                description="PSA management moved to the Sequences page. Add, remove, enable, and choose the next PSA to play from a single place."
                indent={1}
                data-testid="psa-redirect"
              >
                <Button
                  component={RouterLink}
                  to="/control-panel/sequences/special-roles"
                  variant="outlined"
                  endIcon={<IconChevronRight size={16} />}
                  data-testid="manage-psas-link"
                >
                  Manage PSAs
                </Button>
              </SettingRow>
              <Divider />
              <SettingRow
                id="psa-frequency"
                title="PSA Frequency"
                docsUrl="https://docs.remotefalcon.com/docs/docs/control-panel/account/remote-falcon-settings#psa-frequency"
                description="Controls how often a PSA is played."
                indent={1}
              >
                <TextField
                  type="number"
                  fullWidth
                  label="PSA Frequency"
                  value={Number.isFinite(values.psaFrequency) ? values.psaFrequency : ''}
                  onChange={(e) => setValues((prev) => ({ ...prev, psaFrequency: parseInt(e.target.value, 10) }))}
                />
              </SettingRow>
              <Divider />
              {/*
                PSA-v2 PR-5 (Q4) — "Play all PSAs at cadence" toggle. When
                on, the cadence tick bursts ALL enabled PSAs in `order`
                ascending instead of picking one round-robin. PR-2 owns
                the burst implementation; this toggle just persists the
                preference. Default false keeps the rotation behavior
                unchanged on first deploy.
              */}
              <SettingRow
                id="play-all-psas-at-cadence"
                title="Play all PSAs at cadence"
                docsUrl="https://docs.remotefalcon.com/docs/docs/control-panel/account/remote-falcon-settings#play-all-psas-at-cadence"
                description="Burst every enabled PSA back-to-back at each cadence tick instead of rotating one at a time."
                indent={1}
              >
                <Switch
                  name="playAllPsas"
                  color="primary"
                  checked={values.playAllPsas}
                  onChange={(_e, v) => setValues((prev) => ({ ...prev, playAllPsas: v }))}
                  inputProps={{
                    'aria-label': 'Play all PSAs at cadence',
                    'data-testid': 'play-all-psas-toggle'
                  }}
                />
              </SettingRow>
            </>
          )}
          <Divider />
          <SettingRow
            id="check-viewer-present"
            title="Check Viewer Present"
            docsUrl="https://docs.remotefalcon.com/docs/docs/control-panel/account/remote-falcon-settings#check-viewer-present"
            description="Enables checks to make sure the viewer is present before placing requests or votes."
          >
            <Switch color="primary" checked={checkViewerPresent} onChange={handleCheckViewerPresentSwitch} />
          </SettingRow>
          {checkViewerPresent && (
            <>
              <Divider />
              <SettingRow
                id="viewer-present-mode"
                title="Viewer Present Mode"
                docsUrl="https://docs.remotefalcon.com/docs/docs/control-panel/account/remote-falcon-settings#viewer-present-mode"
                description="The method in which you want to check that your viewer is present."
                indent={1}
              >
                <Autocomplete
                  disableClearable
                  options={locationCheckMethods}
                  value={getSelectedLocationCheckMethod()}
                  renderInput={(params) => <TextField {...params} label="" />}
                  onChange={(_e, v) => setValues((prev) => ({ ...prev, locationCheckMethod: v?.id }))}
                />
              </SettingRow>
              {values.locationCheckMethod === LocationCheckMethod.GEO && (
                <>
                  <Divider />
                  <SettingRow
                    id="show-location"
                    title="Show Location"
                    docsUrl="https://docs.remotefalcon.com/docs/docs/control-panel/account/remote-falcon-settings#show-location"
                    description={
                      <>
                        Location of the show. Defaults to detected location, but can be changed if needed.
                        {currentLatitude === 0 && currentLongitude === 0 && (
                          <Typography component="div" color="#f44336">
                            Location could not be detected! Please ensure location permissions are allowed.
                          </Typography>
                        )}
                      </>
                    }
                    indent={2}
                  >
                    <Grid container alignItems="center" justifyContent="space-between" spacing={1}>
                      <Grid item xs={11} md={5} lg={5}>
                        <TextField
                          fullWidth
                          label="Latitude"
                          type="text"
                          value={currentLatitude}
                          onChange={(e) => setCurrentLatitude(e?.target?.value)}
                        />
                      </Grid>
                      <Grid item xs={11} md={5} lg={5}>
                        <TextField
                          fullWidth
                          label="Longitude"
                          type="text"
                          value={currentLongitude}
                          onChange={(e) => setCurrentLongitude(e?.target?.value)}
                        />
                      </Grid>
                      <Grid item xs={1} md={1} lg={1}>
                        <Tooltip placement="top" title="Save Custom Location">
                          <IconButton color="primary" size="large" onClick={saveCustomLocation}>
                            <SaveTwoToneIcon sx={{ fontSize: '1.5rem' }} />
                          </IconButton>
                        </Tooltip>
                      </Grid>
                    </Grid>
                    <Typography variant="h5" style={{ paddingTop: '1em' }}>
                      Saved Location: {show?.preferences?.showLatitude}, {show?.preferences?.showLongitude}
                    </Typography>
                  </SettingRow>
                  <Divider />
                  <SettingRow
                    id="check-radius-in-miles"
                    title="Check Radius (in miles)"
                    docsUrl="https://docs.remotefalcon.com/docs/docs/control-panel/account/remote-falcon-settings#check-radius-in-miles"
                    description="This number, in miles, determines how close the viewer should be to your location (or any additional location) in order to request or vote. New shows start at 1 mile."
                    indent={2}
                  >
                    <TextField
                      fullWidth
                      label="Check Radius"
                      type="number"
                      step="any"
                      value={Number.isFinite(values.allowedRadius) ? values.allowedRadius : ''}
                      onChange={(e) => setValues((prev) => ({ ...prev, allowedRadius: parseFloat(e.target.value) }))}
                    />
                  </SettingRow>
                  <Divider />
                  <SettingRow
                    id="additional-allowed-locations"
                    title="Additional Allowed Locations"
                    docsUrl="https://docs.remotefalcon.com/docs/docs/control-panel/account/remote-falcon-settings#additional-allowed-locations"
                    description="Permit voting/requests from more than one place (e.g. family watching on a shared camera at another house). A viewer within the Check Radius of your main location OR any of these may participate. Same radius applies to all."
                    indent={2}
                  >
                    <Stack spacing={1}>
                      {(values.additionalGpsLocations || []).map((loc, index) => (
                        <Stack direction="row" spacing={1} key={index} alignItems="center">
                          <TextField
                            fullWidth
                            type="number"
                            label="Latitude"
                            value={loc?.latitude ?? ''}
                            onChange={(e) => updateGpsLocation(index, 'latitude', e.target.value)}
                          />
                          <TextField
                            fullWidth
                            type="number"
                            label="Longitude"
                            value={loc?.longitude ?? ''}
                            onChange={(e) => updateGpsLocation(index, 'longitude', e.target.value)}
                          />
                          <Button size="small" color="error" onClick={() => removeGpsLocation(index)}>
                            Remove
                          </Button>
                        </Stack>
                      ))}
                      <Button variant="outlined" size="small" onClick={addGpsLocation}>
                        Add Location
                      </Button>
                    </Stack>
                  </SettingRow>
                </>
              )}
              {values.locationCheckMethod === LocationCheckMethod.CODE && (
                <>
                  <Divider />
                  <SettingRow
                    id="location-code"
                    title="Location Code"
                    docsUrl="https://docs.remotefalcon.com/docs/docs/control-panel/account/remote-falcon-settings#location-code"
                    description="This is the numerical code that will be entered by your viewer when requesting a sequence."
                    indent={2}
                  >
                    <TextField
                      fullWidth
                      label="Location Code"
                      type="number"
                      value={Number.isFinite(values.locationCode) ? values.locationCode : ''}
                      onChange={(e) => setValues((prev) => ({ ...prev, locationCode: parseInt(e.target.value, 10) }))}
                    />
                  </SettingRow>
                </>
              )}
            </>
          )}
          <Divider />
          <SettingRow
            id="hide-sequence-after-played"
            title="Hide Sequence After Played"
            docsUrl="https://docs.remotefalcon.com/docs/docs/control-panel/account/remote-falcon-settings#hide-sequence-after-played"
            description="When a requested or voted-in sequence finishes, it is grayed out on the viewer page until this number of sequences has played. If set to 0, the sequence stays available after it is played."
          >
            <TextField
              fullWidth
              label="Hide Sequence After Played"
              type="number"
              value={Number.isFinite(values.hideSequenceCount) ? values.hideSequenceCount : ''}
              onChange={(e) => setValues((prev) => ({ ...prev, hideSequenceCount: parseInt(e.target.value, 10) }))}
            />
          </SettingRow>
          <Divider />
          <SettingRow
            id="nightly-play-limit"
            title="Nightly Play Limit"
            docsUrl="https://docs.remotefalcon.com/docs/docs/control-panel/account/remote-falcon-settings#nightly-play-limit"
            description="The maximum number of times any single song may play per night, so no one song dominates the show. When a song reaches this limit it won&apos;t be picked again until the next night. Set to 0 for no limit."
          >
            <TextField
              fullWidth
              label="Nightly Play Limit"
              type="number"
              value={Number.isFinite(values.nightlyPlayLimit) ? values.nightlyPlayLimit : ''}
              onChange={(e) => setValues((prev) => ({ ...prev, nightlyPlayLimit: parseInt(e.target.value, 10) }))}
            />
          </SettingRow>
          <Divider />
          <SettingRow
            id="block-viewer-ip-addresses"
            title="Block Viewer IP Addresses"
            docsUrl="https://docs.remotefalcon.com/docs/docs/control-panel/account/remote-falcon-settings#block-viewer-ip-addresses"
            description="Adding an IP address here will prevent the device from being able to request or vote on a sequence. Accepts a single address, a CIDR block (203.0.113.0/24), or a range (203.0.113.10-203.0.113.40). After entering an address, press enter, or use Exclude this network to add the network you&apos;re on now."
          >
            <IpListField
              label="Blocked IPs"
              value={values.blockedViewerIps}
              onChange={(v) => setValues((prev) => ({ ...prev, blockedViewerIps: v }))}
            />
          </SettingRow>
          <Divider />
          <SettingRow
            id="exclude-ips-from-statistics"
            title="Exclude IPs From Statistics"
            docsUrl="https://docs.remotefalcon.com/docs/docs/control-panel/account/remote-falcon-settings#exclude-ips-from-statistics"
            description="Requests, votes, and page views from these IP addresses are kept out of your statistics — handy for excluding your own test/recording devices, or a workplace whose traffic leaves from many addresses. The interaction still works; it just is not counted. Remote Falcon only sees each viewer&apos;s public IP, so enter your network&apos;s public address, not one from inside your home network (192.168.x.x, 10.x.x.x). Accepts a single address, a CIDR block (203.0.113.0/24), or a range (203.0.113.10-203.0.113.40). After entering an address, press enter."
          >
            <IpListField
              label="Excluded IPs"
              value={values.statsExcludedIps}
              onChange={(v) => setValues((prev) => ({ ...prev, statsExcludedIps: v }))}
            />
            <ExcludeThisNetworkButton
              value={values.statsExcludedIps}
              onChange={(v) => setValues((prev) => ({ ...prev, statsExcludedIps: v }))}
            />
          </SettingRow>
          <Divider />
        </MainCard>
      </Grid>
      <StickyFormBar status={status} />
    </>
  );
};

export default InteractionSettings;
