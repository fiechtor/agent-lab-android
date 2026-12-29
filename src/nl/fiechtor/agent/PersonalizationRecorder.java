package nl.fiechtor.agent;

import android.content.Context;
import android.media.*;
import android.os.SystemClock;
import com.k2fsa.sherpa.onnx.Vad;
import java.io.IOException;
import java.util.Arrays;

// Foreground take recording. The voice detector decides what is speech: it ends the take
// and cuts it to the speech, so silence and room noise are not saved. PCM stays in memory and is
// discarded by the caller.
final class PersonalizationRecorder {
    static final int MAX_MS = 5000;
    volatile boolean active, speech, cancelled;
    volatile int elapsedMs, speechMs;
    volatile float level;

    private final Context app;

    PersonalizationRecorder(Context context) { app = context.getApplicationContext(); }

    void cancel() { cancelled = true; }

    short[] record() throws IOException {
        int rate = AudioFeatures.SAMPLE_RATE;
        int min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        if (min <= 0) throw new IOException("16 kHz microphone unavailable");
        AudioRecord audio = null;
        int maxSamples = MAX_MS * rate / 1000;
        short[] buffer = new short[maxSamples];
        int read = 0, filled = 0;
        SpeechTake take = new SpeechTake();
        float[] frame = new float[SpeechTake.FRAME];
        boolean ended = false;
        Vad vad = null;
        long start = SystemClock.elapsedRealtime();
        active = true; speech = false; elapsedMs = 0; speechMs = 0; level = 0;
        boolean marked = false;
        try {
            if (cancelled) return new short[0];
            try {
                ModelFiles.copy(app, "silero_vad.onnx");
                vad = KwsFactory.createVad(ModelFiles.dir(app));
            } catch (Exception | LinkageError e) {
                throw new IOException("Cannot start speech detection");
            }
            AppAudio.recording(true);
            marked = true;
            audio = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, rate,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(min, 6400));
            if (audio.getState() != AudioRecord.STATE_INITIALIZED) throw new IOException("Cannot initialize microphone");
            audio.startRecording();
            if (audio.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) throw new IOException("Cannot start microphone");
            while (read < maxSamples && !cancelled && !ended) {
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
                for (int i = 0; i < n && !ended; i++) {
                    frame[filled++] = buffer[read + i] / 32768f;
                    if (filled < frame.length) continue;
                    filled = 0;
                    ended = take.accept(vad.compute(frame) >= SpeakerCheck.SPEECH_PROBABILITY);
                    speech = take.heard();
                }
                read += n;
                elapsedMs = (int) Math.min(MAX_MS, SystemClock.elapsedRealtime() - start);
                level = Math.min(1f, rms / 0.25f);
                if (elapsedMs >= MAX_MS) break;
            }
            int[] bounds = take.bounds(read);
            speech = bounds != null;
            speechMs = take.voicedMs();
            return bounds == null ? new short[0] : Arrays.copyOfRange(buffer, bounds[0], bounds[1]);
        } finally {
            active = false;
            level = 0;
            if (vad != null) try { vad.release(); } catch (Throwable ignored) {}
            if (marked) AppAudio.recording(false);
            if (audio != null) {
                try { audio.stop(); } catch (Exception ignored) {}
                audio.release();
            }
        }
    }
}
