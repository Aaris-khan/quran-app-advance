package com.aaris.quran.core;

/** Per-request, mono 16 kHz PCM conditioning. Keeps only filter state across 20 ms frames. */
public final class VoiceGain {
    public static final int SAMPLE_RATE = 16_000;
    public static final int FRAME_SAMPLES = SAMPLE_RATE / 50;
    private static final double MAX_GAIN = 22, TARGET_RMS = 2400, PEAK_LIMIT = 30_000;
    private static final int RAMP_SAMPLES = SAMPLE_RATE / 200; // 5 ms, no look-ahead
    private double lastInput, highPass, gain = 1, floor = 16;
    private int voiceHold, quietFrames;
    private boolean boostedSyllable;
    private boolean recalibrateAfterPause;
    // Opening window for a consonant before the first vowel. A long
    // pause before speaking is free.
    private int openingFrames = 8, extendedFrames;
    private final SpeechNoiseReducer noiseReducer = new SpeechNoiseReducer();

    /** Remove low-frequency rumble, lift soft speech smoothly and limit peaks before conversion. */
    public void process(short[] frame) {
        if (frame.length != FRAME_SAMPLES) throw new IllegalArgumentException("Expected one 20 ms frame");
        // An isolated ADC spike can set both the high-pass state and the
        // limiter for a whole quiet syllable. Repair only a single outlier
        // surrounded by four much smaller samples. Preserve wider plosives.
        for (int i = 2; i < frame.length - 2; i++) {
            int magnitude = Math.abs((int) frame[i]);
            if (magnitude >= 4096 && Math.abs((int) frame[i - 1]) * 16 < magnitude
                    && Math.abs((int) frame[i + 1]) * 16 < magnitude
                    && Math.abs((int) frame[i - 2]) * 16 < magnitude
                    && Math.abs((int) frame[i + 2]) * 16 < magnitude)
                frame[i] = (short) ((frame[i - 1] + frame[i + 1]) / 2);
        }
        double energy = 0, peak = 0, difference = 0;
        for (int i = 0; i < frame.length; i++) {
            double input = frame[i];
            highPass = .972 * (highPass + input - lastInput); // ~72 Hz
            lastInput = input;
            frame[i] = (short) Math.round(Math.max(-32768, Math.min(32767, highPass)));
            energy += (double) frame[i] * frame[i];
            if (i > 0) {
                double delta = frame[i] - frame[i - 1];
                difference += delta * delta;
            }
            peak = Math.max(peak, Math.abs((int) frame[i]));
        }
        double rms = Math.sqrt(energy / frame.length);
        // Some phones supply near-silence between phrases. A segmented
        // request can stay open for minutes, including after the room quiets.
        // Don't suppress the next breath with the previous room's spectrum.
        // A consistently quiet recitation has no loud estimate to undo.
        // Restarting the onset boost on every short breath pumps its level.
        if (rms >= 120 || noiseReducer.established()) recalibrateAfterPause = true;
        if (rms < 4 && peak <= 16) {
            if (quietFrames < 8) quietFrames++;
            // A quiet vowel ends the initial spectral check. After 80 ms
            // of near-silence let the next breathy consonant earn its own
            // gain, even in a long segmented session with no loud frames.
            // Keep the learned floor and the gain ramp through the breath.
            if (quietFrames == 4 && !noiseReducer.established()) {
                openingFrames = 8;
                extendedFrames = 0;
            }
            if (quietFrames == 8 && recalibrateAfterPause) {
                recalibrateAfterPause = false;
                noiseReducer.reset();
                openingFrames = 8;
                extendedFrames = 0;
                floor = 6;
            }
        } else quietFrames = 0;
        // A short voiced onset can be below the initial background estimate. A
        // repeating waveform supplies a second cue, without waiting for more audio.
        boolean voiced = rms >= 3 && peak < 6 * rms && periodic(frame, rms < 14);
        if (voiced) {
            openingFrames = 0;
            voiceHold = 5;
        }
        else if (voiceHold > 0) voiceHold--;
        // Learn steady hiss even when it is louder than soft speech. Hold through
        // a vowel and its trailing consonants so they do not raise the estimate.
        double contrast = rms / Math.max(6, floor);
        if (rms < floor || voiceHold == 0)
            floor += (Math.min(500, rms) - floor) * (rms < floor ? .25 : .10);
        // Derivative energy separates a breathy speech-band onset from
        // rumble and broadband hiss. It only shapes gain, never drops PCM.
        double flux = difference / Math.max(1, energy);
        boolean speechBand = rms >= 4 && peak < 5.5 * rms && flux > .045 && flux < 1.55;
        double lift = Math.min(1, Math.max(0, (contrast - 1.15) / 1.5));
        // A single weak vowel can be the whole request. Keep the gain ceiling,
        // but use periodicity to reach it sooner, even below the initial floor.
        if (voiced) lift = Math.max(lift, Math.min(1, (rms - 2) / 7));
        else if (speechBand && voiceHold > 0)
            lift = Math.max(lift, .22 * voiceHold / 4.);
        // A whisper or a fricative may have no pitch. Keep it audible without
        // applying full gain to unvoiced background or a single transient.
        double maximum = voiced || speechBand && voiceHold > 0 ? MAX_GAIN : speechBand ? 5 : 3;
        double target = 1 + lift * (Math.min(maximum, TARGET_RMS / Math.max(1, rms)) - 1);
        // A soft expander attenuates sustained background between syllables.
        // Bypass it immediately on voice onset. No silence or look-ahead gate.
        if (!voiced && voiceHold == 0 && contrast < 1.25)
            target *= .74 + .26 * Math.max(0, (contrast - .95) / .30);
        // Learn background only outside a syllable. Reduce noise in the
        // boosted signal, before the final peak measurement and gain ramp.
        if (peak < 6000 && rms <= 600) {
            boolean learn = !voiced && voiceHold == 0 && contrast < 1.35;
            boolean checkOnset = !voiced && rms < 120 && peak < rms * 5.5 && flux > .018;
            // A hoarse onset can outlast 160 ms without a periodic vowel
            // or eight stable noise frames. Keep testing its spectrum
            // through the syllable instead of dropping to unity mid-word.
            double onset = noiseReducer.process(frame, learn, rms, checkOnset && openingFrames > 0);
            if (checkOnset && onset > 0) {
                if (openingFrames == 1 && extendedFrames < 8 && voiceHold > 0
                        && speechBand && !noiseReducer.established()) {
                    openingFrames++;
                    extendedFrames++;
                }
                // Limit unpitched evidence to a fraction of voiced gain. A
                // quiet fricative can precede the first vowel of the request.
                target = Math.max(target, 1 + 11 * onset);
                voiceHold = Math.max(voiceHold, 2);
            }
            // Keep quiet consonants connected through brief dips in pitch.
            // Limit the decay for at most the five-frame syllable hold.
            if (!voiced && voiceHold > 0 && noiseReducer.established() && rms < 120)
                target = Math.max(target, .78 * gain);
            if (!learn || onset > 0)
                for (short sample : frame) peak = Math.max(peak, Math.abs((int)sample));
        }
        if (openingFrames > 0 && quietFrames == 0) openingFrames--;
        double ceiling = PEAK_LIMIT / Math.max(1, peak);
        // A loud onset after a whisper must not start at the old 22x gain.
        // Keep its first few milliseconds within the same range as the
        // steady vowel, even if the peak limiter alone would permit more.
        double start = Math.min(gain, ceiling);
        // One boosted 20 ms frame is enough to reach high gain. A fast
        // speaker can change level well before a full syllable has passed.
        if (boostedSyllable && rms > 600 && peak < 4 * rms && target < start) {
            start = Math.min(start, 1.6 * TARGET_RMS / rms);
            gain = start;
        }
        boostedSyllable = rms < 600 && voiceHold > 0 && rms >= 3;
        double response = target < gain ? .75 : voiced ? .82 : .35;
        gain = Math.min(ceiling, gain + (target - gain) * response);
        double step = (gain - start) / RAMP_SAMPLES;
        for (int i = 0; i < frame.length; i++)
            frame[i] = (short) Math.round(frame[i] * (i < RAMP_SAMPLES ? start + step * (i + 1) : gain));
    }

    /** Bounded normalized autocorrelation, including low-register onsets. No audio survives this frame. */
    private static boolean periodic(short[] frame, boolean faint) {
        // Reject DC steps, low rumble and alternating high-frequency samples.
        int crossings = 0;
        int previous = frame[0];
        for (int i = 1; i < frame.length; i++) {
            int value = faint ? frame[i] + frame[i - 1] : frame[i];
            if ((value < 0) != (previous < 0)) crossings++;
            previous = value;
        }
        if (crossings < 2 || crossings > frame.length / 3) return false;
        boolean negativeLobe = false;
        for (int lag = 16; lag <= 216; lag += 2) {
            double cross = 0, left = 0, right = 0;
            for (int i = faint ? lag + 1 : lag; i < frame.length; i += 2) {
                int x = frame[i], y = frame[i - lag];
                // Smooth only the pitch detector. Leave the original high-frequency
                // consonants in the audio we pass to the recognizer.
                if (faint) {
                    x += frame[i - 1];
                    y += frame[i - lag - 1];
                }
                cross += x * y;
                left += x * x;
                right += y * y;
            }
            // Adjacent samples of a 50/60 Hz mains hum are also correlated.
            // Require a return to positive correlation after a negative lobe.
            if (cross < 0) negativeLobe = true;
            // Very quiet frames need a stronger correlation to rule out random hiss.
            // At 70–80 Hz the first return can fall beyond 188 samples. In a
            // 20 ms frame only 2 crossings may be visible. Demand stronger
            // correlation for that short overlap and keep a margin above mains hum.
            double threshold = lag > 188 || crossings < 3 ? .72 : faint ? .36 : .25;
            if (lag >= 30 && negativeLobe && cross > 0
                    && cross * cross >= threshold * left * right) return true;
        }
        return false;
    }
}
