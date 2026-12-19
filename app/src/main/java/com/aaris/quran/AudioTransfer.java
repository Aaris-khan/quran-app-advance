package com.aaris.quran;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.HttpURLConnection;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** One explicit download reservation. Playback never shares its connection or retry delay. */
final class AudioTransfer {
    static final int MAX_ATTEMPTS = 3;
    private static final long MAX_WAIT_MS = 30_000;
    private final AtomicReference<HttpURLConnection> connection = new AtomicReference<>();
    private final CountDownLatch pause = new CountDownLatch(1);

    boolean paused() { return pause.getCount() == 0; }

    void attach(HttpURLConnection next) throws InterruptedIOException {
        connection.set(next);
        // Pause may race the connection factory or the handoff to this slot.
        if (paused() || Thread.currentThread().isInterrupted()) {
            release(next);
            throw new InterruptedIOException("Download paused");
        }
    }

    void release(HttpURLConnection owned) {
        if (connection.compareAndSet(owned, null)) disconnect(owned);
    }

    void cancel() {
        pause.countDown();
        disconnectAsync(connection.getAndSet(null));
    }

    static boolean interrupted(IOException failure) {
        return Thread.currentThread().isInterrupted() ||
                (failure instanceof InterruptedIOException && !(failure instanceof SocketTimeoutException));
    }

    static void disconnectAsync(HttpURLConnection owned) {
        if (owned == null) return;
        // Some transports wait for a blocked read during disconnect(). A single
        // handoff per cancelled connection keeps that work off the main thread.
        Thread closer = new Thread(() -> disconnect(owned), "Aaris-audio-disconnect");
        closer.start();
    }

    static void disconnect(HttpURLConnection owned) {
        try { owned.disconnect(); }
        catch (RuntimeException ignored) { /* Cleanup must not overwrite the transfer outcome. */ }
    }

    void waitForRetry(long millis) throws InterruptedIOException {
        try {
            if (pause.await(millis, TimeUnit.MILLISECONDS)) throw new InterruptedIOException("Download paused");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            InterruptedIOException stopped = new InterruptedIOException("Audio download interrupted");
            stopped.initCause(interrupted);
            throw stopped;
        }
    }

    private static final class ResponseFailure extends IOException {
        final long minimumDelay;
        ResponseFailure(int code, long minimumDelay) {
            super("Audio server HTTP " + code + (minimumDelay > MAX_WAIT_MS ? " · try again later" : ""));
            this.minimumDelay = minimumDelay;
        }
    }

    static IOException responseFailure(HttpURLConnection source, int code) {
        switch (code) {
            case 408: case 429: case 500: case 502: case 503: case 504:
                return new ResponseFailure(code, retryAfter(source));
            default:
                return new ResponseFailure(code, -1);
        }
    }

    private static long retryAfter(HttpURLConnection source) {
        String header = source.getHeaderField("Retry-After");
        if (header == null) return 0;
        String value = header.trim();
        if (value.matches("[0-9]+")) {
            try { return Math.min(31, Long.parseLong(value)) * 1000L; }
            catch (NumberFormatException overflow) { return MAX_WAIT_MS + 1; }
        }
        long deadline = source.getHeaderFieldDate("Retry-After", -1);
        return deadline <= 0 ? 0 : Math.max(0, deadline - System.currentTimeMillis());
    }

    /** A negative delay means stop and offer a manual Retry. Never shorten a server cooldown. */
    static long retryDelay(IOException failure, int attempt, boolean wordPack) {
        if (attempt >= MAX_ATTEMPTS || Thread.currentThread().isInterrupted()) return -1;
        long base = 1000L * attempt;
        if (failure instanceof ResponseFailure) {
            long minimum = ((ResponseFailure) failure).minimumDelay;
            return minimum < 0 || minimum > MAX_WAIT_MS ? -1 : Math.max(base, minimum);
        }
        if (failure instanceof SocketTimeoutException || failure instanceof SocketException
                || failure instanceof UnknownHostException) return base;
        // Retain the word pack's bounded retries for short/range responses.
        // Reciter validation, storage and decoder errors require explicit action.
        return wordPack && !(failure instanceof InterruptedIOException) ? base : -1;
    }

    static String retryMessage(int attempt) {
        return "Reconnecting · attempt " + (attempt + 1) + "/" + MAX_ATTEMPTS;
    }
}
