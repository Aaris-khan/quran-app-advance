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
        public final int matched, exact, queryTokens, tailTokens, sourceTokens, activeWordIndex;
        /** Retrieval evidence only; never a probability of correctness or authenticity. */
        public final double score, coverage, density;
        public final boolean tailMatched;
        public final String sourceFingerprint;
        private final List<String> wholeSourceKeys, prefixSourceKeys;
        private final int suppliedQueryTokens;

        private Match(SourceText source, int first, int last, int matched, int exact,
                      int queryTokens, int tailTokens, boolean tailMatched, int suppliedQueryTokens) {
            SourceText.Token beginning = source.tokens.get(first), active = source.tokens.get(last);
            start = beginning.start; end = active.end;
            activeStart = active.start; activeEnd = active.end;
            this.matched = matched; this.exact = exact; this.queryTokens = queryTokens;
            this.suppliedQueryTokens = suppliedQueryTokens;
            sourceTokens = source.tokens.size();
            activeWordIndex = last;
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
    }

    public static final class Candidate {
        public final String id;
        public final int ordinal;
        public final Match match;
        private final boolean singleWordAyahBody;
        private final List<String> wholeBodyKeys;
        // Only the worker's primary-source checks can authorize these exceptions.
        private final String restartWitness;
        private final boolean localStep;
        /** Permission to show the next opening only. Never evidence of speech in that ayah. */
        public final boolean primaryEnding;
        public boolean isReposition() { return restartWitness != null; }
        public Candidate(String id, int ordinal, Match match) {
            this(id, ordinal, match, false, Collections.emptyList());
        }
        private Candidate(String id, int ordinal, Match match, boolean singleWordAyahBody, List<String> wholeBodyKeys) {
            this(id, ordinal, match, singleWordAyahBody, wholeBodyKeys, null, false);
        }
        private Candidate(String id, int ordinal, Match match, boolean singleWordAyahBody,
                          List<String> wholeBodyKeys, String restartWitness, boolean localStep) {
            this(id, ordinal, match, singleWordAyahBody, wholeBodyKeys, restartWitness, localStep, false);
        }
        private Candidate(String id, int ordinal, Match match, boolean singleWordAyahBody,
                          List<String> wholeBodyKeys, String restartWitness, boolean localStep, boolean primaryEnding) {
            this.restartWitness = restartWitness;
            this.localStep = localStep;
            this.primaryEnding = primaryEnding;
            if (id == null || id.isEmpty() || match == null) throw new IllegalArgumentException("Voice evidence");
            this.id = id; this.ordinal = ordinal; this.match = match;
            this.singleWordAyahBody = singleWordAyahBody;
            this.wholeBodyKeys = wholeBodyKeys;
        }
        public Candidate(Ayah ayah, Match match) { this(ayah.id, ayah.ordinal, match); }

        private Candidate withPrimaryEnding() {
            return new Candidate(id, ordinal, match, singleWordAyahBody, wholeBodyKeys, restartWitness, localStep, true);
        }
    }

    private String lastEvidence = "", contenderId = "";
    private String lastAcceptedId = "";
    private String lastAcceptedEvidence = "";
    private int lastAcceptedEnd = -1;
    private long contenderSinceMs;
    private int confirmations, contenderMatched, contenderActiveEnd;
    private SourceContext completedContext, progressContext, progressPrevious;
    private SourceContext completionParent, completionPrefix;
    private long lastTranscriptRevision = -1, lastAcceptedUtterance = -1;
    private String lastAcceptedPrimary = "";
    // An exact ending heard as the very first fragment can locate the reader.
    // Wait for the provider to commit that fragment before hiding its line.
    private String pendingEndingPrimary;
    // Normalized words of the current provider endpoint, only while every
    // increment has been accounted for at the accepted source position.
    private List<String> localPrefix = Collections.emptyList();
    private VoiceTranscript.ReaderProgress verifiedProgress;
    private OpeningProof openingProof;

    /** The provider can end a segment in the middle of a shared opening.
     * Keep only the verified words, never an inferred or competing phrase. */
    private static final class OpeningProof {
        final String id;
        final long utterance, revision;
        final List<String> words, primary;
        final VoiceTranscript.ReaderProgress progress;
        final Candidate target; // Null while a shared opening still needs another word.

        OpeningProof(String id, List<String> words, VoiceTranscript.Update update, Candidate target) {
            this.id = id;
            this.target = target;
            this.words = words;
            primary = TextMatch.tokens(update.utteranceHypotheses.get(0));
            progress = update.progress;
            utterance = update.utteranceId;
            revision = update.revision;
        }

        List<String> extend(VoiceTranscript.Update update) {
            List<String> next;
            if (update.primaryTextTruncated || update.previousPrimaryTextTruncated) {
                next = update.appendedSince(progress);
                if (next == null) return null;
            } else if (update.utteranceId == utterance) {
                next = TextMatch.tokens(update.utteranceHypotheses.get(0));
                int length = primary.size();
                if (next.size() < length || !next.subList(0, length).equals(primary)) return null;
                next = next.subList(length, next.size());
            } else {
                if (update.previousUtteranceId != utterance
                        || !primary.equals(TextMatch.tokens(update.previousPrimaryText))) return null;
                next = TextMatch.tokens(update.utteranceHypotheses.get(0));
            }
            if (words.size() + next.size() > MAX_QUERY_TOKENS) return null;
            List<String> result = new ArrayList<>(words);
            result.addAll(next);
            return result;
        }
    }

    // A partial typically revisits the same page several times a second. Keep immutable
    // source data only, never microphone text or alignment matrices, between callbacks.
    private static final class Prepared {
        final SourceText source;
        final String[] keys, withAlif;
        boolean containsWord(String key) {
            for (int i = 0; i < keys.length; i++)
                if (key.equals(keys[i]) || key.equals(withAlif[i])) return true;
            return false;
        }
        Prepared(String original) {
            source = new SourceText(original);
            int count = source.tokens.size();
            if (count > MAX_SOURCE_TOKENS) {
                keys = withAlif = new String[0];
                return;
            }
            keys = new String[count];
            withAlif = new String[count];
            boolean smallAlif = original.indexOf('\u0670') >= 0;
            int cursor = 0, codePoint = 0;
            for (int i = 0; i < count; i++) {
                SourceText.Token token = source.tokens.get(i);
                keys[i] = TextMatch.normalize(token.key);
                if (smallAlif) {
                    // Advance once through the original, including supplementary characters.
                    int start = original.offsetByCodePoints(cursor, token.start - codePoint);
                    cursor = original.offsetByCodePoints(start, token.end - token.start);
                    codePoint = token.end;
                    String word = original.substring(start, cursor);
                    // Only a small alif present in this exact source token can supply an
                    // ordinary written alif. This remains repaired, never exact evidence.
                    if (word.indexOf('\u0670') >= 0 && !TextMatch.negative(keys[i])) {
                        String form = Arabic.expandedAlif(word);
                        if (!form.equals(keys[i]) && !TextMatch.negative(form)) withAlif[i] = form;
                    }
                }
            }
        }
    }
    private final Map<String, Prepared> nearbySources = new LinkedHashMap<String, Prepared>(32, .75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Prepared> entry) { return size() > 32; }
    };
    private Prepared prepare(Ayah ayah) {
        Prepared value = nearbySources.get(ayah.id);
        if (value == null || !value.source.original.equals(ayah.arabic)) {
            value = new Prepared(ayah.arabic);
            nearbySources.put(ayah.id, value);
        }
        return value;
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
        lastTranscriptRevision = lastAcceptedUtterance = -1;
        lastAcceptedPrimary = "";
        pendingEndingPrimary = null;
        openingProof = null;
        verifiedProgress = null;
        localPrefix = Collections.emptyList();
        nearbySources.clear();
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
        List<String> actual = wholePrimaryTokens(transcript);
        return ayah == null || actual.isEmpty() ? null : wholePrimaryMatch(new Prepared(ayah.arabic), actual);
    }

    private static List<String> wholePrimaryTokens(VoiceTranscript.Update transcript) {
        if (transcript == null || transcript.primaryTextTruncated || transcript.previousPrimaryTextTruncated
                || transcript.primaryContextTruncated || transcript.primaryContextHypotheses.isEmpty())
            return Collections.emptyList();
        return TextMatch.tokens(transcript.primaryContextHypotheses.get(0));
    }

    private static Match wholePrimaryMatch(Prepared prepared, List<String> actual) {
        SourceText source = prepared.source;
        int count = source.tokens.size();
        if (count < 2 || count != actual.size() || count > MAX_QUERY_TOKENS) return null;
        for (int index = 0; index < count; index++)
            if (!actual.get(index).equals(prepared.keys[index])) return null;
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
        SourceText source = prepare(ayah).source;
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

    public static final int REVISIT_RADIUS = 3;

    /**
     * Score the whole local neighborhood before deciding whether a corpus lookup is
     * necessary. Alternatives compete normally but cannot alone authorize a reversal.
     */
    public boolean addLocalCandidates(Map<String, Candidate> out, List<Ayah> nearby, List<String> phrases,
                                      VoiceTranscript.Update update, String currentId, int ordinal) {
        if (update.revision <= lastTranscriptRevision || update.utteranceHypotheses.isEmpty()) return false;
        reconcileCompletion(update);
        boolean localOnly = out.isEmpty();
        List<List<String>> queries = new ArrayList<>();
        for (String phrase : phrases) queries.add(TextMatch.tokens(phrase));
        alignFreshSpeech(queries, nearby, update, currentId, ordinal);
        List<String> wholePrimary = wholePrimaryTokens(update);
        String primary = update.utteranceHypotheses.get(0);
        String witness = primaryWitness(update, currentId, ordinal, primary);
        List<String> words = witness == null ? Collections.emptyList() : TextMatch.tokens(witness);
        List<String> fresh = afterLocalPrefix(update, currentId);
        List<String> extension = currentExtension(currentId, primary, fresh);
        Prepared active = nearbySources.get(currentId);
        boolean atEnd = active != null && currentId.equals(lastAcceptedId)
                && tokenAfter(active, lastAcceptedEnd) == active.keys.length;
        // An uninterrupted run may outlive the display window. Its addition
        // can only prove immediate forward steps, never a restart or a skip.
        List<String> forward = fresh != null ? fresh : clippedAddition(update, currentId);
        boolean repeated = update.utteranceHypotheses.size() > 1 && repeatsPreviousPrimary(update);
        boolean primaryOnly = update.utteranceHypotheses.size() == 1 || repeated;
        if (localOnly && primaryOnly && active != null && !atEnd && forward != null
                && (repeated || fresh == null || fresh.size() == 1 && update.previousUtteranceId == lastAcceptedUtterance)) {
            int next = tokenAfter(active, lastAcceptedEnd);
            int count = forward.size();
            if (next > 0 && next + count <= active.keys.length
                    && forward.equals(Arrays.asList(active.keys).subList(next, next + count))) {
                Match step = new Match(active.source, next, next + count - 1, count, count,
                        count, Math.min(6, count), true, count);
                out.put(currentId, new Candidate(currentId, ordinal, step, false, Collections.emptyList(), null, true));
                return true;
            }
        }
        OpeningProof prior = openingProof;
        openingProof = null;
        if (localOnly && primaryOnly && active != null && currentId.equals(lastAcceptedId)
                && (atEnd || forward != null || prior != null)
                && verifiedOpening(out, nearby, active, ordinal, update, forward, prior)) return true;
        if (localOnly && atEnd && ordinal >= 0 && fresh != null && fresh.size() == 1
                && fresh.get(0).length() >= 7 && !update.primaryContextTruncated
                && joinedOpening(out, nearby, active, currentId, ordinal, fresh, update.utteranceHypotheses))
            return true;
        if (localOnly && ordinal >= 0 && active != null && fresh != null && extension.isEmpty()
                && fresh.size() <= 2 && queries.size() == 1 && update.utteranceHypotheses.size() == 1
                && shortBoundary(out, nearby, active, currentId, ordinal, fresh)) return true;
        // Some services repeat the previous ending as an alternative at
        // every new endpoint. It can otherwise outscore the new primary
        // until three or four words have arrived, or rewind a long ayah.
        if (localOnly && ordinal >= 0 && active != null && fresh != null
                && fresh.size() >= 2 && fresh.size() <= 3 && extension.isEmpty()
                && update.previousUtteranceId == lastAcceptedUtterance
                && update.utteranceHypotheses.size() > 1
                && resolveRepeatedEnding(out, nearby, active, ordinal, fresh, update.utteranceHypotheses))
            return true;
        // A continuously growing, verified primary inside the locked ayah
        // has an exact next position. Do not run fourteen alignments for it.
        if (localOnly && queries.size() == 1 && update.utteranceHypotheses.size() == 1
                && !extension.isEmpty() && active != null && fresh != null) {
            int end = tokenAfter(active, lastAcceptedEnd) + fresh.size();
            int start = end - extension.size(), exact = 0;
            for (int i = 0; i < extension.size(); i++)
                if (extension.get(i).equals(active.keys[start + i])) exact++;
            if (exact >= 2 && agreesAt(active, start, extension)) {
                Match step = new Match(active.source, start, end - 1, extension.size(), exact,
                        extension.size(), Math.min(6, extension.size()), true, extension.size());
                out.put(currentId, new Candidate(currentId, ordinal, step));
                return true;
            }
        }
        // A provider's alternative may repeat the old ending verbatim. Its
        // rolling context must not outvote a distinctive PRIMARY opening.
        // This shortcut needs the actual, unchanged accepted prefix, even
        // when the rolling ten-word display has already moved past it.
        if (localOnly && ordinal >= 0 && active != null && fresh != null
                && fresh.size() >= 3 && fresh.size() <= 10 && extension.isEmpty()) {
            if (adjacentOpening(out, nearby, active, fresh, ordinal)) return true;
        }
        boolean interrupted = false;
        if (atEnd && fresh != null && fresh.size() == 1 && !queries.isEmpty()) {
            // The first word of the next verse can occur near the end of the
            // completed one (26:87–88). Do not let history rewind the marker.
            queries.set(0, fresh);
        } else if (!extension.isEmpty() && !queries.isEmpty()) {
            // A proven continuation can outlive the rolling search window.
            // Earlier ayahs must not vote again against the current word.
            queries.set(0, extension);
        } else if (fresh != null && fresh.size() >= 2 && fresh.size() <= MAX_QUERY_TOKENS
                && startsNewPassage(nearby, currentId, ordinal, fresh)) {
            // A provider can keep appending even when the reader turns back
            // mid-ayah. Score competitors on the same new words. Never trim
            // an alternative on the strength of the primary alone.
            words = fresh;
            interrupted = !atEnd;
            witness = String.join(" ", fresh);
            if (!queries.isEmpty()) queries.set(0, fresh);
        }
        // A new single-word endpoint after a proved boundary cannot establish
        // a distant location. Still run local alignment for one-word ayahs.
        boolean anchored = (words.size() == 1 && completedContext != null && completedContext.sourceId.equals(currentId))
                || (atEnd && fresh != null && fresh.size() == 1 && queries.size() == 1);
        for (Ayah ayah : nearby) {
            if (Thread.currentThread().isInterrupted() || out.size() >= MAX_CANDIDATES) break;
            Prepared prepared = prepare(ayah);
            int preferred = preferredCodePointFor(ayah.id);
            Match best = null;
            for (List<String> query : queries) {
                Match match = align(prepared, query, preferred);
                if (match != null && (best == null || compareEvidence(match, best) < 0)) best = match;
            }
            boolean current = ayah.id.equals(currentId), next = ordinal >= 0 && ayah.ordinal == ordinal + 1;
            // The first word of a local opening cannot yet identify a distant
            // passage. Avoid holding up the next partial on two corpus scans.
            if (fresh != null && fresh.size() == 1 && queries.size() == 1
                    && Math.abs(ayah.ordinal - ordinal) <= REVISIT_RADIUS && literalPrefix(prepared, fresh))
                anchored = true;
            Match continuation = nextSource(ayah.id, ayah.ordinal, currentId, ordinal)
                    ? alignContinuation(ayah, update) : null;
            if (continuation != null && (best == null || compareEvidence(continuation, best) < 0)) best = continuation;
            if (current || next) {
                Match whole = wholePrimaryMatch(prepared, wholePrimary);
                if (whole != null && (best == null || compareEvidence(whole, best) < 0)) best = whole;
            }
            Candidate candidate = null;
            // Letter names belong only to the selected opening. They cannot
            // prove an exact quotation, complete a source or select a Surah.
            if (current && ordinal >= 0 && !update.primaryTextTruncated
                    && (ayah.number == 1 || ayah.surah == 42 && ayah.number == 2)) {
                int at = OpeningLetters.heardAt(ayah, Arabic.tolerant(primary));
                if (at >= 0 && at < prepared.keys.length && preferred <= prepared.source.tokens.get(at).end) {
                    Match letters = new Match(prepared.source, at, at, 1, 0, 1, 1, true, TextMatch.tokens(primary).size());
                    candidate = new Candidate(ayah.id, ayah.ordinal, letters, false, Collections.emptyList(), null, true);
                }
            }
            // An untruncated primary may have lost its spaces or used ordinary
            // alif. A partial span with fewer than two literal words is useful
            // only inside the current source. A move needs the entire next ayah.
            if ((current || next) && ordinal >= 0 && !words.isEmpty() && (best == null || best.exact < 2)) {
                Match opening = localPassage(prepared, words, ayah, current);
                if (opening != null && (best == null || compareEvidence(opening, best) <= 0))
                    candidate = new Candidate(ayah.id, ayah.ordinal, opening, false, Collections.emptyList(), null, true);
            }
            // A two-word primary opening can use the ordinary spelling of
            // one printed small alif (مالك يوم). Keep the true exact count.
            if ((current || next) && ordinal >= 0 && words.size() == 2 && best != null
                    && best.matched < 3 && best.exact < 2 && words.get(0).length() + words.get(1).length() >= 7) {
                // In the selected first ayah only, the two words may be the
                // entire body after the printed Bismillah. Keep source offsets.
                int start = current && prepared.keys.length == BISMILLAH_KEYS.size() + 2
                        && printedBismillah(ayah, prepared) && !agreesAt(prepared, 0, words)
                        ? BISMILLAH_KEYS.size() : 0;
                if (agreesAt(prepared, start, words)
                        && words.get(0).equals(prepared.keys[start]) != words.get(1).equals(prepared.keys[start + 1])) {
                    Match opening = new Match(prepared.source, start, start + 1, 2, 1, 2, 2, true, 2);
                    candidate = new Candidate(ayah.id, ayah.ordinal, opening, false, Collections.emptyList(), null, true);
                }
            }
            if (ordinal >= 0 && !current && !next && extension.isEmpty()) {
                Match restart = restartMatch(prepared, ayah.ordinal - ordinal, words);
                if (restart != null && (best == null || compareEvidence(restart, best) <= 0)) {
                    candidate = new Candidate(ayah.id, ayah.ordinal, restart, false, Collections.emptyList(), witness, false);
                }
            }
            // After a long silence, the recognizer has discarded its phrase. One
            // exact next word can resume within the locked ayah, never select another.
            if (current && preferred >= 0 && words.size() == 1 && update.previousUtteranceId < 0
                    && lastAcceptedUtterance >= 0 && update.utteranceId > lastAcceptedUtterance
                    && (best == null || best.matched <= 1)) {
                for (int i = 1; i < prepared.keys.length; i++) {
                    if (prepared.source.tokens.get(i - 1).end != preferred || !words.get(0).equals(prepared.keys[i])) continue;
                    Match step = new Match(prepared.source, i, i, 1, 1, 1, 1, true, 1);
                    candidate = new Candidate(ayah.id, ayah.ordinal, step, false, Collections.emptyList(), null, true);
                    break;
                }
            }
            if (candidate == null && best != null) candidate = quranCandidate(ayah, best, phrases);
            if (candidate == null) continue;
            out.put(ayah.id, candidate);
            // Before a reading position is established, a local ending alone
            // (e.g. the last two words of the Bismillah) must not suppress a
            // lookup for a longer, intact primary spanning several other ayahs.
            boolean suffixOnly = lastAcceptedUtterance < 0 && words.size() >= 5
                    && candidate.match.suppliedQueryTokens >= candidate.match.queryTokens + 2;
            if (candidate.isReposition() || (current || next) && !suffixOnly && eligible(candidate, currentId, ordinal)
                    && candidate.match.coverage >= .75) anchored = true;
        }
        // Some recognizers truncate the first word after a boundary. A
        // verified predecessor plus a distinctive second word can confirm
        // the adjacent line, without certifying the typo as a literal.
        if (!anchored && localOnly && atEnd && fresh != null && fresh.size() == 2
                && queries.size() == 1 && update.utteranceHypotheses.size() == 1) {
            Candidate opening = nextOpening(nearby, fresh, ordinal);
            if (opening != null) {
                out.put(opening.id, opening);
                anchored = true;
            }
        }
        // After a verified boundary, one bad input token must not poison
        // the entire rolling phrase. Use only an unambiguous exact forward
        // run. A skipped token is never used as source-completion evidence.
        if (!anchored && localOnly && atEnd && fresh != null && queries.size() == 1
                && update.utteranceHypotheses.size() == 1 && fresh.size() >= 3 && fresh.size() <= 10) {
            Candidate recovered = forwardRun(nearby, fresh, ordinal);
            if (recovered != null) {
                out.put(recovered.id, recovered);
                anchored = true;
            }
        }
        // A cumulative provider can retain several earlier bad words
        // indefinitely. A complete, distinctive new ayah can independently
        // restore a local position without certifying the earlier speech.
        if (!anchored && localOnly && ordinal >= 0 && !update.primaryTextTruncated
                && !update.previousPrimaryTextTruncated && update.utteranceHypotheses.size() == 1
                && queries.size() == 1 && queries.get(0).size() >= 6) {
            Candidate recovered = wholeForwardAyah(nearby, ordinal, primary);
            if (recovered != null) {
                out.put(recovered.id, recovered);
                anchored = true;
            }
        }
        if (localOnly && queries.size() == 1 && (atEnd || interrupted)
                && ambiguousDirection(out, currentId, ordinal, atEnd)) {
            out.clear();
            return true;
        }
        return anchored;
    }

    // A secondary can be a replay of the previous final, even after the
    // primary has moved several words into a new verse. A single unrelated
    // alternative restores normal competition between all hypotheses.
    private static boolean repeatsPreviousPrimary(VoiceTranscript.Update update) {
        if (update.previousUtteranceId < 0 || update.previousPrimaryTextTruncated) return false;
        List<String> previous = TextMatch.tokens(update.previousPrimaryText);
        for (int i = 1; i < update.utteranceHypotheses.size(); i++) {
            List<String> other = TextMatch.tokens(update.utteranceHypotheses.get(i));
            int start = previous.size() - other.size();
            if (start < 0 || other.isEmpty() || !other.equals(previous.subList(start, previous.size()))) return false;
        }
        return true;
    }

    /** Prefer an exact, uninterrupted opening over the rolling tail of the completed ayah. */
    private boolean verifiedOpening(Map<String, Candidate> out, List<Ayah> nearby, Prepared current,
                                    int ordinal, VoiceTranscript.Update update, List<String> fresh, OpeningProof prior) {
        int cursor = tokenAfter(current, lastAcceptedEnd);
        if (cursor < 1) return false;
        int remaining = current.keys.length - cursor;
        // A single callback may contain both the ending and the next opening.
        // Account for the entire remaining line, including any negative word.
        if (remaining != 0 && fresh != null) {
            if (fresh.size() <= remaining || !agreesAt(current, cursor, fresh.subList(0, remaining))) return false;
            fresh = fresh.subList(remaining, fresh.size());
        }
        // Keep a short, fully accounted run across small ayahs. No verse
        // may be skipped, even if a later opening is a stronger text match.
        String firstId = null;
        int offset = 0, expected = ordinal + 1;
        for (Ayah next : nearby) {
            if (next.ordinal != expected || expected - ordinal > REVISIT_RADIUS) continue;
            if (firstId == null) firstId = next.id;
            if (fresh == null && prior != null && prior.id.equals(next.id)) fresh = prior.extend(update);
            // Truncation can remove the earlier proof. A shared fragment can
            // still suppress a rewind, but cannot authorize forward movement.
            boolean proved = fresh != null;
            if (!proved) {
                if (remaining != 0 || update.primaryTextTruncated || update.utteranceHypotheses.size() != 1
                        || update.previousUtteranceId != lastAcceptedUtterance) return false;
                fresh = TextMatch.tokens(update.utteranceHypotheses.get(0));
            }
            if (fresh.isEmpty() || fresh.size() > MAX_QUERY_TOKENS) return false;
            Prepared source = prepare(next);
            int count = Math.min(source.keys.length, fresh.size() - offset);
            List<String> prefix = fresh.subList(offset, offset + count);
            if (!agreesAt(source, 0, prefix)) return false;
            if (offset + count < fresh.size()) {
                if (!proved || !Arrays.asList(source.keys).equals(prefix)) return false;
                offset += count;
                expected++;
                continue;
            }
            // A rolling suffix must not rewind into a shared phrase from
            // the finished ayah. Wait for a distinctive word or a full match.
            boolean crossed = offset + remaining > 0;
            if (!crossed && count < source.keys.length) {
                boolean wait = count == 1;
                for (int i = 0; !wait && i + count <= current.keys.length; i++)
                    wait = agreesAt(current, i, prefix);
                if (!wait && update.utteranceHypotheses.size() > 1)
                    for (Ayah other : nearby) if (other.ordinal != next.ordinal && agreesAt(prepare(other), 0, prefix)) {
                        wait = true;
                        break;
                    }
                if (wait) {
                    if (proved) openingProof = new OpeningProof(firstId, fresh, update, null);
                    return true;
                }
            }
            if (!proved) return false;
            int exact = 0;
            for (int i = 0; i < count; i++) if (prefix.get(i).equals(source.keys[i])) exact++;
            if (exact < 2 && !(count == 1 && exact == 1 && (source.keys.length == 1 || crossed))) return false;
            Match step = new Match(source.source, 0, count - 1, count, exact, count, Math.min(count, 6), true, count);
            Candidate target = new Candidate(next, step);
            out.put(next.id, target);
            openingProof = new OpeningProof(firstId, prefix, update, target);
            return true;
        }
        return false;
    }

    /**
     * A provider may omit the space between two new words at a boundary.
     * Only a verified ending and an unambiguous opening of its direct
     * successor license a move. The result does not prove completion.
     */
    private boolean joinedOpening(Map<String, Candidate> out, List<Ayah> nearby, Prepared current,
                                  String currentId, int ordinal, List<String> fresh, List<String> alternatives) {
        String joined = fresh.get(0);
        if (WordSpacing.possibleJoinedNegative(joined) || VoiceTranscript.preserveBoundaryWord(joined))
            return false;
        for (int i = 1; i < alternatives.size(); i++) {
            List<String> other = TextMatch.tokens(alternatives.get(i));
            if (other.size() < 2 || other.size() > 10
                    || !agreesAt(current, current.keys.length - other.size(), other)) return false;
        }
        for (Ayah next : nearby) {
            if (next.ordinal != ordinal + 1 || !currentId.equals("Q:" + next.surah + ":" + (next.number - 1))) continue;
            Prepared successor = prepare(next);
            ArabicPassage.Span pair = ArabicPassage.openPair(fresh, successor.keys, successor.withAlif);
            if (pair == null || pair.start != 0 || !pair.spacing || pair.sounds != 0) return false;
            for (Ayah other : nearby) {
                Prepared source = prepare(other);
                if (source.containsWord(joined)) return true;
                for (int i = other.id.equals(next.id) ? 1 : 0; i + 1 < source.keys.length; i++) {
                    if (joinedAt(joined, source.keys[i], source, i + 1)
                            || joinedAt(joined, source.withAlif[i], source, i + 1)) return true;
                }
            }
            Match opening = fromPassage(successor, fresh, pair);
            out.put(next.id, new Candidate(next.id, next.ordinal, opening, false, Collections.emptyList(), null, true));
            return true;
        }
        return false;
    }

    private static boolean joinedAt(String joined, String first, Prepared source, int second) {
        if (first == null || !joined.startsWith(first)) return false;
        String remaining = joined.substring(first.length());
        return remaining.equals(source.keys[second]) || remaining.equals(source.withAlif[second]);
    }

    // The last or first word often disappears between speech segments. A
    // two-token partial can then rewind to the same pair in the old ayah.
    // Resolve only the direct neighbor. A tie holds the existing position.
    private boolean shortBoundary(Map<String, Candidate> out, List<Ayah> nearby, Prepared current,
                                  String currentId, int ordinal, List<String> fresh) {
        int cursor = tokenAfter(current, lastAcceptedEnd);
        if (cursor < 2 || current.keys.length - cursor > 1 || fresh.isEmpty()) return false;
        boolean dropped = cursor < current.keys.length;
        for (Ayah next : nearby) {
            if (next.ordinal != ordinal + 1 || !currentId.equals("Q:" + next.surah + ":" + (next.number - 1))) continue;
            Prepared source = prepare(next);
            if (source.keys.length < 2) return false;
            String first = fresh.get(0);
            if (fresh.size() == 1) {
                // A missing ending AND a lost space are insufficient on
                // their own. Do not replay the old source on this overlap.
                return dropped && joinedAt(first, source.keys[0], source, 1);
            }
            String second = fresh.get(1);
            int start = 0, count = 2;
            if (agreesAt(source, 0, fresh)) {
                if (!dropped) return false; // normal completion rule
            } else if (!dropped && agreesAt(source, 1, fresh)) {
                if (VoiceTranscript.preserveBoundaryWord(source.keys[0])
                        || WordSpacing.possibleJoinedNegative(source.keys[0])) return true;
                start = 1;
            } else {
                if (source.keys.length < 3) return false;
                // One joined pair plus one independent, literal neighbor.
                int join;
                if (second.equals(source.keys[2]) && joinedAt(first, source.keys[0], source, 1)) join = 0;
                else if (first.equals(source.keys[0]) && joinedAt(second, source.keys[1], source, 2)) join = 1;
                else return false;
                String compound = fresh.get(join);
                if (compound.length() < 5 || VoiceTranscript.preserveBoundaryWord(compound)
                        || WordSpacing.possibleJoinedNegative(compound)
                        || ArabicPassage.protectedWord(source.keys[join])
                        || ArabicPassage.protectedWord(source.keys[join + 1])) return true;
                count = 3;
            }
            if (dropped && (VoiceTranscript.preserveBoundaryWord(current.keys[cursor])
                    || VoiceTranscript.preserveBoundaryWord(current.keys[cursor - 1])
                    || WordSpacing.possibleJoinedNegative(current.keys[cursor]))) return true;
            String compact = first + second;
            if (compact.length() < (count == 3 ? 9 : 6) || compact.length() > 64) return true;
            for (Ayah other : nearby) {
                Prepared candidate = prepare(other);
                for (int i = 0; i < candidate.keys.length; i++) {
                    if (other.ordinal == next.ordinal && i == start) continue;
                    if (agreesAt(candidate, i, fresh) || sameLetters(candidate, i, compact, 0, 3)) return true;
                }
            }
            int exact = count == 3 ? 1 : (first.equals(source.keys[start]) ? 1 : 0)
                    + (second.equals(source.keys[start + 1]) ? 1 : 0);
            if (exact == 0) return true;
            Match step = new Match(source.source, start, start + count - 1, count, exact,
                    count, count, true, fresh.size());
            out.put(next.id, new Candidate(next.id, next.ordinal, step, false, Collections.emptyList(), null, true));
            return true;
        }
        return false;
    }

    private static boolean sameLetters(Prepared source, int i, String text, int at, int remaining) {
        if (at == text.length()) return true;
        if (remaining == 0 || i >= source.keys.length) return false;
        String plain = source.keys[i], expanded = source.withAlif[i];
        return text.startsWith(plain, at) && sameLetters(source, i + 1, text, at + plain.length(), remaining - 1)
                || expanded != null && text.startsWith(expanded, at)
                    && sameLetters(source, i + 1, text, at + expanded.length(), remaining - 1);
    }

    private boolean resolveRepeatedEnding(Map<String, Candidate> out, List<Ayah> nearby,
                                          Prepared current, int ordinal, List<String> fresh,
                                          List<String> alternatives) {
        int next = tokenAfter(current, lastAcceptedEnd);
        int missing = current.keys.length - next;
        if (next < 2 || missing > 1) return false;
        // Never discard a competing reading. Each secondary must be
        // wholly explained by the tail of the immediately preceding source.
        for (int i = 1; i < alternatives.size(); i++) {
            List<String> other = TextMatch.tokens(alternatives.get(i));
            if (other.size() < 2 + missing || other.size() > 10
                    || !agreesAt(current, current.keys.length - other.size(), other)) return false;
        }
        for (Ayah ayah : nearby) {
            if (ayah.ordinal != ordinal + 1) continue;
            Prepared successor = prepare(ayah);
            if (!literalPrefix(successor, fresh)) return false;
            // Hold rather than replay the old ending if this opening is
            // ambiguous. An omission needs stronger evidence than continuity.
            if (missing > 0) {
                if (VoiceTranscript.preserveBoundaryWord(current.keys[next - 1])
                        || VoiceTranscript.preserveBoundaryWord(current.keys[next])
                        || WordSpacing.possibleJoinedNegative(current.keys[next])) return true;
                // The regular gap resolver can use three words and their
                // context. Reserve the stricter length test for two words.
                if (fresh.size() >= 3) return false;
                if (String.join("", fresh).length() < 9) return true;
            }
            for (Ayah other : nearby) {
                Prepared source = prepare(other);
                for (int i = other.ordinal == ayah.ordinal ? 1 : 0; i + fresh.size() <= source.keys.length; i++)
                    if (agreesAt(source, i, fresh)) return true;
            }
            Match opening = literalRun(successor, fresh);
            if (opening != null) out.put(ayah.id, new Candidate(ayah, opening));
            return true;
        }
        return false;
    }

    /**
     * Recover from one or two lost words at an ayah break. Only a unique,
     * contiguous primary run in the immediate successor can override stale
     * alternatives. Never certify a gap, a clipped qualifier or a repeat.
     */
    private boolean adjacentOpening(Map<String, Candidate> out, List<Ayah> nearby, Prepared current, List<String> fresh, int ordinal) {
        int next = tokenAfter(current, lastAcceptedEnd);
        if (next < 1 || current.keys.length - next > 2) return false;
        for (int i = next - 1; i < current.keys.length; i++) {
            if (VoiceTranscript.preserveBoundaryWord(current.keys[i])
                    || WordSpacing.possibleJoinedNegative(current.keys[i])) return false;
        }
        for (Ayah ayah : nearby) {
            if (ayah.ordinal != ordinal + 1) continue;
            Prepared successor = prepare(ayah);
            for (int skip = 0; skip <= Math.min(1, fresh.size() - 3); skip++) {
                if (skip > 0 && (!Arabic.hasArabic(fresh.get(0))
                        || VoiceTranscript.preserveBoundaryWord(fresh.get(0))
                        || WordSpacing.possibleJoinedNegative(fresh.get(0)))) return false;
                List<String> opening = fresh.subList(skip, fresh.size());
                if (!agreesAt(successor, 0, opening)) continue;
                // A common opening may occur in the current ayah or twice
                // in the successor. When the last word was lost, hold the
                // current highlight for another word instead of rewinding.
                if (next < current.keys.length && opening.size() <= 5) {
                    if (literalRun(current, opening) != null) return true;
                    for (int i = 1; i + opening.size() <= successor.keys.length; i++)
                        if (agreesAt(successor, i, opening)) return true;
                }
                if (String.join("", opening).length() < (skip == 0 ? 8 : 10)) return false;
                Match match = literalRun(successor, opening);
                if (match == null || match.exact < 3) return false;
                for (Ayah other : nearby) {
                    Prepared source = prepare(other);
                    for (int i = other.ordinal == ayah.ordinal ? 1 : 0; i + opening.size() <= source.keys.length; i++)
                        if (agreesAt(source, i, opening)) {
                            // Even a partial repeat can cause a spurious
                            // backwards jump after a noisy first word.
                            return skip > 0 && next < current.keys.length && opening.size() <= 5
                                    && literalRun(current, opening.subList(1, opening.size())) != null;
                        }
                }
                // The optional intrusion contributes neither a match nor
                // completion evidence. Retain the full query's denominator.
                if (skip > 0) match = new Match(successor.source, 0, opening.size()-1,
                        opening.size(), match.exact, fresh.size(), Math.min(6, opening.size()), true, fresh.size());
                out.put(ayah.id, new Candidate(ayah, match));
                return true;
            }
            break;
        }
        return false;
    }

    private Candidate nextOpening(List<Ayah> nearby, List<String> fresh, int ordinal) {
        String first = fresh.get(0), second = fresh.get(1);
        if (first.length() < 4 || second.length() < 5 || first.length() > 32 || second.length() > 32
                || !Arabic.hasArabic(first) || !Arabic.hasArabic(second)
                || VoiceTranscript.preserveBoundaryWord(first) || WordSpacing.possibleJoinedNegative(first)
                || VoiceTranscript.preserveBoundaryWord(second)) return null;
        Candidate result = null;
        for (Ayah ayah : nearby) {
            Prepared source = prepare(ayah);
            for (int i = 1; i < source.keys.length; i++) {
                if (!second.equals(source.keys[i]) && !second.equals(source.withAlif[i])) continue;
                String opening = source.keys[i - 1];
                if (opening.length() < 4 || first.charAt(0) != opening.charAt(0)
                        || TextMatch.distance(first, opening, 1) > 1) continue;
                if (i != 1 || result != null || ayah.ordinal != ordinal + 1
                        || first.equals(opening) || first.equals(source.withAlif[0])
                        || VoiceTranscript.preserveBoundaryWord(opening)
                        || WordSpacing.possibleJoinedNegative(opening)) return null;
                int exact = second.equals(source.keys[1]) ? 1 : 0;
                Match pair = new Match(source.source, 0, 1, 2, exact, 2, 2, true, 2);
                result = new Candidate(ayah.id, ayah.ordinal, pair, false, Collections.emptyList(), null, true);
            }
        }
        return result;
    }

    private Candidate wholeForwardAyah(List<Ayah> nearby, int ordinal, String primary) {
        List<String> heard = TextMatch.tokens(primary);
        Candidate result = null;
        for (Ayah ayah : nearby) {
            if (ayah.ordinal <= ordinal || ayah.ordinal > ordinal + REVISIT_RADIUS) continue;
            Prepared source = prepare(ayah);
            int size = source.keys.length, start = heard.size() - size;
            if (size < 4 || size > 8 || start < 2 || !source.keys[0].equals(heard.get(start))
                    || !source.keys[size-1].equals(heard.get(heard.size()-1))) continue;
            List<String> run = heard.subList(start, heard.size());
            if (String.join("", run).length() < 14) continue;
            // Never trim a pending qualification off the new line. Require
            // two separate, unprotected words separating it from older noise.
            boolean unsafe = false;
            for (int i = start - 2; i < start; i++) {
                String word = heard.get(i);
                if (!Arabic.hasArabic(word) || VoiceTranscript.preserveBoundaryWord(word)
                        || WordSpacing.possibleJoinedNegative(word)) unsafe = true;
            }
            if (unsafe || !closeRun(source, 0, run)) continue;
            if (result != null) return null;
            for (Ayah other : nearby) {
                if (other.ordinal == ayah.ordinal) continue;
                Prepared alternative = prepare(other);
                for (int i = 0; i + size <= alternative.keys.length; i++)
                    if (closeRun(alternative, i, run)) return null;
            }
            int exact = 0;
            for (int i = 0; i < size; i++) if (run.get(i).equals(source.keys[i])) exact++;
            Match match = new Match(source.source, 0, size-1, size, exact, size,
                    Math.min(6,size), true, heard.size());
            result = new Candidate(ayah.id, ayah.ordinal, match, false, Collections.emptyList(), primary, false);
        }
        return result;
    }

    // Count competing near-copies as ambiguous too. The active word
    // itself and at least four words of the selected ayah must be literal.
    private static boolean closeRun(Prepared source, int start, List<String> run) {
        boolean edited = false;
        for (int i = 0; i < run.size(); i++) {
            String actual = source.keys[start+i], spoken = run.get(i);
            if (actual.equals(spoken)) continue;
            if (edited || run.size() < 5 || actual.length() < 4 || spoken.length() < 4
                    || VoiceTranscript.preserveBoundaryWord(spoken) || VoiceTranscript.preserveBoundaryWord(actual)
                    || WordSpacing.possibleJoinedNegative(actual) || WordSpacing.possibleJoinedNegative(spoken)
                    || TextMatch.distance(actual, spoken, 1) > 1) return false;
            edited = true;
        }
        return true;
    }

    private Candidate forwardRun(List<Ayah> nearby, List<String> fresh, int ordinal) {
        // Skip at most two provider intrusions and at most three ayahs.
        // Short quotations, competing locations, and missing qualifiers abstain.
        for (int skip = 0; skip <= Math.min(2, fresh.size() - 3); skip++) {
            if (skip > 0 && (VoiceTranscript.preserveBoundaryWord(fresh.get(skip - 1))
                    || WordSpacing.possibleJoinedNegative(fresh.get(skip - 1)))) return null;
            List<String> suffix = fresh.subList(skip, fresh.size());
            if (String.join("", suffix).length() < 11) return null;
            Candidate result = null;
            for (Ayah ayah : nearby) {
                Prepared source = prepare(ayah);
                Match match = literalRun(source, suffix);
                if (match == null) continue;
                if (result != null || ayah.ordinal <= ordinal || ayah.ordinal > ordinal + REVISIT_RADIUS
                        || match.exact < 3) return null;
                int start = match.activeWordIndex + 1 - suffix.size();
                for (int i = 0; i < start; i++)
                    if (VoiceTranscript.preserveBoundaryWord(source.keys[i])) return null;
                for (int i = start + 1; i + suffix.size() <= source.keys.length; i++)
                    if (agreesAt(source, i, suffix)) return null;
                // The leading noise is never a restart witness. Retain only
                // source offsets, and clear the old boundary on reposition.
                result = new Candidate(ayah.id, ayah.ordinal, match, false, Collections.emptyList(),
                        String.join(" ", fresh), false);
            }
            if (result != null) return result;
        }
        return null;
    }

    private boolean ambiguousDirection(Map<String, Candidate> candidates, String currentId, int ordinal, boolean atEnd) {
        Candidate here = candidates.get(currentId), next = null;
        for (Candidate candidate : candidates.values()) if (candidate.ordinal == ordinal + 1) next = candidate;
        // Adjacent verses may open alike (23:44–45). Do not rewind from
        // the end of a completed verse based on the shared opening alone.
        if (atEnd) return here != null && here.match.activeEnd < lastAcceptedEnd && next != null
                && !next.match.prefixSourceKeys.isEmpty() && samePassageEvidence(here.match, next.match);
        // Mid-ayah there is no reason to prefer the forward copy of the
        // same phrase (2:11–13). Wait for the first distinguishing word.
        for (Candidate earlier : candidates.values()) {
            if (earlier.ordinal >= ordinal || !earlier.isReposition()) continue;
            if (here != null && samePassageEvidence(earlier.match, here.match)
                    || next != null && samePassageEvidence(earlier.match, next.match)) return true;
        }
        return false;
    }

    private static Match restartMatch(Prepared source, int distance, List<String> words) {
        if (Math.abs(distance) > REVISIT_RADIUS || words.size() < 2) return null;
        Match match = literalRun(source, words);
        if (match == null) return null;
        // Two words must be a whole ayah or a substantial opening of
        // the immediate predecessor. Longer phrases may start mid-ayah.
        return words.size() >= 3 || !match.wholeSourceKeys.isEmpty()
                || distance == -1 && match.start == source.source.tokens.get(0).start
                && words.get(0).length() + words.get(1).length() >= 8 ? match : null;
    }

    private List<String> currentExtension(String currentId, String primary, List<String> fresh) {
        if (fresh == null || fresh.isEmpty() || fresh.size() > MAX_QUERY_TOKENS) return Collections.emptyList();
        Prepared source = nearbySources.get(currentId);
        if (source == null) return Collections.emptyList();
        int next = tokenAfter(source, lastAcceptedEnd);
        if (!agreesAt(source, next, fresh)) return Collections.emptyList();
        List<String> spoken = TextMatch.tokens(primary);
        int end = next + fresh.size();
        int length = fresh.size();
        while (length < Math.min(10, Math.min(spoken.size(), end))) {
            String word = spoken.get(spoken.size() - length - 1);
            int i = end - length - 1;
            if (!word.equals(source.keys[i]) && !word.equals(source.withAlif[i])) break;
            length++;
        }
        if (length < 2) return Collections.emptyList();
        return spoken.subList(spoken.size() - length, spoken.size());
    }

    private boolean startsNewPassage(List<Ayah> nearby, String currentId, int ordinal, List<String> fresh) {
        Prepared current = nearbySources.get(currentId);
        if (current == null) return false;
        int next = tokenAfter(current, lastAcceptedEnd);
        if (next < 0 || agreesAt(current, next, fresh)) return false;
        // Never split a qualifier from its predicate in an unfinished ayah.
        if (next < current.keys.length && VoiceTranscript.preserveBoundaryWord(current.keys[next - 1])) return false;
        for (Ayah ayah : nearby) {
            int distance = ayah.ordinal - ordinal;
            if (distance == 0 || Math.abs(distance) > REVISIT_RADIUS) continue;
            Prepared source = prepare(ayah);
            if (distance == 1 ? next == current.keys.length && agreesAt(source, 0, fresh)
                    : restartMatch(source, distance, fresh) != null) return true;
        }
        return false;
    }

    private List<String> clippedAddition(VoiceTranscript.Update update, String id) {
        if (!id.equals(lastAcceptedId) || !(update.primaryTextTruncated || update.previousPrimaryTextTruncated))
            return null;
        return update.appendedSince(verifiedProgress);
    }

    // Multiple complete endpoints can exceed the 24-word retrieval window.
    // Check the full prior final or the full growing primary, never just its
    // visible tail. This proof is local only and cannot select a distant page.
    private List<String> afterLocalPrefix(VoiceTranscript.Update update, String currentId) {
        if (localPrefix.isEmpty() || !lastAcceptedId.equals(currentId)
                || update.primaryTextTruncated || update.previousPrimaryTextTruncated
                || update.utteranceHypotheses.isEmpty()) return null;
        List<String> primary = TextMatch.tokens(update.utteranceHypotheses.get(0));
        if (update.utteranceId == lastAcceptedUtterance) {
            int split = localPrefix.size();
            if (primary.size() <= split || !primary.subList(0, split).equals(localPrefix)) return null;
            return primary.subList(split, primary.size());
        }
        return update.utteranceId > lastAcceptedUtterance && update.previousUtteranceId == lastAcceptedUtterance
                && localPrefix.equals(TextMatch.tokens(update.previousPrimaryText)) ? primary : null;
    }

    private static int tokenAfter(Prepared source, int end) {
        for (int i = 0; i < source.keys.length; i++) if (source.source.tokens.get(i).end == end) return i + 1;
        return -1;
    }

    private static boolean agreesAt(Prepared source, int start, List<String> words) {
        if (start < 0 || words.isEmpty() || start + words.size() > source.keys.length) return false;
        for (int i = 0; i < words.size(); i++) {
            String word = words.get(i);
            if (!word.equals(source.keys[start + i])
                    && (!word.equals(source.withAlif[start + i]) || TextMatch.negative(word))) return false;
        }
        return true;
    }

    private List<String> confirmLocalPrefix(Candidate accepted, VoiceTranscript.Update update,
                                             List<String> fresh, String previousId, int previousEnd, int previousOrdinal) {
        if (update == null || update.primaryTextTruncated || update.utteranceHypotheses.isEmpty()
                || !accepted.id.startsWith("Q:")) return Collections.emptyList();
        Prepared source = nearbySources.get(accepted.id);
        if (source == null) return Collections.emptyList();
        List<String> primary = TextMatch.tokens(update.utteranceHypotheses.get(0));
        int end = tokenAfter(source, accepted.match.activeEnd);
        // A confirmed pronunciation can delimit the next local partial.
        // Retain only the actual words supplied by the primary. They do
        // not count toward an exact whole-ayah or distant-location match.
        if (accepted.localStep && accepted.match.exact == 0 && accepted.match.matched == 1
                && (end == 1 || end == 5) && source.source.tokens.get(end - 1).key.equals(
                        OpeningLetters.readerKey(String.join(" ", primary), end == 5))) return primary;
        if (update.previousUtteranceId < 0 && (primary.size() >= 2 || accepted.match.sourceTokens == 1)
                && agreesAt(source, end - primary.size(), primary)) return primary;
        // Slow readers may start with one committed word per endpoint. A
        // literal, uncut primary history can establish the first local run.
        if (lastAcceptedUtterance < 0 && !update.primaryContextTruncated && !update.previousPrimaryTextTruncated
                && accepted.match.exact >= 2 && update.utteranceHypotheses.size() == 1
                && !update.primaryContextHypotheses.isEmpty()) {
            List<String> history = TextMatch.tokens(update.primaryContextHypotheses.get(0));
            if (history.size() >= 2 && agreesAt(source, end - history.size(), history)
                    && agreesAt(source, end - primary.size(), primary)) return primary;
        }
        // Reacquire after a dropped update once both neighboring endpoints
        // are independently witnessed. An old rolling suffix cannot do this.
        if (fresh == null && previousOrdinal >= 0 && accepted.ordinal == previousOrdinal + 1
                && update.previousUtteranceId >= 0 && update.previousUtteranceId == lastAcceptedUtterance
                && !update.previousPrimaryTextTruncated && end == primary.size() && end >= 2
                && literalPrefix(source, primary)) {
            Prepared previous = nearbySources.get(previousId);
            if (previous != null && tokenAfter(previous, previousEnd) == previous.keys.length
                    && Arrays.asList(previous.keys).equals(TextMatch.tokens(update.previousPrimaryText))) return primary;
        }
        if (fresh == null || !agreesAt(source, end - fresh.size(), fresh)) return Collections.emptyList();
        // A lone word may extend an established run, never establish a new one
        // on the authority of a longer secondary hypothesis.
        if (fresh.size() == 1 && !(accepted.id.equals(previousId) && tokenAfter(source, previousEnd) == end - 1)) {
            Prepared previous = nearbySources.get(previousId);
            // A whole one-word ayah such as 55:64 is itself a boundary.
            if (source.keys.length != 1 || previousOrdinal < 0 || accepted.ordinal != previousOrdinal + 1
                    || previous == null || tokenAfter(previous, previousEnd) != previous.keys.length
                    || update.utteranceHypotheses.size() != 1 || !source.keys[0].equals(fresh.get(0)))
                return Collections.emptyList();
        }
        return primary;
    }

    // A rolling tail can give a completed ayah more votes than the new words
    // when successive ayahs share an ending (114:1–3). Only strip a boundary
    // proven on the real primary. Keep all other alternatives as competitors.
    private void alignFreshSpeech(List<List<String>> queries, List<Ayah> nearby, VoiceTranscript.Update update,
                                  String currentId, int ordinal) {
        if (queries.isEmpty() || ordinal < 0 || update.primaryTextTruncated || update.previousPrimaryTextTruncated) return;
        for (Ayah next : nearby) {
            if (next.ordinal != ordinal + 1) continue;
            String primary = update.utteranceHypotheses.get(0);
            SourceContext base = nextSource(next.id, next.ordinal, currentId, ordinal)
                    ? continuationBase(next.id, update) : null;
            String witness = base == null ? null : continuationText(base, next.id, update, primary);
            List<String> words = TextMatch.tokens(witness == null ? primary : witness);
            if (words.size() < 2 || words.size() > VoiceTranscript.DISPLAY_TOKENS || !literalPrefix(prepare(next), words)) return;
            if (witness == null && !verifiedSequence(nearby, update, currentId, ordinal, words, queries.get(0))) return;
            queries.set(0, words);
            // Competing hypotheses must not get extra votes for the same old
            // words either. Only shorten an independently paired alternative.
            for (int i = 1; i < queries.size() && i < update.utteranceHypotheses.size(); i++) {
                String alternative = update.utteranceHypotheses.get(i);
                if (i >= update.primaryContextHypotheses.size() || !queries.get(i).equals(TextMatch.tokens(
                        VoiceTranscript.trailingQuery(update.primaryContextHypotheses.get(i), 10)))) continue;
                String rest = witness == null ? null : continuationText(base, next.id, update, alternative);
                List<String> variant = TextMatch.tokens(rest == null ? alternative : rest);
                if (rest != null || verifiedSequence(nearby, update, currentId, ordinal, variant, queries.get(i)))
                    queries.set(i, variant);
            }
            return;
        }
    }

    // A long pair of ayahs need not fit in the 24-word search window. For
    // local scoring, check every word of the active query against the adjacent
    // original sources. Removing earlier words requires their full previous
    // endpoint and accepted end. This proof never authorizes a global jump.
    private boolean verifiedSequence(List<Ayah> nearby, VoiceTranscript.Update update, String currentId,
                                     int ordinal, List<String> words, List<String> context) {
        if (!currentId.equals(lastAcceptedId) || lastAcceptedUtterance < 0
                || update.previousUtteranceId != lastAcceptedUtterance) return false;
        int remaining = context.size() - words.size();
        if (remaining <= 0) return context.equals(words.subList(-remaining, words.size()));
        if (!context.subList(remaining, context.size()).equals(words)) return false;
        for (int previous = ordinal; remaining > 0 && previous >= ordinal - REVISIT_RADIUS; previous--) {
            Prepared source = null;
            for (Ayah ayah : nearby) if (ayah.ordinal == previous) { source = prepare(ayah); break; }
            if (source == null || source.keys.length == 0) return false;
            if (previous == ordinal && (lastAcceptedEnd != source.source.tokens.get(source.keys.length - 1).end
                    || !Arrays.asList(source.keys).equals(TextMatch.tokens(update.previousPrimaryText)))) return false;
            for (int i = source.keys.length - 1; i >= 0 && remaining > 0; i--)
                if (!source.keys[i].equals(context.get(--remaining))) return false;
        }
        return remaining == 0;
    }

    private static boolean literalPrefix(Prepared source, List<String> words) {
        if (words.size() > source.keys.length) return false;
        for (int i = 0; i < words.size(); i++) if (!words.get(i).equals(source.keys[i])) return false;
        return true;
    }

    /** Test the actual new words before asking for a cold index. Old
     * progress in a rolling ten-word phrase cannot start a whole-corpus job. */
    public boolean mayLocateRecitation(VoiceTranscript.Update update, String currentId, int ordinal) {
        if (ordinal < 0 || update.revision <= lastTranscriptRevision || update.utteranceHypotheses.isEmpty()) return false;
        List<String> fresh = afterLocalPrefix(update, currentId);
        if (fresh != null && fresh.size() < 3) return false;
        String witness = primaryWitness(update, currentId, ordinal, update.utteranceHypotheses.get(0));
        if (witness == null) return false;
        List<String> words = TextMatch.tokens(witness);
        if (words.size() < 3 || words.size() > MAX_QUERY_TOKENS || String.join("", words).length() < 14) return false;
        for (String word : words) if (!Arabic.hasArabic(word)) return false;
        return true;
    }

    /**
     * A single distant update may reposition only with one unique contiguous
     * source occurrence. Short or fuzzy speech still needs growing evidence.
     */
    public Candidate locateRecitation(SearchEngine engine, VoiceTranscript.Update update, String currentId, int ordinal) {
        if (ordinal < 0 || update.revision <= lastTranscriptRevision || update.utteranceHypotheses.isEmpty()) return null;
        reconcileCompletion(update);
        String witness = primaryWitness(update, currentId, ordinal, update.utteranceHypotheses.get(0));
        if (witness == null) return null;
        List<String> words = TextMatch.tokens(witness);
        // Same-text partial/final updates share one dispatch. Both need a
        // substantial phrase, never a handful of isolated short particles.
        if (words.size() < 3 || String.join("", words).length() < 14) return null;
        SearchEngine.RecitationLocation location = engine.recitationLocation(words);
        if (location == null) return null;
        Ayah found = location.ayah;
        if (found.id.equals(currentId) || found.ordinal == ordinal + 1) return null;
        for (int i = 1; i < Math.min(3, update.utteranceHypotheses.size()); i++) {
            List<String> alternative = TextMatch.tokens(update.utteranceHypotheses.get(i));
            if (alternative.equals(words)) continue;
            Ayah other = engine.uniqueRecitation(alternative);
            if (other != null && !other.id.equals(found.id)) return null;
        }
        if (location.wordsInLastAyah < words.size()) {
            int split = words.size() - location.wordsInLastAyah;
            // Earlier ayahs establish uniqueness only. They must not inflate
            // evidence, manufacture a completion, or change the displayed range.
            if (location.wordsInFirstAyah < 2 || location.wordsInLastAyah < 2 || words.size() < 5) return null;
            List<String> ending = words.subList(split, words.size());
            Prepared source = prepare(found);
            if (!agreesAt(source, 0, ending)) return null;
            int exact = 0;
            for (int i = 0; i < ending.size(); i++) if (ending.get(i).equals(source.keys[i])) exact++;
            if (exact < 2) return null;
            Match atStart = new Match(source.source, 0, ending.size() - 1, ending.size(), exact,
                    ending.size(), Math.min(6, ending.size()), true, words.size());
            return new Candidate(found.id, found.ordinal, atStart, false, Collections.emptyList(), witness, false);
        }
        Match match = literalRun(prepare(found), words);
        // At three words all three must be literal. Longer phrases may
        // include one source-attested small alif, which stays non-exact.
        if (match == null || match.exact < 3) return null;
        return new Candidate(found.id, found.ordinal, match, false, Collections.emptyList(), witness, false);
    }

    // Consume only an already attested primary boundary. Unrecognized history,
    // corrected negatives, clipped utterances and alternative-only matches stay intact.
    private String primaryWitness(VoiceTranscript.Update update, String currentId, int ordinal, String primary) {
        if (ordinal < 0 || update.primaryTextTruncated || update.previousPrimaryTextTruncated
                || update.primaryContextHypotheses.isEmpty()) return null;
        if (completedContext != null && completedContext.sourceId.equals(currentId)
                && completedContext.ordinal == ordinal) {
            String suffix = continuationText(completedContext, "", update, primary);
            if (suffix != null) return suffix;
        }
        String context = update.primaryContextHypotheses.get(0);
        // A reader may turn back after finishing only part of an ayah. An
        // independently finalized, unchanged endpoint can then start a repeat.
        // Never remove a qualifier without the full source proof above.
        if (lastAcceptedUtterance >= 0 && update.previousUtteranceId == lastAcceptedUtterance
                && currentId.equals(lastAcceptedId) && !lastAcceptedPrimary.isEmpty()
                && lastAcceptedPrimary.equals(TextMatch.normalize(update.previousPrimaryText))) {
            List<String> rolling = TextMatch.tokens(context), spoken = TextMatch.tokens(primary);
            List<String> previous = TextMatch.tokens(lastAcceptedPrimary);
            int split = rolling.size() - spoken.size();
            if (split >= previous.size() && rolling.subList(split, rolling.size()).equals(spoken)
                    && rolling.subList(split - previous.size(), split).equals(previous)
                    && rolling.subList(0, split).stream().noneMatch(VoiceTranscript::preserveBoundaryWord)) return primary;
        }
        return update.primaryContextTruncated ? null : context;
    }

    // A displayed alternative does not prove the provider's actual primary. Retain
    // only a contiguous source suffix, with its whole endpoint and any earlier
    // qualifiers accounted for, before allowing a later independent restart.
    private String confirmedPrimary(Candidate accepted, VoiceTranscript.Update update, String currentId, int ordinal) {
        if (update == null || update.primaryTextTruncated || update.utteranceHypotheses.isEmpty()
                || !accepted.id.startsWith("Q:")) return "";
        String primary = update.utteranceHypotheses.get(0);
        String witness = primaryWitness(update, currentId, ordinal, primary);
        if (witness == null) return "";
        String normalized = TextMatch.normalize(primary);
        String source = accepted.match.sourceFingerprint;
        if (normalized.isEmpty()) return "";
        List<String> spoken = TextMatch.tokens(normalized);
        if (!source.equals(normalized) && !source.endsWith(" " + normalized)) {
            // Ordinary alif spelling may differ from the stored small alif.
            // Check that exact source span, never the recognizer's other choices.
            Prepared prepared = nearbySources.get(accepted.id);
            Match literal = prepared == null ? null : literalRun(prepared, spoken);
            if (literal == null || literal.start < accepted.match.start || literal.end != accepted.match.end) return "";
        }
        List<String> context = TextMatch.tokens(witness);
        int prior = context.size() - spoken.size();
        if (prior > 0 && context.subList(0, prior).stream().anyMatch(VoiceTranscript::preserveBoundaryWord)) return "";
        return normalized;
    }

    /** No skips, substitutions or fuzzy phonetics. The active offset always belongs to the source. */
    private static Match literalRun(Prepared prepared, List<String> words) {
        int size = words.size();
        if (size < 2 || size > MAX_QUERY_TOKENS || prepared.keys.length > MAX_SOURCE_TOKENS) return null;
        for (int first = 0; first + size <= prepared.keys.length; first++) {
            int exact = 0, i = 0;
            for (; i < size; i++) {
                String word = words.get(i);
                if (word.equals(prepared.keys[first + i])) exact++;
                else if (!word.equals(prepared.withAlif[first + i]) || TextMatch.negative(word)) break;
            }
            if (i == size && exact >= 2 && size - exact <= 1)
                return new Match(prepared.source, first, first + size - 1, size, exact, size, Math.min(size, 6), true, size);
        }
        return null;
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
            if (candidate != null && (eligible(candidate, currentId, currentOrdinal) || verifiedStep(candidate)))
                candidates.add(candidate);
        }
        // Only a verified multi-ayah location can account for more words
        // than its displayed span. Discard copies of that very same suffix
        // before applying local continuity. Different evidence still competes.
        for (int i = 0; i < candidates.size(); i++) {
            Candidate located = candidates.get(i);
            if (located.isReposition() && located.match.suppliedQueryTokens > located.match.matched) {
                candidates.removeIf(other -> !other.isReposition()
                        && other.match.suppliedQueryTokens > other.match.queryTokens
                        && samePassageEvidence(located.match, other.match));
                break;
            }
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
                    && continuity(candidate, currentId, currentOrdinal) < continuity(best, currentId, currentOrdinal))
                best = candidate;
        }
        // A short, complete predecessor can also occur inside a longer preface
        // (1:3 and 1:1). Prefer that complete immediate repeat only over embedded
        // copies, never over another whole occurrence or the current/next source.
        if (continuity(best, currentId, currentOrdinal) > 1) {
            for (Candidate candidate : candidates) {
                if (candidate.isReposition() && candidate.ordinal == currentOrdinal - 1
                        && !candidate.match.wholeSourceKeys.isEmpty() && samePassageEvidence(candidate.match, best.match)) {
                    best = candidate;
                    break;
                }
            }
        }
        // Every close competitor matters. A duplicate copy of the winning passage
        // must not occupy runner-up and hide a different, nearly equal third match.
        for (Candidate other : candidates) {
            if (other == best || other.id.equals(best.id)) continue;
            boolean continuityResolves = samePassageEvidence(best.match, other.match)
                    && continuity(best, currentId, currentOrdinal) < continuity(other, currentId, currentOrdinal)
                    && continuity(best, currentId, currentOrdinal) <= 1;
            if (best.isReposition() && best.ordinal == currentOrdinal - 1 && !best.match.wholeSourceKeys.isEmpty()
                    && other.id.startsWith("Q:") && other.match.wholeSourceKeys.isEmpty()
                    && samePassageEvidence(best.match, other.match)) continuityResolves = true;
            // A literal whole neighbor has stronger evidence than the same
            // words spread across a longer ayah with intervening words (18:67).
            boolean wholeNeighbor = distinctEvidenceKey.indexOf('\n') < 0
                    && (continuity(best, currentId, currentOrdinal) == 1
                        || best.isReposition() && best.ordinal == currentOrdinal - 1)
                    && !best.match.wholeSourceKeys.isEmpty() && best.match.queryTokens == best.match.matched
                    && other.id.startsWith("Q:") && other.match.density < 1
                    && best.match.matched == other.match.matched && best.match.exact == other.match.exact;
            boolean clearEvidence = wholeNeighbor || best.match.tailTokens > other.match.tailTokens
                    || best.match.matched >= other.match.matched + 2
                    || best.match.matched >= other.match.matched && best.match.score - other.match.score >= .12;
            if (!continuityResolves && !clearEvidence) { resetContender(); return null; }
        }
        int nearby = continuity(best, currentId, currentOrdinal);
        if (nearby <= 1 || best.isReposition() || verifiedStep(best)) { resetContender(); return accepted(best); }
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

    /** A local-only miss looked at fewer sources than a provider final
     * can inspect. Allow that final to supply new candidates once. Never
     * erase accepted evidence or count an unchanged contender twice. */
    public void deferDiscovery(VoiceTranscript.Update partial) {
        if (!partial.isFinal && partial.revision == lastTranscriptRevision && !lastEvidence.equals(lastAcceptedEvidence))
            lastEvidence = "";
    }

    // A long ayah can outlive both transcript windows. Check its actual ending
    // against the primary, independently of the stricter whole-source proof
    // used for alignment. A first partial fragment can locate a reader at the
    // end of an ayah without immediately scrolling that new location away.
    private boolean matchesPrimaryEnding(Candidate target, VoiceTranscript.Update update, String previousId, int previousEnd) {
        Match match = target.match;
        if (update == null || update.utteranceHypotheses.isEmpty() || target.isReposition()
                || !target.id.startsWith("Q:") || !match.tailMatched
                || match.activeWordIndex + 1 != match.sourceTokens) return false;
        Prepared source = nearbySources.get(target.id);
        if (source == null || source.keys.length != match.sourceTokens) return false;
        int count = match.sourceTokens;
        boolean advanced = target.id.equals(previousId) && previousEnd < match.activeEnd;
        List<String> primary = TextMatch.tokens(update.utteranceHypotheses.get(0));
        // One isolated final word is sufficient only for a one-word ayah
        // or a direct step from its already accepted penultimate word.
        boolean singleStep = advanced && primary.size() == 1 && tokenAfter(source, previousEnd) == count - 1;
        int needed = count == 1 || target.singleWordAyahBody || singleStep ? 1 : 2;
        int start = primary.size() - needed;
        return start >= 0 && agreesAt(source, count - needed, primary.subList(start, primary.size()));
    }

    /** Only these provisional locks need an otherwise redundant final callback. */
    public boolean awaitsEndingFinal() { return pendingEndingPrimary != null; }

    private boolean verifiedStep(Candidate target) {
        return target != null && openingProof != null && openingProof.target == target && openingProof.revision == lastTranscriptRevision;
    }

    /**
     * Metadata-aware entry point. An accepted partial can seed a completed-source proof;
     * the next utterance must later show that its normalized words were committed unchanged. This
     * does not depend on a duplicate same-text final being dispatched as another search.
     */
    public Candidate update(List<Candidate> supplied, VoiceTranscript.Update transcript,
                            String distinctEvidenceKey, String currentId, int currentOrdinal, long nowMs) {
        if (transcript != null) {
            if (transcript.revision <= lastTranscriptRevision) return null;
            reconcileCompletion(transcript);
            lastTranscriptRevision = transcript.revision;
        }
        boolean unchangedEvidence = distinctEvidenceKey != null && distinctEvidenceKey.equals(lastEvidence);
        String pendingPrimary = pendingEndingPrimary;
        pendingEndingPrimary = null;
        List<String> fresh = transcript == null ? null : afterLocalPrefix(transcript, currentId);
        String previousId = lastAcceptedId;
        int previousEnd = lastAcceptedEnd;
        Candidate accepted = update(supplied, distinctEvidenceKey, currentId, currentOrdinal, nowMs);
        if (accepted != null) {
            boolean verified = transcript != null && verifiedStep(accepted);
            if (verified) {
                fresh = openingProof.words;
                if (fresh.size() == accepted.match.sourceTokens) accepted = accepted.withPrimaryEnding();
            } else if (matchesPrimaryEnding(accepted, transcript, previousId, previousEnd)) {
                boolean advanced = accepted.id.equals(previousId) && previousEnd < accepted.match.activeEnd;
                if (advanced || transcript.isFinal || !accepted.match.wholeSourceKeys.isEmpty()
                        || !accepted.wholeBodyKeys.isEmpty() || transcript.primaryTextTruncated)
                    accepted = accepted.withPrimaryEnding();
                else pendingEndingPrimary = transcript.utteranceHypotheses.get(0);
            }
            localPrefix = confirmLocalPrefix(accepted, transcript, fresh, previousId, previousEnd,
                    previousId.equals(currentId) ? currentOrdinal : -1);
            boolean clippedStep = transcript != null && accepted.localStep && accepted.id.equals(previousId)
                    && accepted.match.exact > 0 && clippedAddition(transcript, previousId) != null;
            if ((verified || clippedStep) && !transcript.primaryTextTruncated)
                localPrefix = TextMatch.tokens(transcript.utteranceHypotheses.get(0));
            verifiedProgress = transcript != null && (verified || !localPrefix.isEmpty() || clippedStep)
                    ? transcript.progress : null;
            lastAcceptedPrimary = confirmedPrimary(accepted, transcript, currentId, currentOrdinal);
            lastAcceptedUtterance = transcript == null ? -1 : transcript.utteranceId;
            openingProof = null;
        }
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
        // The final changes only the permission to reveal the next card. It
        // supplies no second vote for a location, restart or competing text.
        if (pendingPrimary != null && transcript.isFinal && transcript.utteranceId == lastAcceptedUtterance
                && pendingPrimary.equals(primary) && previouslyAccepted != null
                && previouslyAccepted.id.equals(currentId) && !previouslyAccepted.isReposition())
            accepted = previouslyAccepted.withPrimaryEnding();
        if (accepted != null && accepted.isReposition()) {
            // Old progress must not pull a reader back after a deliberate repeat. Only
            // a complete, verbatim new source may seed another consumed boundary.
            progressContext = progressPrevious = completionParent = completionPrefix = null;
            completedContext = wholeUtterance(accepted.match, accepted.restartWitness)
                    ? new SourceContext(accepted, transcript, accepted.restartWitness) : null;
            return accepted;
        }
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
        return alignContinuation(ayah, transcript);
    }

    private Match alignContinuation(Ayah ayah, VoiceTranscript.Update transcript) {
        SourceContext base = continuationBase(ayah.id, transcript);
        Match best = null;
        for (int index = 0; index < Math.min(3, transcript.utteranceHypotheses.size()); index++) {
            String utterance = transcript.utteranceHypotheses.get(index);
            String witness = continuationText(base, ayah.id, transcript, utterance);
            if (witness == null) continue;
            Match match = align(prepare(ayah), TextMatch.tokens(witness), preferredCodePointFor(ayah.id));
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
        if (candidate.localStep) return continuity(candidate, currentId, currentOrdinal) <= 1;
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
     * One worker pass over the indexed Quran and Hadith results for one
     * speech update. A source returned for several alternatives needs only
     * one preparation and one comparison with each phrase, even on a miss.
     */
    public final class Retrieval {
        private final List<List<String>> queries = new ArrayList<>(3);
        private final Set<String> evaluated = new HashSet<>();

        public Retrieval(List<String> phrases) {
            for (String phrase : phrases) {
                queries.add(TextMatch.tokens(phrase));
                if (queries.size() == 3) break;
            }
        }

        public void consider(Map<String, Candidate> candidates, String id, int ordinal, String original) {
            consider(candidates, id, ordinal, original, null);
        }

        /** Only the explicitly open Hadith may use joined primary text without two literal tokens. */
        public boolean considerCurrentHadith(Map<String, Candidate> candidates, String id, String original,
                                             VoiceTranscript.Update update) {
            return consider(candidates, id, -1, original, wholePrimaryTokens(update));
        }

        private boolean consider(Map<String, Candidate> candidates, String id, int ordinal, String original,
                                 List<String> currentPrimary) {
            if (Thread.currentThread().isInterrupted() || !evaluated.add(id)) return false;
            Candidate previous = candidates.get(id);
            if (previous == null && candidates.size() >= MAX_CANDIDATES) return false;
            Prepared source = new Prepared(original);
            Match best = previous == null ? null : previous.match;
            int preferred = preferredCodePointFor(id);
            for (List<String> query : queries) {
                Match match = align(source, query, preferred);
                if (match != null && (best == null || compareEvidence(match, best) < 0)) best = match;
            }
            if (currentPrimary != null && (best == null || best.exact < 2)) {
                Match current = localPassage(source, currentPrimary, null, true);
                if (current != null && (best == null || compareEvidence(current, best) <= 0)) {
                    candidates.put(id, new Candidate(id, ordinal, current, false, Collections.emptyList(), null, true));
                    return true;
                }
            }
            if (best != null && (previous == null || best != previous.match))
                candidates.put(id, new Candidate(id, ordinal, best));
            return false;
        }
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
        return align(new Prepared(original), TextMatch.tokens(spoken), preferredCodePoint);
    }

    private static Match align(Prepared prepared, List<String> query, int preferredCodePoint) {
        SourceText source = prepared.source;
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
        // Require a complete witness for a possible joined negative in every
        // candidate. A neighbor lacking the verb must not win on the shared tail
        // alone (7:19–20). A word already in this source can still match literally.
        for (String word : query)
            if (WordSpacing.possibleJoinedNegative(word) && !prepared.containsWord(word))
                return passageMatch(prepared, query);
        // A valid path must end on the final spoken word. Most nearby ayahs
        // cannot supply it, so reject them before allocating a trace or filling
        // the preceding rows. Keep the exact same spelling and polarity tests.
        String finalWord = query.get(m - 1);
        int lastPossible = n;
        while (lastPossible > 0 && matchKind(finalWord, prepared, lastPossible - 1) == 0) lastPossible--;
        if (lastPossible == 0) return passageMatch(prepared, query);

        // Only two rows of scores are live. The low two bits of each trace
        // byte encode direction and the next two encode the diagonal evidence.
        int width = lastPossible + 1;
        float[] previous = new float[width], row = new float[width];
        byte[] path = new byte[(m + 1) * width];
        for (int q = 1; q <= m; q++) {
            if (Thread.currentThread().isInterrupted()) return null;
            String word = query.get(q - 1);
            for (int s = 1; s <= lastPossible; s++) {
                int at = q * width + s;
                int kind = matchKind(word, prepared, s - 1);
                float diagonal = previous[s - 1] + (kind == 2 ? 4f : kind == 1 ? 2.5f : -3f);
                float skipSource = row[s - 1] - (isInterruption(keys[s - 1]) ? .55f : 1.2f);
                float skipQuery = previous[s] - 1.8f;
                if (diagonal > 0 && diagonal >= skipSource && diagonal >= skipQuery) {
                    row[s] = diagonal; path[at] = (byte) (1 | (kind << 2));
                } else if (skipSource > 0 && skipSource >= skipQuery) {
                    row[s] = skipSource; path[at] = 2;
                } else if (skipQuery > 0) {
                    row[s] = skipQuery; path[at] = 3;
                } else row[s] = 0;
            }
            float[] swap = previous; previous = row; row = swap;
        }
        Match best = null;
        for (int endpoint = 1; endpoint <= lastPossible; endpoint++) {
            if ((path[m * width + endpoint] >> 2) == 0) continue;
            int q = m, s = endpoint, first = n, last = -1, firstQuery = m, count = 0, exact = 0, tail = 0;
            boolean[] matchedQuery = new boolean[m];
            while (q > 0 && s > 0) {
                int at = q * width + s;
                int direction = path[at] & 3;
                if (direction == 0) break;
                if (direction == 1) {
                    int kind = path[at] >> 2;
                    if (kind > 0) {
                        count++; if (kind == 2) exact++;
                        matchedQuery[q - 1] = true;
                        if (q > Math.max(0, m - 6)) tail++;
                        first = Math.min(first, s - 1); last = Math.max(last, s - 1);
                        firstQuery = Math.min(firstQuery, q - 1);
                    }
                    q--; s--;
                } else if (direction == 2) s--;
                else q--;
            }
            if (count == 0) continue;
            // Context kept explicitly at the cutoff requires its own source witness,
            // including ambiguous ما without declaring it a negation everywhere.
            boolean polarity = !retainedBoundaryWord || matchedQuery[0];
            for (int index = 0; index < m; index++) if (TextMatch.negative(query.get(index)) && !matchedQuery[index]) { polarity = false; break; }
            if (!polarity) continue;
            Match match = new Match(source, first, last, count, exact, m - firstQuery, tail, matchedQuery[m - 1], m);
            int comparison = best == null ? -1 : compareEvidence(match, best);
            if (comparison < 0 || comparison == 0 && preferredCodePoint >= 0
                    && Math.abs((long) match.activeEnd - preferredCodePoint) < Math.abs((long) best.activeEnd - preferredCodePoint)) best = match;
        }
        if (best == null || best.matched < m || best.exact < 2) {
            Match full = passageMatch(prepared, query);
            if (full != null && (best == null || compareEvidence(full, best) < 0)) return full;
        }
        return best;
    }

    /** Full source sequence only. No reordered search variant can provide a reading position. */
    private static Match passageMatch(Prepared prepared, List<String> words) {
        if (words.size() < 3 || prepared.keys.length < 3) return null;
        ArabicPassage passage = ArabicPassage.plan(words);
        if (passage == null) return null;
        ArabicPassage.Span span = passage.forReading(prepared.keys, prepared.withAlif);
        return span == null || span.literal < 2 ? null : fromPassage(prepared, words, span);
    }

    private static boolean printedBismillah(Ayah local, Prepared prepared) {
        return local.number == 1 && local.surah != 1 && local.surah != 9
                && prepared.keys.length > BISMILLAH_KEYS.size()
                && Arrays.asList(prepared.keys).subList(0, BISMILLAH_KEYS.size()).equals(BISMILLAH_KEYS);
    }

    private static Match localPassage(Prepared prepared, List<String> words, Ayah local, boolean current) {
        ArabicPassage passage = ArabicPassage.plan(words);
        ArabicPassage.Span span = passage == null ? null : passage.forReading(prepared.keys, prepared.withAlif);
        if (current && span == null) {
            ArabicPassage.Span pair = ArabicPassage.openPair(words, prepared.keys, prepared.withAlif);
            if (pair != null) return fromPassage(prepared, words, pair);
        }
        if (span == null) return null;
        // A confused consonant inside merged text requires a long, uniquely located
        // phrase with an unaffected whole word. It may only mark the source in view.
        boolean localFragment = current && (span.anchoredSound
                || span.spacing && span.sounds == 0 && (span.literal >= 1 || String.join("", words).length() >= 12));
        if (!localFragment) {
            if (local == null) return null;
            if (span.end != prepared.keys.length || span.sounds > 1) return null;
            if (span.start != 0 && !(span.start == BISMILLAH_KEYS.size()
                    && printedBismillah(local, prepared))) return null;
            if (span.sounds > 0 && (span.spacing || span.literal == 0)) return null;
        }
        return fromPassage(prepared, words, span);
    }

    private static Match fromPassage(Prepared prepared, List<String> words, ArabicPassage.Span span) {
        int count = span.end - span.start;
        return new Match(prepared.source, span.start, span.end - 1, count, span.literal,
                count, Math.min(count, 6), true, words.size());
    }

    private static final Set<String> INTERRUPTIONS = new HashSet<>(Arrays.asList("قال", "فقال", "يعني", "حدثنا", "اخبرنا"));
    private static boolean isInterruption(String key) { return INTERRUPTIONS.contains(key); }

    private static int matchKind(String word, Prepared source, int index) {
        int result = kind(word, source.keys[index]);
        return result == 0 && word.equals(source.withAlif[index]) && !TextMatch.negative(word) ? 1 : result;
    }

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
