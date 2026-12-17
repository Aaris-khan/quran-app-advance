package com.aaris.quran.core;

import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.function.Function;

/** A unique ordered span of original Arabic words. Never used to move the reader. */
public final class QuranPassage {
    public final int surah, first, last;
    public final boolean approximate, spacingRepaired;
    public final int spacingChanges;
    final int firstDoc, lastDoc;
    private final int start, end, change;
    private final boolean extraWord;

    private QuranPassage(Index index, int start, int end, int change, boolean extraWord) {
        this(index, start, end, change, extraWord, 0);
    }

    private QuranPassage(Index index, int start, int end, int change, boolean extraWord, int spacing) {
        this.start = start;
        this.end = end;
        this.change = change;
        this.extraWord = extraWord;
        spacingChanges = spacing;
        spacingRepaired = spacing > 0;
        approximate = spacingRepaired || change >= 0;
        firstDoc = index.document(start);
        lastDoc = index.document(end - 1);
        Ayah opening = index.docs.get(firstDoc).ayah;
        surah = opening.surah;
        first = opening.number;
        last = index.docs.get(lastDoc).ayah.number;
    }

    public boolean contains(Ayah ayah) {
        return ayah.surah == surah && ayah.number >= first && ayah.number <= last;
    }

    public String reference() {
        return surah + ":" + first + (last == first ? "" : "–" + last);
    }

    TextMatch match(Index index, List<String> spoken) {
        if (spacingRepaired) return TextMatch.orderedPassage(end - start, end - start, 0).withSpacingRepair();
        int q = 0, exact = 0, matched = 0;
        for (int d = firstDoc; d <= lastDoc; d++) {
            int from = Math.max(start, index.starts[d]), to = Math.min(end, index.starts[d + 1]);
            for (int pos = from; pos < to; pos++) {
                if (pos == change) {
                    if (extraWord) q++;
                    else {
                        if (end - start == spoken.size()) q++;
                        continue;
                    }
                }
                matched++;
                if (index.words.get(d).get(pos - index.starts[d]).equals(spoken.get(q++))) exact++;
            }
        }
        return TextMatch.orderedPassage(matched, Math.max(spoken.size(), end - start), exact);
    }

    // Each card gets only its own source evidence. Never highlight an inferred word.
    String evidence(Index index, int doc) {
        int from = Math.max(start, index.starts[doc]), to = Math.min(end, index.starts[doc + 1]);
        if (change >= from && change < to && !extraWord) {
            if (change - from >= to - change - 1) to = change;
            else from = change + 1;
        }
        return String.join(" ", index.words.get(doc).subList(from - index.starts[doc], to - index.starts[doc]));
    }

    /** Share the search engine's existing tokens and postings. Store just one offset per ayah. */
    static final class Index {
        private final List<SearchEngine.Document> docs;
        private final List<List<String>> words;
        private final List<String[]> alif;
        private final int[] starts;
        private static final int MAX_STARTS = 4096;

        Index(List<SearchEngine.Document> docs, List<List<String>> words, List<String[]> alif) {
            this.docs = docs;
            this.words = words;
            this.alif = alif;
            starts = new int[docs.size() + 1];
            for (int d = 0; d < docs.size(); d++) starts[d + 1] = starts[d] + words.get(d).size();
        }

        private int document(int pos) {
            int low = 0, high = docs.size();
            while (low + 1 < high) {
                int mid = (low + high) >>> 1;
                if (starts[mid] <= pos) low = mid;
                else high = mid;
            }
            return low;
        }

        private boolean matches(int d, int offset, String word) {
            return words.get(d).get(offset).equals(word)
                    || alif.get(d) != null && word.equals(alif.get(d)[offset]);
        }

        private boolean consecutive(int d) {
            if (d < 0 || d + 1 >= docs.size() || starts[d + 1] == starts[d + 2]) return false;
            Ayah a = docs.get(d).ayah, b = docs.get(d + 1).ayah;
            return a.surah == b.surah && a.number + 1 == b.number && a.ordinal + 1 == b.ordinal;
        }

        QuranPassage find(List<String> query, Function<String, BitSet> postings, boolean exactOnly) {
            int n = query.size();
            if (n < 3 || n > LongQuery.SHORT_TOKENS || docs.isEmpty()) return null;
            // A single substitution or dropped word cannot destroy both anchors.
            // Even a word absent from the index must occupy one of these two slots.
            BitSet[] hits = new BitSet[n];
            int[] counts = new int[n];
            int first = -1, second = -1;
            for (int i = 0; i < n; i++) {
                cancelled();
                hits[i] = postings.apply(query.get(i));
                counts[i] = hits[i].cardinality();
                if (exactOnly && counts[i] == 0) return null;
                if (first < 0 || counts[i] < counts[first]) {
                    second = first;
                    first = i;
                } else if (second < 0 || counts[i] < counts[second]) second = i;
            }
            boolean repair = !exactOnly && n >= 5;
            BitSet candidates = new BitSet();
            int total = starts[docs.size()];
            addStarts(candidates, query, first, hits[first], repair ? 1 : 0);
            if (repair) addStarts(candidates, query, second, hits[second], 1);
            // Never infer uniqueness from a truncated set of locations.
            if (candidates.cardinality() > MAX_STARTS) return null;
            QuranPassage best = null;
            boolean ambiguous = false;
            for (int s = candidates.nextSetBit(0); s >= 0; s = candidates.nextSetBit(s + 1)) {
                cancelled();
                int prefix = literal(query, 0, s);
                if (prefix == n) {
                    if (best != null && !best.approximate) return null;
                    best = new QuranPassage(this, s, s + n, -1, false);
                    ambiguous = false;
                    continue;
                }
                if (!repair || prefix == 0 || prefix == n - 1 || best != null && !best.approximate) continue;
                // One internal mismatch only. A protected particle can neither be
                // inserted, substituted nor silently dropped in either direction.
                int change = s + prefix;
                if (change >= total) continue;
                int d = document(change);
                if (starts[d] == change && !consecutive(d - 1)) continue;
                boolean sourceProtected = ArabicPassage.protectedWord(words.get(d).get(change - starts[d]));
                boolean spokenProtected = ArabicPassage.protectedWord(query.get(prefix));
                for (int delta = -1; delta <= 1; delta++) {
                    // -1 extra spoken word, 0 substitution, +1 missed source word
                    if (delta >= 0 && sourceProtected || delta <= 0 && spokenProtected) continue;
                    // A repeated boundary word might belong to either verse.
                    // Keep the separate fragment witnesses instead of inventing an omission.
                    if (delta > 0 && starts[d] == change && matches(d, 0, query.get(prefix - 1))) continue;
                    int next = change + (delta < 0 ? 0 : 1);
                    if (next >= total || next == starts[d + 1] && !consecutive(d)) continue;
                    int q = prefix + (delta > 0 ? 0 : 1);
                    if (literal(query, q, next) != n) continue;
                    // A one-word ayah with no direct evidence must not be claimed.
                    if (delta >= 0 && words.get(d).size() == 1) continue;
                    if (best != null) ambiguous = true;
                    else best = new QuranPassage(this, s, s + n + delta, change, delta < 0);
                }
            }
            if (best != null && !best.approximate) return best.first == best.last ? null : best;
            if (exactOnly || n < 4) return null;
            // A single space change affects up to two adjacent query words.
            // At least one of two nonadjacent pivots must still be literal.
            // Reuse the postings and candidate set whenever possible.
            int other = second;
            if (Math.abs(first - other) == 1) {
                other = -1;
                for (int i = 0; i < n; i++) {
                    if (Math.abs(i - first) >= 2 && (other < 0 || counts[i] < counts[other])) other = i;
                }
            }
            if (!repair || other != second) {
                candidates.clear();
                addStarts(candidates, query, first, hits[first], 1);
                addStarts(candidates, query, other, hits[other], 1);
                if (candidates.cardinality() > MAX_STARTS) return null;
            }
            SpacingSearch spacing = new SpacingSearch(query);
            spacing.scan(candidates, 1);
            if (spacing.rejected) return null;
            if (spacing.found != null) return spacing.passage();
            if (n >= 5 && !ambiguous) {
                // Two independent spacing errors can disrupt four tokens. Three
                // non-neighboring pivots guarantee at least one literal witness.
                // Reject a broad candidate set instead of proving a false unique hit.
                candidates.clear();
                for (int pivot : spacingPivots(counts)) {
                    addStarts(candidates, query, pivot, hits[pivot], 2);
                    if (candidates.cardinality() > MAX_STARTS) return best;
                }
                spacing.scan(candidates, 2);
                if (spacing.rejected) return null;
                if (spacing.found != null) {
                    if (best != null && (best.start != spacing.found.start || best.end != spacing.found.end))
                        return null;
                    return spacing.passage();
                }
            }
            return ambiguous ? null : best;
        }

        /** Minimum total posting count for a separated triple, in linear time. */
        private static int[] spacingPivots(int[] counts) {
            int n = counts.length;
            int[] suffix = new int[n];
            suffix[n - 1] = n - 1;
            for (int i = n - 2; i >= 0; i--)
                suffix[i] = counts[i] <= counts[suffix[i + 1]] ? i : suffix[i + 1];
            int[] result = new int[3];
            int left = 0, best = Integer.MAX_VALUE;
            for (int i = 2; i < n - 2; i++) {
                if (counts[i - 2] < counts[left]) left = i - 2;
                int right = suffix[i + 2], cost = counts[left] + counts[i] + counts[right];
                if (cost < best) {
                    result[0] = left;
                    result[1] = i;
                    result[2] = right;
                    best = cost;
                }
            }
            return result;
        }

        /** No edit distance here. Between repairs every source word must match in order. */
        private final class SpacingSearch {
            final List<String> query;
            QuranPassage found;
            boolean rejected;
            int edits;

            SpacingSearch(List<String> query) { this.query = query; }

            QuranPassage passage() {
                // A split inside a single ayah also defeats uniqueness.
                return found.first == found.last ? null : found;
            }

            void scan(BitSet candidates, int repairs) {
                edits = repairs;
                for (int s = candidates.nextSetBit(0); s >= 0 && !rejected; s = candidates.nextSetBit(s + 1)) {
                    cancelled();
                    int prefix = literal(query, 0, s);
                    if (prefix < query.size()) trySpace(s, prefix, s + prefix, 0, repairs, false);
                }
            }

            private void trySpace(int start, int q, int pos, int changed, int remaining, boolean guarded) {
                for (int delta = -1; delta <= 1 && !rejected; delta++) {
                    int supplied = delta > 0 ? 1 : 2;
                    int altered = changed + supplied;
                    // At least two intact words for one repair and three for two.
                    if (query.size() - altered < edits + 1) continue;
                    Spacing check = seam(query, start, q, pos, delta);
                    if (check == Spacing.NONE) continue;
                    boolean protectedRun = guarded || check == Spacing.PROTECTED;
                    int next = pos + supplied + delta;
                    int suffix = literal(query, q + supplied, next);
                    int end = next + suffix - q - supplied;
                    if (remaining > 1) {
                        if (suffix < query.size()) trySpace(start, suffix, end, altered, 1, protectedRun);
                    } else if (suffix == query.size() && end - start >= 4) {
                        // Never merge away a particle, even if a second source
                        // could explain it as an unrelated extra word.
                        if (protectedRun || found != null) rejected = true;
                        else found = new QuranPassage(Index.this, start, end, -1, false, edits);
                    }
                }
            }
        }

        private void addStarts(BitSet out, List<String> query, int pivot, BitSet hits, int radius) {
            int total = starts[docs.size()];
            String anchor = query.get(pivot);
            for (int d = hits.nextSetBit(0); d >= 0; d = hits.nextSetBit(d + 1)) {
                cancelled();
                for (int at = 0; at < words.get(d).size(); at++) {
                    if (!matches(d, at, anchor)) continue;
                    int pos = starts[d] + at - pivot;
                    for (int s = pos - radius; s <= pos + radius; s++)
                        if (s >= 0 && s + query.size() - radius <= total) out.set(s);
                }
            }
        }

        private enum Spacing { NONE, PROTECTED, VERIFIED }

        // -1 merges two input fragments, +1 splits a compound, 0 moves one
        // space. At least two other whole words must survive. No sound repairs,
        // substitutions, dropped negatives or inferred letters inside the seam.
        private Spacing seam(List<String> query, int start, int prefix, int pos, int delta) {
            int supplied = delta > 0 ? 1 : 2, original = supplied + delta;
            int n = query.size(), next = pos + original;
            if (prefix + supplied > n || next > starts[docs.size()]) return Spacing.NONE;
            String typed = query.get(prefix);
            boolean guarded = ArabicPassage.protectedWord(typed);
            if (supplied == 2) {
                String right = query.get(prefix + 1);
                guarded |= ArabicPassage.protectedWord(right);
                typed += right;
            }
            if (typed.length() < 4 || typed.length() > WordSpacing.MAX_WORD_CHARACTERS) return Spacing.NONE;
            int d = document(pos);
            if (pos > start && starts[d] == pos && !consecutive(d - 1)) return Spacing.NONE;
            int leftDoc = d, offset = pos - starts[d];
            String left = words.get(d).get(offset);
            guarded |= ArabicPassage.protectedWord(left);
            if (original == 1) {
                if (!matches(d, offset, typed)) return Spacing.NONE;
            } else {
                if (pos + 1 == starts[d + 1]) {
                    if (!consecutive(d)) return Spacing.NONE;
                    d++;
                }
                int right = pos + 1 - starts[d];
                guarded |= ArabicPassage.protectedWord(words.get(d).get(right));
                if (!joined(typed, left, d, right)) {
                    String[] expanded = alif.get(leftDoc);
                    if (expanded == null || !joined(typed, expanded[offset], d, right)) return Spacing.NONE;
                }
            }
            if (prefix + supplied < n && next == starts[d + 1] && !consecutive(d)) return Spacing.NONE;
            return guarded ? Spacing.PROTECTED : Spacing.VERIFIED;
        }

        private boolean joined(String typed, String left, int d, int right) {
            return left != null && typed.length() > left.length() && typed.startsWith(left)
                    && matches(d, right, typed.substring(left.length()));
        }

        /** First unmatched query index. An empty source row or a coordinate gap stops the run. */
        private int literal(List<String> query, int q, int pos) {
            int d = document(pos);
            while (q < query.size()) {
                if (pos == starts[d + 1]) {
                    if (!consecutive(d)) break;
                    d++;
                }
                if (!matches(d, pos - starts[d], query.get(q))) break;
                q++;
                pos++;
            }
            return q;
        }

        private static void cancelled() {
            if (Thread.currentThread().isInterrupted()) throw new CancellationException();
        }
    }
}
