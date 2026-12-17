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
import java.util.function.DoubleConsumer;

/** One adaptive microphone pipe. Only the selected Android recognizer receives the live PCM. */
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

    @Override public void start(Runnable unavailable, Runnable denied, DoubleConsumer level) {
        worker = new Thread(() -> capture(unavailable, denied, level), "Aaris-soft-voice");
        worker.start();
    }

    private void capture(Runnable unavailable, Runnable denied, DoubleConsumer level) {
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
            long lastRead = android.os.SystemClock.elapsedRealtime(), nextLevel = 0;
            long peakEnergy = 0;
            while (!closed) {
                int count = mic.read(frame, used, frame.length - used, AudioRecord.READ_NON_BLOCKING);
                if (count < 0) throw new IOException("Mic read failed");
                if (count == 0) {
                    if (android.os.SystemClock.elapsedRealtime() - lastRead > 1500) throw new IOException("Mic stalled");
                    // Wake closer to the end of a partially filled frame,
                    // retaining bounded nonblocking reads for stop/mute.
                    int remainingMs = (frame.length - used) * 1000 / VoiceGain.SAMPLE_RATE;
                    Thread.sleep(Math.max(2, Math.min(8, remainingMs)));
                    continue;
                }
                lastRead = android.os.SystemClock.elapsedRealtime();
                used += count;
                if (used < frame.length) continue;
                used = 0;
                filter.process(frame);
                long energy = 0;
                for (int i = 0; i < frame.length; i++) {
                    energy += (long) frame[i] * frame[i];
                    pcm[2 * i] = (byte) frame[i];
                    pcm[2 * i + 1] = (byte) (frame[i] >> 8);
                }
                if (closed) break;
                writeFrame(out, pcm);
                // Show the loudest 20 ms frame in each 80 ms interval. The
                // logarithmic scale makes quiet sounds visible without clipping
                // the audio itself. Only a bounded scalar leaves this worker.
                peakEnergy = Math.max(peakEnergy, energy);
                if (!closed && lastRead >= nextLevel) {
                    double rms = Math.sqrt(peakEnergy / (double) frame.length);
                    level.accept(Math.min(1, Math.log1p(rms / 32) / Math.log(129)));
                    peakEnergy = 0;
                    nextLevel = lastRead + 80;
                }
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

    // A 640-byte PCM block fits in a single atomic pipe write. A provider
    // can briefly stop reading while delivering its segment. Retry EAGAIN
    // within one frame, never queue more audio or retry a broken descriptor.
    static void writeFrame(java.io.OutputStream out, byte[] pcm) throws IOException, InterruptedException {
        for (int attempt = 0; ; attempt++) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            try {
                out.write(pcm);
                return;
            } catch (IOException failure) {
                if (attempt >= 4 || !(failure.getCause() instanceof ErrnoException)
                        || ((ErrnoException) failure.getCause()).errno != OsConstants.EAGAIN) throw failure;
                Thread.sleep(4);
            }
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
