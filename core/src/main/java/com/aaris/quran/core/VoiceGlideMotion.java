package com.aaris.quran.core;

/** Frame-rate independent motion for a reading anchor, expressed in display pixels. */
public final class VoiceGlideMotion {
    public static final float OPTICAL_CENTER = .42f;
    public static final float LONG_PASSAGE_TOP = .22f;
    private static final double TIME_CONSTANT_SECONDS = .20;
    private static final double MAX_SPEED_DP_PER_SECOND = 180.;
    private static final double MAX_ACCELERATION_DP_PER_SECOND_SQUARED = 900.;
    private final double density;
    private double velocity, carry;
    private int ordinal = -1, word, wordCount;
    private long observedAt;
    private double secondsPerWord;
    private boolean relocating;

    public VoiceGlideMotion(float density) {
        this.density = Float.isFinite(density) && density > 0 ? density : 1.;
    }

    /** Insets are already in viewport coordinates; overlapping bottom insets are not summed. */
    public static float readableHeight(int height, int topPadding, int bottomPadding, int bottomOcclusion) {
        return Math.max(1, height - Math.max(0, topPadding) - Math.max(Math.max(0, bottomPadding), Math.max(0, bottomOcclusion)));
    }

    public static float opticalAnchor(int height, int topPadding, int bottomPadding, int bottomOcclusion) {
        return Math.max(0, topPadding) + readableHeight(height, topPadding, bottomPadding, bottomOcclusion) * OPTICAL_CENTER;
    }

    /** Start/stop hysteresis prevents neighboring short ayahs from constantly nudging the page. */
    public boolean shouldStart(double distancePx) {
        return Double.isFinite(distancePx) && Math.abs(distancePx) > 28. * density;
    }

    public boolean isSettled(double distancePx) {
        return !Double.isFinite(distancePx) || Math.abs(distancePx) <= 2. * density;
    }

    public void reset() { velocity = carry = 0.; }

    /** Observe confirmed source positions only. Never extrapolate past a spoken word. */
    public void observe(int nextOrdinal, int nextWord, int words, long timeMs) {
        if (nextOrdinal < 0 || nextWord < 0 || nextWord >= words) return;
        if (ordinal == nextOrdinal && word == nextWord) return;
        long elapsed = timeMs - observedAt;
        int advanced = nextOrdinal == ordinal ? nextWord - word
                : nextOrdinal == ordinal + 1 ? wordCount - word + nextWord : 0;
        relocating = ordinal >= 0 && advanced <= 0;
        if (ordinal < 0 || relocating || elapsed <= 0 || elapsed > 5000) {
            secondsPerWord = 0;
        } else {
            // A provider can deliver several words together. Smooth the per-word time,
            // bounding jitter from rapid partials and pauses between requests.
            double sample = Math.max(.16, Math.min(1.6, elapsed / (1000. * advanced)));
            secondsPerWord = secondsPerWord == 0 ? sample : .60 * secondsPerWord + .40 * sample;
        }
        ordinal = nextOrdinal; word = nextWord; wordCount = words; observedAt = timeMs;
    }

    /** A settled line keeps its cadence. A new reading session starts fresh. */
    public void clearTarget() {
        reset();
        ordinal = -1; secondsPerWord = 0; relocating = false;
    }

    /**
     * A lost frame never becomes a large catch-up jump. Fractional pixels are retained so
     * slow motion does not stall; speed and acceleration use time, not refresh-rate counts.
     */
    public int step(double distancePx, double elapsedSeconds) {
        if (isSettled(distancePx)) { reset(); return 0; }
        if (!Double.isFinite(elapsedSeconds) || elapsedSeconds <= 0) return 0;
        double dt = Math.min(.05, elapsedSeconds);
        double sign = Math.signum(distancePx);
        if (Math.signum(velocity) != sign) reset();
        double speed = MAX_SPEED_DP_PER_SECOND, accel = MAX_ACCELERATION_DP_PER_SECOND_SQUARED;
        double timeConstant = TIME_CONSTANT_SECONDS;
        if (ordinal >= 0) {
            double pace = relocating ? 2.2 : secondsPerWord == 0 ? 1. : Math.max(.65, Math.min(2., .55 / secondsPerWord));
            // Let a far target catch up promptly, then ease into the same line-sized
            // motion as a nearby target. Respect the remaining braking distance.
            double distance = Math.abs(distancePx) / density;
            accel = Math.min(9000., 1800. * pace + 10. * distance);
            speed = Math.min(2000., Math.min(Math.max(250. * pace, 3.5 * distance), Math.sqrt(2. * accel * distance)));
            timeConstant = .15 / pace;
        }
        double desiredStep = distancePx * -Math.expm1(-dt / timeConstant);
        double desiredVelocity = sign * Math.min(Math.abs(desiredStep / dt), speed * density);
        double acceleration = accel * density * dt;
        double nextVelocity = velocity + Math.max(-acceleration, Math.min(acceleration, desiredVelocity - velocity));
        double move = (velocity + nextVelocity) * .5 * dt;
        velocity = nextVelocity;
        if (Math.abs(move) >= Math.abs(distancePx)) { move = distancePx; velocity = 0.; }
        double accumulated = move + carry;
        int pixels = (int) accumulated;
        if (Math.abs(pixels) > Math.abs(distancePx)) pixels = (int) distancePx;
        carry = accumulated - pixels;
        return pixels;
    }
}
