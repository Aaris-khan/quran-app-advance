package com.aaris.quran;

import com.aaris.quran.core.VoiceGain;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;
import org.robolectric.shadows.ShadowAudioRecord;

/** The recognizer shadow delivers scripted callbacks and never drains a PCM
 * descriptor. Robolectric backs each pipe with a regular file and its default
 * recorder produces unlimited samples. Supply silence at the mic's real rate
 * so the actual filter, input ownership and close paths can run normally. */
final class PacedMicrophone {
    private PacedMicrophone() {}

    static void install() {
        ShadowAudioRecord.setSourceProvider(record -> new ShadowAudioRecord.AudioRecordSource() {
            @Override public int readInShortArray(short[] buffer, int offset, int size, boolean blocking) {
                int count = Math.min(size, VoiceGain.FRAME_SAMPLES);
                try {
                    TimeUnit.NANOSECONDS.sleep(TimeUnit.SECONDS.toNanos(1) * count / VoiceGain.SAMPLE_RATE);
                } catch (InterruptedException stopped) {
                    Thread.currentThread().interrupt();
                    return 0;
                }
                Arrays.fill(buffer, offset, offset + count, (short) 0);
                return count;
            }
        });
    }
}
