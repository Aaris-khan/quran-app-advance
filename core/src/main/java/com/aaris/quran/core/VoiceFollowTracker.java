package com.aaris.quran.core;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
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
    public static final int LOCAL_RETURN_RANGE = 4;
    private static final int FOLLOW_WORDS = 10;
    private static final List<String> BISMILLAH_KEYS = Arrays.asList("بسم", "الله", "الرحمن", "الرحيم");

    public static final class Match {
        /** Half-open Unicode code-point offsets in the untouched original source. */
        public final int start, end, activeStart, activeEnd;
        public final int matched, exact, queryTokens, tailTokens, sourceTokens, activeWordIndex;
        /** Retrieval evidence only; never a probability of correctness or authenticity. */
        public final double score, coverage, density;
        public final boolean tailMatched;
        public final String sourceFingerprint;
        private final List<String> wholeSourceKeys, prefixSourceKeys;
        private final int suppliedQueryTokens;
        private final int writtenAlifs;
        private final String alignedInput;

        private Match(SourceText source, int first, int last, int matched, int exact,
                      int queryTokens, int tailTokens, boolean tailMatched, int suppliedQueryTokens) {
            this(source, first, last, matched, exact, queryTokens, tailTokens, tailMatched,
                    suppliedQueryTokens, 0, "");
        }

        private Match(SourceText source, int first, int last, int matched, int exact,
                      int queryTokens, int tailTokens, boolean tailMatched, int suppliedQueryTokens,
                      int writtenAlifs, String alignedInput) {
            SourceText.Token beginning = source.tokens.get(first), active = source.tokens.get(last);
            start = beginning.start; end = active.end;
            activeStart = active.start; activeEnd = active.end;
            activeWordIndex = last;
            this.matched = matched; this.exact = exact; this.queryTokens = queryTokens;
            this.suppliedQueryTokens = suppliedQueryTokens;
            this.writtenAlifs = writtenAlifs; this.alignedInput = alignedInput;
            sourceTokens = source.tokens.size();
            this.tailTokens = tailTokens; this.tailMatched = tailMatched;
            coverage = queryTokens == 0 ? 0 : (double) matched / queryTokens;
            density = (double) matched / (last - first + 1);
            score = .70 * coverage + .20 * ((double) exact / Math.max(1, matched)) + .10 * density;
            sourceFingerprint = Arabic.tolerant(source.range(first, last + 1).text);
            if (first == 0 && matched == last + 1 && exact == matched) {
                List<String> keys = new ArrayList<>(matched);
                for (int index = 0; index <= last; index++) keys.add(TextMatch.normalize(source.tokens.get(index).key));
                prefixSourceKeys = Collections.unmodifiableList(keys);
            } else prefixSourceKeys = Collections.emptyList();
            wholeSourceKeys = last == sourceTokens - 1 ? prefixSourceKeys : Collections.emptyList();
        }

        public String activeText(String original) {
            return original.substring(original.offsetByCodePoints(0, activeStart), original.offsetByCodePoints(0, activeEnd));
        }

        /** Count only literal tokens and ordinary alifs witnessed by a source dagger alif. */
        public int supportedWords() { return exact + writtenAlifs; }
    }

    public static final class Candidate {
        public final String id;
        public final int ordinal;
        public final Match match;
        private final boolean singleWordAyahBody;
        private final List<String> wholeBodyKeys;
        public Candidate(String id, int ordinal, Match match) {
            this(id, ordinal, match, false, Collections.emptyList());
        }
        private Candidate(String id, int ordinal, Match match, boolean singleWordAyahBody, List<String> wholeBodyKeys) {
            if (id == null || id.isEmpty() || match == null) throw new IllegalArgumentException("Voice evidence");
            this.id = id; this.ordinal = ordinal; this.match = match;
            this.singleWordAyahBody = singleWordAyahBody;
            this.wholeBodyKeys = wholeBodyKeys;
        }
        public Candidate(Ayah ayah, Match match) { this(ayah.id, ayah.ordinal, match); }
    }

    private String lastEvidence = "", contenderId = "";
    private String lastAcceptedId = "";
    private String lastAcceptedEvidence = "";
    private int lastAcceptedEnd = -1;
    private long contenderSinceMs;
    private int confirmations, contenderMatched, contenderActiveEnd;
    private SourceContext completedContext, progressContext, progressPrevious;
    private SourceContext completionParent, completionPrefix;
    private long lastTranscriptRevision = -1;

    // A partial usually visits the same page several times. Cache only immutable
    // source data on the single matching worker, never hypotheses or alignments.
    private final Map<String, PreparedSource> nearbySources = new LinkedHashMap<String, PreparedSource>(32, .75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, PreparedSource> eldest) {
            return size() > 32;
        }
    };

    private static final class PreparedSource {
        final SourceText source;
        final String[] keys, alifs;
        PreparedSource(String original) {
            source = new SourceText(original);
            int size = Math.min(MAX_SOURCE_TOKENS, source.tokens.size());
            keys = new String[size]; alifs = new String[size];
            boolean hasAlif = original.indexOf('ٰ') >= 0;
            for (int i = 0; i < size; i++) {
                keys[i] = TextMatch.normalize(source.tokens.get(i).key);
                if (hasAlif && !VoiceTranscript.preserveBoundaryWord(keys[i])) {
                    String raw = source.range(i, i + 1).text;
                    if (raw.indexOf('ٰ') >= 0) alifs[i] = TextMatch.normalize(raw.replace('ٰ', 'ا'));
                }
            }
        }
    }

    public Match matchSource(String id, String original, String spoken) {
        if (original == null || original.isEmpty() || spoken == null || spoken.isEmpty()) return null;
        PreparedSource prepared = nearbySources.get(id);
        if (prepared == null || !prepared.source.original.equals(original)) {
            prepared = new PreparedSource(original);
            if (id.startsWith("Q:")) nearbySources.put(id, prepared);
        }
        return align(prepared, spoken, preferredCodePointFor(id));
    }

    /** Only source-confirmed words in the existing bounded rolling window are retained. */
    private static final class SourceContext {
        final String sourceId, rollingText, sourceText, utteranceText;
        final int ordinal;
        final long utteranceId, revision;
        SourceContext(Candidate accepted, VoiceTranscript.Update update, String sourceText) {
            sourceId = accepted.id; ordinal = accepted.ordinal;
            rollingText = update.primaryContextHypotheses.get(0);
            this.sourceText = sourceText;
            utteranceText = update.utteranceHypotheses.get(0);
            utteranceId = update.utteranceId; revision = update.revision;
        }
        SourceContext(SourceContext completed, SourceContext prefix, String correctedFinal) {
            sourceId = completed.sourceId; ordinal = completed.ordinal;
            String correction = correctedFinal;
            if (completed.utteranceId == prefix.utteranceId) {
                List<String> words = TextMatch.tokens(correctedFinal);
                correction = String.join(" ", words.subList(TextMatch.tokens(prefix.utteranceText).size(), words.size()));
            }
            rollingText = VoiceTranscript.trailingQuery(prefix.rollingText + " " + correction, VoiceTranscript.SEARCH_TOKENS);
            sourceText = prefix.sourceId.equals(sourceId) ? prefix.sourceText + " " + correction : correction;
            utteranceText = correctedFinal;
            utteranceId = completed.utteranceId; revision = completed.revision;
        }
    }

    public void reset() {
        lastEvidence = contenderId = "";
        lastAcceptedId = lastAcceptedEvidence = ""; lastAcceptedEnd = -1;
        contenderSinceMs = 0;
        confirmations = contenderMatched = contenderActiveEnd = 0;
        completedContext = progressContext = progressPrevious = null;
        completionParent = completionPrefix = null;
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
     * Exact whole-primary evidence for the current/canonical-next local Quran candidate.
     * This does not widen global recall or shorten recognized history. Every normalized
     * source word must equal the complete actual primary rolling text within 24 words.
     * Singleton eligibility remains with the existing Quran-specific candidate rules.
     */
    public static Match wholePrimaryMatch(Ayah ayah, VoiceTranscript.Update transcript) {
        if (ayah == null || transcript == null || transcript.primaryTextTruncated
                || transcript.previousPrimaryTextTruncated || transcript.primaryContextTruncated
                || transcript.primaryContextHypotheses.isEmpty()) return null;
        List<String> actual = TextMatch.tokens(transcript.primaryContextHypotheses.get(0));
        if (actual.size() < 2 || actual.size() > MAX_QUERY_TOKENS) return null;
        SourceText source = new SourceText(ayah.arabic);
        int count = source.tokens.size();
        if (count != actual.size() || count > MAX_QUERY_TOKENS) return null;
        for (int index = 0; index < count; index++)
            if (!actual.get(index).equals(TextMatch.normalize(source.tokens.get(index).key))) return null;
        // This is the exact whole-sequence alignment: no fuzzy repair, local skip,
        // provider alternative, or inferred source token contributes to this match.
        return new Match(source, 0, count - 1, count, count, count, Math.min(6, count), true, count);
    }

    /**
     * Quran candidate with an exact body witness after the stored, unnumbered Bismillah.
     * A complete body can certify a local source boundary without pretending its header
     * was spoken. The existing one-word body exception still requires the current or
     * canonical-next ayah. Every match retains the original source tokens and offsets.
     */
    public Candidate quranCandidate(Ayah ayah, Match match) {
        Candidate ordinary = new Candidate(ayah, match);
        if (ayah.number != 1 || ayah.surah == 1 || ayah.surah == 9) return ordinary;
        SourceText source = new SourceText(ayah.arabic);
        int bodyWords = source.tokens.size() - BISMILLAH_KEYS.size();
        if (bodyWords < 1 || bodyWords > MAX_QUERY_TOKENS) return ordinary;
        for (int index = 0; index < BISMILLAH_KEYS.size(); index++)
            if (!BISMILLAH_KEYS.get(index).equals(TextMatch.normalize(source.tokens.get(index).key))) return ordinary;
        SourceText.Token body = source.tokens.get(4);
        boolean singleton = bodyWords == 1 && match.suppliedQueryTokens == 1
                && match.matched == 1 && match.exact == 1 && match.queryTokens == 1 && match.tailMatched
                && TextMatch.normalize(body.key).equals(TextMatch.normalize(match.sourceFingerprint));
        if (singleton) {
            int preferred = preferredCodePointFor(ayah.id);
            // الرحمن appears both in the header and the body of55:1. Do not override an
            // already confirmed header occurrence with an ambiguous isolated word.
            if (preferred >= 0 && preferred < body.start && match.activeStart < body.start) return ordinary;
            match = new Match(source, 4, 4, 1, 1, 1, 1, true, 1);
        }
        List<String> bodyKeys = Collections.emptyList();
        if (match.start == body.start && match.end == source.tokens.get(source.tokens.size() - 1).end
                && match.matched == bodyWords && match.exact == bodyWords
                && match.queryTokens == bodyWords && match.tailMatched) {
            List<String> keys = new ArrayList<>(bodyWords);
            for (int index = 4; index < source.tokens.size(); index++)
                keys.add(TextMatch.normalize(source.tokens.get(index).key));
            bodyKeys = Collections.unmodifiableList(keys);
        }
        return singleton || !bodyKeys.isEmpty()
                ? new Candidate(ayah.id, ayah.ordinal, match, singleton, bodyKeys) : ordinary;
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
                Match match = matchSource(ayah.id, ayah.arabic, hypotheses.get(index));
                if (match != null && (best == null || compareEvidence(match, best) < 0)) best = match;
            }
            if (best != null) candidates.put(ayah.id, quranCandidate(ayah, best, hypotheses));
        }
        return update(new ArrayList<>(candidates.values()), evidenceKey(hypotheses), currentId, currentOrdinal, nowMs);
    }

    /** Generic callers have no primary transcript or corpus-wide uniqueness proof. */
    public Candidate update(List<Candidate> supplied, String distinctEvidenceKey,
                            String currentId, int currentOrdinal, long nowMs) {
        return select(supplied, distinctEvidenceKey, currentId, currentOrdinal, nowMs, "", null);
    }

    /** A local return needs a contiguous primary phrase. A provider alternative,
     * fuzzy correction, single word or gapped alignment alone never authorizes it. */
    private static boolean localReturn(Candidate candidate, String primary, String currentId, int currentOrdinal) {
        if (currentId == null || !currentId.startsWith("Q:") || currentOrdinal < 0
                || !candidate.id.startsWith("Q:") || candidate.ordinal < 0) return false;
        int back = currentOrdinal - candidate.ordinal;
        if (back < 1 || back > LOCAL_RETURN_RANGE) return false;
        Match m = candidate.match;
        if (m.matched < 2 || m.exact < 1 || m.supportedWords() != m.matched
                || m.density != 1 || m.coverage != 1 || !m.tailMatched
                || !m.alignedInput.equals(primary) || !Arabic.hasArabic(primary)) return false;
        return m.matched >= 3 || m.matched == m.sourceTokens || back == 1 && m.activeWordIndex == 1;
    }

    /** Only a proven previous source can be separated from a new reading.
     * A corrected final or skipped endpoint must retain its original qualifiers. */
    private String primaryPhrase(VoiceTranscript.Update update, String currentId) {
        if (update == null || update.primaryContextHypotheses.isEmpty()) return "";
        SourceContext base = completedContext;
        if (base != null && base.sourceId.equals(currentId) && progressContext == null
                && !update.primaryTextTruncated && !update.utteranceHypotheses.isEmpty()) {
            String actual = update.utteranceHypotheses.get(0);
            String fresh = update.utteranceId == base.utteranceId ? sameEndpointSuffix(base, update, actual)
                    : committedPrefixMatches(base, update, actual) ? actual : null;
            if (fresh != null && TextMatch.tokens(fresh).size() >= 2)
                return VoiceTranscript.trailingQuery(fresh, FOLLOW_WORDS);
        }
        return VoiceTranscript.trailingQuery(update.primaryContextHypotheses.get(0), FOLLOW_WORDS);
    }

    public List<String> followPhrases(VoiceTranscript.Update update, String currentId) {
        if (update.revision <= lastTranscriptRevision) return Collections.emptyList();
        reconcileCompletion(update);
        Set<String> result = new LinkedHashSet<>();
        for (int i = 0; i < update.primaryContextHypotheses.size() && result.size() < 3; i++) {
            result.add(i == 0 ? primaryPhrase(update, currentId)
                    : VoiceTranscript.trailingQuery(update.primaryContextHypotheses.get(i), FOLLOW_WORDS));
        }
        return new ArrayList<>(result);
    }

    public static boolean localEvidence(Candidate candidate, String primary, String currentId, int currentOrdinal) {
        if (localReturn(candidate, primary, currentId, currentOrdinal)) return true;
        return continuity(candidate, currentId, currentOrdinal) <= 1
                && eligible(candidate, currentId, currentOrdinal) && candidate.match.coverage >= .75;
    }

    private Candidate select(List<Candidate> supplied, String distinctEvidenceKey, String currentId,
                             int currentOrdinal, long nowMs, String primary, SearchEngine.RecitationHit unique) {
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
        // Choose a current/next occurrence only within the strongest identical
        // passage. Keeping this out of the comparator preserves transitive ordering
        // when a third, different passage has the same retrieval score.
        for (Candidate candidate : candidates) {
            if (compareEvidence(candidate.match, best.match) != 0) break;
            if (samePassageEvidence(candidate.match, best.match)
                    && (continuity(candidate, currentId, currentOrdinal) < continuity(best, currentId, currentOrdinal)
                        || wholeReturnBeatsFragment(candidate, best, primary, currentId, currentOrdinal)))
                best = candidate;
        }
        // Every close competitor matters. A duplicate copy of the winning passage
        // must not occupy runner-up and hide a different, nearly equal third match.
        for (Candidate other : candidates) {
            if (other == best || other.id.equals(best.id)) continue;
            boolean continuityResolves = samePassageEvidence(best.match, other.match)
                    && continuity(best, currentId, currentOrdinal) < continuity(other, currentId, currentOrdinal)
                    && continuity(best, currentId, currentOrdinal) <= 1;
            boolean clearEvidence = best.match.tailTokens > other.match.tailTokens
                    || best.match.matched >= other.match.matched + 2
                    || best.match.matched >= other.match.matched && best.match.score - other.match.score >= .12;
            if (!continuityResolves && !clearEvidence
                    && !wholeReturnBeatsFragment(best, other, primary, currentId, currentOrdinal)) {
                resetContender(); return null;
            }
        }
        int nearby = continuity(best, currentId, currentOrdinal);
        boolean uniquePrimary = unique != null && unique.ayah.id.equals(best.id) && unique.phrase.equals(primary) && currentOrdinal >= 0
                && currentId != null && currentId.startsWith("Q:") && best.match.exact >= 4
                && best.match.sourceFingerprint.equals(primary) && best.match.alignedInput.equals(primary);
        if (nearby <= 1 || localReturn(best, primary, currentId, currentOrdinal) || uniquePrimary) {
            resetContender(); return accepted(best);
        }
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

    // For example, 1:3 is also the end of the Bismillah. Never resolve a tie
    // between two complete ayahs this way, or displace the active/next passage.
    private static boolean wholeReturnBeatsFragment(Candidate a, Candidate b, String primary,
                                                     String currentId, int currentOrdinal) {
        return a.match.matched == a.match.sourceTokens && b.match.matched < b.match.sourceTokens
                && continuity(b, currentId, currentOrdinal) > 1 && b.id.startsWith("Q:")
                && samePassageEvidence(a.match, b.match) && localReturn(a, primary, currentId, currentOrdinal);
    }

    /**
     * Metadata-aware entry point. An accepted partial can seed a completed-source proof;
     * the next utterance must later show that its normalized words were committed unchanged. This
     * does not depend on a duplicate same-text final being dispatched as another search.
     */
    public Candidate update(List<Candidate> supplied, VoiceTranscript.Update transcript,
                            String distinctEvidenceKey, String currentId, int currentOrdinal, long nowMs) {
        return update(supplied, transcript, distinctEvidenceKey, currentId, currentOrdinal, nowMs, null);
    }

    /** unique is supplied only by SearchEngine.uniqueRecitation for the current primary. */
    public Candidate update(List<Candidate> supplied, VoiceTranscript.Update transcript,
                            String distinctEvidenceKey, String currentId, int currentOrdinal, long nowMs, SearchEngine.RecitationHit unique) {
        if (transcript != null) {
            if (transcript.revision <= lastTranscriptRevision) return null;
            reconcileCompletion(transcript);
            lastTranscriptRevision = transcript.revision;
        }
        boolean unchangedEvidence = distinctEvidenceKey != null && distinctEvidenceKey.equals(lastEvidence);
        String key = transcript == null || transcript.primaryTextTruncated ? ""
                : TextMatch.normalize(primaryPhrase(transcript, currentId));
        Candidate accepted = select(supplied, distinctEvidenceKey, currentId, currentOrdinal, nowMs, key, unique);
        if (transcript == null || transcript.primaryContextHypotheses.isEmpty()
                || transcript.utteranceHypotheses.isEmpty() || transcript.primaryTextTruncated) return accepted;
        String primary = transcript.utteranceHypotheses.get(0);
        String rolling = transcript.primaryContextHypotheses.get(0);
        // A fresh proof accounts for the entire primary history in this phrase. A
        // clipped search tail may align normally, but cannot certify consumed words.
        Candidate previouslyAccepted = null;
        if (unchangedEvidence && distinctEvidenceKey.equals(lastAcceptedEvidence) && supplied != null)
            for (int index = 0; index < Math.min(MAX_CANDIDATES, supplied.size()); index++) {
            Candidate candidate = supplied.get(index);
            if (candidate != null && candidate.id.equals(lastAcceptedId) && candidate.match.activeEnd == lastAcceptedEnd) {
                previouslyAccepted = candidate; break;
            }
        }
        Candidate attested = accepted != null ? accepted : previouslyAccepted;
        if (attested != null && attested.id.startsWith("Q:") && attested.ordinal >= 0
                && !transcript.primaryContextTruncated
                && (wholeUtterance(attested.match, rolling)
                    || !transcript.previousPrimaryTextTruncated && continuity(attested, currentId, currentOrdinal) <= 1
                        && !attested.wholeBodyKeys.isEmpty()
                        && attested.wholeBodyKeys.equals(TextMatch.tokens(rolling)))) {
            completedContext = new SourceContext(attested, transcript, rolling);
            progressContext = progressPrevious = null;
            completionParent = completionPrefix = null;
            return accepted;
        }
        if (supplied != null) for (int index = 0; index < Math.min(MAX_CANDIDATES, supplied.size()); index++) {
            Candidate candidate = supplied.get(index);
            if (candidate == null || !nextSource(candidate.id, candidate.ordinal, currentId, currentOrdinal)) continue;
            SourceContext base = continuationBase(candidate.id, transcript);
            String witness = continuationText(base, candidate.id, transcript, primary);
            if (witness == null || !sourcePrefix(candidate.match, witness)) continue;
            if (wholeUtterance(candidate.match, witness)) {
                // Locating a secondary alternative or an ambiguous candidate does
                // not prove completion. The primary must supply every source word.
                if (attested != null && attested.id.equals(candidate.id)) {
                    completionParent = completedContext; completionPrefix = base;
                    completedContext = new SourceContext(candidate, transcript, witness);
                    progressContext = progressPrevious = null;
                }
            } else {
                // One exact prefix word is useful provenance, but does not lower the
                // normal two-word movement gate. Retain one preceding snapshot so a
                // revised partial replaces this endpoint rather than being appended.
                if (progressContext == null || progressContext.utteranceId != transcript.utteranceId
                        || !progressContext.sourceId.equals(candidate.id)) progressPrevious = base;
                progressContext = new SourceContext(candidate, transcript, witness);
            }
            break;
        }
        return accepted;
    }

    /**
     * Strict local exception for a completed ayah followed by an exact prefix of its
     * canonical successor. Proven primary prefixes may span adjacent committed utterances.
     * Never use this for global recall or Hadith numbering. Both source boundaries
     * need exact normalized words; uncertain speech keeps the ordinary matcher.
     * No negative or unmatched tail is removed from an unconfirmed utterance.
     */
    public Match continuationMatch(Ayah ayah, VoiceTranscript.Update transcript, String currentId, int currentOrdinal) {
        if (ayah == null || transcript == null || transcript.revision <= lastTranscriptRevision) return null;
        reconcileCompletion(transcript);
        if (!nextSource(ayah.id, ayah.ordinal, currentId, currentOrdinal)) return null;
        SourceContext base = continuationBase(ayah.id, transcript);
        Match best = null;
        for (int index = 0; index < Math.min(3, transcript.utteranceHypotheses.size()); index++) {
            String utterance = transcript.utteranceHypotheses.get(index);
            String witness = continuationText(base, ayah.id, transcript, utterance);
            if (witness == null) continue;
            Match match = sourceMatch(ayah.arabic, witness, preferredCodePointFor(ayah.id));
            if (match != null && match.prefixSourceKeys.equals(TextMatch.tokens(witness))
                    && (best == null || compareEvidence(match, best) < 0)) best = match;
        }
        return best;
    }

    private void reconcileCompletion(VoiceTranscript.Update transcript) {
        if (completedContext == null || transcript.revision <= completedContext.revision
                || transcript.utteranceHypotheses.isEmpty()) return;
        boolean sameEndpoint = transcript.utteranceId == completedContext.utteranceId;
        boolean nextEndpoint = transcript.utteranceId > completedContext.utteranceId
                && transcript.previousUtteranceId == completedContext.utteranceId;
        if (!sameEndpoint && !nextEndpoint) return;
        String actual = sameEndpoint ? transcript.utteranceHypotheses.get(0) : transcript.previousPrimaryText;
        boolean truncated = sameEndpoint ? transcript.primaryTextTruncated : transcript.previousPrimaryTextTruncated;
        List<String> original = TextMatch.tokens(completedContext.utteranceText), revised = TextMatch.tokens(actual);
        if (!truncated && original.equals(revised)) return;
        // Growing actual text does not invalidate an already witnessed prefix.
        // Crossing an endpoint still requires exact final-primary equality against
        // a separately proved progress snapshot; this is not permission to drop its suffix.
        if (!truncated && (!sameEndpoint || !transcript.primaryContextTruncated)
                && revised.size() > original.size() && revised.subList(0, original.size()).equals(original)) return;
        SourceContext old = completedContext, before = completionPrefix;
        completedContext = completionParent;
        progressContext = before != null && before.sourceId.equals(old.sourceId) ? before : null;
        progressPrevious = null;
        completionParent = completionPrefix = null;
        // A coalesced final may shorten a complete-looking partial to a literal
        // exact prefix. Its real final is carried by the next endpoint. Only that
        // prefix, with the already proved preceding context, can be restored.
        if (nextEndpoint && !truncated && before != null && completedContext != null
                && !revised.isEmpty() && revised.size() < original.size()
                && (before.utteranceId != old.utteranceId || revised.size() > TextMatch.tokens(before.utteranceText).size())
                && original.subList(0, revised.size()).equals(revised)) {
            progressContext = new SourceContext(old, before, actual);
            progressPrevious = before;
        }
    }

    private boolean nextSource(String candidateId, int candidateOrdinal, String currentId, int currentOrdinal) {
        if (completedContext == null || !candidateId.startsWith("Q:")
                || candidateOrdinal != completedContext.ordinal + 1) return false;
        // An N-best alternative may already have displayed this next ayah. Revised text
        // in the same utterance can still confirm it, but cannot jump farther ahead.
        return completedContext.sourceId.equals(currentId) && completedContext.ordinal == currentOrdinal
                || candidateId.equals(currentId) && candidateOrdinal == currentOrdinal;
    }

    private SourceContext continuationBase(String candidateId, VoiceTranscript.Update transcript) {
        if (progressContext != null && progressContext.sourceId.equals(candidateId)) {
            if (transcript.utteranceId == progressContext.utteranceId) return progressPrevious;
            if (transcript.utteranceId > progressContext.utteranceId
                    && transcript.previousUtteranceId == progressContext.utteranceId) return progressContext;
        }
        return completedContext;
    }

    private String continuationText(SourceContext base, String candidateId, VoiceTranscript.Update transcript, String utterance) {
        if (base != null && transcript.utteranceId == base.utteranceId)
            return sameEndpointSuffix(base, transcript, utterance);
        if (!committedPrefixMatches(base, transcript, utterance)) return null;
        String witness = base.sourceId.equals(candidateId) ? base.sourceText + " " + utterance : utterance;
        return witness.equals(VoiceTranscript.trailingQuery(witness, VoiceTranscript.SEARCH_TOKENS)) ? witness : null;
    }

    private String sameEndpointSuffix(SourceContext base, VoiceTranscript.Update transcript, String utterance) {
        if (transcript.revision <= base.revision || transcript.primaryTextTruncated || transcript.primaryContextTruncated
                || transcript.utteranceHypotheses.isEmpty() || transcript.primaryContextHypotheses.isEmpty()) return null;
        List<String> before = TextMatch.tokens(base.utteranceText), beforeRolling = TextMatch.tokens(base.rollingText);
        List<String> primary = TextMatch.tokens(transcript.utteranceHypotheses.get(0));
        List<String> primaryRolling = TextMatch.tokens(transcript.primaryContextHypotheses.get(0));
        if (before.isEmpty() || beforeRolling.isEmpty() || primary.size() <= before.size()
                || !primary.subList(0, before.size()).equals(before)
                || primaryRolling.size() <= beforeRolling.size()
                || !primaryRolling.subList(0, beforeRolling.size()).equals(beforeRolling)) return null;
        List<String> current = TextMatch.tokens(utterance);
        if (current.size() <= before.size() || !current.subList(0, before.size()).equals(before)) return null;
        List<String> suffix = current.subList(before.size(), current.size());
        List<String> expected = new ArrayList<>(beforeRolling);expected.addAll(suffix);
        boolean paired = false;
        for (int index = 0; index < Math.min(3, transcript.primaryContextHypotheses.size()); index++)
            if (expected.equals(TextMatch.tokens(transcript.primaryContextHypotheses.get(index)))) { paired = true; break; }
        if (!paired) return null;
        // These are recognized normalized words from an exactly witnessed growing
        // primary. SourceText still supplies every displayed character and offset.
        String witness = String.join(" ", suffix);
        return witness.equals(VoiceTranscript.trailingQuery(witness, VoiceTranscript.SEARCH_TOKENS)) ? witness : null;
    }

    private boolean committedPrefixMatches(SourceContext base, VoiceTranscript.Update transcript, String utterance) {
        // Silence/no-match requests may consume IDs without committing any speech.
        // The actual previous final, not numeric consecutiveness, proves adjacency.
        if (base == null || transcript.utteranceId <= base.utteranceId
                || transcript.previousUtteranceId != base.utteranceId || transcript.revision <= base.revision
                || transcript.primaryTextTruncated || transcript.previousPrimaryTextTruncated
                || !TextMatch.tokens(base.utteranceText).equals(TextMatch.tokens(transcript.previousPrimaryText))) return false;
        String witnessedBoundary = base.sourceText + " " + utterance;
        // Tail equality cannot prove a boundary after truncation hides a changed prefix
        // or all of the predecessor. Keep the entire confirmed source as witness,
        // including when the provider divided that source into several utterances.
        if (!witnessedBoundary.equals(VoiceTranscript.trailingQuery(witnessedBoundary,
                VoiceTranscript.SEARCH_TOKENS))) return false;
        String expected = VoiceTranscript.trailingQuery(base.rollingText + " " + utterance,
                VoiceTranscript.SEARCH_TOKENS);
        // Only the actually committed primary context can prove a consumed boundary.
        // Historical alternatives are useful for search, but cannot erase a later primary
        // correction or pair an accepted secondary with a different committed primary.
        List<String> expectedWords = TextMatch.tokens(expected);
        for (int index = 0; index < Math.min(3, transcript.primaryContextHypotheses.size()); index++)
            // Final punctuation/diacritics may differ from an already matched partial.
            // Compare the full normalized word sequence, never an inferred source
            // replacement. An added/changed negative or other word still rejects it.
            if (expectedWords.equals(TextMatch.tokens(transcript.primaryContextHypotheses.get(index)))) return true;
        return false;
    }

    private static boolean wholeUtterance(Match match, String utterance) {
        return match != null && !match.wholeSourceKeys.isEmpty()
                && match.wholeSourceKeys.equals(TextMatch.tokens(utterance));
    }

    private static boolean sourcePrefix(Match match, String utterance) {
        List<String> spoken = TextMatch.tokens(utterance);
        return match != null && !spoken.isEmpty() && spoken.size() <= match.prefixSourceKeys.size()
                && match.prefixSourceKeys.subList(0, spoken.size()).equals(spoken);
    }

    private Candidate accepted(Candidate candidate) {
        lastAcceptedId = candidate.id;
        lastAcceptedEvidence = lastEvidence;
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
                && (shortContinuation || match.matched >= 2 && match.tailTokens >= 2
                    && (match.exact >= 2 || candidate.id.startsWith("Q:") && match.exact >= 1
                        && match.supportedWords() == match.matched && match.density == 1 && match.coverage == 1));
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
        return align(new PreparedSource(original), spoken, preferredCodePoint);
    }

    private static Match align(PreparedSource prepared, String spoken, int preferredCodePoint) {
        SourceText source = prepared.source;
        List<String> query = new ArrayList<>(TextMatch.tokens(spoken));
        // The reader may already have retained a boundary particle outside a
        // ten-word phrase. It still needs its own source witness below.
        if (query.size() > MAX_QUERY_TOKENS) {
            // Keep the whole bounded negative run before the ordinary window.
            // An excessive run abstains instead of dropping context or growing
            // the alignment matrix without a bound.
            int from = QueryContext.start(query, query.size() - MAX_QUERY_TOKENS, MAX_QUERY_TOKENS);
            if (from < 0) return null;
            // Ambiguous particles such as ما are deliberately not global negatives.
            // Retain the adjacent one too, including before a protected negative run.
            if (from > 0 && VoiceTranscript.preserveBoundaryWord(query.get(from - 1))) from--;
            query = new ArrayList<>(query.subList(from, query.size()));
        }
        boolean retainedBoundaryWord = !query.isEmpty() && VoiceTranscript.preserveBoundaryWord(query.get(0));
        int m = query.size(), n = source.tokens.size();
        if (m == 0 || n == 0 || n > MAX_SOURCE_TOKENS) return null;
        String[] keys = prepared.keys;
        // Every alignment must end on the newest word. Most nearby ayahs can
        // therefore be rejected before allocating or filling the alignment matrix.
        boolean possible = false;
        for (int index = 0; index < n; index++) {
            if (kind(query.get(m - 1), keys[index], prepared.alifs[index]) != 0) { possible = true; break; }
        }
        if (!possible) return null;
        String alignedInput = String.join(" ", query);
        int width = n + 1;
        float[] scores = new float[(m + 1) * width];
        byte[] path = new byte[scores.length];
        byte[] kinds = new byte[scores.length];
        for (int q = 1; q <= m; q++) {
            if (Thread.currentThread().isInterrupted()) return null;
            for (int s = 1; s <= n; s++) {
                int at = q * width + s;
                int kind = kind(query.get(q - 1), keys[s - 1], prepared.alifs[s - 1]);
                kinds[at] = (byte) kind;
                float diagonal = scores[at - width - 1] + (kind == 2 ? 4f : kind == 3 ? 3.8f : kind == 1 ? 2.5f : -3f);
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
            int writtenAlifs = 0;
            boolean[] matchedQuery = new boolean[m];
            while (q > 0 && s > 0) {
                int at = q * width + s;
                if (path[at] == 0) break;
                if (path[at] == 1) {
                    if (kinds[at] > 0) {
                        count++; if (kinds[at] == 2) exact++;
                        if (kinds[at] == 3) writtenAlifs++;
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
            // Context kept explicitly at the cutoff requires its own source witness,
            // including ambiguous ما without declaring it a negation everywhere.
            boolean polarity = !retainedBoundaryWord || matchedQuery[0];
            for (int index = 0; index < m; index++) if (TextMatch.negative(query.get(index)) && !matchedQuery[index]) { polarity = false; break; }
            if (!polarity) continue;
            Match match = new Match(source, first, last, count, exact, m - firstQuery, tail, matchedQuery[m - 1], m,
                    writtenAlifs, alignedInput);
            int comparison = best == null ? -1 : compareEvidence(match, best);
            if (comparison < 0 || comparison == 0 && preferredCodePoint >= 0
                    && Math.abs((long) match.activeEnd - preferredCodePoint) < Math.abs((long) best.activeEnd - preferredCodePoint)) best = match;
        }
        return best;
    }

    private static final Set<String> INTERRUPTIONS = new HashSet<>(Arrays.asList("قال", "فقال", "يعني", "حدثنا", "اخبرنا"));
    private static boolean isInterruption(String key) { return INTERRUPTIONS.contains(key); }

    private static int kind(String query, String source, String alifForm) {
        if (query.equals(source)) return 2;
        if (TextMatch.negative(query) || TextMatch.negative(source)) return 0;
        if (query.equals(alifForm)) return 3;
        if (query.length() < 5 || source.length() < 5 || Math.abs(query.length() - source.length()) > 1) return 0;
        if (Character.UnicodeScript.of(query.codePointAt(0)) != Character.UnicodeScript.of(source.codePointAt(0))) return 0;
        // A long word must also retain a boundary anchor; avoid all-pairs phonetic collapse.
        if (query.charAt(0) != source.charAt(0) && query.charAt(query.length() - 1) != source.charAt(source.length() - 1)) return 0;
        return TextMatch.distance(query, source, 1) <= 1 ? 1 : 0;
    }
}
