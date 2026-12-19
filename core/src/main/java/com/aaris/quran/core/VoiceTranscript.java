package com.aaris.quran.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * Bounded recognized text. Partials replace an utterance; a final commits it once.
 * Text is never rewritten as scripture, translated, or corrected against search results.
 */
public final class VoiceTranscript {
    public static final int MAX_ALTERNATIVES = 5;
    public static final int SEARCH_TOKENS = 24;
    public static final int DISPLAY_TOKENS = 48;
    public static final int SEARCH_CHARS = 1024;
    public static final int DISPLAY_CHARS = 2048;
    /** One attested adjacent negative may extend a rolling window by at most one token/33 chars. */
    public static final int NEGATION_CONTEXT_CHARS = 32;
    private static final long CONTEXT_GAP_MS = 5000;
    private static final int MAX_INPUT_CHARS = 8192;

    /** Identifies an unedited sequence of growing reader callbacks, even
     * after the first words have left the display. No transcript is stored
     * in the marker or added to the search window. */
    static final class ReaderProgress {
        final long start;
        final int size;
        ReaderProgress(long start, int size) { this.start = start; this.size = size; }
    }

    public static final class Update {
        /** Bounded rolling text, with one small adjacent-negation allowance. A long gap starts a fresh phrase. */
        public final String displayText;
        /** Up to five bounded combinations of provider-supplied recent alternatives, for search only. */
        public final List<String> hypotheses;
        /** Search can use the entire retained Arabic phrase, while reader alignment stays bounded. */
        public final List<String> searchHypotheses;
        /** Previous primary context plus current alternatives; use this list for reader alignment and continuity proof. */
        public final List<String> primaryContextHypotheses;
        /** Current utterance alternatives, useful when context has changed. */
        public final List<String> utteranceHypotheses;
        public final boolean isFinal;
        public final long utteranceId;
        /** Monotonic on this transcript owner, including across reset; not a confidence value. */
        public final long revision;
        /** Final state may change without new ordered retrieval text. The final still reaches the UI. */
        public final boolean retrievalChanged;
        /** Previous committed endpoint, frozen when this utterance began; -1 after a reset or context gap. */
        public final long previousUtteranceId;
        /** The previous endpoint's actual primary, never a retrieval alternative or inferred source text. */
        public final String previousPrimaryText;
        /** A clipped endpoint cannot certify an exact source boundary even if its retained tail matches. */
        public final boolean primaryTextTruncated, previousPrimaryTextTruncated;
        /** True when the primary rolling search window has omitted any spoken history in this phrase. */
        public final boolean primaryContextTruncated;
        final ReaderProgress progress;
        private final ReaderProgress previousProgress;

        /** Only literal additions after an already accepted primary. An edit,
         * silence gap, missing endpoint or overlong input breaks the chain. */
        List<String> appendedSince(ReaderProgress before) {
            if (before == null || progress == null || utteranceHypotheses.size() != 1) return null;
            int count;
            if (progress.start == before.start) count = progress.size - before.size;
            else if (previousProgress != null && previousProgress.start == before.start
                    && previousProgress.size == before.size) count = progress.size;
            else return null;
            if (count < 1 || count > SEARCH_TOKENS) return null;
            List<String> retained = tokens(utteranceHypotheses.get(0));
            if (count > retained.size()) return null;
            List<String> added = TextMatch.tokens(join(retained.subList(retained.size() - count, retained.size())));
            return added.size() == count ? added : null;
        }

        private Update(String displayText, List<String> hypotheses, List<String> searchQueries, List<String> primaryContextHypotheses, List<String> utteranceHypotheses,
                boolean isFinal, long utteranceId, long revision, boolean retrievalChanged,
                long previousUtteranceId, String previousPrimaryText, boolean primaryTextTruncated,
                boolean previousPrimaryTextTruncated, boolean primaryContextTruncated,
                ReaderProgress progress, ReaderProgress previousProgress) {
            this.displayText = displayText;
            this.hypotheses = Collections.unmodifiableList(hypotheses);
            this.searchHypotheses = Collections.unmodifiableList(searchQueries);
            this.primaryContextHypotheses = Collections.unmodifiableList(primaryContextHypotheses);
            this.utteranceHypotheses = Collections.unmodifiableList(utteranceHypotheses);
            this.isFinal = isFinal;
            this.utteranceId = utteranceId;
            this.revision = revision;
            this.retrievalChanged = retrievalChanged;
            this.previousUtteranceId = previousUtteranceId;
            this.previousPrimaryText = previousPrimaryText;
            this.primaryTextTruncated = primaryTextTruncated;
            this.previousPrimaryTextTruncated = previousPrimaryTextTruncated;
            this.primaryContextTruncated = primaryContextTruncated;
            this.progress = progress;
            this.previousProgress = previousProgress;
        }
    }

    private List<String> committed = new ArrayList<>(), prefix = new ArrayList<>();
    private List<List<String>> committedAlternatives = new ArrayList<>(), prefixAlternatives = new ArrayList<>();
    private long currentId = -1, lastFinalAt = Long.MIN_VALUE;
    private long observedId = -1, discardedThroughId = -1, revision;
    private long lastFinalId = -1, prefixFinalId = -1;
    private String lastFinalPrimary = "", prefixFinalPrimary = "";
    private boolean lastFinalTruncated, prefixFinalTruncated, committedTruncated, prefixTruncated;
    private boolean finalized;
    private UnifiedQuery completedSearchReference;
    private String lastSignature = "";
    private List<String> lastQueries = Collections.emptyList();
    private List<String> readerWords = Collections.emptyList();
    private ReaderProgress readerProgress, finalProgress, prefixProgress;

    public void reset() {
        committed.clear(); prefix.clear(); committedAlternatives.clear(); prefixAlternatives.clear(); currentId = -1;
        observedId = discardedThroughId = -1; lastQueries = Collections.emptyList();
        lastFinalAt = Long.MIN_VALUE; finalized = false; lastSignature = ""; completedSearchReference = null;
        lastFinalId = prefixFinalId = -1; lastFinalPrimary = prefixFinalPrimary = "";
        lastFinalTruncated = prefixFinalTruncated = committedTruncated = prefixTruncated = false;
        readerWords = Collections.emptyList();
        readerProgress = finalProgress = prefixProgress = null;
    }

    /** Null means an empty, duplicate, finalized, or stale callback caused no change. */
    public Update accept(long utteranceId, List<String> alternatives, boolean isFinal, long now) {
        return accept(utteranceId, alternatives, isFinal, now, false);
    }

    /** Reader callbacks preserve endpoint evidence, without planning multilingual retrieval. */
    public Update acceptReader(long utteranceId, List<String> alternatives, boolean isFinal, long now) {
        return accept(utteranceId, alternatives, isFinal, now, true);
    }

    private Update accept(long utteranceId, List<String> alternatives, boolean isFinal, long now, boolean reader) {
        if (utteranceId < 0 || utteranceId < observedId || utteranceId <= discardedThroughId) return null;
        observedId = utteranceId;
        if (alternatives == null || utteranceId == currentId && finalized) return null;
        LinkedHashSet<String> clean = new LinkedHashSet<>();
        int inspected = 0;
        boolean primaryTruncated = false;
        List<String> input = Collections.emptyList();
        for (String alternative : alternatives) {
            if (++inspected > 32) break;
            BoundedUtterance bounded = boundedUtterance(alternative);
            if (!bounded.text.isEmpty()) {
                if (clean.isEmpty()) {
                    primaryTruncated = bounded.truncated;
                    if (reader && alternative.length() <= MAX_INPUT_CHARS) input = bounded.input;
                }
                clean.add(bounded.text);
            }
            if (clean.size() == MAX_ALTERNATIVES) break;
        }
        if (clean.isEmpty()) return null;
        // Empty provider callbacks fence stale ids, but never capture a context prefix.
        // Only actual speech determines whether a long pause starts a fresh query.
        if (utteranceId != currentId) {
            if (lastFinalAt != Long.MIN_VALUE && (now < lastFinalAt || now - lastFinalAt > CONTEXT_GAP_MS)) {
                committed.clear(); committedAlternatives.clear();
                completedSearchReference = null;
                committedTruncated = false;
                lastFinalId = -1; lastFinalPrimary = ""; lastFinalTruncated = false;
            }
            prefix = new ArrayList<>(committed);
            prefixAlternatives = new ArrayList<>(committedAlternatives);
            prefixTruncated = committedTruncated;
            prefixFinalId = lastFinalId; prefixFinalPrimary = lastFinalPrimary; prefixFinalTruncated = lastFinalTruncated;
            prefixProgress = prefixFinalId < 0 ? null : finalProgress;
            readerProgress = null;
            readerWords = Collections.emptyList();
            currentId = utteranceId;
            finalized = false;
            lastSignature = "";
        }
        String signature = (isFinal ? "F\n" : "P\n") + (primaryTruncated ? "T\n" : "U\n") + String.join("\n", clean);
        if (signature.equals(lastSignature) && readerWords.equals(input)) return null;
        boolean appended = readerProgress != null && input.size() >= readerWords.size()
                && input.subList(0, readerWords.size()).equals(readerWords);
        readerProgress = input.isEmpty() ? null : new ReaderProgress(
                appended ? readerProgress.start : revision + 1, input.size());
        readerWords = isFinal ? Collections.emptyList() : input;
        lastSignature = signature;
        ArrayList<String> utterances = new ArrayList<>(clean);
        // Re-evaluate on each revision. A provider may change an unrelated partial
        // to the last part of a spoken number, or correct it in the other direction.
        boolean fresh = !reader && completedSearchReference != null
                && (primaryTruncated || !continuesReference(utterances.get(0)));
        List<String> prior = fresh ? Collections.emptyList() : prefix;
        LinkedHashSet<String> primaryQueries = new LinkedHashSet<>();
        List<String> best = null;
        for (String text : utterances) {
            List<String> combined = stitch(prior, tokens(text));
            if (best == null) best = combined;
            primaryQueries.add(join(boundedTail(combined, SEARCH_TOKENS, SEARCH_CHARS)));
        }
        if (best == null) return null;
        List<String> primaryHistory = new ArrayList<>(prior);
        primaryHistory.addAll(tokens(utterances.get(0)));
        boolean contextTruncated = prefixTruncated || primaryTruncated
                || !primaryHistory.equals(boundedTail(primaryHistory, SEARCH_TOKENS, SEARCH_CHARS));
        String display = join(boundedTail(best, DISPLAY_TOKENS, DISPLAY_CHARS));
        // Search combines alternatives from multiple endpoints. Following
        // uses only the actual preceding primary and current alternatives.
        List<List<String>> beam = reader ? new ArrayList<>()
                : extendBeam(fresh ? Collections.emptyList() : prefixAlternatives, utterances);
        ArrayList<String> retrieval = reader ? new ArrayList<>(primaryQueries) : new ArrayList<>();
        ArrayList<String> searchQueries = reader ? retrieval : new ArrayList<>();
        for (List<String> context : beam) {
            String tail = join(boundedTail(context, SEARCH_TOKENS, SEARCH_CHARS));
            if (!retrieval.contains(tail)) retrieval.add(tail);
            searchQueries.add(searchText(context, tail));
        }
        if (isFinal) {
            completedSearchReference = null;
            committed = boundedTail(best, DISPLAY_TOKENS, DISPLAY_CHARS);
            committedTruncated = prefixTruncated || primaryTruncated || !primaryHistory.equals(committed);
            committedAlternatives = beam;
            lastFinalAt = now;
            lastFinalId = utteranceId; lastFinalPrimary = utterances.get(0); lastFinalTruncated = primaryTruncated;
            finalProgress = readerProgress;
            finalized = true;
        }
        boolean changed = !searchQueries.equals(lastQueries);
        lastQueries = new ArrayList<>(searchQueries);
        return new Update(display, retrieval, searchQueries, new ArrayList<>(primaryQueries), utterances, isFinal, utteranceId, ++revision, changed,
                fresh ? -1 : prefixFinalId, fresh ? "" : prefixFinalPrimary, primaryTruncated,
                !fresh && prefixFinalTruncated, contextTruncated, readerProgress, fresh ? null : prefixProgress);
    }

    /** Only the search owner can mark a completed lookup. Reader continuity is unchanged. */
    public void markSearchReference(Update update, int scope) {
        if (!update.isFinal || update.revision != revision || update.utteranceId != currentId
                || update.primaryContextTruncated || update.hypotheses.isEmpty()) return;
        String primary = update.hypotheses.get(0);
        // Two single digits can still be the beginning of a spaced Hadith number.
        if (primary.matches("\\p{Nd} \\p{Nd}")) return;
        UnifiedQuery query = UnifiedQuery.parse(primary, scope);
        if (query.quran && query.quranReference.isValid()
                || query.hadith && query.hadithQuery.collectionId != null
                    && !query.hadithQuery.corrected && query.hadithQuery.isReference()) {
            completedSearchReference = query;
        }
    }

    private boolean continuesReference(String next) {
        String combined = join(prefix) + " " + next;
        if (completedSearchReference.quran) {
            // "सूरह दो आयत दो सौ" + "पचपन" is still one coordinate. Preserve
            // out-of-range continuations too, so the editor can explain the error.
            QuranReference coordinate = QuranReference.parse(combined);
            return coordinate.surah == completedSearchReference.quranReference.surah && coordinate.ayah > 0;
        }
        // A complete cardinal can still grow, e.g. "पाँच सौ" + "छप्पन".
        // Require the full, unchanged book and its exact number grammar again.
        if (combined.length() > QuranReference.MAX_CHARS) return false;
        HadithQuery hadith = HadithQuery.parse(combined);
        return hadith.isReference() && !hadith.corrected
                && !hadith.number.equals(completedSearchReference.hadithQuery.number)
                && completedSearchReference.hadithQuery.collectionId.equals(hadith.collectionId);
    }

    /** No final result means provisional words must not leak into the next utterance. */
    public void discardPartial(long utteranceId) {
        if (utteranceId < 0 || utteranceId < observedId) return;
        observedId = utteranceId; discardedThroughId = Math.max(discardedThroughId, utteranceId);
        if (utteranceId == currentId && !finalized) {
            finalized = true;
            lastSignature = "";
            readerWords = Collections.emptyList();
            readerProgress = null;
        }
    }

    /** A source-preserving tail for follow/search callers; never clips an adjacent negative away. */
    public static String trailingQuery(String text, int maxWords) {
        int limit = Math.max(1, Math.min(SEARCH_TOKENS, maxWords));
        return join(boundedTail(tokens(text), limit, SEARCH_CHARS));
    }

    /** Shared provider-candidate identity: whitespace and display bounds match accept(). */
    public static String boundedDisplayText(String text) {
        return boundedUtterance(text).text;
    }

    private static final class BoundedUtterance {
        final String text;
        final boolean truncated;
        final List<String> input;
        BoundedUtterance(String text, boolean truncated, List<String> input) {
            this.text = text; this.truncated = truncated; this.input = input;
        }
    }

    private static BoundedUtterance boundedUtterance(String text) {
        List<String> input = tokens(text);
        List<String> bounded = boundedTail(input, DISPLAY_TOKENS, DISPLAY_CHARS);
        return new BoundedUtterance(join(bounded), text != null && text.length() > MAX_INPUT_CHARS || !input.equals(bounded), input);
    }

    /**
     * Stable rank-sum interleaving: primary+primary stays first, then current and
     * historical alternatives both receive a place in the three-query consumer budget.
     * At most 25 provider-origin pairs are considered; only five distinct rolling
     * contexts survive. No source correction or confidence probability is inferred.
     */
    private static List<List<String>> extendBeam(List<List<String>> history, List<String> current) {
        List<List<String>> prefixes = history.isEmpty() ? Collections.singletonList(Collections.emptyList()) : history;
        ArrayList<List<String>> utterances = new ArrayList<>();
        for (String value : current) utterances.add(tokens(value));
        ArrayList<List<String>> contexts = new ArrayList<>();
        LinkedHashSet<String> seen = new LinkedHashSet<>();
        for (int rank = 0; rank < prefixes.size() + utterances.size() - 1; rank++) {
            for (int previous = 0; previous < prefixes.size(); previous++) {
                int next = rank - previous;
                if (next < 0 || next >= utterances.size()) continue;
                List<String> combined = stitch(prefixes.get(previous), utterances.get(next));
                String query = join(boundedTail(combined, SEARCH_TOKENS, SEARCH_CHARS));
                if (!seen.add(searchText(combined, query))) continue;
                contexts.add(combined);
                if (contexts.size() == MAX_ALTERNATIVES) return contexts;
            }
        }
        return contexts;
    }

    // A short matching suffix must not win because the opening was dropped.
    // Use the same identity during beam de-duplication and dispatch.
    private static String searchText(List<String> context, String tail) {
        String whole = join(context);
        if (whole.equals(tail) || whole.length() > LongQuery.SHORT_CHARS || !Arabic.hasArabic(whole)) return tail;
        return Arabic.tolerant(whole).codePoints().allMatch(cp -> cp == ' '
                || Character.UnicodeScript.of(cp) == Character.UnicodeScript.ARABIC && Character.isLetter(cp))
                ? whole : tail;
    }

    private static List<String> stitch(List<String> before, List<String> current) {
        // Independent final utterances may genuinely repeat words. Without explicit
        // provider overlap metadata, collapsing a shared tail would invent an omission.
        ArrayList<String> result = new ArrayList<>(before);
        result.addAll(current);
        return boundedTail(result, DISPLAY_TOKENS, DISPLAY_CHARS);
    }

    private static List<String> tokens(String value) {
        if (value == null || value.trim().isEmpty()) return Collections.emptyList();
        String bounded = value.length() > MAX_INPUT_CHARS ? value.substring(value.length() - MAX_INPUT_CHARS) : value;
        // A clipped low surrogate must not enter displayed text.
        if (!bounded.isEmpty() && Character.isLowSurrogate(bounded.charAt(0))) bounded = bounded.substring(1);
        ArrayList<String> result = new ArrayList<>();
        for (String token : bounded.trim().split("[\\s\\p{Z}]+")) if (!token.isEmpty()) result.add(token);
        return result;
    }

    private static List<String> boundedTail(List<String> words, int tokenLimit, int charLimit) {
        int first = Math.max(0, words.size() - tokenLimit);
        List<String> result = new ArrayList<>(words.subList(first, words.size()));
        int length = Math.max(0, result.size() - 1);
        for (String word : result) length += word.length();
        while (result.size() > 1 && length > charLimit) { length -= result.remove(0).length() + 1; first++; }
        if (result.size() == 1 && length > charLimit) {
            String value = result.get(0);
            int from = value.length() - charLimit;
            if (Character.isLowSurrogate(value.charAt(from))) from++;
            result.set(0, value.substring(from));
        }
        if (first > 0) {
            String preceding = words.get(first - 1);
            if (preceding.length() <= NEGATION_CONTEXT_CHARS && preserveBoundaryWord(preceding)) result.add(0, preceding);
        }
        return result;
    }

    /** Conservative window boundary context; ambiguous particles are not classified globally. */
    public static boolean preserveBoundaryWord(String original) {
        if (TextMatch.negative(Arabic.safe(original))) return true;
        List<String> normalized = TextMatch.tokens(original);
        if (normalized.size() != 1) return false;
        String key = normalized.get(0);
        if (TextMatch.negative(key) || key.equals("ما") || key.equals("ना")
                || key.equals("wala") || key.equals("walam") || key.equals("walan")) return true;
        return key.length() > 1 && (key.charAt(0) == 'و' || key.charAt(0) == 'ف')
                && (TextMatch.negative(key.substring(1)) || key.substring(1).equals("ما"));
    }

    private static String join(List<String> words) { return String.join(" ", words); }
}
