import { gql } from '@apollo/client';

export const SIGN_UP = gql`
  mutation ($firstName: String, $lastName: String, $showName: String!, $marketingOptIn: Boolean) @api(name: controlPanel) {
    signUp(firstName: $firstName, lastName: $lastName, showName: $showName, marketingOptIn: $marketingOptIn)
  }
`;

// PRD-013 P0-5 — Account Settings marketing/lifecycle email consent toggle.
export const UPDATE_EMAIL_PREFERENCE = gql`
  mutation ($marketingOptIn: Boolean!) @api(name: controlPanel) {
    updateEmailPreference(marketingOptIn: $marketingOptIn)
  }
`;

export const FORGOT_PASSWORD = gql`
  mutation ($email: String!) @api(name: controlPanel) {
    forgotPassword(email: $email)
  }
`;

export const VERIFY_EMAIL = gql`
  mutation ($showToken: String!) @api(name: controlPanel) {
    verifyEmail(showToken: $showToken)
  }
`;

export const RESET_PASSWORD = gql`
  mutation @api(name: controlPanel) {
    resetPassword
  }
`;

export const UPDATE_PASSWORD = gql`
  mutation @api(name: controlPanel) {
    updatePassword
  }
`;

// TOTP 2FA enrollment + management. startMfaEnrollment mints the shared
// secret; confirmMfaEnrollment activates 2FA and returns the recovery
// codes EXACTLY ONCE. disableMfa / regenerateRecoveryCodes re-auth with
// EITHER the current password (base64 `Password` header, same as
// UPDATE_PASSWORD) OR a current TOTP code via the `code` arg.
export const START_MFA_ENROLLMENT = gql`
  mutation @api(name: controlPanel) {
    startMfaEnrollment {
      otpauthUri
      secret
    }
  }
`;

export const CONFIRM_MFA_ENROLLMENT = gql`
  mutation ($code: String!) @api(name: controlPanel) {
    confirmMfaEnrollment(code: $code) {
      recoveryCodes
    }
  }
`;

export const DISABLE_MFA = gql`
  mutation ($code: String) @api(name: controlPanel) {
    disableMfa(code: $code)
  }
`;

export const REGENERATE_RECOVERY_CODES = gql`
  mutation ($code: String) @api(name: controlPanel) {
    regenerateRecoveryCodes(code: $code) {
      recoveryCodes
    }
  }
`;

export const ADMIN_RESET_MFA = gql`
  mutation ($showSubdomain: String!) @api(name: controlPanel) {
    adminResetMfa(showSubdomain: $showSubdomain)
  }
`;

export const UPDATE_USER_PROFILE = gql`
  mutation ($userProfile: UserProfileInput!) @api(name: controlPanel) {
    updateUserProfile(userProfile: $userProfile)
  }
`;

export const REQUEST_API_ACCESS = gql`
  mutation @api(name: controlPanel) {
    requestApiAccess {
      apiAccessToken
      apiAccessSecret
      apiAccessActive
    }
  }
`;

export const REFRESH_API_SECRET = gql`
  mutation @api(name: controlPanel) {
    refreshApiSecret
  }
`;

// Rotates the show's FPP-plugin credential. Returns the new showToken plus
// a re-issued serviceToken that MUST be hot-swapped into the session before
// any further requests — the current JWT's identity claim (the old
// showToken) stops resolving the moment the rotation persists. That's also
// why this deliberately has no refetchQueries: a GET_SHOW refetch would race
// the swap and fire with the dead token.
export const ROTATE_SHOW_TOKEN = gql`
  mutation @api(name: controlPanel) {
    rotateShowToken {
      showToken
      serviceToken
    }
  }
`;

export const DELETE_ACCOUNT = gql`
  mutation @api(name: controlPanel) {
    deleteAccount
  }
`;

// Returns the persisted page list with server-minted pageIds + updatedAt
// (selected explicitly here so the UI can re-dispatch authoritative state
// instead of falling back to the pre-save local snapshot, which is missing
// pageId on freshly-created pages).
export const UPDATE_PAGES = gql`
  mutation ($pages: [PageInput]!) @api(name: controlPanel) {
    updatePages(pages: $pages) {
      name
      active
      html
      pageId
      updatedAt
    }
  }
`;

// RF Page Builder integration (PRD External Viewer Page API). Mints a
// short-lived launch URL embedding an HS256 JWT in the query param;
// the UI does window.location.assign(url) to hand the user off to
// RFPB's /launch route. Returns the full URL string.
export const LAUNCH_EXTERNAL_EDITOR = gql`
  mutation ($pageId: String!) @api(name: controlPanel) {
    launchExternalEditor(pageId: $pageId)
  }
`;

export const UPDATE_PREFERENCES = gql`
  mutation ($preferences: PreferenceInput!) @api(name: controlPanel) {
    updatePreferences(preferences: $preferences)
  }
`;

export const UPDATE_PSA_SEQUENCES = gql`
  mutation ($psaSequences: [PsaSequenceInput]!) @api(name: controlPanel) {
    updatePsaSequences(psaSequences: $psaSequences)
  }
`;

// PSA-v2 PR-5 — Special Roles tab mutations.
//
// UPDATE_PSA_ENABLED (Q1) — flips the soft-disable flag on a single
// PSA without rewriting the whole list. The Special Roles row Switch
// posts straight to this so it stays snappy on a phone.
//
// SET_NEXT_PSA_OVERRIDE (Q7) — operator pick of the next PSA to play.
// The PSA is queued at once and plays at the next sequence boundary; the
// backend clears Show.nextPsaOverride when it queues it, so read pending
// state from Show.pendingPsaOverride (#212). Pass `null` (or omit the
// variable) to cancel a pending override.
//
// SET_REQUEST_LEADER_SEQUENCE / SET_VOTE_LEADER_SEQUENCE (Q6) — leader
// dropdowns on the Special Roles tab. Pass `null` to clear.
export const UPDATE_PSA_ENABLED = gql`
  mutation ($name: String!, $enabled: Boolean!) @api(name: controlPanel) {
    updatePsaEnabled(name: $name, enabled: $enabled)
  }
`;

export const SET_NEXT_PSA_OVERRIDE = gql`
  mutation ($name: String) @api(name: controlPanel) {
    setNextPsaOverride(name: $name)
  }
`;

// FORCE_NEXT_SONG (#167) — force any active song to play next, stat-neutral
// (top-priority ownerOverride injection; doesn't inflate vote stats). Pass
// null to cancel a pending override.
export const FORCE_NEXT_SONG = gql`
  mutation ($name: String) @api(name: controlPanel) {
    forceNextSong(name: $name)
  }
`;

export const SET_REQUEST_LEADER_SEQUENCE = gql`
  mutation ($name: String) @api(name: controlPanel) {
    setRequestLeaderSequence(name: $name)
  }
`;

export const SET_VOTE_LEADER_SEQUENCE = gql`
  mutation ($name: String) @api(name: controlPanel) {
    setVoteLeaderSequence(name: $name)
  }
`;

export const UPDATE_SEQUENCES = gql`
  mutation ($sequences: [SequenceInput]!) @api(name: controlPanel) {
    updateSequences(sequences: $sequences)
  }
`;

export const UPDATE_SEQUENCE_GROUPS = gql`
  mutation ($sequenceGroups: [SequenceGroupInput]!) @api(name: controlPanel) {
    updateSequenceGroups(sequenceGroups: $sequenceGroups)
  }
`;

export const UPDATE_CATEGORIES = gql`
  mutation ($categories: [CategoryInput]!) @api(name: controlPanel) {
    updateCategories(categories: $categories)
  }
`;

export const UPDATE_SHOW = gql`
  mutation ($email: String!, $showName: String!) @api(name: controlPanel) {
    updateShow(email: $email, showName: $showName)
  }
`;

export const PLAY_SEQUENCE_FROM_CONTROL_PANEL = gql`
  mutation ($sequence: SequenceInput!) @api(name: controlPanel) {
    playSequenceFromControlPanel(sequence: $sequence)
  }
`;

export const DELETE_SINGLE_REQUEST = gql`
  mutation ($position: Int!) @api(name: controlPanel) {
    deleteSingleRequest(position: $position)
  }
`;

export const DELETE_ALL_REQUESTS = gql`
  mutation @api(name: controlPanel) {
    deleteAllRequests
  }
`;

export const RESET_ALL_VOTES = gql`
  mutation @api(name: controlPanel) {
    resetAllVotes
  }
`;

export const ADMIN_UPDATE_SHOW = gql`
  mutation ($show: ShowInput!) @api(name: controlPanel) {
    adminUpdateShow(show: $show)
  }
`;

export const DELETE_NOW_PLAYING = gql`
  mutation @api(name: controlPanel) {
    deleteNowPlaying
  }
`;

export const PURGE_STATS = gql`
  mutation @api(name: controlPanel) {
    purgeStats
  }
`;

export const DELETE_STATS_WITHIN_RANGE = gql`
  mutation ($startDate: Long!, $endDate: Long!, $timezone: String) @api(name: controlPanel) {
    deleteStatsWithinRange(startDate: $startDate, endDate: $endDate, timezone: $timezone)
  }
`;

// Admin notification CRUD. Used by the admin "Send a notification" tab.
//
// createNotification — type=ADMIN broadcast to every logged-in show.
// createNotificationForUser — type=USER targeted at a single show by
//   subdomain.
// updateNotification — edit subject/preview/message/link on an
//   existing ADMIN broadcast in-place. Dismissal state is keyed off
//   uuid client-side, so edits don't resurrect dismissed rows.
// deleteNotification — hard-delete from Mongo; visible rows disappear
//   on the next bell refresh.
export const CREATE_NOTIFICATION = gql`
  mutation ($notification: NotificationInput!) @api(name: controlPanel) {
    createNotification(notification: $notification)
  }
`;

export const CREATE_NOTIFICATION_FOR_USER = gql`
  mutation ($notification: NotificationInput!, $showSubdomain: String!) @api(name: controlPanel) {
    createNotificationForUser(notification: $notification, showSubdomain: $showSubdomain)
  }
`;

export const UPDATE_NOTIFICATION = gql`
  mutation ($uuid: String!, $notification: NotificationInput!) @api(name: controlPanel) {
    updateNotification(uuid: $uuid, notification: $notification)
  }
`;

export const DELETE_NOTIFICATION = gql`
  mutation ($uuid: String!) @api(name: controlPanel) {
    deleteNotification(uuid: $uuid)
  }
`;

