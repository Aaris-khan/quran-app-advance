package com.aaris.quran.core;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Conservative live-reading alignment, separate from broad search discovery. A search result
 * may be useful with weak evidence; moving somebody's reading position needs stronger evidence.
 * Run sourceMatch/observe on the search worker, not the Android drawing thread.
 */
public final class VoiceFollowTracker {
    private static final int MAX_QUERY_TOKENS = 24, MAX_SOURCE_TOKENS = 4096, MAX_CANDIDATES = 64;
    private static final long CONTENDER_WINDOW_MS = 5000L;
    private static final List<String> BISMILLAH_KEYS = Arrays.asList("بسم", "الله", "الرحمن", "الرحيم");

    public static final class Match {
        /** Half-open Unicode code-point offsets in the untouched original source. */
        public final int start, end, activeStart, activeEnd;
        public final int matched, exact, queryTokens, tailTokens, sourceTokens;
        /** Retrieval evidence only; never a probability of correctness or authenticity. */
        public final double score, coverage, density;
        public final boolean tailMatched;
        public final String sourceFingerprint;
        private final List<String> wholeSourceKeys;
        private final int suppliedQueryTokens;

        private Match(SourceText source, int first, int last, int matched, int exact,
                      int queryTokens, int tailTokens, boolean tailMatched, int suppliedQueryTokens) {
            SourceText.Token beginning = source.tokens.get(first), active = source.tokens.get(last);
            start = beginning.start; end = active.end;
            activeStart = active.start; activeEnd = active.end;
            this.matched = matched; this.exact = exact; this.queryTokens = queryTokens;
            this.suppliedQueryTokens = suppliedQueryTokens;
            sourceTokens = source.tokens.size();
            this.tailTokens = tailTokens; this.tailMatched = tailMatched;
            coverage = queryTokens == 0 ? 0 : (double) matched / queryTokens;
            density = (double) matched / (last - first + 1);
            score = .70 * coverage + .20 * ((double) exact / Math.max(1, matched)) + .10 * density;
            sourceFingerprint = Arabic.tolerant(source.range(first, last + 1).text);
            if (first == 0 && last == sourceTokens - 1 && matched == sourceTokens && exact == sourceTokens) {
                List<String> keys = new ArrayList<>(sourceTokens);
                for (SourceText.Token token : source.tokens) keys.add(TextMatch.normalize(token.key));
                wholeSourceKeys = Collections.unmodifiableList(keys);
            } else wholeSourceKeys = Collections.emptyList();
        }

        public String activeText(String original) {
            return original.substring(original.offsetByCodePoints(0, activeStart), original.offsetByCodePoints(0, activeEnd));
        }
    }

    public static final class Candidate {
        public final String id;
        public final int ordinal;
        public final Match match;
        private final boolean singleWordAyahBody;
        public Candidate(String id, int ordinal, Match match) {
            this(id, ordinal, match, false);
        }
        private Candidate(String id, int ordinal, Match match, boolean singleWordAyahBody) {
            if (id == null || id.isEmpty() || match == null) throw new IllegalArgumentException("Voice evidence");
            this.id = id; this.ordinal = ordinal; this.match = match;
            this.singleWordAyahBody = singleWordAyahBody;
        }
        public Candidate(Ayah ayah, Match match) { this(ayah.id, ayah.ordinal, match); }
    }

    private String lastEvidence = "", contenderId = "";
    private String lastAcceptedId = "";
    private int lastAcceptedEnd = -1;
    private long contenderSinceMs;
    private int confirmations, contenderMatched, contenderActiveEnd;
    private CompletedContext completedContext;
    private long lastTranscriptRevision = -1;

    /** Only source-confirmed words in the existing bounded rolling window are retained. */
    private static final class CompletedContext {
        final String sourceId, rollingText, utteranceText;
        final int ordinal;
        final long utteranceId, revision;
        CompletedContext(Candidate accepted, VoiceTranscript.Update update) {
            sourceId = accepted.id; ordinal = accepted.ordinal;
            rollingText = update.primaryContextHypotheses.get(0);
            utteranceText = update.utteranceHypotheses.get(0);
            utteranceId = update.utteranceId; revision = update.revision;
        }
    }

    public void reset() {
        lastEvidence = contenderId = "";
        lastAcceptedId = ""; lastAcceptedEnd = -1;
        contenderSinceMs = 0;
        confirmations = contenderMatched = contenderActiveEnd = 0;
        completedContext = null;
        lastTranscriptRevision = -1;
    }

    /** Identical partial/final callbacks or reordered N-best alternatives do not add evidence. */
    public static String evidenceKey(List<String> hypotheses) {
        Set<String> distinct = new TreeSet<>();
        if (hypotheses != null) for (String hypothesis : hypotheses) {
            if (distinct.size() >= 3) break;
            String key = TextMatch.normalize(hypothesis);
            if (!key.isEmpty()) distinct.add(key);
        }
        return String.join("\n", distinct);
    }

    public int preferredCodePointFor(String sourceId) {
        return lastAcceptedId.equals(sourceId) ? lastAcceptedEnd : -1;
    }

    /**
     * Local Quran candidate with an attested one-word ayah body after the stored, unnumbered
     * Bismillah. The original five source tokens and their offsets remain intact. Eligibility
     * still requires this to be the current or canonical-next ayah, never a distant jump.
     */
    public Candidate quranCandidate(Ayah ayah, Match match) {
        Candidate ordinary = new Candidate(ayah, match);
        if (ayah.number != 1 || ayah.surah == 1 || ayah.surah == 9
                || match.sourceTokens != 5 || match.suppliedQueryTokens != 1
                || match.matched != 1 || match.exact != 1 || match.queryTokens != 1 || !match.tailMatched)
            return ordinary;
        SourceText source = new SourceText(ayah.arabic);
        if (source.tokens.size() != 5) return ordinary;
        for (int index = 0; index < BISMILLAH_KEYS.size(); index++)
            if (!BISMILLAH_KEYS.get(index).equals(TextMatch.normalize(source.tokens.get(index).key))) return ordinary;
        SourceText.Token body = source.tokens.get(4);
        if (!TextMatch.normalize(body.key).equals(TextMatch.normalize(match.sourceFingerprint))) return ordinary;
        int preferred = preferredCodePointFor(ayah.id);
        // الرحمن appears both in the header and the body of55:1. Do not override an
        // already confirmed header occurrence with an ambiguous isolated word.
        if (preferred >= 0 && preferred < body.start && match.activeStart < body.start) return ordinary;
        Match bodyMatch = new Match(source, 4, 4, 1, 1, 1, 1, true, 1);
        return new Candidate(ayah.id, ayah.ordinal, bodyMatch, true);
    }

    /** A stronger primary match wins; equal local evidence may use its own exact singleton alternative. */
    public Candidate quranCandidate(Ayah ayah, Match match, List<String> localHypotheses) {
        Candidate best = quranCandidate(ayah, match);
        if (best.singleWordAyahBody || localHypotheses == null || ayah.number != 1
                || ayah.surah == 1 || ayah.surah == 9 || match.sourceTokens != 5
                || match.matched != 1 || match.exact != 1) return best;
        for (int index = 0; index < Math.min(3, localHypotheses.size()); index++) {
            String spoken = localHypotheses.get(index);
            if (TextMatch.tokens(spoken).size() != 1) continue;
            Match alternative = sourceMatch(ayah.arabic, spoken, preferredCodePointFor(ayah.id));
            if (alternative == null) continue;
            Candidate tested = quranCandidate(ayah, alternative);
            if (tested.singleWordAyahBody && compareEvidence(tested.match, best.match) <= 0) best = tested;
        }
        return best;
    }

    /** Bounded candidates come from the current page, its successor, and indexed search. */
    public Candidate observe(List<Ayah> ayahs, List<String> hypotheses, String currentId,
                             int currentOrdinal, long nowMs) {
        if (ayahs == null || hypotheses == null) return null;
        Map<String, Candidate> candidates = new LinkedHashMap<>();
        for (Ayah ayah : ayahs) {
            if (candidates.size() >= MAX_CANDIDATES) break;
            if (ayah == null || candidates.containsKey(ayah.id)) continue;
            Match best = null;
            for (int index = 0; index < Math.min(3, hypotheses.size()); index++) {
                Match match = sourceMatch(ayah.arabic, hypotheses.get(index), preferredCodePointFor(ayah.id));
                if (match != null && (best == null || compareEvidence(match, best) < 0)) best = match;
            }
            if (best != null) candidates.put(ayah.id, quranCandidate(ayah, best, hypotheses));
        }
        return update(new ArrayList<>(candidates.values()), evidenceKey(hypotheses), currentId, currentOrdinal, nowMs);
    }

    /**
     * Generic entry point for Quran or Hadith identities. Only exact repeated-text ties receive
     * a continuity preference. Distant/cross-source changes require two changed utterance updates.
     */
    public Candidate update(List<Candidate> supplied, String distinctEvidenceKey,
                            String currentId, int currentOrdinal, long nowMs) {
        if (distinctEvidenceKey == null || distinctEvidenceKey.isEmpty() || distinctEvidenceKey.equals(lastEvidence)) return null;
        lastEvidence = distinctEvidenceKey;
        List<Candidate> candidates = new ArrayList<>();
        if (supplied != null) for (Candidate candidate : supplied) {
            if (candidates.size() >= MAX_CANDIDATES) break;
            if (candidate != null && eligible(candidate, currentId, currentOrdinal)) candidates.add(candidate);
        }
        candidates.sort((a, b) -> {
            int evidence = compareEvidence(a.match, b.match);
            if (evidence != 0) return evidence;
            return a.id.compareTo(b.id);
        });
        if (candidates.isEmpty()) { resetContender(); return null; }
        Candidate best = candidates.get(0);
        // Continuity is only a tie-break within the same observed passage. Mixing
        // this pair-dependent preference into the sort comparator is non-transitive
        // when a third, different passage has equal evidence.
        for (Candidate candidate : candidates) {
            if (compareEvidence(candidate.match, best.match) != 0) break;
            if (samePassageEvidence(best.match, candidate.match)
                    && continuity(candidate, currentId, currentOrdinal) < continuity(best, currentId, currentOrdinal))
                best = candidate;
        }
        for (Candidate alternative : candidates) {
            if (alternative == best) continue;
            // A repeated-source runner-up must not hide another equally supported
            // passage farther down the list. Every eligible alternative is checked.
            boolean continuityResolves = samePassageEvidence(best.match, alternative.match)
                    && continuity(best, currentId, currentOrdinal) < continuity(alternative, currentId, currentOrdinal)
                    && continuity(best, currentId, currentOrdinal) <= 1;
            boolean clearEvidence = best.match.tailTokens > alternative.match.tailTokens
                    || best.match.matched >= alternative.match.matched + 2
                    || best.match.matched >= alternative.match.matched && best.match.score - alternative.match.score >= .12;
            if (!continuityResolves && !clearEvidence) { resetContender(); return null; }
        }
        int nearby = continuity(best, currentId, currentOrdinal);
        if (nearby <= 1) { resetContender(); return accepted(best); }
        if (!best.id.equals(contenderId) || nowMs < contenderSinceMs || nowMs - contenderSinceMs > CONTENDER_WINDOW_MS) {
            contenderId = best.id;
            contenderSinceMs = nowMs;
            confirmations = 1;
            contenderMatched = best.match.matched;
            contenderActiveEnd = best.match.activeEnd;
            return null;
        }
        // A changed ASR string containing only new unmatched noise is not new support.
        if (best.match.matched <= contenderMatched && best.match.activeEnd <= contenderActiveEnd) return null;
        if (++confirmations < 2) return null;
        resetContender();
        return accepted(best);
    }

    /**
     * Metadata-aware entry point. An accepted partial can seed a completed-source proof;
     * the next utterance must later show that exact text was committed unchanged. This
     * does not depend on a duplicate same-text final being dispatched as another search.
     */
    public Candidate update(List<Candidate> supplied, VoiceTranscript.Update transcript,
                            String distinctEvidenceKey, String currentId, int currentOrdinal, long nowMs) {
        if (transcript != null) {
            if (transcript.revision <= lastTranscriptRevision) return null;
            lastTranscriptRevision = transcript.revision;
        }
        Candidate accepted = update(supplied, distinctEvidenceKey, currentId, currentOrdinal, nowMs);
        if (accepted != null && transcript != null && !transcript.primaryContextHypotheses.isEmpty()
                && !transcript.utteranceHypotheses.isEmpty() && accepted.id.startsWith("Q:") && accepted.ordinal >= 0) {
            String primary = transcript.utteranceHypotheses.get(0);
            if (wholeUtterance(accepted.match, primary)
                    && primary.equals(VoiceTranscript.trailingQuery(primary, VoiceTranscript.SEARCH_TOKENS))) {
                boolean fresh = transcript.primaryContextHypotheses.get(0).equals(VoiceTranscript.trailingQuery(primary, VoiceTranscript.SEARCH_TOKENS));
                boolean continued = nextSource(accepted.id, accepted.ordinal, currentId, currentOrdinal)
                        && committedPrefixMatches(transcript, primary);
                if (fresh || continued) completedContext = new CompletedContext(accepted, transcript);
            }
        }
        return accepted;
    }

    /**
     * Strict local exception for a completed ayah followed by the complete canonical-next
     * ayah. Never use this for global recall or Hadith numbering. Both source boundaries
     * need exact normalized words; uncertain/chunked speech keeps the ordinary matcher.
     * No negative or unmatched tail is removed from an unconfirmed utterance.
     */
    public Match continuationMatch(Ayah ayah, VoiceTranscript.Update transcript, String currentId, int currentOrdinal) {
        if (ayah == null || transcript == null || !nextSource(ayah.id, ayah.ordinal, currentId, currentOrdinal)) return null;
        Match best = null;
        for (int index = 0; index < Math.min(3, transcript.utteranceHypotheses.size()); index++) {
            String utterance = transcript.utteranceHypotheses.get(index);
            if (!committedPrefixMatches(transcript, utterance)) continue;
            Match match = sourceMatch(ayah.arabic, utterance, preferredCodePointFor(ayah.id));
            if (wholeUtterance(match, utterance) && (best == null || compareEvidence(match, best) < 0)) best = match;
        }
        return best;
    }

    private boolean nextSource(String candidateId, int candidateOrdinal, String currentId, int currentOrdinal) {
        if (completedContext == null || !candidateId.startsWith("Q:")
                || candidateOrdinal != completedContext.ordinal + 1) return false;
        // An N-best alternative may already have displayed this next ayah. Revised text
        // in the same utterance can still confirm it, but cannot jump farther ahead.
        return completedContext.sourceId.equals(currentId) && completedContext.ordinal == currentOrdinal
                || candidateId.equals(currentId) && candidateOrdinal == currentOrdinal;
    }

    private boolean committedPrefixMatches(VoiceTranscript.Update transcript, String utterance) {
        if (completedContext == null || completedContext.utteranceId == Long.MAX_VALUE
                || transcript.utteranceId != completedContext.utteranceId + 1
                || transcript.revision <= completedContext.revision) return false;
        String witnessedBoundary = completedContext.utteranceText + " " + utterance;
        // Tail equality cannot prove a boundary after truncation hides a changed prefix
        // or all of the predecessor. Keep the entire last confirmed utterance as witness.
        if (!witnessedBoundary.equals(VoiceTranscript.trailingQuery(witnessedBoundary,
                VoiceTranscript.SEARCH_TOKENS))) return false;
        String expected = VoiceTranscript.trailingQuery(completedContext.rollingText + " " + utterance,
                VoiceTranscript.SEARCH_TOKENS);
        // Only the actually committed primary context can prove a consumed boundary.
        // Historical alternatives are useful for search, but cannot erase a later primary
        // correction or pair an accepted secondary with a different committed primary.
        for (int index = 0; index < Math.min(3, transcript.primaryContextHypotheses.size()); index++)
            if (expected.equals(transcript.primaryContextHypotheses.get(index))) return true;
        return false;
    }

    private static boolean wholeUtterance(Match match, String utterance) {
        return match != null && !match.wholeSourceKeys.isEmpty()
                && match.wholeSourceKeys.equals(TextMatch.tokens(utterance));
    }

    private Candidate accepted(Candidate candidate) {
        lastAcceptedId = candidate.id;
        lastAcceptedEnd = candidate.match.activeEnd;
        return candidate;
    }

    private void resetContender() { contenderId = ""; contenderSinceMs = 0; confirmations = contenderMatched = contenderActiveEnd = 0; }

    private static boolean eligible(Candidate candidate, String currentId, int currentOrdinal) {
        Match match = candidate.match;
        boolean shortContinuation = (match.sourceTokens == 1 || candidate.singleWordAyahBody)
                && match.matched == 1 && match.exact == 1 && match.queryTokens == 1
                && continuity(candidate, currentId, currentOrdinal) <= 1;
        return match.tailMatched && match.coverage >= .55 && match.density >= .30 && match.score >= .66
                && (shortContinuation || match.matched >= 2 && match.exact >= 2 && match.tailTokens >= 2);
    }

    private static int continuity(Candidate candidate, String currentId, int currentOrdinal) {
        if (candidate.id.equals(currentId)) return 0;
        // Quran ordinals are canonical across surahs. Hadith numbering is source-specific and
        // must never be treated as a canonical next-narration sequence.
        if (currentId != null && currentId.startsWith("Q:") && candidate.id.startsWith("Q:")
                && currentOrdinal >= 0 && candidate.ordinal == currentOrdinal + 1) return 1;
        return 2;
    }

    private static boolean samePassageEvidence(Match a, Match b) {
        return compareEvidence(a, b) == 0 && a.sourceFingerprint.equals(b.sourceFingerprint);
    }

    private static int compareEvidence(Match a, Match b) {
        int result = Boolean.compare(b.tailMatched, a.tailMatched);
        if (result == 0) result = Integer.compare(b.tailTokens, a.tailTokens);
        if (result == 0) result = Integer.compare(b.matched, a.matched);
        if (result == 0) result = Integer.compare(b.exact, a.exact);
        if (result == 0) result = Double.compare(b.score, a.score);
        return result;
    }

    /**
     * Bounded local token alignment. Original source spans are retained, including vowel marks
     * and supplementary characters. Meaning-only/cross-script hits deliberately have no guessed
     * Arabic word offsets. One-edit repairs require long same-script words and exact anchors.
     */
    public static Match sourceMatch(String original, String spoken) {
        return sourceMatch(original, spoken, -1);
    }

    /** Prefer a known current occurrence only when two source alignments have equal evidence. */
    public static Match sourceMatch(String original, String spoken, int preferredCodePoint) {
        if (original == null || spoken == null || original.isEmpty() || spoken.trim().isEmpty()) return null;
        SourceText source = new SourceText(original);
        List<String> query = new ArrayList<>(TextMatch.tokens(spoken));
        if (query.size() > MAX_QUERY_TOKENS) {
            // The transcript deliberately retains adjacent negative context. Do
            // not silently drop it again when constructing the alignment matrix.
            // A bounded preceding run may extend the ordinary rolling window;
            // an excessive run abstains rather than becoming positive evidence.
            int from = QueryContext.start(query, query.size() - MAX_QUERY_TOKENS, MAX_QUERY_TOKENS);
            if (from < 0) return null;
            // Keep the voice-specific boundary word before the whole protected
            // run too. Ambiguous ma is retained context, not a global negative.
            if (from > 0 && VoiceTranscript.preserveBoundaryWord(query.get(from - 1))) from--;
            query = new ArrayList<>(query.subList(from, query.size()));
        }
        int m = query.size(), n = source.tokens.size();
        if (m == 0 || n == 0 || n > MAX_SOURCE_TOKENS) return null;
        String[] keys = new String[n];
        for (int index = 0; index < n; index++) keys[index] = TextMatch.normalize(source.tokens.get(index).key);
        int width = n + 1;
        float[] scores = new float[(m + 1) * width];
        byte[] path = new byte[scores.length];
        byte[] kinds = new byte[scores.length];
        for (int q = 1; q <= m; q++) {
            if (Thread.currentThread().isInterrupted()) return null;
            for (int s = 1; s <= n; s++) {
                int at = q * width + s;
                int kind = kind(query.get(q - 1), keys[s - 1]);
                kinds[at] = (byte) kind;
                float diagonal = scores[at - width - 1] + (kind == 2 ? 4f : kind == 1 ? 2.5f : -3f);
                float skipSource = scores[at - 1] - (isInterruption(keys[s - 1]) ? .55f : 1.2f);
                float skipQuery = scores[at - width] - 1.8f;
                if (diagonal > 0 && diagonal >= skipSource && diagonal >= skipQuery) {
                    scores[at] = diagonal; path[at] = 1;
                } else if (skipSource > 0 && skipSource >= skipQuery) {
                    scores[at] = skipSource; path[at] = 2;
                } else if (skipQuery > 0) {
                    scores[at] = skipQuery; path[at] = 3;
                }
            }
        }
        Match best = null;
        for (int endpoint = 1; endpoint <= n; endpoint++) {
            if (kinds[m * width + endpoint] == 0 || path[m * width + endpoint] != 1) continue;
            int q = m, s = endpoint, first = n, last = -1, firstQuery = m, count = 0, exact = 0, tail = 0;
            boolean[] matchedQuery = new boolean[m];
            while (q > 0 && s > 0) {
                int at = q * width + s;
                if (path[at] == 0) break;
                if (path[at] == 1) {
                    if (kinds[at] > 0) {
                        count++; if (kinds[at] == 2) exact++;
                        matchedQuery[q - 1] = true;
                        if (q > Math.max(0, m - 6)) tail++;
                        first = Math.min(first, s - 1); last = Math.max(last, s - 1);
                        firstQuery = Math.min(firstQuery, q - 1);
                    }
                    q--; s--;
                } else if (path[at] == 2) s--;
                else q--;
            }
            if (count == 0) continue;
            boolean contextMatches = true;
            for (int index = 0; index < m; index++) {
                // A deliberately retained leading particle cannot become ignored
                // ASR noise merely because a later positive phrase matches well.
                boolean needsWitness = TextMatch.negative(query.get(index))
                        || index == 0 && VoiceTranscript.preserveBoundaryWord(query.get(index));
                if (needsWitness && !matchedQuery[index]) { contextMatches = false; break; }
            }
            if (!contextMatches) continue;
            Match match = new Match(source, first, last, count, exact, m - firstQuery, tail, matchedQuery[m - 1], m);
            int comparison = best == null ? -1 : compareEvidence(match, best);
            if (comparison < 0 || comparison == 0 && preferredCodePoint >= 0
                    && Math.abs((long) match.activeEnd - preferredCodePoint) < Math.abs((long) best.activeEnd - preferredCodePoint)) best = match;
        }
        return best;
    }

    private static final Set<String> INTERRUPTIONS = new HashSet<>(Arrays.asList("قال", "فقال", "يعني", "حدثنا", "اخبرنا"));
    private static boolean isInterruption(String key) { return INTERRUPTIONS.contains(key); }

    private static int kind(String query, String source) {
        if (query.equals(source)) return 2;
        if (TextMatch.negative(query) || TextMatch.negative(source)) return 0;
        if (query.length() < 5 || source.length() < 5 || Math.abs(query.length() - source.length()) > 1) return 0;
        if (Character.UnicodeScript.of(query.codePointAt(0)) != Character.UnicodeScript.of(source.codePointAt(0))) return 0;
        // A long word must also retain a boundary anchor; avoid all-pairs phonetic collapse.
        if (query.charAt(0) != source.charAt(0) && query.charAt(query.length() - 1) != source.charAt(source.length() - 1)) return 0;
        return TextMatch.distance(query, source, 1) <= 1 ? 1 : 0;
    }
}
