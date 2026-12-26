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
        private final Context app;
        private final Handler main;
        private final String language;
        private final WakeSpeech.Listener listener;
        private final ParcelFileDescriptor[] pipe;
        private final LinkedBlockingQueue<Object> queue = new LinkedBlockingQueue<>();
        private final Object lock = new Object();
        private SpeechRecognizer recognizer;
        private boolean finished, cancelled, cleaned;

        Session(Context app, Handler main, String language, WakeSpeech.Listener listener) throws IOException {
            this.app = app; this.main = main; this.language = language; this.listener = listener;
            pipe = ParcelFileDescriptor.createPipe();
            final FileOutputStream out = new ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]);
            Thread writer = new Thread(() -> writeLoop(out), "wake-handover-audio");
            writer.setDaemon(true);
            writer.start();
            main.post(this::startOnMain);
        }

        private void writeLoop(OutputStream out) {
            try {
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
                    try { out.write(bytes); } catch (IOException e) { break; }
                }
            } finally {
                try { out.flush(); } catch (IOException ignored) {}
                try { out.close(); } catch (IOException ignored) {}
            }
        }

        @Override public void feed(short[] pcm, int offset, int count) {
            if (count <= 0 || pcm == null) return;
            synchronized (lock) {
                if (finished || cancelled) return;
            }
            short[] copy = new short[count];
            System.arraycopy(pcm, offset, copy, 0, count);
            queue.offer(copy);
        }

        @Override public void finish() {
            synchronized (lock) {
                if (finished || cancelled) return;
                finished = true;
            }
            queue.offer(END);
        }

        @Override public void cancel() {
            synchronized (lock) {
                if (cleaned) return;
                cancelled = true;
                finished = true;
            }
            queue.offer(END);
            main.post(this::cleanup);
        }

        private void startOnMain() {
            synchronized (lock) { if (cancelled || cleaned) return; }
            SpeechRecognizer created;
            try {
                created = SpeechRecognizer.createOnDeviceSpeechRecognizer(app);
            } catch (RuntimeException e) {
                error(9, "On-device speech recognition is not available.");
                return;
            }
            synchronized (lock) { recognizer = created; }
            created.setRecognitionListener(new RecognitionListener() {
                public void onReadyForSpeech(Bundle params) {}
                public void onBeginningOfSpeech() {}
                public void onRmsChanged(float rmsdB) {}
                public void onBufferReceived(byte[] buffer) {}
                public void onEndOfSpeech() {
                    WakeSpeech.Listener l = listener;
                    if (l != null) l.onEndOfSpeech();
                }
                public void onEvent(int eventType, Bundle params) {}
                public void onPartialResults(Bundle partialResults) {
                    String text = first(partialResults);
                    if (!text.isEmpty() && listener != null) listener.onPartial(text);
                }
                public void onResults(Bundle results) {
                    String text = first(results);
                    cleanup();
                    if (listener != null) listener.onResult(text);
                }
                public void onError(int error) {
                    error(error, errorText(error));
                }
            });
            Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, language);
            intent.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
            intent.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3);
            intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, pipe[0]);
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
            if (listener != null) listener.onError(code, message);
        }

        private void cleanup() {
            SpeechRecognizer r;
            synchronized (lock) {
                if (cleaned) return;
                cleaned = true;
                finished = true;
                r = recognizer;
                recognizer = null;
            }
            queue.offer(END);
            if (r != null) {
                try { r.cancel(); } catch (RuntimeException ignored) {}
                try { r.destroy(); } catch (RuntimeException ignored) {}
            }
            try { pipe[0].close(); } catch (IOException ignored) {}
            try { pipe[1].close(); } catch (IOException ignored) {}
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
