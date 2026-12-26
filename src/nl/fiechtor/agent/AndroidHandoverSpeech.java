package nl.fiechtor.agent;

import android.content.Context;
import android.content.Intent;
import android.media.AudioFormat;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.speech.*;
import java.io.*;
import java.util.concurrent.LinkedBlockingQueue;

// Feeds buffered wake audio and live audio into Android's on-device recognizer through
// RecognizerIntent.EXTRA_AUDIO_SOURCE (API 33+). The wake AudioRecord stays open; this
// session only writes a pipe and never opens the microphone.
final class AndroidHandoverSpeech implements WakeSpeech.Factory {
    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());

    AndroidHandoverSpeech(Context context) { app = context.getApplicationContext(); }

    @Override public boolean available() {
        if (Build.VERSION.SDK_INT < 33) return false;
        try { return SpeechRecognizer.isOnDeviceRecognitionAvailable(app); }
        catch (RuntimeException e) { return false; }
    }

    @Override public String unavailableReason() {
        if (Build.VERSION.SDK_INT < 33) return "audio injection needs Android 13";
        try {
            if (!SpeechRecognizer.isOnDeviceRecognitionAvailable(app)) return "on-device recognizer unavailable";
        } catch (RuntimeException e) {
            return "on-device recognizer unavailable";
        }
        return "audio injection unavailable";
    }

    @Override public WakeSpeech.Session start(String language, WakeSpeech.Listener listener) {
        try {
            return new Session(app, main, language, listener);
        } catch (IOException e) {
            if (listener != null) listener.onError(9, "Could not open handover audio: " + e.getMessage());
            return null;
        }
    }

    private static final class Session implements WakeSpeech.Session {
        private static final Object END = new Object();
        private static final int QUEUE_CAPACITY = 64;
        private final Context app;
        private final Handler main;
        private final String language;
        private final WakeSpeech.Listener listener;
        private final LinkedBlockingQueue<Object> queue = new LinkedBlockingQueue<>(QUEUE_CAPACITY);
        private final Object lock = new Object();
        private ParcelFileDescriptor readFd;
        private final Thread writer;
        private SpeechRecognizer recognizer;
        private boolean finished, cancelled, cleaned, toldError, toldResult;

        Session(Context app, Handler main, String language, WakeSpeech.Listener listener) throws IOException {
            this.app = app; this.main = main; this.language = language; this.listener = listener;
            ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
            readFd = pipe[0];
            final ParcelFileDescriptor writeFd = pipe[1];
            writer = new Thread(() -> writeLoop(writeFd), "wake-handover-audio");
            writer.setDaemon(true);
            try {
                writer.start();
            } catch (RuntimeException e) {
                try { pipe[0].close(); } catch (IOException ignored) {}
                try { pipe[1].close(); } catch (IOException ignored) {}
                throw new IOException("Could not start audio writer", e);
            }
            main.post(this::startOnMain);
        }

        // The writer thread alone owns and closes the write end.
        private void writeLoop(ParcelFileDescriptor writeFd) {
            try (OutputStream out = new ParcelFileDescriptor.AutoCloseOutputStream(writeFd)) {
                while (true) {
                    Object item;
                    try { item = queue.take(); }
                    catch (InterruptedException e) { break; }
                    if (item == END) break;
                    short[] chunk = (short[]) item;
                    byte[] bytes = new byte[chunk.length * 2];
                    for (int i = 0; i < chunk.length; i++) {
                        short s = chunk[i];
                        bytes[i * 2] = (byte) (s & 0xff);
                        bytes[i * 2 + 1] = (byte) ((s >> 8) & 0xff);
                    }
                    out.write(bytes);
                }
            } catch (IOException | RuntimeException ignored) {}
        }

        @Override public void feed(short[] pcm, int offset, int count) {
            if (count <= 0 || pcm == null) return;
            synchronized (lock) {
                if (finished || cancelled || cleaned) return;
            }
            short[] copy = new short[count];
            System.arraycopy(pcm, offset, copy, 0, count);
            if (!queue.offer(copy)) abort("Speech recognition audio backed up.");
        }

        private void abort(String message) {
            synchronized (lock) {
                if (cleaned || cancelled) return;
                cancelled = true; finished = true;
            }
            queue.clear();
            queue.offer(END);
            writer.interrupt();
            main.post(() -> {
                cleanup();
                notifyError(9, message);
            });
        }

        @Override public void finish() {
            synchronized (lock) {
                if (finished || cancelled || cleaned) return;
                finished = true;
            }
            if (!queue.offer(END)) abort("Speech recognition audio backed up.");
        }

        @Override public void cancel() {
            synchronized (lock) {
                if (cleaned || cancelled) return;
                cancelled = true; finished = true;
            }
            queue.clear();
            queue.offer(END);
            writer.interrupt();
            main.post(this::cleanup);
        }

        private void startOnMain() {
            ParcelFileDescriptor input;
            synchronized (lock) {
                if (cancelled || cleaned) return;
                input = readFd;
            }
            SpeechRecognizer created;
            try {
                created = SpeechRecognizer.createOnDeviceSpeechRecognizer(app);
            } catch (RuntimeException e) {
                error(9, "On-device speech recognition is not available.");
                return;
            }
            synchronized (lock) {
                if (cancelled || cleaned) {
                    try { created.destroy(); } catch (RuntimeException ignored) {}
                    return;
                }
                recognizer = created;
            }
            created.setRecognitionListener(new RecognitionListener() {
                public void onReadyForSpeech(Bundle params) {}
                public void onBeginningOfSpeech() {}
                public void onRmsChanged(float rmsdB) {}
                public void onBufferReceived(byte[] buffer) {}
                public void onEndOfSpeech() {
                    if (listener != null) listener.onEndOfSpeech();
                }
                public void onEvent(int eventType, Bundle params) {}
                public void onPartialResults(Bundle partialResults) {
                    String text = first(partialResults);
                    if (!text.isEmpty() && listener != null) listener.onPartial(text);
                }
                public void onResults(Bundle results) {
                    String text = first(results);
                    cleanup();
                    notifyResult(text);
                }
                public void onError(int error) {
                    Session.this.error(error, errorText(error));
                }
            });
            Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, language);
            intent.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
            intent.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3);
            intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, input);
            intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1);
            intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT);
            intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, AudioFeatures.SAMPLE_RATE);
            try {
                created.startListening(intent);
            } catch (RuntimeException e) {
                error(9, "Speech recognition could not start.");
            }
        }

        private void error(int code, String message) {
            cleanup();
            notifyError(code, message);
        }

        private void notifyResult(String text) {
            boolean send;
            synchronized (lock) {
                send = !toldResult && !toldError;
                if (send) toldResult = true;
            }
            if (send && listener != null) listener.onResult(text);
        }

        private void notifyError(int code, String message) {
            boolean send;
            synchronized (lock) {
                send = !toldError && !toldResult;
                if (send) toldError = true;
            }
            if (send && listener != null) listener.onError(code, message);
        }

        private void cleanup() {
            SpeechRecognizer r;
            ParcelFileDescriptor read;
            Thread w = writer;
            synchronized (lock) {
                if (cleaned) return;
                cleaned = true;
                cancelled = true;
                finished = true;
                r = recognizer;
                recognizer = null;
                read = readFd;
                readFd = null;
            }
            queue.clear();
            queue.offer(END);
            if (w != null) w.interrupt();
            if (read != null) {
                try { read.close(); } catch (IOException ignored) {}
            }
            if (r != null) {
                try { r.cancel(); } catch (RuntimeException ignored) {}
                try { r.destroy(); } catch (RuntimeException ignored) {}
            }
        }

        private static String first(Bundle bundle) {
            if (bundle == null) return "";
            java.util.ArrayList<String> list = bundle.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
            return list == null || list.isEmpty() || list.get(0) == null ? "" : list.get(0).trim();
        }

        private static String errorText(int error) {
            switch (error) {
                case SpeechRecognizer.ERROR_AUDIO: return "Audio recording error.";
                case SpeechRecognizer.ERROR_CLIENT: return "Speech recognition stopped.";
                case SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS: return "Microphone permission is needed.";
                case SpeechRecognizer.ERROR_NETWORK: return "Network error in speech recognition.";
                case SpeechRecognizer.ERROR_NETWORK_TIMEOUT: return "Speech recognition timed out.";
                case SpeechRecognizer.ERROR_NO_MATCH: return "Didn't catch that.";
                case SpeechRecognizer.ERROR_RECOGNIZER_BUSY: return "Speech recognition is busy.";
                case SpeechRecognizer.ERROR_SERVER: return "Speech recognition error.";
                case SpeechRecognizer.ERROR_SPEECH_TIMEOUT: return "No speech heard.";
                default: return "Speech recognition error " + error + ".";
            }
        }
    }
}
