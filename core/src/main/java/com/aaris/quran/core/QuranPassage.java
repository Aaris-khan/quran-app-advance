package com.aaris.quran.core;

import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.function.Function;

/** A unique ordered span of original Arabic words. Never used to move the reader. */
public final class QuranPassage {
    public final int surah, first, last;
    public final boolean approximate;
    final int firstDoc, lastDoc;
    private final int start, end, change;
    private final boolean extraWord;

    private QuranPassage(Index index, int start, int end, int change, boolean extraWord) {
        this.start = start;
        this.end = end;
        this.change = change;
        this.extraWord = extraWord;
        approximate = change >= 0;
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

        QuranPassage find(List<String> query, Function<String, BitSet> postings) {
            int n = query.size();
            if (n < 3 || n > LongQuery.SHORT_TOKENS || docs.isEmpty()) return null;
            // A single substitution or dropped word cannot destroy both anchors.
            // Even a word absent from the index must occupy one of these two slots.
            int[] pivot = {-1, -1};
            BitSet[] rare = new BitSet[2];
            for (int i = 0; i < n; i++) {
                cancelled();
                BitSet hits = postings.apply(query.get(i));
                if (rare[0] == null || hits.cardinality() < rare[0].cardinality()) {
                    rare[1] = rare[0]; pivot[1] = pivot[0];
                    rare[0] = hits; pivot[0] = i;
                } else if (rare[1] == null || hits.cardinality() < rare[1].cardinality()) {
                    rare[1] = hits; pivot[1] = i;
                }
            }
            boolean repair = n >= 5;
            BitSet candidates = new BitSet();
            int total = starts[docs.size()];
            for (int p = 0; p < (repair ? 2 : 1); p++) {
                String anchor = query.get(pivot[p]);
                for (int d = rare[p].nextSetBit(0); d >= 0; d = rare[p].nextSetBit(d + 1)) {
                    cancelled();
                    for (int at = 0; at < words.get(d).size(); at++) {
                        if (!matches(d, at, anchor)) continue;
                        int pos = starts[d] + at - pivot[p];
                        int radius = repair ? 1 : 0;
                        for (int s = pos - radius; s <= pos + radius; s++)
                            if (s >= 0 && s + n - radius <= total) candidates.set(s);
                    }
                }
            }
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
            if (best == null || ambiguous || best.first == best.last && !best.approximate) return null;
            return best;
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
