package nl.fiechtor.agent;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.service.voice.VoiceInteractionSession;
import android.view.Gravity;
import android.view.View;
import android.widget.*;

// The assistant's bottom sheet over the open app: one spoken command, its reply, and any
// confirmation or question the run asks. Dismissing it stops listening and speaking only.
final class AssistantSession extends VoiceInteractionSession implements SessionManager.Observer {
    static final String PREFS = "agentlab", KEY_PROFILE = "assistant_profile";
    private static final String KEY_LAST_PROFILE = "assistant_last_profile",
        KEY_LAST_PATH = "assistant_last_path", KEY_LAST_AT = "assistant_last_at";
    private static final long READY_WAIT_MS = 30000L;
    private int WHITE, MUTED, PANEL, LINE, GREEN, INK, PRIMARY;

    private final Context context;
    private final SessionManager manager = SessionManager.INSTANCE;
    private final Handler main = new Handler(Looper.getMainLooper());
    private TextView heardView, replyView, noticeView;
    private LinearLayout choices;
    private SessionRuntime runtime;
    private Store.Profile profile;
    private VoiceIO.Input input;
    private String inputEngine = "";
    private VoiceIO.Output output;
    private LockedListen locked;
    private boolean shown, awaiting;
    private String waitingText, promptId;
    // Callbacks of an earlier invocation or an earlier listen are ignored.
    private int generation, listenGeneration;

    AssistantSession(Context context) {
        super(context);
        this.context = context;
    }

    @Override public View onCreateContentView() {
        Palette colors = Palette.of(context.getResources().getConfiguration());
        WHITE = colors.fg; MUTED = colors.muted; PANEL = colors.panel; LINE = colors.line;
        GREEN = colors.green; INK = colors.ink; PRIMARY = colors.primary;
        FrameLayout root = new FrameLayout(context);
        root.setOnClickListener(v -> hide());
        // Keep the sheet above the navigation bar.
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            v.setPadding(0, 0, 0, insets.getSystemWindowInsetBottom());
            return insets;
        });
        LinearLayout sheet = new LinearLayout(context);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setClickable(true);
        sheet.setPadding(dp(20), dp(16), dp(20), dp(24));
        sheet.setBackground(shape(PANEL, LINE, 16));
        heardView = text(14, MUTED);
        replyView = text(17, WHITE);
        noticeView = text(13, GREEN);
        choices = new LinearLayout(context);
        choices.setOrientation(LinearLayout.VERTICAL);
        ScrollView scroll = new ScrollView(context) {
            @Override protected void onMeasure(int w, int h) {
                super.onMeasure(w, MeasureSpec.makeMeasureSpec(dp(240), MeasureSpec.AT_MOST));
            }
        };
        scroll.addView(replyView);
        sheet.addView(noticeView);
        sheet.addView(heardView);
        sheet.addView(scroll);
        sheet.addView(choices);
        LinearLayout actions = new LinearLayout(context);
        actions.addView(button("Speak", this::speakAgain));
        actions.addView(button("Open chat", this::openChat));
        sheet.addView(actions);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        lp.setMargins(dp(8), dp(8), dp(8), dp(8));
        root.addView(sheet, lp);
        return root;
    }

    @Override public void onShow(Bundle args, int showFlags) {
        super.onShow(args, showFlags);
        end();
        shown = true;
        final int gen = ++generation;
        show("", "", "Starting…");
        new Thread(() -> {
            boolean ok = manager.ensureStore(context.getApplicationContext());
            main.post(() -> { if (shown && gen == generation) begin(ok); });
        }, "assistant-load").start();
    }

    @Override public void onHide() {
        end();
        super.onHide();
    }

    @Override public void onLockscreenShown() {
        super.onLockscreenShown();
        if (runtime != null) hide();
    }

    private void begin(boolean loaded) {
        if (!loaded) { show("", "", "Open Agent Lab first."); return; }
        SharedPreferences prefs = prefs();
        profile = manager.store.findProfile(prefs.getString(KEY_PROFILE, ""));
        if (profile == null) { show("", "", "Pick the assistant's profile in Agent Lab's Settings."); return; }
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            show("", "", "Allow the microphone in Agent Lab first.");
            return;
        }
        AssistantPolicy.Start start = AssistantPolicy.start(manager.phoneLockedNow(),
            WakeService.loadStore(context).hasSpeakerProfile());
        if (start == AssistantPolicy.Start.LOCKED_NEEDS_UNLOCK) { say(AssistantPolicy.NEEDS_UNLOCK); return; }
        if (start == AssistantPolicy.Start.LOCKED_LISTEN) { listenLocked(); return; }
        String path = prefs.getString(KEY_LAST_PATH, null);
        boolean continues = AssistantPolicy.continues(prefs.getString(KEY_LAST_PROFILE, null), path,
            prefs.getLong(KEY_LAST_AT, 0), profile.id, System.currentTimeMillis());
        runtime = continues ? manager.openExisting(profile.id, path) : manager.openNew(profile.id);
        if (runtime == null) { show("", "", "Could not start " + profile.name + ". Open Agent Lab to check it."); return; }
        manager.attachObserver(this);
        manager.setAssistantLooking(runtime);
        listen(Listen.COMMAND);
    }

    // ---- the locked phone: nothing opens a chat or reaches its LLM from here ----

    private void listenLocked() {
        show("", "", "Listening… (locked: home commands only)");
        final int gen = generation;
        String engine = manager.store == null ? Store.RECOGNITION_ANDROID : manager.store.recognitionEngine;
        locked = new LockedListen(context, engine, (speaker, command, heardSpeech, notice) -> {
            if (!shown || gen != generation) return;
            locked = null;
            if (notice != null) { show("", "", notice); return; }
            if (!heardSpeech) { show("", "", "Didn't catch that."); return; }
            if (speaker != SpeakerFacts.Fact.MATCH) { say(AssistantPolicy.NEEDS_UNLOCK); return; }
            if (!AssistantPolicy.lockedMayRun(speaker, command)) { show("", "", "Didn't catch that."); return; }
            show(command, "", "Sent. Only home commands run while locked.");
            // The wake command path: routed only, saved nowhere, and it speaks its own result.
            manager.wakeCommand(context, profile.id, command, new WakeGuard.Facts(true,
                WakeGuard.Speaker.MATCH, manager::phoneLockedNow));
        });
        locked.start();
    }

    // ---- listening ----

    private enum Listen { COMMAND, CONFIRM, ASK }

    private void speakAgain() {
        if (!shown) return;
        if (runtime == null) { if (locked == null) onShow(null, 0); return; }
        if (output != null) output.stop();
        Ask.Request ask = runtime.asks.pending();
        listen(runtime.confirmations.pending() != null ? Listen.CONFIRM : ask != null ? Listen.ASK : Listen.COMMAND);
    }

    private void listen(Listen kind) {
        stopListening();
        String engine = manager.store == null ? Store.RECOGNITION_ANDROID : manager.store.recognitionEngine;
        if (input != null && !engine.equals(inputEngine)) { input.destroy(); input = null; }
        if (input == null) { input = SpeechInputs.recognizer(context, engine); inputEngine = engine; }
        if (!input.available()) {
            notice(Store.RECOGNITION_SHERPA.equals(engine)
                ? "sherpa-onnx speech recognition is not available."
                : "On-device speech recognition is not available.");
            return;
        }
        final int gen = ++listenGeneration;
        notice("Listening…");
        input.start(Voice.normalizeLanguage(profile.voiceLanguage), new VoiceIO.Input.Listener() {
            public void onReady() {}
            public void onPartial(String text) { if (gen == listenGeneration) heardView.setText(text); }
            public void onResult(String text) { if (gen == listenGeneration) heard(kind, text); }
            public void onError(int code, String message) { if (gen == listenGeneration) notice(message); }
            public void onLevel(float rms) {}
        });
    }

    private void stopListening() {
        listenGeneration++;
        if (input != null) input.stop();
    }

    private void heard(Listen kind, String text) {
        if (runtime == null || runtime.closed || text.trim().isEmpty()) { notice("Didn't catch that."); return; }
        heardView.setText(text);
        if (manager.phoneLockedNow()) { say(AssistantPolicy.NEEDS_UNLOCK); return; }
        if (kind == Listen.CONFIRM) {
            Confirmations.Request pending = runtime.confirmations.pending();
            if (pending == null || !pending.id.equals(promptId)) return;
            VoiceCommands.Answer answer = VoiceCommands.classify(text);
            if (answer == VoiceCommands.Answer.ALLOW) runtime.confirmations.allowOnce();
            else if (answer == VoiceCommands.Answer.DENY) runtime.confirmations.deny("Denied by voice");
            else notice("Say yes or no, or tap.");
            return;
        }
        if (kind == Listen.ASK) {
            Ask.Request pending = runtime.asks.pending();
            if (pending == null || !pending.id.equals(promptId)) return;
            String choice = VoiceCommands.matchingChoice(text, pending.choices);
            runtime.asks.answer(choice != null ? choice : text);
            return;
        }
        replyView.setText("");
        waitingText = text;
        notice("Working…");
        final int gen = generation;
        main.postDelayed(() -> {
            if (gen == generation && waitingText != null) {
                waitingText = null;
                notice("The agent did not start. Open the chat to see why.");
            }
        }, READY_WAIT_MS);
        sendWaiting();
    }

    private void sendWaiting() {
        if (waitingText == null || runtime == null || runtime.closed || !runtime.ready) return;
        String text = waitingText;
        waitingText = null;
        if (manager.phoneLockedNow()) { say(AssistantPolicy.NEEDS_UNLOCK); return; }
        if (runtime.running || runtime.queued) { notice("Still working on the last one. Try again in a moment."); return; }
        awaiting = true;
        if (!manager.routeSpokenIfEnabled(runtime, text, true)) manager.submitPrompt(runtime, text, true);
    }

    // ---- the run ----

    private boolean mine(SessionRuntime r) { return shown && r != null && r == runtime; }

    @Override public void runtimeChanged(SessionRuntime r) {
        if (!mine(r)) return;
        sendWaiting();
        remember();
        syncPrompt();
        if (awaiting && promptId == null) {
            String reply = Voice.spokenText(r.chat.lastReplyText());
            if (r.running && !reply.isEmpty()) replyView.setText(reply);
        }
    }

    @Override public void runtimeDelta(SessionRuntime r) { runtimeChanged(r); }

    @Override public void sessionsChanged() { if (shown && runtime != null) sendWaiting(); }

    @Override public void runSettled(SessionRuntime r) {
        if (!mine(r) || !awaiting) return;
        awaiting = false;
        remember();
        if (r.lastRunFailed) { notice("That run failed. Open the chat to see why."); return; }
        String reply = Voice.spokenText(r.chat.lastReplyText());
        replyView.setText(reply);
        notice("");
        speak(reply);
    }

    @Override public void routedFinished(SessionRuntime r, String spoken, boolean handled) {
        if (!mine(r)) return;
        awaiting = false;
        remember();
        if (!handled) { notice("Could not send that."); return; }
        String said = spoken == null ? "" : spoken;
        replyView.setText(said);
        notice("");
        String mode = Store.normalizeRouteVoice(profile.routeVoice);
        if (Store.ROUTE_CHIME.equals(mode)) speaker().chime(ok -> {});
        else if (!Store.ROUTE_SILENCE.equals(mode)) speak(said);
    }

    // Shows the pending confirmation or question once, reads it and listens for the answer.
    private void syncPrompt() {
        Confirmations.Request confirm = runtime.confirmations.pending();
        Ask.Request ask = confirm == null ? runtime.asks.pending() : null;
        String id = confirm != null ? confirm.id : ask != null ? ask.id : null;
        if (id == null ? promptId == null : id.equals(promptId)) return;
        promptId = id;
        choices.removeAllViews();
        stopListening();
        if (output != null) output.stop();
        if (id == null) { notice("Working…"); return; }
        String question;
        boolean voiceAnswer = true;
        if (confirm != null) {
            question = Voice.confirmSpoken(confirm.tool, confirm.tool, confirm.displayArgs,
                confirm.guarded(), confirm.guardReason, confirm.note);
            final long shownAt = android.os.SystemClock.elapsedRealtime();
            voiceAnswer = !VoiceTurns.tapRequiredForCall(AppAudio.speakingNow(), confirm.tool,
                confirm.displayArgs, confirm.guarded());
            choices.addView(button("Allow once", () -> {
                if (Confirmations.takesTaps(shownAt, android.os.SystemClock.elapsedRealtime())) runtime.confirmations.allowOnce();
            }));
            choices.addView(button("Deny", () -> runtime.confirmations.deny("Denied")));
        } else {
            question = Voice.askSpoken(ask.question, ask.choices);
            for (String choice : ask.choices) choices.addView(button(choice, () -> runtime.asks.answer(choice)));
        }
        replyView.setText(question);
        notice(voiceAnswer ? "" : "Tap Allow or Deny.");
        final boolean listens = voiceAnswer;
        final Listen kind = confirm != null ? Listen.CONFIRM : Listen.ASK;
        final int gen = generation;
        speaker().speak(question, ok -> main.post(() -> {
            if (ok && listens && shown && gen == generation && id.equals(promptId)) listen(kind);
        }));
    }

    // ---- output, leaving ----

    private VoiceIO.Output speaker() {
        if (output == null) {
            output = new AndroidSpeaker(context);
            output.setEngine(manager.store.speechEngine);
        }
        output.setLanguageVoice(profile.voiceLanguage, profile.voiceName);
        return output;
    }

    private void speak(String text) {
        if (text == null || text.isEmpty() || manager.phoneLockedNow()) return;
        stopListening();
        speaker().speak(Voice.cutForSpeech(text, Voice.ASK_SPEECH_MAX), ok -> {});
    }

    // A refusal is shown and spoken without any of the chat.
    private void say(String text) {
        show("", "", text);
        if (profile == null) return;
        speaker().speak(text, ok -> {});
    }

    private void openChat() {
        Intent intent = new Intent(context, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (runtime != null) {
            intent.putExtra(MainActivity.EXTRA_PROFILE_ID, runtime.profileId);
            if (runtime.sessionPath != null) intent.putExtra(MainActivity.EXTRA_SESSION_PATH, runtime.sessionPath);
            intent.putExtra(Launch.EXTRA_TOKEN, LaunchAuth.token(context));
        }
        context.startActivity(intent);
        hide();
    }

    private void remember() {
        if (runtime == null || runtime.sessionPath == null) return;
        prefs().edit().putString(KEY_LAST_PROFILE, runtime.profileId).putString(KEY_LAST_PATH, runtime.sessionPath)
            .putLong(KEY_LAST_AT, System.currentTimeMillis()).apply();
    }

    private void end() {
        if (!shown) return;
        remember();
        shown = false;
        generation++;
        if (locked != null) locked.cancel();
        locked = null;
        stopListening();
        if (input != null) input.destroy();
        input = null;
        inputEngine = "";
        if (output != null) output.shutdown();
        output = null;
        manager.detachObserver(this);
        manager.setAssistantLooking(null);
        runtime = null;
        awaiting = false;
        waitingText = null;
        promptId = null;
        if (choices != null) choices.removeAllViews();
    }

    @Override public void onDestroy() {
        end();
        super.onDestroy();
    }

    // ---- views ----

    private SharedPreferences prefs() { return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE); }

    private void show(String heard, String reply, String notice) {
        if (heardView == null) return;
        heardView.setText(heard);
        replyView.setText(reply);
        notice(notice);
    }

    private void notice(String text) { if (noticeView != null) noticeView.setText(text); }

    private int dp(int value) { return Math.round(value * context.getResources().getDisplayMetrics().density); }

    private TextView text(int size, int color) {
        TextView view = new TextView(context);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setPadding(0, dp(3), 0, dp(3));
        return view;
    }

    private GradientDrawable shape(int fill, int line, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setStroke(dp(1), line);
        d.setCornerRadius(dp(radius));
        return d;
    }

    private View button(String label, Runnable action) {
        TextView view = text(15, INK);
        view.setText(label);
        view.setGravity(Gravity.CENTER);
        view.setPadding(dp(16), dp(11), dp(16), dp(11));
        view.setBackground(shape(PRIMARY, PRIMARY, 8));
        view.setOnClickListener(v -> action.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.setMargins(0, dp(10), dp(10), 0);
        view.setLayoutParams(lp);
        return view;
    }
}
