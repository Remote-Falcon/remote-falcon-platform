package com.remotefalcon.rules;

import com.remotefalcon.library.enums.LocationCheckMethod;
import com.remotefalcon.library.enums.StatusResponse;
import com.remotefalcon.library.models.GpsLocation;
import com.remotefalcon.library.models.Preference;
import com.remotefalcon.library.models.Request;
import com.remotefalcon.library.models.Vote;
import com.remotefalcon.library.quarkus.entity.Show;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Unit tests for the individual enforcement rules (PRD-009, ADR-4). These run
 * locally — extracting the predicates into pure rules is what makes the viewer's
 * gating logic unit-testable without a database.
 */
class RulesTest {

  private static Show showWith(Preference preferences) {
    Show show = new Show();
    show.setShowSubdomain("test-show");
    show.setPreferences(preferences);
    show.setVotes(new ArrayList<>());
    show.setRequests(new ArrayList<>());
    return show;
  }

  private static EvaluationContext ctx(Show show, String ip) {
    return new EvaluationContext(show, ip, null, null, null, null);
  }

  private static EvaluationContext ctx(Show show, String ip, Float lat, Float lon) {
    return new EvaluationContext(show, ip, null, lat, lon, null);
  }

  private static EvaluationContext ctxVotes(Show show, String ip, Long votesToday) {
    return new EvaluationContext(show, ip, null, null, null, votesToday);
  }

  // --- BlockedIpRule -------------------------------------------------------

  @Test
  void blockedIp_deniesNaughtyWhenIpOnList() {
    Preference p = new Preference();
    p.setBlockedViewerIps(new HashSet<>(List.of("1.2.3.4")));
    Decision d = new BlockedIpRule().evaluate(ctx(showWith(p), "1.2.3.4"));
    assertTrue(d.denied());
    assertEquals(StatusResponse.NAUGHTY.name(), d.reason());
  }

  @Test
  void blockedIp_allowsWhenIpNotOnList() {
    Preference p = new Preference();
    p.setBlockedViewerIps(new HashSet<>(List.of("9.9.9.9")));
    assertFalse(new BlockedIpRule().evaluate(ctx(showWith(p), "1.2.3.4")).denied());
  }

  @Test
  void blockedIp_allowsWhenListEmpty() {
    Preference p = new Preference();
    p.setBlockedViewerIps(new HashSet<>());
    assertFalse(new BlockedIpRule().evaluate(ctx(showWith(p), "1.2.3.4")).denied());
  }

  @Test
  void blockedIp_deniesAddressInsideACidrBlock() {
    // #175 — a CIDR entry used to be compared as a whole string, so it
    // matched nothing and the operator's block silently did nothing.
    Preference p = new Preference();
    p.setBlockedViewerIps(new HashSet<>(List.of("203.0.113.0/24")));
    Decision d = new BlockedIpRule().evaluate(ctx(showWith(p), "203.0.113.77"));
    assertTrue(d.denied());
    assertEquals(StatusResponse.NAUGHTY.name(), d.reason());
  }

  @Test
  void blockedIp_allowsAddressOutsideTheCidrBlock() {
    Preference p = new Preference();
    p.setBlockedViewerIps(new HashSet<>(List.of("203.0.113.0/24")));
    assertFalse(new BlockedIpRule().evaluate(ctx(showWith(p), "203.0.114.77")).denied());
  }

  @Test
  void blockedIp_deniesAddressInsideARange() {
    Preference p = new Preference();
    p.setBlockedViewerIps(new HashSet<>(List.of("10.0.0.5-10.0.0.9")));
    assertTrue(new BlockedIpRule().evaluate(ctx(showWith(p), "10.0.0.7")).denied());
    assertFalse(new BlockedIpRule().evaluate(ctx(showWith(p), "10.0.0.10")).denied());
  }

  @Test
  void blockedIp_junkEntryDoesNotBlockEveryone() {
    // Lists saved before validation existed can hold junk. It must neither
    // match nor stop a valid sibling rule from matching.
    Preference p = new Preference();
    p.setBlockedViewerIps(new HashSet<>(List.of("my office", "203.0.113.0/24")));
    assertFalse(new BlockedIpRule().evaluate(ctx(showWith(p), "8.8.8.8")).denied());
    assertTrue(new BlockedIpRule().evaluate(ctx(showWith(p), "203.0.113.1")).denied());
  }

  // --- votingExempt (EvaluationContext) ------------------------------------

  @Test
  void votingExempt_honoursCidrAndRangeEntries() {
    Preference p = new Preference();
    p.setVotingExemptIps(new HashSet<>(List.of("192.168.10.0/24", "10.1.1.5-10.1.1.9")));
    assertTrue(ctx(showWith(p), "192.168.10.42").votingExempt());
    assertTrue(ctx(showWith(p), "10.1.1.7").votingExempt());
    assertFalse(ctx(showWith(p), "192.168.11.42").votingExempt());
  }

  @Test
  void votingExempt_stillHonoursPlainAddresses() {
    Preference p = new Preference();
    p.setVotingExemptIps(new HashSet<>(List.of("1.2.3.4")));
    assertTrue(ctx(showWith(p), "1.2.3.4").votingExempt());
    assertFalse(ctx(showWith(p), "1.2.3.5").votingExempt());
  }

  @Test
  void votingExempt_falseWhenListNullOrEmpty() {
    Preference p = new Preference();
    assertFalse(ctx(showWith(p), "1.2.3.4").votingExempt());
    p.setVotingExemptIps(new HashSet<>());
    assertFalse(ctx(showWith(p), "1.2.3.4").votingExempt());
  }

  // --- AlreadyVotedRule ----------------------------------------------------

  @Test
  void alreadyVoted_skipsWhenCheckDisabled() {
    Preference p = new Preference();
    p.setCheckIfVoted(false);
    Show show = showWith(p);
    show.getVotes().add(Vote.builder().viewersVoted(new ArrayList<>(List.of("1.2.3.4"))).build());
    assertEquals(Decision.Outcome.SKIP, new AlreadyVotedRule().evaluate(ctx(show, "1.2.3.4")).outcome());
  }

  @Test
  void alreadyVoted_deniesWhenIpAlreadyVoted() {
    Preference p = new Preference();
    p.setCheckIfVoted(true);
    Show show = showWith(p);
    show.getVotes().add(Vote.builder().viewersVoted(new ArrayList<>(List.of("1.2.3.4"))).build());
    Decision d = new AlreadyVotedRule().evaluate(ctx(show, "1.2.3.4"));
    assertTrue(d.denied());
    assertEquals(StatusResponse.ALREADY_VOTED.name(), d.reason());
  }

  @Test
  void alreadyVoted_deniesWhenIpsVoteAlreadyWonThisRound() {
    Preference p = new Preference();
    p.setCheckIfVoted(true);
    Show show = showWith(p);
    // The winning entry (and its IPs) is gone; pickedVoters still lists them.
    show.setPickedVoters(new ArrayList<>(List.of("1.2.3.4")));
    Decision d = new AlreadyVotedRule().evaluate(ctx(show, "1.2.3.4"));
    assertTrue(d.denied());
    assertEquals(StatusResponse.ALREADY_VOTED.name(), d.reason());
  }

  @Test
  void alreadyVoted_allowsWhenIpHasNotVoted() {
    Preference p = new Preference();
    p.setCheckIfVoted(true);
    Show show = showWith(p);
    show.getVotes().add(Vote.builder().viewersVoted(new ArrayList<>(List.of("9.9.9.9"))).build());
    assertFalse(new AlreadyVotedRule().evaluate(ctx(show, "1.2.3.4")).denied());
  }

  @Test
  void alreadyVoted_skipsWhenIpIsVotingExempt() {
    Preference p = new Preference();
    p.setCheckIfVoted(true);
    p.setVotingExemptIps(new HashSet<>(List.of("1.2.3.4")));
    Show show = showWith(p);
    show.getVotes().add(Vote.builder().viewersVoted(new ArrayList<>(List.of("1.2.3.4"))).build());
    assertEquals(Decision.Outcome.SKIP, new AlreadyVotedRule().evaluate(ctx(show, "1.2.3.4")).outcome());
  }

  @Test
  void alreadyVoted_allowsWhenVotesNull() {
    // Fresh/empty show: votes array is null. Must not NPE — treat as not-voted.
    Preference p = new Preference();
    p.setCheckIfVoted(true);
    Show show = showWith(p);
    show.setVotes(null);
    assertFalse(new AlreadyVotedRule().evaluate(ctx(show, "1.2.3.4")).denied());
  }

  @Test
  void alreadyVoted_allowsWhenAVoteHasNullViewersVoted() {
    // System-injected vote (PSA/leader/override) carries no viewersVoted list.
    // Must skip it without NPE rather than surfacing UNEXPECTED_ERROR.
    Preference p = new Preference();
    p.setCheckIfVoted(true);
    Show show = showWith(p);
    show.getVotes().add(Vote.builder().votes(2000).build()); // viewersVoted == null
    assertFalse(new AlreadyVotedRule().evaluate(ctx(show, "1.2.3.4")).denied());
  }

  @Test
  void alreadyVoted_deniesWhenIpVotedAlongsideASystemVote() {
    // A null-viewersVoted system vote coexists with a real human vote from this
    // IP: the null one is skipped, the real one still triggers the deny.
    Preference p = new Preference();
    p.setCheckIfVoted(true);
    Show show = showWith(p);
    show.getVotes().add(Vote.builder().votes(2000).build()); // viewersVoted == null
    show.getVotes().add(Vote.builder().viewersVoted(new ArrayList<>(List.of("1.2.3.4"))).build());
    Decision d = new AlreadyVotedRule().evaluate(ctx(show, "1.2.3.4"));
    assertTrue(d.denied());
    assertEquals(StatusResponse.ALREADY_VOTED.name(), d.reason());
  }

  // --- AlreadyRequestedRule ------------------------------------------------

  @Test
  void alreadyRequested_skipsWhenCheckDisabled() {
    Preference p = new Preference();
    p.setCheckIfRequested(false);
    Show show = showWith(p);
    show.getRequests().add(Request.builder().viewerRequested("1.2.3.4").build());
    assertEquals(Decision.Outcome.SKIP, new AlreadyRequestedRule().evaluate(ctx(show, "1.2.3.4")).outcome());
  }

  @Test
  void alreadyRequested_deniesWhenIpAlreadyRequested() {
    Preference p = new Preference();
    p.setCheckIfRequested(true);
    Show show = showWith(p);
    show.getRequests().add(Request.builder().viewerRequested("1.2.3.4").build());
    Decision d = new AlreadyRequestedRule().evaluate(ctx(show, "1.2.3.4"));
    assertTrue(d.denied());
    assertEquals(StatusResponse.ALREADY_REQUESTED.name(), d.reason());
  }

  // --- QueueFullRule (skip cases; full-queue behavior covered by integration) -

  @Test
  void queueFull_skipsWhenDepthNull() {
    Preference p = new Preference();
    p.setJukeboxDepth(null);
    assertEquals(Decision.Outcome.SKIP, new QueueFullRule().evaluate(ctx(showWith(p), "1.2.3.4")).outcome());
  }

  @Test
  void queueFull_skipsWhenDepthZero() {
    Preference p = new Preference();
    p.setJukeboxDepth(0);
    assertEquals(Decision.Outcome.SKIP, new QueueFullRule().evaluate(ctx(showWith(p), "1.2.3.4")).outcome());
  }

  // --- DailyVoteLimitRule --------------------------------------------------

  @Test
  void dailyVoteLimit_skipsWhenNoLimitConfigured() {
    Preference p = new Preference();
    p.setDailyVoteLimit(null);
    assertEquals(Decision.Outcome.SKIP, new DailyVoteLimitRule().evaluate(ctxVotes(showWith(p), "1.2.3.4", 7L)).outcome());
  }

  @Test
  void dailyVoteLimit_skipsWhenLimitZero() {
    Preference p = new Preference();
    p.setDailyVoteLimit(0);
    assertEquals(Decision.Outcome.SKIP, new DailyVoteLimitRule().evaluate(ctxVotes(showWith(p), "1.2.3.4", 7L)).outcome());
  }

  @Test
  void dailyVoteLimit_skipsWhenCountNotSupplied() {
    Preference p = new Preference();
    p.setDailyVoteLimit(5);
    assertEquals(Decision.Outcome.SKIP, new DailyVoteLimitRule().evaluate(ctxVotes(showWith(p), "1.2.3.4", null)).outcome());
  }

  @Test
  void dailyVoteLimit_allowsWhenUnderLimit() {
    Preference p = new Preference();
    p.setDailyVoteLimit(5);
    assertFalse(new DailyVoteLimitRule().evaluate(ctxVotes(showWith(p), "1.2.3.4", 4L)).denied());
  }

  @Test
  void dailyVoteLimit_deniesWhenAtOrOverLimit() {
    Preference p = new Preference();
    p.setDailyVoteLimit(5);
    Decision d = new DailyVoteLimitRule().evaluate(ctxVotes(showWith(p), "1.2.3.4", 5L));
    assertTrue(d.denied());
    assertEquals(StatusResponse.DAILY_VOTE_LIMIT_REACHED.name(), d.reason());
  }

  @Test
  void dailyVoteLimit_skipsWhenIpIsVotingExempt() {
    Preference p = new Preference();
    p.setDailyVoteLimit(5);
    p.setVotingExemptIps(new HashSet<>(List.of("1.2.3.4")));
    assertEquals(Decision.Outcome.SKIP,
        new DailyVoteLimitRule().evaluate(ctxVotes(showWith(p), "1.2.3.4", 10L)).outcome());
  }

  // --- GeofenceRule --------------------------------------------------------

  @Test
  void geofence_skipsWhenNotGeo() {
    Preference p = new Preference();
    p.setLocationCheckMethod(LocationCheckMethod.NONE);
    assertEquals(Decision.Outcome.SKIP,
        new GeofenceRule().evaluate(ctx(showWith(p), "1.2.3.4", 40.7128f, -74.0060f)).outcome());
  }

  @Test
  void geofence_deniesWhenCoordinatesMissing() {
    Decision d = new GeofenceRule().evaluate(ctx(showWith(geoPrefs()), "1.2.3.4", null, null));
    assertTrue(d.denied());
    assertEquals(StatusResponse.INVALID_LOCATION.name(), d.reason());
  }

  @Test
  void geofence_allowsWithinRadius() {
    assertFalse(new GeofenceRule().evaluate(ctx(showWith(geoPrefs()), "1.2.3.4", 40.7128f, -74.0060f)).denied());
  }

  @Test
  void geofence_deniesOutsideRadius() {
    Decision d = new GeofenceRule().evaluate(ctx(showWith(geoPrefs()), "1.2.3.4", 51.5074f, -0.1278f));
    assertTrue(d.denied());
    assertEquals(StatusResponse.INVALID_LOCATION.name(), d.reason());
  }

  @Test
  void geofence_allowsWithinAnAdditionalLocation() {
    Preference p = geoPrefs(); // primary near NYC, radius 0.1 mi
    p.setAdditionalGpsLocations(List.of(GpsLocation.builder().latitude(51.5074f).longitude(-0.1278f).build())); // London
    // Viewer in London: far from the primary NYC location, but within an additional one.
    assertFalse(new GeofenceRule().evaluate(ctx(showWith(p), "1.2.3.4", 51.5074f, -0.1278f)).denied());
  }

  @Test
  void geofence_deniesWhenOutsideAllLocations() {
    Preference p = geoPrefs();
    p.setAdditionalGpsLocations(List.of(GpsLocation.builder().latitude(51.5074f).longitude(-0.1278f).build()));
    // Viewer in Tokyo: far from both the primary and the additional location.
    Decision d = new GeofenceRule().evaluate(ctx(showWith(p), "1.2.3.4", 35.6762f, 139.6503f));
    assertTrue(d.denied());
    assertEquals(StatusResponse.INVALID_LOCATION.name(), d.reason());
  }

  private static Preference geoPrefs() {
    Preference p = new Preference();
    p.setLocationCheckMethod(LocationCheckMethod.GEO);
    p.setShowLatitude(40.7128f);
    p.setShowLongitude(-74.0060f);
    p.setAllowedRadius(0.1f);
    return p;
  }
}
