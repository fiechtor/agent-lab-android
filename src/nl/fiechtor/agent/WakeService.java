package nl.fiechtor.agent;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.media.AudioManager;
import android.media.AudioRecordingConfiguration;
import android.media.ToneGenerator;
import android.os.*;
import java.io.*;
import java.util.*;

// Foreground wake word service. The real model pipeline runs off the main thread; this
// service owns permissions' lifecycle, listening conditions, handoff/re-arm, own-voice
// pausing, notifications, and delivery through WakeSink.
public class WakeService extends Service {
    static final String ACTION_STOP = "nl.fiechtor.agent.action.WAKE_STOP";
    static volatile boolean running = false;
    static volatile String status = "";
    static volatile String contextState = "";

    private final Handler main = new Handler(Looper.getMainLooper());
    private final WakeServiceState state = new WakeServiceState();
    private WakeStore store;
    private WakeStore.Settings settings;
    private Store appStore;
    private WakeSink sink;
    private ContextMonitor monitor;
    private Capture capture;
    private boolean stopping, initialized, foregroundShown;
    private AudioManager audioManager;
    private AudioManager.AudioRecordingCallback recordingCallback;
    private boolean audioCallbackRegistered;
    private boolean micKnown, micBusy;
    private PowerManager.WakeLock captureLock, handoffLock, retryLock;
    private boolean retryScheduled;
    private String lastStatus = "", lastContextState = "";
    private AndroidRecognizer headless;
    private boolean headlessActive, stopAfterHeadless;

    private final Runnable handoffTick = () -> reconcile();
    private final Runnable retryTick = () -> {
        retryScheduled = false;
        releaseRetryLock();
        reconcile();
    };
    private final Runnable ownAudioChanged = () -> main.post(this::reconcile);

    private static final class Capture {
        final boolean resumed;
        volatile boolean cancelled, listening;
        volatile WakePipeline pipeline;
        Capture(boolean resumed) { this.resumed = resumed; }
        void cancel() {
            cancelled = true;
            WakePipeline p = pipeline;
            if (p != null) p.cancel();
        }
    }

    @Override public void onCreate() {
        super.onCreate();
        WakeNotifier.ensureChannels(this);
        audioManager = (AudioManager) getSystemService(AUDIO_SERVICE);
        recordingCallback = new AudioManager.AudioRecordingCallback() {
            @Override public void onRecordingConfigChanged(List<AudioRecordingConfiguration> configs) {
                if (!stopping) reconcile();
            }
        };
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            WakeStore s = loadStore(this);
            try {
                WakeStore.Settings next = s.settings();
                next.enabled = false;
                s.saveSettings(next);
            } catch (RuntimeException ignored) {}
            stopping = true;
            if (capture != null) capture.cancel();
            stopSelf();
            return START_NOT_STICKY;
        }
        if (running) return START_NOT_STICKY;
        store = loadStore(this);
        settings = store.settings();
        if (!settings.enabled) { stopSelf(); return START_NOT_STICKY; }
        try {
            appStore = Store.load(new AppStorage.Prefs(getSharedPreferences("agentlab", MODE_PRIVATE)),
                new AppStorage.Keys(), null);
        } catch (Exception e) {
            appStore = null;
        }
        Notification notification = WakeNotifier.ongoing(this, "Checking listening conditions…");
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                startForeground(WakeNotifier.ONGOING_ID, notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                        | (settings.wifi ? ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION : 0));
            } else if (Build.VERSION.SDK_INT >= 29) {
                startForeground(WakeNotifier.ONGOING_ID, notification,
                    settings.wifi ? ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION : 0);
            } else startForeground(WakeNotifier.ONGOING_ID, notification);
            foregroundShown = true;
        } catch (RuntimeException e) {
            store.addDiagnostic("error", "Unable to start foreground service: " + message(e), null, null, null);
            setStatus("Error · unable to start foreground service");
            stopSelf();
            return START_NOT_STICKY;
        }
        running = true;
        stopping = false;
        sink = new AndroidWakeSink(this, store);
        store.addDiagnostic("session", settings.testMode ? "Test session armed" : "Session armed", null, null, null);
        try {
            monitor = new ContextMonitor(this, settings, this::reconcile);
            monitor.start();
            AppAudio.addListener(ownAudioChanged);
            if (audioManager != null) {
                try {
                    audioManager.registerAudioRecordingCallback(recordingCallback, main);
                    audioCallbackRegistered = true;
                } catch (RuntimeException ignored) {}
            }
            initialized = true;
            contextState = monitor.state();
            lastContextState = contextState;
            WakeServiceState.Step step = state.start(settings, monitor.matches(), AppAudio.busy(),
                readMicKnown(), readMicBusy(), SystemClock.elapsedRealtime());
            apply(step, monitor.matches(), AppAudio.busy());
        } catch (RuntimeException e) {
            store.addDiagnostic("error", "Wake service failed to start: " + message(e), null, null, null);
            setStatus("Error · unable to start wake service");
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    private static String message(Throwable e) {
        return e == null || e.getMessage() == null ? (e == null ? "" : e.getClass().getSimpleName()) : e.getMessage();
    }

    static WakeStore loadStore(Context context) {
        return new WakeStore(new AppStorage.Prefs(context.getSharedPreferences("agentlab", Context.MODE_PRIVATE)));
    }

    private boolean readMicKnown() {
        if (audioManager == null) { micKnown = false; micBusy = false; return false; }
        try {
            List<AudioRecordingConfiguration> recordings = audioManager.getActiveRecordingConfigurations();
            micKnown = recordings != null;
            micBusy = micKnown && !recordings.isEmpty();
        } catch (RuntimeException e) {
            micKnown = false;
            micBusy = false;
        }
        return micKnown;
    }
    private boolean readMicBusy() { return micBusy; }

    @Override public void onDestroy() {
        stopping = true;
        initialized = false;
        main.removeCallbacks(handoffTick);
        main.removeCallbacks(retryTick);
        if (capture != null) { capture.cancel(); capture = null; }
        stopHeadless();
        if (monitor != null) { monitor.close(); monitor = null; }
        AppAudio.removeListener(ownAudioChanged);
        if (audioCallbackRegistered && audioManager != null) {
            try { audioManager.unregisterAudioRecordingCallback(recordingCallback); } catch (RuntimeException ignored) {}
        }
        audioCallbackRegistered = false;
        releaseCaptureLock();
        releaseHandoffLock();
        releaseRetryLock();
        try { state.stop(); } catch (RuntimeException ignored) {}
        if (store != null) try { store.addDiagnostic("session", "Session stopped", null, null, null); } catch (RuntimeException ignored) {}
        if (foregroundShown) {
            foregroundShown = false;
            try { stopForeground(STOP_FOREGROUND_REMOVE); } catch (RuntimeException ignored) {}
        }
        running = false;
        status = "";
        contextState = "";
        lastStatus = "";
        lastContextState = "";
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    private void reconcile() {
        if (stopping || !initialized || monitor == null) return;
        if (capture != null && capture.cancelled) return;
        try {
            contextState = monitor.state();
            if (!contextState.equals(lastContextState)) {
                lastContextState = contextState;
                store.addDiagnostic("context", contextState, null, null, null);
            }
            boolean contextMatches = monitor.matches();
            boolean ownBusy = AppAudio.busy();
            readMicKnown();
            long now = SystemClock.elapsedRealtime();
            WakeServiceState.Step step = state.reconcile(contextMatches, ownBusy, micKnown, micBusy, now);
            apply(step, contextMatches, ownBusy);
        } catch (RuntimeException e) {
            store.addDiagnostic("error", "Wake service error: " + message(e), null, null, null);
            setStatus("Error · " + message(e));
            stopSelf();
        }
    }

    private void apply(WakeServiceState.Step step, boolean contextMatches, boolean ownBusy) {
        if (step == null) return;
        if (step.cancelCapture && capture != null) capture.cancel();
        if (step.startCapture && capture == null && !stopping) startCapture(step.resumed);

        main.removeCallbacks(handoffTick);
        if (state.handoffActive()) {
            main.postDelayed(handoffTick, step.handoffDelayMs > 0 ? step.handoffDelayMs : WakeServiceState.HANDOFF_TICK_MS);
        }
        if (state.handoffActive() && contextMatches && !ownBusy && micKnown && !micBusy) {
            acquireHandoffLock((settings.rearmGrace + 5L) * 1000L);
        } else releaseHandoffLock();

        if (step.mode == WakeServiceState.Mode.MIC_RETRY && step.retryDelayMs > 0) {
            if (!retryScheduled) {
                retryScheduled = true;
                main.removeCallbacks(retryTick);
                main.postDelayed(retryTick, step.retryDelayMs);
                acquireRetryLock(step.retryDelayMs);
            }
        } else if (step.mode != WakeServiceState.Mode.MIC_RETRY && retryScheduled) {
            retryScheduled = false;
            main.removeCallbacks(retryTick);
            releaseRetryLock();
        }

        String next = statusText(step.mode, contextMatches, ownBusy);
        if (next != null) setStatus(next);
        if (step.stopped && !stopping && !stopAfterHeadless) stopSelf();
    }

    private String statusText(WakeServiceState.Mode mode, boolean contextMatches, boolean ownBusy) {
        switch (mode) {
            case STOPPED: return "Stopped";
            case PAUSED_CONDITIONS: return "Paused · waiting for context · " + contextState;
            case PAUSED_OWN_AUDIO: return "Paused · Agent Lab is using the microphone";
            case HANDOFF:
                if (!contextMatches) return "Paused · waiting for context · " + contextState;
                if (ownBusy) return "Paused · Agent Lab is using the microphone";
                if (!micKnown) return "Paused · microphone state unavailable";
                if (micBusy) return "Paused · another app is recording";
                return "Paused · waiting " + settings.rearmGrace + " s of microphone inactivity";
            case MIC_RETRY: return "Paused · Android is blocking the microphone";
            case LISTENING:
                if (capture == null || !capture.listening) return "Starting local keyword engine…";
                return settings.testMode ? "Listening · test mode" : "Listening · " + store.wakeWords().size() + " wake word(s)";
            case ERROR:
                if (status != null && status.startsWith("Error")) return status;
                return "Error · recognition failed";
            default: return status;
        }
    }

    private void setStatus(String value) {
        if (value == null) return;
        status = value;
        if (value.equals(lastStatus)) return;
        lastStatus = value;
        if (!foregroundShown) return;
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(WakeNotifier.ONGOING_ID, WakeNotifier.ongoing(this, value));
        } catch (RuntimeException ignored) {}
    }

    private void startCapture(boolean resumed) {
        Capture c = new Capture(resumed);
        capture = c;
        acquireCaptureLock();
        setStatus("Starting local keyword engine…");
        Thread t = new Thread(() -> runCapture(c), "agentlab-wake-engine");
        t.start();
    }

    private WakePipeline.Result emptyResult(boolean resumed, String error, boolean micFailure) {
        WakePipeline.Result result = new WakePipeline.Result();
        result.resumed = resumed;
        result.error = error;
        result.microphoneFailure = micFailure;
        return result;
    }

    private void runCapture(Capture c) {
        WakePipeline.Result result = null;
        File modelDir;
        Map<String,String> dictionary;
        List<WakeStore.WakeWord> words;
        try {
            ModelFiles.ensure(this);
            modelDir = ModelFiles.dir(this);
            dictionary = ModelFiles.dictionary(this);
            words = store.launchable(appStore);
        } catch (Throwable e) {
            result = emptyResult(c.resumed, message(e), false);
            final WakePipeline.Result out = result;
            main.post(() -> finishCapture(c, out));
            return;
        }
        if (words.isEmpty()) {
            result = emptyResult(c.resumed, "Add at least one wake word.", false);
            final WakePipeline.Result out = result;
            main.post(() -> finishCapture(c, out));
            return;
        }
        WakeAudioSource source = null;
        try {
            source = new MicAudioSource();
            final WakePipeline pipeline = new WakePipeline(modelDir, source, store, words, settings,
                dictionary, new AndroidHandoverSpeech(this), this::isLockedNow, c.resumed, Voice.DEFAULT_LANGUAGE);
            c.pipeline = pipeline;
            main.post(() -> {
                if (capture == c && !c.cancelled && !stopping) {
                    c.listening = true;
                    reconcile();
                }
            });
            if (c.cancelled) pipeline.cancel();
            result = pipeline.run();
        } catch (IOException e) {
            result = emptyResult(c.resumed, message(e), source == null ? true : source.microphone());
        } catch (Throwable e) {
            result = emptyResult(c.resumed, message(e), false);
        } finally {
            if (source != null) try { source.close(); } catch (RuntimeException ignored) {}
        }
        final WakePipeline.Result out = result == null ? emptyResult(c.resumed, "Recognition failed", false) : result;
        main.post(() -> finishCapture(c, out));
    }

    private boolean isLockedNow() {
        try {
            KeyguardManager km = (KeyguardManager) getSystemService(KEYGUARD_SERVICE);
            return km != null && km.isKeyguardLocked();
        } catch (RuntimeException e) { return false; }
    }

    private void finishCapture(Capture c, WakePipeline.Result result) {
        if (capture != c) return;
        capture = null;
        releaseCaptureLock();
        if (stopping) return;
        boolean contextMatches = monitor != null && monitor.matches();
        boolean ownBusy = AppAudio.busy();
        readMicKnown();
        long now = SystemClock.elapsedRealtime();
        if (c.cancelled || result.cancelled) {
            WakeServiceState.Step step = state.captureCancelled(contextMatches, ownBusy, micKnown, micBusy, now);
            apply(step, contextMatches, ownBusy);
            return;
        }
        if (result.healthy) state.healthy();
        if (result.microphoneFailure) {
            WakeServiceState.Step step = state.captureFailed(true, result.resumed, contextMatches, ownBusy,
                micKnown, micBusy, now);
            if (step.mode == WakeServiceState.Mode.MIC_RETRY) {
                store.addDiagnostic("error", "Microphone blocked: " + result.error + "; retrying in "
                    + (step.retryDelayMs / 1000) + " s (" + state.failures() + "/" + MicrophoneRetryPolicy.MAX_FAILURES + ")",
                    null, null, null);
                apply(step, contextMatches, ownBusy);
                return;
            }
            store.addDiagnostic("error", "Microphone blocked: " + result.error
                + "; open Agent Lab and start again", null, null, null);
            setStatus("Error · Android is blocking the microphone · open Agent Lab and start again");
            apply(step, contextMatches, ownBusy);
            return;
        }
        if (result.error != null) {
            WakeServiceState.Step step = state.captureFailed(false, result.resumed, contextMatches, ownBusy,
                micKnown, micBusy, now);
            store.addDiagnostic("error", "Recognition failed: " + result.error, null, null, null);
            if (step.mode != WakeServiceState.Mode.PAUSED_CONDITIONS) setStatus("Error · " + result.error);
            apply(step, contextMatches, ownBusy);
            return;
        }
        if (!result.matched()) {
            WakeServiceState.Step step = state.captureCancelled(contextMatches, ownBusy, micKnown, micBusy, now);
            apply(step, contextMatches, ownBusy);
            return;
        }

        if (result.fallback) {
            if (result.lockedAtDetection) {
                store.addDiagnostic("handover", "Fallback · locked headless listen", result.word.phrase, null, null);
                WakeServiceState.Step step = state.captureMatched(settings.autoRearm, now);
                if (!settings.autoRearm) stopAfterHeadless = true;
                apply(step, contextMatches, ownBusy);
                startHeadless(result.word, result.speaker);
            } else {
                store.addDiagnostic("handover", "Fallback · unlocked voice view", result.word.phrase, null, null);
                safeDeliver(result.word, null, result.speaker, false);
                WakeServiceState.Step step = state.captureMatched(settings.autoRearm, now);
                apply(step, contextMatches, ownBusy);
            }
            return;
        }
        if (result.command != null) {
            safeDeliver(result.word, result.command, result.speaker, result.lockedAtDetection);
            WakeServiceState.Step step = state.captureMatched(settings.autoRearm, now);
            apply(step, contextMatches, ownBusy);
            return;
        }
        // No command followed the wake phrase.
        if (result.lockedAtDetection) {
            chime();
            store.addDiagnostic("handover", "No command · locked chime stop", result.word.phrase, null, null);
            WakeServiceState.Step step = state.captureMatched(settings.autoRearm, now);
            apply(step, contextMatches, ownBusy);
            return;
        }
        safeDeliver(result.word, null, result.speaker, false);
        WakeServiceState.Step step = state.captureMatched(settings.autoRearm, now);
        apply(step, contextMatches, ownBusy);
    }

    private void safeDeliver(WakeStore.WakeWord word, String command, SpeakerFacts.Fact speaker, boolean locked) {
        if (sink == null || word == null) return;
        try {
            sink.deliver(word, command, speaker, locked);
        } catch (RuntimeException e) {
            store.addDiagnostic("launch", "Delivery failed: " + message(e), word.phrase, null, null);
        }
    }

    private void startHeadless(WakeStore.WakeWord word, SpeakerFacts.Fact speaker) {
        stopHeadless();
        final AndroidRecognizer recognizer = new AndroidRecognizer(this);
        if (!recognizer.available()) {
            store.addDiagnostic("handover", "Fallback · headless recognizer unavailable", word.phrase, null, null);
            headlessActive = false;
            if (stopAfterHeadless) { stopAfterHeadless = false; stopSelf(); }
            return;
        }
        headless = recognizer;
        headlessActive = true;
        recognizer.start(Voice.DEFAULT_LANGUAGE, new VoiceIO.Input.Listener() {
            public void onReady() {}
            public void onPartial(String text) {}
            public void onResult(String text) {
                headlessActive = false;
                headless = null;
                recognizer.destroy();
                String command = WakeHandover.stripWakePhrase(text, word);
                if (command != null) safeDeliver(word, command, speaker, true);
                else store.addDiagnostic("handover", "Fallback · headless listen had no command", word.phrase, null, null);
                if (stopAfterHeadless) { stopAfterHeadless = false; stopSelf(); } else reconcile();
            }
            public void onError(int code, String message) {
                headlessActive = false;
                headless = null;
                recognizer.destroy();
                store.addDiagnostic("handover", "Fallback · headless listen failed: " + message, word.phrase, null, null);
                if (stopAfterHeadless) { stopAfterHeadless = false; stopSelf(); } else reconcile();
            }
            public void onLevel(float rms) {}
        });
    }

    private void stopHeadless() {
        if (headless != null) {
            try { headless.destroy(); } catch (RuntimeException ignored) {}
            headless = null;
        }
        headlessActive = false;
    }

    private void chime() {
        ToneGenerator tone = null;
        try {
            tone = new ToneGenerator(AudioManager.STREAM_MUSIC, 40);
            if (tone.startTone(ToneGenerator.TONE_PROP_BEEP, 140)) {
                final ToneGenerator playing = tone;
                main.postDelayed(() -> {
                    try { playing.stopTone(); } catch (RuntimeException ignored) {}
                    try { playing.release(); } catch (RuntimeException ignored) {}
                }, 240);
                return;
            }
        } catch (RuntimeException ignored) {}
        if (tone != null) try { tone.release(); } catch (RuntimeException ignored) {}
    }

    private void acquireCaptureLock() {
        if (captureLock == null) {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm == null) return;
            captureLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AgentLab:wake-listening");
            captureLock.setReferenceCounted(false);
        }
        try { captureLock.acquire(); } catch (RuntimeException ignored) {}
    }
    private void releaseCaptureLock() {
        if (captureLock != null && captureLock.isHeld()) try { captureLock.release(); } catch (RuntimeException ignored) {}
    }
    private void acquireHandoffLock(long timeoutMs) {
        if (handoffLock == null) {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm == null) return;
            handoffLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AgentLab:wake-rearm");
            handoffLock.setReferenceCounted(false);
        }
        try { if (!handoffLock.isHeld()) handoffLock.acquire(Math.max(1000L, timeoutMs)); } catch (RuntimeException ignored) {}
    }
    private void releaseHandoffLock() {
        if (handoffLock != null && handoffLock.isHeld()) try { handoffLock.release(); } catch (RuntimeException ignored) {}
    }
    private void acquireRetryLock(long delayMs) {
        releaseRetryLock();
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        if (pm == null) return;
        try {
            retryLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AgentLab:wake-retry");
            retryLock.setReferenceCounted(false);
            retryLock.acquire(delayMs + 5000L);
        } catch (RuntimeException e) { retryLock = null; }
    }
    private void releaseRetryLock() {
        if (retryLock != null && retryLock.isHeld()) try { retryLock.release(); } catch (RuntimeException ignored) {}
        retryLock = null;
    }
}
