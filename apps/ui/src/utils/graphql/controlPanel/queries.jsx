import { gql } from '@apollo/client';

export const SIGN_IN = gql`
  query @api(name: controlPanel) {
    signIn {
      showToken
      email
      showName
      showSubdomain
      emailVerified
      marketingOptIn
      createdDate
      lastLoginDate
      expireDate
      pluginVersion
      fppVersion
      lastLoginIp
      showRole
      playingNow
      playingNext
      serviceToken
      mfaEnabled
      apiAccess {
        apiAccessActive
        apiAccessToken
      }
      userProfile {
        firstName
        lastName
        facebookUrl
        youtubeUrl
        lastTokenResetDate
      }
      preferences {
        viewerControlEnabled
        viewerPageViewOnly
        viewerControlMode
        resetVotes
        jukeboxDepth
        locationCheckMethod
        showLatitude
        showLongitude
        allowedRadius
        checkIfVoted
        checkIfRequested
        psaEnabled
        psaFrequency
        jukeboxRequestLimit
        locationCode
        hideSequenceCount
        nightlyPlayLimit
        makeItSnow
        managePsa
        playAllPsas
        sequencesPlayed
        pageTitle
        pageIconUrl
        showOnMap
        showOnMapPublic
        selfHostedRedirectUrl
        blockedViewerIps
        dailyVoteLimit
        votingExemptIps
        statsExcludedIps
        additionalGpsLocations {
          latitude
          longitude
        }
        notificationPreferences {
          enableFppHeartbeat
          fppHeartbeatIfControlEnabled
          fppHeartbeatRenotifyAfterMinutes
          fppHeartbeatLastNotification
        }
        analyticsBetaOptIn
      }
      sequences {
        name
        key
        displayName
        duration
        visible
        index
        order
        imageUrl
        active
        visibilityCount
        type
        group
        category
        artist
      }
      sequenceGroups {
        name
        visibilityCount
      }
      categories {
        name
        requestLimit
        antiConsecutive
        color
        displayOrder
        nightlyPlayLimit
      }
      psaSequences {
        name
        order
        lastPlayed
        enabled
      }
      requestLeaderSequence
      voteLeaderSequence
      nextPsaOverride
      pendingPsaOverride
      pages {
        name
        active
        html
        pageId
        updatedAt
      }
      requests {
        sequence {
          name
        }
        position
        ownerRequested
      }
      votes {
        sequence {
          name
        }
        votes
        lastVoteTime
        ownerVoted
      }
      activeViewers {
        ipAddress
        visitDateTime
      }
    }
  }
`;

// TOTP 2FA step two. Called with the short-lived MFA-pending token from
// signIn as a per-call Bearer header — that token is only valid for this
// query and must never be stored. Accepts a 6-digit TOTP code or a
// recovery code (XXXXX-XXXXX) and returns the full Show with the real
// 30-day serviceToken; the selection mirrors SIGN_IN.
export const VERIFY_MFA = gql`
  query ($code: String!) @api(name: controlPanel) {
    verifyMfa(code: $code) {
      showToken
      email
      showName
      showSubdomain
      emailVerified
      marketingOptIn
      createdDate
      lastLoginDate
      expireDate
      pluginVersion
      fppVersion
      lastLoginIp
      showRole
      playingNow
      playingNext
      serviceToken
      mfaEnabled
      apiAccess {
        apiAccessActive
        apiAccessToken
      }
      userProfile {
        firstName
        lastName
        facebookUrl
        youtubeUrl
        lastTokenResetDate
      }
      preferences {
        viewerControlEnabled
        viewerPageViewOnly
        viewerControlMode
        resetVotes
        jukeboxDepth
        locationCheckMethod
        showLatitude
        showLongitude
        allowedRadius
        checkIfVoted
        checkIfRequested
        psaEnabled
        psaFrequency
        jukeboxRequestLimit
        locationCode
        hideSequenceCount
        nightlyPlayLimit
        makeItSnow
        managePsa
        playAllPsas
        sequencesPlayed
        pageTitle
        pageIconUrl
        showOnMap
        showOnMapPublic
        selfHostedRedirectUrl
        blockedViewerIps
        dailyVoteLimit
        votingExemptIps
        statsExcludedIps
        additionalGpsLocations {
          latitude
          longitude
        }
        notificationPreferences {
          enableFppHeartbeat
          fppHeartbeatIfControlEnabled
          fppHeartbeatRenotifyAfterMinutes
          fppHeartbeatLastNotification
        }
        analyticsBetaOptIn
      }
      sequences {
        name
        key
        displayName
        duration
        visible
        index
        order
        imageUrl
        active
        visibilityCount
        type
        group
        category
        artist
      }
      sequenceGroups {
        name
        visibilityCount
      }
      categories {
        name
        requestLimit
        antiConsecutive
        color
        displayOrder
        nightlyPlayLimit
      }
      psaSequences {
        name
        order
        lastPlayed
        enabled
      }
      requestLeaderSequence
      voteLeaderSequence
      nextPsaOverride
      pendingPsaOverride
      pages {
        name
        active
        html
        pageId
        updatedAt
      }
      requests {
        sequence {
          name
        }
        position
        ownerRequested
      }
      votes {
        sequence {
          name
        }
        votes
        lastVoteTime
        ownerVoted
      }
      activeViewers {
        ipAddress
        visitDateTime
      }
    }
  }
`;

export const VERIFY_PASSWORD_RESET_LINK = gql`
  query ($passwordResetLink: String!) @api(name: controlPanel) {
    verifyPasswordResetLink(passwordResetLink: $passwordResetLink) {
      serviceToken
    }
  }
`;

export const GET_SHOW = gql`
  query @api(name: controlPanel) {
    getShow {
      showToken
      email
      showName
      showSubdomain
      emailVerified
      marketingOptIn
      createdDate
      lastLoginDate
      expireDate
      pluginVersion
      fppVersion
      lastLoginIp
      showRole
      playingNow
      playingNext
      serviceToken
      mfaEnabled
      apiAccess {
        apiAccessActive
        apiAccessToken
      }
      userProfile {
        firstName
        lastName
        facebookUrl
        youtubeUrl
        lastTokenResetDate
      }
      preferences {
        viewerControlEnabled
        viewerPageViewOnly
        viewerControlMode
        resetVotes
        jukeboxDepth
        locationCheckMethod
        showLatitude
        showLongitude
        allowedRadius
        checkIfVoted
        checkIfRequested
        psaEnabled
        psaFrequency
        jukeboxRequestLimit
        locationCode
        hideSequenceCount
        nightlyPlayLimit
        makeItSnow
        managePsa
        playAllPsas
        sequencesPlayed
        pageTitle
        pageIconUrl
        showOnMap
        showOnMapPublic
        selfHostedRedirectUrl
        blockedViewerIps
        dailyVoteLimit
        votingExemptIps
        statsExcludedIps
        additionalGpsLocations {
          latitude
          longitude
        }
        notificationPreferences {
          enableFppHeartbeat
          fppHeartbeatIfControlEnabled
          fppHeartbeatRenotifyAfterMinutes
          fppHeartbeatLastNotification
        }
        analyticsBetaOptIn
      }
      sequences {
        name
        key
        displayName
        duration
        visible
        index
        order
        imageUrl
        active
        visibilityCount
        type
        group
        category
        artist
      }
      sequenceGroups {
        name
        visibilityCount
      }
      categories {
        name
        requestLimit
        antiConsecutive
        color
        displayOrder
        nightlyPlayLimit
      }
      psaSequences {
        name
        order
        lastPlayed
        enabled
      }
      requestLeaderSequence
      voteLeaderSequence
      nextPsaOverride
      pendingPsaOverride
      pages {
        name
        active
        html
        pageId
        updatedAt
      }
      requests {
        sequence {
          name
        }
        position
        ownerRequested
      }
      votes {
        sequence {
          name
        }
        votes
        lastVoteTime
        ownerVoted
      }
      activeViewers {
        ipAddress
        visitDateTime
      }
    }
  }
`;

// Lean selection for the dashboard's 5s poll (and the PSA quick-play
// refetch). Consumers merge the result into Redux with a SHALLOW spread
// ({ ...show, ...data.getShow }), so the contract is:
//   - Top-level fields OMITTED here keep their value from the initial
//     full GET_SHOW load in JWTContext — that's how we drop pages[]
//     (operator page HTML rode the poll every 5s), apiAccess tokens,
//     userProfile, activeViewers, and the identity scalars that can't
//     change mid-session.
//   - Top-level fields KEPT here replace the whole object, so their
//     sub-selections must stay identical to GET_SHOW's or the missing
//     sub-fields get nulled in Redux on the first poll tick.
// Selection sets are duplicated from GET_SHOW on purpose — NEVER use a
// GraphQL fragment in this app (MultiAPILink hangs forever on any
// document with a FragmentDefinition; see PR #146).
export const GET_SHOW_DASHBOARD_POLL = gql`
  query @api(name: controlPanel) {
    getShow {
      playingNow
      playingNext
      pluginVersion
      fppVersion
      requestLeaderSequence
      voteLeaderSequence
      nextPsaOverride
      pendingPsaOverride
      preferences {
        viewerControlEnabled
        viewerPageViewOnly
        viewerControlMode
        resetVotes
        jukeboxDepth
        locationCheckMethod
        showLatitude
        showLongitude
        allowedRadius
        checkIfVoted
        checkIfRequested
        psaEnabled
        psaFrequency
        jukeboxRequestLimit
        locationCode
        hideSequenceCount
        nightlyPlayLimit
        makeItSnow
        managePsa
        playAllPsas
        sequencesPlayed
        pageTitle
        pageIconUrl
        showOnMap
        showOnMapPublic
        selfHostedRedirectUrl
        blockedViewerIps
        dailyVoteLimit
        votingExemptIps
        statsExcludedIps
        additionalGpsLocations {
          latitude
          longitude
        }
        notificationPreferences {
          enableFppHeartbeat
          fppHeartbeatIfControlEnabled
          fppHeartbeatRenotifyAfterMinutes
          fppHeartbeatLastNotification
        }
        analyticsBetaOptIn
      }
      sequences {
        name
        key
        displayName
        duration
        visible
        index
        order
        imageUrl
        active
        visibilityCount
        type
        group
        category
        artist
      }
      psaSequences {
        name
        order
        lastPlayed
        enabled
      }
      requests {
        sequence {
          name
        }
        position
        ownerRequested
      }
      votes {
        sequence {
          name
        }
        votes
        lastVoteTime
        ownerVoted
      }
    }
  }
`;

// V15 — request → play conversion funnel for the Sequences analytics tab.
export const REQUEST_CONVERSION = gql`
  query ($startDate: Long!, $endDate: Long!, $timezone: String) @api(name: controlPanel) {
    requestConversion(startDate: $startDate, endDate: $endDate, timezone: $timezone) {
      attempted
      accepted
      rejected
      conversionRate
      rejectionsByReason {
        reason
        count
      }
    }
  }
`;

// V16 — PSA effectiveness panel for the Sequences analytics tab.
export const PSA_EFFECTIVENESS = gql`
  query ($timezone: String) @api(name: controlPanel) {
    psaEffectiveness(timezone: $timezone) {
      psaPlays {
        name
        lastPlayedMs
        viewersAround
        requestsBefore
        requestsAfter
      }
    }
  }
`;

export const DASHBOARD_LIVE_STATS = gql`
  query ($startDate: Long!, $endDate: Long!, $timezone: String) @api(name: controlPanel) {
    dashboardLiveStats(startDate: $startDate, endDate: $endDate, timezone: $timezone) {
      playingNow
      playingNext
      currentRequests
      totalRequests
      currentVotes
      totalVotes
      currentViewers
      medianDwellSecondsTonight
      lastHeartbeatMs
      pluginConnected
      heartbeatGaps {
        startedAtMs
        endedAtMs
      }
      versionChanges {
        atMs
        pluginVersion
        fppVersion
      }
    }
  }
`;
export const DASHBOARD_STATS = gql`
  query ($startDate: Long!, $endDate: Long!, $timezone: String) @api(name: controlPanel) {
    dashboardStats(startDate: $startDate, endDate: $endDate, timezone: $timezone) {
      page {
        date
        total
        unique
      }
      jukeboxByDate {
        date
        total
        sequences {
          name
          total
        }
      }
      jukeboxBySequence {
        sequences {
          name
          total
        }
      }
      votingByDate {
        date
        total
        sequences {
          name
          total
        }
      }
      votingBySequence {
        sequences {
          name
          total
        }
      }
      votingWinByDate {
        date
        total
        sequences {
          name
          total
        }
      }
      votingWinBySequence {
        sequences {
          name
          total
        }
      }
      qrVisits {
        unique
        total
      }
    }
  }
`;

export const WRAPPED_SUMMARY = gql`
  query ($token: String!, $season: String!, $year: Int!, $timezone: String) @api(name: controlPanel) {
    wrappedSummary(token: $token, season: $season, year: $year, timezone: $timezone) {
      showName
      season
      year
      startDate
      endDate
      seasonComplete
      activeNights
      uniqueViewers
      totalPageHits
      medianDwellSeconds
      longestDwellSeconds
      mostLoyalRegularNights
      regularsCount
      topRequestedSequence
      topRequestedCount
      topRequestedTotalPlaySeconds
      topVotedSequence
      topVotedCount
      peakNightDate
      peakNightViewers
      peakHour
      peakDayOfWeek
      peakDayOfWeekAvg
    }
  }
`;

export const VIEWER_SESSIONS = gql`
  query ($startDate: Long!, $endDate: Long!, $timezone: String) @api(name: controlPanel) {
    viewerSessions(startDate: $startDate, endDate: $endDate, timezone: $timezone) {
      sessions {
        viewerId
        ipHash
        nightDate
        firstSeen
        lastSeen
        eventCount
        durationSeconds
      }
    }
  }
`;

export const DASHBOARD_STATS_BY_HOUR = gql`
  query ($startDate: Long!, $endDate: Long!, $timezone: String) @api(name: controlPanel) {
    dashboardStatsByHour(startDate: $startDate, endDate: $endDate, timezone: $timezone) {
      buckets {
        date
        hour
        total
        unique
      }
    }
  }
`;

export const SHOWS_ON_MAP = gql`
  query @api(name: controlPanel) {
    showsOnAMap {
      totalShows
      shows {
        showName
        showSubdomain
        showLatitude
        showLongitude
        publiclyVisible
      }
    }
  }
`;

export const SHOWS_ON_MAP_FOR_USERS = gql`
  query @api(name: controlPanel) {
    showsOnAMapForUsers {
      totalShows
      shows {
        showName
        showSubdomain
        showLatitude
        showLongitude
        publiclyVisible
      }
    }
  }
`;

// NOTE: this selection set is intentionally duplicated between the
// show-name and email lookups rather than shared via a GraphQL fragment.
// @habx/apollo-multi-endpoint-link's MultiAPILink never settles its
// observable when the document contains a FragmentDefinition -- the request
// is sent and the server answers 200, but useLazyQuery's execute promise
// neither resolves nor rejects, so the caller hangs forever with no error
// and no toast. Verified in a real browser: inline renders in ~390ms, the
// identical query via a fragment never returns. Do NOT DRY these back
// into a fragment without re-testing the admin Account Details page.
export const GET_SHOW_BY_SHOW_NAME = gql`
  query ($showName: String!) @api(name: controlPanel) {
    getShowByShowName(showName: $showName) {
      showToken
      email
      showName
      showSubdomain
      emailVerified
      marketingOptIn
      createdDate
      lastLoginDate
      expireDate
      pluginVersion
      fppVersion
      lastLoginIp
      showRole
      playingNow
      playingNext
      mfaEnabled
      apiAccess {
        apiAccessActive
        apiAccessToken
      }
      userProfile {
        firstName
        lastName
        facebookUrl
        youtubeUrl
      }
      preferences {
        viewerControlEnabled
        viewerPageViewOnly
        viewerControlMode
        resetVotes
        jukeboxDepth
        locationCheckMethod
        showLatitude
        showLongitude
        allowedRadius
        checkIfVoted
        checkIfRequested
        psaEnabled
        psaFrequency
        jukeboxRequestLimit
        locationCode
        hideSequenceCount
        nightlyPlayLimit
        makeItSnow
        managePsa
        playAllPsas
        sequencesPlayed
        pageTitle
        pageIconUrl
        showOnMap
        showOnMapPublic
        selfHostedRedirectUrl
        blockedViewerIps
      }
      sequences {
        name
        key
        displayName
        duration
        visible
        index
        order
        imageUrl
        active
        visibilityCount
        type
        group
        category
        artist
      }
      sequenceGroups {
        name
        visibilityCount
      }
      categories {
        name
        requestLimit
        antiConsecutive
        color
        displayOrder
        nightlyPlayLimit
      }
      psaSequences {
        name
        order
        lastPlayed
        enabled
      }
      requestLeaderSequence
      voteLeaderSequence
      nextPsaOverride
      pendingPsaOverride
      pages {
        name
        active
        html
        pageId
        updatedAt
      }
      requests {
        sequence {
          name
        }
        position
        ownerRequested
      }
      votes {
        sequence {
          name
        }
        votes
        lastVoteTime
        ownerVoted
      }
      activeViewers {
        ipAddress
        visitDateTime
      }
    }
  }
`;

// NOTE: this selection set is intentionally duplicated between the
// show-name and email lookups rather than shared via a GraphQL fragment.
// @habx/apollo-multi-endpoint-link's MultiAPILink never settles its
// observable when the document contains a FragmentDefinition -- the request
// is sent and the server answers 200, but useLazyQuery's execute promise
// neither resolves nor rejects, so the caller hangs forever with no error
// and no toast. Verified in a real browser: inline renders in ~390ms, the
// identical query via a fragment never returns. Do NOT DRY these back
// into a fragment without re-testing the admin Account Details page.
export const GET_SHOW_BY_EMAIL = gql`
  query ($email: String!) @api(name: controlPanel) {
    getShowByEmail(email: $email) {
      showToken
      email
      showName
      showSubdomain
      emailVerified
      marketingOptIn
      createdDate
      lastLoginDate
      expireDate
      pluginVersion
      fppVersion
      lastLoginIp
      showRole
      playingNow
      playingNext
      mfaEnabled
      apiAccess {
        apiAccessActive
        apiAccessToken
      }
      userProfile {
        firstName
        lastName
        facebookUrl
        youtubeUrl
      }
      preferences {
        viewerControlEnabled
        viewerPageViewOnly
        viewerControlMode
        resetVotes
        jukeboxDepth
        locationCheckMethod
        showLatitude
        showLongitude
        allowedRadius
        checkIfVoted
        checkIfRequested
        psaEnabled
        psaFrequency
        jukeboxRequestLimit
        locationCode
        hideSequenceCount
        nightlyPlayLimit
        makeItSnow
        managePsa
        playAllPsas
        sequencesPlayed
        pageTitle
        pageIconUrl
        showOnMap
        showOnMapPublic
        selfHostedRedirectUrl
        blockedViewerIps
      }
      sequences {
        name
        key
        displayName
        duration
        visible
        index
        order
        imageUrl
        active
        visibilityCount
        type
        group
        category
        artist
      }
      sequenceGroups {
        name
        visibilityCount
      }
      categories {
        name
        requestLimit
        antiConsecutive
        color
        displayOrder
        nightlyPlayLimit
      }
      psaSequences {
        name
        order
        lastPlayed
        enabled
      }
      requestLeaderSequence
      voteLeaderSequence
      nextPsaOverride
      pendingPsaOverride
      pages {
        name
        active
        html
        pageId
        updatedAt
      }
      requests {
        sequence {
          name
        }
        position
        ownerRequested
      }
      votes {
        sequence {
          name
        }
        votes
        lastVoteTime
        ownerVoted
      }
      activeViewers {
        ipAddress
        visitDateTime
      }
    }
  }
`;

export const IMPERSONATE = gql`
  query($showSubdomain: String!) @api(name: controlPanel) {
    impersonateShow(showSubdomain: $showSubdomain) {
      serviceToken
    }
  }
`;

export const GET_SHOWS_AUTO_SUGGEST = gql`
  query($showName: String!) @api(name: controlPanel) {
    getShowsAutoSuggest(showName: $showName)
  }
`;

// Notifications feed for the header bell. Server returns newest-first;
// we still sort defensively in the component (see NotificationsSection).
// `link` is nullable — only release announcements include it.
export const NOTIFICATIONS = gql`
  query @api(name: controlPanel) {
    getNotifications {
      uuid
      type
      subject
      preview
      message
      link
      createdDate
    }
  }
`;

// Admin-only paginated listing of ADMIN-type broadcasts. Used by the
// admin "Send a notification" tab's broadcasts table. Server caps
// `limit` at 100; we default to the table's page size at the call site.
export const LIST_ADMIN_NOTIFICATIONS = gql`
  query ($offset: Int, $limit: Int) @api(name: controlPanel) {
    listAdminNotifications(offset: $offset, limit: $limit) {
      items {
        uuid
        type
        subject
        preview
        message
        link
        createdDate
      }
      total
    }
  }
`;
// #211 "Exclude this network": the caller's public IP and the IP-list rule
// that covers their network (the address for IPv4, the /64 for IPv6).
export const CURRENT_NETWORK_IP = gql`
  query @api(name: controlPanel) {
    currentNetworkIp {
      ip
      family
      suggestedRule
    }
  }
`;
