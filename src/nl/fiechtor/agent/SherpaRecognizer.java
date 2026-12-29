package nl.fiechtor.agent;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import com.k2fsa.sherpa.onnx.*;
import java.io.File;
import java.io.IOException;

// sherpa-onnx streaming speech recognition behind VoiceIO.Input. The model is loaded from
// app-private storage and the audio never leaves the phone.
final class SherpaRecognizer implements VoiceIO.Input {
    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Object lock = new Object();
    private Session session;
    private int generation, markedSessions;

    SherpaRecognizer(Context context) { app = context.getApplicationContext(); }

    @Override public boolean available() { return SherpaSpeech.supported(); }

    @Override public void checkModel(String language, ModelCallback callback) {
        if (callback == null) return;
        if (!available()) {
            callback.status(MODEL_UNSUPPORTED, "sherpa-onnx speech recognition needs an arm64 device.");
            return;
        }
        SherpaModelManager.status(app, language, callback);
    }

    @Override public void requestModel(String language, ModelCallback callback) {
        if (callback == null) return;
        if (!available()) {
            callback.status(MODEL_UNSUPPORTED, "sherpa-onnx speech recognition needs an arm64 device.");
            return;
        }
        SherpaModelManager.request(app, language, callback);
    }

    @Override public void start(final String language, final Listener listener) {
        final Session next;
        final int gen;
        synchronized (lock) {
            if (session != null) session.cancel();
            generation++;
            gen = generation;
            next = new Session(gen, language, listener);
            session = next;
        }
        if (listener == null) return;
        if (!available()) {
            fail(gen, 9, "sherpa-onnx speech recognition needs an arm64 device.");
            return;
        }
        if (!SherpaModel.supportsLanguage(language)) {
            fail(gen, 9, SherpaModel.unsupportedMessage(language));
            return;
        }
        if (!SherpaModelManager.installed(app)) {
            fail(gen, 9, SherpaModel.missingNotice());
            return;
        }
        Thread thread = new Thread(next, "agentlab-sherpa-asr");
        next.thread = thread;
        thread.start();
    }

    private void fail(final int gen, final int code, final String message) {
        final Listener listener;
        synchronized (lock) {
            if (gen != generation || session == null) return;
            listener = session.listener;
            session = null;
        }
        if (listener != null) main.post(() -> {
            if (isCurrent(gen)) listener.onError(code, message);
        });
    }

    private boolean isCurrent(int gen) {
        synchronized (lock) { return gen == generation; }
    }

    @Override public void stop() {
        synchronized (lock) {
            generation++;
            if (session != null) session.cancel();
            session = null;
        }
    }

    @Override public void destroy() { stop(); }

    boolean recording() {
        synchronized (lock) { return markedSessions > 0; }
    }

    private void markRecording(boolean on) {
        synchronized (lock) {
            if (on) markedSessions++;
            else if (markedSessions > 0) markedSessions--;
        }
        AppAudio.recording(on);
    }

    private void cleaned(int gen, Session which) {
        synchronized (lock) {
            if (session == which) session = null;
        }
    }

    private final class Session implements Runnable {
        final int gen;
        final String language;
        final Listener listener;
        volatile boolean cancelled, marked;
        volatile MicAudioSource mic;
        volatile Thread thread;
        OnlineRecognizer recognizer;
        OnlineStream stream;

        Session(int gen, String language, Listener listener) {
            this.gen = gen;
            this.language = language;
            this.listener = listener;
        }

        void cancel() {
            cancelled = true;
            MicAudioSource m = mic;
            if (m != null) {
                try { m.cancel(); } catch (RuntimeException ignored) {}
            }
        }

        @Override public void run() {
            OnlineRecognizer rec = null;
            OnlineStream s = null;
            MicAudioSource m = null;
            try {
                File dir = SherpaModelManager.dir(app);
                try {
                    rec = SherpaSpeech.create(dir);
                } catch (Throwable e) {
                    error(9, "sherpa-onnx speech recognition could not start.");
                    return;
                }
                recognizer = rec;
                if (cancelled) return;
                try {
                    s = rec.createStream("");
                } catch (Throwable e) {
                    error(9, "sherpa-onnx speech recognition could not start.");
                    return;
                }
                stream = s;
                try {
                    m = new MicAudioSource();
                } catch (IOException e) {
                    error(9, e.getMessage() == null ? "Microphone could not start." : e.getMessage());
                    return;
                }
                mic = m;
                if (cancelled) return;
                marked = true;
                markRecording(true);
                post(() -> { if (isCurrent(gen)) listener.onReady(); });
                short[] chunk = new short[512];
                String lastPartial = "";
                long lastLevelAt = 0;
                while (!cancelled) {
                    int n;
                    try {
                        n = m.read(chunk, 0, chunk.length);
                    } catch (IOException e) {
                        if (cancelled) break;
                        error(9, e.getMessage() == null ? "Microphone read error." : e.getMessage());
                        return;
                    }
                    if (n < 0) break;
                    if (n == 0) continue;
                    double sum = 0;
                    for (int i = 0; i < n; i++) {
                        double value = chunk[i] / 32768.0;
                        sum += value * value;
                    }
                    long now = System.nanoTime() / 1000000L;
                    if (lastLevelAt == 0 || now - lastLevelAt >= 50) {
                        lastLevelAt = now;
                        final float level = AudioFeatures.recognitionLevel((float) Math.sqrt(sum / n));
                        post(() -> { if (isCurrent(gen)) listener.onLevel(level); });
                    }
                    String text;
                    boolean endpoint;
                    try {
                        text = SherpaSpeech.feed(rec, s, chunk, 0, n);
                        endpoint = rec.isEndpoint(s);
                    } catch (Throwable e) {
                        if (!cancelled) error(9, "sherpa-onnx speech recognition failed.");
                        return;
                    }
                    if (!text.isEmpty() && !text.equals(lastPartial)) {
                        lastPartial = text;
                        final String partial = text;
                        post(() -> { if (isCurrent(gen)) listener.onPartial(partial); });
                    }
                    if (endpoint) {
                        String result;
                        try {
                            result = SherpaSpeech.finish(rec, s);
                        } catch (Throwable e) {
                            if (!cancelled) error(9, "sherpa-onnx speech recognition failed.");
                            return;
                        }
                        final String finalResult = result;
                        if (finalResult.isEmpty()) error(6, "No speech heard.");
                        else post(() -> { if (isCurrent(gen)) listener.onResult(finalResult); });
                        return;
                    }
                }
                if (!cancelled) error(9, "Speech recognition stopped.");
            } catch (Throwable e) {
                if (!cancelled) error(9, "sherpa-onnx speech recognition failed.");
            } finally {
                close(m);
            }
        }

        private void error(final int code, final String message) {
            if (cancelled) return;
            post(() -> { if (isCurrent(gen)) listener.onError(code, message); });
        }

        private void post(Runnable action) {
            main.post(() -> { try { action.run(); } catch (RuntimeException ignored) {} });
        }

        private void close(MicAudioSource m) {
            if (m != null) {
                try { m.close(); } catch (RuntimeException ignored) {}
            }
            mic = null;
            if (marked) {
                marked = false;
                markRecording(false);
            }
            OnlineStream oldStream = stream;
            stream = null;
            if (oldStream != null) try { oldStream.release(); } catch (Throwable ignored) {}
            OnlineRecognizer oldRecognizer = recognizer;
            recognizer = null;
            if (oldRecognizer != null) try { oldRecognizer.release(); } catch (Throwable ignored) {}
            cleaned(gen, this);
        }
    }
}
