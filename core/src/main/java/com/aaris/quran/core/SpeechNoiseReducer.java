package com.aaris.quran.core;

import java.util.Arrays;

/**
 * Per-request spectral noise reduction for weak speech over steady background.
 * Uses the current 20 ms block only. Noise power estimates survive the frame,
 * audio does not. No look-ahead, per-frame allocation or discarded samples.
 */
final class SpeechNoiseReducer {
    private static final int SIZE = 512, HALF = SIZE / 2;
    private static final int WIDTH = 4, BANDS = HALF / WIDTH;
    private static final double[] COS = new double[HALF], SIN = new double[HALF];
    static {
        for (int i = 0; i < HALF; i++) {
            double phase = 2 * Math.PI * i / SIZE;
            COS[i] = Math.cos(phase);
            SIN[i] = Math.sin(phase);
        }
    }
    private final double[] real = new double[SIZE], imaginary = new double[SIZE];
    private final double[] noise = new double[BANDS], gain = new double[BANDS];
    private final double[] speech = new double[BANDS];
    private final double[] power = new double[BANDS];
    private int observations, quieterBlocks;
    private double background;

    boolean established() { return observations >= 8; }

    void reset() {
        observations = 0;
        quieterBlocks = 0;
        background = 0;
        Arrays.fill(noise, 0);
        Arrays.fill(speech, 0);
    }

    // Returns a bounded speech-band contrast, never a recognition confidence.
    double process(short[] samples, boolean learn, double rms) {
        return process(samples, learn, rms, false);
    }

    double process(short[] samples, boolean learn, double rms, boolean checkOnset) {
        // Don't learn a new floor from silence, a clipped peak or a loud voice.
        // Require a stable floor for at least 160 ms. A few breathy blocks
        // separated by digital silence must not become a speech noise model.
        // A microphone can change input gain or the fan can stop. Once
        // the room stays much quieter, the old estimate would suppress
        // faint speech for several seconds. Relearn only from quiet blocks.
        if (established() && learn && rms >= 2 && rms < .4 * background) {
            if (++quieterBlocks >= 8) reset();
        } else quieterBlocks = 0;
        boolean stable = observations == 0 || rms > .72 * background && rms < 1.35 * background;
        boolean calibrated = established();
        if (!calibrated && (!stable || !learn || rms < 3)) {
            observations = 0;
            if (!checkOnset || rms < 3) return 0;
            learn = false;
        }
        if (rms < 2 || rms > 600) return 0;
        if (calibrated && !learn && rms > background * 9) return 0;
        for (int i = 0; i < samples.length; i++) real[i] = samples[i];
        transform(false);
        for (int band = 0; band < BANDS; band++) {
            int first = WIDTH * band;
            double energy = 0;
            for (int i = first; i < first + WIDTH; i++)
                energy += real[i] * real[i] + imaginary[i] * imaginary[i];
            power[band] = energy;
        }
        // A rough or breathy onset may have no stable pitch and almost the
        // same total level as the room. Test the old spectrum BEFORE updating
        // it so the first syllable cannot train away the rest of the word.
        double onset = calibrated && rms < 120 ? bandContrast() : 0;
        if (!calibrated && checkOnset) {
            // A short breathy consonant may arrive before the first quiet
            // 160 ms. Never learn it as the room or filter against a partial
            // noise estimate. Only its bounded gain cue leaves this block.
            onset = uncalibratedOnset();
            if (onset > 0 || !learn) {
                observations = 0;
                Arrays.fill(real, 0);
                Arrays.fill(imaginary, 0);
                return onset;
            }
        }
        if (onset > 0) learn = false;
        if (learn) background += (rms - background) / Math.min(10, observations + 1);
        for (int band = 0; band < BANDS; band++) {
            double energy = power[band];
            if (learn) {
                double rate = observations < 10 ? 1. / (observations + 1)
                        : energy < noise[band] ? .18 : .055;
                noise[band] += (energy - noise[band]) * rate;
            }
            // A smooth floor preserves unvoiced consonants. Strong harmonics
            // keep their phase and approach unity without a hard threshold.
            double snr = Math.max(0, energy / Math.max(1, noise[band]) - 1);
            double prior = .55 * speech[band] + .45 * snr;
            gain[band] = .12 + .88 * prior / (1 + prior);
            speech[band] = learn ? 0 : Math.min(16, gain[band] * gain[band] * (snr + 1));
        }
        if (learn) observations = Math.min(10, observations + 1);
        else {
            // Interpolate adjacent 125 Hz bands and mirror the real spectrum.
            for (int i = 0; i <= HALF; i++) {
                double position = Math.max(0, (i - (WIDTH - 1) * .5) / WIDTH);
                int band = Math.min((int) position, BANDS - 1);
                double factor = gain[band] + (position - band)
                        * (gain[Math.min(BANDS - 1, band + 1)] - gain[band]);
                real[i] *= factor;
                imaginary[i] *= factor;
                if (i > 0 && i < HALF) {
                    real[SIZE - i] *= factor;
                    imaginary[SIZE - i] *= factor;
                }
            }
            transform(true);
            for (int i = 0; i < samples.length; i++)
                samples[i] = (short) Math.round(Math.max(-32768, Math.min(32767, real[i] / SIZE)));
        }
        Arrays.fill(real, 0);
        Arrays.fill(imaginary, 0);
        return onset;
    }

    private double uncalibratedOnset() {
        // Require a concentrated mid/high speech band against the whole
        // spectrum. Bass rumble, broadband hiss and impulses lack this shape.
        double total = 0, peak = 0;
        for (int i = 0; i < BANDS; i++) {
            total += power[i];
            // Include low, rough vowels. Keep the first three bands
            // (below 375 Hz) out of the onset detector to reject rumble.
            if (i >= 5 && i < 36) peak = Math.max(peak, power[i] + power[i-1] + power[i-2]);
        }
        return Math.min(.75, Math.max(0, (peak / Math.max(1, total) - .24) * 4));
    }

    private double bandContrast() {
        // Compare the strongest 375 Hz region to the rest of the voice
        // band as well as its learned floor. Exclude hum and broad changes
        // in recording level. Reuse the existing FFT, with no extra frames.
        double total = 0, floor = 0, best = 0;
        for (int i = 2; i < 32; i++) {
            total += power[i];
            floor += noise[i];
            if (i < 4) continue;
            double region = power[i] + power[i-1] + power[i-2];
            double ambient = noise[i] + noise[i-1] + noise[i-2];
            best = Math.max(best, region - 2 * ambient);
        }
        if (total < floor * 1.35) return 0;
        return Math.min(1, Math.max(0, (best / Math.max(1, total) - .16) * 5));
    }

    private void transform(boolean inverse) {
        for (int i = 1, j = 0; i < SIZE; i++) {
            int bit = HALF;
            while ((j & bit) != 0) { j ^= bit; bit >>= 1; }
            j |= bit;
            if (i >= j) continue;
            double value = real[i]; real[i] = real[j]; real[j] = value;
            value = imaginary[i]; imaginary[i] = imaginary[j]; imaginary[j] = value;
        }
        for (int half = 1; half < SIZE; half *= 2) {
            int step = HALF / half;
            for (int first = 0; first < SIZE; first += 2 * half) {
                for (int j = first, k = 0; j < first + half; j++, k += step) {
                    int other = j + half;
                    double c = COS[k], s = inverse ? SIN[k] : -SIN[k];
                    double re = c * real[other] - s * imaginary[other];
                    double im = s * real[other] + c * imaginary[other];
                    real[other] = real[j] - re; imaginary[other] = imaginary[j] - im;
                    real[j] += re; imaginary[j] += im;
                }
            }
        }
    }
}
