package com.aaris.quran;

import android.content.Context;
import com.aaris.quran.core.*;
import java.io.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Offline host diagnostic. No audio, model or transcript is shipped in the app. */
public final class RecitationReplay {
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
        if (args.length != 4 || !Set.of("--words", "--events").contains(args[0]))
            throw new IllegalArgumentException("--filter or (--words|--events) ASSETS CACHE Q:SURAH:AYAH");
        Context context = new Context(new File(args[1]), new File(args[2]));
        try (ContentStore content = new ContentStore(context);
             BufferedReader input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
            Ayah anchor = Objects.requireNonNull(content.ayah(args[3]));
            VoiceDispatchQueue queue = new VoiceDispatchQueue();
            VoiceFollowTracker tracker = new VoiceFollowTracker();
            VoiceTranscript transcript = new VoiceTranscript();
            long utterance = 1;
            StringJoiner partial = new StringJoiner(" ");
            for (String line; (line = input.readLine()) != null;) {
                String[] columns = line.split("\t", -1);
                long now = Long.parseLong(columns[0]);
                boolean words = args[0].equals("--words");
                boolean done = !words && columns[1].equals("1");
                String spoken = words ? partial.add(columns[1]).toString() : columns[2];
                VoiceTranscript.Update update = transcript.acceptReader(utterance, List.of(spoken), done, now);
                if (done) utterance++;
                if (!queue.offer(update, now, true)) continue;
                VoiceDispatchQueue.Ticket ticket = Objects.requireNonNull(queue.poll(now));
                List<String> phrases = List.of(VoiceTranscript.trailingQuery(ticket.update.primaryContextHypotheses.get(0), 10));
                Map<String,VoiceFollowTracker.Candidate> candidates = new LinkedHashMap<>();
                tracker.addLocalCandidates(candidates, content.followWindow(anchor), phrases, ticket.update, anchor.id, anchor.ordinal);
                VoiceFollowTracker.Candidate target = tracker.update(new ArrayList<>(candidates.values()), ticket.update,
                        VoiceFollowTracker.evidenceKey(phrases), anchor.id, anchor.ordinal, now);
                if (target != null) anchor = content.ayah(target.id);
                System.out.printf("%d\t%s\t%s\t%s%n", now, columns[columns.length-1], anchor.id,
                        target == null ? "hold" : String.valueOf(target.match.activeWordIndex + 1));
                queue.complete(ticket.id);
            }
        }
    }
}
