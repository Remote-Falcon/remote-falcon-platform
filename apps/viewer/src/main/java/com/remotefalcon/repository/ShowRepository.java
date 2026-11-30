package com.remotefalcon.repository;

import com.mongodb.client.model.Filters;
import com.mongodb.client.model.PushOptions;
import com.mongodb.client.model.Updates;
import com.remotefalcon.library.models.Request;
import com.remotefalcon.library.models.Stat;
import com.remotefalcon.library.models.ViewerSession;
import com.remotefalcon.library.quarkus.entity.Show;
import com.remotefalcon.library.util.IpMatcher;
import com.remotefalcon.mongo.MongoGuarded;
import io.quarkus.mongodb.panache.PanacheMongoRepository;
import jakarta.enterprise.context.ApplicationScoped;
import lombok.extern.jbosslog.JBossLog;
import org.bson.conversions.Bson;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

@JBossLog
// Every call goes through the Mongo circuit breaker when
// MONGO_CIRCUIT_BREAKER_ENABLED is on (MongoGuardedInterceptor).
@MongoGuarded
@ApplicationScoped
public class ShowRepository implements PanacheMongoRepository<Show> {
  // V15 security fix — bound the rejectedRequests array so a hostile viewer
  // hammering /addSequenceToQueue with bad payloads can't grow the embedded
  // list past Mongo's 16 MB document limit. 30 days mirrors the heartbeat-gap
  // retention window in PluginService and comfortably covers a Halloween/
  // Christmas show season for the funnel analytics that consume this data.
  private static final long REJECTED_REQUESTS_RETENTION_DAYS = 30L;

  // Retention for the high-volume embedded stat arrays
  // (stats.page/voting/jukebox) is the nightly control-panel sweep's job
  // (18 months, ScheduledTaskService.purgeStaleStatsForAllShows). Until
  // 2026-08 these appends ALSO ran a 90-day $pull before every push
  // (PRD-009 #132 / ADR-5), which doubled the Mongo writes on every page
  // view, request, and vote — and silently overrode the sweep's retention.
  // What remains here is only a runaway backstop: $slice keeps the newest
  // N entries so no single show can grow a stat array without bound
  // between sweeps (~100 B/entry -> ~5 MB worst case per array, and the
  // 12 MB estimated-size alarm fires long before the 16 MB document cap).
  private static final int STAT_ARRAY_HARD_CAP = 50_000;

  // Stats exclusion supports CIDR blocks and ranges (#175), which Mongo can't
  // express as a query, so they're evaluated in Java. Caching the rules keeps
  // that off the per-page-view read path; 60s is short enough that an operator
  // adding an exclusion sees it take hold while they're still testing.
  private static final long STATS_EXCLUDED_CACHE_TTL_MS = 60_000L;
  private static final int STATS_EXCLUDED_CACHE_MAX_ENTRIES = 10_000;

  private record CachedIpRules(Set<String> rules, long expiresAt) {
  }

  private final ConcurrentHashMap<String, CachedIpRules> statsExcludedCache = new ConcurrentHashMap<>();

  private static Bson pushStatCapped(String statArrayPath, Object stat) {
    return Updates.pushEach(statArrayPath, java.util.List.of(stat),
        new PushOptions().slice(-STAT_ARRAY_HARD_CAP));
  }

  public Optional<Show> findByShowSubdomain(String showSubdomain) {
    return find("showSubdomain", showSubdomain).firstResultOptional();
  }

  // R7 (Season Capacity Plan 2026, Appendix C). updateActiveViewers,
  // updatePlayingNow and updatePlayingNext are public, unauthenticated
  // mutations. They used findByShowSubdomain, which loads and decodes the
  // whole show (stats arrays, inline artwork, page HTML: 11.6 ms on a big
  // show) to read one or two fields, so anyone could trigger whale loads at
  // will. These inclusion projections return only what each one reads. A
  // missing show still comes back empty, so "not found" is unchanged.
  //
  // Both leave pages out entirely, so the pages[].pageId UUID decode
  // (memory: viewer-uuid-representation-getshow) is never on this path.

  /** Only {@code lastLoginIp} (plus {@code _id}): the owner check in updateActiveViewers. */
  public Optional<Show> findLastLoginIpByShowSubdomain(String showSubdomain) {
    return findIncludingByShowSubdomain(showSubdomain, "lastLoginIp");
  }

  /**
   * Only {@code sequences[].name} and {@code sequences[].displayName} (plus
   * {@code _id}): the name to displayName lookup in updatePlayingNow/Next.
   * Leaves out sequences[].imageUrl, which can hold inline data-URI artwork.
   */
  public Optional<Show> findSequenceNamesByShowSubdomain(String showSubdomain) {
    return findIncludingByShowSubdomain(showSubdomain, "sequences.name", "sequences.displayName");
  }

  /**
   * S2 — only the artwork fields getShow can expose (plus {@code _id}), for the
   * artwork endpoint to find the bytes behind a content hash. Hit once per
   * image per browser (the response is immutable), not on the poll.
   */
  public Optional<Show> findArtworkByShowSubdomain(String showSubdomain) {
    return findIncludingByShowSubdomain(showSubdomain,
        "showSubdomain",
        "sequences.imageUrl",
        "playingNowSequence.imageUrl",
        "playingNextSequence.imageUrl",
        "requests.sequence.imageUrl",
        "votes.sequence.imageUrl");
  }

  private Optional<Show> findIncludingByShowSubdomain(String showSubdomain, String... fields) {
    return Optional.ofNullable(mongoCollection()
        .find(Filters.eq("showSubdomain", showSubdomain))
        .projection(com.mongodb.client.model.Projections.include(fields))
        .first());
  }

  public Optional<Show> findByShowSubdomainForViewer(String showSubdomain) {
    // Exclude large fields that viewers don't need
    Show result = mongoCollection()
        .find(Filters.eq("showSubdomain", showSubdomain))
        .projection(
            com.mongodb.client.model.Projections.exclude(
                "stats.page",              // Page stats can be huge
                "stats.voting",            // Voting stats not needed by viewers
                "stats.votingWin",         // Voting win stats not needed
                "stats.jukebox",           // Jukebox stats not needed
                "showToken",               // Sensitive authentication token
                "email",                   // Sensitive PII
                "password",                // Sensitive
                "lastLoginIp",             // Sensitive field
                "pickedVoters",            // Viewer IPs (one-vote-per-round record)
                "lastLoginDate",           // Not needed
                "passwordResetLink",       // Sensitive
                "passwordResetExpiry",     // Not needed
                "apiAccess",               // Not needed by viewers
                "userProfile",             // Not needed by viewers
                "showNotifications",       // Not needed by viewers
                "activeViewers",           // Contains other viewers' IP addresses (PII)
                // 2026-08-22 audit additions — this projection backs the 5s
                // per-viewer poll, the highest-frequency read in the platform:
                "mfa",                     // TOTP config; 2FA shipped after this
                                           // list was written and was never
                                           // excluded — encrypted at rest, but
                                           // it has no business on a PUBLIC
                                           // endpoint (code-first schema exposes
                                           // every non-excluded field)
                "viewerSessions",          // Dwell history; decoded and discarded
                                           // 720x/hour per open viewer page
                "stats.rejectedRequests",  // Operator diagnostics
                "heartbeatGaps",           // Operator plugin-uptime history
                "versionChanges",          // Operator plugin-version history
                "pages.html"               // The page HTML has its own dedicated
                                           // query (getActiveViewerPage + ETag);
                                           // metadata stays so a custom page
                                           // selecting pages{} still works and
                                           // filterActivePageOnly is unaffected
            )
        )
        .first();
    return Optional.ofNullable(result);
  }

  public Optional<Show> findByShowSubdomainForMutations(String showSubdomain) {
    // Optimized query for mutations (queue/vote operations)
    // Excludes large stat arrays but includes necessary fields for validation
    Show result = mongoCollection()
        .find(Filters.eq("showSubdomain", showSubdomain))
        .projection(
            com.mongodb.client.model.Projections.exclude(
                "stats.page",              // Page stats can be huge
                "stats.voting",            // Voting stats not needed
                "stats.votingWin",         // Not needed for mutations
                // Keep stats.jukebox for PSA frequency calculation
                "pages",                   // Not needed for queue/vote
                "showToken",               // Sensitive
                "email",                   // Sensitive PII
                "password",                // Sensitive
                "passwordResetLink",       // Sensitive
                "passwordResetExpiry",     // Not needed
                "apiAccess",               // Not needed
                "userProfile",             // Not needed
                "showNotifications",       // Not needed
                "activeViewers"            // Not needed
            )
        )
        .first();
    return Optional.ofNullable(result);
  }

  public long nextRequestPosition(Show show) {
    if (show == null || show.getRequests() == null || show.getRequests().isEmpty()) {
      return 1L;
    }

    // Find the maximum position in the existing requests and add 1
    return show.getRequests().stream()
        .mapToInt(Request::getPosition)
        .max()
        .orElse(0) + 1;
  }

  /**
   * Allocates a block of positions at once.
   * Returns the starting position. Caller can use startPos, startPos+1, startPos+2, etc.
   * @param show the show object
   * @param count how many positions to allocate
   * @return the starting position of the allocated block
   */
  public long allocatePositionBlock(Show show, int count) {
    if (show == null || show.getRequests() == null || show.getRequests().isEmpty()) {
      return 1L;
    }

    // Find the maximum position in the existing requests and add 1 to get the starting position
    int maxPosition = show.getRequests().stream()
        .mapToInt(Request::getPosition)
        .max()
        .orElse(0);

    return maxPosition + 1;
  }

  public void appendRequest(String showSubdomain, Request request) {
    mongoCollection().updateOne(Filters.eq("showSubdomain", showSubdomain), Updates.push("requests", request));
  }

  public void appendJukeboxStat(String showSubdomain, Stat.Jukebox stat) {
    mongoCollection().updateOne(Filters.eq("showSubdomain", showSubdomain), pushStatCapped("stats.jukebox", stat));
  }

  // V15 — log a refused addSequenceToQueue attempt for the conversion
  // funnel on the Sequences analytics tab. Prune + push must be two separate
  // updates because Mongo rejects $pull and $push on the same field path in
  // one operation. Mirrors the heartbeatGaps/versionChanges pattern in
  // plugins-api PluginService.
  public void appendRejectedRequestStat(String showSubdomain, Stat.RejectedRequest stat) {
    LocalDateTime cutoff = LocalDateTime.now().minusDays(REJECTED_REQUESTS_RETENTION_DAYS);
    var filter = Filters.eq("showSubdomain", showSubdomain);
    mongoCollection().updateOne(filter, Updates.pull("stats.rejectedRequests", Filters.lt("dateTime", cutoff)));
    mongoCollection().updateOne(filter, Updates.push("stats.rejectedRequests", stat));
  }

  public void appendPageStat(String showSubdomain, Stat.Page stat) {
    mongoCollection().updateOne(Filters.eq("showSubdomain", showSubdomain), pushStatCapped("stats.page", stat));
  }

  // ---- Vote writes ---------------------------------------------------------
  //
  // Each write carries its own precondition, so the duplicate-vote decision and
  // the write are one atomic step. The service used to read the show, check
  // "has this IP voted?", then write; overlapping votes from one viewer all read
  // "no" and all counted, and overlapping first votes for one song each pushed
  // their own entry.
  //
  //  - appendVoter only matches when an entry for the target already exists;
  //    addNewVote only matches when none does. A write that matches nothing
  //    returns false and the caller retries with the other shape.
  //  - guardIp, when non-null, also requires that no vote entry already lists
  //    that IP and that it isn't in pickedVoters ("check if voted"). Null
  //    skips the guard (check off, or the IP is voting-exempt).

  /** Adds a vote to the existing entry for {@code sequenceName}. False when nothing matched. */
  public boolean incrementVoteAndAppendVoter(String showSubdomain, String sequenceName, String voterIp,
                                             LocalDateTime voteTime, Stat.Voting votingStat, String guardIp) {
    return appendVoter(showSubdomain, "sequence.name", sequenceName, voterIp, voteTime, votingStat, guardIp);
  }

  /** Adds a vote to the existing entry for group {@code groupName}. False when nothing matched. */
  public boolean incrementSequenceGroupVoteAndAppendVoter(String showSubdomain, String groupName, String voterIp,
                                                          LocalDateTime voteTime, Stat.Voting votingStat, String guardIp) {
    return appendVoter(showSubdomain, "sequenceGroup.name", groupName, voterIp, voteTime, votingStat, guardIp);
  }

  /**
   * Pushes {@code vote} as a new entry, only while no entry for the same
   * sequence (or group) exists. False when nothing matched.
   */
  public boolean addNewVoteAndStat(String showSubdomain, com.remotefalcon.library.models.Vote vote,
                                   Stat.Voting votingStat, String guardIp) {
    String nameField;
    String name;
    if (vote.getSequenceGroup() != null) {
      nameField = "sequenceGroup.name";
      name = vote.getSequenceGroup().getName();
    } else {
      nameField = "sequence.name";
      name = vote.getSequence() == null ? null : vote.getSequence().getName();
    }
    List<Bson> filters = new ArrayList<>();
    filters.add(Filters.eq("showSubdomain", showSubdomain));
    filters.add(Filters.ne("votes." + nameField, name));
    addVoterGuard(filters, guardIp);
    List<Bson> updates = new ArrayList<>();
    updates.add(Updates.push("votes", vote));
    if (votingStat != null) {
      updates.add(pushStatCapped("stats.voting", votingStat));
    }
    return mongoCollection().updateOne(Filters.and(filters), Updates.combine(updates)).getMatchedCount() > 0;
  }

  /** True when this round already counts a vote from {@code voterIp}: on an entry, or on a picked winner. */
  public boolean hasVotedThisRound(String showSubdomain, String voterIp) {
    return mongoCollection().countDocuments(Filters.and(
        Filters.eq("showSubdomain", showSubdomain),
        Filters.or(Filters.eq("votes.viewersVoted", voterIp), Filters.eq("pickedVoters", voterIp)))) > 0;
  }

  private boolean appendVoter(String showSubdomain, String nameField, String name, String voterIp,
                              LocalDateTime voteTime, Stat.Voting votingStat, String guardIp) {
    List<Bson> filters = new ArrayList<>();
    filters.add(Filters.eq("showSubdomain", showSubdomain));
    // $elemMatch pins the positional $ to the target entry. The guard is a
    // negation, which never sets the matched position.
    filters.add(Filters.elemMatch("votes", Filters.eq(nameField, name)));
    addVoterGuard(filters, guardIp);
    List<Bson> updates = new ArrayList<>();
    updates.add(Updates.inc("votes.$.votes", 1));
    updates.add(Updates.push("votes.$.viewersVoted", voterIp));
    updates.add(Updates.set("votes.$.lastVoteTime", voteTime));
    if (votingStat != null) {
      updates.add(pushStatCapped("stats.voting", votingStat));
    }
    return mongoCollection().updateOne(Filters.and(filters), Updates.combine(updates)).getMatchedCount() > 0;
  }

  private static void addVoterGuard(List<Bson> filters, String guardIp) {
    if (guardIp != null) {
      // Matches only when no votes[].viewersVoted, and no voter of a winner
      // already picked this round (pickedVoters), equals guardIp.
      filters.add(Filters.ne("votes.viewersVoted", guardIp));
      filters.add(Filters.ne("pickedVoters", guardIp));
    }
  }

  public void updateActiveViewer(String showSubdomain, String ipAddress, String viewerId, java.time.LocalDateTime visitTime) {
    // Dedupe by either viewerId (preferred) or IP. We pull on both keys
    // so a viewer who clears localStorage and gets a new viewerId doesn't
    // appear twice in the active list while still on the same IP.
    Bson identityMatch = viewerId != null
        ? Filters.or(Filters.eq("ipAddress", ipAddress), Filters.eq("viewerId", viewerId))
        : Filters.eq("ipAddress", ipAddress);

    mongoCollection().updateOne(
        Filters.eq("showSubdomain", showSubdomain),
        Updates.pull("activeViewers", identityMatch)
    );

    mongoCollection().updateOne(
        Filters.eq("showSubdomain", showSubdomain),
        Updates.push("activeViewers",
            com.remotefalcon.library.models.ActiveViewer.builder()
                .ipAddress(ipAddress)
                .viewerId(viewerId)
                .visitDateTime(visitTime)
                .build()
        )
    );
  }

  /**
   * PRD A1 — viewer session window upsert (issue #131 race fix).
   *
   * Atomically extends an existing open session for this visitor (matched on
   * viewerId if present, else IP) where lastSeen is within {@value #SESSION_WINDOW_MINUTES}
   * minutes. If no open session exists, appends a new one tagged with
   * today's local date.
   *
   * Race protection — this method is called from page-stat, active-viewer,
   * addSequenceToQueue, and voteForSequence. Two threads from the same viewer
   * within the dwell window must NOT each push a fresh session entry.
   *
   *   1. Bump uses {@code $elemMatch} so the {@code $}-positional operator
   *      targets the single array element that matches identity AND open-window
   *      together. Without $elemMatch, Mongo evaluates the predicates
   *      independently across the array and can match disjoint elements,
   *      defeating the in-place bump and falling through to the push branch.
   *
   *   2. Push is guarded by a {@code $ne}-style filter that requires NO
   *      session element with matching identity AND open lastSeen to exist.
   *      If a concurrent writer raced ahead and created the session, the
   *      guard makes the second writer's push a no-op (modifiedCount=0),
   *      eliminating the duplicate. Two truly distinct visitors still each
   *      get their own session because their identity predicates differ.
   */
  public void upsertViewerSession(String showSubdomain, String ipAddress, String viewerId, LocalDateTime now) {
    final long SESSION_WINDOW_MINUTES = 5L;
    LocalDateTime windowStart = now.minusMinutes(SESSION_WINDOW_MINUTES);

    // Identity predicate applied INSIDE a single array element. viewerId-first
    // (preferred — stable across IP changes); IP fallback only when this
    // viewer has no viewerId yet (legacy events, cleared localStorage).
    Bson identityElemPredicate = viewerId != null
        ? Filters.eq("viewerId", viewerId)
        : Filters.and(
            Filters.eq("viewerId", null),
            Filters.eq("ip", ipAddress));

    // Open-session matcher: identity AND lastSeen-within-window must hold on
    // the SAME array element. $elemMatch guarantees this; bare top-level
    // dotted predicates do not.
    Bson openSessionElemMatch = Filters.elemMatch(
        "viewerSessions",
        Filters.and(identityElemPredicate, Filters.gte("lastSeen", windowStart))
    );

    // Step 1 — try to bump in place. $-positional targets the elemMatch hit.
    var bumpResult = mongoCollection().updateOne(
        Filters.and(
            Filters.eq("showSubdomain", showSubdomain),
            openSessionElemMatch
        ),
        Updates.combine(
            Updates.set("viewerSessions.$.lastSeen", now),
            Updates.inc("viewerSessions.$.eventCount", 1)
        )
    );

    if (bumpResult.getModifiedCount() == 0) {
      // Step 2 — no open session existed (or matched). Push a fresh one,
      // but ONLY if no concurrent writer already created an open session
      // for this identity. The $not($elemMatch) guard makes this push
      // race-safe: if a sibling request just pushed, the filter fails and
      // we silently skip — no duplicate.
      ViewerSession newSession = ViewerSession.builder()
          .ip(ipAddress)
          .viewerId(viewerId)
          .nightDate(now.toLocalDate())
          .firstSeen(now)
          .lastSeen(now)
          .eventCount(1)
          .build();
      mongoCollection().updateOne(
          Filters.and(
              Filters.eq("showSubdomain", showSubdomain),
              Filters.not(openSessionElemMatch)
          ),
          Updates.push("viewerSessions", newSession)
      );
    }
  }

  public void updatePlayingNow(String showSubdomain, String playingNow) {
    mongoCollection().updateOne(
        Filters.eq("showSubdomain", showSubdomain),
        Updates.set("playingNow", playingNow)
    );
  }

  public void updatePlayingNext(String showSubdomain, String playingNext) {
    mongoCollection().updateOne(
        Filters.eq("showSubdomain", showSubdomain),
        Updates.set("playingNext", playingNext)
    );
  }

  // #162 — persist the votes-left session window + last-vote marker after a
  // counted vote. windowStartedAt anchors the cap/countdown count; lastVoteCountedAt
  // drives the new-show-night gap rollover (parallel to #163's lastPlayCountedAt).
  public void updateVotingWindow(String showSubdomain, java.time.LocalDateTime windowStartedAt,
                                 java.time.LocalDateTime lastVoteCountedAt) {
    mongoCollection().updateOne(
        Filters.eq("showSubdomain", showSubdomain),
        Updates.combine(
            Updates.set("preferences.votingWindowStartedAt", windowStartedAt),
            Updates.set("preferences.lastVoteCountedAt", lastVoteCountedAt)
        )
    );
  }

  // A null stat means the interaction is excluded from statistics (#175): the
  // request still queues and plays, it just isn't counted. Without the null
  // check these would push a literal null into the stats array.
  public void appendRequestAndJukeboxStat(String showSubdomain, Request request, Stat.Jukebox stat) {
    Bson update = stat == null
        ? Updates.push("requests", request)
        : Updates.combine(
            Updates.push("requests", request),
            pushStatCapped("stats.jukebox", stat)
        );
    mongoCollection().updateOne(Filters.eq("showSubdomain", showSubdomain), update);
  }

  public void appendMultipleRequestsAndJukeboxStat(String showSubdomain, java.util.List<Request> requests,
      Stat.Jukebox stat) {
    Bson update = stat == null
        ? Updates.pushEach("requests", requests)
        : Updates.combine(
            Updates.pushEach("requests", requests),
            pushStatCapped("stats.jukebox", stat)
        );
    mongoCollection().updateOne(Filters.eq("showSubdomain", showSubdomain), update);
  }

  public void updatePsaSequences(String showSubdomain, java.util.List<com.remotefalcon.library.models.PsaSequence> psaSequences) {
    mongoCollection().updateOne(
        Filters.eq("showSubdomain", showSubdomain),
        Updates.set("psaSequences", psaSequences)
    );
  }

  public long appendPageStatIfNotOwner(String showSubdomain, String clientIp, Stat.Page stat) {
    // CIDR blocks and ranges can't be expressed as a Mongo query, so they are
    // resolved in Java before the write (#175). This is the highest-volume
    // write in the service and deliberately does no document read, so the
    // rules come from a short-TTL cache rather than a per-request lookup.
    if (IpMatcher.matchesAny(statsExcludedRules(showSubdomain), clientIp)) {
      return 0;
    }

    // Append the page stat only if clientIp is neither the owner's lastLoginIp
    // nor on the operator's stats-excluded list (#168). $ne on an array field
    // matches when the array does not contain the value (and when it's absent),
    // so legacy shows without statsExcludedIps still record normally.
    //
    // The $ne stays even though the check above also covers exact matches: it
    // needs no cache, so it closes the window where a just-added exact
    // exclusion hasn't propagated yet.
    var result = mongoCollection().updateOne(
        Filters.and(
            Filters.eq("showSubdomain", showSubdomain),
            Filters.ne("lastLoginIp", clientIp),
            Filters.ne("preferences.statsExcludedIps", clientIp)
        ),
        pushStatCapped("stats.page", stat)
    );
    return result.getModifiedCount();
  }

  /**
   * The show's stats-excluded rules, cached briefly.
   *
   * <p>A newly saved non-exact rule takes up to
   * {@link #STATS_EXCLUDED_CACHE_TTL_MS} to take effect, which is an
   * acceptable trade for not adding a read to every page view. Exact-address
   * rules are unaffected: the Mongo filter still enforces those on every write.
   */
  private Set<String> statsExcludedRules(String showSubdomain) {
    long now = System.currentTimeMillis();
    CachedIpRules cached = statsExcludedCache.get(showSubdomain);
    if (cached != null && cached.expiresAt() > now) {
      return cached.rules();
    }

    Set<String> rules = Collections.emptySet();
    try {
      Show projected = mongoCollection()
          .find(Filters.eq("showSubdomain", showSubdomain))
          .projection(com.mongodb.client.model.Projections.include("preferences.statsExcludedIps"))
          .first();
      if (projected != null && projected.getPreferences() != null
          && projected.getPreferences().getStatsExcludedIps() != null) {
        rules = Set.copyOf(projected.getPreferences().getStatsExcludedIps());
      }
    } catch (Exception e) {
      // Never let a rules lookup failure drop a stat. The Mongo filter still
      // applies, and the next call retries.
      //
      // Logged because this silently CHANGES BEHAVIOUR: exact-IP exclusions
      // keep working via the filter, while CIDR/range ones stop applying, on
      // the highest-volume write in the service. Silence here reads as
      // "exclusions are broken" with nothing to point at.
      log.warnf("statsExcludedRules lookup failed for showSubdomain=%s (CIDR/range exclusions "
          + "will not apply until this recovers): %s", showSubdomain, e.getMessage());
      return Collections.emptySet();
    }

    // Bound the map so a flood of unknown subdomains can't grow it without
    // limit. Clearing is cheap: entries rebuild on demand.
    if (statsExcludedCache.size() > STATS_EXCLUDED_CACHE_MAX_ENTRIES) {
      statsExcludedCache.clear();
    }
    statsExcludedCache.put(showSubdomain, new CachedIpRules(rules, now + STATS_EXCLUDED_CACHE_TTL_MS));
    return rules;
  }

  /** Visible for tests: drop cached rules so a change takes effect at once. */
  public void invalidateStatsExcludedCache() {
    statsExcludedCache.clear();
  }

  public Optional<Show> findPagesOnlyByShowSubdomain(String showSubdomain) {
    // Optimized query that ONLY fetches the pages array (not the entire Show document)
    // This is the sweet spot for performance:
    // - Minimal network transfer (only pages array, typically 5-10 KB)
    // - Minimal disk I/O (MongoDB only needs to read pages field)
    // - Simple Java iteration over 1-5 pages is negligible vs query overhead
    Show result = mongoCollection()
        .find(Filters.eq("showSubdomain", showSubdomain))
        .projection(
            com.mongodb.client.model.Projections.include("pages")
        )
        .first();
    return Optional.ofNullable(result);
  }
}
