package nl.fiechtor.agent;

import android.content.Context;
import com.k2fsa.sherpa.onnx.OnlineRecognizer;
import com.k2fsa.sherpa.onnx.OnlineStream;
import java.io.File;

// Feeds buffered and live PCM straight into a sherpa-onnx streaming recognizer, without
// Android's injected audio source. Used for wake hand-over and the locked phone path.
final class SherpaHandoverSpeech implements WakeSpeech.Factory {
    private final Context app;

    SherpaHandoverSpeech(Context context) { app = context.getApplicationContext(); }

    @Override public boolean available() {
        return SherpaSpeech.supported() && SherpaModelManager.installed(app);
    }

    @Override public String unavailableReason() {
        if (!SherpaSpeech.supported()) return "sherpa-onnx speech recognition needs an arm64 device";
        if (!SherpaModelManager.installed(app)) return "English speech model is not downloaded";
        return "";
    }

    @Override public WakeSpeech.Session start(String language, WakeSpeech.Listener listener) {
        if (!available() || !SherpaModel.supportsLanguage(language)) return null;
        File dir = SherpaModelManager.dir(app);
        try {
            return new Session(dir, listener);
        } catch (Throwable e) {
            return null;
        }
    }

    private static final class Session implements WakeSpeech.Session {
        private final WakeSpeech.Listener listener;
        private final OnlineRecognizer recognizer;
        private final OnlineStream stream;
        private boolean finished, cancelled, resultSent, released;
        private String lastPartial = "";

        Session(File dir, WakeSpeech.Listener listener) {
            this.listener = listener;
            this.recognizer = SherpaSpeech.create(dir);
            this.stream = recognizer.createStream("");
        }

        @Override public synchronized void feed(short[] pcm, int offset, int count) {
            if (finished || cancelled || resultSent || pcm == null || count <= 0) return;
            String text = SherpaSpeech.feed(recognizer, stream, pcm, offset, count);
            if (!text.isEmpty() && !text.equals(lastPartial)) {
                lastPartial = text;
                if (listener != null) listener.onPartial(text);
            }
            if (recognizer.isEndpoint(stream)) {
                if (!text.isEmpty()) {
                    resultSent = true;
                    if (listener != null) listener.onResult(text);
                } else if (listener != null) {
                    listener.onEndOfSpeech();
                }
            }
        }

        @Override public synchronized void finish() {
            if (finished || cancelled) return;
            finished = true;
            String text = SherpaSpeech.finish(recognizer, stream);
            if (!resultSent && listener != null) {
                resultSent = true;
                listener.onResult(text == null ? "" : text);
            }
            close();
        }

        @Override public synchronized void cancel() {
            if (cancelled) return;
            cancelled = true;
            finished = true;
            close();
        }

        private void close() {
            if (released) return;
            released = true;
            try { stream.release(); } catch (Throwable ignored) {}
            try { recognizer.release(); } catch (Throwable ignored) {}
        }
    }
}
