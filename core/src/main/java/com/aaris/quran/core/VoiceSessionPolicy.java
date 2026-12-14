package com.aaris.quran.core;

/**
 * A user-owned listening session, independent of a speech provider's utterance lifetime.
 * All times are monotonic milliseconds supplied by the caller. No background work is
 * performed here; the Android owner schedules at most one call to {@link #begin(long)}.
 */
public final class VoiceSessionPolicy {
    public enum End { RESULT, SILENCE, NO_MATCH, TRANSIENT, RATE_LIMIT, FATAL }

    private boolean enabled, foreground = true, closed;
    private long epoch, sequence, request, nextStart = Long.MAX_VALUE;
    private int failures;

    public void start(long now) {
        if (closed) return;
        epoch++;
        enabled = true;
        request = 0;
        failures = 0;
        nextStart = foreground ? now : Long.MAX_VALUE;
    }

    public void stop() {
        epoch++;
        enabled = false;
        request = 0;
        failures = 0;
        nextStart = Long.MAX_VALUE;
    }

    public void close() { stop(); closed = true; }

    /** A deliberate new phrase fences all old callbacks while preserving desired-on/foreground. */
    public void restart(long now) {
        if (!isEnabled()) return;
        epoch++;
        request = 0;
        failures = 0;
        nextStart = foreground ? now + 300 : Long.MAX_VALUE;
    }

    public void setForeground(boolean value, long now) {
        if (foreground == value || closed) return;
        epoch++;
        foreground = value;
        request = 0;
        nextStart = enabled && foreground ? now : Long.MAX_VALUE;
    }

    /** Returns a nonzero request id exactly once when the next request is due. */
    public long begin(long now) {
        if (closed || !enabled || !foreground || request != 0 || now < nextStart) return 0;
        request = ++sequence;
        nextStart = Long.MAX_VALUE;
        return request;
    }

    public boolean accepts(long expectedEpoch, long expectedRequest) {
        return !closed && enabled && foreground && expectedEpoch == epoch
                && expectedRequest != 0 && expectedRequest == request;
    }

    /** A terminal event may finish each request only once. Silence never disables intent. */
    public boolean finish(long expectedEpoch, long expectedRequest, End reason, long now) {
        if (!accepts(expectedEpoch, expectedRequest)) return false;
        request = 0;
        if (reason == End.FATAL) {
            enabled = false;
            epoch++;
            nextStart = Long.MAX_VALUE;
            return true;
        }
        long delay;
        if (reason == End.RESULT || reason == End.SILENCE || reason == End.NO_MATCH) {
            failures = 0;
            delay = 300;
        } else {
            failures = Math.min(failures + 1, 20);
            long base = reason == End.RATE_LIMIT ? 5000 : 500;
            long ceiling = reason == End.RATE_LIMIT ? 30000 : 10000;
            delay = Math.min(ceiling, base << Math.min(failures - 1, 6));
        }
        nextStart = now + delay;
        return true;
    }

    /** Rearm after a deliberate backend fallback, without manufacturing a fatal stop. */
    public boolean retryWithNewBackend(long expectedEpoch, long expectedRequest, long now) {
        if (!accepts(expectedEpoch, expectedRequest)) return false;
        request = 0;
        failures = 0;
        nextStart = now + 300;
        return true;
    }

    public boolean isEnabled() { return enabled && !closed; }
    public boolean isForeground() { return foreground; }
    public boolean isClosed() { return closed; }
    public long epoch() { return epoch; }
    public long activeRequest() { return request; }
    public long nextStartAt() { return nextStart; }
    public int consecutiveFailures() { return failures; }
}
