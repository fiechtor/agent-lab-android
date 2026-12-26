package nl.fiechtor.agent;

import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import java.io.IOException;

// The phone microphone as a 16 kHz mono PCM WakeAudioSource.
final class MicAudioSource implements WakeAudioSource {
    private final AudioRecord record;
    private volatile boolean closed;

    MicAudioSource() throws IOException {
        int min;
        try {
            min = AudioRecord.getMinBufferSize(AudioFeatures.SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        } catch (RuntimeException e) {
            throw new IOException(message("Cannot initialize microphone", e));
        }
        if (min <= 0) throw new IOException("16 kHz microphone unavailable");
        AudioRecord created;
        try {
            created = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION,
                AudioFeatures.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, Math.max(min, 6400));
        } catch (RuntimeException e) {
            throw new IOException(message("Cannot initialize microphone", e));
        }
        if (created.getState() != AudioRecord.STATE_INITIALIZED) {
            created.release();
            throw new IOException("Cannot initialize microphone");
        }
        try {
            created.startRecording();
        } catch (RuntimeException e) {
            created.release();
            throw new IOException(message("Cannot start microphone", e));
        }
        if (created.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
            created.release();
            throw new IOException("Cannot start microphone");
        }
        record = created;
    }

    private static String message(String fallback, RuntimeException e) {
        return e.getMessage() == null ? fallback : fallback + ": " + e.getMessage();
    }

    @Override public boolean microphone() { return true; }

    @Override public int read(short[] pcm, int offset, int count) throws IOException {
        if (closed) return -1;
        int n;
        try {
            n = record.read(pcm, offset, count);
        } catch (RuntimeException e) {
            if (closed) return -1;
            throw new IOException(message("Microphone read error", e));
        }
        if (n < 0) {
            if (closed) return -1;
            throw new IOException("Microphone read error: " + n);
        }
        return n;
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        try { record.stop(); } catch (Exception ignored) {}
        try { record.release(); } catch (Exception ignored) {}
    }
}
