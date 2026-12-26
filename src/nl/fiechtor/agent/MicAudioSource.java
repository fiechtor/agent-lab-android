package nl.fiechtor.agent;

import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioRecordingConfiguration;
import android.media.MediaRecorder;
import android.os.Build;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

// The phone microphone as a 16 kHz mono PCM WakeAudioSource. cancel() only stops to unblock
// a read; release happens once, from the capture thread calling close().
final class MicAudioSource implements WakeAudioSource {
    private final AudioRecord record;
    private final AtomicBoolean stopped = new AtomicBoolean();
    private final AtomicBoolean released = new AtomicBoolean();
    private volatile boolean cancelling;
    private volatile Runnable silenceListener;
    private AudioManager.AudioRecordingCallback silenceCallback;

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

    void setSilenceListener(Runnable listener) {
        silenceListener = listener;
        if (Build.VERSION.SDK_INT < 29 || released.get() || silenceCallback != null) return;
        AudioManager.AudioRecordingCallback callback = new AudioManager.AudioRecordingCallback() {
            @Override public void onRecordingConfigChanged(List<AudioRecordingConfiguration> configs) {
                Runnable r = silenceListener;
                if (r != null) try { r.run(); } catch (RuntimeException ignored) {}
            }
        };
        try {
            record.registerAudioRecordingCallback(command -> command.run(), callback);
            silenceCallback = callback;
        } catch (RuntimeException ignored) {}
    }

    boolean silenced() {
        if (Build.VERSION.SDK_INT < 29 || released.get()) return false;
        try {
            AudioRecordingConfiguration config = record.getActiveRecordingConfiguration();
            return config != null && config.isClientSilenced();
        } catch (RuntimeException e) {
            return false;
        }
    }

    @Override public int read(short[] pcm, int offset, int count) throws IOException {
        if (cancelling || released.get()) return -1;
        int n;
        try {
            n = record.read(pcm, offset, count);
        } catch (RuntimeException e) {
            if (cancelling || released.get()) return -1;
            throw new IOException(message("Microphone read error", e));
        }
        if (n < 0) {
            if (cancelling || released.get()) return -1;
            throw new IOException("Microphone read error: " + n);
        }
        return n;
    }

    // Called from the service/cancel thread: stop to unblock read, never release.
    @Override public void cancel() {
        cancelling = true;
        stopOnce();
    }

    private void stopOnce() {
        if (stopped.compareAndSet(false, true)) {
            try { record.stop(); } catch (Exception ignored) {}
        }
    }

    // Called from the capture thread after pipeline.run finishes.
    @Override public void close() {
        cancelling = true;
        stopOnce();
        if (silenceCallback != null) {
            try { record.unregisterAudioRecordingCallback(silenceCallback); } catch (Exception ignored) {}
            silenceCallback = null;
        }
        if (released.compareAndSet(false, true)) {
            try { record.release(); } catch (Exception ignored) {}
        }
    }
}
