package nl.fiechtor.agent;

import android.media.*;
import android.os.SystemClock;
import java.io.IOException;
import java.util.Arrays;

// Foreground take recording with automatic silence stop. PCM stays in memory and is
// discarded by the caller.
final class PersonalizationRecorder {
    static final int MAX_MS = 5000, TRAILING_SILENCE_MS = 700;
    volatile boolean active, speech, cancelled;
    volatile int elapsedMs;
    volatile float level;

    void cancel() { cancelled = true; }

    short[] record() throws IOException {
        int rate = AudioFeatures.SAMPLE_RATE;
        int min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        if (min <= 0) throw new IOException("16 kHz microphone unavailable");
        AudioRecord audio = null;
        int maxSamples = MAX_MS * rate / 1000, silenceLimit = TRAILING_SILENCE_MS * rate / 1000;
        short[] buffer = new short[maxSamples];
        int read = 0, silence = 0;
        boolean spoke = false;
        long start = SystemClock.elapsedRealtime();
        active = true; speech = false; elapsedMs = 0; level = 0;
        boolean marked = false;
        try {
            if (cancelled) return new short[0];
            AppAudio.recording(true);
            marked = true;
            audio = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, rate,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(min, 6400));
            if (audio.getState() != AudioRecord.STATE_INITIALIZED) throw new IOException("Cannot initialize microphone");
            audio.startRecording();
            if (audio.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) throw new IOException("Cannot start microphone");
            while (read < maxSamples && !cancelled) {
                int n = audio.read(buffer, read, Math.min(512, maxSamples - read));
                if (cancelled) break;
                if (n < 0) throw new IOException("Microphone read error: " + n);
                if (n == 0) continue;
                double sum = 0;
                for (int i = 0; i < n; i++) {
                    double x = buffer[read + i] / 32768.0;
                    sum += x * x;
                }
                float rms = (float) Math.sqrt(sum / Math.max(1, n));
                read += n;
                elapsedMs = (int) Math.min(MAX_MS, SystemClock.elapsedRealtime() - start);
                level = Math.min(1f, rms / 0.25f);
                if (rms >= 0.008f) { spoke = true; speech = true; silence = 0; }
                else if (spoke) {
                    silence += n;
                    if (silence >= silenceLimit) break;
                }
                if (elapsedMs >= MAX_MS) break;
            }
            speech = spoke;
            return Arrays.copyOf(buffer, read);
        } finally {
            active = false;
            level = 0;
            if (marked) AppAudio.recording(false);
            if (audio != null) {
                try { audio.stop(); } catch (Exception ignored) {}
                audio.release();
            }
        }
    }
}
