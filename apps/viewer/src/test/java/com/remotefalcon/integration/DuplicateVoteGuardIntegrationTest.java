package com.remotefalcon.integration;

import com.remotefalcon.library.enums.LocationCheckMethod;
import com.remotefalcon.library.models.Preference;
import com.remotefalcon.library.models.Sequence;
import com.remotefalcon.library.models.SequenceGroup;
import com.remotefalcon.library.models.Stat;
import com.remotefalcon.library.models.Vote;
import com.remotefalcon.library.quarkus.entity.Show;
import com.remotefalcon.repository.ShowRepository;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.RestAssured;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * "One vote per viewer per round" must hold through the real vote flow, not
 * only against hand-seeded state.
 *
 * <p>Before this guard the check read the show, decided, then wrote, so
 * overlapping votes from one viewer all read "hasn't voted" and all counted
 * (a viewer cast 36 votes in 20 seconds on a production show). Overlapping
 * first votes for the same song also each pushed their own vote entry.
 */
@QuarkusTest
@QuarkusTestResource(MongoTestResource.class)
class DuplicateVoteGuardIntegrationTest {

  @Inject
  ShowRepository showRepository;

  private static final String SUBDOMAIN = "duplicate-vote-guard-test-show";
  private static final String IP = "2600:1700:aaaa:bbbb::1";
  private static final int PARALLEL = 10;

  @BeforeAll
  static void setup() {
    RestAssured.basePath = "/remote-falcon-viewer";
  }

  @BeforeEach
  void setUp() {
    showRepository.findByShowSubdomain(SUBDOMAIN).ifPresent(show -> showRepository.delete(show));
    showRepository.persist(createShow(true));
  }

  @AfterEach
  void tearDown() {
    showRepository.findByShowSubdomain(SUBDOMAIN).ifPresent(show -> showRepository.delete(show));
  }

  @Test
  @DisplayName("a second vote from the same IP in the same round is rejected")
  void sequentialRepeatIsRejected() {
    assertEquals("OK", vote("Jingle Bells", IP));
    assertEquals("ALREADY_VOTED", vote("Jingle Bells", IP));
    assertEquals("ALREADY_VOTED", vote("Silent Night", IP));

    Show show = reload();
    assertEquals(1, show.getVotes().size());
    assertEquals(1, show.getVotes().get(0).getVotes());
    assertEquals(List.of(IP), show.getVotes().get(0).getViewersVoted());
    assertEquals(1, show.getStats().getVoting().size());
  }

  // The guarded append filters on the target entry ($elemMatch) and on
  // votes.viewersVoted ($ne) at once; the positional $ must still land on the
  // target, not on an earlier entry that lists other voters.
  @Test
  @DisplayName("a guarded vote for a later entry is credited to that entry")
  void guardedAppendHitsTheTargetEntry() {
    assertEquals("OK", vote("Jingle Bells", "10.0.0.11"));
    assertEquals("OK", vote("Silent Night", "10.0.0.12"));
    assertEquals("OK", vote("Silent Night", "10.0.0.13"));

    Show show = reload();
    assertEquals(2, show.getVotes().size());
    Vote jingle = show.getVotes().stream().filter(v -> v.getSequence().getName().equals("Jingle Bells")).findFirst().orElseThrow();
    Vote silent = show.getVotes().stream().filter(v -> v.getSequence().getName().equals("Silent Night")).findFirst().orElseThrow();
    assertEquals(1, jingle.getVotes());
    assertEquals(List.of("10.0.0.11"), jingle.getViewersVoted());
    assertEquals(2, silent.getVotes());
    assertEquals(List.of("10.0.0.12", "10.0.0.13"), silent.getViewersVoted());
  }

  @Test
  @DisplayName("a stored entry whose name differs only in case still gets the vote")
  void caseOnlyRenameDoesNotSplitTheEntry() {
    Show seeded = reload();
    Sequence stored = new Sequence();
    stored.setName("jingle bells");
    stored.setDisplayName("jingle bells");
    seeded.getVotes().add(Vote.builder().sequence(stored).ownerVoted(false).votes(1)
        .viewersVoted(new ArrayList<>(List.of("10.0.0.21"))).lastVoteTime(java.time.LocalDateTime.now()).build());
    showRepository.update(seeded);

    assertEquals("OK", vote("Jingle Bells", "10.0.0.22"));

    Show show = reload();
    assertEquals(1, show.getVotes().size());
    assertEquals(2, show.getVotes().get(0).getVotes());
  }

  @Test
  @DisplayName("simultaneous votes from one IP count once")
  void concurrentVotesFromOneIpCountOnce() throws Exception {
    List<String> outcomes = runConcurrently(PARALLEL, i -> vote("Jingle Bells", IP));

    assertEquals(1, outcomes.stream().filter("OK"::equals).count(), "outcomes: " + outcomes);
    assertEquals(PARALLEL - 1, outcomes.stream().filter("ALREADY_VOTED"::equals).count(), "outcomes: " + outcomes);
    Show show = reload();
    assertEquals(1, show.getVotes().size(), "one vote entry");
    assertEquals(1, show.getVotes().get(0).getVotes());
    assertEquals(List.of(IP), show.getVotes().get(0).getViewersVoted());
    assertEquals(1, show.getStats().getVoting().size(), "one voting stat");
  }

  @Test
  @DisplayName("simultaneous first votes from different IPs share one entry")
  void concurrentFirstVotesShareOneEntry() throws Exception {
    List<String> outcomes = runConcurrently(PARALLEL, i -> vote("Silent Night", "10.20.30." + (i + 1)));

    assertTrue(outcomes.stream().allMatch("OK"::equals), "outcomes: " + outcomes);
    Show show = reload();
    assertEquals(1, show.getVotes().size(), "no duplicate entries for one song");
    Vote vote = show.getVotes().get(0);
    assertEquals(PARALLEL, vote.getVotes());
    assertEquals(PARALLEL, Set.copyOf(vote.getViewersVoted()).size());
    assertEquals(PARALLEL, show.getStats().getVoting().size());
  }

  @Test
  @DisplayName("simultaneous group votes from one IP count once")
  void concurrentGroupVotesFromOneIpCountOnce() throws Exception {
    List<String> outcomes = runConcurrently(PARALLEL, i -> vote("Christmas Classics", IP));

    assertEquals(1, outcomes.stream().filter("OK"::equals).count(), "outcomes: " + outcomes);
    Show show = reload();
    assertEquals(1, show.getVotes().size());
    assertEquals(1, show.getVotes().get(0).getVotes());
  }

  // Picking a winner removes its vote entry, IPs and all. pickedVoters keeps
  // those voters marked until the song change, or they could vote again in
  // the gap between the pick and the next song.
  @Test
  @DisplayName("a viewer whose vote already won this round can't vote again before the song changes")
  void pickedVoterIsRejected() {
    Show seeded = reload();
    seeded.setPickedVoters(new ArrayList<>(List.of(IP)));
    showRepository.update(seeded);

    assertEquals("ALREADY_VOTED", vote("Jingle Bells", IP));
    assertEquals("OK", vote("Jingle Bells", "10.20.30.40"));
    Show show = reload();
    assertEquals(1, show.getVotes().get(0).getVotes());
  }

  @Test
  @DisplayName("the write guard also blocks a picked voter the read missed")
  void pickedVoterBlockedByWriteGuard() throws Exception {
    Show seeded = reload();
    seeded.setPickedVoters(new ArrayList<>(List.of(IP)));
    showRepository.update(seeded);

    List<String> outcomes = runConcurrently(PARALLEL, i -> vote("Silent Night", IP));

    assertTrue(outcomes.stream().allMatch("ALREADY_VOTED"::equals), "outcomes: " + outcomes);
    assertTrue(reload().getVotes().isEmpty());
  }

  @Test
  @DisplayName("a voting-exempt IP still counts every vote, on one entry")
  void exemptIpCountsEveryVote() throws Exception {
    Show seeded = reload();
    seeded.getPreferences().setVotingExemptIps(new java.util.HashSet<>(Set.of(IP)));
    showRepository.update(seeded);

    List<String> outcomes = runConcurrently(PARALLEL, i -> vote("Jingle Bells", IP));

    assertTrue(outcomes.stream().allMatch("OK"::equals), "outcomes: " + outcomes);
    Show show = reload();
    assertEquals(1, show.getVotes().size());
    assertEquals(PARALLEL, show.getVotes().get(0).getVotes());
  }

  @Test
  @DisplayName("with the duplicate check off, simultaneous votes from one IP all count, on one entry")
  void checkOffCountsEveryVote() throws Exception {
    Show seeded = reload();
    seeded.getPreferences().setCheckIfVoted(false);
    showRepository.update(seeded);

    List<String> outcomes = runConcurrently(PARALLEL, i -> vote("Jingle Bells", IP));

    assertTrue(outcomes.stream().allMatch("OK"::equals), "outcomes: " + outcomes);
    Show show = reload();
    assertEquals(1, show.getVotes().size());
    assertEquals(PARALLEL, show.getVotes().get(0).getVotes());
  }

  // ---------------------------------------------------------------------------

  private interface IndexedCall {
    String call(int index);
  }

  private static List<String> runConcurrently(int n, IndexedCall call) throws Exception {
    ExecutorService pool = Executors.newFixedThreadPool(n);
    CountDownLatch start = new CountDownLatch(1);
    try {
      List<Future<String>> futures = new ArrayList<>();
      for (int i = 0; i < n; i++) {
        final int index = i;
        Callable<String> task = () -> {
          start.await();
          return call.call(index);
        };
        futures.add(pool.submit(task));
      }
      start.countDown();
      List<String> outcomes = new ArrayList<>();
      for (Future<String> f : futures) {
        outcomes.add(f.get());
      }
      return outcomes;
    } finally {
      pool.shutdownNow();
    }
  }

  /** "OK" on success, else the error code the client receives. */
  private static String vote(String name, String ip) {
    String body = """
        {"query":"mutation { voteForSequence(showSubdomain: \\"%s\\", name: \\"%s\\", latitude: 0, longitude: 0) }"}
        """.formatted(SUBDOMAIN, name);
    Response response = given()
        .contentType(ContentType.JSON)
        .header("CF-Connecting-IP", ip)
        .body(body)
        .when()
        .post("/graphql");
    Boolean ok = response.path("data.voteForSequence");
    if (Boolean.TRUE.equals(ok)) {
      return "OK";
    }
    String code = response.path("errors[0].extensions.message");
    return code == null ? "UNKNOWN" : code;
  }

  private Show reload() {
    return showRepository.findByShowSubdomain(SUBDOMAIN).orElseThrow();
  }

  private static Show createShow(boolean checkIfVoted) {
    Show show = new Show();
    show.setShowSubdomain(SUBDOMAIN);
    show.setShowName("Duplicate Vote Guard Test Show");
    show.setLastLoginIp("10.0.0.1");
    show.setPlayingNow("");
    show.setPlayingNext("");

    Preference preferences = new Preference();
    preferences.setCheckIfVoted(checkIfVoted);
    preferences.setLocationCheckMethod(LocationCheckMethod.NONE);
    preferences.setBlockedViewerIps(new java.util.HashSet<>());
    preferences.setVotingExemptIps(new java.util.HashSet<>());
    show.setPreferences(preferences);

    List<Sequence> sequences = new ArrayList<>();
    Sequence jingle = new Sequence();
    jingle.setName("Jingle Bells");
    jingle.setDisplayName("Jingle Bells");
    jingle.setOrder(1);
    jingle.setVisibilityCount(0);
    sequences.add(jingle);
    Sequence silent = new Sequence();
    silent.setName("Silent Night");
    silent.setDisplayName("Silent Night");
    silent.setOrder(2);
    silent.setVisibilityCount(0);
    sequences.add(silent);
    Sequence grouped = new Sequence();
    grouped.setName("Deck the Halls");
    grouped.setDisplayName("Deck the Halls");
    grouped.setOrder(3);
    grouped.setVisibilityCount(0);
    grouped.setGroup("Christmas Classics");
    sequences.add(grouped);
    show.setSequences(sequences);

    List<SequenceGroup> groups = new ArrayList<>();
    SequenceGroup group = new SequenceGroup();
    group.setName("Christmas Classics");
    group.setVisibilityCount(0);
    groups.add(group);
    show.setSequenceGroups(groups);

    show.setRequests(new ArrayList<>());
    show.setVotes(new ArrayList<>());
    show.setActiveViewers(new ArrayList<>());
    show.setPsaSequences(new ArrayList<>());

    Stat stats = new Stat();
    stats.setPage(new ArrayList<>());
    stats.setJukebox(new ArrayList<>());
    stats.setVoting(new ArrayList<>());
    show.setStats(stats);
    return show;
  }
}
