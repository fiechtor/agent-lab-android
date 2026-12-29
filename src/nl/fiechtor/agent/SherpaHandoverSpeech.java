package nl.fiechtor.agent;

import android.content.Context;
import com.k2fsa.sherpa.onnx.OnlineRecognizer;
import com.k2fsa.sherpa.onnx.OnlineStream;
import java.io.File;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;

// Feeds buffered and live PCM straight into a sherpa-onnx streaming recognizer, without
// Android's injected audio source. The model loads when the factory is made (before the wake
// word, or off the locked UI thread) and a session queues audio to its own decode thread, so
// the capture thread never blocks on model loading or decoding.
final class SherpaHandoverSpeech implements WakeSpeech.Factory {
    private final Context app;
    private final Object lock = new Object();
    private OnlineRecognizer preloaded;
    private Throwable loadError;
    private boolean loadDone, claimed, abandoned;
    private long loadMs = -1;
    private boolean closed;
    private final Thread loader;

    SherpaHandoverSpeech(Context context) {
        app = context.getApplicationContext();
        if (available()) {
            loader = new Thread(this::load, "sherpa-handover-load");
            loader.setDaemon(true);
            loader.start();
        } else loader = null;
    }

    private void load() {
        synchronized (lock) {
            if (closed) { loadDone = true; lock.notifyAll(); return; }
        }
        long started = System.nanoTime();
        OnlineRecognizer result = null;
        Throwable failure = null;
        try {
            result = SherpaSpeech.create(SherpaModelManager.dir(app));
        } catch (Throwable e) {
            failure = e;
        }
        long ms = (System.nanoTime() - started) / 1000000L;
        OnlineRecognizer discard = null;
        synchronized (lock) {
            loadMs = ms;
            loadError = failure;
            if (failure == null && !claimed && !abandoned && !closed) preloaded = result;
            else discard = result;
            loadDone = true;
            lock.notifyAll();
        }
        if (discard != null) try { discard.release(); } catch (Throwable ignored) {}
    }

    @Override public boolean available() {
        if (!SherpaSpeech.supported() || !SherpaModelManager.installed(app)) return false;
        synchronized (lock) {
            return !closed && !(loadDone && loadError != null);
        }
    }

    @Override public String unavailableReason() {
        if (!SherpaSpeech.supported()) return "sherpa-onnx speech recognition needs an arm64 device";
        if (!SherpaModelManager.installed(app)) return "English speech model is not downloaded";
        synchronized (lock) {
            if (closed) return "sherpa-onnx speech recognition is closed";
            if (loadDone && loadError != null) return "sherpa-onnx speech recognition could not start";
        }
        return "";
    }

    @Override public void close() {
        OnlineRecognizer discard = null;
        synchronized (lock) {
            if (closed) return;
            closed = true;
            abandoned = true;
            discard = preloaded;
            preloaded = null;
            lock.notifyAll();
        }
        if (discard != null) try { discard.release(); } catch (Throwable ignored) {}
    }

    long loadMs() {
        synchronized (lock) { return loadMs; }
    }

    @Override public WakeSpeech.Session start(String language, WakeSpeech.Listener listener) {
        synchronized (lock) {
            if (closed || loadError != null) return null;
        }
        if (!available() || !SherpaModel.supportsLanguage(language)) return null;
        return new Session(listener);
    }

    private OnlineRecognizer claim() throws InterruptedException {
        OnlineRecognizer local = null;
        boolean create = false;
        synchronized (lock) {
            while (!loadDone && !closed) lock.wait();
            if (closed || loadError != null) return null;
            if (!claimed && preloaded != null) {
                local = preloaded;
                preloaded = null;
                claimed = true;
            } else {
                create = true;
            }
        }
        if (create) {
            try { local = SherpaSpeech.create(SherpaModelManager.dir(app)); }
            catch (Throwable e) { return null; }
        }
        return local;
    }

    private void abandonUnclaimed() {
        OnlineRecognizer discard = null;
        synchronized (lock) {
            if (claimed) return;
            abandoned = true;
            discard = preloaded;
            preloaded = null;
        }
        if (discard != null) try { discard.release(); } catch (Throwable ignored) {}
    }

    private static String combine(String done, String tail) {
        String a = done == null ? "" : done.trim();
        String b = tail == null ? "" : tail.trim();
        if (a.isEmpty()) return b;
        if (b.isEmpty()) return a;
        return a + " " + b;
    }

    private final class Session implements WakeSpeech.Session {
        private final WakeSpeech.Listener listener;
        private final BlockingQueue<Object> queue = new LinkedBlockingQueue<>();
        private final Object stateLock = new Object();
        private final Object finishMarker = new Object();
        private final Thread worker;
        private volatile boolean cancelled;
        private boolean finished;

        Session(WakeSpeech.Listener listener) {
            this.listener = listener;
            worker = new Thread(this::run, "sherpa-handover-decode");
            worker.setDaemon(true);
            worker.start();
        }

        @Override public void feed(short[] pcm, int offset, int count) {
            if (cancelled || pcm == null || count <= 0) return;
            short[] copy = new short[count];
            System.arraycopy(pcm, offset, copy, 0, count);
            synchronized (stateLock) {
                if (cancelled || finished) return;
                queue.offer(copy);
            }
        }

        @Override public void finish() {
            synchronized (stateLock) {
                if (cancelled || finished) return;
                finished = true;
                queue.offer(finishMarker);
            }
        }

        @Override public void cancel() {
            cancelled = true;
            synchronized (stateLock) { queue.clear(); }
            worker.interrupt();
        }

        private void run() {
            OnlineRecognizer recognizer = null;
            OnlineStream stream = null;
            StringBuilder done = new StringBuilder();
            String lastPartial = "";
            try {
                recognizer = claim();
                if (recognizer == null) {
                    if (!cancelled && listener != null) listener.onError(9, "sherpa-onnx speech recognition could not start.");
                    return;
                }
                if (cancelled) return;
                try {
                    stream = recognizer.createStream("");
                } catch (Throwable e) {
                    if (!cancelled && listener != null) listener.onError(9, "sherpa-onnx speech recognition could not start.");
                    return;
                }
                while (!cancelled) {
                    Object item;
                    try { item = queue.take(); }
                    catch (InterruptedException e) { break; }
                    if (item == finishMarker) {
                        if (cancelled) break;
                        String tail = SherpaSpeech.finish(recognizer, stream);
                        String all = combine(done.toString(), tail);
                        if (!cancelled && listener != null) listener.onResult(all);
                        return;
                    }
                    short[] pcm = (short[]) item;
                    if (cancelled) break;
                    String text = SherpaSpeech.feed(recognizer, stream, pcm, 0, pcm.length);
                    String shown = combine(done.toString(), text);
                    if (!shown.isEmpty() && !shown.equals(lastPartial)) {
                        lastPartial = shown;
                        if (listener != null) listener.onPartial(shown);
                    }
                    if (recognizer.isEndpoint(stream)) {
                        if (!text.isEmpty()) {
                            if (done.length() > 0) done.append(' ');
                            done.append(text.trim());
                        }
                        recognizer.reset(stream);
                        lastPartial = done.toString().trim();
                    }
                }
            } catch (Throwable e) {
                if (!cancelled && listener != null) listener.onError(9, "sherpa-onnx speech recognition failed.");
            } finally {
                if (stream != null) try { stream.release(); } catch (Throwable ignored) {}
                if (recognizer != null) try { recognizer.release(); } catch (Throwable ignored) {}
                abandonUnclaimed();
            }
        }
    }
}
