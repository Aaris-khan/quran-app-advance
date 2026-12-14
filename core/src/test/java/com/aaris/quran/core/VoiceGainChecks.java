package com.aaris.quran.core;

/** Deterministic PCM conditioning regressions for the optional external microphone path. */
public final class VoiceGainChecks {
    private static int checks;

    private static void check(boolean value, String message) {
        checks++;
        if (!value) throw new AssertionError(message);
    }

    private static short[] tone(int amplitude, int firstSample) {
        short[] frame = new short[VoiceGain.FRAME_SAMPLES];
        for (int i = 0; i < frame.length; i++) {
            double phase = 2 * Math.PI * 440 * (firstSample + i) / VoiceGain.SAMPLE_RATE;
            frame[i] = (short) Math.round(amplitude * Math.sin(phase));
        }
        return frame;
    }

    private static int peak(short[] frame) {
        int peak = 0;
        for (short sample : frame) peak = Math.max(peak, Math.abs((int) sample));
        return peak;
    }

    private static double rms(short[] frame) {
        double energy = 0;
        for (short sample : frame) energy += (double) sample * sample;
        return Math.sqrt(energy / frame.length);
    }

    public static int run() {
        checks = 0;

        boolean rejected = false;
        try {
            new VoiceGain().process(new short[VoiceGain.FRAME_SAMPLES - 1]);
        } catch (IllegalArgumentException expected) {
            rejected = true;
        }
        check(rejected, "PCM conditioning rejects partial frames");

        VoiceGain silenceGain = new VoiceGain();
        for (int i = 0; i < 20; i++) {
            short[] silence = new short[VoiceGain.FRAME_SAMPLES];
            silenceGain.process(silence);
            check(peak(silence) == 0, "Silence is never amplified into audible samples");
        }

        VoiceGain quietGain = new VoiceGain();
        double inputEnergy = 0, outputEnergy = 0;
        int sample = 0;
        for (int i = 0; i < 80; i++) {
            short[] frame = tone(120, sample);
            sample += frame.length;
            double before = rms(frame);
            quietGain.process(frame);
            double after = rms(frame);
            inputEnergy += before * before;
            outputEnergy += after * after;
            check(peak(frame) <= 30_000, "Quiet-speech lift stays inside the PCM peak ceiling");
        }
        double inputRms = Math.sqrt(inputEnergy / 80);
        double outputRms = Math.sqrt(outputEnergy / 80);
        check(outputRms > inputRms * 2,
                "Sustained quiet speech receives a measurable, smooth gain lift");

        VoiceGain loudGain = new VoiceGain();
        sample = 0;
        for (int i = 0; i < 40; i++) {
            short[] frame = tone(30_000, sample);
            sample += frame.length;
            loudGain.process(frame);
            check(peak(frame) <= 30_000, "Loud speech is limited before PCM conversion");
        }

        VoiceGain dcGain = new VoiceGain();
        short[] dc = null;
        for (int i = 0; i < 10; i++) {
            dc = new short[VoiceGain.FRAME_SAMPLES];
            java.util.Arrays.fill(dc, (short) 1_000);
            dcGain.process(dc);
        }
        check(peak(dc) <= 2, "The high-pass stage removes sustained DC offset");

        return checks;
    }
}
