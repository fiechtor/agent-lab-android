package nl.fiechtor.agent;

import android.os.SystemClock;
import android.app.Activity;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.*;

// Android voice mode: the voice bar in the chat, the full hands-free screen, listening turns
// and reading aloud. Speech sits behind VoiceIO; pure turn and text rules live in Voice/ VoiceTurns.
final class VoiceController {
    interface Host {
        SessionRuntime currentRuntime();
        Store.Profile currentProfile();
        boolean submitVoicePrompt(String text);
        void interruptVoiceReply();
        void voiceAllow(Confirmations.Request request);
        void voiceDeny(Confirmations.Request request);
        void voiceAnswerAsk(Ask.Request request, String text);
        void requestVoiceMic();
        boolean hasVoiceMic();
        String toolTitle(Confirmations.Request request);
        boolean otherAudioPlaying();
        boolean phoneLocked();
        void voiceShowChat();
        void voiceShowFull();
        void voiceToast(String message);
    }

    private enum ListenFor { PROMPT, CONFIRM, ASK }

    private final MainActivity main;
    private final Host host;
    private VoiceIO.Input input;
    private final VoiceIO.Output output;
    private String recognitionEngine = Store.RECOGNITION_ANDROID;
    private int modelGeneration;

    private VoiceTurns.View view = VoiceTurns.View.CHAT;
    private VoiceTurns.State state = VoiceTurns.State.IDLE;
    private boolean active, left, listening, reading;
    private ListenFor listeningFor = ListenFor.PROMPT, pendingListenFor;
    private boolean pendingListen, modelChecking, modelDownloading, launchAutoListenPending;
    private String modelReadyLanguage = "", listenTargetId;
    private Runnable afterPermission;
    private String caption = "", partial = "", notice = "";
    private String confirmReadId, askReadId;
    private boolean confirmVoiceAllowed = true, confirmTapRequired;
    private int listenGeneration, speechGeneration;
    private int ignoredRunNumber = -1;
    private SessionRuntime queuedMutedRuntime;
    private int queuedMutedRunNumber = -1;
    private boolean keepScreenOn;

    private LinearLayout barSlot, fullContainer;
    private TextView barStatus, barCaption, barMic;
    private TextView fullStatus, fullCaption, fullMic, fullProfile;
    private float micLevel;

    VoiceController(MainActivity main, Host host) {
        this.main = main;
        this.host = host;
        this.input = new AndroidRecognizer(main);
        this.output = new AndroidSpeaker(main);
        this.output.init();
    }

    boolean isActive() { return active; }
    VoiceTurns.View view() { return view; }
    List<String> voices(String language) { return output.voices(Voice.normalizeLanguage(language)); }
    List<String[]> engines() { return output.engines(); }
    void setEngine(String engine) { output.setEngine(engine); }

    void setRecognitionEngine(String engine) {
        String next = Store.normalizeRecognitionEngine(engine);
        if (next.equals(recognitionEngine)) return;
        stopListening();
        if (state == VoiceTurns.State.LISTENING) {
            SessionRuntime r = host.currentRuntime();
            if (r != null && r.confirmations.hasPending()) state = VoiceTurns.State.CONFIRMING;
            else if (r != null && r.asks.hasPending()) state = VoiceTurns.State.ASKING;
            else state = VoiceTurns.State.IDLE;
        }
        input.destroy();
        recognitionEngine = next;
        input = SpeechInputs.recognizer(main, next);
        modelGeneration++;
        modelReadyLanguage = ""; modelChecking = false; modelDownloading = false;
        notice = "";
        if (active) render();
    }

    // The stored model was deleted, so the next listen checks for it again.
    void modelDeleted() {
        modelGeneration++;
        modelReadyLanguage = ""; modelChecking = false; modelDownloading = false;
        if (active) { notice = ""; render(); }
    }

    void downloadModelForSettings(final String language, final VoiceIO.Input.ModelCallback callback) {
        final String lang = Voice.normalizeLanguage(language);
        final int gen = modelGeneration;
        input.requestModel(lang, new VoiceIO.Input.ModelCallback() {
            public void status(final int state, final String message) {
                main.runOnUiThread(() -> {
                    if (gen != modelGeneration) return;
                    if (state == VoiceIO.Input.MODEL_READY) modelReadyLanguage = lang;
                    callback.status(state, message);
                });
            }
        });
    }

    void clearViews() {
        barSlot = null; barStatus = null; barCaption = null; barMic = null;
        fullContainer = null; fullStatus = null; fullCaption = null; fullMic = null; fullProfile = null;
    }

    void attachBarSlot(LinearLayout slot) {
        barSlot = slot; barStatus = null; barCaption = null; barMic = null;
        if (slot == null) return;
        slot.removeAllViews();
        if (!active || view != VoiceTurns.View.BAR) return;
        LinearLayout root = main.column();
        root.setBackground(main.shape(main.SUB, main.LINE, 11));
        main.pad(root, 10, 8);
        LinearLayout top = main.row();
        barMic = main.button(micLabel(), false, this::tapMic);
        barMic.setTextSize(12);
        top.addView(barMic);
        barStatus = main.text(statusText(), 13, main.FG, true);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(0, -2, 1);
        sp.leftMargin = main.dp(8);
        top.addView(barStatus, sp);
        TextView expand = main.button("Expand", false, this::showFullView);
        expand.setTextSize(12);
        main.marginLeft(top, expand, 6);
        TextView close = main.button("×", false, this::closeAndShowChat);
        close.setTextSize(12);
        main.marginLeft(top, close, 6);
        root.addView(top);
        barCaption = main.text(captionText(), 13, main.MUTED, false);
        barCaption.setMaxLines(2);
        barCaption.setEllipsize(android.text.TextUtils.TruncateAt.END);
        main.pad(barCaption, 2, 6);
        root.addView(barCaption);
        slot.addView(root);
        updateTexts();
    }

    void attachFull(LinearLayout container) {
        fullContainer = container; fullStatus = null; fullCaption = null; fullMic = null; fullProfile = null;
        if (container == null) return;
        container.removeAllViews();
        if (!active || view != VoiceTurns.View.FULL) return;
        // The picked look lies behind the whole screen; everything else is drawn over them.
        FrameLayout layers = new FrameLayout(main);
        addVisual(layers);
        LinearLayout page = main.column();
        layers.addView(page, new FrameLayout.LayoutParams(-1, -1));
        container.addView(layers, new LinearLayout.LayoutParams(-1, -1));
        LinearLayout header = main.row();
        main.pad(header, 20, 16);
        LinearLayout titleCol = main.column();
        titleCol.addView(main.text("Voice", 23, main.FG, true));
        fullProfile = main.text(profileLabel(), 12, main.MUTED, false);
        titleCol.addView(fullProfile);
        main.expand(header, titleCol);
        header.addView(main.iconButton(Icons.CHAT, "Show chat", false, this::showChatView));
        page.addView(header);

        LinearLayout body = main.column();
        body.setGravity(Gravity.CENTER_HORIZONTAL);
        body.setPadding(main.dp(20), main.dp(10), main.dp(20), main.dp(10));
        fullStatus = main.text(statusText(), 18, main.FG, true);
        fullStatus.setGravity(Gravity.CENTER);
        body.addView(fullStatus);
        main.space(body, 14);
        ScrollView scroller = new ScrollView(main);
        fullCaption = main.text(captionText(), 20, main.FG, false);
        fullCaption.setLineSpacing(main.dp(4), 1f);
        fullCaption.setPadding(0, 0, 0, main.dp(8));
        scroller.addView(fullCaption);
        LinearLayout.LayoutParams capParams = new LinearLayout.LayoutParams(-1, 0, 1);
        body.addView(scroller, capParams);
        page.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));

        LinearLayout bottom = main.row();
        main.pad(bottom, 20, 14);
        TextView exit = main.button("Exit voice", false, this::closeAndShowChat);
        fullMic = main.button(micLabel(), true, this::tapMic);
        exit.setTextSize(17);
        fullMic.setTextSize(17);
        // Side by side at the same height, the main action under the thumb.
        bottom.addView(exit, new LinearLayout.LayoutParams(0, -1, 1));
        LinearLayout.LayoutParams micParams = new LinearLayout.LayoutParams(0, -1, 1);
        micParams.leftMargin = main.dp(10);
        bottom.addView(fullMic, micParams);
        page.addView(bottom);
        updateTexts();
    }

    private void addVisual(FrameLayout layers) {
        boolean night = Palette.night(main.getResources().getConfiguration());
        String style = main.store.voiceStyle;
        FrameLayout.LayoutParams all = new FrameLayout.LayoutParams(-1, -1);
        if (Store.VOICE_WAVES.equals(style)) layers.addView(new WaveView(main, visual, 0.62f), all);
        else if (Store.VOICE_HYBRID.equals(style)) {
            // The ribbons run through the pool of the fountain, in its blue.
            layers.addView(new WaveView(main, new HologramView.Source() {
                @Override public float level() { return visual.level(); }
                @Override public int tint() { return HologramView.blue(night); }
            }, HologramView.FLOOR), all);
            layers.addView(new HologramView(main, visual, night, false), all);
        } else layers.addView(new HologramView(main, visual, night, true), all);
    }

    private final HologramView.Source visual = new HologramView.Source() {
        @Override public float level() {
            float t = SystemClock.uptimeMillis() % 100000 / 1000f;
            float spoken = output.level();
            // Without the audio from the engine, speech still moves, only not in step.
            if (spoken < 0) return 0.35f + 0.25f * (float) (Math.sin(t * 9) * Math.sin(t * 2.3f));
            if (spoken > 0) return spoken;
            if (state == VoiceTurns.State.LISTENING) return micLevel;
            if (state == VoiceTurns.State.THINKING) return 0.14f + 0.1f * (float) Math.sin(t * 3);
            return 0f;
        }
        @Override public int tint() {
            if (reading || state == VoiceTurns.State.SPEAKING) return main.AMBER;
            if (state == VoiceTurns.State.LISTENING) return main.GREEN;
            return state == VoiceTurns.State.THINKING ? main.MUTED : main.FG;
        }
    };

    private String profileLabel() {
        Store.Profile p = host.currentProfile();
        return p == null ? "No profile" : p.name;
    }

    private int color(int value) {
        return main.getResources().getColor(value);
    }

    private String statusText() {
        if (!active) return "";
        if (!notice.isEmpty()) return notice;
        if (reading) return state == VoiceTurns.State.ASKING ? "Reading the question…" : "Reading the confirmation…";
        switch (state) {
            case LISTENING:
                if (listeningFor == ListenFor.CONFIRM) return "Listening — say yes or no";
                if (listeningFor == ListenFor.ASK) return "Listening for your answer…";
                return "Listening…";
            case THINKING: return "Thinking…";
            case SPEAKING: return "Speaking…";
            case CONFIRMING: return confirmTapRequired ? "Tap Allow or Deny" : "Tap Allow or Deny, or tap the mic";
            case ASKING: return "Tap to answer, or use the sheet";
            default: return "Tap the mic to talk";
        }
    }

    private String captionText() {
        if (!partial.isEmpty()) return partial;
        return caption == null ? "" : caption;
    }

    private String micLabel() {
        if (state == VoiceTurns.State.LISTENING) return "Stop";
        if (state == VoiceTurns.State.THINKING || state == VoiceTurns.State.SPEAKING) return "Interrupt";
        return "Talk";
    }

    private void updateTexts() {
        String captionShown = captionText();
        if (barStatus != null) barStatus.setText(statusText());
        if (barCaption != null) barCaption.setText(captionShown);
        if (barMic != null) barMic.setText(micLabel());
        if (fullStatus != null) fullStatus.setText(statusText());
        if (fullCaption != null) fullCaption.setText(captionShown);
        if (fullMic != null) fullMic.setText(micLabel());
        if (fullProfile != null) fullProfile.setText(profileLabel());
    }

    private void render() {
        if (active && view != VoiceTurns.View.CHAT) updateTexts();
    }

    // Nothing is read aloud and no turn starts behind the lock screen, also while the activity
    // has not been stopped yet; onResume picks up again after unlocking.
    private boolean silent() { return VoiceTurns.silent(left, host.phoneLocked()); }

    private void settleLocked(ListenFor purpose) {
        reading = false; notice = ""; pendingListen = false; pendingListenFor = null;
        state = purpose == ListenFor.CONFIRM ? VoiceTurns.State.CONFIRMING
            : purpose == ListenFor.ASK ? VoiceTurns.State.ASKING : VoiceTurns.State.IDLE;
        render();
    }

    private void applyKeepScreenOn() {
        boolean want = active && view == VoiceTurns.View.FULL && !left;
        if (want == keepScreenOn) return;
        keepScreenOn = want;
        if (want) main.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else main.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private String currentLanguage() {
        Store.Profile p = host.currentProfile();
        return Voice.normalizeLanguage(p == null ? Voice.DEFAULT_LANGUAGE : p.voiceLanguage);
    }

    private void applyVoiceSettings() {
        Store.Profile p = host.currentProfile();
        output.setLanguageVoice(p == null ? Voice.DEFAULT_LANGUAGE : p.voiceLanguage, p == null ? "" : p.voiceName);
    }

    // ---- opening, switching views and leaving ----

    void openBar() {
        if (active && view == VoiceTurns.View.BAR) { tapMic(); return; }
        active = true; view = VoiceTurns.View.BAR; left = false; notice = ""; partial = ""; caption = "";
        state = VoiceTurns.State.IDLE; reading = false;
        applyKeepScreenOn();
        host.voiceShowChat();
        if (!syncCurrentPrompts()) requestListen(ListenFor.PROMPT);
    }

    void openFull(boolean autoListen) {
        active = true; view = VoiceTurns.View.FULL; left = false; notice = ""; partial = ""; caption = "";
        state = VoiceTurns.State.IDLE; reading = false; launchAutoListenPending = false;
        host.voiceShowFull();
        applyKeepScreenOn();
        boolean prompted = syncCurrentPrompts();
        if (prompted) { launchAutoListenPending = false; render(); return; }
        if (!autoListen) { launchAutoListenPending = false; render(); return; }
        SessionRuntime runtime = host.currentRuntime();
        if (runtime != null && runtime.ready) requestListen(ListenFor.PROMPT);
        else {
            launchAutoListenPending = true;
            notice = "Starting the engine…";
            state = VoiceTurns.State.IDLE;
            render();
        }
    }

    private void showFullView() {
        if (!active || view != VoiceTurns.View.BAR) return;
        view = VoiceTurns.View.FULL;
        host.voiceShowFull();
        applyKeepScreenOn();
        render();
    }

    void showChatView() {
        if (!active || view != VoiceTurns.View.FULL) return;
        view = VoiceTurns.View.BAR;
        launchAutoListenPending = false;
        applyKeepScreenOn();
        host.voiceShowChat();
        render();
    }

    void close() {
        active = false; view = VoiceTurns.View.CHAT; left = false; reading = false;
        stopListening();
        ++speechGeneration;
        output.stop();
        state = VoiceTurns.State.IDLE; caption = ""; partial = ""; notice = "";
        confirmReadId = null; askReadId = null; confirmVoiceAllowed = true; confirmTapRequired = false;
        pendingListen = false; pendingListenFor = null; afterPermission = null;
        launchAutoListenPending = false; ignoredRunNumber = -1; listenTargetId = null;
        queuedMutedRuntime = null; queuedMutedRunNumber = -1;
        applyKeepScreenOn();
        clearViews();
    }

    private void closeAndShowChat() {
        close();
        host.voiceShowChat();
    }

    void onLeave() {
        if (active) {
            SessionRuntime runtime = host.currentRuntime();
            if (runtime != null) {
                if (runtime.running && ignoredRunNumber < 0) ignoredRunNumber = runtime.runNumber;
                else if (runtime.queued) {
                    queuedMutedRuntime = runtime;
                    queuedMutedRunNumber = runtime.runNumber;
                }
            }
        }
        left = true;
        launchAutoListenPending = false;
        stopListening();
        ++speechGeneration;
        output.stop();
        pendingListen = false; pendingListenFor = null; afterPermission = null;
        reading = false; partial = "";
        if (state == VoiceTurns.State.SPEAKING || state == VoiceTurns.State.LISTENING) {
            state = VoiceTurns.State.IDLE; notice = "";
        }
        applyKeepScreenOn();
        render();
    }

    void onResume() {
        left = false;
        applyKeepScreenOn();
        if (!active) { render(); return; }
        SessionRuntime r = host.currentRuntime();
        Confirmations.Request c = r == null ? null : r.confirmations.pending();
        Ask.Request a = r == null ? null : r.asks.pending();
        if (c != null) {
            if (confirmReadId != null && confirmReadId.equals(c.id)) {
                if (!listening && !reading) {
                    state = VoiceTurns.State.CONFIRMING;
                    reading = false;
                    notice = confirmTapRequired ? "Tap Allow or Deny" : "Tap Allow or Deny, or tap the mic";
                }
                render();
            } else onConfirmation(c);
            return;
        }
        if (a != null) {
            if (askReadId != null && askReadId.equals(a.id)) {
                if (!listening && !reading) {
                    state = VoiceTurns.State.ASKING;
                    reading = false;
                    notice = "Tap to answer, or use the sheet";
                }
                render();
            } else onAsk(a);
            return;
        }
        if ((state == VoiceTurns.State.CONFIRMING || state == VoiceTurns.State.ASKING || state == VoiceTurns.State.THINKING)
                && (r == null || (!r.running && !r.queued))) {
            state = VoiceTurns.State.IDLE;
            reading = false;
            notice = "";
        }
        render();
    }

    void destroy() {
        stopListening();
        input.destroy();
        ++speechGeneration;
        output.shutdown();
        keepScreenOn = false;
        try { main.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON); } catch (RuntimeException ignored) {}
    }

    private void trackQueuedMute() {
        if (queuedMutedRuntime == null) return;
        SessionRuntime r = queuedMutedRuntime;
        if (r.closed || (!r.queued && !r.running && r.runNumber == queuedMutedRunNumber)) {
            queuedMutedRuntime = null; queuedMutedRunNumber = -1;
        } else if (r.running && r.runNumber == queuedMutedRunNumber + 1) {
            ignoredRunNumber = r.runNumber;
            queuedMutedRuntime = null; queuedMutedRunNumber = -1;
        }
    }

    void onRuntimeChanged() {
        if (!active) return;
        trackQueuedMute();
        if (launchAutoListenPending && view == VoiceTurns.View.FULL && !silent()) {
            SessionRuntime runtime = host.currentRuntime();
            if (runtime == null || runtime.closed || (!runtime.ready && !runtime.starting)) {
                launchAutoListenPending = false;
                notice = "";
            } else if (runtime.ready) {
                launchAutoListenPending = false;
                notice = "";
                if (!syncCurrentPrompts()) requestListen(ListenFor.PROMPT);
            }
        }
        render();
    }

    // ---- microphone permission and recognition model ----

    void onMicPermission(boolean granted) {
        Runnable next = afterPermission;
        afterPermission = null;
        if (!granted) {
            pendingListen = false; pendingListenFor = null;
            notice = "Microphone permission is needed for voice mode."; state = VoiceTurns.State.IDLE;
            render();
            host.voiceToast(notice);
            return;
        }
        if (next != null) next.run();
        else render();
    }

    private void requestListen(ListenFor purpose) {
        if (!active) return;
        if (host.phoneLocked()) { settleLocked(purpose); return; }
        notice = "";
        if (!host.hasVoiceMic()) {
            afterPermission = () -> prepareListen(purpose);
            notice = "Allow microphone access to talk.";
            render();
            host.requestVoiceMic();
            return;
        }
        prepareListen(purpose);
    }

    private String noRecognizerNotice() {
        if (Store.RECOGNITION_SHERPA.equals(recognitionEngine))
            return "sherpa-onnx speech recognition needs an arm64 device.";
        return android.os.Build.VERSION.SDK_INT < 31
            ? "On-device speech recognition needs Android 12 or later."
            : "No on-device speech recognizer is available on this device.";
    }

    private void prepareListen(ListenFor purpose) {
        if (!active) return;
        if (!input.available()) {
            notice = noRecognizerNotice();
            state = VoiceTurns.State.IDLE; render(); host.voiceToast(notice);
            return;
        }
        String language = currentLanguage();
        if (language.equals(modelReadyLanguage)) { startListening(purpose); return; }
        if (modelDownloading) {
            notice = "Downloading speech model for " + language + "…";
            render();
            return;
        }
        if (modelChecking) { pendingListen = true; pendingListenFor = purpose; return; }
        modelChecking = true; pendingListen = true; pendingListenFor = purpose;
        notice = "Checking speech recognition…";
        render();
        final String lang = language;
        final int gen = modelGeneration;
        input.checkModel(lang, new VoiceIO.Input.ModelCallback() {
            public void status(int status, String message) {
                main.runOnUiThread(() -> {
                    if (gen == modelGeneration) onModelStatus(lang, status, message, false, gen);
                });
            }
        });
    }

    private void joinDownload(final String language, final int gen) {
        input.requestModel(language, new VoiceIO.Input.ModelCallback() {
            public void status(int st, String msg) {
                main.runOnUiThread(() -> {
                    if (gen == modelGeneration) onModelStatus(language, st, msg, true, gen);
                });
            }
        });
    }

    private void onModelStatus(String language, int status, String message, boolean fromDownload, int gen) {
        if (gen != modelGeneration) return;
        if (status == VoiceIO.Input.MODEL_READY) {
            modelReadyLanguage = language; modelChecking = false; modelDownloading = false;
            if (!active) return;
            notice = "";
            ListenFor purpose = pendingListenFor;
            boolean listen = pendingListen && purpose != null && !silent();
            pendingListen = false; pendingListenFor = null;
            if (listen) startListening(purpose);
            else render();
            return;
        }
        if (status == VoiceIO.Input.MODEL_NEEDS_DOWNLOAD && !fromDownload) {
            modelChecking = false; pendingListen = false; pendingListenFor = null;
            if (input instanceof SherpaRecognizer) {
                // Only the Settings Download button may start the 71 MB download.
                modelDownloading = false;
                notice = SherpaModel.missingNotice();
                if (!active) return;
                if (state == VoiceTurns.State.LISTENING) state = VoiceTurns.State.IDLE;
                render();
                host.voiceToast(notice);
                return;
            }
            notice = message;
            if (!active) return;
            render();
            if (modelDownloading) return;
            modelDownloading = true;
            joinDownload(language, gen);
            return;
        }
        if (status == VoiceIO.Input.MODEL_DOWNLOADING) {
            notice = message;
            if (fromDownload) {
                pendingListen = false; pendingListenFor = null;
                // Keep modelDownloading true until success or error.
                modelDownloading = true;
            } else {
                modelChecking = false;
                // A sherpa-onnx download started elsewhere can be joined, keeping the pending listen.
                if (input instanceof SherpaRecognizer) {
                    if (!modelDownloading) {
                        modelDownloading = true;
                        joinDownload(language, gen);
                    }
                } else {
                    pendingListen = false; pendingListenFor = null;
                }
            }
            render();
            return;
        }
        modelChecking = false; modelDownloading = false;
        pendingListen = false; pendingListenFor = null;
        notice = message == null ? (Store.RECOGNITION_SHERPA.equals(recognitionEngine)
            ? "sherpa-onnx speech recognition is unavailable." : "On-device speech recognition is unavailable.") : message;
        if (active) {
            if (state == VoiceTurns.State.LISTENING) state = VoiceTurns.State.IDLE;
            render();
            host.voiceToast(notice);
        }
    }

    void checkModelForSettings(final String language, final VoiceIO.Input.ModelCallback callback) {
        final String lang = Voice.normalizeLanguage(language);
        if (!input.available()) {
            callback.status(VoiceIO.Input.MODEL_UNSUPPORTED, noRecognizerNotice());
            return;
        }
        final int gen = modelGeneration;
        input.checkModel(lang, new VoiceIO.Input.ModelCallback() {
            public void status(final int status, final String message) {
                main.runOnUiThread(() -> {
                    if (gen != modelGeneration) return;
                    if (status == VoiceIO.Input.MODEL_READY) {
                        modelReadyLanguage = lang;
                        callback.status(status, message);
                    } else if (status == VoiceIO.Input.MODEL_NEEDS_DOWNLOAD && !(input instanceof SherpaRecognizer)) {
                        callback.status(VoiceIO.Input.MODEL_DOWNLOADING, message + " Requesting the download…");
                        input.requestModel(lang, new VoiceIO.Input.ModelCallback() {
                            public void status(final int st, final String msg) {
                                main.runOnUiThread(() -> {
                                    if (gen != modelGeneration) return;
                                    if (st == VoiceIO.Input.MODEL_READY) modelReadyLanguage = lang;
                                    callback.status(st, msg);
                                });
                            }
                        });
                    } else {
                        if (status == VoiceIO.Input.MODEL_READY) modelReadyLanguage = lang;
                        callback.status(status, message);
                    }
                });
            }
        });
    }

    // ---- listening turns ----

    private void startListening(final ListenFor purpose) {
        if (!active) return;
        if (host.phoneLocked()) { settleLocked(purpose); return; }
        output.stop();
        final int gen = ++listenGeneration;
        listenTargetId = purpose == ListenFor.CONFIRM ? confirmReadId : purpose == ListenFor.ASK ? askReadId : null;
        listening = true; listeningFor = purpose; partial = ""; notice = ""; reading = false;
        state = VoiceTurns.State.LISTENING;
        applyVoiceSettings();
        render();
        input.start(currentLanguage(), new VoiceIO.Input.Listener() {
            public void onReady() {
                if (gen != listenGeneration) return;
                partial = ""; notice = ""; render();
            }
            public void onPartial(String text) {
                if (gen != listenGeneration) return;
                partial = text == null ? "" : text;
                render();
            }
            public void onResult(String text) {
                if (gen != listenGeneration) return;
                listening = false; partial = "";
                handleHeard(purpose, text);
            }
            public void onError(int code, String message) {
                if (gen != listenGeneration) return;
                listening = false; partial = "";
                onListenError(purpose, message);
            }
            public void onLevel(float rms) {
                if (gen != listenGeneration) return;
                // The recognizer reports roughly -2 dB in a quiet room to 10 dB for close speech.
                micLevel = Math.max(0f, Math.min(1f, (rms + 2f) / 12f));
            }
        });
    }

    private void stopListening() {
        ++listenGeneration;
        listening = false; partial = "";
        listenTargetId = null;
        pendingListen = false; pendingListenFor = null;
        input.stop();
        micLevel = 0f;
    }

    private void onListenError(ListenFor purpose, String message) {
        notice = message == null || message.isEmpty() ? "Didn't catch that." : message;
        reading = false;
        if (purpose == ListenFor.CONFIRM) state = VoiceTurns.State.CONFIRMING;
        else if (purpose == ListenFor.ASK) state = VoiceTurns.State.ASKING;
        else state = VoiceTurns.State.IDLE;
        if (state != VoiceTurns.State.IDLE) notice = "Didn't catch that. " + (state == VoiceTurns.State.CONFIRMING ? "Tap Allow or Deny." : "Tap the mic to try again.");
        render();
    }

    private void handleHeard(ListenFor purpose, String text) {
        String heard = text == null ? "" : text.trim();
        if (heard.isEmpty()) { onListenError(purpose, "Didn't catch that."); return; }
        if (purpose == ListenFor.CONFIRM) {
            SessionRuntime r = host.currentRuntime();
            Confirmations.Request pending = r == null ? null : r.confirmations.pending();
            if (pending == null) { settleAfterResolution(); return; }
            if (listenTargetId == null || !listenTargetId.equals(confirmReadId)
                    || !listenTargetId.equals(pending.id)) {
                boolean tap = VoiceTurns.tapRequiredForCall(host.otherAudioPlaying(),
                    pending.tool, pending.displayArgs, pending.guarded());
                confirmTapRequired = tap; confirmVoiceAllowed = !tap;
                reading = false; state = VoiceTurns.State.CONFIRMING;
                notice = tap ? "Tap Allow or Deny" : "Tap Allow or Deny, or tap the mic";
                render(); return;
            }
            boolean tap = VoiceTurns.tapRequiredForCall(host.otherAudioPlaying(),
                pending.tool, pending.displayArgs, pending.guarded());
            confirmTapRequired = tap; confirmVoiceAllowed = !tap;
            if (!confirmVoiceAllowed || confirmTapRequired) {
                reading = false; state = VoiceTurns.State.CONFIRMING; notice = "Tap Allow or Deny"; render(); return;
            }
            VoiceCommands.Answer answer = VoiceCommands.classify(heard);
            if (answer == VoiceCommands.Answer.ALLOW || answer == VoiceCommands.Answer.DENY) {
                reading = false; state = VoiceTurns.State.THINKING; notice = "";
                if (answer == VoiceCommands.Answer.ALLOW) host.voiceAllow(pending);
                else host.voiceDeny(pending);
                return;
            }
            reading = false; state = VoiceTurns.State.CONFIRMING;
            notice = "Heard \"" + Voice.cutForSpeech(heard, 60) + "\". Tap Allow or Deny.";
            render();
            return;
        }
        if (purpose == ListenFor.ASK) {
            SessionRuntime r = host.currentRuntime();
            Ask.Request pending = r == null ? null : r.asks.pending();
            if (pending == null) { settleAfterResolution(); return; }
            if (listenTargetId == null || !listenTargetId.equals(askReadId)
                    || !listenTargetId.equals(pending.id)) {
                reading = false; state = VoiceTurns.State.ASKING;
                notice = "Tap to answer, or use the sheet";
                render(); return;
            }
            String choice = VoiceCommands.matchingChoice(heard, pending.choices);
            host.voiceAnswerAsk(pending, choice != null ? choice : heard);
            reading = false; state = VoiceTurns.State.THINKING; notice = ""; render();
            return;
        }
        if (host.submitVoicePrompt(heard)) {
            reading = false; state = VoiceTurns.State.THINKING; notice = ""; partial = ""; render();
        } else {
            state = VoiceTurns.State.IDLE; notice = "Could not send that prompt."; render();
        }
    }

    // ---- reads and replies ----

    void onTypedPrompt() {
        if (!active) return;
        launchAutoListenPending = false;
        stopListening();
        ++speechGeneration;
        output.stop();
        reading = false; state = VoiceTurns.State.THINKING; notice = ""; partial = ""; caption = "";
        render();
    }

    private String lastAssistantText(SessionRuntime runtime) {
        return runtime == null ? "" : runtime.chat.lastReplyText();
    }

    void onRunFinished(SessionRuntime runtime) {
        if (!active || runtime == null || runtime != host.currentRuntime()) return;
        if (queuedMutedRuntime == runtime) {
            if (!runtime.running && runtime.runNumber == queuedMutedRunNumber + 1) {
                ignoredRunNumber = runtime.runNumber;
            }
            queuedMutedRuntime = null; queuedMutedRunNumber = -1;
        }
        if (ignoredRunNumber >= 0 && runtime.runNumber == ignoredRunNumber) {
            ignoredRunNumber = -1;
            if (state == VoiceTurns.State.THINKING) {
                state = VoiceTurns.State.IDLE; notice = ""; reading = false;
                render();
            }
            return;
        }
        final boolean silent = silent();
        if (!VoiceTurns.readsReply(runtime.lastRunSpoken, silent)) {
            if (silent) {
                if (state == VoiceTurns.State.THINKING || state == VoiceTurns.State.SPEAKING) {
                    state = VoiceTurns.State.IDLE; notice = ""; reading = false;
                    render();
                }
            } else {
                stopListening(); ++speechGeneration; output.stop(); reading = false;
                if (state == VoiceTurns.State.THINKING || state == VoiceTurns.State.SPEAKING) state = VoiceTurns.State.IDLE;
                notice = "";
                render();
            }
            return;
        }
        String spoken = Voice.spokenText(lastAssistantText(runtime));
        if (spoken.isEmpty()) { afterSpokenReplyDone(); return; }
        caption = spoken; partial = ""; notice = ""; reading = false;
        state = VoiceTurns.State.SPEAKING;
        applyVoiceSettings();
        render();
        final int gen = ++speechGeneration;
        output.speak(spoken, ok -> main.runOnUiThread(() -> {
            if (gen != speechGeneration) return;
            if (ok) onSpeechDone();
            else onSpeechFailed();
        }));
    }

    private void onSpeechDone() {
        if (!active || left || state != VoiceTurns.State.SPEAKING) return;
        afterSpokenReplyDone();
    }

    private void onSpeechFailed() {
        if (!active || left || state != VoiceTurns.State.SPEAKING) return;
        reading = false; state = VoiceTurns.State.IDLE;
        notice = "Could not read the reply aloud.";
        render();
    }

    private void afterSpokenReplyDone() {
        if (!active || left) return;
        if (host.phoneLocked()) { settleLocked(ListenFor.PROMPT); return; }
        if (syncCurrentPrompts()) return;
        state = VoiceTurns.State.IDLE; notice = ""; reading = false;
        render();
        if (VoiceTurns.autoListensAfterReply(view)) requestListen(ListenFor.PROMPT);
    }

    void onRoutedFinished(SessionRuntime runtime, String spoken, boolean handled) {
        if (!active || runtime == null || runtime != host.currentRuntime()) return;
        if (silent()) {
            if (state == VoiceTurns.State.THINKING || state == VoiceTurns.State.SPEAKING) {
                state = VoiceTurns.State.IDLE; notice = ""; reading = false;
                render();
            }
            return;
        }
        if (VoiceTurns.keepsListeningOnRoutedResult(listening, pendingListen,
                afterPermission != null, modelDownloading)) {
            // The microphone is listening for the next command; the result is already in chat.
            return;
        }
        stopListening();
        ++speechGeneration;
        output.stop();
        reading = false;
        caption = spoken == null ? "" : spoken;
        partial = "";
        notice = "";
        if (!handled) {
            state = VoiceTurns.State.IDLE;
            notice = "Could not send that prompt.";
            render();
            return;
        }
        Store.Profile profile = host.currentProfile();
        String mode = profile == null ? Store.ROUTE_SPEAK : Store.normalizeRouteVoice(profile.routeVoice);
        final int gen = ++speechGeneration;
        if (spoken == null || spoken.trim().isEmpty()) {
            state = VoiceTurns.State.IDLE;
            render();
            return;
        }
        if (Store.ROUTE_SILENCE.equals(mode)) {
            state = VoiceTurns.State.IDLE;
            render();
            finishRoutedVoice(gen);
            return;
        }
        state = VoiceTurns.State.SPEAKING;
        applyVoiceSettings();
        render();
        if (Store.ROUTE_CHIME.equals(mode)) {
            output.chime(ok -> main.runOnUiThread(() -> finishRoutedVoice(gen)));
            return;
        }
        String said = Voice.cutForSpeech(spoken, Voice.ASK_SPEECH_MAX);
        output.speak(said, ok -> main.runOnUiThread(() -> {
            if (gen != speechGeneration) return;
            if (ok) finishRoutedVoice(gen);
            else {
                reading = false; state = VoiceTurns.State.IDLE;
                notice = "Could not read the reply aloud.";
                render();
            }
        }));
    }

    private void finishRoutedVoice(int gen) {
        if (!active || left || gen != speechGeneration) return;
        if (host.phoneLocked()) { settleLocked(ListenFor.PROMPT); return; }
        SessionRuntime runtime = host.currentRuntime();
        if (runtime != null && runtime.running) {
            state = VoiceTurns.State.IDLE; notice = ""; reading = false;
            render();
            return;
        }
        if (syncCurrentPrompts()) return;
        state = VoiceTurns.State.IDLE; notice = ""; reading = false;
        render();
        if (VoiceTurns.autoListensAfterReply(view)) requestListen(ListenFor.PROMPT);
    }

    // ---- confirmations and questions ----

    private boolean syncCurrentPrompts() {
        SessionRuntime r = host.currentRuntime();
        if (r != null && r.confirmations.hasPending()) { onConfirmation(r.confirmations.pending()); return true; }
        if (r != null && r.asks.hasPending()) { onAsk(r.asks.pending()); return true; }
        return false;
    }

    void onConfirmation(Confirmations.Request request) {
        if (request == null) {
            if (pendingListenFor == ListenFor.CONFIRM) { pendingListen = false; pendingListenFor = null; }
            if (confirmReadId == null) { return; }
            confirmReadId = null; confirmVoiceAllowed = true; confirmTapRequired = false;
            boolean wasConfirm = state == VoiceTurns.State.CONFIRMING || (state == VoiceTurns.State.LISTENING && listeningFor == ListenFor.CONFIRM);
            if (listening && listeningFor == ListenFor.CONFIRM) stopListening();
            if (wasConfirm) {
                ++speechGeneration; output.stop(); settleAfterResolution();
            } else render();
            return;
        }
        if (!active || silent()) return;
        if (request.id.equals(confirmReadId)) return;
        confirmReadId = request.id;
        confirmTapRequired = VoiceTurns.tapRequiredForCall(host.otherAudioPlaying(),
            request.tool, request.displayArgs, request.guarded());
        confirmVoiceAllowed = !confirmTapRequired;
        stopListening();
        ++speechGeneration;
        output.stop();
        String spoken = Voice.confirmSpoken(host.toolTitle(request), request.tool, request.displayArgs,
            request.guarded(), request.guardReason, request.note);
        caption = spoken; partial = ""; notice = ""; reading = true;
        state = VoiceTurns.State.CONFIRMING;
        applyVoiceSettings();
        render();
        final int gen = speechGeneration;
        final String readId = request.id;
        output.speak(spoken, ok -> main.runOnUiThread(() -> {
            if (gen != speechGeneration) return;
            if (ok) onConfirmationSpoken(readId);
            else onConfirmationNotRead(readId);
        }));
    }

    private void onConfirmationSpoken(String id) {
        if (!active || left || confirmReadId == null || !confirmReadId.equals(id)) return;
        reading = false;
        SessionRuntime r = host.currentRuntime();
        Confirmations.Request pending = r == null ? null : r.confirmations.pending();
        if (pending == null || !pending.id.equals(id)) { settleAfterResolution(); return; }
        boolean tap = VoiceTurns.tapRequiredForCall(host.otherAudioPlaying(),
            pending.tool, pending.displayArgs, pending.guarded());
        confirmTapRequired = tap;
        confirmVoiceAllowed = !tap;
        if (tap) { state = VoiceTurns.State.CONFIRMING; notice = "Tap Allow or Deny"; render(); return; }
        requestListen(ListenFor.CONFIRM);
    }

    private void onConfirmationNotRead(String id) {
        if (!active || left || confirmReadId == null || !confirmReadId.equals(id)) return;
        reading = false;
        confirmTapRequired = true; confirmVoiceAllowed = false;
        state = VoiceTurns.State.CONFIRMING; notice = "Tap Allow or Deny";
        render();
    }

    void onAsk(Ask.Request request) {
        if (request == null) {
            if (pendingListenFor == ListenFor.ASK) { pendingListen = false; pendingListenFor = null; }
            if (askReadId == null) return;
            askReadId = null;
            boolean wasAsk = state == VoiceTurns.State.ASKING || (state == VoiceTurns.State.LISTENING && listeningFor == ListenFor.ASK);
            if (listening && listeningFor == ListenFor.ASK) stopListening();
            if (wasAsk) {
                ++speechGeneration; output.stop(); settleAfterResolution();
            } else render();
            return;
        }
        if (!active || silent()) return;
        if (request.id.equals(askReadId)) return;
        askReadId = request.id;
        stopListening();
        ++speechGeneration;
        output.stop();
        caption = Voice.askSpoken(request.question, request.choices);
        partial = ""; notice = ""; reading = true;
        state = VoiceTurns.State.ASKING;
        applyVoiceSettings();
        render();
        final int gen = speechGeneration;
        final String readId = request.id;
        output.speak(caption, ok -> main.runOnUiThread(() -> {
            if (gen != speechGeneration) return;
            if (ok) onAskSpoken(readId);
            else onAskNotRead(readId);
        }));
    }

    private void onAskSpoken(String id) {
        if (!active || left || askReadId == null || !askReadId.equals(id)) return;
        reading = false;
        SessionRuntime r = host.currentRuntime();
        Ask.Request pending = r == null ? null : r.asks.pending();
        if (pending == null || !pending.id.equals(id)) { settleAfterResolution(); return; }
        requestListen(ListenFor.ASK);
    }

    private void onAskNotRead(String id) {
        if (!active || left || askReadId == null || !askReadId.equals(id)) return;
        reading = false;
        state = VoiceTurns.State.ASKING; notice = "Tap to answer, or use the sheet";
        render();
    }

    private void settleAfterResolution() {
        reading = false; partial = ""; notice = "";
        SessionRuntime r = host.currentRuntime();
        state = r != null && (r.running || r.queued) ? VoiceTurns.State.THINKING : VoiceTurns.State.IDLE;
        render();
    }

    // ---- the mic button ----

    private void listenForConfirmation(Confirmations.Request pending) {
        if (confirmReadId == null || !confirmReadId.equals(pending.id)) {
            onConfirmation(pending);
            return;
        }
        boolean tap = VoiceTurns.tapRequiredForCall(host.otherAudioPlaying(),
            pending.tool, pending.displayArgs, pending.guarded());
        confirmTapRequired = tap; confirmVoiceAllowed = !tap;
        if (tap) {
            state = VoiceTurns.State.CONFIRMING; notice = "Tap Allow or Deny"; render();
            return;
        }
        requestListen(ListenFor.CONFIRM);
    }

    private void listenForAsk(Ask.Request ask) {
        if (askReadId == null || !askReadId.equals(ask.id)) {
            onAsk(ask);
            return;
        }
        requestListen(ListenFor.ASK);
    }

    void tapMic() {
        if (!active) { openBar(); return; }
        if (state == VoiceTurns.State.LISTENING) {
            stopListening();
            reading = false; notice = "";
            SessionRuntime r = host.currentRuntime();
            if (r != null && r.confirmations.hasPending()) state = VoiceTurns.State.CONFIRMING;
            else if (r != null && r.asks.hasPending()) state = VoiceTurns.State.ASKING;
            else state = VoiceTurns.State.IDLE;
            render();
            return;
        }
        if (state == VoiceTurns.State.THINKING || state == VoiceTurns.State.SPEAKING) {
            stopListening();
            ++speechGeneration;
            output.stop();
            reading = false; notice = "";
            SessionRuntime r = host.currentRuntime();
            if (r != null && (r.running || r.queued)) ignoredRunNumber = r.runNumber;
            host.interruptVoiceReply();
            SessionRuntime after = host.currentRuntime();
            Confirmations.Request pending = after == null ? null : after.confirmations.pending();
            Ask.Request ask = after == null ? null : after.asks.pending();
            left = false;
            if (pending != null) listenForConfirmation(pending);
            else if (ask != null) listenForAsk(ask);
            else requestListen(ListenFor.PROMPT);
            return;
        }
        left = false; notice = "";
        SessionRuntime r = host.currentRuntime();
        Confirmations.Request pending = r == null ? null : r.confirmations.pending();
        Ask.Request ask = r == null ? null : r.asks.pending();
        if (pending != null) {
            if (confirmReadId == null || !confirmReadId.equals(pending.id)) {
                onConfirmation(pending);
            } else {
                boolean tap = VoiceTurns.tapRequiredForCall(host.otherAudioPlaying(),
                    pending.tool, pending.displayArgs, pending.guarded());
                confirmTapRequired = tap; confirmVoiceAllowed = !tap;
                if (tap) {
                    state = VoiceTurns.State.CONFIRMING; notice = "Tap Allow or Deny"; render();
                    host.voiceToast("Tap Allow or Deny for this confirmation.");
                } else requestListen(ListenFor.CONFIRM);
            }
        } else if (ask != null) listenForAsk(ask);
        else requestListen(ListenFor.PROMPT);
    }
}
