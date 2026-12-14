package com.aaris.quran;

import android.content.Intent;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.speech.RecognizerIntent;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;

import com.aaris.quran.core.VoiceGain;

import java.io.Closeable;
import java.io.IOException;
import java.util.Arrays;

/** One opt-in microphone pipe. Only the selected Android recognizer receives the live PCM. */
final class SoftVoiceInput implements PersistentVoiceController.AudioInput {
    private static final int BYTES_PER_FRAME = 2 * VoiceGain.FRAME_SAMPLES;
    private final ParcelFileDescriptor reader, writer;
    private volatile boolean closed;
    private Thread worker;

    SoftVoiceInput() throws IOException {
        ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
        reader = pipe[0];
        writer = pipe[1];
    }

    @Override public void attach(Intent request) {
        if (android.os.Build.VERSION.SDK_INT < 33) throw new UnsupportedOperationException("External mic input requires Android 13");
        request.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, reader)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, VoiceGain.SAMPLE_RATE);
    }

    @Override public void start(Runnable unavailable, Runnable denied) {
        worker = new Thread(() -> capture(unavailable, denied), "Aaris-soft-voice");
        worker.start();
    }

    private void capture(Runnable unavailable, Runnable denied) {
        AudioRecord mic = null;
        short[] frame = new short[VoiceGain.FRAME_SAMPLES];
        byte[] pcm = new byte[BYTES_PER_FRAME];
        try (ParcelFileDescriptor.AutoCloseOutputStream out = new ParcelFileDescriptor.AutoCloseOutputStream(writer)) {
            if (closed) return;
            if (android.os.Build.VERSION.SDK_INT < 33) throw new IOException("External mic input requires Android 13");
            // Some providers ignore external input. A full pipe must never block
            // a capture thread, accumulate audio, or keep a microphone alive.
            int flags = Os.fcntlInt(writer.getFileDescriptor(), OsConstants.F_GETFL, 0);
            Os.fcntlInt(writer.getFileDescriptor(), OsConstants.F_SETFL, flags | OsConstants.O_NONBLOCK);
            try { Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO); }
            catch (SecurityException ignored) { /* Optional scheduling hint, unrelated to RECORD_AUDIO. */ }
            int minimum = AudioRecord.getMinBufferSize(VoiceGain.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT);
            if (minimum <= 0) throw new IOException("Unsupported microphone format");
            mic = new AudioRecord.Builder().setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
                    .setAudioFormat(new AudioFormat.Builder().setSampleRate(VoiceGain.SAMPLE_RATE)
                            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                    .setBufferSizeInBytes(Math.max(minimum, BYTES_PER_FRAME * 4)).build();
            if (closed) return;
            mic.startRecording();
            if (mic.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) throw new IOException("Mic busy");
            VoiceGain filter = new VoiceGain();
            int used = 0;
            long lastRead = android.os.SystemClock.elapsedRealtime();
            while (!closed) {
                int count = mic.read(frame, used, frame.length - used, AudioRecord.READ_NON_BLOCKING);
                if (count < 0) throw new IOException("Mic read failed");
                if (count == 0) {
                    if (android.os.SystemClock.elapsedRealtime() - lastRead > 1500) throw new IOException("Mic stalled");
                    Thread.sleep(8);
                    continue;
                }
                lastRead = android.os.SystemClock.elapsedRealtime();
                used += count;
                if (used < frame.length) continue;
                used = 0;
                filter.process(frame);
                for (int i = 0; i < frame.length; i++) {
                    pcm[2 * i] = (byte) frame[i];
                    pcm[2 * i + 1] = (byte) (frame[i] >> 8);
                }
                if (!closed) out.write(pcm);
            }
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        } catch (SecurityException failure) {
            if (!closed) denied.run();
        } catch (RuntimeException | IOException | ErrnoException failure) {
            if (!closed) unavailable.run();
        } finally {
            if (mic != null) mic.release();
            Arrays.fill(frame, (short) 0);
            Arrays.fill(pcm, (byte) 0);
        }
    }

    @Override public void close() {
        closed = true;
        if (worker != null) worker.interrupt();
        else release(writer);
        release(reader);
    }

    private static void release(Closeable end) {
        try { end.close(); } catch (IOException ignored) { }
    }
}
