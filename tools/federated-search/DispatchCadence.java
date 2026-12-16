package com.aaris.quran;

import com.aaris.quran.core.VoiceDispatchQueue;
import com.aaris.quran.core.VoiceTranscript;
import java.util.List;

/** Virtual clock isolating queue policy. Also runs against the pre-upgrade core JAR. */
public final class DispatchCadence {
    public static void main(String[] args) {
        String[] words = ("الحمد لله رب العالمين الرحمن الرحيم مالك يوم الدين إياك نعبد وإياك نستعين "
                + "اهدنا الصراط المستقيم صراط الذين أنعمت عليهم غير المغضوب عليهم ولا الضالين").split(" ");
        VoiceDispatchQueue queue = new VoiceDispatchQueue();
        VoiceTranscript voice = new VoiceTranscript();
        String partial = "";
        int offered = 0, dispatched = 0, first = -1, last = -1, maxBehind = 0, delivered = 0;
        int period = 60, end = (words.length - 1) * period;
        for (int now = 0; now <= end + 1000; now++) {
            if (now <= end && now % period == 0) {
                partial = (partial + " " + words[offered++]).trim();
                queue.offer(voice.accept(1, List.of(partial), false, now), now, true);
            }
            VoiceDispatchQueue.Ticket ticket = queue.poll(now);
            if (ticket != null) {
                if (first < 0) first = now;
                last = now;
                dispatched++;
                delivered = ticket.update.displayText.split(" ").length;
                queue.complete(ticket.id);
            }
            maxBehind = Math.max(maxBehind, offered - delivered);
        }
        if (delivered != words.length || queue.hasPending() || queue.isBusy())
            throw new AssertionError("The last partial failed to reach the worker");
        System.out.printf("Dispatched %d/%d, first delay %d ms, last delay %d ms, maximum pending words %d%n",
                dispatched, offered, first, last-end, maxBehind);
    }
}
