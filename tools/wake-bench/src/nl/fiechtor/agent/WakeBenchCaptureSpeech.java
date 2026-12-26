package nl.fiechtor.agent;

import android.os.Handler;
import android.os.Looper;
import java.util.ArrayList;
import java.util.List;

// Probe-only speech factory used when the emulator has no on-device recognizer. It captures
// every PCM sample the pipeline feeds and returns a configured transcript after finish().
final class WakeBenchCaptureSpeech implements WakeSpeech.Factory {
    private final String transcript;
    private final Handler main = new Handler(Looper.getMainLooper());
    volatile SessionImpl last;

    WakeBenchCaptureSpeech(String transcript) { this.transcript = transcript == null ? "" : transcript; }

    @Override public boolean available() { return true; }
    @Override public String unavailableReason() { return ""; }

    @Override public WakeSpeech.Session start(String language, WakeSpeech.Listener listener) {
        SessionImpl session = new SessionImpl(transcript, listener, main);
        last = session;
        return session;
    }

    static final class SessionImpl implements WakeSpeech.Session {
        private final String transcript;
        private final WakeSpeech.Listener listener;
        private final Handler main;
        private final List<short[]> chunks = new ArrayList<>();
        private int total;
        private boolean finished, cancelled, sent;

        SessionImpl(String transcript, WakeSpeech.Listener listener, Handler main) {
            this.transcript = transcript; this.listener = listener; this.main = main;
        }

        @Override public synchronized void feed(short[] pcm, int offset, int count) {
            if (finished || cancelled || pcm == null || count <= 0) return;
            short[] copy = new short[count];
            System.arraycopy(pcm, offset, copy, 0, count);
            chunks.add(copy);
            total += count;
        }

        @Override public void finish() {
            synchronized (this) {
                if (finished || cancelled) return;
                finished = true;
            }
            main.postDelayed(() -> {
                synchronized (SessionImpl.this) {
                    if (sent || cancelled) return;
                    sent = true;
                }
                if (listener != null) listener.onResult(transcript);
            }, 25);
        }

        @Override public void cancel() { cancelled = true; }

        synchronized short[] pcm() {
            short[] out = new short[total];
            int at = 0;
            for (short[] chunk : chunks) {
                System.arraycopy(chunk, 0, out, at, chunk.length);
                at += chunk.length;
            }
            return out;
        }

        synchronized int samples() { return total; }
    }
}
