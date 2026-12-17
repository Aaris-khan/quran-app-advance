package com.aaris.quran.core;

import java.util.ArrayList;
import java.util.List;

/**
 * Main-thread-owned, clock-driven backpressure for recognized text. This class creates no
 * thread/timer and never changes a transcript. Search keeps one active retrieval and one
 * newest pending update. Following also retains three pending finalized endpoints, in order,
 * so a brief worker delay does not discard the source proof needed by the next endpoint.
 */
public final class VoiceDispatchQueue {
    public static final long PARTIAL_SETTLE_MS = 120;
    public static final long MAX_PARTIAL_WAIT_MS = 350;
    public static final long MIN_PARTIAL_INTERVAL_MS = 200;
    public static final int MAX_PENDING_FOLLOW_FINALS = 3;

    public static final class Ticket {
        /** Unique for this queue owner, including after reset. */
        public final long id;
        public final VoiceTranscript.Update update;
        private final String key;
        private Ticket(long id, VoiceTranscript.Update update, String key) {
            this.id = id; this.update = update; this.key = key;
        }
    }

    private static final class PendingFinal {
        final VoiceTranscript.Update update;
        final String key;
        PendingFinal(VoiceTranscript.Update update, String key) { this.update = update; this.key = key; }
    }

    private final int maxHypotheses;
    private final List<PendingFinal> followFinals = new ArrayList<>(MAX_PENDING_FOLLOW_FINALS);
    private VoiceTranscript.Update pending;
    private PendingFinal sameTextFinal;
    private Ticket active;
    private String pendingKey = "", latestKey = "", lastIssuedKey = "";
    private long sequence, newestRevision = -1, firstPendingAt, lastChangedAt;
    private long lastIssuedAt = Long.MIN_VALUE;

    public VoiceDispatchQueue() { this(3); }
    public VoiceDispatchQueue(int maxHypotheses) {
        if (maxHypotheses < 1 || maxHypotheses > VoiceTranscript.MAX_ALTERNATIVES)
            throw new IllegalArgumentException("Bounded hypothesis count required");
        this.maxHypotheses = maxHypotheses;
    }

    /**
     * Offer every published update, including finals. False means no pending retrieval is
     * needed; the caller can still display finality or revised text immediately.
     */
    public boolean offer(VoiceTranscript.Update update, long now) {
        return offer(update, now, false);
    }

    /** Key the evidence the consumer actually uses; reader mode includes endpoint provenance. */
    public boolean offer(VoiceTranscript.Update update, long now, boolean primaryContextOnly) {
        if (update == null || update.revision <= newestRevision) return hasPending();
        List<String> selected = primaryContextOnly ? update.primaryContextHypotheses : update.searchHypotheses;
        if (selected.isEmpty()) return hasPending();
        newestRevision = update.revision;
        String key = primaryContextOnly ? followKey(update) : "S" + key(selected);
        latestKey = key;
        // Another endpoint may arrive before the active partial is matched.
        // Only a revision of this same endpoint can replace its real final.
        if (!primaryContextOnly || sameTextFinal != null && update.utteranceId <= sameTextFinal.update.utteranceId)
            sameTextFinal = null;
        if (primaryContextOnly) return offerFollow(update, key, now);
        // Mode changes normally reset the owner. Search still has newest-only semantics
        // even if a caller switches consumers without first clearing pending follow work.
        followFinals.clear();
        if (active != null && active.key.equals(key) || active == null && lastIssuedKey.equals(key)) {
            clearPending();
            return false;
        }
        setPending(update, key, now);
        return true;
    }

    private boolean offerFollow(VoiceTranscript.Update update, String key, long now) {
        int queued = -1;
        for (int index = 0; index < followFinals.size(); index++)
            if (followFinals.get(index).update.utteranceId == update.utteranceId) { queued = index; break; }
        if (active != null && active.key.equals(key) || active == null && lastIssuedKey.equals(key)) {
            // A provisional local miss may still need final-only discovery.
            // Hold the actual provider event until the active job reports
            // success or requests explicit confirmation of an ending.
            if (update.isFinal && active != null && !active.update.isFinal)
                sameTextFinal = new PendingFinal(update, key);
            if (pending != null && pending.utteranceId == update.utteranceId) clearPending();
            if (queued >= 0) followFinals.remove(queued);
            // Deduplicating this endpoint must never erase a different committed endpoint.
            return hasPending();
        }
        if (queued >= 0) {
            // Same-endpoint corrections replace its evidence, without moving it behind
            // successors. Actual-primary and monotonic-revision proof remains the tracker’s job.
            followFinals.set(queued, new PendingFinal(update, key));
            if (pending != null && pending.utteranceId == update.utteranceId) clearPending();
            return true;
        }
        if (update.isFinal) {
            // A final supersedes the current provisional endpoint, not earlier finals.
            if (pending != null && pending.utteranceId <= update.utteranceId) clearPending();
            if (followFinals.size() == MAX_PENDING_FOLLOW_FINALS) followFinals.remove(0);
            followFinals.add(new PendingFinal(update, key));
            // Overflow drops old evidence; it never invents consumed words or rewrites the
            // next endpoint's previous-final identity. Missing proof still causes abstention.
            return true;
        }
        setPending(update, key, now);
        return true;
    }

    private void setPending(VoiceTranscript.Update update, String key, long now) {
        if (pending == null) firstPendingAt = now;
        if (!key.equals(pendingKey)) lastChangedAt = now;
        pending = update; pendingKey = key;
    }

    /** Start at most one due job. Final text is eligible immediately once the active job ends. */
    public Ticket poll(long now) {
        if (nextDelayMs(now) != 0) return null;
        if (!followFinals.isEmpty()) {
            PendingFinal next = followFinals.remove(0);
            active = new Ticket(++sequence, next.update, next.key);
        } else {
            active = new Ticket(++sequence, pending, pendingKey);
            clearPending();
        }
        lastIssuedKey = active.key; lastIssuedAt = now;
        return active;
    }

    /** A stale/duplicate completion cannot release a newer request or change its pending text. */
    public boolean complete(long ticketId) {
        return complete(ticketId, true);
    }

    /** A provisional last word was located locally. Replay its real final
     * before the next endpoint, even if a short partial has already arrived.
     * Preserve the normal overflow rule and never synthesize an endpoint. */
    public boolean completeAwaitingEnding(long ticketId) {
        if (!isActive(ticketId)) return false;
        if (sameTextFinal != null && followFinals.size() < MAX_PENDING_FOLLOW_FINALS) {
            followFinals.add(0, sameTextFinal);
            sameTextFinal = null;
        }
        return complete(ticketId, false);
    }

    /** Failed work may be requested by later speech again; it never schedules its own retry. */
    public boolean complete(long ticketId, boolean successful) {
        if (!isActive(ticketId)) return false;
        if (!successful && active.key.equals(lastIssuedKey)) {
            lastIssuedKey = "";
            if (sameTextFinal != null && !hasPending()) followFinals.add(sameTextFinal);
        }
        sameTextFinal = null;
        active = null;
        return true;
    }

    /** A changed search final can preempt its provisional retrieval only. */
    public boolean supersedesPartial(long ticketId) {
        return isActive(ticketId) && active.key.startsWith("S") && !active.update.isFinal
                && pending != null && pending.isFinal && pendingKey.startsWith("S")
                && pending.utteranceId == active.update.utteranceId && !active.key.equals(pendingKey);
    }

    public boolean isActive(long ticketId) { return active != null && active.id == ticketId; }
    /** Useful for UI provenance; completion must still be reported even when newer text exists. */
    public boolean isLatest(long ticketId) { return isActive(ticketId) && active.key.equals(latestKey); }
    public boolean hasPending() { return pending != null || !followFinals.isEmpty(); }
    public boolean isBusy() { return active != null; }

    /** Long.MAX_VALUE means no timer is needed: wait for new input or the current completion. */
    public long nextDelayMs(long now) {
        if (active != null) return Long.MAX_VALUE;
        if (!followFinals.isEmpty()) return 0;
        if (pending == null) return Long.MAX_VALUE;
        // Reader work starts on the next main-loop turn. One in-flight ticket
        // and the newest pending partial provide backpressure without a timer.
        if (pending.isFinal || pendingKey.startsWith("F")) return 0;
        long due = Math.min(deadline(lastChangedAt, PARTIAL_SETTLE_MS),
                deadline(firstPendingAt, MAX_PARTIAL_WAIT_MS));
        if (lastIssuedAt != Long.MIN_VALUE)
            due = Math.max(due, deadline(lastIssuedAt, MIN_PARTIAL_INTERVAL_MS));
        return due <= now ? 0 : due - now;
    }

    /** Stop, background, mode/manual navigation or owner replacement discards all queued work. */
    public void reset() {
        active = null; sameTextFinal = null; clearPending(); followFinals.clear(); latestKey = lastIssuedKey = "";
        newestRevision = -1; lastIssuedAt = Long.MIN_VALUE;
        // Never reset sequence: a late completion from before reset must not match a new ticket.
    }

    private String key(List<String> hypotheses) {
        StringBuilder key = new StringBuilder();
        for (int index = 0; index < Math.min(maxHypotheses, hypotheses.size()); index++) {
            String text = hypotheses.get(index);
            // Length framing preserves exact ordered alternatives without delimiter collisions.
            // No diacritic, punctuation, word-order or negation normalization occurs here.
            key.append(text.length()).append(':').append(text);
        }
        return key.toString();
    }

    private String followKey(VoiceTranscript.Update update) {
        StringBuilder key = new StringBuilder("F");
        // Equal rolling tails can come from different speech endpoints, or from a
        // correction whose negative words were clipped. Continuity proof consumes
        // this provenance as well as the text, so it must receive those changes.
        field(key, Long.toString(update.utteranceId));
        field(key, Long.toString(update.previousUtteranceId));
        field(key, update.previousPrimaryText);
        key.append(update.primaryTextTruncated ? '1' : '0')
            .append(update.previousPrimaryTextTruncated ? '1' : '0')
            .append(update.primaryContextTruncated ? '1' : '0');
        field(key, key(update.primaryContextHypotheses));
        field(key, key(update.utteranceHypotheses));
        // Finality and revision are intentionally absent: the same evidence in
        // partial/final callbacks still needs only one retrieval. Its next endpoint
        // carries the provider's actual previous final if that evidence changed.
        return key.toString();
    }

    private static void field(StringBuilder key, String value) {
        key.append(value.length()).append(':').append(value);
    }
    private void clearPending() { pending = null; pendingKey = ""; firstPendingAt = lastChangedAt = 0; }
    private static long deadline(long now, long delay) { return now > Long.MAX_VALUE - delay ? Long.MAX_VALUE : now + delay; }
}
