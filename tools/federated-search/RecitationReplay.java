package com.aaris.quran;

import android.content.Context;
import com.aaris.quran.core.*;
import java.io.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Offline host diagnostic. No audio, model or transcript is shipped in the app. */
public final class RecitationReplay {
    static final class Reader {
        final ContentStore content;
        final VoiceDispatchQueue queue = new VoiceDispatchQueue();
        final VoiceFollowTracker tracker = new VoiceFollowTracker();
        final VoiceTranscript transcript = new VoiceTranscript();
        Ayah anchor;
        int maxWindow;

        Reader(ContentStore content, String id) {
            this.content = content;
            anchor = Objects.requireNonNull(content.ayah(id));
        }

        VoiceFollowTracker.Candidate accept(long utterance, String spoken, boolean done, long now) {
            return accept(utterance, List.of(spoken), done, now);
        }

        VoiceFollowTracker.Candidate accept(long utterance, List<String> spoken, boolean done, long now) {
            VoiceTranscript.Update update = transcript.acceptReader(utterance, spoken, done, now);
            if (!queue.offer(update, now, true)) return null;
            VoiceDispatchQueue.Ticket ticket = Objects.requireNonNull(queue.poll(now), "Idle reader deferred speech");
            List<String> phrases = new ArrayList<>();
            for (String text : ticket.update.primaryContextHypotheses)
                phrases.add(VoiceTranscript.trailingQuery(text, 10));
            Map<String,VoiceFollowTracker.Candidate> candidates = new LinkedHashMap<>();
            List<Ayah> window = content.followWindow(anchor);
            maxWindow = Math.max(maxWindow, window.size());
            tracker.addLocalCandidates(candidates, window, phrases, ticket.update, anchor.id, anchor.ordinal);
            VoiceFollowTracker.Candidate target = tracker.update(new ArrayList<>(candidates.values()), ticket.update,
                    VoiceFollowTracker.evidenceKey(phrases), anchor.id, anchor.ordinal, now);
            if (target != null) anchor = content.ayah(target.id);
            if (tracker.awaitsEndingFinal()) queue.completeAwaitingEnding(ticket.id);
            else queue.complete(ticket.id);
            return target;
        }
    }

    /** Like CorpusChecks, but use the installed SQLite window, reader publication and queue.
     * Keep input construction, optional distant recovery, ASR and rendering outside the timer. */
    private static void corpus(ContentStore content) {
        long[] times = new long[6236 * 4];
        int n = 0, early = 0, eligible = 0, completed = 0, maxWindow = 0;
        Runtime runtime = Runtime.getRuntime();
        long used = 0;
        for (int surah = 1; surah <= 114; surah++) {
            Reader reader = new Reader(content, "Q:" + surah + ":1");
            for (int block = 1; block <= content.surah(surah).count; block += 30) {
                for (Ayah ayah : content.page(surah, block, 30)) {
                    List<String> words = TextMatch.tokens(ayah.arabic);
                    int prefixes = words.size() > 3 ? 3 : 0;
                    if (prefixes > 0) eligible++;
                    for (int i = 0; i <= prefixes; i++) {
                        boolean done = i == prefixes;
                        String heard = String.join(" ", words.subList(0, done ? words.size() : i + 1));
                        long now = ayah.ordinal * 3000L + i * 450L;
                        long start = System.nanoTime();
                        VoiceFollowTracker.Candidate target = reader.accept(ayah.ordinal + 1, heard, done, now);
                        times[n++] = System.nanoTime() - start;
                        if (done || i == 2 && target != null) {
                            if (!reader.anchor.id.equals(ayah.id))
                                throw new AssertionError(ayah.id + " selected " + reader.anchor.id);
                            if (done) completed++;
                            else early++;
                        }
                        used = Math.max(used, runtime.totalMemory() - runtime.freeMemory());
                    }
                }
            }
            maxWindow = Math.max(maxWindow, reader.maxWindow);
        }
        if (completed != 6236 || maxWindow > 14) throw new AssertionError("Content coverage or window size");
        Arrays.sort(times, 0, n);
        System.out.printf("Callbacks %d, max window %d, third word %d/%d, final positions %d/6236%n",
                n, maxWindow, early, eligible, completed);
        System.out.printf(Locale.ROOT, "Host ms median %.3f p95 %.3f p99 %.3f max %.3f, sampled JVM heap up to %.1f MiB%n",
                times[n/2]/1e6, times[n*95/100]/1e6, times[n*99/100]/1e6, times[n-1]/1e6, used/1048576.);
        verifyEndings(content);
        verifySegments(content, 49, 1, false);
        verifySegments(content, 10, 1, true);
        verifySegments(content, 15, 3, false);
    }

    /** Replay every cumulative prefix, including those beyond the provider's rolling window. */
    private static void verifyEndings(ContentStore content) {
        int events = 0, held = 0, endings = 0;
        for (int surah = 1; surah <= 114; surah++) {
            Reader reader = new Reader(content, "Q:" + surah + ":1");
            for (int block = 1; block <= content.surah(surah).count; block += 30) {
                for (Ayah ayah : content.page(surah, block, 30)) {
                    List<String> words = TextMatch.tokens(ayah.arabic);
                    StringJoiner heard = new StringJoiner(" ");
                    for (int i = 0; i < words.size(); i++) {
                        boolean last = i + 1 == words.size();
                        VoiceFollowTracker.Candidate target = reader.accept(ayah.ordinal + 1,
                                heard.add(words.get(i)).toString(), last, 430L * events++);
                        if (target == null && !last) { held++; continue; }
                        if (target == null || !target.id.equals(ayah.id) || target.match.activeWordIndex != i
                                || target.primaryEnding != last)
                            throw new AssertionError("Unexpected reader position or ending at " + ayah.id + " word " + (i + 1));
                        if (last) endings++;
                    }
                }
            }
        }
        if (endings != 6236) throw new AssertionError("Missing ayah endings");
        System.out.printf("Word updates %d, matched %d, held %d, confirmed endings %d%n",
                events, events - held, held, endings);
    }

    /** Speech endpoints need not coincide with ayah boundaries. Exercise the
     * actual queue with unchanged finals, clipped text and stale alternatives. */
    private static void verifySegments(ContentStore content, int segmentSize, int batch, boolean echo) {
        int updates = 0, held = 0, endings = 0, wordsSeen = 0;
        long endpoint = 1;
        for (int surah = 1; surah <= 114; surah++) {
            Reader reader = new Reader(content, "Q:" + surah + ":1");
            StringJoiner heard = new StringJoiner(" ");
            String previous = "";
            int count = 0;
            for (int block = 1; block <= content.surah(surah).count; block += 30) {
                for (Ayah ayah : content.page(surah, block, 30)) {
                    List<String> words = TextMatch.tokens(ayah.arabic);
                    for (int i = 0; i < words.size(); i++) {
                        heard.add(words.get(i));
                        wordsSeen++;
                        boolean last = i + 1 == words.size();
                        boolean done = ++count == segmentSize || last && ayah.number == content.surah(surah).count;
                        if (!done && count % batch != 0) continue;
                        updates++;
                        List<String> speech = echo && !previous.isEmpty()
                                ? List.of(heard.toString(), previous) : List.of(heard.toString());
                        long now = 400L * wordsSeen;
                        VoiceFollowTracker.Candidate partial = reader.accept(endpoint, speech, false, now);
                        VoiceFollowTracker.Candidate committed = done ? reader.accept(endpoint, speech, true, now + 50) : null;
                        if (partial != null && committed != null && partial.primaryEnding && committed.primaryEnding)
                            throw new AssertionError("Duplicate advance at " + ayah.id);
                        for (VoiceFollowTracker.Candidate match : Arrays.asList(partial, committed)) {
                            if (match != null && (!match.id.equals(ayah.id) || match.match.activeWordIndex != i
                                    || match.primaryEnding && !last))
                                throw new AssertionError("Misplaced segment at " + ayah.id + " word " + (i + 1));
                        }
                        if (partial == null && committed == null) held++;
                        if (last) {
                            VoiceFollowTracker.Candidate result = committed != null ? committed : partial;
                            if (result == null || !result.primaryEnding)
                                throw new AssertionError("Missed ending at " + ayah.id + " in segment " + segmentSize);
                            endings++;
                        }
                        if (done) {
                            previous = VoiceTranscript.trailingQuery(heard.toString(), 4);
                            endpoint++;
                            heard = new StringJoiner(" ");
                            count = 0;
                        }
                    }
                }
            }
        }
        if (wordsSeen != 77881 || batch == 1 && endings != 6236)
            throw new AssertionError("Incomplete segmented corpus");
        System.out.printf(Locale.ROOT, "Segment %d, batch %d, old alternative %b, updates %d, holds %d, observed endings %d%n",
                segmentSize, batch, echo, updates, held, endings);
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 1 && args[0].equals("--filter")) {
            VoiceGain filter = new VoiceGain();
            short[] frame = new short[VoiceGain.FRAME_SAMPLES];
            byte[] bytes = new byte[frame.length * 2];
            ShortBuffer samples = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer();
            while (System.in.readNBytes(bytes, 0, bytes.length) == bytes.length) {
                samples.rewind().get(frame);
                filter.process(frame);
                samples.rewind().put(frame);
                System.out.write(bytes);
            }
            return;
        }
        boolean all = args.length == 3 && args[0].equals("--corpus");
        if (!all && (args.length != 4 || !Set.of("--words", "--events").contains(args[0])))
            throw new IllegalArgumentException("--filter, --corpus ASSETS CACHE or (--words|--events) ASSETS CACHE Q:SURAH:AYAH");
        Context context = new Context(new File(args[1]), new File(args[2]));
        try (ContentStore content = new ContentStore(context);
             BufferedReader input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
            if (all) { corpus(content); return; }
            Reader reader = new Reader(content, args[3]);
            long utterance = 1;
            StringJoiner partial = new StringJoiner(" ");
            for (String line; (line = input.readLine()) != null;) {
                String[] columns = line.split("\t", -1);
                long now = Long.parseLong(columns[0]);
                boolean words = args[0].equals("--words");
                boolean done = !words && columns[1].equals("1");
                String spoken = words ? partial.add(columns[1]).toString() : columns[2];
                VoiceFollowTracker.Candidate target = reader.accept(utterance, spoken, done, now);
                if (done) utterance++;
                System.out.printf("%d\t%s\t%s\t%s%n", now, columns[columns.length-1], reader.anchor.id,
                        target == null ? "hold" : String.valueOf(target.match.activeWordIndex + 1));
            }
        }
    }
}
