package nl.fiechtor.agent;

import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.*;

// Android's on-device SpeechRecognizer behind VoiceIO.Input. Only the on-device recognizer
// is used, so spoken audio stays on the phone.
final class AndroidRecognizer implements VoiceIO.Input {
    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private SpeechRecognizer recognizer;
    private Listener listener;
    private int generation;
    private boolean markedRecording;

    AndroidRecognizer(Context context) { app = context.getApplicationContext(); }

    @Override public boolean available() {
        if (Build.VERSION.SDK_INT < 31) return false;
        try { return SpeechRecognizer.isOnDeviceRecognitionAvailable(app); }
        catch (RuntimeException e) { return false; }
    }

    private static Intent recognitionIntent(String language) {
        Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, language);
        intent.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        intent.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3);
        return intent;
    }

    @Override public void start(final String language, final Listener callback) {
        main.post(() -> startOnMain(language, callback));
    }

    private void startOnMain(String language, final Listener callback) {
        if (!available()) {
            if (callback != null) callback.onError(9, "On-device speech recognition needs Android 12 or later and an installed recognizer.");
            return;
        }
        cleanupRecognizer();
        final int gen = ++generation;
        listener = callback;
        try {
            recognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(app);
        } catch (RuntimeException e) {
            recognizer = null;
            if (callback != null) callback.onError(9, "On-device speech recognition is not available.");
            return;
        }
        recognizer.setRecognitionListener(new RecognitionListener() {
            public void onReadyForSpeech(Bundle params) { if (gen == generation && listener != null) listener.onReady(); }
            public void onBeginningOfSpeech() {}
            public void onRmsChanged(float rmsdB) {
                if (gen == generation && listener != null) listener.onLevel(rmsdB);
            }
            public void onBufferReceived(byte[] buffer) {}
            public void onEndOfSpeech() {}
            public void onEvent(int eventType, Bundle params) {}
            public void onPartialResults(Bundle partialResults) {
                if (gen != generation || listener == null) return;
                String text = first(partialResults);
                if (!text.isEmpty()) listener.onPartial(text);
            }
            public void onResults(Bundle results) {
                if (gen != generation) return;
                String text = first(results);
                Listener l = listener;
                cleanupRecognizer();
                if (l != null) l.onResult(text);
            }
            public void onError(int error) {
                if (gen != generation) return;
                Listener l = listener;
                cleanupRecognizer();
                if (l != null) l.onError(error, errorText(error));
            }
        });
        try {
            recognizer.startListening(recognitionIntent(language));
            markRecording(true);
        } catch (RuntimeException e) {
            cleanupRecognizer();
            if (callback != null) callback.onError(9, "Speech recognition could not start.");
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
            case SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED: return "That language is not supported by the recognizer.";
            case SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE: return "The recognition language is not available.";
            default: return "Speech recognition error " + error + ".";
        }
    }

    @Override public void stop() {
        main.post(() -> {
            generation++;
            cleanupRecognizer();
        });
    }

    @Override public void destroy() {
        main.post(() -> {
            generation++;
            cleanupRecognizer();
        });
    }

    // Whether AppAudio counts this recognizer's own recording.
    boolean recording() { return markedRecording; }

    private void markRecording(boolean on) {
        if (markedRecording == on) return;
        markedRecording = on;
        AppAudio.recording(on);
    }

    private void cleanupRecognizer() {
        markRecording(false);
        listener = null;
        if (recognizer != null) {
            try { recognizer.cancel(); } catch (RuntimeException ignored) {}
            try { recognizer.destroy(); } catch (RuntimeException ignored) {}
            recognizer = null;
        }
    }

    @Override public void checkModel(final String language, final ModelCallback callback) {
        main.post(() -> checkModelOnMain(language, callback));
    }

    private void checkModelOnMain(String language, ModelCallback callback) {
        if (callback == null) return;
        if (Build.VERSION.SDK_INT < 33) {
            if (available()) callback.status(MODEL_READY, "On-device recognition is available; this Android version cannot check the downloaded model.");
            else callback.status(MODEL_UNSUPPORTED, "On-device speech recognition needs Android 12 or later.");
            return;
        }
        if (!available()) {
            callback.status(MODEL_UNSUPPORTED, "No on-device speech recognizer is available.");
            return;
        }
        final SpeechRecognizer probe;
        try { probe = SpeechRecognizer.createOnDeviceSpeechRecognizer(app); }
        catch (RuntimeException e) { callback.status(MODEL_ERROR, "Could not check the recognition model."); return; }
        final boolean[] done = {false};
        try {
            probe.checkRecognitionSupport(recognitionIntent(language), app.getMainExecutor(), new RecognitionSupportCallback() {
                public void onSupportResult(RecognitionSupport support) {
                    if (done[0]) return;
                    done[0] = true;
                    try { probe.destroy(); } catch (RuntimeException ignored) {}
                    java.util.List<String> installed = support.getInstalledOnDeviceLanguages();
                    java.util.List<String> pending = support.getPendingOnDeviceLanguages();
                    java.util.List<String> supported = support.getSupportedOnDeviceLanguages();
                    if (installed != null && installed.contains(language))
                        callback.status(MODEL_READY, language + " is installed on this phone.");
                    else if (pending != null && pending.contains(language))
                        callback.status(MODEL_DOWNLOADING, language + " is downloading.");
                    else if (supported != null && supported.contains(language))
                        callback.status(MODEL_NEEDS_DOWNLOAD, language + " needs a download for on-device recognition.");
                    else callback.status(MODEL_UNSUPPORTED, language + " is not supported by on-device recognition.");
                }
                public void onError(int error) {
                    if (done[0]) return;
                    done[0] = true;
                    try { probe.destroy(); } catch (RuntimeException ignored) {}
                    callback.status(MODEL_ERROR, "Could not check the recognition model (" + error + ").");
                }
            });
        } catch (RuntimeException e) {
            try { probe.destroy(); } catch (RuntimeException ignored) {}
            callback.status(MODEL_ERROR, "Could not check the recognition model.");
        }
    }

    @Override public void requestModel(final String language, final ModelCallback callback) {
        main.post(() -> requestModelOnMain(language, callback));
    }

    private void requestModelOnMain(String language, final ModelCallback callback) {
        if (callback == null) return;
        if (Build.VERSION.SDK_INT < 33) {
            callback.status(available() ? MODEL_READY : MODEL_UNSUPPORTED,
                available() ? "This Android version has no model download request." : "On-device speech recognition needs Android 12 or later.");
            return;
        }
        if (!available()) {
            callback.status(MODEL_UNSUPPORTED, "No on-device speech recognizer is available.");
            return;
        }
        if (Build.VERSION.SDK_INT == 33) {
            SpeechRecognizer probe;
            try { probe = SpeechRecognizer.createOnDeviceSpeechRecognizer(app); }
            catch (RuntimeException e) { callback.status(MODEL_ERROR, "Could not request the recognition model."); return; }
            try {
                probe.triggerModelDownload(recognitionIntent(language));
            } catch (RuntimeException e) {
                try { probe.destroy(); } catch (RuntimeException ignored) {}
                callback.status(MODEL_ERROR, "Could not request the recognition model.");
                return;
            }
            try { probe.destroy(); } catch (RuntimeException ignored) {}
            callback.status(MODEL_DOWNLOADING, "Download of " + language + " was requested.");
            return;
        }
        final SpeechRecognizer probe;
        try { probe = SpeechRecognizer.createOnDeviceSpeechRecognizer(app); }
        catch (RuntimeException e) { callback.status(MODEL_ERROR, "Could not request the recognition model."); return; }
        final boolean[] done = {false};
        final Runnable destroy = () -> { if (!done[0]) { done[0] = true; try { probe.destroy(); } catch (RuntimeException ignored) {} } };
        try {
            probe.triggerModelDownload(recognitionIntent(language), app.getMainExecutor(), new ModelDownloadListener() {
                public void onProgress(int percent) {
                    callback.status(MODEL_DOWNLOADING, "Downloading " + language + "… " + percent + "%");
                }
                public void onSuccess() { destroy.run(); callback.status(MODEL_READY, language + " is installed on this phone."); }
                public void onScheduled() { destroy.run(); callback.status(MODEL_DOWNLOADING, "Download of " + language + " was scheduled."); }
                public void onError(int error) { destroy.run(); callback.status(MODEL_ERROR, "Recognition model download failed (" + error + ")."); }
            });
        } catch (RuntimeException e) {
            destroy.run();
            callback.status(MODEL_ERROR, "Could not request the recognition model.");
        }
    }
}
