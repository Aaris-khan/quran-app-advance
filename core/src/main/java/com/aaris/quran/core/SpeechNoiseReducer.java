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
    private int observations;
    private double background;

    boolean established() { return observations >= 8; }

    void process(short[] samples, boolean learn, double rms) {
        // Don't learn a new floor from silence, a clipped peak or a loud voice.
        // Require a stable floor for at least 160 ms. A few breathy blocks
        // separated by digital silence must not become a speech noise model.
        boolean stable = observations == 0 || rms > .72 * background && rms < 1.35 * background;
        if (!established() && (!stable || !learn || rms < 3)) {
            observations = 0;
            return;
        }
        if (rms < 2 || rms > 600) return;
        if (learn) {
            background += (rms - background) / Math.min(10, observations + 1);
        } else if (rms > background * 9) return;
        for (int i = 0; i < samples.length; i++) real[i] = samples[i];
        transform(false);
        for (int band = 0; band < BANDS; band++) {
            int first = WIDTH * band;
            double energy = 0;
            for (int i = first; i < first + WIDTH; i++)
                energy += real[i] * real[i] + imaginary[i] * imaginary[i];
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
