package nl.fiechtor.agent;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.media.AudioManager;
import android.media.AudioRecordingConfiguration;
import android.os.*;
import java.io.*;
import java.util.*;

// Foreground wake word service. The real model pipeline runs off the main thread; this
// service owns permissions' lifecycle, listening conditions, handoff/re-arm, own-voice
// pausing, notifications, and delivery through WakeSink.
public class WakeService extends Service {
    static final String ACTION_STOP = "nl.fiechtor.agent.action.WAKE_STOP";
    static final String ACTION_MISSED = "nl.fiechtor.agent.action.WAKE_MISSED";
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
    private final HeadlessListen headless = new HeadlessListen(new HeadlessListen.Host() {
        public boolean conditionsMatch() { return monitor != null && monitor.matches(); }
        public boolean otherAudio(VoiceIO.Input own) {
            return AppAudio.busyBesides(SpeechInputs.recording(own));
        }
        public boolean hasSpeakerProfile() { return store.hasSpeakerProfile(); }
        public boolean stopping() { return stopping; }
        public VoiceIO.Input recognizer() { return SpeechInputs.recognizer(WakeService.this, recognitionEngine()); }
        public void note(String detail, WakeStore.WakeWord word) {
            store.addDiagnostic("handover", detail, word == null ? null : word.phrase, null, null);
        }
        public void refuse(WakeStore.WakeWord word) {
            SessionManager.INSTANCE.wakeCommand(WakeService.this, word.profileId, null, new WakeGuard.Facts(true,
                WakeGuard.Speaker.MISMATCH, SessionManager.INSTANCE::phoneLockedNow));
        }
        public void deliver(WakeStore.WakeWord word, String command, SpeakerFacts.Fact speaker) {
            safeDeliver(word, command, speaker, true);
        }
        public void ended(String title, String text) { endHeadless(title, text); }
    });
    private boolean stopAfterHeadless, terminalNoted;

    private final Runnable handoffTick = () -> reconcile();
    private final Runnable retryTick = () -> {
        retryScheduled = false;
        releaseRetryLock();
        reconcile();
    };
    private final Runnable ownAudioChanged = () -> main.post(this::reconcile);

    private static final class Capture {
        final boolean resumed;
        volatile boolean cancelled, listening, silenced;
        volatile WakePipeline pipeline;
        volatile MicAudioSource mic;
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

    private final WakeClips.Recent recent = new WakeClips.Recent();

    // Called on the capture thread; the file is written elsewhere so audio is not lost.
    private void saveHeard(short[] audio) {
        final WakeClips clips = new WakeClips(getFilesDir());
        new Thread(() -> {
            try { clips.save(audio, WakeClips.HEARD, System.currentTimeMillis()); }
            catch (IOException ignored) {}
        }, "wake-clip-save").start();
    }

    private void saveClip(String origin) {
        final short[] audio = recent.snapshot();
        final WakeClips clips = new WakeClips(getFilesDir());
        new Thread(() -> {
            String done;
            try { done = clips.save(audio, origin, System.currentTimeMillis()) == null ? "Nothing to save yet." : "Clip saved."; }
            catch (IOException e) { done = "Could not save the clip."; }
            final String notice = done;
            if (WakeClips.MISSED.equals(origin))
                main.post(() -> android.widget.Toast.makeText(this, notice, android.widget.Toast.LENGTH_SHORT).show());
        }, "wake-clip-save").start();
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_MISSED.equals(intent.getAction())) {
            if (running) saveClip(WakeClips.MISSED);
            else stopSelf();
            return START_NOT_STICKY;
        }
        boolean stopAction = intent != null && ACTION_STOP.equals(intent.getAction());
        WakeStore loaded = null;
        WakeStore.Settings initial = new WakeStore.Settings();
        try { loaded = loadStore(this); initial = loaded.settings(); } catch (RuntimeException ignored) {}
        WakeLifecycle.Plan plan = WakeLifecycle.plan(stopAction, running, initial.enabled);
        String notice = plan.action == WakeLifecycle.Action.STOP ? "Stopping wake words…" : "Checking listening conditions…";
        if (!showForeground(notice, initial)) {
            if (loaded != null) {
                try { loaded.addDiagnostic("error", "Unable to start foreground service", null, null, null); } catch (RuntimeException ignored) {}
            }
            setStatus("Error · unable to start foreground service");
            noteTerminal("Wake words stopped", "Could not start wake listening.");
            stopSelf();
            return START_NOT_STICKY;
        }
        if (plan.action == WakeLifecycle.Action.ALREADY_RUNNING) return START_NOT_STICKY;
        if (plan.action == WakeLifecycle.Action.STOP) {
            try {
                if (loaded != null) {
                    WakeStore.Settings next = loaded.settings();
                    next.enabled = false;
                    loaded.saveSettings(next);
                }
            } catch (RuntimeException ignored) {}
            stopping = true;
            if (capture != null) capture.cancel();
            stopSelf();
            return START_NOT_STICKY;
        }
        if (plan.action == WakeLifecycle.Action.DISABLED) {
            stopping = true;
            stopSelf();
            return START_NOT_STICKY;
        }
        store = loaded;
        settings = initial;
        terminalNoted = false;
        WakeNotifier.clearStopped(this);
        try {
            appStore = Store.load(new AppStorage.Prefs(getSharedPreferences("agentlab", MODE_PRIVATE)),
                new AppStorage.Keys(), null);
        } catch (Exception e) {
            appStore = null;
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
            noteTerminal("Wake words stopped", "Could not start wake listening.");
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    private boolean showForeground(String notice, WakeStore.Settings s) {
        try {
            Notification n = WakeNotifier.ongoing(this, notice);
            if (Build.VERSION.SDK_INT >= 30) {
                startForeground(WakeNotifier.ONGOING_ID, n,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                        | (s != null && s.wifi ? ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION : 0));
            } else if (Build.VERSION.SDK_INT >= 29) {
                startForeground(WakeNotifier.ONGOING_ID, n,
                    s != null && s.wifi ? ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION : 0);
            } else {
                startForeground(WakeNotifier.ONGOING_ID, n);
            }
            foregroundShown = true;
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private void noteTerminal(String title, String text) {
        if (terminalNoted || stopping) return;
        terminalNoted = true;
        try { WakeNotifier.terminal(this, title, text); } catch (RuntimeException ignored) {}
    }

    private static String message(Throwable e) {
        return e == null || e.getMessage() == null ? (e == null ? "" : e.getClass().getSimpleName()) : e.getMessage();
    }

    static WakeStore loadStore(Context context) {
        return new WakeStore(new AppStorage.Prefs(context.getSharedPreferences("agentlab", Context.MODE_PRIVATE)));
    }

    // The app-wide recognizer setting can change while the wake service runs.
    private String recognitionEngine() {
        String saved = getSharedPreferences("agentlab", MODE_PRIVATE).getString(Store.RECOGNITION_ENGINE_KEY, null);
        if (saved != null) return Store.normalizeRecognitionEngine(saved);
        return appStore == null ? Store.RECOGNITION_ANDROID : appStore.recognitionEngine;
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
        headless.cancel();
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
        if (headless.recheck() && stopAfterHeadless) {
            endHeadless("Wake words stopped", "Listening is paused by its conditions.");
            return;
        }
        // A last listen before stopping: nothing may re-arm meanwhile.
        if (stopAfterHeadless) return;
        if (capture != null && capture.cancelled) return;
        try {
            updateSilenced();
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
            noteTerminal("Wake words stopped", "Wake listening stopped after an error.");
            stopSelf();
        }
    }

    private void updateSilenced() {
        Capture c = capture;
        if (c == null || c.mic == null) return;
        boolean now = c.mic.silenced();
        if (now == c.silenced) return;
        c.silenced = now;
        store.addDiagnostic("session", now ? "Microphone input silenced by Android" : "Microphone input unsilenced", null, null, null);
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
        if (step.stopped && !stopping && !stopAfterHeadless) {
            noteTerminal("Wake words stopped", "Listening stopped.");
            stopSelf();
        }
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
                if (capture.silenced) return "Paused · Android is silencing the microphone";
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
        WakeSpeech.Factory handover = null;
        com.k2fsa.sherpa.onnx.Vad collector = null;
        try {
            MicAudioSource mic = new MicAudioSource();
            source = mic;
            c.mic = mic;
            mic.setSilenceListener(() -> main.post(WakeService.this::reconcile));
            recent.clear();
            final WakeClips clips = new WakeClips(getFilesDir());
            if (clips.enabled()) {
                WakeClips.Segmenter segmenter = null;
                if (clips.savesAllSpeech()) {
                    try {
                        final com.k2fsa.sherpa.onnx.Vad vad = KwsFactory.createVad(modelDir);
                        collector = vad;
                        segmenter = new WakeClips.Segmenter(frame -> vad.compute(frame) >= 0.5f, this::saveHeard);
                    } catch (Exception | LinkageError e) {
                        store.addDiagnostic("error", "Saving all speech could not start", null, null, null);
                    }
                }
                source = new WakeClips.Tee(mic, recent, segmenter);
            }
            handover = SpeechInputs.handover(this, recognitionEngine());
            final WakePipeline pipeline = new WakePipeline(modelDir, source, store, words, settings,
                dictionary, handover, this::isLockedNow, c.resumed, Voice.DEFAULT_LANGUAGE);
            c.pipeline = pipeline;
            main.post(() -> {
                if (capture == c && !c.cancelled && !stopping) {
                    c.listening = true;
                    reconcile();
                }
            });
            if (c.cancelled) pipeline.cancel();
            result = pipeline.run();
            if (result.word != null) saveClip(WakeClips.WOKE);
        } catch (IOException e) {
            result = emptyResult(c.resumed, message(e), source == null ? true : source.microphone());
        } catch (Throwable e) {
            result = emptyResult(c.resumed, message(e), false);
        } finally {
            if (handover != null) try { handover.close(); } catch (Throwable ignored) {}
            if (source != null) try { source.close(); } catch (RuntimeException ignored) {}
            if (collector != null) try { collector.release(); } catch (Throwable ignored) {}
        }
        final WakePipeline.Result out = result == null ? emptyResult(c.resumed, "Recognition failed", false) : result;
        main.post(() -> finishCapture(c, out));
    }

    private boolean isLockedNow() {
        try {
            KeyguardManager km = (KeyguardManager) getSystemService(KEYGUARD_SERVICE);
            if (km == null) return true;
            return km.isKeyguardLocked() || km.isDeviceLocked();
        } catch (RuntimeException e) { return true; }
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

        if (result.matched() && result.fallback) {
            if (result.lockedAtDetection) {
                store.addDiagnostic("handover", "Fallback · locked headless listen", result.word.phrase, null, null);
                WakeServiceState.Step step = state.captureMatched(settings.autoRearm, now);
                if (!settings.autoRearm) stopAfterHeadless = true;
                apply(step, contextMatches, ownBusy);
                headless.start(result.word);
            } else {
                store.addDiagnostic("handover", "Fallback · unlocked voice view", result.word.phrase, null, null);
                safeDeliver(result.word, null, result.speaker, false);
                WakeServiceState.Step step = state.captureMatched(settings.autoRearm, now);
                if (step.stopped) noteTerminal("Wake word detected", "Microphone error during hand-over; listening stopped.");
                apply(step, contextMatches, ownBusy);
            }
            return;
        }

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
            if (step.stopped) noteTerminal("Wake words stopped", "Android is blocking the microphone. Open Agent Lab and start again.");
            apply(step, contextMatches, ownBusy);
            return;
        }
        if (result.error != null) {
            WakeServiceState.Step step = state.captureFailed(false, result.resumed, contextMatches, ownBusy,
                micKnown, micBusy, now);
            store.addDiagnostic("error", "Recognition failed: " + result.error, null, null, null);
            if (step.mode != WakeServiceState.Mode.PAUSED_CONDITIONS) setStatus("Error · " + result.error);
            if (step.stopped) noteTerminal("Wake words stopped", "Recognition failed: " + result.error);
            apply(step, contextMatches, ownBusy);
            return;
        }
        if (!result.matched()) {
            WakeServiceState.Step step = state.captureCancelled(contextMatches, ownBusy, micKnown, micBusy, now);
            apply(step, contextMatches, ownBusy);
            return;
        }

        if (result.command != null) {
            safeDeliver(result.word, result.command, result.speaker, result.lockedAtDetection);
            WakeServiceState.Step step = state.captureMatched(settings.autoRearm, now);
            if (step.stopped) noteTerminal("Wake word detected", "Listening stopped after \"" + result.word.phrase + "\".");
            apply(step, contextMatches, ownBusy);
            return;
        }
        // No command followed the wake phrase.
        if (result.lockedAtDetection) {
            store.addDiagnostic("handover", "No command · locked chime stop", result.word.phrase, null, null);
            safeDeliver(result.word, null, result.speaker, true);
            WakeServiceState.Step step = state.captureMatched(settings.autoRearm, now);
            if (step.stopped) noteTerminal("Wake word detected", "Listening stopped; no command heard.");
            apply(step, contextMatches, ownBusy);
            return;
        }
        safeDeliver(result.word, null, result.speaker, false);
        WakeServiceState.Step step = state.captureMatched(settings.autoRearm, now);
        if (step.stopped) noteTerminal("Wake word detected", "Listening stopped.");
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

    // The listen is over. Without automatic re-arm that also ends the service.
    private void endHeadless(String title, String text) {
        if (!stopAfterHeadless) { reconcile(); return; }
        stopAfterHeadless = false;
        noteTerminal(title, text);
        stopping = true;
        stopSelf();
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
