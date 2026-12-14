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
    private long retryNotBefore = Long.MIN_VALUE;
    private int failures;

    /** Monotonic retry timing only. Never retain a recognition request or grant. */
    public static final class RetryState {
        private final long notBefore;
        private final int failures;
        private RetryState(long notBefore, int failures) {
            this.notBefore = notBefore;
            this.failures = failures;
        }
    }

    public RetryState retryState() {
        return isEnabled() ? new RetryState(retryNotBefore, failures) : null;
    }

    public void start(long now) {
        start(now, null);
    }

    /** Resume a live configuration change only after the owner rechecks permission. */
    public void start(long now, RetryState retained) {
        if (closed) return;
        epoch++;
        enabled = true;
        request = 0;
        failures = retained == null ? 0 : retained.failures;
        retryNotBefore = retained == null ? Long.MIN_VALUE : retained.notBefore;
        nextStart = foreground ? Math.max(now, retryNotBefore) : Long.MAX_VALUE;
    }

    public void stop() {
        epoch++;
        enabled = false;
        request = 0;
        failures = 0;
        retryNotBefore = Long.MIN_VALUE;
        nextStart = Long.MAX_VALUE;
    }

    public void close() { stop(); closed = true; }

    /** A deliberate new phrase fences all old callbacks while preserving desired-on/foreground. */
    public void restart(long now) {
        if (!isEnabled()) return;
        epoch++;
        request = 0;
        // A new phrase changes transcript ownership, not the provider's retry policy.
        // Keep both its accumulated failures and its pending cooldown. Recording the
        // release gap here also prevents a foreground change from bypassing it.
        retryNotBefore = Math.max(retryNotBefore, deadline(now, 300));
        nextStart = foreground ? retryNotBefore : Long.MAX_VALUE;
    }

    public void setForeground(boolean value, long now) {
        if (foreground == value || closed) return;
        epoch++;
        foreground = value;
        request = 0;
        // Releasing capture does not erase a provider's pending cooldown. An
        // interrupted active request has no pending retry and can resume at once.
        nextStart = enabled && foreground ? Math.max(now, retryNotBefore) : Long.MAX_VALUE;
    }

    /** Returns a nonzero request id exactly once when the next request is due. */
    public long begin(long now) {
        if (closed || !enabled || !foreground || request != 0 || now < nextStart) return 0;
        request = ++sequence;
        retryNotBefore = Long.MIN_VALUE;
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
            retryNotBefore = Long.MIN_VALUE;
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
        retryNotBefore = nextStart = deadline(now, delay);
        return true;
    }

    /** Rearm after a deliberate backend fallback, without manufacturing a fatal stop. */
    public boolean retryWithNewBackend(long expectedEpoch, long expectedRequest, long now) {
        if (!accepts(expectedEpoch, expectedRequest)) return false;
        request = 0;
        failures = 0;
        retryNotBefore = nextStart = deadline(now, 300);
        return true;
    }

    private static long deadline(long now, long delay) {
        return now > Long.MAX_VALUE - delay ? Long.MAX_VALUE : now + delay;
    }

    public boolean isEnabled() { return enabled && !closed; }
    public boolean isForeground() { return foreground; }
    public boolean isClosed() { return closed; }
    public long epoch() { return epoch; }
    public long activeRequest() { return request; }
    public long nextStartAt() { return nextStart; }
    public int consecutiveFailures() { return failures; }
}
