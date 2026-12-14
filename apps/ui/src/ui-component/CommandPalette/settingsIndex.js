import { isHostedBuild } from '../../utils/analytics/posthog';
import { LocationCheckMethod } from '../../utils/enum';

// Every searchable setting in the control panel. Each entry:
//   id        DOM id of the setting on its page (the palette navigates to
//             `${path}#${id}`; useScrollToHash scrolls + highlights it)
//   label     what the user searches for
//   path      route the setting lives on
//   area      shown in the result's hint ("Setting · <area>")
//   keywords  extra search terms (synonyms, the control's own field label)
//   requires  for settings that only render when another one is on:
//             { parent, when(show), hint }. When `when` is false the palette
//             lands on `parent` instead and shows "<hint> to see <label>".
//   action    danger/one-off button: search only jumps to it, never runs it
//
// The guard test (__tests__/settingsIndex.test.js) fails if an id here has
// no matching element in the page source, so a renamed/removed setting
// can't leave a result that lands on nothing.

const RF = '/control-panel/remote-falcon-settings';
const ACCOUNT = '/control-panel/account-settings';
const SEQ = '/control-panel/sequences';

const prefs = (show) => show?.preferences || {};
const psaOn = {
  parent: 'play-psa',
  when: (show) => !!prefs(show).psaEnabled,
  hint: 'Turn on Play PSA'
};
const locationMethod = (show) => prefs(show).locationCheckMethod || LocationCheckMethod.NONE;
const gpsCheck = {
  parent: 'viewer-present-mode',
  when: (show) => locationMethod(show) === LocationCheckMethod.GEO,
  hint: 'Set Viewer Present Mode to GPS Location'
};
const fppHealthOn = {
  parent: 'fpp-plugin-health',
  when: (show) => !!prefs(show).notificationPreferences?.enableFppHeartbeat,
  hint: 'Turn on FPP Plugin Health'
};

const SETTINGS = [
  // Remote Falcon Settings · Viewer Control
  { id: 'viewer-control', label: 'Viewer Control', path: `${RF}/viewer-control`, area: 'Viewer Control', keywords: ['enable show', 'go live', 'turn on', 'interactive'] },
  { id: 'viewer-control-mode', label: 'Viewer Control Mode', path: `${RF}/viewer-control`, area: 'Viewer Control', keywords: ['mode', 'jukebox', 'voting'] },

  // Remote Falcon Settings · Viewer Page
  { id: 'view-only-mode', label: 'Viewer Page View Only', path: `${RF}/viewer-page`, area: 'Viewer Page settings', keywords: ['read only', 'watch only', 'disable requests'] },
  { id: 'active-viewer-page', label: 'Active Viewer Page', path: `${RF}/viewer-page`, area: 'Viewer Page settings', keywords: ['live page', 'publish', 'current page'] },
  { id: 'self-hosted-redirect-url', label: 'Redirect URL', path: `${RF}/viewer-page`, area: 'Viewer Page settings', keywords: ['self hosted', 'pulsemesh', 'forward', 'external site'] },
  { id: 'viewer-page-title', label: 'Viewer Page Title', path: `${RF}/viewer-page`, area: 'Viewer Page settings', keywords: ['browser tab title', 'page name'] },
  { id: 'viewer-page-icon-url', label: 'Viewer Page Icon URL', path: `${RF}/viewer-page`, area: 'Viewer Page settings', keywords: ['favicon', 'tab icon', 'logo'] },
  { id: 'make-it-snow', label: 'Make it Snow', path: `${RF}/viewer-page`, area: 'Viewer Page settings', keywords: ['snow', 'snowfall', 'winter'] },

  // Remote Falcon Settings · Jukebox
  { id: 'jukebox-queue-depth', label: 'Jukebox Queue Depth', path: `${RF}/jukebox`, area: 'Jukebox', keywords: ['queue size', 'max queue', 'queue length'] },
  { id: 'jukebox-sequence-request-limit', label: 'Jukebox Sequence Request Limit', path: `${RF}/jukebox`, area: 'Jukebox', keywords: ['repeat limit', 'duplicate requests', 'request spacing'] },
  { id: 'prevent-multiple-requests', label: 'Prevent Multiple Requests', path: `${RF}/jukebox`, area: 'Jukebox', keywords: ['one request', 'spam', 'requests per viewer'] },

  // Remote Falcon Settings · Voting
  { id: 'prevent-multiple-votes', label: 'Prevent Multiple Votes', path: `${RF}/voting`, area: 'Voting', keywords: ['vote once', 'double voting'] },
  { id: 'reset-votes-after-round', label: 'Reset Votes After Round', path: `${RF}/voting`, area: 'Voting', keywords: ['clear votes', 'round reset'] },
  { id: 'daily-vote-limit', label: 'Daily Vote Limit', path: `${RF}/voting`, area: 'Voting', keywords: ['votes per show night', 'vote cap', 'max votes'] },
  { id: 'voting-exempt-devices', label: 'Voting-Exempt Devices', path: `${RF}/voting`, area: 'Voting', keywords: ['exempt ips', 'kiosk', 'allowlist'] },

  // Remote Falcon Settings · Interaction Safeguards
  { id: 'play-psa', label: 'Play PSA', path: `${RF}/safeguards`, area: 'Safeguards', keywords: ['psa', 'announcement', 'public service'] },
  { id: 'managed-psa', label: 'Managed PSA', path: `${RF}/safeguards`, area: 'Safeguards', keywords: ['psa', 'auto psa'], requires: psaOn },
  { id: 'psa-frequency', label: 'PSA Frequency', path: `${RF}/safeguards`, area: 'Safeguards', keywords: ['psa', 'announcement', 'how often'], requires: psaOn },
  { id: 'play-all-psas-at-cadence', label: 'Play all PSAs at cadence', path: `${RF}/safeguards`, area: 'Safeguards', keywords: ['psa', 'back to back', 'burst'], requires: psaOn },
  { id: 'check-viewer-present', label: 'Check Viewer Present', path: `${RF}/safeguards`, area: 'Safeguards', keywords: ['location check', 'geofence', 'presence'] },
  {
    id: 'viewer-present-mode',
    label: 'Viewer Present Mode',
    path: `${RF}/safeguards`,
    area: 'Safeguards',
    keywords: ['gps', 'location code', 'location method'],
    requires: {
      parent: 'check-viewer-present',
      when: (show) => locationMethod(show) !== LocationCheckMethod.NONE,
      hint: 'Turn on Check Viewer Present'
    }
  },
  { id: 'show-location', label: 'Show Location (location check)', path: `${RF}/safeguards`, area: 'Safeguards', keywords: ['location', 'coordinates', 'latitude', 'longitude', 'address'], requires: gpsCheck },
  { id: 'check-radius-in-miles', label: 'Check Radius', path: `${RF}/safeguards`, area: 'Safeguards', keywords: ['radius', 'distance', 'geofence', 'miles'], requires: gpsCheck },
  { id: 'additional-allowed-locations', label: 'Additional Allowed Locations', path: `${RF}/safeguards`, area: 'Safeguards', keywords: ['second location', 'extra location', 'multiple houses'], requires: gpsCheck },
  {
    id: 'location-code',
    label: 'Location Code',
    path: `${RF}/safeguards`,
    area: 'Safeguards',
    keywords: ['pin', 'passcode', 'code'],
    requires: {
      parent: 'viewer-present-mode',
      when: (show) => locationMethod(show) === LocationCheckMethod.CODE,
      hint: 'Set Viewer Present Mode to Code'
    }
  },
  { id: 'hide-sequence-after-played', label: 'Hide Sequence After Played', path: `${RF}/safeguards`, area: 'Safeguards', keywords: ['gray out', 'cooldown', 'hide played'] },
  { id: 'nightly-play-limit', label: 'Nightly Play Limit', path: `${RF}/safeguards`, area: 'Safeguards', keywords: ['plays per night', 'song cap', 'repeat limit'] },
  { id: 'block-viewer-ip-addresses', label: 'Block Viewer IP Addresses', path: `${RF}/safeguards`, area: 'Safeguards', keywords: ['ban', 'block ip', 'blocked ips'] },
  { id: 'exclude-ips-from-statistics', label: 'Exclude IPs From Statistics', path: `${RF}/safeguards`, area: 'Safeguards', keywords: ['exclude from stats', 'analytics', 'my ip', 'test device', 'this network'] },

  // Account · User Profile
  { id: 'first-name', label: 'First Name', path: `${ACCOUNT}/profile`, area: 'User Profile', keywords: ['name'] },
  { id: 'last-name', label: 'Last Name', path: `${ACCOUNT}/profile`, area: 'User Profile', keywords: ['surname', 'name'] },
  { id: 'show-name', label: 'Show Name', path: `${ACCOUNT}/profile`, area: 'User Profile', keywords: ['rename show', 'subdomain', 'show url'] },
  { id: 'email-address', label: 'Email Address', path: `${ACCOUNT}/profile`, area: 'User Profile', keywords: ['email', 'login', 'change email'] },
  { id: 'facebook-show-url', label: 'Facebook Show URL', path: `${ACCOUNT}/profile`, area: 'User Profile', keywords: ['facebook', 'social'] },
  { id: 'youtube-show-url', label: 'YouTube Show URL', path: `${ACCOUNT}/profile`, area: 'User Profile', keywords: ['youtube', 'video', 'social'] },

  // Account · Notifications
  { id: 'fpp-plugin-health', label: 'FPP Plugin Health', path: `${ACCOUNT}/notifications`, area: 'Notifications', keywords: ['heartbeat', 'plugin offline', 'fpp alert'] },
  { id: 'fpp-notify-only-if-viewer-control', label: 'Notify Only If Viewer Control is Enabled', path: `${ACCOUNT}/notifications`, area: 'Notifications', keywords: ['fpp alert', 'heartbeat'], requires: fppHealthOn },
  { id: 'fpp-renotify-after-minutes', label: 'Renotify After Minutes', path: `${ACCOUNT}/notifications`, area: 'Notifications', keywords: ['repeat alert', 'reminder interval', 'heartbeat'], requires: fppHealthOn },
  { id: 'analytics-beta', label: 'Analytics beta', path: `${ACCOUNT}/notifications`, area: 'Notifications', keywords: ['beta', 'early access'] },
  { id: 'setup-tips-emails', label: 'Setup tips & seasonal emails', path: `${ACCOUNT}/notifications`, area: 'Notifications', keywords: ['marketing email', 'newsletter', 'unsubscribe'], hostedOnly: true },

  // Account · security
  { id: 'change-password', label: 'Change Password', path: `${ACCOUNT}/password`, area: 'Change Password', keywords: ['password', 'reset password'] },
  { id: 'two-factor-authentication', label: 'Two-Factor Authentication', path: `${ACCOUNT}/two-factor`, area: 'Two-Factor Auth', keywords: ['2fa', 'mfa', 'authenticator', 'totp', 'recovery codes'] },

  // Account · Account (danger zone: jump only)
  { id: 'show-token', label: 'Rotate Show Token', path: `${ACCOUNT}/account`, area: 'Account', keywords: ['show token', 'fpp token', 'plugin key', 'regenerate token'], action: true },
  { id: 'request-api-access', label: 'API Access', path: `${ACCOUNT}/account`, area: 'Account', keywords: ['api', 'developer', 'refresh secret', 'api secret'], action: true },
  { id: 'delete-account', label: 'Delete Account', path: `${ACCOUNT}/account`, area: 'Account', keywords: ['close account', 'remove account'], action: true },

  // Sequences (table columns land on the column header)
  { id: 'sequences-col-displayName', label: 'Sequence display name', path: `${SEQ}/list`, area: 'Sequences', keywords: ['title', 'song name', 'rename sequence'] },
  { id: 'sequences-col-artist', label: 'Sequence artist', path: `${SEQ}/list`, area: 'Sequences', keywords: ['artist', 'band'] },
  { id: 'sequences-col-group', label: 'Sequence group', path: `${SEQ}/list`, area: 'Sequences', keywords: ['assign group', 'medley'] },
  { id: 'sequences-col-category', label: 'Sequence category', path: `${SEQ}/list`, area: 'Sequences', keywords: ['assign category', 'genre'] },
  { id: 'sequences-col-visible', label: 'Sequence visibility', path: `${SEQ}/list`, area: 'Sequences', keywords: ['hide sequence', 'show on page', 'visible'] },
  { id: 'sequences-col-imageUrl', label: 'Sequence image URL', path: `${SEQ}/list`, area: 'Sequences', keywords: ['artwork', 'album art', 'cover'] },
  { id: 'new-sequence-group', label: 'Create sequence group', path: `${SEQ}/groups`, area: 'Sequence Groups', keywords: ['new group', 'add group'] },
  { id: 'new-category', label: 'Create category', path: `${SEQ}/categories`, area: 'Categories', keywords: ['new category', 'add category'] },
  { id: 'categories-col-request-limit', label: 'Category request limit', path: `${SEQ}/categories`, area: 'Categories', keywords: ['request limit', 'spacing'] },
  { id: 'categories-col-nightly-play-limit', label: 'Category nightly play limit', path: `${SEQ}/categories`, area: 'Categories', keywords: ['plays per night', 'nightly play limit'] },
  { id: 'categories-col-no-back-to-back', label: 'No back-to-back (category)', path: `${SEQ}/categories`, area: 'Categories', keywords: ['consecutive', 'back to back'] },
  { id: 'psa-list', label: 'PSA sequences', path: `${SEQ}/special-roles`, area: 'Special Roles', keywords: ['psa', 'add psa', 'announcement', 'enable psa', 'psa order'] },
  { id: 'request-leader-sequence', label: 'Request leader sequence', path: `${SEQ}/special-roles`, area: 'Special Roles', keywords: ['leader', 'intro', 'bumper'] },
  { id: 'vote-leader-sequence', label: 'Vote leader sequence', path: `${SEQ}/special-roles`, area: 'Special Roles', keywords: ['leader', 'vote intro', 'bumper'] },

  // Viewer Page editor · Image Hosting
  { id: 'viewer-page-html', label: 'Viewer page HTML', path: '/control-panel/viewer-page', area: 'Viewer Page', keywords: ['edit page', 'customize page', 'code', 'html'] },
  { id: 'new-viewer-page', label: 'New viewer page', path: '/control-panel/viewer-page', area: 'Viewer Page', keywords: ['add page', 'create page'] },
  { id: 'upload-image', label: 'Upload image', path: '/control-panel/image-hosting', area: 'Image Hosting', keywords: ['image', 'host image', 'upload'] },

  // QR Code
  { id: 'qr-seasonal-preset', label: 'QR seasonal preset', path: '/control-panel/qr-code', area: 'QR Code', keywords: ['qr theme', 'christmas', 'halloween'] },
  { id: 'qr-foreground', label: 'QR foreground color', path: '/control-panel/qr-code', area: 'QR Code', keywords: ['qr color'] },
  { id: 'qr-gradient', label: 'QR gradient', path: '/control-panel/qr-code', area: 'QR Code', keywords: ['gradient end', 'qr color'] },
  { id: 'qr-background', label: 'QR background color', path: '/control-panel/qr-code', area: 'QR Code', keywords: ['qr color'] },
  { id: 'qr-dot-style', label: 'QR dot style', path: '/control-panel/qr-code', area: 'QR Code', keywords: ['dots', 'pattern'] },
  { id: 'qr-corner-style', label: 'QR corner style', path: '/control-panel/qr-code', area: 'QR Code', keywords: ['corners', 'eyes'] },
  { id: 'qr-center-icon', label: 'QR center icon', path: '/control-panel/qr-code', area: 'QR Code', keywords: ['logo', 'emblem'] },
  { id: 'qr-error-correction', label: 'QR error correction', path: '/control-panel/qr-code', area: 'QR Code', keywords: ['ecc'] },
  { id: 'qr-png-size', label: 'QR PNG size', path: '/control-panel/qr-code', area: 'QR Code', keywords: ['resolution', 'download size'] },
  { id: 'qr-yard-sign-card', label: 'QR yard-sign card', path: '/control-panel/qr-code', area: 'QR Code', keywords: ['yard sign', 'print', 'card caption'] },
  { id: 'qr-utm-tag', label: 'QR print campaign tag', path: '/control-panel/qr-code', area: 'QR Code', keywords: ['utm', 'tracking', 'campaign'] },

  // Shows Map
  { id: 'show-on-map', label: 'Show on the Shows Map', path: '/control-panel/shows-map', area: 'Shows Map', keywords: ['community map', 'opt in', 'map'] },
  { id: 'show-on-public-map', label: 'Show on the public map', path: '/control-panel/shows-map', area: 'Shows Map', keywords: ['public map', 'share location', 'map'] },
  {
    id: 'map-show-location',
    label: 'Show Location (map)',
    path: '/control-panel/shows-map',
    area: 'Shows Map',
    keywords: ['location', 'coordinates', 'address', 'map pin'],
    requires: {
      parent: 'show-on-map',
      when: (show) => !!(prefs(show).showOnMap || prefs(show).showOnMapPublic),
      hint: 'Turn on a map option'
    }
  }
];

const byId = new Map(SETTINGS.map((s) => [s.id, s]));

export const getSettings = () => SETTINGS.filter((s) => !s.hostedOnly || isHostedBuild);

// Where to land for a setting given the show's current state. Walks up
// `requires` until it reaches a setting that is rendered; `hint` is the
// step the user has to take at the place they land (null if the setting
// itself is visible).
export const resolveSettingTarget = (setting, show) => {
  let current = setting;
  let hint = null;
  while (current.requires && !current.requires.when(show)) {
    hint = current.requires.hint;
    current = byId.get(current.requires.parent);
  }
  return { id: current.id, hint: hint && `${hint} to see ${setting.label}` };
};

export default SETTINGS;
