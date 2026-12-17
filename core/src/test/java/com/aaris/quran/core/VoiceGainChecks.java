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

        // Exercise the 20 ms phase boundary with a faint fundamental plus
        // second harmonic and noise. Count gain, never infer speech accuracy.
        for (int pitch : new int[]{50,60,70,72,75,100,270,520}) {
            int lifted=0;
            for (int phase=0;phase<16;phase++) {
                java.util.Random noise=new java.util.Random(34+phase);
                VoiceGain filter=new VoiceGain();
                for (int n=0;n<6;n++) {
                    short[] frame=new short[VoiceGain.FRAME_SAMPLES];
                    for (int i=0;i<frame.length;i++) {
                        double t=(n*frame.length+i)*2*Math.PI*pitch/VoiceGain.SAMPLE_RATE+phase*Math.PI/8;
                        frame[i]=(short)Math.round(10*Math.sin(t)+(pitch>60?2*Math.sin(2*t)+noise.nextGaussian():0));
                    }
                    double input=rms(frame);
                    filter.process(frame);
                    if (rms(frame)>2*input) lifted++;
                }
            }
            check(pitch<=60?lifted==0:lifted>=90, "Voiced lift and mains rejection at "+pitch+" Hz: "+lifted+"/96");
        }
        // A low-pitched vowel followed by a very quiet, unpitched,
        // band-limited consonant. Raw levels never drive reader movement.
        VoiceGain relaxed = new VoiceGain();
        java.util.Random random = new java.util.Random(462);
        short[] input = new short[VoiceGain.FRAME_SAMPLES];
        for (int frame=0; frame<25; frame++) {
            for (int i=0; i<input.length; i++) input[i]=(short)Math.round(random.nextGaussian()*8);
            relaxed.process(input);
        }
        check(rms(input)<7.5,"Stationary background attenuates without hard gating");
        input=tone(18,0);
        double before=rms(input);
        relaxed.process(input);
        check(rms(input)>14*before,"Faint syllable lifts on its first 20 ms frame");
        double previous=0;
        for (int i=0; i<input.length; i++) {
            previous=.66*previous+random.nextGaussian()*5;
            input[i]=(short)Math.round(previous);
        }
        before=rms(input);
        relaxed.process(input);
        check(rms(java.util.Arrays.copyOfRange(input,100,input.length))>3*before,
                "Consonant below the old noise floor remains audible after the gain ramp");
        spectralContrast();
        weakOnsets();
        immediateSpeech();
        afterPause();
        steadyQuietReading();
        breathAfterSoftSpeech();
        abruptChanges();
        sustainedBreath();
        return checks;
    }

    /** Spectrally concentrated, unpitched starts lasting longer than 160 ms. */
    private static void sustainedBreath() {
        for (int kind = 0; kind < 4; kind++) {
            java.util.Random random = new java.util.Random(11292);
            int lifted = 0;
            for (int trial = 0; trial < 150; trial++) {
                VoiceGain filter = new VoiceGain();
                double envelope = 0;
                short[] frame = new short[VoiceGain.FRAME_SAMPLES];
                for (int block = 0; block < 17; block++) {
                    for (int i = 0; i < frame.length; i++) {
                        double t = (block * frame.length + i) * 2 * Math.PI / VoiceGain.SAMPLE_RATE;
                        envelope = .96 * envelope + random.nextGaussian() * 3;
                        double input = 3.5 * random.nextGaussian();
                        if (kind == 0) input += envelope * Math.cos((1350 + trial * 14) * t);
                        if (kind == 1) input += envelope * (Math.cos((1600 + trial * 5) * t)
                                + .8 * Math.cos((900 + trial * 5) * t));
                        if (kind == 2) input += 6 * random.nextGaussian();
                        if (kind == 3) input += 11 * Math.cos(60 * t);
                        frame[i] = (short) Math.round(input);
                    }
                    double before = rms(frame);
                    filter.process(frame);
                    if (block >= 8 && rms(frame) > 3 * before) lifted++;
                }
            }
            check(kind == 0 ? lifted >= 650 : kind == 1 ? lifted >= 510 : lifted <= 3,
                    "Sustained breath, broadband hiss and mains hum " + kind + " lifted " + lifted + "/1350");
        }
    }

    private static void breathAfterSoftSpeech() {
        for (int kind = 0; kind < 3; kind++) {
            java.util.Random random = new java.util.Random(234);
            int lifted = 0;
            for (int trial = 0; trial < 180; trial++) {
                VoiceGain filter = new VoiceGain();
                short[] frame = new short[VoiceGain.FRAME_SAMPLES];
                for (int i = 0; i < 3; i++) filter.process(tone(23, i * frame.length));
                for (int i = 0; i < 5 + trial % 20; i++) filter.process(new short[frame.length]);
                double envelope = 0;
                for (int i = 0; i < frame.length; i++) {
                    double t = i * 2 * Math.PI / VoiceGain.SAMPLE_RATE;
                    envelope = .962 * envelope + 2 * random.nextGaussian();
                    double value = 3 * random.nextGaussian();
                    if (kind == 0) value += envelope * Math.sin((840 + 14 * trial) * t);
                    if (kind == 1) value += 6 * random.nextGaussian();
                    if (kind == 2) value += 9 * Math.cos(60 * t);
                    frame[i] = (short)Math.round(value);
                }
                double before = rms(frame);
                filter.process(frame);
                if (rms(frame) > 3 * before) lifted++;
            }
            check(kind == 0 ? lifted >= 90 : lifted <= 2,
                    "Reacquire a soft fricative after a vowel without mistaking room noise for speech: " + kind + " " + lifted);
        }
    }

    private static void abruptChanges() {
        for (int n = 1; n < 5; n++) {
            VoiceGain filter = new VoiceGain();
            for (int i = 0; i < n; i++) filter.process(tone(20, i * VoiceGain.FRAME_SAMPLES));
            short[] loud = tone(8000, n * VoiceGain.FRAME_SAMPLES);
            filter.process(loud);
            check(peak(loud) < 7000 && rms(loud) > 1000, "Rapid change after " + n + " quiet frames");
        }
        // The limiter should follow a loud vowel after a faint one without
        // blasting its first samples, then recover on the next soft word.
        for (int level : new int[]{2400, 7000, 21000, 31000}) {
            VoiceGain filter = new VoiceGain();
            for (int n = 0; n < 12; n++) filter.process(tone(23, n * VoiceGain.FRAME_SAMPLES));
            short[] loud = tone(level, 12 * VoiceGain.FRAME_SAMPLES);
            filter.process(loud);
            check(peak(loud) < 7000 && rms(loud) > 1000, "Bounded, audible transition at " + level);
            for (int n = 0; n < 2; n++) filter.process(tone(23, n * VoiceGain.FRAME_SAMPLES));
            short[] soft = tone(23, 2 * VoiceGain.FRAME_SAMPLES);
            filter.process(soft);
            check(rms(soft) > 230, "Faint word recovers in the same request at " + level);
        }
        for (int position : new int[]{2, 76, 178, VoiceGain.FRAME_SAMPLES - 3}) {
            short[] clean = tone(20, 0), disturbed = clean.clone();
            disturbed[position] = position == 76 ? Short.MIN_VALUE : Short.MAX_VALUE;
            new VoiceGain().process(clean);
            new VoiceGain().process(disturbed);
            check(peak(disturbed) < 600 && Math.abs(rms(clean) - rms(disturbed)) < 5,
                    "One bad ADC sample cannot suppress an otherwise faint word");
        }
        short[] transientSound = new short[VoiceGain.FRAME_SAMPLES];
        transientSound[40] = 15000;
        transientSound[41] = -15000;
        new VoiceGain().process(transientSound);
        check(peak(transientSound) > 8000, "A multi-sample transient is preserved");
    }

    // A 140 ms vs 360 ms breath in otherwise quiet speech should not
    // cause a sudden level change on the same next consonant.
    private static void steadyQuietReading() {
        java.util.Random random = new java.util.Random(383);
        int surges = 0;
        for (int trial = 0; trial < 120; trial++) {
            short[] next = new short[VoiceGain.FRAME_SAMPLES];
            double breath = 0;
            for (int i = 0; i < next.length; i++) {
                double t = i * 2 * Math.PI / VoiceGain.SAMPLE_RATE;
                breath = .96 * breath + 2 * random.nextGaussian();
                next[i] = (short)Math.round(3 * random.nextGaussian() + breath * Math.sin((1350 + trial * 19) * t));
            }
            double reference = 0;
            for (int pause : new int[]{7,18}) {
                VoiceGain gain = new VoiceGain();
                for (int i = 0; i < 3; i++) gain.process(tone(22, i * next.length));
                for (int i = 0; i < pause; i++) gain.process(new short[next.length]);
                short[] frame = next.clone();
                gain.process(frame);
                if (pause == 7) reference = rms(frame);
                else if (rms(frame) > 1.5 * reference || rms(frame) * 1.5 < reference) surges++;
            }
        }
        check(surges <= 2, "Consistent quiet input across breath lengths: " + surges);
    }

    /** Same live request, first a noisy room and a loud phrase, then a quiet one. */
    private static void afterPause() {
        for (int kind = 0; kind < 6; kind++) {
            java.util.Random random = new java.util.Random(48747);
            int lifted = 0;
            for (int trial = 0; trial < 120; trial++) {
                VoiceGain filter = new VoiceGain();
                short[] frame = new short[VoiceGain.FRAME_SAMPLES];
                for (int n = 0; n < 25; n++) {
                    for (int i = 0; i < frame.length; i++) frame[i] = (short)Math.round(25 * random.nextGaussian());
                    filter.process(frame);
                }
                for (int n = 0; n < 3; n++) {
                    for (int i = 0; i < frame.length; i++)
                        frame[i] = (short)(14500 * Math.sin(2 * Math.PI * 132 * (n * frame.length + i) / VoiceGain.SAMPLE_RATE));
                    filter.process(frame);
                }
                for (int n = 0; n < 18; n++) {
                    for (int i = 0; i < frame.length; i++)
                        frame[i] = (short)Math.round((kind == 5 ? 3 : 0) * random.nextGaussian());
                    filter.process(frame);
                }
                double breath = 0;
                for (int i = 0; i < frame.length; i++) {
                    double t = i * 2 * Math.PI / VoiceGain.SAMPLE_RATE;
                    breath = .96 * breath + 2 * random.nextGaussian();
                    double value = 3 * random.nextGaussian();
                    if (kind == 0 || kind == 5) value += breath * Math.sin((1350 + trial * 19) * t);
                    if (kind == 1) value += breath * Math.sin((420 + trial * 3) * t);
                    if (kind == 2) value += 7 * random.nextGaussian();
                    if (kind == 3) value += 10 * Math.sin(60 * t);
                    if (kind == 4 && i == trial) value += 2000;
                    frame[i] = (short)Math.round(value);
                }
                double before = rms(frame);
                filter.process(frame);
                if (rms(frame) > 2 * before) lifted++;
            }
            check(kind < 2 ? lifted >= 90 : kind == 5 ? lifted >= 65 : lifted <= 2,
                    "Post-pause lift vs hiss, hum and clicks, case " + kind + ": " + lifted);
        }
    }

    private static void immediateSpeech() {
        // Alternate immediate starts with long digital silence. Neither
        // supplies a noise spectrum for the first 20 ms of speech.
        for (int kind = 0; kind < 4; kind++) {
            java.util.Random random = new java.util.Random(7913);
            int lifted = 0;
            for (int trial = 0; trial < 80; trial++) {
                VoiceGain filter = new VoiceGain();
                short[] first = new short[VoiceGain.FRAME_SAMPLES];
                if ((trial & 1) != 0) for (int i = 0; i < 40; i++) filter.process(first);
                double breath = 0;
                for (int i = 0; i < first.length; i++) {
                    double t = 2 * Math.PI * i / VoiceGain.SAMPLE_RATE;
                    double input = 3 * random.nextGaussian();
                    breath = .965 * breath + 2.2 * random.nextGaussian();
                    if (kind == 0) input += breath * Math.sin((1350 + trial * 28) * t);
                    if (kind == 1) input += 9 * random.nextGaussian();
                    if (kind == 2) input += 14 * Math.sin(60 * t);
                    if (kind == 3 && i == trial) input += 1100;
                    first[i] = (short) Math.round(input);
                }
                double before = rms(first);
                filter.process(first);
                if (rms(first) > before * 2) lifted++;
                short[] loud = tone(32_000, trial);
                filter.process(loud);
                check(peak(loud) <= 30_000, "Abrupt loud signals must remain bounded after soft input");
            }
            check(kind == 0 ? lifted >= 60 : lifted <= 2,
                    "First-frame breath, hiss, hum and impulse separation " + kind + ": " + lifted);
        }
    }

    /** Deterministic acoustic probes. Signal level is not a recognition score. */
    private static void weakOnsets() {
        for (int kind = 0; kind < 5; kind++) {
            java.util.Random random = new java.util.Random(135);
            int lifted = 0;
            for (int trial = 0; trial < 20; trial++) {
                VoiceGain filter = new VoiceGain();
                short[] frame = new short[VoiceGain.FRAME_SAMPLES];
                double breath = 0;
                for (int block = 0; block < 40; block++) {
                    for (int i = 0; i < frame.length; i++) {
                        double t = (block * frame.length + i) * 2 * Math.PI / VoiceGain.SAMPLE_RATE;
                        double pitch = t * (120 + trial);
                        double value = 12 * random.nextGaussian();
                        if (block >= 30) {
                            if (kind == 1) value += 4 * Math.sin(pitch) + 8 * Math.sin(2 * pitch) + 4 * Math.sin(4 * pitch);
                            if (kind == 2) {
                                breath = .97 * breath + 2.4 * random.nextGaussian();
                                value += breath * Math.sin(2150 * t);
                            }
                            if (kind == 3) value += 18 * Math.sin(60 * t);
                            if (kind == 4) value += 7 * random.nextGaussian();
                        }
                        frame[i] = (short) Math.round(value);
                    }
                    double before = rms(frame);
                    filter.process(frame);
                    if (block >= 30 && rms(frame) > 2 * before) lifted++;
                }
            }
            boolean speech = kind == 1 || kind == 2;
            check(speech ? lifted > 110 : lifted <= 2,
                    "Weak harmonics and unvoiced onsets vs steady hiss, hum and broadband changes: " + kind + " " + lifted);
        }
    }

    private static void spectralContrast() {
        SpeechNoiseReducer reducer = new SpeechNoiseReducer();
        java.util.Random rng = new java.util.Random(931);
        for (int n = 0; n < 32; n++) {
            short[] hiss = new short[VoiceGain.FRAME_SAMPLES];
            for (int i = 0; i < hiss.length; i++) hiss[i]=(short)Math.round(9*rng.nextGaussian());
            short[] original = hiss.clone();
            reducer.process(hiss,true,rms(hiss));
            check(java.util.Arrays.equals(hiss,original),"Learning must preserve the incoming block");
        }
        double before = 0, after = 0;
        for (int n = 0; n < 48; n++) {
            short[] clean = tone(18,n*VoiceGain.FRAME_SAMPLES);
            short[] mixed = clean.clone();
            for (int i = 0; i < mixed.length; i++) {
                mixed[i] += (short)Math.round(9*rng.nextGaussian());
                before += Math.pow(mixed[i]-clean[i],2);
            }
            short[] cold = mixed.clone();
            new SpeechNoiseReducer().process(cold,false,rms(cold));
            check(java.util.Arrays.equals(cold,mixed),"A new request has no previous background estimate");
            reducer.process(mixed,false,rms(mixed));
            for (int i = 0; i < mixed.length; i++) after += Math.pow(mixed[i]-clean[i],2);
        }
        check(after < .45*before,"Steady hiss energy around a weak tone, residual "+after/before);
    }
}
