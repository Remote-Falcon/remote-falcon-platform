package com.remotefalcon.service;

import com.remotefalcon.exception.CustomGraphQLExceptionResolver;
import com.remotefalcon.library.enums.StatusResponse;
import com.remotefalcon.library.models.*;
import com.remotefalcon.library.quarkus.entity.Show;
import com.remotefalcon.library.util.IpMatcher;
import com.remotefalcon.library.util.NightlyPlayLimitHelper;
import com.remotefalcon.library.util.PluginQueueHelper;
import com.remotefalcon.metrics.ViewerMetrics;
import com.remotefalcon.repository.ShowRepository;
import com.remotefalcon.repository.VoteEventRepository;
import com.remotefalcon.rules.AlreadyRequestedRule;
import com.remotefalcon.rules.AlreadyVotedRule;
import com.remotefalcon.rules.BlockedIpRule;
import com.remotefalcon.rules.DailyVoteLimitRule;
import com.remotefalcon.rules.Decision;
import com.remotefalcon.rules.EvaluationContext;
import com.remotefalcon.rules.GeofenceRule;
import com.remotefalcon.rules.QueueFullRule;
import com.remotefalcon.rules.Rule;
import com.remotefalcon.rules.RuleChain;
import com.remotefalcon.util.ClientTypeUtil;
import com.remotefalcon.util.RejectionReason;
import com.remotefalcon.util.ClientUtil;
import com.remotefalcon.util.UtmUtil;
import io.vertx.ext.web.RoutingContext;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import lombok.extern.jbosslog.JBossLog;
import org.apache.commons.collections.CollectionUtils;
import org.apache.commons.lang3.BooleanUtils;
import org.apache.commons.lang3.StringUtils;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.Optional;

@JBossLog
@ApplicationScoped
public class GraphQLMutationService {
  @Inject
  ShowRepository showRepository;

  @Inject
  VoteEventRepository voteEventRepository;

  @Inject
  RoutingContext context;

  @Inject
  ViewerMetrics viewerMetrics;




  // PRD-009 ADR-4 — ordered enforcement chains. Vote and request share the
  // blocked-IP and geofence rules; the per-voter / queue rules differ. First
  // DENY short-circuits (see RuleChain).
  private static final List<Rule> VOTE_RULES = List.of(
      new BlockedIpRule(), new AlreadyVotedRule(), new DailyVoteLimitRule(), new GeofenceRule());
  private static final List<Rule> REQUEST_RULES = List.of(
      new BlockedIpRule(), new AlreadyRequestedRule(), new QueueFullRule(), new GeofenceRule());

  public Boolean insertViewerPageStats(String showSubdomain, LocalDateTime date, String viewerId,
      String utmSource, String utmMedium) {
    String clientIp = ClientUtil.getClientIP(context);
    if (StringUtils.isEmpty(clientIp)) {
      return true; // Skip if no IP available
    }

    // Only append if IP is different from lastLoginIp (owner)
    // Use atomic operation to avoid reading entire document
    Stat.Page pageStat = Stat.Page.builder()
        .ip(clientIp)
        .viewerId(viewerId)
        .dateTime(date)
        // Issue #189: QR / print-campaign attribution. Sanitized here as well
        // as in the UI because the mutation is public; blank stays null.
        .source(UtmUtil.sanitize(utmSource))
        .medium(UtmUtil.sanitize(utmMedium))
        .build();

    long modifiedCount = this.showRepository.appendPageStatIfNotOwner(showSubdomain, clientIp, pageStat);
    if (modifiedCount > 0) {
      // Maintain viewer session window (PRD A1) — fire-and-forget; failure
      // here doesn't block the page-view stat insert that just succeeded.
      try {
        this.showRepository.upsertViewerSession(showSubdomain, clientIp, viewerId, date);
      } catch (Exception e) {
        log.warnf("upsertViewerSession failed for showSubdomain=%s: %s", showSubdomain, e.getMessage());
      }
    }
    return modifiedCount > 0;
  }

  public Boolean updateActiveViewers(String showSubdomain, String viewerId) {
    Optional<Show> show = this.showRepository.findLastLoginIpByShowSubdomain(showSubdomain);
    if (show.isPresent()) {
      Show existingShow = show.get();
      String clientIp = ClientUtil.getClientIP(context);
      if (!StringUtils.equalsIgnoreCase(existingShow.getLastLoginIp(), clientIp)) {
        LocalDateTime now = LocalDateTime.now();
        this.showRepository.updateActiveViewer(showSubdomain, clientIp, viewerId, now);
        try {
          this.showRepository.upsertViewerSession(showSubdomain, clientIp, viewerId, now);
        } catch (Exception e) {
          log.warnf("upsertViewerSession failed for showSubdomain=%s: %s", showSubdomain, e.getMessage());
        }
      }
      return true;
    }
    log.errorf("updateActiveViewers unexpected: show not found for subdomain=%s", showSubdomain);
    throw new CustomGraphQLExceptionResolver(StatusResponse.UNEXPECTED_ERROR.name());
  }

  public Boolean updatePlayingNow(String showSubdomain, String playingNow) {
    Optional<Show> show = this.showRepository.findSequenceNamesByShowSubdomain(showSubdomain);
    if (show.isPresent()) {
      Show existingShow = show.get();

      String resolvedPlayingNow = playingNow;
      if (CollectionUtils.isNotEmpty(existingShow.getSequences())) {
        resolvedPlayingNow = existingShow.getSequences().stream()
            .filter(sequence -> StringUtils.equalsIgnoreCase(sequence.getName(), playingNow))
            .map(Sequence::getDisplayName)
            .filter(StringUtils::isNotBlank)
            .findFirst()
            .orElse(playingNow);
      }

      this.showRepository.updatePlayingNow(showSubdomain, resolvedPlayingNow);
      return true;
    }
    log.errorf("updatePlayingNow unexpected: show not found for subdomain=%s, playingNow=%s", showSubdomain, playingNow);
    throw new CustomGraphQLExceptionResolver(StatusResponse.UNEXPECTED_ERROR.name());
  }

  public Boolean updatePlayingNext(String showSubdomain, String playingNext) {
    Optional<Show> show = this.showRepository.findSequenceNamesByShowSubdomain(showSubdomain);
    if (show.isPresent()) {
      Show existingShow = show.get();

      String resolvedPlayingNext = playingNext;
      if (CollectionUtils.isNotEmpty(existingShow.getSequences())) {
        resolvedPlayingNext = existingShow.getSequences().stream()
            .filter(sequence -> StringUtils.equalsIgnoreCase(sequence.getName(), playingNext))
            .map(Sequence::getDisplayName)
            .filter(StringUtils::isNotBlank)
            .findFirst()
            .orElse(playingNext);
      }

      this.showRepository.updatePlayingNext(showSubdomain, resolvedPlayingNext);
      return true;
    }
    log.errorf("updatePlayingNext unexpected: show not found for subdomain=%s, playingNext=%s", showSubdomain, playingNext);
    throw new CustomGraphQLExceptionResolver(StatusResponse.UNEXPECTED_ERROR.name());
  }

  public Boolean addSequenceToQueue(String showSubdomain, String name, Float latitude, Float longitude, String viewerId,
      String locationPermission) {
    // Use optimized query that excludes large stats but keeps fields needed for validation
    Optional<Show> show = this.showRepository.findByShowSubdomainForMutations(showSubdomain);
    if (show.isPresent()) {
      Show existingShow = show.get();
      String clientIp = ClientUtil.getClientIP(context);
      if (StringUtils.isEmpty(clientIp)) {
        log.errorf("Client IP not found or empty in addSequenceToQueue: showSubdomain=%s, name=%s", showSubdomain, name);
        throw new CustomGraphQLExceptionResolver(StatusResponse.UNEXPECTED_ERROR.name());
      }
      Decision decision = RuleChain.firstDenial(REQUEST_RULES,
          new EvaluationContext(existingShow, clientIp, viewerId, latitude, longitude, null));
      if (decision.denied()) {
        // PRD-019 — the LOGGED reason may be more specific than the THROWN one.
        // The thrown reason is a client contract (the viewer page switches its
        // message blocks on it), so it stays exactly as the rule decided.
        this.logRejectedRequest(showSubdomain, name, viewerId, this.statReason(decision.reason(), locationPermission));
        throw new CustomGraphQLExceptionResolver(decision.reason());
      }
      Optional<Sequence> requestedSequence = show.get().getSequences().stream()
          .filter(seq -> StringUtils.equalsIgnoreCase(seq.getName(), name))
          .findFirst();
      if (requestedSequence.isPresent()) {
        this.checkIfSequenceUnavailable(show.get(), requestedSequence.get());
        this.checkIfSequenceRequested(show.get(), requestedSequence.get());

        // PSA-v2 PR-3 (Q6): leader sequence injection. If the show has a
        // requestLeaderSequence configured and the named sequence exists in
        // the FPP-synced sequence list, inject it at the lower position so
        // the existing min-position dequeue plays the leader first, then
        // the viewer's request. Leader is marked viewerRequested="LEADER"
        // to mirror the PSA marker pattern. Same null/empty/missing-target
        // handling as PSAs: silently fall through if leader can't play.
        Optional<Sequence> leaderSequence = this.resolveRequestLeaderSequence(show.get());
        // Don't inject the leader when the viewer requested the leader
        // sequence itself — it would queue the same sequence twice
        // back-to-back. Mirrors the vote-leader guard in plugins-api
        // processWinningVote (PSA-v2 review item 9).
        if (leaderSequence.isPresent()
            && StringUtils.equalsIgnoreCase(leaderSequence.get().getName(), requestedSequence.get().getName())) {
          leaderSequence = Optional.empty();
        }

        // Build request and stat
        long nextPosition = this.showRepository.nextRequestPosition(existingShow);
        Request request = Request.builder()
            .sequence(requestedSequence.get())
            .ownerRequested(false)
            .viewerRequested(StringUtils.isEmpty(clientIp) ? "" : clientIp)
            .position(Math.toIntExact(leaderSequence.isPresent() ? nextPosition + 1 : nextPosition))
            .build();
        // #175 — the stats-excluded list is documented as covering requests
        // as well as votes and page views, but requests were counted
        // regardless. Suppress the stat (not the request) like the vote path.
        Stat.Jukebox jukeboxStat = isStatsExcluded(existingShow, clientIp) ? null : Stat.Jukebox.builder()
            .dateTime(LocalDateTime.now())
            .name(requestedSequence.get().getName())
            .viewerId(viewerId)
            .build();

        if (leaderSequence.isPresent()) {
          // Leader gets the lower position so min-position dequeue plays it first.
          Request leaderRequest = Request.builder()
              .sequence(leaderSequence.get())
              .ownerRequested(false)
              .viewerRequested("LEADER")
              .position(Math.toIntExact(nextPosition))
              .build();
          // Batched write: single DB call for both rows + the (viewer-named) stat.
          this.showRepository.appendMultipleRequestsAndJukeboxStat(
              showSubdomain, List.of(leaderRequest, request), jukeboxStat);
        } else {
          // Batched write: single DB call for both request and stat
          this.showRepository.appendRequestAndJukeboxStat(showSubdomain, request, jukeboxStat);
        }

        // Bump session window so the request counts toward dwell tracking
        try {
          this.showRepository.upsertViewerSession(showSubdomain, clientIp, viewerId, LocalDateTime.now());
        } catch (Exception e) {
          log.warnf("upsertViewerSession failed for showSubdomain=%s: %s", showSubdomain, e.getMessage());
        }

        // Update in-memory list so PSA position calculation sees this request
        if (show.get().getRequests() == null) {
          show.get().setRequests(new ArrayList<>());
        }
        leaderSequence.ifPresent(seq -> show.get().getRequests().add(Request.builder()
            .sequence(seq)
            .ownerRequested(false)
            .viewerRequested("LEADER")
            .position(Math.toIntExact(nextPosition))
            .build()));
        show.get().getRequests().add(request);

        // Handle PSA if needed (calculate inline without re-fetching)
        // jukeboxStat == null means this request is stats-excluded (#175). The
        // PSA cadence is derived from the recorded stats, so a suppressed
        // request leaves the count frozen — running this anyway would re-hit
        // the same `% psaFrequency == 0` on EVERY request from that device and
        // inject a PSA each time. An excluded test device shouldn't drive the
        // show-wide PSA cadence at all.
        if (jukeboxStat != null && show.get().getPreferences().getPsaEnabled()
            && !show.get().getPreferences().getManagePsa()
            && CollectionUtils.isNotEmpty(show.get().getPsaSequences())) {
          // Calculate total requests today (existing + 1 we just added)
          int requestsMadeToday = (int) show.get().getStats().getJukebox().stream()
              .filter(stat -> stat.getDateTime().isAfter(LocalDateTime.now().withHour(0).withMinute(0).withSecond(0)))
              .count() + 1; // +1 for the request we just added

          this.handlePsaForJukeboxInline(showSubdomain, show.get(), requestsMadeToday);
        }
        viewerMetrics.recordRequestSuccess();
        return true;
      } else { // It's a sequence group
        Optional<SequenceGroup> requestedSequenceGroup = show.get().getSequenceGroups().stream()
            .filter(seq -> StringUtils.equalsIgnoreCase(seq.getName(), name))
            .findFirst();
        if (requestedSequenceGroup.isPresent()) {
          List<Sequence> sequencesInGroup = show.get().getSequences().stream()
              .filter(
                  sequence -> StringUtils.equalsIgnoreCase(requestedSequenceGroup.get().getName(), sequence.getGroup()))
              .sorted(Comparator.comparing(Sequence::getOrder))
              .toList();

          // Check all sequences first
          for (Sequence sequence : sequencesInGroup) {
            this.checkIfSequenceRequested(show.get(), sequence);
          }
          // #177 — a grouped request used to skip the nightly cap entirely,
          // so it was accepted and then silently deprioritised by the
          // plugin's play selection (which caps each member row by name).
          // Reject it up front instead, so accepted means playable. Any
          // capped member caps the group, since requesting it queues them all.
          this.checkIfGroupUnavailable(show.get(), requestedSequenceGroup.get().getName(), sequencesInGroup);

          // Allocate all positions at once
          long startPosition = this.showRepository.allocatePositionBlock(existingShow, sequencesInGroup.size());

          // Build all requests using allocated positions
          List<Request> requests = new ArrayList<>();
          for (int i = 0; i < sequencesInGroup.size(); i++) {
            Request request = Request.builder()
                .sequence(sequencesInGroup.get(i))
                .ownerRequested(false)
                .viewerRequested(StringUtils.isEmpty(clientIp) ? "" : clientIp)
                .position(Math.toIntExact(startPosition + i))
                .build();
            requests.add(request);
          }
          // #175 — suppress the stat for excluded IPs; the group request
          // itself still queues.
          Stat.Jukebox jukeboxStat = isStatsExcluded(existingShow, clientIp) ? null : Stat.Jukebox.builder()
              .dateTime(LocalDateTime.now())
              .name(requestedSequenceGroup.get().getName())
              .viewerId(viewerId)
              .build();

          // Batched write: single DB call for all requests and stat
          this.showRepository.appendMultipleRequestsAndJukeboxStat(showSubdomain, requests, jukeboxStat);

          try {
            this.showRepository.upsertViewerSession(showSubdomain, clientIp, viewerId, LocalDateTime.now());
          } catch (Exception e) {
            log.warnf("upsertViewerSession failed for showSubdomain=%s: %s", showSubdomain, e.getMessage());
          }

          // Update in-memory list so PSA position calculation sees these requests
          if (show.get().getRequests() == null) {
            show.get().setRequests(new ArrayList<>());
          }
          show.get().getRequests().addAll(requests);

          // Handle PSA if needed (calculate inline without re-fetching).
          // Skipped when the stat was suppressed (#175) — see the note on the
          // single-sequence path: the cadence counts recorded stats, so acting
          // on a frozen count would inject a PSA on every excluded request.
          if (jukeboxStat != null && show.get().getPreferences().getPsaEnabled()
              && !show.get().getPreferences().getManagePsa()
              && CollectionUtils.isNotEmpty(show.get().getPsaSequences())) {
            // Calculate total requests today (existing + 1 we just added for the group)
            int requestsMadeToday = (int) show.get().getStats().getJukebox().stream()
                .filter(stat -> stat.getDateTime().isAfter(LocalDateTime.now().withHour(0).withMinute(0).withSecond(0)))
                .count() + 1; // +1 for the group request we just added

            this.handlePsaForJukeboxInline(showSubdomain, show.get(), requestsMadeToday);
          }
          viewerMetrics.recordRequestSuccess();
          return true;
        }
      }
      log.errorf("Sequence or sequence group not found: showSubdomain=%s, name=%s", showSubdomain, name);
      throw new CustomGraphQLExceptionResolver("SEQUENCE_NOT_FOUND");
    }
    log.errorf("Show not found: showSubdomain=%s", showSubdomain);
    throw new CustomGraphQLExceptionResolver(StatusResponse.UNEXPECTED_ERROR.name());
  }

  public Boolean voteForSequence(String showSubdomain, String name, Float latitude, Float longitude, String viewerId) {
    // Use optimized query that excludes large stats
    Optional<Show> show = this.showRepository.findByShowSubdomainForMutations(showSubdomain);
    if (show.isPresent()) {
      Show existingShow = show.get();
      String clientIp = ClientUtil.getClientIP(context);
      if (StringUtils.isEmpty(clientIp)) {
        log.errorf("Client IP not found or empty in voteForSequence: showSubdomain=%s, name=%s", showSubdomain, name);
        throw new CustomGraphQLExceptionResolver(StatusResponse.UNEXPECTED_ERROR.name());
      }
      // #162 — only pay for the cap count read when a limit is configured,
      // keeping the rule pure (the count is supplied via the context). The count
      // is session-scoped: votes since votingWindowStartedAt, which rolls on a
      // new show-night (gap) so it's timezone-free.
      Integer dailyVoteLimit = existingShow.getPreferences().getDailyVoteLimit();
      LocalDateTime votingWindowStart = null;
      Long votesInWindow = null;
      if (dailyVoteLimit != null && dailyVoteLimit > 0) {
        votingWindowStart = this.resolveVotingWindowStart(existingShow);
        votesInWindow = this.voteEventRepository.countVotesSince(existingShow.id, viewerId, clientIp, votingWindowStart);
      }
      EvaluationContext ruleContext =
          new EvaluationContext(existingShow, clientIp, viewerId, latitude, longitude, votesInWindow);
      long readAt = System.nanoTime();
      Decision decision = RuleChain.firstDenial(VOTE_RULES, ruleContext);
      if (decision.denied()) {
        throw new CustomGraphQLExceptionResolver(decision.reason());
      }
      // AlreadyVotedRule decided on the copy read above. The write re-checks the
      // same condition atomically against the stored show (guardIp), so a
      // second vote that read before the first one landed can't count too.
      String guardIp = voterGuardIp(ruleContext);
      Optional<Sequence> requestedSequence = existingShow.getSequences().stream()
          .filter(seq -> StringUtils.equalsIgnoreCase(seq.getName(), name))
          .findFirst();
      if (requestedSequence.isPresent()) {
        this.checkIfSequenceUnavailable(existingShow, requestedSequence.get());
        boolean applied = this.saveSequenceVote(existingShow, requestedSequence.get(), clientIp, viewerId, false, guardIp);
        logVoteGuard(existingShow, requestedSequence.get().getName(), false, guardIp, applied, readAt);
        if (!applied) {
          throw new CustomGraphQLExceptionResolver(StatusResponse.ALREADY_VOTED.name());
        }
        this.recordVoteEvent(existingShow, requestedSequence.get().getName(), clientIp, viewerId, latitude, longitude);
        this.persistVotingWindow(existingShow, votingWindowStart);
        try {
          this.showRepository.upsertViewerSession(showSubdomain, clientIp, viewerId, LocalDateTime.now());
        } catch (Exception e) {
          log.warnf("upsertViewerSession failed for showSubdomain=%s: %s", showSubdomain, e.getMessage());
        }
        viewerMetrics.recordVoteSuccess();
        return true;
      } else { // It's a sequence group
        Optional<SequenceGroup> votedSequenceGroup = existingShow.getSequenceGroups().stream()
            .filter(seq -> StringUtils.equalsIgnoreCase(seq.getName(), name))
            .findFirst();
        if (votedSequenceGroup.isPresent()) {
          // #177 — group votes used to bypass the nightly cap outright (the
          // plugin returned a group vote before the cap check). Now that a
          // category can be exempted properly, they're subject to it: any
          // capped member caps the group, since winning plays them all.
          this.checkIfGroupUnavailable(existingShow, votedSequenceGroup.get().getName(),
              existingShow.getSequences());
          boolean applied = this.saveSequenceGroupVote(existingShow, votedSequenceGroup.get(), clientIp, viewerId, guardIp);
          logVoteGuard(existingShow, votedSequenceGroup.get().getName(), true, guardIp, applied, readAt);
          if (!applied) {
            throw new CustomGraphQLExceptionResolver(StatusResponse.ALREADY_VOTED.name());
          }
          this.recordVoteEvent(existingShow, votedSequenceGroup.get().getName(), clientIp, viewerId, latitude, longitude);
          this.persistVotingWindow(existingShow, votingWindowStart);
          try {
            this.showRepository.upsertViewerSession(showSubdomain, clientIp, viewerId, LocalDateTime.now());
          } catch (Exception e) {
            log.warnf("upsertViewerSession failed for showSubdomain=%s: %s", showSubdomain, e.getMessage());
          }
          viewerMetrics.recordVoteSuccess();
          return true;
        }
      }
    }
    log.errorf("voteForSequence unexpected: show or sequence not found for subdomain=%s, name=%s", showSubdomain, name);
    throw new CustomGraphQLExceptionResolver(StatusResponse.UNEXPECTED_ERROR.name());
  }

  // PRD-009 #165 — append a per-vote audit record (ADR-1 separate collection
  // keyed on the immutable Show id; ADR-5 coarse geo + per-doc TTL). Fire-and-
  // forget: a failure here must never block a vote that already succeeded,
  // mirroring upsertViewerSession. The rule-chain PR (ADR-4) will relocate this
  // call into the post-allow persistence step of the pipeline.
  private void recordVoteEvent(Show show, String sequenceName, String clientIp, String viewerId,
                               Float latitude, Float longitude) {
    // #168/#162 — vote events are written for ALL voters, including operator
    // stats-excluded IPs. "Exclude from stats" (#168) and "exempt from cap"
    // (#156) are separate operator controls: voteEvent is only the #162 daily-cap
    // counter (countVotesSince) plus the #165 audit store — it is NOT read by any
    // operator-facing analytics (those use the embedded stats.voting array, which
    // is already suppressed for excluded IPs in saveSequenceVote/GroupVote). So
    // suppressing the row here would let an excluded-but-not-exempt IP bypass the
    // daily cap; we record it so the cap still counts, accepting a test IP in the
    // audit.
    try {
      this.voteEventRepository.record(show.id, clientIp, viewerId, sequenceName, latitude, longitude);
    } catch (Exception e) {
      log.warnf("recordVoteEvent failed for showSubdomain=%s: %s", show.getShowSubdomain(), e.getMessage());
    }
  }

  // #162 — a gap longer than this since the last counted vote marks a new show
  // session, rolling the votes-left window. Same heuristic + constant intent as
  // #163's NIGHTLY_RESET_GAP_HOURS so the vote-cap and play-cap "nights" agree.
  private static final long VOTE_SESSION_GAP_HOURS = 6L;

  // #163 — mirror of plugins-api PluginService.NIGHTLY_RESET_GAP_HOURS: a gap
  // longer than this since the last counted play means playsToday is a stale
  // tally from a prior night and must not gate availability. Kept equal to
  // VOTE_SESSION_GAP_HOURS so vote-cap and play-cap "nights" stay aligned.
  // Package-private so GraphQLQueryService.stampGroupNightlyCap (#186) gates on
  // the same value instead of keeping its own copy.
  static final long NIGHTLY_RESET_GAP_HOURS = 6L;

  // #162 — resolve the current votes-left session window. Rolls forward (in
  // memory; persisted by persistVotingWindow on a successful vote) when there's
  // no window yet or the last counted vote was more than VOTE_SESSION_GAP_HOURS
  // ago — i.e. a new show-night the operator never explicitly re-enabled.
  // Fully UTC-explicit so it lines up with the UTC-stamped voteEvent.votedAt
  // regardless of the (PRD-011) container zone.
  private LocalDateTime resolveVotingWindowStart(Show show) {
    var prefs = show.getPreferences();
    LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
    LocalDateTime window = prefs.getVotingWindowStartedAt();
    LocalDateTime lastVote = prefs.getLastVoteCountedAt();
    if (window == null || lastVote == null || lastVote.isBefore(now.minusHours(VOTE_SESSION_GAP_HOURS))) {
      window = now;
      prefs.setVotingWindowStartedAt(window);
    }
    return window;
  }

  // #162 — persist the session window + last-vote marker after a counted vote
  // (gated on a configured limit). Best-effort, mirroring recordVoteEvent: a
  // failure here must never undo a vote that already succeeded.
  private void persistVotingWindow(Show show, LocalDateTime windowStart) {
    if (windowStart == null) {
      return;
    }
    try {
      this.showRepository.updateVotingWindow(show.getShowSubdomain(), windowStart, LocalDateTime.now(ZoneOffset.UTC));
    } catch (Exception e) {
      log.warnf("updateVotingWindow failed for showSubdomain=%s: %s", show.getShowSubdomain(), e.getMessage());
    }
  }

  /** PRD-019 — see {@link RejectionReason}. Supplies the request-scoped facts. */
  private String statReason(String reason, String locationPermission) {
    return RejectionReason.forStat(reason, ClientTypeUtil.isInAppBrowser(context), locationPermission);
  }

  // V15 — log a refused addSequenceToQueue attempt for the conversion funnel.
  // Best-effort: failures here must not block the rejection path.
  private void logRejectedRequest(String showSubdomain, String sequenceName, String viewerId, String reason) {
    try {
      this.showRepository.appendRejectedRequestStat(
          showSubdomain,
          Stat.RejectedRequest.builder()
              .name(sequenceName)
              .viewerId(viewerId)
              .reason(reason)
              .dateTime(LocalDateTime.now())
              .build()
      );
    } catch (Exception e) {
      log.warnf("appendRejectedRequestStat failed for showSubdomain=%s reason=%s: %s", showSubdomain, reason, e.getMessage());
    }
  }

  /**
   * #73 — rejects a request/vote for a sequence that can't currently play: it's
   * on the hide-after-play cooldown ({@code visibilityCount > 0}) or has reached
   * its #163 nightly play cap ({@code playsToday >= nightlyPlayLimit}). The
   * viewer page grays these out, but this is the server-side guard so a client
   * that doesn't (e.g. a custom page) can't queue or skew votes on a sequence
   * that plugins-api would only skip at play-selection.
   */
  private void checkIfSequenceUnavailable(Show show, Sequence requestedSequence) {
    Integer visibilityCount = requestedSequence.getVisibilityCount();
    if (visibilityCount != null && visibilityCount > 0) {
      // PRD-019 pattern: the LOGGED reason narrows so the funnel can tell these
      // causes apart; the THROWN reason stays the client contract.
      this.logRejectedRequest(show.getShowSubdomain(), requestedSequence.getName(), null,
          RejectionReason.SEQUENCE_UNAVAILABLE_COOLDOWN);
      throw new CustomGraphQLExceptionResolver(StatusResponse.SEQUENCE_UNAVAILABLE.name());
    }
    Integer nightlyLimit = show.getPreferences().getNightlyPlayLimit();
    // #163 — only trust playsToday while the tally belongs to the current
    // show-night. At a new night's first selection playsToday still holds last
    // night's counts until the first play records and resets them (the reset
    // lives in plugins-api applyNightlyPlayCount, not on this read path). Mirror
    // plugins-api's isNewShowNight gate exactly — same bare now() clock (the
    // field's writer) + NIGHTLY_RESET_GAP_HOURS — so this guard can't reject a
    // sequence that the play-selection path would happily play.
    //
    // #177 — anyLimitActive rather than a bare show-limit check, since a
    // category may carry its own limit while the show sets none. The
    // per-sequence decision is shared with plugins-api's play selection and
    // the viewer page's gray-out so all three agree on what is capped.
    LocalDateTime lastPlayCounted = show.getPreferences().getLastPlayCountedAt();
    boolean nightlyActive = NightlyPlayLimitHelper.anyLimitActive(nightlyLimit, show.getCategories())
        && lastPlayCounted != null
        && !lastPlayCounted.isBefore(LocalDateTime.now().minusHours(NIGHTLY_RESET_GAP_HOURS));
    if (nightlyActive && NightlyPlayLimitHelper.isCapped(requestedSequence, nightlyLimit, show.getCategories())) {
      this.logRejectedRequest(show.getShowSubdomain(), requestedSequence.getName(), null,
          RejectionReason.SEQUENCE_UNAVAILABLE_NIGHTLY_CAP);
      throw new CustomGraphQLExceptionResolver(StatusResponse.SEQUENCE_UNAVAILABLE.name());
    }
  }

  /**
   * #177 — the grouped counterpart of {@link #checkIfSequenceUnavailable}.
   *
   * <p>Requesting or voting a group queues/plays every member, so the group is
   * unavailable as soon as any member has hit its nightly limit. Uses the same
   * new-show-night gate as the single-sequence path, so this can't reject
   * something the plugin's play selection would happily play.
   */
  private void checkIfGroupUnavailable(Show show, String groupName, List<Sequence> sequences) {
    Integer nightlyLimit = show.getPreferences().getNightlyPlayLimit();
    LocalDateTime lastPlayCounted = show.getPreferences().getLastPlayCountedAt();
    boolean nightlyActive = NightlyPlayLimitHelper.anyLimitActive(nightlyLimit, show.getCategories())
        && lastPlayCounted != null
        && !lastPlayCounted.isBefore(LocalDateTime.now().minusHours(NIGHTLY_RESET_GAP_HOURS));
    if (nightlyActive
        && NightlyPlayLimitHelper.isGroupCapped(groupName, sequences, nightlyLimit, show.getCategories())) {
      this.logRejectedRequest(show.getShowSubdomain(), groupName, null,
          RejectionReason.SEQUENCE_UNAVAILABLE_GROUP_CAP);
      throw new CustomGraphQLExceptionResolver(StatusResponse.SEQUENCE_UNAVAILABLE.name());
    }
  }

  private void checkIfSequenceRequested(Show show, Sequence requestedSequence) {
    if (this.isRequestedSequencePlayingNow(show, requestedSequence)) {
      this.logRejectedRequest(show.getShowSubdomain(), requestedSequence.getName(), null, StatusResponse.SEQUENCE_REQUESTED.name());
      throw new CustomGraphQLExceptionResolver(StatusResponse.SEQUENCE_REQUESTED.name());
    }
    if (this.isRequestedSequencePlayingNext(show, requestedSequence)) {
      this.logRejectedRequest(show.getShowSubdomain(), requestedSequence.getName(), null, StatusResponse.SEQUENCE_REQUESTED.name());
      throw new CustomGraphQLExceptionResolver(StatusResponse.SEQUENCE_REQUESTED.name());
    }
    if (this.isRequestedSequenceWithinRequestLimit(show, requestedSequence)) {
      this.logRejectedRequest(show.getShowSubdomain(), requestedSequence.getName(), null, StatusResponse.SEQUENCE_REQUESTED.name());
      throw new CustomGraphQLExceptionResolver(StatusResponse.SEQUENCE_REQUESTED.name());
    }
    if (this.isRequestedCategoryWithinRequestLimit(show, requestedSequence)) {
      this.logRejectedRequest(show.getShowSubdomain(), requestedSequence.getName(), null, RejectionReason.CATEGORY_REQUEST_LIMIT);
      throw new CustomGraphQLExceptionResolver(StatusResponse.SEQUENCE_REQUESTED.name());
    }
  }

  private Boolean isRequestedSequencePlayingNow(Show show, Sequence requestedSequence) {
    return StringUtils.equalsIgnoreCase(show.getPlayingNow(), requestedSequence.getName())
        || (StringUtils.isNotEmpty(requestedSequence.getDisplayName())
            && StringUtils.equalsIgnoreCase(show.getPlayingNow(), requestedSequence.getDisplayName()));
  }

  private Boolean isRequestedSequencePlayingNext(Show show, Sequence requestedSequence) {
    return StringUtils.equalsIgnoreCase(show.getPlayingNext(), requestedSequence.getName())
        || (StringUtils.isNotEmpty(requestedSequence.getDisplayName())
            && StringUtils.equalsIgnoreCase(show.getPlayingNext(), requestedSequence.getDisplayName()));
  }

  private Boolean isRequestedSequenceWithinRequestLimit(Show show, Sequence requestedSequence) {
    if (show.getPreferences().getJukeboxRequestLimit() != 0) {
      // Count only viewer song requests in the "last N" dedup window.
      // Operator-injected rows (PSAs, leaders, overrides) must not consume
      // window slots, or a real recent request falls out of the window and
      // becomes re-requestable (PSA-v2 review item 10). isSongLike excludes
      // PSA/leader names — the same predicate isQueueFull uses.
      List<String> requestNamesLastToFirst = show.getRequests().stream()
          .filter(request -> request.getSequence() != null
              && PluginQueueHelper.isSongLike(show, request.getSequence().getName()))
          // Highest position (most recent) first; null positions sort last so a
          // request with an unset position can't NPE the comparator (#72).
          .sorted(Comparator.comparing(Request::getPosition,
              Comparator.nullsLast(Comparator.reverseOrder())))
          .limit(show.getPreferences().getJukeboxRequestLimit())
          .map(request -> request.getSequence().getName())
          .toList();
      return requestNamesLastToFirst.contains(requestedSequence.getName());
    }
    return false;
  }

  // PRD-009 #72 — collective request limit for a category. If the requested
  // sequence's category is a first-class Category with a requestLimit, deny when
  // ANY member of that category is within the last `requestLimit` song-like
  // requests — so a whole group (e.g. non-seasonal songs) is throttled together,
  // not just each title individually. Uses the same song-like recent window as
  // the per-sequence limit.
  private Boolean isRequestedCategoryWithinRequestLimit(Show show, Sequence requestedSequence) {
    String category = requestedSequence.getCategory();
    if (StringUtils.isEmpty(category) || CollectionUtils.isEmpty(show.getCategories())) {
      return false;
    }
    Optional<Category> matchingCategory = show.getCategories().stream()
        .filter(c -> StringUtils.equalsIgnoreCase(c.getName(), category))
        .findFirst();
    if (matchingCategory.isEmpty() || matchingCategory.get().getRequestLimit() == null
        || matchingCategory.get().getRequestLimit() == 0) {
      return false;
    }
    List<String> recentRequestNames = show.getRequests().stream()
        .filter(request -> request.getSequence() != null
            && PluginQueueHelper.isSongLike(show, request.getSequence().getName()))
        // Highest position (most recent) first; null positions sort last so a
        // request with an unset position can't NPE the comparator (#72).
        .sorted(Comparator.comparing(Request::getPosition,
            Comparator.nullsLast(Comparator.reverseOrder())))
        .limit(matchingCategory.get().getRequestLimit())
        .map(request -> request.getSequence().getName())
        .toList();
    return show.getSequences().stream()
        .filter(seq -> StringUtils.equalsIgnoreCase(seq.getCategory(), category))
        .anyMatch(seq -> recentRequestNames.stream()
            .anyMatch(name -> StringUtils.equalsIgnoreCase(name, seq.getName())));
  }

  private void saveSequenceRequest(String showSubdomain, Show show, Sequence requestedSequence, String ipAddress) {
    long nextPosition = this.showRepository.nextRequestPosition(show);
    Request request = Request.builder()
        .sequence(requestedSequence)
        .ownerRequested(false)
        .viewerRequested(StringUtils.isEmpty(ipAddress) ? "" : ipAddress)
        .position(Math.toIntExact(nextPosition))
        .build();
    this.showRepository.appendRequest(showSubdomain, request);
    if (CollectionUtils.isEmpty(show.getRequests())) {
      show.setRequests(new ArrayList<>());
    }
    show.getRequests().add(request);
  }

  /**
   * PSA-v2 PR-3 (Q6): resolves the configured request-leader sequence to a
   * playable {@link Sequence}. Returns empty when:
   * <ul>
   *   <li>the show has no {@code requestLeaderSequence} configured
   *       (null or blank — admin cleared the field), or</li>
   *   <li>the configured name doesn't match any sequence in
   *       {@code show.getSequences()} (FPP-synced source of truth) — same
   *       silent-skip semantics PSAs use when their target sequence is missing
   *       from FPP.</li>
   * </ul>
   */
  private Optional<Sequence> resolveRequestLeaderSequence(Show show) {
    String leaderName = show.getRequestLeaderSequence();
    if (StringUtils.isBlank(leaderName) || CollectionUtils.isEmpty(show.getSequences())) {
      return Optional.empty();
    }
    return show.getSequences().stream()
        .filter(seq -> StringUtils.equalsIgnoreCase(seq.getName(), leaderName))
        .findFirst();
  }

  private void handlePsaForJukeboxInline(String showSubdomain, Show show, int requestsMadeToday) {
    // Inline PSA handling that doesn't require re-fetching show
    if (requestsMadeToday % show.getPreferences().getPsaFrequency() == 0) {
      // Honor the Q1 enabled toggle (review item 7): a PSA soft-disabled via
      // the Special Roles tab must not be injected in unmanaged jukebox mode,
      // matching the managed path's enabled filter. nullsFirst on lastPlayed
      // (review item 14) treats a never-played PSA as highest priority instead
      // of NPEing, and the null-safe order/name tie-break mirrors
      // handlePsaRoundRobin so all PSA pickers order identically.
      Optional<PsaSequence> nextPsaSequence = show.getPsaSequences().stream()
          .filter(psa -> psa != null && !Boolean.FALSE.equals(psa.getEnabled()))
          .min(Comparator
              .comparing(PsaSequence::getLastPlayed, Comparator.nullsFirst(Comparator.naturalOrder()))
              .thenComparing(psa -> psa.getOrder() != null ? psa.getOrder() : Integer.MAX_VALUE)
              .thenComparing(psa -> psa.getName() != null ? psa.getName() : ""));
      if (nextPsaSequence.isPresent()) {
        Optional<Sequence> sequenceToAdd = show.getSequences().stream()
            .filter(sequence -> StringUtils.equalsIgnoreCase(sequence.getName(), nextPsaSequence.get().getName()))
            .findFirst();
        show.getPsaSequences().get(show.getPsaSequences().indexOf(nextPsaSequence.get()))
            .setLastPlayed(LocalDateTime.now());
        this.showRepository.updatePsaSequences(showSubdomain, show.getPsaSequences());
        sequenceToAdd.ifPresent(sequence -> this.saveSequenceRequest(showSubdomain, show, sequence, "PSA"));
      }
    }
  }

  /**
   * The IP the vote write must check against the stored show ("one vote per
   * viewer per round"), or null when the check doesn't apply: check-if-voted is
   * off, or the IP is voting-exempt. Same inputs as AlreadyVotedRule.
   */
  private static String voterGuardIp(EvaluationContext ctx) {
    // ctx.ip() is never empty here: voteForSequence rejects a request without one.
    boolean guarded = BooleanUtils.isTrue(ctx.show().getPreferences().getCheckIfVoted()) && !ctx.votingExempt();
    return guarded ? ctx.ip() : null;
  }

  // TEMPORARY diagnostic (remove once the duplicate-vote investigation closes).
  // One line per guarded vote, no IPs. outcome=GUARD_REJECTED means the copy the
  // rule read said "hasn't voted" but the stored show already listed the IP:
  // either a concurrent vote from the same viewer, or a read that missed a
  // stored voter (the unexplained repeats on a few shows).
  private void logVoteGuard(Show show, String target, boolean group, String guardIp, boolean applied, long readAtNanos) {
    if (guardIp == null) {
      return;
    }
    List<Vote> votes = show.getVotes() == null ? List.of() : show.getVotes();
    int targetVotersRead = votes.stream()
        .filter(v -> group
            ? v.getSequenceGroup() != null && StringUtils.equalsIgnoreCase(v.getSequenceGroup().getName(), target)
            : v.getSequence() != null && StringUtils.equalsIgnoreCase(v.getSequence().getName(), target))
        .mapToInt(v -> v.getViewersVoted() == null ? 0 : v.getViewersVoted().size())
        .sum();
    int votersRead = votes.stream().mapToInt(v -> v.getViewersVoted() == null ? 0 : v.getViewersVoted().size()).sum();
    log.infof("VOTE_GUARD show=%s outcome=%s entriesRead=%d votersRead=%d targetVotersRead=%d readToWriteMs=%d",
        show.getShowSubdomain(), applied ? "APPLIED" : "GUARD_REJECTED", votes.size(), votersRead, targetVotersRead,
        (System.nanoTime() - readAtNanos) / 1_000_000);
  }

  // Bounded: each failed attempt means the entry appeared or disappeared
  // between the two write shapes (a concurrent first vote, or the plugin
  // removing a winner). Settling takes one or two rounds in practice.
  private static final int VOTE_WRITE_ATTEMPTS = 4;

  /**
   * Writes one vote through the two conditional shapes (append to the existing
   * entry, or push a new one), starting with the one the read copy suggests.
   * Returns false when the guard rejected it: this IP already has a vote stored.
   */
  private boolean writeVote(String showSubdomain, boolean entryExists, BooleanSupplier append,
                            BooleanSupplier push, String guardIp) {
    boolean tryAppendFirst = entryExists;
    for (int attempt = 0; attempt < VOTE_WRITE_ATTEMPTS; attempt++) {
      boolean applied = tryAppendFirst ? append.getAsBoolean() : push.getAsBoolean();
      if (applied) {
        return true;
      }
      applied = tryAppendFirst ? push.getAsBoolean() : append.getAsBoolean();
      if (applied) {
        return true;
      }
      if (guardIp != null && this.showRepository.hasVotedThisRound(showSubdomain, guardIp)) {
        return false;
      }
      tryAppendFirst = !tryAppendFirst;
    }
    log.errorf("vote write did not settle after %d attempts for showSubdomain=%s", VOTE_WRITE_ATTEMPTS, showSubdomain);
    throw new CustomGraphQLExceptionResolver(StatusResponse.UNEXPECTED_ERROR.name());
  }

  private boolean saveSequenceVote(Show show, Sequence votedSequence, String ipAddress, String viewerId,
                                   Boolean isGrouped, String guardIp) {
    // The read matches names case-insensitively, the write filters exactly, so
    // append under the stored entry's own name: a case-only rename must not
    // split one song's votes across two entries.
    Optional<String> storedName = show.getVotes().stream()
        .filter(vote -> vote.getSequence() != null)
        .map(vote -> vote.getSequence().getName())
        .filter(stored -> StringUtils.equalsIgnoreCase(stored, votedSequence.getName()))
        .findFirst();

    LocalDateTime voteTime = LocalDateTime.now();
    String voterIp = StringUtils.isEmpty(ipAddress) ? "" : ipAddress;

    // Suppress the voting stat for grouped votes (existing behavior) and for
    // operator stats-excluded IPs (#168). The vote itself still registers; only
    // the analytics stat is skipped.
    boolean suppressStat = isGrouped || isStatsExcluded(show, voterIp);
    Stat.Voting votingStat = suppressStat ? null : Stat.Voting.builder()
        .dateTime(voteTime)
        .name(votedSequence.getName())
        .viewerId(viewerId)
        .build();

    Vote newVote = Vote.builder()
        .sequence(votedSequence)
        .ownerVoted(false)
        .lastVoteTime(voteTime)
        .viewersVoted(List.of(voterIp))
        .votes(isGrouped ? 1001 : 1)
        .build();

    return writeVote(show.getShowSubdomain(), storedName.isPresent(),
        () -> this.showRepository.incrementVoteAndAppendVoter(show.getShowSubdomain(),
            storedName.orElse(votedSequence.getName()), voterIp, voteTime, votingStat, guardIp),
        () -> this.showRepository.addNewVoteAndStat(show.getShowSubdomain(), newVote, votingStat, guardIp),
        guardIp);
  }

  // #168 — operator-managed list of IPs (their own test/record devices) whose
  // interactions are kept out of statistics. Null/empty list = nobody excluded.
  private static boolean isStatsExcluded(Show show, String ip) {
    // Entries may be single addresses, CIDR blocks or ranges (#175).
    return IpMatcher.matchesAny(show.getPreferences().getStatsExcludedIps(), ip);
  }

  private boolean saveSequenceGroupVote(Show show, SequenceGroup votedSequenceGroup, String ipAddress,
                                        String viewerId, String guardIp) {
    // Stored name, as in saveSequenceVote.
    Optional<String> storedName = show.getVotes().stream()
        .filter(vote -> vote.getSequenceGroup() != null)
        .map(vote -> vote.getSequenceGroup().getName())
        .filter(stored -> StringUtils.equalsIgnoreCase(stored, votedSequenceGroup.getName()))
        .findFirst();

    LocalDateTime voteTime = LocalDateTime.now();
    // Suppress the voting stat for operator stats-excluded IPs (#168), mirroring
    // saveSequenceVote on the per-sequence path. The vote itself still registers;
    // only the analytics stat is skipped so a test/record device voting for a
    // group doesn't pollute voting analytics.
    Stat.Voting votingStat = isStatsExcluded(show, ipAddress) ? null : Stat.Voting.builder()
        .dateTime(voteTime)
        .name(votedSequenceGroup.getName())
        .viewerId(viewerId)
        .build();

    Vote newVote = Vote.builder()
        .sequenceGroup(votedSequenceGroup)
        .ownerVoted(false)
        .lastVoteTime(voteTime)
        .viewersVoted(List.of(ipAddress))
        .votes(1)
        .build();

    return writeVote(show.getShowSubdomain(), storedName.isPresent(),
        () -> this.showRepository.incrementSequenceGroupVoteAndAppendVoter(show.getShowSubdomain(),
            storedName.orElse(votedSequenceGroup.getName()), ipAddress, voteTime, votingStat, guardIp),
        () -> this.showRepository.addNewVoteAndStat(show.getShowSubdomain(), newVote, votingStat, guardIp),
        guardIp);
  }
}
