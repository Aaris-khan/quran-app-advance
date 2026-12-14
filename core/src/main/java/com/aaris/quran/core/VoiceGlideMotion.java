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
    private long lastTargetMs = -1;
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
            reset();
            pace = 1.;
            repositioning = true;
        } else {
            repositioning = false;
            long interval = lastTargetMs < 0 ? 0 : nowMs - lastTargetMs;
            if (interval >= 90) {
                int words = Math.max(1, Math.min(6, wordsAdvanced));
                double observed = Math.max(.55, Math.min(2.25, 560. * words / interval));
                pace = interval > 3000 ? .65 : .55 * pace + .45 * observed;
            }
        }
        lastTargetMs = nowMs;
    }

    public void clearPace() {
        reset();
        pace = 1.;
        lastTargetMs = -1;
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
        double desiredStep = distancePx * -Math.expm1(-dt * Math.sqrt(factor) / TIME_CONSTANT_SECONDS);
        double desiredVelocity = sign * Math.min(Math.abs(desiredStep / dt), MAX_SPEED_DP_PER_SECOND * density * factor);
        double acceleration = MAX_ACCELERATION_DP_PER_SECOND_SQUARED * density * dt * factor;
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
