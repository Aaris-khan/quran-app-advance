package com.aaris.quran.core;

/** Frame-rate independent motion for a reading anchor, expressed in display pixels. */
public final class VoiceGlideMotion {
    public static final float OPTICAL_CENTER = .42f;
    public static final float LONG_PASSAGE_TOP = .22f;
    private static final double TIME_CONSTANT_SECONDS = .20;
    private static final double MAX_SPEED_DP_PER_SECOND = 180.;
    private static final double MAX_ACCELERATION_DP_PER_SECOND_SQUARED = 900.;
    private final double density;
    private double velocity, carry, pace = 1.;
    private long lastTargetMs = -1, lastLineMs = -1;
    private int pendingWords;
    private double lastLinePx, linePace;
    private boolean repositioning;

    /**
     * Measure accepted changes only. Silence, duplicate callbacks and level
     * updates cannot move the target. Ignore bursts of buffered endpoints.
     */
    public void onTarget(long nowMs, boolean reposition) {
        onTarget(nowMs, reposition, 1);
    }

    /** Some providers batch several words into one callback. Use bounded
     * source progress so one such batch does not look like a long pause. */
    public void onTarget(long nowMs, boolean reposition, int wordsAdvanced) {
        if (reposition) {
            clearPace();
            repositioning = true;
        } else {
            repositioning = false;
            long interval = lastTargetMs < 0 ? 0 : nowMs - lastTargetMs;
            if (wordsAdvanced <= 0) {
                // A corrected endpoint is not an extra word of forward progress.
                linePace = 0;
                pendingWords = 0;
                return;
            }
            // Many providers emit a run of sub-90 ms partials. Keep the
            // measurement origin until there is enough elapsed time to
            // estimate a rate. A single buffered burst cannot set the pace.
            if (lastTargetMs >= 0 && interval >= 0 && interval < 90) {
                pendingWords = Math.min(6, pendingWords + Math.min(6, wordsAdvanced));
                return;
            }
            if (interval >= 90) {
                int words = Math.min(6, pendingWords + Math.min(6, wordsAdvanced));
                double observed = Math.max(.55, Math.min(2.25, 560. * words / interval));
                pace = interval > 3000 ? .65 : .55 * pace + .45 * observed;
            }
        }
        pendingWords = 0;
        lastTargetMs = nowMs;
    }

    /**
     * A word on a new card can be several times farther away than a wrapped
     * word inside the same card. Measure actual content travel independently
     * of scrolling. Never extrapolate beyond the recognized line.
     */
    public void onLine(long nowMs, double contentY, boolean reposition) {
        if (!Double.isFinite(contentY)) return;
        if (reposition || lastLineMs < 0 || nowMs < lastLineMs || nowMs - lastLineMs > 3000) {
            linePace = 0;
        } else {
            double travel = (contentY - lastLinePx) / density;
            if (Math.abs(travel) < 4) return; // More words on the same line.
            long elapsed = nowMs - lastLineMs;
            if (travel < 0) linePace = 0;
            else if (elapsed < 90) return;
            else {
                double observed = Math.min(4.5, 1250 * travel / (elapsed * MAX_SPEED_DP_PER_SECOND));
                linePace = Math.max(observed, .6 * linePace);
            }
        }
        lastLineMs = nowMs;
        lastLinePx = contentY;
    }

    /** A skipped translation changes content coordinates without changing the reader's speed. */
    public void rebaseLine(long nowMs, double contentY) {
        if (!Double.isFinite(contentY)) return;
        lastLineMs = nowMs;
        lastLinePx = contentY;
        linePace = 0;
    }

    /** A run of rapid accepted words earns another line of lead. No clock-driven advance. */
    public int leadLines() { return pace >= 1.5 || linePace >= 1.8 ? 3 : 2; }

    private double readingInset(double height) { return Math.min(.06 * height, 12 * density); }

    private double firstCenter(double height, double lineHeight) {
        double half = Math.min(height / 2, lineHeight / 2);
        return Math.min(height / 2, Math.max(.16 * height, half + readingInset(height)));
    }

    /** Maximum distance from the active line's center to the bottom of an unobscured preview. */
    public double readingRoom(double height, double lineHeight) {
        return height - readingInset(height) - firstCenter(height, lineHeight);
    }

    /** Keep the active line readable, then make room for upcoming lines and the next opening. */
    public double readingAnchor(double height, double lineHeight, double aheadBottom) {
        double normal = height * (OPTICAL_CENTER - .09 * Math.min(1, Math.max(0, pace - 1)));
        return Math.max(firstCenter(height, lineHeight), Math.min(normal, height - readingInset(height) - aheadBottom));
    }

    /** Minimum immediate correction for a clipped source line, in viewport pixels.
     * The rest of the distance to the reading anchor is still animated. */
    public int revealLine(double height, double center, double lineHeight) {
        if (!(height > 0 && lineHeight > 0) || !Double.isFinite(center)) return 0;
        double half = Math.min(height, lineHeight) * .5;
        double edge = Math.min(height / 2, half + readingInset(height));
        if (center + half > height) return (int) Math.ceil(center + edge - height);
        if (center - half < 0) return (int) Math.floor(center - edge);
        return 0;
    }

    public void clearPace() {
        reset();
        pace = 1.;
        pendingWords = 0;
        lastTargetMs = lastLineMs = -1;
        linePace = 0;
        repositioning = false;
    }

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
        // Catch up if the active line would otherwise fall behind the viewport.
        // Keep the default step contract for callers without timed reading targets.
        double catchUp = lastTargetMs < 0 ? 0. : Math.min(3., Math.abs(distancePx) / (240. * density));
        double factor = repositioning ? 3.5 : Math.max(pace, catchUp);
        if (!repositioning && distancePx > 0)
            factor = Math.max(factor, linePace * Math.min(1., distancePx / (64 * density)));
        // Accelerate earlier after confirmed rapid line changes. Leave the
        // speed cap alone and taper back to normal within the last 64 dp.
        double response = !repositioning && distancePx > 0 && linePace > 1.8
                ? 1 + .28 * Math.min(1, distancePx / (64 * density)) : 1;
        double desiredStep = distancePx * -Math.expm1(-dt * Math.sqrt(factor) * response / TIME_CONSTANT_SECONDS);
        double desiredVelocity = sign * Math.min(Math.abs(desiredStep / dt), MAX_SPEED_DP_PER_SECOND * density * factor);
        double acceleration = MAX_ACCELERATION_DP_PER_SECOND_SQUARED * density * dt * factor * response;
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
