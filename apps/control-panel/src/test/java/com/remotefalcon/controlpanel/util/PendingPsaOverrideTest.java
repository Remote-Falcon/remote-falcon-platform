package com.remotefalcon.controlpanel.util;

import com.remotefalcon.library.documents.Show;
import com.remotefalcon.library.models.Request;
import com.remotefalcon.library.models.Sequence;
import com.remotefalcon.library.models.Vote;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

// #212: setNextPsaOverride queues the PSA and clears nextPsaOverride in the
// same call, so the UI can't use that field as "pending". The queued row
// itself is the pending state, until FPP takes it or the owner cancels.
class PendingPsaOverrideTest {

  private static Sequence seq(String name) {
    return Sequence.builder().name(name).build();
  }

  @Test
  void jukebox_overrideMarkedRequestIsPending() {
    Show show = Show.builder()
        .requests(new ArrayList<>(List.of(
            Request.builder().sequence(seq("Carol")).position(1).viewerRequested("203.0.113.9").build(),
            Request.builder().sequence(seq("Donation PSA")).position(0).viewerRequested("OVERRIDE").build())))
        .build();

    assertThat(PendingPsaOverride.name(show)).isEqualTo("Donation PSA");
  }

  @Test
  void voting_ownerOverrideVoteIsPending() {
    Show show = Show.builder()
        .votes(new ArrayList<>(List.of(
            Vote.builder().sequence(seq("Carol")).votes(3).build(),
            Vote.builder().sequence(seq("Donation PSA")).ownerOverride(true).build())))
        .build();

    assertThat(PendingPsaOverride.name(show)).isEqualTo("Donation PSA");
  }

  @Test
  void safetyNetFieldStillCountsAsPending() {
    // setNextPsaOverride falls back to setting the field when the PSA's
    // sequence isn't FPP-synced; the plugin clears it on its next tick.
    Show show = Show.builder().nextPsaOverride("Donation PSA").build();

    assertThat(PendingPsaOverride.name(show)).isEqualTo("Donation PSA");
  }

  @Test
  void ordinaryRequestsAndVotesAreNotPending() {
    Show show = Show.builder()
        .requests(new ArrayList<>(List.of(
            Request.builder().sequence(seq("Carol")).viewerRequested("203.0.113.9").build(),
            Request.builder().sequence(seq("Welcome")).viewerRequested("PSA").build())))
        .votes(new ArrayList<>(List.of(
            Vote.builder().sequence(seq("Carol")).ownerOverride(false).build())))
        .build();

    assertThat(PendingPsaOverride.name(show)).isNull();
  }

  @Test
  void emptyShowHasNothingPending() {
    assertThat(PendingPsaOverride.name(Show.builder().build())).isNull();
    assertThat(PendingPsaOverride.name(null)).isNull();
  }
}
