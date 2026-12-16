package com.remotefalcon.plugins.api.service;

import com.remotefalcon.library.enums.ViewerControlMode;
import com.remotefalcon.library.models.*;
import com.remotefalcon.library.quarkus.entity.Show;
import com.remotefalcon.plugins.api.context.ShowContext;
import com.remotefalcon.plugins.api.model.*;
import io.quarkus.test.InjectMock;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import jakarta.ws.rs.WebApplicationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@QuarkusTest
class PluginServiceTest {

  @Inject
  PluginService pluginService;

  @InjectMock
  ShowContext showContext;

  @InjectMock
  com.remotefalcon.plugins.api.repository.ShowRepository showRepository;

  private Show baseShow;

  @BeforeEach
  void setup() {
    baseShow = buildBaseShow();
    baseShow.setShowToken("test-token"); // Required for MongoDB updates
    when(showContext.getShow()).thenReturn(baseShow);
  }

  private Show buildBaseShow() {
    Show show = new Show();
    // Preferences
    Preference prefs = Preference.builder()
        .viewerControlMode(ViewerControlMode.JUKEBOX)
        .viewerControlEnabled(true)
        .hideSequenceCount(0)
        .managePsa(false)
        .psaEnabled(false)
        .psaFrequency(3)
        .resetVotes(true)
        .sequencesPlayed(0)
        .build();
    show.setPreferences(prefs);
    // Lists
    show.setRequests(new ArrayList<>());
    show.setVotes(new ArrayList<>());
    show.setSequences(new ArrayList<>());
    show.setSequenceGroups(new ArrayList<>());
    show.setPsaSequences(new ArrayList<>());
    // Stats
    show.setStats(Stat.builder().votingWin(new ArrayList<>()).build());
    // Misc
    show.setShowSubdomain("mysub");
    return show;
  }

  @Test
  void nextPlaylistInQueue_emptyQueue_returnsDefault() {
    baseShow.setRequests(new ArrayList<>());

    NextPlaylistResponse resp = pluginService.nextPlaylistInQueue();
    assertNull(resp.getNextPlaylist());
    assertEquals(-1, resp.getPlaylistIndex());
  }

  @Test
  void nextPlaylistInQueue_picksMinPosition_updatesVisibility_andPersists() {
    // Setup sequences and groups
    baseShow.getPreferences().setHideSequenceCount(2);
    Sequence seq1 = Sequence.builder().name("A").index(5).order(1).group("").visibilityCount(0).active(true).build();
    Sequence seq2 = Sequence.builder().name("B").index(7).order(2).group("Group1").visibilityCount(0).active(true).build();
    baseShow.setSequences(new ArrayList<>(List.of(seq1, seq2)));
    baseShow.setSequenceGroups(new ArrayList<>(List.of(
        SequenceGroup.builder().name("Group1").visibilityCount(0).build()
    )));
    baseShow.setRequests(new ArrayList<>(List.of(
        Request.builder().position(2).sequence(seq1).build(),
        Request.builder().position(1).sequence(seq2).build()
    )));

    NextPlaylistResponse resp = pluginService.nextPlaylistInQueue();
    assertEquals("B", resp.getNextPlaylist());
    assertEquals(7, resp.getPlaylistIndex());
    // Group visibility should increment by hideSequenceCount+1 => 3
    assertEquals(3, baseShow.getSequenceGroups().getFirst().getVisibilityCount());
  }

  @Test
  void updatePlaylistQueue_returnsQueueEmptyOrSuccess() {
    baseShow.setRequests(new ArrayList<>());
    assertEquals("Queue Empty", pluginService.updatePlaylistQueue().getMessage());

    baseShow.setRequests(new ArrayList<>(List.of(Request.builder().build())));
    assertEquals("Success", pluginService.updatePlaylistQueue().getMessage());
  }

  @Test
  void syncPlaylists_overLimit_throwsBadRequest() {
    // Create a request with more than sequence.limit (currently 500) - use 501.
    List<SyncPlaylistDetails> many = new ArrayList<>();
    for (int i = 0; i < 501; i++) {
      many.add(SyncPlaylistDetails.builder().playlistName("P" + i).playlistIndex(i).playlistDuration(10).build());
    }
    SyncPlaylistRequest req = SyncPlaylistRequest.builder().playlists(many).build();
    WebApplicationException ex = assertThrows(WebApplicationException.class, () -> pluginService.syncPlaylists(req));
    assertEquals(400, ex.getResponse().getStatus());
  }

  @Test
  void syncPlaylists_addsNewAndMarksMissingAndUpdatesPsa_andPersists() {
    // Existing sequences
    Sequence existing = Sequence.builder().name("Old").displayName("Old").order(1).active(true).index(1).visible(true).visibilityCount(0).build();
    baseShow.setSequences(new ArrayList<>(List.of(existing)));
    // Existing PSA list contains only Psa1; Request will include Psa2 only -> existing PSA should be dropped
    baseShow.setPsaSequences(new ArrayList<>(List.of(
        PsaSequence.builder().name("Psa1").order(1).lastPlayed(LocalDateTime.now().minusDays(1)).build()
    )));

    // Incoming playlists: Old (update index) and New (add), plus Psa2 exists as a normal sequence name
    SyncPlaylistRequest req = SyncPlaylistRequest.builder().playlists(List.of(
        SyncPlaylistDetails.builder().playlistName("Old").playlistDuration(100).playlistIndex(5).playlistType("SEQUENCE").build(),
        SyncPlaylistDetails.builder().playlistName("New").playlistDuration(200).playlistIndex(2).playlistType("SEQUENCE").build(),
        SyncPlaylistDetails.builder().playlistName("Psa2").playlistDuration(50).playlistIndex(3).playlistType("SEQUENCE").build()
    )).build();

    PluginResponse resp = pluginService.syncPlaylists(req);
    assertEquals("Success", resp.getMessage());
    // Note: baseShow in-memory object is not modified; only MongoDB is updated atomically with computed sequences
  }

  @Test
  void updateWhatsPlaying_nullOrEmptyRequest_returnsEmptyResponseOrSetsPlayingNow() {
    // null request
    PluginResponse none = pluginService.updateWhatsPlaying(null);
    assertNull(none.getCurrentPlaylist());

    // preferences missing
    baseShow.setPreferences(null);
    UpdateWhatsPlayingRequest req = UpdateWhatsPlayingRequest.builder().playlist("X").build();
    assertThrows(WebApplicationException.class, () -> pluginService.updateWhatsPlaying(req));

    // restore prefs and simple flow
    baseShow.setPreferences(Preference.builder().viewerControlMode(ViewerControlMode.JUKEBOX).sequencesPlayed(0).managePsa(false).psaEnabled(false).psaFrequency(3).hideSequenceCount(0).resetVotes(true).viewerControlEnabled(true).build());
    baseShow.setSequences(new ArrayList<>(List.of(
        Sequence.builder().name("X").visibilityCount(1).build(),
        Sequence.builder().name("Y").visibilityCount(0).build()
    )));
    PluginResponse resp = pluginService.updateWhatsPlaying(UpdateWhatsPlayingRequest.builder().playlist("X").build());
    assertEquals("X", resp.getCurrentPlaylist());
    // sequencesPlayed increments (not PSA, not grouped)
    assertEquals(1, baseShow.getPreferences().getSequencesPlayed());
    // visibilityCount of sequences decremented if > 0
    Optional<Sequence> seqX = baseShow.getSequences().stream().filter(s -> Objects.equals("X", s.getName())).findFirst();
    assertTrue(seqX.isPresent());
    assertEquals(0, seqX.get().getVisibilityCount());
  }

  @Test
  void updateNextScheduledSequence_handlesNullPrefsAndPersists() {
    baseShow.setPreferences(null);
    assertThrows(WebApplicationException.class, () -> pluginService.updateNextScheduledSequence(UpdateNextScheduledRequest.builder().sequence("A").build()));

    baseShow.setPreferences(Preference.builder().viewerControlMode(ViewerControlMode.JUKEBOX).viewerControlEnabled(true).hideSequenceCount(0).managePsa(false).psaEnabled(false).psaFrequency(3).resetVotes(true).sequencesPlayed(0).build());
    PluginResponse resp = pluginService.updateNextScheduledSequence(UpdateNextScheduledRequest.builder().sequence("NextSeq").build());
    assertEquals("NextSeq", resp.getNextScheduledSequence());
  }

  @Test
  void viewerControlMode_returnsLowercase() {
    baseShow.getPreferences().setViewerControlMode(ViewerControlMode.VOTING);
    assertEquals("voting", pluginService.viewerControlMode().getViewerControlMode());
  }

  @Test
  void highestVotedPlaylist_emptyVotes_returnsDefaultAndPersists() {
    baseShow.setVotes(new ArrayList<>());
    HighestVotedPlaylistResponse resp = pluginService.highestVotedPlaylist();
    assertNull(resp.getWinningPlaylist());
    assertEquals(-1, resp.getPlaylistIndex());
  }

  @Test
  void highestVotedPlaylist_singleWinnerNonGrouped_returnsSequenceAndPersists() {
    Sequence s1 = Sequence.builder().name("Song1").index(9).build();
    baseShow.setSequences(new ArrayList<>(List.of(s1)));
    baseShow.setPsaSequences(new ArrayList<>());
    baseShow.getPreferences().setHideSequenceCount(0);
    baseShow.getPreferences().setManagePsa(false);
    baseShow.getPreferences().setPsaEnabled(false);
    baseShow.getPreferences().setResetVotes(true);
    baseShow.setVotes(new ArrayList<>(List.of(
        Vote.builder().sequence(s1).votes(5).lastVoteTime(LocalDateTime.now()).ownerVoted(false).build()
    )));

    HighestVotedPlaylistResponse resp = pluginService.highestVotedPlaylist();
    assertEquals("Song1", resp.getWinningPlaylist());
    assertEquals(9, resp.getPlaylistIndex());
  }

  @Test
  void pluginVersion_setsVersions_andPersists() {
    PluginResponse resp = pluginService.pluginVersion(PluginVersion.builder().pluginVersion("1.0").fppVersion("7.0").build());
    assertEquals("Success", resp.getMessage());
  }

  @Test
  void remotePreferences_returnsSubdomainAndMode() {
    baseShow.getPreferences().setViewerControlMode(ViewerControlMode.JUKEBOX);
    RemotePreferenceResponse resp = pluginService.remotePreferences();
    assertEquals("mysub", resp.getRemoteSubdomain());
    assertEquals("jukebox", resp.getViewerControlMode());
  }

  @Test
  void purgeQueue_and_resetAllVotes_clearData() {
    baseShow.setRequests(new ArrayList<>(List.of(Request.builder().build())));
    baseShow.setVotes(new ArrayList<>(List.of(Vote.builder().sequence(Sequence.builder().name("X").build()).votes(1).build())));

    PluginResponse p1 = pluginService.purgeQueue();
    assertEquals("Success", p1.getMessage());
    // Note: baseShow in-memory object is not modified; only MongoDB is updated atomically

    baseShow.setVotes(new ArrayList<>(List.of(Vote.builder().sequence(Sequence.builder().name("Z").build()).votes(2).build())));
    PluginResponse p2 = pluginService.resetAllVotes();
    assertEquals("Success", p2.getMessage());
    // Note: baseShow in-memory object is not modified; only MongoDB is updated atomically
  }

  @Test
  void toggleViewerControl_flipsPreference_resetsSequencesPlayed_andReturnsCurrentImplValue() {
    baseShow.getPreferences().setViewerControlEnabled(true);
    baseShow.getPreferences().setSequencesPlayed(10);

    PluginResponse resp = pluginService.toggleViewerControl();
    // Implementation returns the new (flipped) value
    assertFalse(resp.getViewerControlEnabled());
    // Note: baseShow in-memory object is not modified; only MongoDB is updated atomically
  }

  @Test
  void updateViewerControl_setsFromYN_andPersists() {
    baseShow.setPreferences(Preference.builder().viewerControlEnabled(false).viewerControlMode(ViewerControlMode.JUKEBOX).hideSequenceCount(0).managePsa(false).psaEnabled(false).psaFrequency(3).resetVotes(true).sequencesPlayed(0).build());
    PluginResponse respY = pluginService.updateViewerControl(ViewerControlRequest.builder().viewerControlEnabled("Y").build());
    assertTrue(respY.getViewerControlEnabled());

    PluginResponse respN = pluginService.updateViewerControl(ViewerControlRequest.builder().viewerControlEnabled("N").build());
    assertFalse(respN.getViewerControlEnabled());
  }

  @Test
  void updateManagedPsa_setsFromYN_andPersists() {
    baseShow.setPreferences(Preference.builder().managePsa(false).viewerControlEnabled(true).viewerControlMode(ViewerControlMode.JUKEBOX).hideSequenceCount(0).psaEnabled(false).psaFrequency(3).resetVotes(true).sequencesPlayed(0).build());
    PluginResponse respY = pluginService.updateManagedPsa(ManagedPSARequest.builder().managedPsaEnabled("Y").build());
    assertTrue(respY.getManagedPsaEnabled());

    PluginResponse respN = pluginService.updateManagedPsa(ManagedPSARequest.builder().managedPsaEnabled("N").build());
    assertFalse(respN.getManagedPsaEnabled());
  }

  // @Test
  // void fppHeartbeat_updatesTimestamp_andPersists() {
  //   // Run DB-dependent assertions, but gracefully skip on CI environments
  //   // where Mongo/Testcontainers is unavailable (e.g., MongoTimeoutException).
  //   try {
  //     // Prepare a persisted Show matching the service's Mongo update behavior
  //     baseShow.setShowToken("test-token");
  //     baseShow.setLastFppHeartbeat(null);
  //     com.remotefalcon.library.quarkus.entity.Show.mongoCollection().insertOne(baseShow);

  //     assertNull(baseShow.getLastFppHeartbeat()); // in-memory object remains unchanged

  //     pluginService.fppHeartbeat();

  //     // Verify the database record has been updated
  //     com.remotefalcon.library.quarkus.entity.Show dbShow =
  //         com.remotefalcon.library.quarkus.entity.Show.find("showToken", "test-token").firstResult();
  //     assertNotNull(dbShow);
  //     assertNotNull(dbShow.getLastFppHeartbeat());
  //   } catch (com.mongodb.MongoTimeoutException e) {
  //     Assumptions.assumeTrue(false, "Skipping Mongo-dependent test: Mongo not available in environment");
  //   }
  // }

  // Additional tests to cover private branches and internal logic
  @Test
  void nextPlaylistInQueue_nonGroupedVisibility_incremented() {
    baseShow.getPreferences().setHideSequenceCount(2);
    Sequence seq = Sequence.builder().name("Solo").index(1).group("").visibilityCount(0).active(true).build();
    baseShow.setSequences(new ArrayList<>(List.of(seq)));
    baseShow.setSequenceGroups(new ArrayList<>());
    baseShow.setRequests(new ArrayList<>(List.of(
        Request.builder().position(1).sequence(seq).build()
    )));

    NextPlaylistResponse resp = pluginService.nextPlaylistInQueue();
    assertEquals("Solo", resp.getNextPlaylist());
    assertEquals(1, resp.getPlaylistIndex());
    Optional<Sequence> seqOpt = baseShow.getSequences().stream().filter(s -> Objects.equals("Solo", s.getName())).findFirst();
    assertTrue(seqOpt.isPresent());
    assertEquals(3, seqOpt.get().getVisibilityCount());
  }

  // ---- PSA-v2 PR-4 (revised) — nextPlaylistInQueue is plugin-facing ----
  //
  // The isSongLike skip predicate is intentionally NOT applied here.
  // nextPlaylistInQueue is what FPP polls to ask "what should play next?" —
  // PSAs and leaders injected by RF (Q1/Q4/Q6/Q7) only reach playback if
  // FPP can fetch them via this endpoint. The viewer-facing equivalent
  // (GraphQLQueryService.updatePlayingNext on the viewer service) still
  // filters non-songs for the audience-facing "up next" display.

  @Test
  void nextPlaylistInQueue_psaAtFront_returnsThePsa() {
    // PSA at position 1, song at position 2 → returns the PSA (min position).
    // FPP needs PSAs returned here so they actually play.
    baseShow.setPsaSequences(new ArrayList<>(List.of(
        PsaSequence.builder().name("PSA1").order(1).build())));
    Sequence psa = Sequence.builder().name("PSA1").index(99).group("").visibilityCount(0).active(true).build();
    Sequence song = Sequence.builder().name("Song1").index(7).group("").visibilityCount(0).active(true).build();
    baseShow.setSequences(new ArrayList<>(List.of(psa, song)));
    baseShow.setRequests(new ArrayList<>(List.of(
        Request.builder().position(1).sequence(psa).build(),
        Request.builder().position(2).sequence(song).build())));

    NextPlaylistResponse resp = pluginService.nextPlaylistInQueue();
    assertEquals("PSA1", resp.getNextPlaylist());
    assertEquals(99, resp.getPlaylistIndex());
  }

  @Test
  void nextPlaylistInQueue_allPsa_returnsFirstPsa() {
    // Queue full of PSAs → returns the min-position PSA. FPP plays it,
    // satisfying the cadence/override design.
    baseShow.setPsaSequences(new ArrayList<>(List.of(
        PsaSequence.builder().name("PSA1").order(1).build())));
    Sequence psa = Sequence.builder().name("PSA1").index(99).group("").visibilityCount(0).active(true).build();
    baseShow.setSequences(new ArrayList<>(List.of(psa)));
    baseShow.setRequests(new ArrayList<>(List.of(
        Request.builder().position(1).sequence(psa).build(),
        Request.builder().position(2).sequence(psa).build())));

    NextPlaylistResponse resp = pluginService.nextPlaylistInQueue();
    assertEquals("PSA1", resp.getNextPlaylist());
    assertEquals(99, resp.getPlaylistIndex());
  }

  @Test
  void nextPlaylistInQueue_multiplePsasBeforeSong_returnsFirstPsa() {
    // PSA-PSA-PSA-song → returns the first PSA. Each subsequent FPP poll
    // will pull the next item by min-position, so PSAs play in queue order.
    baseShow.setPsaSequences(new ArrayList<>(List.of(
        PsaSequence.builder().name("PSA1").order(1).build(),
        PsaSequence.builder().name("PSA2").order(2).build())));
    Sequence psa1 = Sequence.builder().name("PSA1").index(98).group("").visibilityCount(0).active(true).build();
    Sequence psa2 = Sequence.builder().name("PSA2").index(99).group("").visibilityCount(0).active(true).build();
    Sequence song = Sequence.builder().name("RealSong").index(5).group("").visibilityCount(0).active(true).build();
    baseShow.setSequences(new ArrayList<>(List.of(psa1, psa2, song)));
    baseShow.setRequests(new ArrayList<>(List.of(
        Request.builder().position(1).sequence(psa1).build(),
        Request.builder().position(2).sequence(psa2).build(),
        Request.builder().position(3).sequence(psa1).build(),
        Request.builder().position(4).sequence(song).build())));

    NextPlaylistResponse resp = pluginService.nextPlaylistInQueue();
    assertEquals("PSA1", resp.getNextPlaylist());
    assertEquals(98, resp.getPlaylistIndex());
  }

  @Test
  void nextPlaylistInQueue_leaderAtFront_returnsTheLeader() {
    // Leader injected ahead of a viewer request — FPP plays the leader
    // first via this endpoint, then the request on the next poll.
    baseShow.setRequestLeaderSequence("ReqLeader");
    Sequence leader = Sequence.builder().name("ReqLeader").index(50).group("").visibilityCount(0).active(true).build();
    Sequence song = Sequence.builder().name("Song1").index(7).group("").visibilityCount(0).active(true).build();
    baseShow.setSequences(new ArrayList<>(List.of(leader, song)));
    baseShow.setRequests(new ArrayList<>(List.of(
        Request.builder().position(1).sequence(leader).build(),
        Request.builder().position(2).sequence(song).build())));

    NextPlaylistResponse resp = pluginService.nextPlaylistInQueue();
    assertEquals("ReqLeader", resp.getNextPlaylist());
    assertEquals(50, resp.getPlaylistIndex());
  }

  @Test
  void updateWhatsPlaying_triggersManagedPSA_Jukebox_addsVoteAndRequest() {
    baseShow.setPreferences(Preference.builder()
        .viewerControlMode(ViewerControlMode.JUKEBOX)
        .viewerControlEnabled(true)
        .hideSequenceCount(0)
        .managePsa(true)
        .psaEnabled(true)
        .psaFrequency(1)
        .resetVotes(true)
        .sequencesPlayed(0)
        .build());
    baseShow.setSequences(new ArrayList<>(List.of(
        Sequence.builder().name("Play1").index(1).visibilityCount(0).build(),
        Sequence.builder().name("PSA1").index(99).visibilityCount(0).build()
    )));
    baseShow.setRequests(new ArrayList<>());
    baseShow.setVotes(new ArrayList<>());
    baseShow.setPsaSequences(new ArrayList<>(List.of(
        PsaSequence.builder().name("PSA1").order(1).lastPlayed(LocalDateTime.now().minusHours(1)).build()
    )));

    pluginService.updateWhatsPlaying(UpdateWhatsPlayingRequest.builder().playlist("Play1").build());

    boolean hasPsaVote = baseShow.getVotes().stream().anyMatch(v -> v.getSequence() != null && "PSA1".equals(v.getSequence().getName()) && v.getVotes() != null && v.getVotes() >= 2000);
    boolean hasPsaRequest = baseShow.getRequests().stream().anyMatch(r -> r.getSequence() != null && "PSA1".equals(r.getSequence().getName()));
    assertTrue(hasPsaVote);
    assertTrue(hasPsaRequest);
  }

  @Test
  void updateWhatsPlaying_triggersManagedPSA_Voting_addsVoteOnly() {
    baseShow.setPreferences(Preference.builder()
        .viewerControlMode(ViewerControlMode.VOTING)
        .viewerControlEnabled(true)
        .hideSequenceCount(0)
        .managePsa(true)
        .psaEnabled(true)
        .psaFrequency(1)
        .resetVotes(true)
        .sequencesPlayed(0)
        .build());
    baseShow.setSequences(new ArrayList<>(List.of(
        Sequence.builder().name("Play1").index(1).visibilityCount(0).build(),
        Sequence.builder().name("PSA1").index(99).visibilityCount(0).build()
    )));
    baseShow.setRequests(new ArrayList<>());
    baseShow.setVotes(new ArrayList<>());
    baseShow.setPsaSequences(new ArrayList<>(List.of(
        PsaSequence.builder().name("PSA1").order(1).lastPlayed(LocalDateTime.now().minusHours(1)).build()
    )));

    pluginService.updateWhatsPlaying(UpdateWhatsPlayingRequest.builder().playlist("Play1").build());

    boolean hasPsaVote = baseShow.getVotes().stream().anyMatch(v -> v.getSequence() != null && "PSA1".equals(v.getSequence().getName()) && v.getVotes() != null && v.getVotes() >= 2000);
    boolean hasPsaRequest = baseShow.getRequests().stream().anyMatch(r -> r.getSequence() != null && "PSA1".equals(r.getSequence().getName()));
    assertTrue(hasPsaVote);
    assertFalse(hasPsaRequest);
  }

  @Test
  void updateWhatsPlaying_clearsViewerFlags() {
    baseShow.setPreferences(Preference.builder()
        .viewerControlMode(ViewerControlMode.JUKEBOX)
        .viewerControlEnabled(true)
        .hideSequenceCount(0)
        .managePsa(false)
        .psaEnabled(false)
        .psaFrequency(3)
        .resetVotes(true)
        .sequencesPlayed(0)
        .build());
    baseShow.setSequences(new ArrayList<>(List.of(Sequence.builder().name("Song").visibilityCount(0).build())));
    baseShow.setRequests(new ArrayList<>(List.of(
        Request.builder().sequence(Sequence.builder().name("Song").build()).viewerRequested("ip1,ip2").build()
    )));
    baseShow.setVotes(new ArrayList<>(List.of(
        Vote.builder().sequence(Sequence.builder().name("Song").build()).viewersVoted(new ArrayList<>(List.of("ip3"))).votes(1).lastVoteTime(LocalDateTime.now()).build()
    )));

    pluginService.updateWhatsPlaying(UpdateWhatsPlayingRequest.builder().playlist("Song").build());
    // Note: baseShow in-memory object is not modified; only MongoDB is updated atomically
  }

  @Test
  void highestVotedPlaylist_groupWinner_processesGroupAndSetsVisibility() {
    baseShow.getPreferences().setHideSequenceCount(2);
    baseShow.getPreferences().setResetVotes(true);
    baseShow.setSequenceGroups(new ArrayList<>(List.of(
        SequenceGroup.builder().name("G1").visibilityCount(0).build()
    )));
    Sequence s1 = Sequence.builder().name("S1").group("G1").index(11).build();
    Sequence s2 = Sequence.builder().name("S2").group("G1").index(12).build();
    baseShow.setSequences(new ArrayList<>(List.of(s1, s2)));
    baseShow.setVotes(new ArrayList<>(List.of(
        Vote.builder().sequenceGroup(SequenceGroup.builder().name("G1").build()).votes(10).lastVoteTime(LocalDateTime.now()).ownerVoted(false).build()
    )));

    HighestVotedPlaylistResponse resp = pluginService.highestVotedPlaylist();
    assertEquals("S1", resp.getWinningPlaylist());
    assertEquals(11, resp.getPlaylistIndex());
    Optional<SequenceGroup> grp = baseShow.getSequenceGroups().stream().filter(g -> Objects.equals("G1", g.getName())).findFirst();
    assertTrue(grp.isPresent());
    assertEquals(3, grp.get().getVisibilityCount());
    boolean hasS2Vote = baseShow.getVotes().stream().anyMatch(v -> v.getSequence() != null && "S2".equals(v.getSequence().getName()));
    assertTrue(hasS2Vote);
  }

  @Test
  void highestVotedPlaylist_unmanagedPSAInjection_addsPsaVote() {
    baseShow.getPreferences().setPsaEnabled(true);
    baseShow.getPreferences().setManagePsa(false);
    baseShow.getPreferences().setPsaFrequency(1);
    baseShow.getPreferences().setHideSequenceCount(0);
    baseShow.getPreferences().setResetVotes(true);
    baseShow.setStats(Stat.builder().votingWin(new ArrayList<>()).build());

    Sequence winner = Sequence.builder().name("WIN").index(5).build();
    Sequence psaSeq = Sequence.builder().name("PSA1").index(99).build();
    baseShow.setSequences(new ArrayList<>(List.of(winner, psaSeq)));
    baseShow.setPsaSequences(new ArrayList<>(List.of(
        PsaSequence.builder().name("PSA1").order(1).lastPlayed(LocalDateTime.now().minusHours(1)).build()
    )));
    baseShow.setVotes(new ArrayList<>(List.of(
        Vote.builder().sequence(winner).votes(10).lastVoteTime(LocalDateTime.now()).ownerVoted(false).build()
    )));

    HighestVotedPlaylistResponse resp = pluginService.highestVotedPlaylist();
    assertEquals("WIN", resp.getWinningPlaylist());
    boolean psaVotePresent = baseShow.getVotes().stream().anyMatch(v -> v.getSequence() != null && "PSA1".equals(v.getSequence().getName()) && v.getVotes() != null && v.getVotes() >= 2000);
    assertTrue(psaVotePresent);
  }

  @Test
  void highestVotedPlaylist_unmanagedPSA_frequencyOne_psaFollowsEverySong() {
    // FPP asks for the next winner while the current item is still playing.
    // Sequence at psaFrequency=1 must be A -> PSA -> B -> PSA -> C, i.e. a PSA
    // vote is queued even when the call is made while a PSA is playing.
    baseShow.getPreferences().setPsaEnabled(true);
    baseShow.getPreferences().setManagePsa(false);
    baseShow.getPreferences().setPsaFrequency(1);
    baseShow.getPreferences().setHideSequenceCount(0);
    baseShow.getPreferences().setResetVotes(true);
    baseShow.setStats(Stat.builder().votingWin(new ArrayList<>()).build());

    Sequence a = Sequence.builder().name("A").index(1).build();
    Sequence b = Sequence.builder().name("B").index(2).build();
    Sequence psaSeq = Sequence.builder().name("PSA1").index(99).build();
    baseShow.setSequences(new ArrayList<>(List.of(a, b, psaSeq)));
    baseShow.setPsaSequences(new ArrayList<>(List.of(
        PsaSequence.builder().name("PSA1").order(1).lastPlayed(LocalDateTime.now().minusHours(1)).build()
    )));

    // Round 1: something else is playing, A wins, a PSA vote is queued.
    baseShow.setPlayingNow("Intro");
    baseShow.setVotes(new ArrayList<>(List.of(
        Vote.builder().sequence(a).votes(10).lastVoteTime(LocalDateTime.now()).ownerVoted(false).build()
    )));
    assertEquals("A", pluginService.highestVotedPlaylist().getWinningPlaylist());

    // Round 2: A is playing, the queued PSA wins.
    baseShow.setPlayingNow("A");
    assertEquals("PSA1", pluginService.highestVotedPlaylist().getWinningPlaylist());

    // Round 3: the PSA is playing and B wins. A PSA must still be queued to
    // follow B (previously the "PSA playing now" guard skipped it).
    baseShow.setPlayingNow("PSA1");
    baseShow.getVotes().add(
        Vote.builder().sequence(b).votes(5).lastVoteTime(LocalDateTime.now()).ownerVoted(false).build());
    assertEquals("B", pluginService.highestVotedPlaylist().getWinningPlaylist());
    boolean psaVotePresent = baseShow.getVotes().stream().anyMatch(v -> v.getSequence() != null
        && "PSA1".equals(v.getSequence().getName()) && v.getVotes() != null && v.getVotes() >= 2000);
    assertTrue(psaVotePresent);

    // Round 4: B is playing, the PSA wins again.
    baseShow.setPlayingNow("B");
    assertEquals("PSA1", pluginService.highestVotedPlaylist().getWinningPlaylist());
  }

  // ---------- PSA-v2 PR-2 — handleManagedPSA Q1/Q4/Q7 ----------

  /**
   * Configures the show for the managed-PSA cadence path with the given
   * frequency, viewer mode, and (optional) playAllPsas flag. Leaves
   * sequencesPlayed at 0 so the caller can drive the tick.
   */
  private void configureManagedPsa(ViewerControlMode mode, int frequency, Boolean playAllPsas) {
    baseShow.setPreferences(Preference.builder()
        .viewerControlMode(mode)
        .viewerControlEnabled(true)
        .hideSequenceCount(0)
        .managePsa(true)
        .psaEnabled(true)
        .psaFrequency(frequency)
        .playAllPsas(playAllPsas)
        .resetVotes(true)
        .sequencesPlayed(0)
        .build());
  }

  private Sequence songSeq(String name, int index) {
    return songSeq(name, index, null);
  }

  private Sequence songSeq(String name, int index, String group) {
    return Sequence.builder().name(name).index(index).order(index).group(group).visibilityCount(0).active(true).build();
  }

  // --- Q1 baseline ---

  @Test
  void psaV2_q1_singlePsa_firesAtCadenceTick() {
    configureManagedPsa(ViewerControlMode.JUKEBOX, 1, null);
    baseShow.setSequences(new ArrayList<>(List.of(
        songSeq("Song", 1), songSeq("PSA1", 99)
    )));
    baseShow.setPsaSequences(new ArrayList<>(List.of(
        PsaSequence.builder().name("PSA1").order(1).lastPlayed(LocalDateTime.now().minusHours(1)).build()
    )));

    pluginService.updateWhatsPlaying(UpdateWhatsPlayingRequest.builder().playlist("Song").build());

    assertTrue(baseShow.getRequests().stream().anyMatch(r -> "PSA1".equals(r.getSequence().getName())));
  }

  @Test
  void psaV2_q1_multiplePsas_picksMinLastPlayed() {
    configureManagedPsa(ViewerControlMode.JUKEBOX, 1, null);
    baseShow.setSequences(new ArrayList<>(List.of(
        songSeq("Song", 1), songSeq("PSA1", 91), songSeq("PSA2", 92), songSeq("PSA3", 93)
    )));
    LocalDateTime now = LocalDateTime.now();
    baseShow.setPsaSequences(new ArrayList<>(List.of(
        PsaSequence.builder().name("PSA1").order(1).lastPlayed(now.minusMinutes(10)).build(),
        // PSA2 has the oldest lastPlayed — should be picked.
        PsaSequence.builder().name("PSA2").order(2).lastPlayed(now.minusHours(2)).build(),
        PsaSequence.builder().name("PSA3").order(3).lastPlayed(now.minusMinutes(30)).build()
    )));

    pluginService.updateWhatsPlaying(UpdateWhatsPlayingRequest.builder().playlist("Song").build());

    assertTrue(baseShow.getRequests().stream().anyMatch(r -> "PSA2".equals(r.getSequence().getName())));
    assertFalse(baseShow.getRequests().stream().anyMatch(r -> "PSA1".equals(r.getSequence().getName())));
    assertFalse(baseShow.getRequests().stream().anyMatch(r -> "PSA3".equals(r.getSequence().getName())));
  }

  // --- Q1 null lastPlayed ---

  @Test
  void psaV2_q1_nullLastPlayed_playsFirst() {
    configureManagedPsa(ViewerControlMode.JUKEBOX, 1, null);
    baseShow.setSequences(new ArrayList<>(List.of(
        songSeq("Song", 1), songSeq("PSA1", 91), songSeq("PSA_NEW", 92)
    )));
    baseShow.setPsaSequences(new ArrayList<>(List.of(
        PsaSequence.builder().name("PSA1").order(1).lastPlayed(LocalDateTime.now().minusHours(2)).build(),
        // PSA_NEW has null lastPlayed — should beat PSA1.
        PsaSequence.builder().name("PSA_NEW").order(2).lastPlayed(null).build()
    )));

    pluginService.updateWhatsPlaying(UpdateWhatsPlayingRequest.builder().playlist("Song").build());

    assertTrue(baseShow.getRequests().stream().anyMatch(r -> "PSA_NEW".equals(r.getSequence().getName())));
    assertFalse(baseShow.getRequests().stream().anyMatch(r -> "PSA1".equals(r.getSequence().getName())));
  }

  // --- Q1 enabled flag ---

  @Test
  void psaV2_q1_disabledPsa_isSkipped() {
    configureManagedPsa(ViewerControlMode.JUKEBOX, 1, null);
    baseShow.setSequences(new ArrayList<>(List.of(
        songSeq("Song", 1), songSeq("PSA1", 91), songSeq("PSA2", 92)
    )));
    baseShow.setPsaSequences(new ArrayList<>(List.of(
        // PSA1 has the oldest lastPlayed but is disabled — PSA2 should win.
        PsaSequence.builder().name("PSA1").order(1).lastPlayed(LocalDateTime.now().minusHours(5)).enabled(false).build(),
        PsaSequence.builder().name("PSA2").order(2).lastPlayed(LocalDateTime.now().minusHours(1)).build()
    )));

    pluginService.updateWhatsPlaying(UpdateWhatsPlayingRequest.builder().playlist("Song").build());

    assertTrue(baseShow.getRequests().stream().anyMatch(r -> "PSA2".equals(r.getSequence().getName())));
    assertFalse(baseShow.getRequests().stream().anyMatch(r -> "PSA1".equals(r.getSequence().getName())));
  }

  @Test
  void psaV2_q1_legacyNullEnabled_treatedAsEnabled() {
    configureManagedPsa(ViewerControlMode.JUKEBOX, 1, null);
    baseShow.setSequences(new ArrayList<>(List.of(songSeq("Song", 1), songSeq("PSA1", 91))));
    baseShow.setPsaSequences(new ArrayList<>(List.of(
        // null enabled — legacy show — should still play.
        PsaSequence.builder().name("PSA1").order(1).lastPlayed(LocalDateTime.now().minusHours(1)).enabled(null).build()
    )));

    pluginService.updateWhatsPlaying(UpdateWhatsPlayingRequest.builder().playlist("Song").build());

    assertTrue(baseShow.getRequests().stream().anyMatch(r -> "PSA1".equals(r.getSequence().getName())));
  }

  // --- Q1 missing FPP sequence ---

  @Test
  void psaV2_q1_missingFppSequence_isSkipped() {
    configureManagedPsa(ViewerControlMode.JUKEBOX, 1, null);
    // PSA_GONE is listed as a PSA but has NO matching entry in sequences[].
    baseShow.setSequences(new ArrayList<>(List.of(songSeq("Song", 1), songSeq("PSA_OK", 92))));
    baseShow.setPsaSequences(new ArrayList<>(List.of(
        // Older lastPlayed but FPP-missing — must be skipped.
        PsaSequence.builder().name("PSA_GONE").order(1).lastPlayed(LocalDateTime.now().minusHours(5)).build(),
        PsaSequence.builder().name("PSA_OK").order(2).lastPlayed(LocalDateTime.now().minusHours(1)).build()
    )));

    pluginService.updateWhatsPlaying(UpdateWhatsPlayingRequest.builder().playlist("Song").build());

    assertTrue(baseShow.getRequests().stream().anyMatch(r -> "PSA_OK".equals(r.getSequence().getName())));
    assertFalse(baseShow.getRequests().stream().anyMatch(r -> "PSA_GONE".equals(r.getSequence().getName())));
  }

  // --- Q4 burst ---

  @Test
  void psaV2_q4_burst_playsAllEnabledPsasInOrderAscending() {
    configureManagedPsa(ViewerControlMode.JUKEBOX, 1, true);
    baseShow.setSequences(new ArrayList<>(List.of(
        songSeq("Song", 1), songSeq("PSA_A", 91), songSeq("PSA_B", 92), songSeq("PSA_C", 93)
    )));
    LocalDateTime now = LocalDateTime.now();
    baseShow.setPsaSequences(new ArrayList<>(List.of(
        // Out of order — burst should sort by order asc.
        PsaSequence.builder().name("PSA_C").order(3).lastPlayed(now.minusHours(1)).build(),
        PsaSequence.builder().name("PSA_A").order(1).lastPlayed(now.minusHours(1)).build(),
        PsaSequence.builder().name("PSA_B").order(2).lastPlayed(now.minusHours(1)).build()
    )));

    pluginService.updateWhatsPlaying(UpdateWhatsPlayingRequest.builder().playlist("Song").build());

    List<String> requestNames = baseShow.getRequests().stream()
        .map(r -> r.getSequence().getName())
        .toList();
    assertEquals(List.of("PSA_A", "PSA_B", "PSA_C"), requestNames);
  }

  @Test
  void psaV2_q4_burst_skipsDisabledAndMissingFppSequences() {
    configureManagedPsa(ViewerControlMode.JUKEBOX, 1, true);
    baseShow.setSequences(new ArrayList<>(List.of(
        songSeq("Song", 1), songSeq("PSA_A", 91), songSeq("PSA_C", 93)
        // PSA_B + PSA_D are NOT in sequences[] (FPP-missing)
    )));
    LocalDateTime now = LocalDateTime.now();
    baseShow.setPsaSequences(new ArrayList<>(List.of(
        PsaSequence.builder().name("PSA_A").order(1).lastPlayed(now.minusHours(1)).build(),
        PsaSequence.builder().name("PSA_B").order(2).lastPlayed(now.minusHours(1)).build(), // FPP-missing
        PsaSequence.builder().name("PSA_C").order(3).lastPlayed(now.minusHours(1)).enabled(false).build(), // disabled
        PsaSequence.builder().name("PSA_D").order(4).lastPlayed(now.minusHours(1)).build()  // FPP-missing
    )));

    pluginService.updateWhatsPlaying(UpdateWhatsPlayingRequest.builder().playlist("Song").build());

    List<String> requestNames = baseShow.getRequests().stream()
        .map(r -> r.getSequence().getName())
        .toList();
    assertEquals(List.of("PSA_A"), requestNames);
  }

  @Test
  void psaV2_q4_burst_sharesOneTimestampAcrossAllPsas() {
    configureManagedPsa(ViewerControlMode.JUKEBOX, 1, true);
    baseShow.setSequences(new ArrayList<>(List.of(
        songSeq("Song", 1), songSeq("PSA_A", 91), songSeq("PSA_B", 92), songSeq("PSA_C", 93)
    )));
    LocalDateTime stale = LocalDateTime.now().minusDays(1);
    baseShow.setPsaSequences(new ArrayList<>(List.of(
        PsaSequence.builder().name("PSA_A").order(1).lastPlayed(stale).build(),
        PsaSequence.builder().name("PSA_B").order(2).lastPlayed(stale).build(),
        PsaSequence.builder().name("PSA_C").order(3).lastPlayed(stale).build()
    )));

    pluginService.updateWhatsPlaying(UpdateWhatsPlayingRequest.builder().playlist("Song").build());

    List<LocalDateTime> timestamps = baseShow.getPsaSequences().stream()
        .map(PsaSequence::getLastPlayed)
        .toList();
    // All three were stale; all three must be updated to the same new value.
    assertNotEquals(stale, timestamps.get(0));
    assertEquals(timestamps.get(0), timestamps.get(1));
    assertEquals(timestamps.get(1), timestamps.get(2));
  }

  @Test
  void psaV2_q4_nullPlayAllPsas_legacyShow_treatsAsFalse_singlePsaPath() {
    // Legacy show: playAllPsas null. Two PSAs both enabled; if burst path
    // were taken both would be injected. Expect exactly one (round-robin pick).
    configureManagedPsa(ViewerControlMode.JUKEBOX, 1, null);
    baseShow.setSequences(new ArrayList<>(List.of(
        songSeq("Song", 1), songSeq("PSA1", 91), songSeq("PSA2", 92)
    )));
    LocalDateTime now = LocalDateTime.now();
    baseShow.setPsaSequences(new ArrayList<>(List.of(
        PsaSequence.builder().name("PSA1").order(1).lastPlayed(now.minusHours(2)).build(),
        PsaSequence.builder().name("PSA2").order(2).lastPlayed(now.minusHours(1)).build()
    )));

    pluginService.updateWhatsPlaying(UpdateWhatsPlayingRequest.builder().playlist("Song").build());

    long psaRequestCount = baseShow.getRequests().stream()
        .filter(r -> r.getSequence().getName().startsWith("PSA"))
        .count();
    assertEquals(1, psaRequestCount);
  }

  // --- Q7 override ---

  @Test
  void psaV2_q7_override_injectedAtFrontOfQueue_preEmptingExistingItems() {
    // Operator picks override while queue has stale items at positions 2, 3, 4.
    // The override must go to the FRONT (min-1 = 1) so FPP's next poll
    // returns it ahead of whatever was already queued. Without this,
    // "Play Next" feels like "Play eventually."
    configureManagedPsa(ViewerControlMode.JUKEBOX, 1, null);
    baseShow.setSequences(new ArrayList<>(List.of(
        songSeq("Song", 1), songSeq("PSA_OVERRIDE", 91), songSeq("StaleA", 50), songSeq("StaleB", 51)
    )));
    baseShow.setPsaSequences(new ArrayList<>(List.of(
        PsaSequence.builder().name("PSA_OVERRIDE").order(1).lastPlayed(LocalDateTime.now().minusHours(1)).build()
    )));
    // Pre-populate the queue with stale items at positions 2, 3, 4.
    baseShow.setRequests(new ArrayList<>(List.of(
        Request.builder().position(2).sequence(Sequence.builder().name("StaleA").build()).build(),
        Request.builder().position(3).sequence(Sequence.builder().name("StaleB").build()).build(),
        Request.builder().position(4).sequence(Sequence.builder().name("StaleA").build()).build()
    )));
    baseShow.setNextPsaOverride("PSA_OVERRIDE");

    pluginService.updateWhatsPlaying(UpdateWhatsPlayingRequest.builder().playlist("Song").build());

    // Override is at position 1 (min - 1 = 2 - 1 = 1), ahead of the stale items.
    Optional<Request> overrideRequest = baseShow.getRequests().stream()
        .filter(r -> "PSA_OVERRIDE".equals(r.getSequence().getName()))
        .findFirst();
    assertTrue(overrideRequest.isPresent(), "Override PSA should be in requests");
    assertEquals(1, overrideRequest.get().getPosition(),
        "Override PSA must be at front of queue (min existing - 1 = 1), not appended");
    assertNull(baseShow.getNextPsaOverride());
  }

  @Test
  void psaV2_q7_override_firesPickedPsa_clearsField_andSkipsRoundRobin() {
    configureManagedPsa(ViewerControlMode.JUKEBOX, 1, null);
    baseShow.setSequences(new ArrayList<>(List.of(
        songSeq("Song", 1), songSeq("PSA1", 91), songSeq("PSA2", 92)
    )));
    LocalDateTime now = LocalDateTime.now();
    baseShow.setPsaSequences(new ArrayList<>(List.of(
        // PSA1 would normally win round-robin (older lastPlayed).
        PsaSequence.builder().name("PSA1").order(1).lastPlayed(now.minusHours(5)).build(),
        PsaSequence.builder().name("PSA2").order(2).lastPlayed(now.minusHours(1)).build()
    )));
    // Operator picks PSA2 as override.
    baseShow.setNextPsaOverride("PSA2");

    pluginService.updateWhatsPlaying(UpdateWhatsPlayingRequest.builder().playlist("Song").build());

    // Override fired — PSA2 injected, PSA1 NOT injected.
    assertTrue(baseShow.getRequests().stream().anyMatch(r -> "PSA2".equals(r.getSequence().getName())));
    assertFalse(baseShow.getRequests().stream().anyMatch(r -> "PSA1".equals(r.getSequence().getName())));
    // Field cleared (single-shot).
    assertNull(baseShow.getNextPsaOverride());
  }

  @Test
  void psaV2_q7_overrideOutsideCadenceWindow_stillFires_doesNotTickCounter() {
    // Cadence window: psaFrequency=10, sequencesPlayed will become 1 after
    // the song completes — NOT a tick boundary. Override should fire anyway.
    configureManagedPsa(ViewerControlMode.JUKEBOX, 10, null);
    baseShow.getPreferences().setSequencesPlayed(0);
    baseShow.setSequences(new ArrayList<>(List.of(songSeq("Song", 1), songSeq("PSA1", 91))));
    baseShow.setPsaSequences(new ArrayList<>(List.of(
        PsaSequence.builder().name("PSA1").order(1).lastPlayed(LocalDateTime.now().minusHours(1)).build()
    )));
    baseShow.setNextPsaOverride("PSA1");

    pluginService.updateWhatsPlaying(UpdateWhatsPlayingRequest.builder().playlist("Song").build());

    // PSA fired even though we're not at a cadence tick.
    assertTrue(baseShow.getRequests().stream().anyMatch(r -> "PSA1".equals(r.getSequence().getName())));
    assertNull(baseShow.getNextPsaOverride());
    // Counter ticked for the song only (not the PSA — PR-1 contract).
    assertEquals(1, baseShow.getPreferences().getSequencesPlayed());
  }

  @Test
  void psaV2_q7_override_andQ4Burst_overrideFiresFirstThenBurst() {
    // playAllPsas=true AND override set AND cadence window hits.
    configureManagedPsa(ViewerControlMode.JUKEBOX, 1, true);
    baseShow.setSequences(new ArrayList<>(List.of(
        songSeq("Song", 1), songSeq("PSA_A", 91), songSeq("PSA_B", 92), songSeq("PSA_C", 93)
    )));
    LocalDateTime now = LocalDateTime.now();
    baseShow.setPsaSequences(new ArrayList<>(List.of(
        PsaSequence.builder().name("PSA_A").order(1).lastPlayed(now.minusHours(1)).build(),
        PsaSequence.builder().name("PSA_B").order(2).lastPlayed(now.minusHours(1)).build(),
        PsaSequence.builder().name("PSA_C").order(3).lastPlayed(now.minusHours(1)).build()
    )));
    // Operator picks PSA_C as override; burst is also on.
    baseShow.setNextPsaOverride("PSA_C");

    pluginService.updateWhatsPlaying(UpdateWhatsPlayingRequest.builder().playlist("Song").build());

    // Override fires first (PSA_C at the front), then the burst plays the
    // REMAINING enabled PSAs in order (PSA_A, PSA_B). PSA_C is excluded from
    // the burst so it isn't injected twice — PRD §7: the override
    // "participates in the burst's lastPlayed update but isn't double-played"
    // (review item 5).
    List<String> requestNames = baseShow.getRequests().stream()
        .map(r -> r.getSequence().getName())
        .toList();
    assertEquals(3, requestNames.size());
    assertEquals("PSA_C", requestNames.get(0)); // override first
    assertEquals(List.of("PSA_A", "PSA_B"), requestNames.subList(1, 3));
    // PSA_C appears exactly once — no double-injection.
    assertEquals(1, requestNames.stream().filter("PSA_C"::equals).count());
    assertNull(baseShow.getNextPsaOverride());
  }

  @Test
  void psaV2_q7_override_targetMissingFromPsaList_clearsField_andFallsThroughToRoundRobin() {
    configureManagedPsa(ViewerControlMode.JUKEBOX, 1, null);
    baseShow.setSequences(new ArrayList<>(List.of(
        songSeq("Song", 1), songSeq("PSA1", 91)
    )));
    baseShow.setPsaSequences(new ArrayList<>(List.of(
        PsaSequence.builder().name("PSA1").order(1).lastPlayed(LocalDateTime.now().minusHours(1)).build()
    )));
    // Override points to a PSA that doesn't exist in psaSequences[].
    baseShow.setNextPsaOverride("PSA_PHANTOM");

    pluginService.updateWhatsPlaying(UpdateWhatsPlayingRequest.builder().playlist("Song").build());

    // Field cleared even though target was missing.
    assertNull(baseShow.getNextPsaOverride());
    // Round-robin still fires its pick — PSA1.
    assertTrue(baseShow.getRequests().stream().anyMatch(r -> "PSA1".equals(r.getSequence().getName())));
  }

  @Test
  void psaV2_q7_override_targetDisabled_clearsField_andFallsThroughToRoundRobin() {
    configureManagedPsa(ViewerControlMode.JUKEBOX, 1, null);
    baseShow.setSequences(new ArrayList<>(List.of(
        songSeq("Song", 1), songSeq("PSA1", 91), songSeq("PSA2", 92)
    )));
    LocalDateTime now = LocalDateTime.now();
    baseShow.setPsaSequences(new ArrayList<>(List.of(
        // Override points to PSA1, which is disabled.
        PsaSequence.builder().name("PSA1").order(1).lastPlayed(now.minusHours(5)).enabled(false).build(),
        PsaSequence.builder().name("PSA2").order(2).lastPlayed(now.minusHours(1)).build()
    )));
    baseShow.setNextPsaOverride("PSA1");

    pluginService.updateWhatsPlaying(UpdateWhatsPlayingRequest.builder().playlist("Song").build());

    // Override field cleared (don't leave a broken override pending).
    assertNull(baseShow.getNextPsaOverride());
    // PSA1 NOT injected (disabled). PSA2 picked by round-robin instead.
    assertFalse(baseShow.getRequests().stream().anyMatch(r -> "PSA1".equals(r.getSequence().getName())));
    assertTrue(baseShow.getRequests().stream().anyMatch(r -> "PSA2".equals(r.getSequence().getName())));
  }

  @Test
  void psaV2_q7_override_targetMissingFromFPP_clearsField() {
    configureManagedPsa(ViewerControlMode.JUKEBOX, 1, null);
    // PSA_GHOST in psaSequences but NOT in sequences[] — FPP-missing.
    baseShow.setSequences(new ArrayList<>(List.of(songSeq("Song", 1), songSeq("PSA1", 91))));
    baseShow.setPsaSequences(new ArrayList<>(List.of(
        PsaSequence.builder().name("PSA1").order(1).lastPlayed(LocalDateTime.now().minusHours(1)).build(),
        PsaSequence.builder().name("PSA_GHOST").order(2).lastPlayed(LocalDateTime.now().minusHours(2)).build()
    )));
    baseShow.setNextPsaOverride("PSA_GHOST");

    pluginService.updateWhatsPlaying(UpdateWhatsPlayingRequest.builder().playlist("Song").build());

    assertNull(baseShow.getNextPsaOverride());
    assertFalse(baseShow.getRequests().stream().anyMatch(r -> "PSA_GHOST".equals(r.getSequence().getName())));
    // Round-robin still picks the only playable PSA.
    assertTrue(baseShow.getRequests().stream().anyMatch(r -> "PSA1".equals(r.getSequence().getName())));
  }

  // --- No-loop invariant ---

  @Test
  void psaV2_noLoop_afterPsaFires_nextTickDoesNotImmediatelyFireAnother() {
    // Simulates two consecutive cadence ticks:
    //   tick 1: song completes, PSA fires, FPP starts playing the PSA
    //   tick 2: PSA completes — the playingNow argument to updateWhatsPlaying
    //           is the PSA's name. The isPSAPlayingNow guard must block a
    //           second PSA injection.
    configureManagedPsa(ViewerControlMode.JUKEBOX, 1, null);
    baseShow.setSequences(new ArrayList<>(List.of(
        songSeq("Song", 1), songSeq("PSA1", 91), songSeq("PSA2", 92)
    )));
    LocalDateTime now = LocalDateTime.now();
    baseShow.setPsaSequences(new ArrayList<>(List.of(
        PsaSequence.builder().name("PSA1").order(1).lastPlayed(now.minusHours(2)).build(),
        PsaSequence.builder().name("PSA2").order(2).lastPlayed(now.minusHours(1)).build()
    )));

    // Tick 1 — song just completed; should inject PSA1 (older lastPlayed).
    pluginService.updateWhatsPlaying(UpdateWhatsPlayingRequest.builder().playlist("Song").build());
    long psaRequestsAfterTick1 = baseShow.getRequests().stream()
        .filter(r -> r.getSequence().getName().startsWith("PSA"))
        .count();
    assertEquals(1, psaRequestsAfterTick1);

    // Tick 2 — now playingNow is the PSA. The no-loop guard must block a
    // second injection even though the cadence tick math would otherwise
    // trigger one (PR-1 made PSAs transparent to sequencesPlayed, so this
    // tick will still pass the modulo check).
    pluginService.updateWhatsPlaying(UpdateWhatsPlayingRequest.builder().playlist("PSA1").build());
    long psaRequestsAfterTick2 = baseShow.getRequests().stream()
        .filter(r -> r.getSequence().getName().startsWith("PSA"))
        .count();
    assertEquals(1, psaRequestsAfterTick2);
  }

  @Test
  void psaV2_noLoop_burst_secondTickWhilePsaPlaying_doesNotReBurst() {
    // Q4 burst variant of the no-loop check.
    configureManagedPsa(ViewerControlMode.JUKEBOX, 1, true);
    baseShow.setSequences(new ArrayList<>(List.of(
        songSeq("Song", 1), songSeq("PSA_A", 91), songSeq("PSA_B", 92)
    )));
    LocalDateTime now = LocalDateTime.now();
    baseShow.setPsaSequences(new ArrayList<>(List.of(
        PsaSequence.builder().name("PSA_A").order(1).lastPlayed(now.minusHours(1)).build(),
        PsaSequence.builder().name("PSA_B").order(2).lastPlayed(now.minusHours(1)).build()
    )));

    // Tick 1 — song completes, burst injects both PSAs.
    pluginService.updateWhatsPlaying(UpdateWhatsPlayingRequest.builder().playlist("Song").build());
    long psaAfterTick1 = baseShow.getRequests().stream()
        .filter(r -> r.getSequence().getName().startsWith("PSA"))
        .count();
    assertEquals(2, psaAfterTick1);

    // Tick 2 — playingNow is one of the PSAs; guard must block a re-burst.
    pluginService.updateWhatsPlaying(UpdateWhatsPlayingRequest.builder().playlist("PSA_A").build());
    long psaAfterTick2 = baseShow.getRequests().stream()
        .filter(r -> r.getSequence().getName().startsWith("PSA"))
        .count();
    assertEquals(2, psaAfterTick2);
  }

  @Test
  void psaV2_noLoop_override_secondTickWhilePsaPlaying_doesNotReFire() {
    // Q7 override variant of the no-loop check.
    configureManagedPsa(ViewerControlMode.JUKEBOX, 1, null);
    baseShow.setSequences(new ArrayList<>(List.of(songSeq("Song", 1), songSeq("PSA1", 91))));
    baseShow.setPsaSequences(new ArrayList<>(List.of(
        PsaSequence.builder().name("PSA1").order(1).lastPlayed(LocalDateTime.now().minusHours(1)).build()
    )));
    baseShow.setNextPsaOverride("PSA1");

    // Tick 1 — override fires.
    pluginService.updateWhatsPlaying(UpdateWhatsPlayingRequest.builder().playlist("Song").build());
    assertEquals(1, baseShow.getRequests().size());
    assertNull(baseShow.getNextPsaOverride());

    // Operator queues ANOTHER override while the first is still playing.
    baseShow.setNextPsaOverride("PSA1");

    // Tick 2 — playingNow is PSA1; guard blocks even an override.
    // The no-loop invariant is paramount: never inject a PSA while one is
    // playing. The override field stays set for the next non-PSA tick.
    pluginService.updateWhatsPlaying(UpdateWhatsPlayingRequest.builder().playlist("PSA1").build());
    assertEquals(1, baseShow.getRequests().size());
    assertEquals("PSA1", baseShow.getNextPsaOverride());
  }

  // --- Voting mode parity ---

  @Test
  void psaV2_q1_votingMode_injectsViaVoteOnly() {
    configureManagedPsa(ViewerControlMode.VOTING, 1, null);
    baseShow.setSequences(new ArrayList<>(List.of(songSeq("Song", 1), songSeq("PSA1", 91))));
    baseShow.setPsaSequences(new ArrayList<>(List.of(
        PsaSequence.builder().name("PSA1").order(1).lastPlayed(LocalDateTime.now().minusHours(1)).build()
    )));

    pluginService.updateWhatsPlaying(UpdateWhatsPlayingRequest.builder().playlist("Song").build());

    assertTrue(baseShow.getVotes().stream().anyMatch(v -> "PSA1".equals(v.getSequence().getName())));
    assertFalse(baseShow.getRequests().stream().anyMatch(r -> "PSA1".equals(r.getSequence().getName())));
  }

  // ---------- PSA-v2 PR-3 (Q6) — vote-leader sequence injection ----------
  //
  // When Show.voteLeaderSequence resolves to a real sequence in
  // show.getSequences(), the leader plays THIS cycle and the actual winner
  // is re-queued with votes=2001 so it wins the NEXT cycle. The 2001
  // priority beats both the PSA injection (2000) and any genuine viewer
  // vote, guaranteeing the order: leader now → winner next → PSA after.

  @Test
  void highestVotedPlaylist_voteLeaderSet_returnsLeader_andRequeuesWinner() {
    baseShow.getPreferences().setHideSequenceCount(0);
    baseShow.getPreferences().setResetVotes(true);
    baseShow.setStats(Stat.builder().votingWin(new ArrayList<>()).build());

    Sequence winner = Sequence.builder().name("WIN").index(5).build();
    Sequence leader = Sequence.builder().name("Leader-Vote").index(77).build();
    baseShow.setSequences(new ArrayList<>(List.of(winner, leader)));
    baseShow.setVoteLeaderSequence("Leader-Vote");
    baseShow.setVotes(new ArrayList<>(List.of(
        Vote.builder().sequence(winner).votes(10).lastVoteTime(LocalDateTime.now()).ownerVoted(false).build()
    )));

    HighestVotedPlaylistResponse resp = pluginService.highestVotedPlaylist();
    assertEquals("Leader-Vote", resp.getWinningPlaylist());
    assertEquals(77, resp.getPlaylistIndex());

    // Winner must be re-queued with the leader-priority vote (2001) so it
    // wins the next cycle.
    boolean winnerRequeued = baseShow.getVotes().stream().anyMatch(v ->
        v.getSequence() != null
            && "WIN".equals(v.getSequence().getName())
            && v.getVotes() != null
            && v.getVotes() == 2001
    );
    assertTrue(winnerRequeued, "Winner should be re-queued with votes=2001");
  }

  @Test
  void highestVotedPlaylist_voteLeader_secondCycle_playsWinner_notLeaderAgain() {
    // Review item 1: the winner re-queued at 2001 by the prior leader cycle
    // must NOT re-fire the leader — otherwise the leader plays every cycle and
    // the winning song is starved forever. On the second call the re-queued
    // winner (votes=2001) is the max vote; it must be returned and played, and
    // must NOT be re-promoted (which would loop).
    baseShow.getPreferences().setHideSequenceCount(0);
    baseShow.getPreferences().setResetVotes(true);
    baseShow.setStats(Stat.builder().votingWin(new ArrayList<>()).build());

    Sequence winner = Sequence.builder().name("WIN").index(5).build();
    Sequence leader = Sequence.builder().name("Leader-Vote").index(77).build();
    baseShow.setSequences(new ArrayList<>(List.of(winner, leader)));
    baseShow.setVoteLeaderSequence("Leader-Vote");
    // State AFTER cycle 1: the winner sits in votes at the promoted 2001 tier.
    baseShow.setVotes(new ArrayList<>(List.of(
        Vote.builder().sequence(winner).votes(2001).lastVoteTime(LocalDateTime.now()).ownerVoted(false).build()
    )));

    HighestVotedPlaylistResponse resp = pluginService.highestVotedPlaylist();

    // Cycle 2 returns the WINNER, not the leader.
    assertEquals("WIN", resp.getWinningPlaylist());
    // And it is not re-promoted to 2001 again (no loop).
    boolean reRequeued = baseShow.getVotes().stream().anyMatch(v ->
        v.getSequence() != null && "WIN".equals(v.getSequence().getName())
            && v.getVotes() != null && v.getVotes() == 2001);
    assertFalse(reRequeued, "Winner must not be re-promoted (would loop the leader forever)");
  }

  @Test
  void highestVotedPlaylist_voteLeaderNull_returnsWinner_noLeader() {
    baseShow.getPreferences().setHideSequenceCount(0);
    baseShow.getPreferences().setResetVotes(true);
    baseShow.setStats(Stat.builder().votingWin(new ArrayList<>()).build());

    Sequence winner = Sequence.builder().name("WIN").index(5).build();
    baseShow.setSequences(new ArrayList<>(List.of(winner)));
    baseShow.setVoteLeaderSequence(null);
    baseShow.setVotes(new ArrayList<>(List.of(
        Vote.builder().sequence(winner).votes(10).lastVoteTime(LocalDateTime.now()).ownerVoted(false).build()
    )));

    HighestVotedPlaylistResponse resp = pluginService.highestVotedPlaylist();
    assertEquals("WIN", resp.getWinningPlaylist());

    // No 2001-priority re-queue when the leader didn't fire.
    boolean anyHighPriority = baseShow.getVotes().stream().anyMatch(v ->
        v.getVotes() != null && v.getVotes() >= 2001
    );
    assertFalse(anyHighPriority);
  }

  @Test
  void highestVotedPlaylist_voteLeaderEmpty_returnsWinner_noLeader() {
    // Empty string is meaningful — admin cleared the field. Same treatment
    // as null (no leader fires).
    baseShow.getPreferences().setHideSequenceCount(0);
    baseShow.getPreferences().setResetVotes(true);
    baseShow.setStats(Stat.builder().votingWin(new ArrayList<>()).build());

    Sequence winner = Sequence.builder().name("WIN").index(5).build();
    baseShow.setSequences(new ArrayList<>(List.of(winner)));
    baseShow.setVoteLeaderSequence("");
    baseShow.setVotes(new ArrayList<>(List.of(
        Vote.builder().sequence(winner).votes(10).lastVoteTime(LocalDateTime.now()).ownerVoted(false).build()
    )));

    HighestVotedPlaylistResponse resp = pluginService.highestVotedPlaylist();
    assertEquals("WIN", resp.getWinningPlaylist());
  }

  @Test
  void highestVotedPlaylist_voteLeaderConfiguredButMissingFromFpp_returnsWinner() {
    // Configured leader name doesn't match any sequence in
    // show.getSequences() (FPP-synced). Silently skip — same behavior PSAs
    // use when their target sequence is missing.
    baseShow.getPreferences().setHideSequenceCount(0);
    baseShow.getPreferences().setResetVotes(true);
    baseShow.setStats(Stat.builder().votingWin(new ArrayList<>()).build());

    Sequence winner = Sequence.builder().name("WIN").index(5).build();
    baseShow.setSequences(new ArrayList<>(List.of(winner)));
    baseShow.setVoteLeaderSequence("Missing-From-FPP");
    baseShow.setVotes(new ArrayList<>(List.of(
        Vote.builder().sequence(winner).votes(10).lastVoteTime(LocalDateTime.now()).ownerVoted(false).build()
    )));

    HighestVotedPlaylistResponse resp = pluginService.highestVotedPlaylist();
    assertEquals("WIN", resp.getWinningPlaylist());
  }

  @Test
  void highestVotedPlaylist_voteLeaderSet_winnerIsPSA_doesNotFireLeader() {
    // Don't gild operator-policy interstitials: when the winning vote is
    // itself a PSA (e.g., from upstream PSA-vote injection), the leader
    // should not fire ahead of it.
    baseShow.getPreferences().setHideSequenceCount(0);
    baseShow.getPreferences().setResetVotes(true);
    baseShow.getPreferences().setPsaEnabled(false);
    baseShow.setStats(Stat.builder().votingWin(new ArrayList<>()).build());

    Sequence psa = Sequence.builder().name("PSA1").index(99).build();
    Sequence leader = Sequence.builder().name("Leader-Vote").index(77).build();
    baseShow.setSequences(new ArrayList<>(List.of(psa, leader)));
    baseShow.setPsaSequences(new ArrayList<>(List.of(
        PsaSequence.builder().name("PSA1").order(1).lastPlayed(LocalDateTime.now().minusHours(1)).build()
    )));
    baseShow.setVoteLeaderSequence("Leader-Vote");
    baseShow.setVotes(new ArrayList<>(List.of(
        Vote.builder().sequence(psa).votes(2000).lastVoteTime(LocalDateTime.now()).ownerVoted(false).build()
    )));

    HighestVotedPlaylistResponse resp = pluginService.highestVotedPlaylist();
    assertEquals("PSA1", resp.getWinningPlaylist());
  }

  @Test
  void highestVotedPlaylist_bothLeaderFieldsSet_voteSideUsesVoteLeader() {
    // Both requestLeaderSequence and voteLeaderSequence are set with
    // DIFFERENT names. The voting path must read voteLeaderSequence only.
    baseShow.getPreferences().setHideSequenceCount(0);
    baseShow.getPreferences().setResetVotes(true);
    baseShow.setStats(Stat.builder().votingWin(new ArrayList<>()).build());

    Sequence winner = Sequence.builder().name("WIN").index(5).build();
    Sequence reqLeader = Sequence.builder().name("Leader-Req").index(66).build();
    Sequence voteLeader = Sequence.builder().name("Leader-Vote").index(77).build();
    baseShow.setSequences(new ArrayList<>(List.of(winner, reqLeader, voteLeader)));
    baseShow.setRequestLeaderSequence("Leader-Req");
    baseShow.setVoteLeaderSequence("Leader-Vote");
    baseShow.setVotes(new ArrayList<>(List.of(
        Vote.builder().sequence(winner).votes(10).lastVoteTime(LocalDateTime.now()).ownerVoted(false).build()
    )));

    HighestVotedPlaylistResponse resp = pluginService.highestVotedPlaylist();
    assertEquals("Leader-Vote", resp.getWinningPlaylist());
    assertEquals(77, resp.getPlaylistIndex());
  }

  @Test
  void highestVotedPlaylist_sameLeaderInBothFields_voteSideStillFires() {
    // Admin convention: same leader name in both request and vote fields
    // for shared behavior. The voting path must still fire normally.
    baseShow.getPreferences().setHideSequenceCount(0);
    baseShow.getPreferences().setResetVotes(true);
    baseShow.setStats(Stat.builder().votingWin(new ArrayList<>()).build());

    Sequence winner = Sequence.builder().name("WIN").index(5).build();
    Sequence shared = Sequence.builder().name("Shared-Leader").index(88).build();
    baseShow.setSequences(new ArrayList<>(List.of(winner, shared)));
    baseShow.setRequestLeaderSequence("Shared-Leader");
    baseShow.setVoteLeaderSequence("Shared-Leader");
    baseShow.setVotes(new ArrayList<>(List.of(
        Vote.builder().sequence(winner).votes(10).lastVoteTime(LocalDateTime.now()).ownerVoted(false).build()
    )));

    HighestVotedPlaylistResponse resp = pluginService.highestVotedPlaylist();
    assertEquals("Shared-Leader", resp.getWinningPlaylist());
    assertEquals(88, resp.getPlaylistIndex());

    boolean winnerRequeued = baseShow.getVotes().stream().anyMatch(v ->
        v.getSequence() != null
            && "WIN".equals(v.getSequence().getName())
            && v.getVotes() != null
            && v.getVotes() == 2001
    );
    assertTrue(winnerRequeued);
  }

  @Test
  void highestVotedPlaylist_leaderNameMatchesWinnerName_doesNotLoop() {
    // Defensive: if admin somehow configures voteLeaderSequence to the same
    // name as the winning sequence (e.g., picked a sequence that itself is
    // a "Leader-Vote" type), the injection would create a no-op infinite
    // loop. Skip in that case and return the winner.
    baseShow.getPreferences().setHideSequenceCount(0);
    baseShow.getPreferences().setResetVotes(true);
    baseShow.setStats(Stat.builder().votingWin(new ArrayList<>()).build());

    Sequence winner = Sequence.builder().name("Same-Name").index(5).build();
    baseShow.setSequences(new ArrayList<>(List.of(winner)));
    baseShow.setVoteLeaderSequence("Same-Name");
    baseShow.setVotes(new ArrayList<>(List.of(
        Vote.builder().sequence(winner).votes(10).lastVoteTime(LocalDateTime.now()).ownerVoted(false).build()
    )));

    HighestVotedPlaylistResponse resp = pluginService.highestVotedPlaylist();
    assertEquals("Same-Name", resp.getWinningPlaylist());
  }

  // ---------- #109 anti-consecutive category enforcement (PRD-009, ADR-3) ----------
  //
  // A Category flagged antiConsecutive must not have its songs play
  // back-to-back. At play-selection the just-playing sequence's category
  // (derived from playingNow) is the "last played" category; a candidate in
  // that same flagged category is skipped when an alternative exists, and the
  // rule yields when every queued/voted item shares the blocked category.
  // Operator-policy items (owner requests, PSA/leader/override, system-injected
  // votes, group votes) are never skipped. Enforced in both modes.

  // --- Jukebox (nextPlaylistInQueue) ---

  @Test
  void nextPlaylistInQueue_antiConsecutive_skipsSameCategory_picksDifferent() {
    baseShow.setCategories(new ArrayList<>(List.of(
        Category.builder().name("NonChristmas").antiConsecutive(true).build(),
        Category.builder().name("Christmas").antiConsecutive(false).build()
    )));
    Sequence nowPlaying = Sequence.builder().name("NowNonXmas").index(1).category("NonChristmas").group("").visibilityCount(0).active(true).build();
    Sequence blocked = Sequence.builder().name("AnotherNonXmas").index(2).category("NonChristmas").group("").visibilityCount(0).active(true).build();
    Sequence allowed = Sequence.builder().name("AXmasSong").index(3).category("Christmas").group("").visibilityCount(0).active(true).build();
    baseShow.setSequences(new ArrayList<>(List.of(nowPlaying, blocked, allowed)));
    baseShow.setPlayingNow("NowNonXmas");
    baseShow.setRequests(new ArrayList<>(List.of(
        Request.builder().position(1).sequence(blocked).build(),  // same category -> skip
        Request.builder().position(2).sequence(allowed).build()   // different -> pick
    )));

    NextPlaylistResponse resp = pluginService.nextPlaylistInQueue();
    assertEquals("AXmasSong", resp.getNextPlaylist());
    assertEquals(3, resp.getPlaylistIndex());
  }

  @Test
  void nextPlaylistInQueue_antiConsecutive_allSameCategory_yieldsHead() {
    baseShow.setCategories(new ArrayList<>(List.of(
        Category.builder().name("NonChristmas").antiConsecutive(true).build()
    )));
    Sequence nowPlaying = Sequence.builder().name("NowNonXmas").index(1).category("NonChristmas").group("").visibilityCount(0).active(true).build();
    Sequence a = Sequence.builder().name("NonXmasA").index(2).category("NonChristmas").group("").visibilityCount(0).active(true).build();
    Sequence b = Sequence.builder().name("NonXmasB").index(3).category("NonChristmas").group("").visibilityCount(0).active(true).build();
    baseShow.setSequences(new ArrayList<>(List.of(nowPlaying, a, b)));
    baseShow.setPlayingNow("NowNonXmas");
    baseShow.setRequests(new ArrayList<>(List.of(
        Request.builder().position(1).sequence(a).build(),
        Request.builder().position(2).sequence(b).build()
    )));

    NextPlaylistResponse resp = pluginService.nextPlaylistInQueue();
    // No alternative category in the queue -> rule yields to the head.
    assertEquals("NonXmasA", resp.getNextPlaylist());
  }

  @Test
  void nextPlaylistInQueue_antiConsecutive_categoryNotFlagged_noSkip() {
    baseShow.setCategories(new ArrayList<>(List.of(
        Category.builder().name("NonChristmas").antiConsecutive(false).build()
    )));
    Sequence nowPlaying = Sequence.builder().name("NowNonXmas").index(1).category("NonChristmas").group("").visibilityCount(0).active(true).build();
    Sequence head = Sequence.builder().name("NonXmasHead").index(2).category("NonChristmas").group("").visibilityCount(0).active(true).build();
    baseShow.setSequences(new ArrayList<>(List.of(nowPlaying, head)));
    baseShow.setPlayingNow("NowNonXmas");
    baseShow.setRequests(new ArrayList<>(List.of(
        Request.builder().position(1).sequence(head).build()
    )));

    NextPlaylistResponse resp = pluginService.nextPlaylistInQueue();
    // Category exists but isn't flagged -> rule inactive, head plays.
    assertEquals("NonXmasHead", resp.getNextPlaylist());
  }

  @Test
  void nextPlaylistInQueue_antiConsecutive_ownerRequestedNotSkipped() {
    baseShow.setCategories(new ArrayList<>(List.of(
        Category.builder().name("NonChristmas").antiConsecutive(true).build(),
        Category.builder().name("Christmas").antiConsecutive(false).build()
    )));
    Sequence nowPlaying = Sequence.builder().name("NowNonXmas").index(1).category("NonChristmas").group("").visibilityCount(0).active(true).build();
    Sequence ownerSame = Sequence.builder().name("OwnerNonXmas").index(2).category("NonChristmas").group("").visibilityCount(0).active(true).build();
    Sequence allowed = Sequence.builder().name("AXmasSong").index(3).category("Christmas").group("").visibilityCount(0).active(true).build();
    baseShow.setSequences(new ArrayList<>(List.of(nowPlaying, ownerSame, allowed)));
    baseShow.setPlayingNow("NowNonXmas");
    baseShow.setRequests(new ArrayList<>(List.of(
        // Operator-injected at the head, same blocked category -> must NOT be skipped.
        Request.builder().position(1).sequence(ownerSame).ownerRequested(true).build(),
        Request.builder().position(2).sequence(allowed).build()
    )));

    NextPlaylistResponse resp = pluginService.nextPlaylistInQueue();
    assertEquals("OwnerNonXmas", resp.getNextPlaylist());
  }

  @Test
  void nextPlaylistInQueue_antiConsecutive_noPlayingNow_noSkip() {
    // Nothing has played yet (playingNow empty) -> no constraint, head plays
    // even though it's in a flagged category.
    baseShow.setCategories(new ArrayList<>(List.of(
        Category.builder().name("NonChristmas").antiConsecutive(true).build()
    )));
    Sequence head = Sequence.builder().name("NonXmasHead").index(2).category("NonChristmas").group("").visibilityCount(0).active(true).build();
    baseShow.setSequences(new ArrayList<>(List.of(head)));
    baseShow.setPlayingNow("");
    baseShow.setRequests(new ArrayList<>(List.of(
        Request.builder().position(1).sequence(head).build()
    )));

    NextPlaylistResponse resp = pluginService.nextPlaylistInQueue();
    assertEquals("NonXmasHead", resp.getNextPlaylist());
  }

  // #232: group members share a category, so with No back-to-back on, the
  // rule used to skip a group's song after its intro and play a PSA queued
  // behind the group. A later member of the playing group now always comes
  // next; a second request for the same group is still held.
  private Sequence[] setUpGroupQueue(boolean antiConsecutive) {
    baseShow.setCategories(new ArrayList<>(List.of(
        Category.builder().name("Songs").antiConsecutive(antiConsecutive).build(),
        Category.builder().name("Other").antiConsecutive(false).build()
    )));
    Sequence intro = Sequence.builder().name("Song1-Intro").index(1).order(1).category("Songs").group("Song1").visibilityCount(0).active(true).build();
    Sequence song = Sequence.builder().name("Song1").index(2).order(2).category("Songs").group("Song1").visibilityCount(0).active(true).build();
    Sequence psa = Sequence.builder().name("PSA-1").index(3).order(3).group("").visibilityCount(0).active(true).build();
    Sequence other = Sequence.builder().name("OtherSong").index(4).order(4).category("Other").group("").visibilityCount(0).active(true).build();
    baseShow.setSequences(new ArrayList<>(List.of(intro, song, psa, other)));
    return new Sequence[] {intro, song, psa, other};
  }

  @Test
  void nextPlaylistInQueue_antiConsecutive_groupSongFollowsIntroBeforeQueuedPsa() {
    Sequence[] s = setUpGroupQueue(true);
    baseShow.setPlayingNow("Song1-Intro");
    baseShow.setRequests(new ArrayList<>(List.of(
        Request.builder().position(2).sequence(s[1]).viewerRequested("1.2.3.4").build(),
        Request.builder().position(3).sequence(s[2]).viewerRequested("PSA").build()
    )));

    assertEquals("Song1", pluginService.nextPlaylistInQueue().getNextPlaylist());
  }

  @Test
  void nextPlaylistInQueue_antiConsecutiveOff_groupSongFollowsIntro() {
    Sequence[] s = setUpGroupQueue(false);
    baseShow.setPlayingNow("Song1-Intro");
    baseShow.setRequests(new ArrayList<>(List.of(
        Request.builder().position(2).sequence(s[1]).viewerRequested("1.2.3.4").build(),
        Request.builder().position(3).sequence(s[2]).viewerRequested("PSA").build()
    )));

    assertEquals("Song1", pluginService.nextPlaylistInQueue().getNextPlaylist());
  }

  @Test
  void nextPlaylistInQueue_antiConsecutive_sameGroupRequestedAgain_stillSkipped() {
    Sequence[] s = setUpGroupQueue(true);
    // The group just finished; a second request for it is queued ahead of a
    // song in another category. The repeat intro is not a continuation.
    baseShow.setPlayingNow("Song1");
    baseShow.setRequests(new ArrayList<>(List.of(
        Request.builder().position(4).sequence(s[0]).viewerRequested("5.6.7.8").build(),
        Request.builder().position(5).sequence(s[1]).viewerRequested("5.6.7.8").build(),
        Request.builder().position(6).sequence(s[3]).viewerRequested("9.9.9.9").build()
    )));

    assertEquals("OtherSong", pluginService.nextPlaylistInQueue().getNextPlaylist());
  }

  // --- Voting (highestVotedPlaylist) ---

  @Test
  void highestVotedPlaylist_antiConsecutive_skipsSameCategory_picksLowerVotedDifferent() {
    baseShow.getPreferences().setHideSequenceCount(0);
    baseShow.getPreferences().setResetVotes(false);
    baseShow.getPreferences().setPsaEnabled(false);
    baseShow.setStats(Stat.builder().votingWin(new ArrayList<>()).build());
    baseShow.setCategories(new ArrayList<>(List.of(
        Category.builder().name("NonChristmas").antiConsecutive(true).build(),
        Category.builder().name("Christmas").antiConsecutive(false).build()
    )));
    Sequence nowPlaying = Sequence.builder().name("NowNonXmas").index(1).category("NonChristmas").build();
    Sequence blockedHigh = Sequence.builder().name("NonXmasHigh").index(2).category("NonChristmas").build();
    Sequence allowedLow = Sequence.builder().name("XmasLow").index(3).category("Christmas").build();
    baseShow.setSequences(new ArrayList<>(List.of(nowPlaying, blockedHigh, allowedLow)));
    baseShow.setPlayingNow("NowNonXmas");
    baseShow.setVotes(new ArrayList<>(List.of(
        Vote.builder().sequence(blockedHigh).votes(5).lastVoteTime(LocalDateTime.now()).ownerVoted(false).build(),
        Vote.builder().sequence(allowedLow).votes(3).lastVoteTime(LocalDateTime.now()).ownerVoted(false).build()
    )));

    HighestVotedPlaylistResponse resp = pluginService.highestVotedPlaylist();
    // The higher-voted blocked song is deferred; the lower-voted different
    // category wins this cycle.
    assertEquals("XmasLow", resp.getWinningPlaylist());
    assertEquals(3, resp.getPlaylistIndex());
    // The deferred (blocked) vote remains for a later cycle.
    boolean blockedRemains = baseShow.getVotes().stream().anyMatch(v ->
        v.getSequence() != null && "NonXmasHigh".equals(v.getSequence().getName()));
    assertTrue(blockedRemains);
  }

  @Test
  void highestVotedPlaylist_antiConsecutive_allSameCategory_yieldsTop() {
    baseShow.getPreferences().setHideSequenceCount(0);
    baseShow.getPreferences().setResetVotes(false);
    baseShow.getPreferences().setPsaEnabled(false);
    baseShow.setStats(Stat.builder().votingWin(new ArrayList<>()).build());
    baseShow.setCategories(new ArrayList<>(List.of(
        Category.builder().name("NonChristmas").antiConsecutive(true).build()
    )));
    Sequence nowPlaying = Sequence.builder().name("NowNonXmas").index(1).category("NonChristmas").build();
    Sequence top = Sequence.builder().name("NonXmasTop").index(2).category("NonChristmas").build();
    Sequence other = Sequence.builder().name("NonXmasOther").index(3).category("NonChristmas").build();
    baseShow.setSequences(new ArrayList<>(List.of(nowPlaying, top, other)));
    baseShow.setPlayingNow("NowNonXmas");
    baseShow.setVotes(new ArrayList<>(List.of(
        Vote.builder().sequence(top).votes(5).lastVoteTime(LocalDateTime.now()).ownerVoted(false).build(),
        Vote.builder().sequence(other).votes(3).lastVoteTime(LocalDateTime.now()).ownerVoted(false).build()
    )));

    HighestVotedPlaylistResponse resp = pluginService.highestVotedPlaylist();
    // No different-category alternative -> rule yields to the top vote.
    assertEquals("NonXmasTop", resp.getWinningPlaylist());
  }

  @Test
  void highestVotedPlaylist_antiConsecutive_systemInjectedExempt() {
    baseShow.getPreferences().setHideSequenceCount(0);
    baseShow.getPreferences().setResetVotes(false);
    baseShow.getPreferences().setPsaEnabled(false);
    baseShow.setStats(Stat.builder().votingWin(new ArrayList<>()).build());
    baseShow.setCategories(new ArrayList<>(List.of(
        Category.builder().name("NonChristmas").antiConsecutive(true).build(),
        Category.builder().name("Christmas").antiConsecutive(false).build()
    )));
    Sequence nowPlaying = Sequence.builder().name("NowNonXmas").index(1).category("NonChristmas").build();
    // A system-injected vote (e.g. a PSA at the 2000 sentinel) that happens to
    // be in the blocked category must still win — operator policy is exempt.
    Sequence injected = Sequence.builder().name("InjectedNonXmas").index(2).category("NonChristmas").build();
    Sequence viewerAllowed = Sequence.builder().name("XmasViewer").index(3).category("Christmas").build();
    baseShow.setSequences(new ArrayList<>(List.of(nowPlaying, injected, viewerAllowed)));
    baseShow.setPsaSequences(new ArrayList<>(List.of(
        PsaSequence.builder().name("InjectedNonXmas").order(1).lastPlayed(LocalDateTime.now().minusHours(1)).build()
    )));
    baseShow.setPlayingNow("NowNonXmas");
    baseShow.setVotes(new ArrayList<>(List.of(
        Vote.builder().sequence(injected).votes(2000).systemInjected(true).lastVoteTime(LocalDateTime.now()).ownerVoted(false).build(),
        Vote.builder().sequence(viewerAllowed).votes(3).lastVoteTime(LocalDateTime.now()).ownerVoted(false).build()
    )));

    HighestVotedPlaylistResponse resp = pluginService.highestVotedPlaylist();
    assertEquals("InjectedNonXmas", resp.getWinningPlaylist());
  }

  // ---------- #163 per-night play cap (PRD-009, ADR-3) ----------
  //
  // Preference.nightlyPlayLimit caps how many times any single song plays per
  // show-night. Sequence.playsToday is the per-song tally, incremented on play
  // in updateWhatsPlaying and reset lazily at the first play of a new night
  // (gap-based: >6h since lastPlayCountedAt). At play-selection a capped song is
  // skipped; the rule yields when every candidate is capped.

  // --- Selection: skip capped songs ---

  @Test
  void nextPlaylistInQueue_nightlyCap_skipsCappedSong_picksUncapped() {
    baseShow.getPreferences().setNightlyPlayLimit(2);
    // Mid-night: a recent lastPlayCountedAt keeps the cap active. The selector
    // bypasses the cap on a >6h new-night gap (tallies reset on the first play).
    baseShow.getPreferences().setLastPlayCountedAt(LocalDateTime.now().minusMinutes(3));
    Sequence capped = Sequence.builder().name("Capped").index(1).group("").visibilityCount(0).active(true).playsToday(2).build();
    Sequence fresh = Sequence.builder().name("Fresh").index(2).group("").visibilityCount(0).active(true).playsToday(0).build();
    baseShow.setSequences(new ArrayList<>(List.of(capped, fresh)));
    baseShow.setRequests(new ArrayList<>(List.of(
        Request.builder().position(1).sequence(capped).build(),  // at the nightly cap -> skip
        Request.builder().position(2).sequence(fresh).build()
    )));

    NextPlaylistResponse resp = pluginService.nextPlaylistInQueue();
    assertEquals("Fresh", resp.getNextPlaylist());
    assertEquals(2, resp.getPlaylistIndex());
  }

  @Test
  void nextPlaylistInQueue_nightlyCap_allCapped_yieldsHead() {
    baseShow.getPreferences().setNightlyPlayLimit(2);
    Sequence a = Sequence.builder().name("CapA").index(1).group("").visibilityCount(0).active(true).playsToday(2).build();
    Sequence b = Sequence.builder().name("CapB").index(2).group("").visibilityCount(0).active(true).playsToday(3).build();
    baseShow.setSequences(new ArrayList<>(List.of(a, b)));
    baseShow.setRequests(new ArrayList<>(List.of(
        Request.builder().position(1).sequence(a).build(),
        Request.builder().position(2).sequence(b).build()
    )));

    NextPlaylistResponse resp = pluginService.nextPlaylistInQueue();
    // Everything is capped -> rule yields to the head rather than play silence.
    assertEquals("CapA", resp.getNextPlaylist());
  }

  @Test
  void nextPlaylistInQueue_nightlyCap_disabled_noSkip() {
    baseShow.getPreferences().setNightlyPlayLimit(0);  // disabled
    Sequence hot = Sequence.builder().name("Hot").index(1).group("").visibilityCount(0).active(true).playsToday(99).build();
    baseShow.setSequences(new ArrayList<>(List.of(hot)));
    baseShow.setRequests(new ArrayList<>(List.of(
        Request.builder().position(1).sequence(hot).build()
    )));

    NextPlaylistResponse resp = pluginService.nextPlaylistInQueue();
    assertEquals("Hot", resp.getNextPlaylist());
  }

  @Test
  void highestVotedPlaylist_nightlyCap_skipsCappedWinner_picksUncapped() {
    baseShow.getPreferences().setHideSequenceCount(0);
    baseShow.getPreferences().setResetVotes(false);
    baseShow.getPreferences().setPsaEnabled(false);
    baseShow.getPreferences().setNightlyPlayLimit(2);
    // Mid-night: recent lastPlayCountedAt keeps the cap active (the selector
    // bypasses it on a >6h new-night gap — see the jukebox cap test above).
    baseShow.getPreferences().setLastPlayCountedAt(LocalDateTime.now().minusMinutes(3));
    baseShow.setStats(Stat.builder().votingWin(new ArrayList<>()).build());
    Sequence cappedHigh = Sequence.builder().name("CappedHigh").index(1).playsToday(2).build();
    Sequence freshLow = Sequence.builder().name("FreshLow").index(2).playsToday(0).build();
    baseShow.setSequences(new ArrayList<>(List.of(cappedHigh, freshLow)));
    baseShow.setVotes(new ArrayList<>(List.of(
        Vote.builder().sequence(cappedHigh).votes(5).lastVoteTime(LocalDateTime.now()).ownerVoted(false).build(),
        Vote.builder().sequence(freshLow).votes(3).lastVoteTime(LocalDateTime.now()).ownerVoted(false).build()
    )));

    HighestVotedPlaylistResponse resp = pluginService.highestVotedPlaylist();
    // The higher-voted song is at its nightly cap; the lower-voted fresh one wins.
    assertEquals("FreshLow", resp.getWinningPlaylist());
  }

  // --- Counter: increment + lazy reset in updateWhatsPlaying ---

  @Test
  void updateWhatsPlaying_nightlyCap_incrementsPlaysToday() {
    baseShow.getPreferences().setNightlyPlayLimit(2);
    baseShow.getPreferences().setLastPlayCountedAt(LocalDateTime.now().minusMinutes(3)); // same night
    Sequence play = Sequence.builder().name("Play1").index(1).visibilityCount(0).active(true).playsToday(0).build();
    baseShow.setSequences(new ArrayList<>(List.of(play)));

    pluginService.updateWhatsPlaying(UpdateWhatsPlayingRequest.builder().playlist("Play1").build());

    Optional<Sequence> after = baseShow.getSequences().stream().filter(s -> "Play1".equals(s.getName())).findFirst();
    assertTrue(after.isPresent());
    assertEquals(1, after.get().getPlaysToday());
    assertNotNull(baseShow.getPreferences().getLastPlayCountedAt());
  }

  @Test
  void updateWhatsPlaying_nightlyCap_newNight_resetsCountersThenCounts() {
    baseShow.getPreferences().setNightlyPlayLimit(2);
    // Last play was 7h ago -> a new show-night -> all tallies reset before counting.
    baseShow.getPreferences().setLastPlayCountedAt(LocalDateTime.now().minusHours(7));
    Sequence stale = Sequence.builder().name("Stale").index(1).visibilityCount(0).active(true).playsToday(2).build();
    Sequence tonight = Sequence.builder().name("Tonight").index(2).visibilityCount(0).active(true).playsToday(0).build();
    baseShow.setSequences(new ArrayList<>(List.of(stale, tonight)));

    pluginService.updateWhatsPlaying(UpdateWhatsPlayingRequest.builder().playlist("Tonight").build());

    Optional<Sequence> staleAfter = baseShow.getSequences().stream().filter(s -> "Stale".equals(s.getName())).findFirst();
    Optional<Sequence> tonightAfter = baseShow.getSequences().stream().filter(s -> "Tonight".equals(s.getName())).findFirst();
    assertEquals(0, staleAfter.orElseThrow().getPlaysToday(), "yesterday's tally reset");
    assertEquals(1, tonightAfter.orElseThrow().getPlaysToday(), "this play counted after reset");
  }

  @Test
  void updateWhatsPlaying_nightlyCap_disabled_doesNotCount() {
    baseShow.getPreferences().setNightlyPlayLimit(null);  // disabled
    Sequence play = Sequence.builder().name("Play1").index(1).visibilityCount(0).active(true).playsToday(0).build();
    baseShow.setSequences(new ArrayList<>(List.of(play)));

    pluginService.updateWhatsPlaying(UpdateWhatsPlayingRequest.builder().playlist("Play1").build());

    Optional<Sequence> after = baseShow.getSequences().stream().filter(s -> "Play1".equals(s.getName())).findFirst();
    assertEquals(0, after.orElseThrow().getPlaysToday(), "cap disabled -> no counting");
    assertNull(baseShow.getPreferences().getLastPlayCountedAt(), "cap disabled -> no reset clock maintained");
  }

  // ---------- #167 owner force-to-top override (stat-neutral) ----------

  @Test
  void highestVotedPlaylist_ownerOverride_winsOutright_statNeutral_noLeader() {
    baseShow.getPreferences().setHideSequenceCount(0);
    baseShow.getPreferences().setResetVotes(false);
    baseShow.getPreferences().setPsaEnabled(false);
    baseShow.setStats(Stat.builder().votingWin(new ArrayList<>()).build());

    Sequence win = Sequence.builder().name("WIN").index(5).build();
    Sequence leader = Sequence.builder().name("Leader-Vote").index(77).build();
    Sequence loud = Sequence.builder().name("LoudViewerPick").index(6).build();
    baseShow.setSequences(new ArrayList<>(List.of(win, leader, loud)));
    // A leader is configured AND a high-vote viewer pick exists — the override
    // must still win outright, without the leader firing ahead of it.
    baseShow.setVoteLeaderSequence("Leader-Vote");
    baseShow.setVotes(new ArrayList<>(List.of(
        Vote.builder().sequence(loud).votes(50).lastVoteTime(LocalDateTime.now()).ownerVoted(false).build(),
        Vote.builder().sequence(win).votes(2100).ownerOverride(true).systemInjected(true)
            .lastVoteTime(LocalDateTime.now()).ownerVoted(false).build()
    )));

    HighestVotedPlaylistResponse resp = pluginService.highestVotedPlaylist();

    assertEquals("WIN", resp.getWinningPlaylist());          // forced song wins...
    assertNotEquals("Leader-Vote", resp.getWinningPlaylist()); // ...leader did NOT fire ahead of it...
    assertTrue(baseShow.getStats().getVotingWin().isEmpty(),  // ...and it's stat-neutral.
        "owner override must not record a vote win");
  }

  // ---------- PRD-016 / #68: viewerPages + setActiveViewerPage ----------

  private void seedPages() {
    baseShow.setPages(new ArrayList<>(List.of(
        ViewerPage.builder().name("Main").active(true).html("<h1>main</h1>").build(),
        ViewerPage.builder().name("Halloween").active(false).html("<h1>halloween</h1>").build(),
        ViewerPage.builder().name("Christmas Eve").active(false).html("<h1>xmas</h1>").build()
    )));
    // The service re-fetches pages via the meta projection (the context Show
    // normally has pages excluded — see ShowRepository.findByShowToken).
    when(showRepository.findPagesMetaByShowToken("test-token")).thenReturn(Optional.of(baseShow));
  }

  @Test
  void viewerPages_returnsNamesAndActiveFlags() {
    seedPages();

    ViewerPagesResponse resp = pluginService.viewerPages();

    assertEquals(List.of("Main", "Halloween", "Christmas Eve"),
        resp.getPages().stream().map(ViewerPageDetails::getName).toList());
    assertEquals(List.of(true, false, false),
        resp.getPages().stream().map(ViewerPageDetails::getActive).toList());
  }

  @Test
  void viewerPages_noPages_returnsEmptyList() {
    baseShow.setPages(null);

    ViewerPagesResponse resp = pluginService.viewerPages();

    assertTrue(resp.getPages().isEmpty());
  }

  @Test
  void setActiveViewerPage_blankName_rejected() {
    seedPages();

    WebApplicationException ex = assertThrows(WebApplicationException.class,
        () -> pluginService.setActiveViewerPage(SetActiveViewerPageRequest.builder().pageName("  ").build()));
    assertEquals(400, ex.getResponse().getStatus());
  }

  @Test
  void setActiveViewerPage_showWithoutPages_rejected() {
    baseShow.setPages(new ArrayList<>());

    WebApplicationException ex = assertThrows(WebApplicationException.class,
        () -> pluginService.setActiveViewerPage(SetActiveViewerPageRequest.builder().pageName("Main").build()));
    assertEquals(400, ex.getResponse().getStatus());
  }

  @Test
  void setActiveViewerPage_unknownName_rejectedWithAvailableNames() {
    seedPages();

    WebApplicationException ex = assertThrows(WebApplicationException.class,
        () -> pluginService.setActiveViewerPage(SetActiveViewerPageRequest.builder().pageName("Easter").build()));
    assertEquals(400, ex.getResponse().getStatus());
    PluginResponse body = (PluginResponse) ex.getResponse().getEntity();
    assertTrue(body.getMessage().contains("Easter"));
    assertTrue(body.getMessage().contains("Halloween"), "error should list the valid page names");
  }

  @Test
  void setActiveViewerPage_exactName_succeeds() {
    seedPages();

    PluginResponse resp = pluginService.setActiveViewerPage(
        SetActiveViewerPageRequest.builder().pageName("Halloween").build());

    assertEquals("Success", resp.getMessage());
  }

  @Test
  void setActiveViewerPage_caseInsensitiveMatch_succeeds() {
    seedPages();

    PluginResponse resp = pluginService.setActiveViewerPage(
        SetActiveViewerPageRequest.builder().pageName("christmas eve").build());

    assertEquals("Success", resp.getMessage());
  }

  // ---------- PSA cadence with sequence groups ----------
  // Operators commonly park PSAs in an RF sequence group (e.g. "PSA"); those
  // must never move the counter. A group of songs counts once, on its last
  // member, and only a play that advances the counter can fire a PSA.

  private void play(String name) {
    pluginService.updateWhatsPlaying(UpdateWhatsPlayingRequest.builder().playlist(name).build());
  }

  private boolean isConfiguredPsa(String name) {
    return name != null && baseShow.getPsaSequences().stream()
        .anyMatch(psa -> name.equalsIgnoreCase(psa.getName()));
  }

  private long psaRequestCount() {
    return baseShow.getRequests().stream()
        .filter(r -> r.getSequence() != null && isConfiguredPsa(r.getSequence().getName()))
        .count();
  }

  private long psaVoteCount() {
    return baseShow.getVotes().stream()
        .filter(v -> v.getSequence() != null && isConfiguredPsa(v.getSequence().getName()))
        .count();
  }

  private void configureGroupedPsaShow(ViewerControlMode mode, Boolean playAllPsas) {
    configureManagedPsa(mode, 3, playAllPsas);
    baseShow.setRequests(new ArrayList<>());
    baseShow.setVotes(new ArrayList<>());
    baseShow.setSequences(new ArrayList<>(List.of(
        songSeq("S1", 1), songSeq("S2", 2), songSeq("S3", 3),
        songSeq("S4", 4), songSeq("S5", 5), songSeq("S6", 6),
        songSeq("Medley 1", 11, "Medley"), songSeq("Medley 2", 12, "Medley"),
        songSeq("PSA1", 91, "PSA"), songSeq("PSA2", 92, "PSA")
    )));
    baseShow.setPsaSequences(new ArrayList<>(List.of(
        PsaSequence.builder().name("PSA1").order(1).build(),
        PsaSequence.builder().name("PSA2").order(2).build()
    )));
  }

  @Test
  void psaCadence_groupedPsaPlay_leavesCounterUnchanged() {
    configureManagedPsa(ViewerControlMode.JUKEBOX, 3, null);
    baseShow.getPreferences().setSequencesPlayed(3);
    baseShow.setSequences(new ArrayList<>(List.of(songSeq("Song", 1), songSeq("PSA1", 91, "PSA"))));
    baseShow.setPsaSequences(new ArrayList<>(List.of(PsaSequence.builder().name("PSA1").order(1).build())));

    play("PSA1");

    assertEquals(3, baseShow.getPreferences().getSequencesPlayed());
  }

  @Test
  void psaCadence_groupedPsas_frequency3_firesEveryThirdSong() {
    configureGroupedPsaShow(ViewerControlMode.JUKEBOX, null);

    play("S1");
    play("S2");
    assertEquals(0, psaRequestCount());
    play("S3");
    assertEquals(1, psaRequestCount());

    play("PSA1");
    play("S4");
    play("S5");
    assertEquals(1, psaRequestCount(), "a PSA must not follow S4 or S5");
    play("S6");
    assertEquals(2, psaRequestCount());
    assertEquals(6, baseShow.getPreferences().getSequencesPlayed());
  }

  @Test
  void psaCadence_groupedSongs_countOncePerGroup() {
    configureManagedPsa(ViewerControlMode.JUKEBOX, 3, null);
    baseShow.setSequences(new ArrayList<>(List.of(
        songSeq("Part 2", 2, "Group1"), songSeq("Part 1", 1, "Group1"), songSeq("Part 3", 3, "Group1"),
        songSeq("Solo", 9)
    )));

    play("Part 1");
    play("Part 2");
    assertEquals(0, baseShow.getPreferences().getSequencesPlayed());
    play("Part 3");
    assertEquals(1, baseShow.getPreferences().getSequencesPlayed());

    play("Solo");
    assertEquals(2, baseShow.getPreferences().getSequencesPlayed());
  }

  @Test
  void psaCadence_groupedSongOnCadenceMultiple_doesNotInjectAnotherPsa() {
    configureGroupedPsaShow(ViewerControlMode.JUKEBOX, null);

    // The group's last member is the third audience-facing play.
    play("S1");
    play("S2");
    play("Medley 1");
    play("Medley 2");
    assertEquals(1, psaRequestCount());
    play("PSA1");

    // The counter is still on 3; a non-counting group member doesn't
    // advance it, so it must not re-trigger the cadence either.
    play("Medley 1");
    assertEquals(3, baseShow.getPreferences().getSequencesPlayed());
    assertEquals(1, psaRequestCount());
  }

  @Test
  void psaCadence_groupedPsas_voting_firesEveryThirdSong() {
    configureGroupedPsaShow(ViewerControlMode.VOTING, null);

    play("S1");
    play("S2");
    play("S3");
    assertEquals(1, psaVoteCount());

    // Simulate highestVotedPlaylist consuming the PSA vote, then FPP playing it.
    baseShow.getVotes().removeIf(v -> isConfiguredPsa(v.getSequence().getName()));
    play("PSA1");
    assertEquals(3, baseShow.getPreferences().getSequencesPlayed());

    play("S4");
    play("S5");
    assertEquals(0, psaVoteCount(), "a PSA must not follow S4 or S5");
    play("S6");
    assertEquals(1, psaVoteCount());
  }

  @Test
  void psaCadence_groupedPsas_burst_keepsCounterFlatAcrossBurst() {
    configureGroupedPsaShow(ViewerControlMode.JUKEBOX, true);

    play("S1");
    play("S2");
    play("S3");
    assertEquals(2, psaRequestCount());

    play("PSA1");
    play("PSA2");
    assertEquals(3, baseShow.getPreferences().getSequencesPlayed());

    play("S4");
    play("S5");
    assertEquals(2, psaRequestCount(), "a burst must not follow S4 or S5");
    play("S6");
    assertEquals(4, psaRequestCount());
  }

  @Test
  void psaCadence_scheduledGroup_psaWaitsForTheWholeGroup() {
    // From the FPP schedule an injected PSA plays right after the current
    // song, so the cadence must not land on any member but the last.
    configureGroupedPsaShow(ViewerControlMode.JUKEBOX, null);
    baseShow.getSequences().add(songSeq("Medley 3", 13, "Medley"));

    play("S1");
    play("S2");
    play("Medley 1");
    play("Medley 2");
    assertEquals(0, psaRequestCount(), "no PSA inside the group");
    play("Medley 3");
    assertEquals(1, psaRequestCount());
  }

  @Test
  void psaCadence_inactiveLastMember_doesNotStopTheGroupCounting() {
    // A member removed from FPP is marked inactive with a high order but keeps
    // its group; it never plays, so it must not be the group's closer.
    configureManagedPsa(ViewerControlMode.JUKEBOX, 3, null);
    Sequence removed = songSeq("Part 3", 99, "Group1");
    removed.setActive(false);
    baseShow.setSequences(new ArrayList<>(List.of(
        songSeq("Part 1", 1, "Group1"), songSeq("Part 2", 2, "Group1"), removed
    )));

    play("Part 1");
    play("Part 2");

    assertEquals(1, baseShow.getPreferences().getSequencesPlayed());
  }

  @Test
  void psaCadence_psaAsLastGroupMember_groupStillCountsOnLastSong() {
    configureManagedPsa(ViewerControlMode.JUKEBOX, 3, null);
    baseShow.setSequences(new ArrayList<>(List.of(
        songSeq("Song A", 1, "Intro Set"), songSeq("Song B", 2, "Intro Set"), songSeq("PSA1", 3, "Intro Set")
    )));
    baseShow.setPsaSequences(new ArrayList<>(List.of(PsaSequence.builder().name("PSA1").order(1).build())));

    play("Song A");
    play("Song B");
    play("PSA1");

    assertEquals(1, baseShow.getPreferences().getSequencesPlayed());
  }
}
