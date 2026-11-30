package com.remotefalcon.plugins.api.integration;

import com.remotefalcon.library.enums.ViewerControlMode;
import com.remotefalcon.library.models.Preference;
import com.remotefalcon.library.models.Sequence;
import com.remotefalcon.library.models.Stat;
import com.remotefalcon.library.models.Vote;
import com.remotefalcon.library.quarkus.entity.Show;
import com.remotefalcon.plugins.api.context.ShowContext;
import com.remotefalcon.plugins.api.model.HighestVotedPlaylistResponse;
import com.remotefalcon.plugins.api.model.UpdateWhatsPlayingRequest;
import com.remotefalcon.plugins.api.repository.ShowRepository;
import com.remotefalcon.plugins.api.service.PluginService;
import io.quarkus.test.InjectMock;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.when;

/**
 * Picking a winner removes its vote entry, and with it the IPs of everyone who
 * voted for it. Without a record, those viewers could vote again in the gap
 * between the pick and the next song (the viewer's one-vote-per-round check
 * only saw the remaining entries). pickedVoters is that record: added on the
 * pick, cleared at the song change along with every entry's viewersVoted.
 */
@QuarkusTest
@QuarkusTestResource(MongoTestResource.class)
class PickedVotersIntegrationTest {

  private static final String TOKEN = "picked-voters-token";

  @Inject
  PluginService pluginService;

  @InjectMock
  ShowContext showContext;

  @Inject
  ShowRepository showRepository;

  @BeforeEach
  void clean() {
    showRepository.delete("showToken", TOKEN);
  }

  @AfterEach
  void tearDown() {
    showRepository.delete("showToken", TOKEN);
  }

  private static Sequence seq(String name) {
    return Sequence.builder().name(name).displayName(name).duration(180).visible(true).index(1).order(1)
        .active(true).visibilityCount(0).type("SEQUENCE").group("").build();
  }

  private static Vote vote(String name, int votes, String... voters) {
    return Vote.builder().sequence(seq(name)).votes(votes).lastVoteTime(LocalDateTime.now())
        .ownerVoted(false).viewersVoted(new ArrayList<>(List.of(voters))).build();
  }

  private Show show(boolean resetVotes, Vote... votes) {
    Show show = new Show();
    show.setShowToken(TOKEN);
    show.setShowSubdomain("picked-voters");
    show.setShowName("Picked Voters");
    show.setPlayingNow("");
    show.setPlayingNext("");
    show.setPlayingNextFromSchedule("");
    show.setPreferences(Preference.builder()
        .viewerControlMode(ViewerControlMode.VOTING)
        .viewerControlEnabled(true)
        .hideSequenceCount(0)
        .managePsa(false)
        .psaEnabled(false)
        .resetVotes(resetVotes)
        .sequencesPlayed(0)
        .build());
    show.setSequences(new ArrayList<>(List.of(seq("A"), seq("B"), seq("C"))));
    show.setSequenceGroups(new ArrayList<>());
    show.setRequests(new ArrayList<>());
    show.setVotes(new ArrayList<>(List.of(votes)));
    show.setPsaSequences(new ArrayList<>());
    show.setStats(Stat.builder().votingWin(new ArrayList<>()).build());
    showRepository.persist(show);
    return show;
  }

  private Show load() {
    return showRepository.findByShowToken(TOKEN).orElseThrow();
  }

  private void useSnapshot() {
    when(showContext.getShow()).thenReturn(load());
  }

  @Test
  void pickingAWinnerRecordsItsVoters() {
    show(false, vote("A", 3, "1.1.1.1", "2.2.2.2", "3.3.3.3"), vote("B", 1, "4.4.4.4"));
    useSnapshot();

    HighestVotedPlaylistResponse resp = pluginService.highestVotedPlaylist();

    assertEquals("A", resp.getWinningPlaylist());
    Show stored = load();
    assertEquals(Set.of("1.1.1.1", "2.2.2.2", "3.3.3.3"), Set.copyOf(stored.getPickedVoters()));
    // B's voter still has their entry, so isn't added.
    assertEquals(List.of("4.4.4.4"), stored.getVotes().get(0).getViewersVoted());
  }

  @Test
  void resetVotesRecordsEveryClearedVoter() {
    show(true, vote("A", 3, "1.1.1.1", "2.2.2.2"), vote("B", 1, "4.4.4.4"));
    useSnapshot();

    pluginService.highestVotedPlaylist();

    Show stored = load();
    assertEquals(0, stored.getVotes().size());
    assertEquals(Set.of("1.1.1.1", "2.2.2.2", "4.4.4.4"), Set.copyOf(stored.getPickedVoters()));
  }

  @Test
  void aSecondPickInTheSameRoundAddsToTheRecord() {
    show(false, vote("A", 3, "1.1.1.1"), vote("B", 2, "2.2.2.2"));
    useSnapshot();
    pluginService.highestVotedPlaylist();
    useSnapshot();
    pluginService.highestVotedPlaylist();

    assertEquals(Set.of("1.1.1.1", "2.2.2.2"), Set.copyOf(load().getPickedVoters()));
  }

  @Test
  void theSongChangeClearsTheRecord() {
    show(false, vote("A", 3, "1.1.1.1"), vote("B", 1, "4.4.4.4"));
    useSnapshot();
    pluginService.highestVotedPlaylist();
    assertEquals(List.of("1.1.1.1"), load().getPickedVoters());

    useSnapshot();
    UpdateWhatsPlayingRequest request = new UpdateWhatsPlayingRequest();
    request.setPlaylist("A");
    pluginService.updateWhatsPlaying(request);

    assertNull(load().getPickedVoters());
  }

  @Test
  void theShowStoppingClearsTheRecord() {
    show(false, vote("A", 3, "1.1.1.1"), vote("B", 1, "4.4.4.4"));
    useSnapshot();
    pluginService.highestVotedPlaylist();
    assertEquals(List.of("1.1.1.1"), load().getPickedVoters());

    // FPP reports nothing playing when the show stops.
    useSnapshot();
    UpdateWhatsPlayingRequest request = new UpdateWhatsPlayingRequest();
    request.setPlaylist("");
    pluginService.updateWhatsPlaying(request);

    assertNull(load().getPickedVoters());
  }

  @Test
  void resetAllVotesAndPurgeClearTheRecord() {
    show(false, vote("A", 3, "1.1.1.1"), vote("B", 1, "4.4.4.4"));
    useSnapshot();
    pluginService.highestVotedPlaylist();
    assertEquals(List.of("1.1.1.1"), load().getPickedVoters());
    useSnapshot();
    pluginService.resetAllVotes();
    assertNull(load().getPickedVoters());

    showRepository.delete("showToken", TOKEN);
    show(false, vote("A", 3, "1.1.1.1"), vote("B", 1, "4.4.4.4"));
    useSnapshot();
    pluginService.highestVotedPlaylist();
    assertEquals(List.of("1.1.1.1"), load().getPickedVoters());
    useSnapshot();
    pluginService.purgeQueue();
    assertNull(load().getPickedVoters());
  }
}
