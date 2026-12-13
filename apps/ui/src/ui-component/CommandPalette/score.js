// Palette search ranking. Kept apart from the component so it can be unit
// tested without importing the app.

export const score = (label, query) => {
  if (!query) return 1;
  const lowerLabel = label.toLowerCase();
  const lowerQuery = query.toLowerCase();
  if (lowerLabel === lowerQuery) return 100;
  if (lowerLabel.startsWith(lowerQuery)) return 50;
  const idx = lowerLabel.indexOf(lowerQuery);
  if (idx >= 0) return 10 - idx * 0.1;
  // Fallback: every query char appears in order somewhere in label
  let li = 0;
  for (let qi = 0; qi < lowerQuery.length; qi += 1) {
    li = lowerLabel.indexOf(lowerQuery[qi], li);
    if (li === -1) return 0;
    li += 1;
  }
  return 1;
};

// A keyword hit ranks below the same hit on the label. Fuzzy (in-order
// letters) matching only counts on labels: across a list of keywords it
// matches almost any query.
export const scoreCommand = (cmd, query) => {
  const labelScore = score(cmd.label, query);
  if (!query || !cmd.keywords) return labelScore;
  const keywordScore = Math.max(
    0,
    ...cmd.keywords.map((kw) => {
      const s = score(kw, query);
      return s > 1 ? s / 2 : 0;
    })
  );
  return Math.max(labelScore, keywordScore);
};
