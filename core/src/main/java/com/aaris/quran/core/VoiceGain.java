package com.aaris.quran.core;

/** Per-request, mono 16 kHz PCM conditioning. Keeps only filter state across 20 ms frames. */
public final class VoiceGain {
    public static final int SAMPLE_RATE = 16_000;
    public static final int FRAME_SAMPLES = SAMPLE_RATE / 50;
    private static final double MAX_GAIN = 8, TARGET_RMS = 2400, PEAK_LIMIT = 30_000;
    private double lastInput, highPass, gain = 1, floor = 18;

    /** Remove low-frequency rumble, lift soft speech smoothly and limit peaks before conversion. */
    public void process(short[] frame) {
        if (frame.length != FRAME_SAMPLES) throw new IllegalArgumentException("Expected one 20 ms frame");
        double energy = 0, peak = 0;
        for (int i = 0; i < frame.length; i++) {
            double input = frame[i];
            highPass = .972 * (highPass + input - lastInput); // ~72 Hz
            lastInput = input;
            frame[i] = (short) Math.round(Math.max(-32768, Math.min(32767, highPass)));
            energy += (double) frame[i] * frame[i];
            peak = Math.max(peak, Math.abs((int) frame[i]));
        }
        double rms = Math.sqrt(energy / frame.length);
        // Follow falling background quickly. Rise slowly so a sustained vowel
        // does not become the new noise floor. Never gate out a quiet frame.
        floor += (Math.min(120, rms) - floor) * (rms < floor ? .15 : .002);
        double contrast = rms / Math.max(10, floor);
        double lift = Math.min(1, Math.max(0, (contrast - 1.4) / 2));
        double target = 1 + lift * (Math.min(MAX_GAIN, TARGET_RMS / Math.max(1, rms)) - 1);
        double ceiling = PEAK_LIMIT / Math.max(1, peak);
        double start = Math.min(gain, ceiling);
        gain = Math.min(ceiling, gain + (target - gain) * (target < gain ? .6 : .25));
        double step = (gain - start) / frame.length;
        for (int i = 0; i < frame.length; i++)
            frame[i] = (short) Math.round(frame[i] * (start + step * (i + 1)));
    }
}
