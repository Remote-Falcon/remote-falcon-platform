package com.remotefalcon.controlpanel.util;

import com.remotefalcon.library.documents.Show;
import com.remotefalcon.library.models.Request;
import com.remotefalcon.library.models.Vote;
import org.apache.commons.lang3.StringUtils;

import java.util.Objects;

/**
 * The PSA an owner picked with "Play next" that hasn't played yet (#212).
 *
 * <p>setNextPsaOverride queues the PSA straight away (a request marked
 * {@link #REQUEST_MARKER} in jukebox mode, a vote with ownerOverride in voting
 * mode) and clears {@code Show.nextPsaOverride} in the same call, so that field
 * can't tell the UI a PSA is pending. The queued row can: it stays until FPP
 * takes it or the owner cancels. The field still counts for the fallback path
 * that sets it when the PSA's sequence isn't FPP-synced.
 */
public final class PendingPsaOverride {

  /** Request.viewerRequested marker on an owner's "Play next" PSA. */
  public static final String REQUEST_MARKER = "OVERRIDE";

  private PendingPsaOverride() {
  }

  /** The pending override PSA's name, or null when nothing is pending. */
  public static String name(Show show) {
    if (show == null) {
      return null;
    }
    if (show.getRequests() != null) {
      String fromRequest = show.getRequests().stream()
          .filter(Objects::nonNull)
          .filter(request -> REQUEST_MARKER.equals(request.getViewerRequested()))
          .map(Request::getSequence)
          .filter(Objects::nonNull)
          .map(sequence -> sequence.getName())
          .filter(StringUtils::isNotBlank)
          .findFirst()
          .orElse(null);
      if (fromRequest != null) {
        return fromRequest;
      }
    }
    if (show.getVotes() != null) {
      String fromVote = show.getVotes().stream()
          .filter(Objects::nonNull)
          .filter(vote -> Boolean.TRUE.equals(vote.getOwnerOverride()))
          .map(Vote::getSequence)
          .filter(Objects::nonNull)
          .map(sequence -> sequence.getName())
          .filter(StringUtils::isNotBlank)
          .findFirst()
          .orElse(null);
      if (fromVote != null) {
        return fromVote;
      }
    }
    return StringUtils.isNotBlank(show.getNextPsaOverride()) ? show.getNextPsaOverride() : null;
  }
}
