/**
 * #229: whether FPP can play a sequence by playlist position.
 *
 * The plugin inserts PSAs, leaders and requests by playlist index. A sync
 * clears the index (to null) on every sequence that wasn't in that sync, and a
 * sequence synced without one gets -1. Either way the plugin queues it with no
 * usable index and FPP plays the first playlist item instead.
 *
 * This is the index check only. `active` is deliberately ignored: operators
 * switch it off to hide a sequence from viewers, which is common for PSAs and
 * leaders, and FPP can still play those. Same rule as SequencesList's bulk
 * activate and the viewer's sequence list.
 */
export const hasPlaylistIndex = (sequence) => Number.isInteger(sequence?.index) && sequence.index >= 0;

export const NOT_SYNCED_HINT =
  'Not in your last playlist sync, so it plays the first song instead. Add it to the synced playlist and run "Sync Playlists" in the FPP plugin.';

/**
 * Names (lower-cased) of sequences FPP can't play: no index, or not in the
 * show's sequence list at all. Matching is case-insensitive, like the server.
 */
export const unplayableNames = (names, sequences) => {
  const byName = new Map((sequences || []).map((s) => [String(s?.name || '').toLowerCase(), s]));
  return new Set(
    (names || [])
      .filter(Boolean)
      .map((n) => n.toLowerCase())
      .filter((n) => !hasPlaylistIndex(byName.get(n)))
  );
};
