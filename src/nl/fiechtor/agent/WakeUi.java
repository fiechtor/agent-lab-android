package nl.fiechtor.agent;

import android.Manifest;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.*;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.DateFormat;
import java.util.*;

// Wake word settings in the app's Settings screen: arm/disarm and status, wake words and
// editor, listening conditions and permissions, personalisation evaluation, voice training,
// and diagnostics. Audio and the wake service live in their own classes.
final class WakeUi {
    private static final int REQ_PERMISSION = 0x5741, REQ_EXPORT = 0x5742;
    private final MainActivity app;
    private WakePersonalization personalization;
    private WakeSpeaker speaker;
    private final Handler main = new Handler(Looper.getMainLooper());
    private int pollToken;
    private Runnable pollTask;
    private Runnable pendingPermissionAction;
    private String[] pendingPermissions;
    private final Set<String> permanentlyDeniedPermissions = new HashSet<>();
    private Runnable refreshListeningUi;
    // What the evaluation and diagnostics choosers are set to; kept across redraws.
    private String evalLabel = "positive", evalSpeaker = "self";

    // Main Wake words section status views.
    private TextView wakePill, wakeHeadline, wakeDetail, wakePermissions, wakeArmButton;
    // Editor personalisation views.
    private WakeStore.WakeWord editorWord;
    private TextView persSummary, persMeterText, persMessage, evalResult, evalTotals, evalLatency, errorView;
    private ProgressBar persMeter;
    private boolean evalPending;
    // Voice views.
    private TextView voiceStatus, voiceProfileInfo, voicePrompt, voiceMeterText, voiceMessage, voiceResult, voiceCounts;
    private TextView voiceRecordButton, voiceResetButton, voiceTestButton;
    private ProgressBar voiceMeter;
    private boolean voiceOwnerLabel = true;
    // Diagnostics views.
    private LinearLayout diagnosticsList;
    private TextView diagnosticsSummary;
    private String missedPhrase = "";
    private String diagnosticsSignature = "";

    WakeUi(MainActivity app) { this.app = app; }

    private SettingsUi ui() { return app.settingsUi; }

    // The wake screen on show: "settings" is the Voice & wake words category.
    private String currentPage() {
        if (!app.inSettings()) return "";
        String top = ui().top();
        if (top.equals("category:" + SettingsSearch.VOICE)) return "settings";
        if (!top.startsWith("wake:")) return "";
        String name = top.substring(5);
        if (name.equals("words") || name.equals("listening") || name.equals("diagnostics") || name.equals("clips")) return name;
        return name.equals("training") ? "voice" : "editor";
    }

    String title(String key) {
        switch (key.substring(5)) {
            case "words": return "Wake words";
            case "listening": return "Listening conditions";
            case "training": return "Voice training";
            case "diagnostics": return "Wake diagnostics";
            case "clips": return "Training clips";
            case "new": return "New wake word";
            default: return "Edit wake word";
        }
    }

    void draw(String key, LinearLayout form) {
        stopPolling();
        refreshListeningUi = null;
        ensureControllers();
        switch (key.substring(5)) {
            case "words": words(form); break;
            case "listening": listening(form); break;
            case "training": training(form); break;
            case "diagnostics": diagnostics(form); break;
            case "clips": clips(form); break;
            case "new": editor(form, null); break;
            default: editor(form, key.substring(5));
        }
    }

    // Activity field initializers run before attach, so controllers that call
    // getApplicationContext() are created on the first screen instead.
    private void ensureControllers() {
        if (personalization == null) personalization = new WakePersonalization(app);
        if (speaker == null) speaker = new WakeSpeaker(app);
    }

    private static String message(Throwable e) {
        String m = e == null ? null : e.getMessage();
        return m == null || m.trim().isEmpty() ? "The change could not be saved." : m;
    }

    private boolean running() { return WakeControl.isRunning(); }

    private boolean has(String permission) {
        return app.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean canEdit() {
        if (!running()) return true;
        app.toast("Stop listening before changing wake settings.");
        return false;
    }

    private void startPolling(final Runnable task) {
        stopPolling();
        final int token = ++pollToken;
        final android.view.View screen = app.frame;
        pollTask = new Runnable() {
            public void run() {
                if (token != pollToken || app.isDestroyed() || app.frame != screen) return;
                try { task.run(); } catch (RuntimeException ignored) {}
                main.postDelayed(this, 700);
            }
        };
        main.postDelayed(pollTask, 700);
    }

    private void stopPolling() {
        pollToken++;
        if (pollTask != null) main.removeCallbacks(pollTask);
        pollTask = null;
    }

    void onPause() {
        stopPolling();
        if (personalization != null) personalization.cancel();
        if (speaker != null) speaker.cancel();
    }

    void onResume() {
        String page = currentPage();
        if ("listening".equals(page)) refreshListening();
        if ("diagnostics".equals(page)) { refreshDiagnostics(); startPolling(this::refreshDiagnostics); }
        if ("voice".equals(page)) { ensureControllers(); refreshVoice(); startPolling(this::refreshVoice); }
        if ("editor".equals(page)) { ensureControllers(); refreshPersonalization(); startPolling(this::refreshPersonalization); }
        if ("settings".equals(page)) { refreshWakeStatus(); startPolling(this::refreshWakeStatus); }
        else refreshWakeStatus();
    }

    void destroy() {
        stopPolling();
        refreshListeningUi = null;
        pendingPermissionAction = null;
        pendingPermissions = null;
        if (personalization != null) personalization.cancel();
        if (speaker != null) {
            speaker.cancel();
            try { speaker.close(); } catch (RuntimeException ignored) {}
        }
    }

    private void refreshListening() {
        // A redraw, so that rows that depend on a permission appear.
        if ("listening".equals(currentPage())) ui().refresh();
    }

    private void refreshCurrentPage() {
        String page = currentPage();
        if ("listening".equals(page)) refreshListening();
        else if ("voice".equals(page)) { ensureControllers(); refreshVoice(); }
        else if ("editor".equals(page)) { ensureControllers(); refreshPersonalization(); }
        else if ("diagnostics".equals(page)) refreshDiagnostics();
        else refreshWakeStatus();
    }

    private void openAppSettings() {
        try {
            app.startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                android.net.Uri.parse("package:" + app.getPackageName())));
        } catch (RuntimeException e) { app.toast("Settings could not be opened."); }
    }

    private void openLocationSettings() {
        try { app.startActivity(WakeControl.locationSettingsIntent()); }
        catch (RuntimeException e) { app.toast("Settings could not be opened."); }
    }

    private void openOverlaySettings() {
        try { app.startActivity(WakeControl.overlayIntent(app)); }
        catch (RuntimeException e) { app.toast("Settings could not be opened."); }
    }

    private void showPreciseLocationSettingsDialog() {
        app.sheet(new AlertDialog.Builder(app).setTitle("Precise location needed")
            .setMessage(WakeUiModel.APPROXIMATE_LOCATION_EXPLANATION)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Open settings", (d, w) -> openAppSettings()));
    }

    private void showPermanentDenialDialog(String[] permissions) {
        app.sheet(new AlertDialog.Builder(app).setTitle("Permission needed")
            .setMessage(WakeUiModel.permanentDenialMessage(permissions))
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Open settings", (d, w) -> openAppSettings()));
    }

    // ---- the wake rows of the Voice & wake words category ----

    void settingsSection(LinearLayout form) {
        stopPolling();
        ensureControllers();
        ui().section(form, "Wake words");
        ui().note(form, "Say a phrase to open a profile.",
            "On-device wake words open Agent Lab profiles, by voice or text. The microphone is released before the profile opens. Only Agent Lab profiles are launched; other apps are not routing targets.\n\n"
            + WakeUiModel.SELF_NOTE);
        ui().warn(form, WakeUiModel.MIGRATION_NOTE, app.AMBER);
        LinearLayout status = app.card();
        status.setClickable(false);
        LinearLayout top = app.row();
        wakePill = app.text("", 11, app.MUTED, true);
        top.addView(wakePill);
        app.expand(top, new View(app));
        wakeHeadline = app.text("", 16, app.FG, true);
        status.addView(top); app.space(status, 4); status.addView(wakeHeadline);
        app.space(status, 4);
        wakeDetail = app.text("", 12, app.MUTED, false); wakeDetail.setLineSpacing(app.dp(2), 1f); status.addView(wakeDetail);
        app.space(status, 4);
        wakePermissions = app.text("", 12, app.AMBER, false); wakePermissions.setLineSpacing(app.dp(2), 1f); status.addView(wakePermissions);
        app.space(status, 8);
        wakeArmButton = app.button("Start listening", true, this::toggleArm);
        status.addView(wakeArmButton);
        ui().add(form, status);

        final List<WakeStore.WakeWord> words = WakeControl.loadStore(app).wakeWords();
        ui().link(form, "Wake words", SettingsSearch.count(words.size(), "wake word"), () -> ui().open("wake:words"));
        ui().link(form, "Listening conditions", "When the microphone may listen, and permissions", () -> ui().open("wake:listening"));
        ui().link(form, "Voice training", "Recognise your own voice", () -> ui().open("wake:training"));
        ui().link(form, "Wake diagnostics", "Event log and test mode", () -> ui().open("wake:diagnostics"));
        ui().link(form, "Training clips", "Save and label recordings, add them to your voice", () -> ui().open("wake:clips"));
        ui().warn(form, WakeUiModel.LOCKED_PHONE_NOTE, app.AMBER);
        refreshWakeStatus();
        startPolling(this::refreshWakeStatus);
    }

    private void refreshWakeStatus() {
        if (wakeHeadline == null) return;
        boolean running = running();
        WakeStore store = WakeControl.loadStore(app);
        int count = store.wakeWords().size();
        wakePill.setText(WakeUiModel.armPill(running, WakeControl.status()));
        wakePill.setTextColor(running ? app.GREEN : app.MUTED);
        wakeHeadline.setText(WakeUiModel.armHeadline(running, store.settings().enabled, WakeControl.status()));
        wakeDetail.setText(WakeUiModel.armDetail(running, store.settings().testMode, WakeControl.contextState(), count));
        String missing = WakeUiModel.missingPermissionsSummary(WakeControl.missingPermissions(app));
        if (store.settings().wifi && !ContextMonitor.locationOn(app))
            missing += "\nLocation services are off (needed for Wi-Fi listening).";
        if (store.wakeWords().isEmpty()) missing += "\nAdd a wake word first.";
        if (WakeControl.needsOverlay(app)) missing += "\nDisplay over other apps is off.";
        wakePermissions.setText(missing);
        wakePermissions.setTextColor(WakeControl.missingPermissions(app).length == 0 && !WakeControl.needsOverlay(app) ? app.GREEN : app.AMBER);
        wakeArmButton.setText(WakeUiModel.armButton(running));
    }

    private void toggleArm() {
        if (running()) {
            WakeControl.stop(app);
            app.toast("Stopped listening.");
            refreshWakeStatus();
            return;
        }
        continueStart();
    }

    private void continueStart() {
        if (running()) { refreshWakeStatus(); return; }
        WakeStore store = WakeControl.loadStore(app);
        WakeStore.Settings s = store.settings();
        if (store.wakeWords().isEmpty()) { app.toast("Add a wake word first."); return; }
        String problem = WakeStore.settingsProblem(s);
        if (problem != null) { app.alert("Cannot start listening", problem); return; }
        if (!has(Manifest.permission.RECORD_AUDIO)) {
            askPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, "Microphone",
                WakeUiModel.MIC_EXPLANATION, this::continueStart);
            return;
        }
        if (Build.VERSION.SDK_INT >= 33 && !has(Manifest.permission.POST_NOTIFICATIONS)) {
            askPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, "Notifications",
                WakeUiModel.NOTIFICATION_EXPLANATION, this::continueStart);
            return;
        }
        if (s.bluetooth && Build.VERSION.SDK_INT >= 31 && !has(Manifest.permission.BLUETOOTH_CONNECT)) {
            askPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT}, "Nearby devices",
                WakeUiModel.BLUETOOTH_EXPLANATION, this::continueStart);
            return;
        }
        if (s.wifi && !has(Manifest.permission.ACCESS_FINE_LOCATION)) {
            if (has(Manifest.permission.ACCESS_COARSE_LOCATION)
                    || permanentlyDeniedPermissions.contains(Manifest.permission.ACCESS_FINE_LOCATION)) {
                showPreciseLocationSettingsDialog();
                return;
            }
            askPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION},
                "Precise location", WakeUiModel.LOCATION_EXPLANATION, this::continueStart);
            return;
        }
        if (s.wifi && !ContextMonitor.locationOn(app)) {
            app.sheet(new AlertDialog.Builder(app).setTitle("Location services")
                .setMessage(WakeUiModel.LOCATION_SERVICES_EXPLANATION)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Open settings", (d, w) -> app.startActivity(WakeControl.locationSettingsIntent())));
            return;
        }
        if (!WakeControl.start(app)) {
            String why = WakeControl.startProblem(app);
            app.alert("Cannot start listening", why == null ? "The wake service could not start." : why);
        } else app.toast("Listening.");
        refreshWakeStatus();
    }

    private void askPermissions(String[] permissions, String title, String explanation, Runnable after) {
        boolean granted = true;
        for (String p : permissions) if (!has(p)) granted = false;
        if (granted) {
            pendingPermissionAction = null;
            pendingPermissions = null;
            after.run();
            return;
        }
        pendingPermissionAction = after;
        pendingPermissions = permissions;
        app.sheet(new AlertDialog.Builder(app).setTitle(title)
            .setMessage(explanation)
            .setNegativeButton("Not now", (d, w) -> { pendingPermissionAction = null; pendingPermissions = null; })
            .setPositiveButton("Continue", (d, w) -> {
                try { app.requestPermissions(permissions, REQ_PERMISSION); }
                catch (RuntimeException e) {
                    pendingPermissionAction = null; pendingPermissions = null;
                    app.toast("Permission request failed.");
                }
            }));
    }

    private static boolean allGranted(int[] results) {
        if (results == null || results.length == 0) return false;
        for (int r : results) if (r != PackageManager.PERMISSION_GRANTED) return false;
        return true;
    }

    boolean onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        if (requestCode != REQ_PERMISSION) return false;
        Runnable next = pendingPermissionAction;
        String[] pending = pendingPermissions;
        pendingPermissionAction = null;
        pendingPermissions = null;
        String[] requested = permissions != null && permissions.length > 0 ? permissions : pending;
        if (requested == null || requested.length == 0 || grantResults == null || grantResults.length == 0) {
            refreshCurrentPage();
            return true;
        }
        if (allGranted(grantResults)) {
            for (String p : requested) permanentlyDeniedPermissions.remove(p);
            if (next != null) next.run();
            refreshCurrentPage();
            return true;
        }
        boolean permanent = false;
        for (int i = 0; i < requested.length; i++) {
            String permission = requested[i];
            if (permission == null) continue;
            if (i < grantResults.length && grantResults[i] == PackageManager.PERMISSION_GRANTED) {
                permanentlyDeniedPermissions.remove(permission);
            } else if (!app.shouldShowRequestPermissionRationale(permission)) {
                permanentlyDeniedPermissions.add(permission);
                permanent = true;
            } else {
                permanentlyDeniedPermissions.remove(permission);
            }
        }
        boolean requestedPrecise = false;
        for (String permission : requested) if (Manifest.permission.ACCESS_FINE_LOCATION.equals(permission)) requestedPrecise = true;
        boolean approximateOnly = requestedPrecise
            && has(Manifest.permission.ACCESS_COARSE_LOCATION) && !has(Manifest.permission.ACCESS_FINE_LOCATION);
        refreshCurrentPage();
        if (approximateOnly) showPreciseLocationSettingsDialog();
        else if (permanent) showPermanentDenialDialog(requested);
        else app.toast("Permission is required for that wake feature.");
        return true;
    }

    // ---- Wake words list ----

    private void words(LinearLayout form) {
        List<WakeStore.WakeWord> words = WakeControl.loadStore(app).wakeWords();
        ui().note(form, "A match opens the selected profile.",
            "Wake words listen on this phone. A match opens the selected Agent Lab profile with the selected voice or text view.");
        if (running()) ui().warn(form, "Stop listening to change wake words.", app.AMBER);
        if (words.isEmpty())
            ui().warn(form, "No wake words yet. Add one to choose a phrase and an Agent Lab profile.", app.MUTED);
        for (final WakeStore.WakeWord w : words) {
            String profile = WakeUiModel.profileLabel(app.store, w);
            boolean missing = WakeStore.PROFILE_MISSING.equals(profile);
            SettingsDraft.Part part = ui().draft().find("wake", w.id);
            ui().link(form, w.phrase == null || w.phrase.trim().isEmpty() ? "Unnamed wake word" : w.phrase,
                WakeUiModel.wordSubtitle(app.store, w) + "\n" + (missing ? "Choose an Agent Lab profile" : WakeUiModel.wordBadges(w))
                    + (part != null && part.changes() > 0 ? " · unsaved changes" : ""),
                missing ? app.RED : app.MUTED, () -> { if (canEdit()) ui().open("wake:" + w.id); });
        }
        SettingsDraft.Part unsaved = ui().draft().find("wake", "new");
        if (unsaved != null && unsaved.changes() > 0)
            ui().link(form, "New wake word", "Not saved yet", app.AMBER, () -> { if (canEdit()) ui().open("wake:new"); });
        ui().button(form, "Add wake word", () -> { if (canEdit()) ui().open("wake:new"); });
        ui().warn(form, WakeUiModel.LOCKED_PHONE_NOTE, app.AMBER);
    }

    private void deleteWord(final WakeStore.WakeWord word) {
        app.confirm("Delete wake word?", "\"" + (word.phrase == null ? "Wake word" : word.phrase)
            + "\" and its personalization examples are removed from this device.", () -> {
            boolean ok = WakeControl.loadStore(app).removeWakeWord(word.id);
            app.toast(ok ? "Wake word deleted." : "That wake word was already gone.");
            ui().draft().remove("wake", word.id);
            ui().open("wake:words");
        });
    }

    private void testLaunch(WakeStore.WakeWord word) {
        if (!canEdit()) return;
        WakeStore store = WakeControl.loadStore(app);
        if (WakeStore.profileMissing(app.store, word)) {
            store.addDiagnostic("launch", "Test launch: " + WakeStore.PROFILE_MISSING, word.phrase, null, null);
            app.toast(WakeStore.PROFILE_MISSING);
            return;
        }
        try {
            Intent intent = AndroidWakeSink.launchIntent(app, word, word.prompt == null || word.prompt.trim().isEmpty() ? null : word.prompt, SpeakerFacts.Fact.NOT_TRAINED, false);
            app.startActivity(intent);
            store.addDiagnostic("launch", "Test launch requested · no listening", word.phrase, null, null);
        } catch (RuntimeException e) {
            store.addDiagnostic("launch", "Test launch failed: " + message(e), word.phrase, null, null);
            app.toast("Test launch failed");
        }
    }

    // ---- Wake word editor ----

    private static final String[] WORD_FIELDS = {"phrase", "variants", "aliases", "prompt", "profile", "mode", "speaker", "personal"};

    private SettingsDraft.Part wordPart(String id, WakeStore.WakeWord w) {
        SettingsDraft.Part part = ui().draft().part("wake", id);
        String[] stored = {w.phrase, w.variants ? "1" : "", w.aliases, w.prompt, w.profileId, Voice.normalizeMode(w.mode),
            WakeStore.SPEAKER_OWNER.equals(w.speaker) ? WakeStore.SPEAKER_OWNER : WakeStore.SPEAKER_ANYONE, w.personal ? "1" : ""};
        for (int i = 0; i < WORD_FIELDS.length; i++) part.sync(WORD_FIELDS[i], stored[i]);
        part.saver = new WordSaver();
        return part;
    }

    private static WakeStore.WakeWord apply(SettingsDraft.Part part, WakeStore.WakeWord w) {
        w.phrase = part.get("phrase");
        w.variants = part.on("variants");
        w.aliases = part.get("aliases");
        w.prompt = part.get("prompt");
        w.profileId = part.get("profile");
        w.mode = part.get("mode");
        w.speaker = part.get("speaker");
        w.personal = part.on("personal");
        return w;
    }

    private final class WordSaver extends SettingsDraft.Saver {
        @Override String screen(SettingsDraft.Part part) { return "wake:" + part.id; }
        @Override boolean gone(SettingsDraft.Part part) {
            return !part.id.equals("new") && WakeControl.loadStore(app).findWakeWord(part.id) == null;
        }
        private WakeStore.WakeWord candidate(WakeStore store, SettingsDraft.Part part) {
            WakeStore.WakeWord w = part.id.equals("new") ? new WakeStore.WakeWord() : store.findWakeWord(part.id);
            if (w == null) throw new IllegalArgumentException("That wake word no longer exists.");
            return apply(part, w);
        }
        @Override SettingsDraft.Problem check(SettingsDraft.Part part) {
            if (running()) return new SettingsDraft.Problem("", "Stop listening before changing wake settings.");
            try {
                WakeStore store = WakeControl.loadStore(app);
                WakeStore.WakeWord candidate = candidate(store, part);
                String error = store.wakeWordProblem(candidate);
                if (error == null) {
                    List<WakeStore.WakeWord> all = store.wakeWords();
                    boolean replaced = false;
                    for (int i = 0; i < all.size(); i++) if (all.get(i).id.equals(candidate.id)) { all.set(i, candidate); replaced = true; }
                    if (!replaced) all.add(candidate);
                    error = store.keywordProblem(all, ModelFiles.dictionary(app));
                }
                if (error == null) return null;
                // Mark the field the message is about, when the form has one.
                String field = error.contains("prompt") ? "prompt"
                    : error.startsWith("Choose an Agent Lab profile") || error.startsWith("Choose voice or text")
                    || error.startsWith("Choose who may") ? "" : "phrase";
                return new SettingsDraft.Problem(field, error);
            } catch (Exception e) { return new SettingsDraft.Problem("phrase", message(e)); }
        }
        @Override SettingsDraft.Step save(SettingsDraft.Part part) throws Exception {
            WakeStore store = WakeControl.loadStore(app);
            WakeStore.WakeWord candidate = candidate(store, part);
            if (part.id.equals("new")) {
                HashSet<String> before = new HashSet<>();
                for (WakeStore.WakeWord w : store.wakeWords()) before.add(w.id);
                store.addWakeWord(candidate);
                for (WakeStore.WakeWord w : store.wakeWords()) if (!before.contains(w.id)) part.id = w.id;
                ui().renamed("wake:new", "wake:" + part.id);
            } else store.updateWakeWord(candidate);
            return null;
        }
    }

    private void editor(LinearLayout form, String id) {
        WakeStore store = WakeControl.loadStore(app);
        WakeStore.WakeWord existing = id == null ? null : store.findWakeWord(id);
        if (id != null && existing == null) { ui().warn(form, "That wake word no longer exists.", app.MUTED); return; }
        final WakeStore.WakeWord word = existing == null ? new WakeStore.WakeWord() : existing.copy();
        editorWord = word;
        final String savedId = existing == null ? null : existing.id;
        final SettingsDraft.Part part = wordPart(id == null ? "new" : id, word);
        evalPending = false;
        ui().note(form, "Opens one Agent Lab profile.", "A wake word opens one Agent Lab profile. It does not launch other apps.");
        if (running()) ui().warn(form, "Stop listening to change wake words.", app.AMBER);
        ui().field(form, "Wake phrase", "e.g. hey computer", part, "phrase", false);
        ui().toggle(form, "Natural prefixes", "Also hey, okay, ok and uh/um around the phrase", part, "variants", null);
        ui().field(form, "Extra aliases", "Other ways you say it, comma separated", part, "aliases", false);
        ui().field(form, "Optional prompt", "Sent when no command follows the wake phrase", part, "prompt", false);

        String chosen = part.get("profile");
        Store.Profile profile = app.store.findProfile(chosen);
        ui().link(form, "Profile", profile != null ? profile.name : chosen.isEmpty() ? "Choose Agent Lab profile" : WakeStore.PROFILE_MISSING,
            profile == null && !chosen.isEmpty() ? app.RED : app.MUTED, () -> {
                if (app.store.profiles.isEmpty()) { app.toast("Add an Agent Lab profile first."); return; }
                final String[] labels = new String[app.store.profiles.size()];
                int selected = -1;
                for (int i = 0; i < labels.length; i++) {
                    labels[i] = app.store.profiles.get(i).name;
                    if (app.store.profiles.get(i).id.equals(part.get("profile"))) selected = i;
                }
                ui().pick("Agent Lab profile", labels, selected, which -> {
                    part.set("profile", app.store.profiles.get(which).id);
                    ui().refresh();
                });
            });
        ui().choice(form, "Open as", new String[]{Voice.MODE_VOICE, Voice.MODE_TEXT}, new String[]{"Voice", "Text"}, part, "mode", null);
        ui().choice(form, "Speaker", new String[]{WakeStore.SPEAKER_ANYONE, WakeStore.SPEAKER_OWNER},
            new String[]{"Anyone", "Enrolled owner only"}, part, "speaker", null);
        ui().note(form, WakeUiModel.speakerDescription(part.get("speaker")), "");
        ui().warn(form, WakeUiModel.TRAINING_ADVICE, app.AMBER);
        if (savedId != null)
            ui().toggle(form, "Use personalized verifier",
                "Needs at least 2 positive examples; otherwise baseline detection stays active", part, "personal", null);

        // Personalisation panel for a saved wake word.
        if (savedId != null) {
            ui().section(form, "Personalization");
            ui().note(form, "Experimental, opt-in per wake word.",
                "Tap Record, say the phrase, and recording stops after a short silence. Raw audio is discarded; only compact templates stay on this device (at most 5 positive and 5 negative takes).");
            persSummary = app.text("", 12, app.GREEN, false); form.addView(persSummary); app.space(form, 4);
            persMessage = app.text("", 12, app.MUTED, false); form.addView(persMessage); app.space(form, 4);
            persMeter = new ProgressBar(app, null, android.R.attr.progressBarStyleHorizontal);
            persMeter.setMax(100); persMeter.setProgress(0); form.addView(persMeter, new LinearLayout.LayoutParams(-1, app.dp(14)));
            persMeterText = app.text("", 12, app.MUTED, false); form.addView(persMeterText); app.space(form, 6);
            LinearLayout persActions = app.row();
            TextView pos = app.button("Record positive", false, () -> recordPersonalization(savedId, true));
            persActions.addView(pos);
            TextView neg = app.button("Record negative", false, () -> recordPersonalization(savedId, false));
            app.marginLeft(persActions, neg, 6);
            TextView clear = app.button("Clear", false, () -> clearPersonalization(savedId));
            app.marginLeft(persActions, clear, 6);
            form.addView(persActions); app.space(form, 8);
            form.addView(app.text("Held-out comparison · not stored", 13, app.FG, true)); app.space(form, 4);
            LinearLayout evalRow = app.row();
            final TextView[] evalLabelButton = new TextView[1];
            final TextView[] evalSpeakerButton = new TextView[1];
            evalLabelButton[0] = app.button("Sample · " + ("positive".equals(evalLabel) ? "Wake phrase" : "Not wake phrase"), false, () -> {
                String[] labels = {"Wake phrase", "Not wake phrase"};
                int selected = "positive".equals(evalLabel) ? 0 : 1;
                app.sheet(new AlertDialog.Builder(app).setTitle("Evaluation sample")
                    .setSingleChoiceItems(labels, selected, (d, which) -> {
                        d.dismiss(); evalLabel = which == 0 ? "positive" : "negative";
                        evalLabelButton[0].setText("Sample · " + labels[which]);
                    }).setNegativeButton("Cancel", null));
            });
            evalRow.addView(evalLabelButton[0]);
            evalSpeakerButton[0] = app.button("Speaker · " + ("self".equals(evalSpeaker) ? "Same speaker (me)" : "Different speaker"), false, () -> {
                String[] labels = {"Same speaker (me)", "Different speaker"};
                int selected = "other".equals(evalSpeaker) ? 1 : 0;
                app.sheet(new AlertDialog.Builder(app).setTitle("Evaluation speaker")
                    .setSingleChoiceItems(labels, selected, (d, which) -> {
                        d.dismiss(); evalSpeaker = which == 0 ? "self" : "other";
                        evalSpeakerButton[0].setText("Speaker · " + labels[which]);
                    }).setNegativeButton("Cancel", null));
            });
            app.marginLeft(evalRow, evalSpeakerButton[0], 6);
            form.addView(evalRow); app.space(form, 6);
            form.addView(app.button("Record & compare", false, () -> recordEval(savedId, "positive".equals(evalLabel), evalSpeaker))); app.space(form, 4);
            form.addView(app.text("Tap, say the phrase, and recording stops after ~0.7 s of silence. Compare same-speaker and different-speaker results before keeping personalization on.",
                12, app.MUTED, false)); app.space(form, 6);
            evalResult = app.text("", 12, app.FG, false); evalResult.setLineSpacing(app.dp(2), 1f); form.addView(evalResult); app.space(form, 6);
            evalTotals = app.text("", 12, app.MUTED, false); evalTotals.setLineSpacing(app.dp(2), 1f); form.addView(evalTotals); app.space(form, 6);
            evalLatency = app.text("", 12, app.MUTED, false); form.addView(evalLatency); app.space(form, 6);
            form.addView(app.button("Reset results", false, () -> {
                if (personalization.isBusy()) { app.toast("Wait for recording to finish before resetting results."); return; }
                personalization.resetEval();
                evalPending = false;
                if (evalResult != null) evalResult.setText("");
                refreshPersonalization();
            })); app.space(form, 12);
        } else {
            form.addView(app.text("Save this wake word first, then reopen it to record personalization examples.", 12, app.MUTED, false));
            app.space(form, 12);
        }
        ui().button(form, "Test launch", () -> {
            if (!canEdit()) return;
            testLaunch(apply(part, word.copy()));
        });
        if (savedId != null) ui().danger(form, "Delete wake word", () -> { if (canEdit()) deleteWord(word); });
        else ui().danger(form, "Discard", () -> { ui().draft().remove("wake", "new"); ui().close("wake:new"); });
        refreshPersonalization();
        startPolling(this::refreshPersonalization);
    }

    private void requireMicThen(String what, Runnable action) {
        if (running()) { app.toast("Stop listening before " + what + "."); return; }
        if (!has(Manifest.permission.RECORD_AUDIO)) {
            askPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, "Microphone",
                WakeUiModel.MIC_EXPLANATION, action);
            return;
        }
        action.run();
    }

    private void recordPersonalization(final String id, final boolean positive) {
        if (!canEdit()) return;
        requireMicThen("recording", () -> {
            if (personalization.isBusy()) { app.toast("Recording already in progress."); return; }
            evalPending = false;
            if (evalResult != null) evalResult.setText("");
            personalization.recordTake(id, positive);
            refreshPersonalization();
        });
    }

    private void recordEval(final String id, final boolean positive, final String speaker) {
        if (!canEdit()) return;
        requireMicThen("recording", () -> {
            if (personalization.isBusy()) { app.toast("Recording already in progress."); return; }
            WakeStore store = WakeControl.loadStore(app);
            if (!store.personalizationEligible(id)) { if (persMessage != null) persMessage.setText("Record at least 2 positive examples first."); return; }
            evalPending = true;
            personalization.recordEval(id, positive, speaker);
            refreshPersonalization();
        });
    }

    private void clearPersonalization(final String id) {
        if (!canEdit()) return;
        if (personalization.isBusy() || running()) { app.toast("Stop listening and wait for recording to finish."); return; }
        personalization.clear(id);
        evalPending = false;
        if (evalResult != null) evalResult.setText("");
        app.toast("Cleared personalization examples.");
        refreshPersonalization();
    }

    private void refreshPersonalization() {
        if (persSummary == null || app.isDestroyed()) return;
        WakeStore store = WakeControl.loadStore(app);
        String id = editorWord == null ? null : editorWord.id;
        if (id == null) return;
        WakeStore.Personalization profile = store.personalization(id);
        persSummary.setText(WakeUiModel.personalizationSummary(profile));
        boolean busy = personalization.isBusy();
        persMessage.setText(busy ? personalization.message() : (personalization.message() == null ? "" : personalization.message()));
        if (personalization.recordingActive()) {
            persMeter.setProgress(Math.round(Math.max(0f, Math.min(1f, personalization.level())) * 100f));
            persMeterText.setText(personalization.speech()
                ? "Speech detected — finish your phrase…" : "Listening… speak now");
        } else if (busy) {
            persMeter.setProgress(0); persMeterText.setText("Processing…");
        } else {
            persMeter.setProgress(0); persMeterText.setText("");
        }
        WakeEvalStats stats = personalization.evalStats();
        if (evalTotals != null) evalTotals.setText(WakeUiModel.evalTable(stats));
        if (evalLatency != null) evalLatency.setText(WakeUiModel.averageLatencyNote(stats));
        boolean active = !busy && !personalization.recordingActive();
        if (evalPending && active) {
            String card = WakeUiModel.evalResultCard(personalization.lastResultJson());
            String now = personalization.message();
            if (evalResult != null) evalResult.setText(card != null ? card : (now == null ? "" : now));
            evalPending = false;
        } else if (active && !evalPending && evalResult != null) {
            String card = WakeUiModel.evalResultCard(personalization.lastResultJson());
            if (card != null) evalResult.setText(card);
        }
    }

    // ---- Listening conditions and permissions ----

    // The listening settings are one draft, also shown in part on the diagnostics screen.
    private SettingsDraft.Part listenPart(WakeStore.Settings s) {
        SettingsDraft.Part part = ui().draft().part("listen", "");
        part.sync("bluetooth", s.bluetooth ? "1" : "");
        part.sync("address", s.address);
        part.sync("device", s.device);
        part.sync("wifi", s.wifi ? "1" : "");
        part.sync("ssid", s.ssid);
        part.sync("charging", s.charging ? "1" : "");
        part.sync("any", s.any ? "1" : "");
        part.sync("sensitivity", String.valueOf(s.sensitivity));
        part.sync("vad", s.vad ? "1" : "");
        part.sync("testMode", s.testMode ? "1" : "");
        part.sync("autoRearm", s.autoRearm ? "1" : "");
        part.sync("rearmGrace", String.valueOf(s.rearmGrace));
        part.saver = new ListenSaver();
        return part;
    }

    private static WakeStore.Settings apply(SettingsDraft.Part part, WakeStore.Settings s) {
        s.bluetooth = part.on("bluetooth");
        s.address = part.get("address");
        s.device = part.get("device");
        s.wifi = part.on("wifi");
        s.ssid = part.get("ssid");
        s.charging = part.on("charging");
        s.any = part.on("any");
        s.sensitivity = Integer.parseInt(part.get("sensitivity"));
        s.vad = part.on("vad");
        s.testMode = part.on("testMode");
        s.autoRearm = part.on("autoRearm");
        s.rearmGrace = Integer.parseInt(part.get("rearmGrace"));
        return s;
    }

    // While listening a choice is shown but cannot be changed.
    private void choiceRow(LinearLayout form, boolean editable, String title, String[] values, String[] labels,
            SettingsDraft.Part part, String name) {
        if (editable) { ui().choice(form, title, values, labels, part, name, null); return; }
        int selected = Arrays.asList(values).indexOf(part.get(name));
        ui().item(form, title, selected < 0 ? "" : labels[selected], app.MUTED, null).setAlpha(.5f);
    }

    private final class ListenSaver extends SettingsDraft.Saver {
        @Override String screen(SettingsDraft.Part part) { return "wake:listening"; }
        @Override SettingsDraft.Problem check(SettingsDraft.Part part) {
            if (running()) return new SettingsDraft.Problem("", "Stop listening before changing wake settings.");
            String problem = WakeStore.settingsProblem(apply(part, WakeControl.loadStore(app).settings()));
            return problem == null ? null : new SettingsDraft.Problem(problem.contains("Wi-Fi") ? "ssid" : "", problem);
        }
        @Override SettingsDraft.Step save(SettingsDraft.Part part) {
            WakeStore store = WakeControl.loadStore(app);
            store.saveSettings(apply(part, store.settings()));
            return null;
        }
    }

    private void listening(LinearLayout form) {
        final SettingsDraft.Part part = listenPart(WakeControl.loadStore(app).settings());
        final boolean editable = !running();
        ui().note(form, "When the microphone may listen.",
            "With no condition on, the microphone may listen whenever the service is armed. Conditions use Android callbacks and broadcasts, never scans; unmet conditions release the microphone and pause.");
        if (!editable) ui().warn(form, "Stop listening to change these settings.", app.AMBER);

        ui().section(form, "Listening conditions");
        ui().toggle(form, "Only with a selected paired Bluetooth device", "No scan is run", part, "bluetooth", ui()::refresh)
            .setEnabled(editable);
        if (part.on("bluetooth")) {
            if (!ContextMonitor.bluetoothAllowed(app)) ui().warn(form, WakeUiModel.BLUETOOTH_EXPLANATION, app.AMBER);
            else ui().link(form, "Paired device", part.get("address").isEmpty() ? "Choose"
                : part.get("device").isEmpty() ? part.get("address") : part.get("device"), () -> pickBluetoothDevice(part));
        }
        ui().toggle(form, "Only on a named Wi-Fi network", null, part, "wifi", ui()::refresh).setEnabled(editable);
        final TextView wifiNote = ui().warn(form, "", app.MUTED);
        final EditText ssid = ui().field(form, "Network name (SSID)", "Wi-Fi SSID", part, "ssid", false);
        final TextView useCurrent = app.button("Use current Wi-Fi", false, () -> {
            if (!canEdit()) return;
            String current = ContextMonitor.currentSsid(app);
            if (current == null || current.isEmpty()) { app.toast("No visible Wi-Fi network."); return; }
            ssid.setText(current);
        });
        ui().add(form, useCurrent);
        final Runnable refreshWifiUi = () -> {
            boolean on = part.on("wifi");
            boolean editableNow = !running();
            boolean precise = has(Manifest.permission.ACCESS_FINE_LOCATION);
            boolean approximate = !precise && has(Manifest.permission.ACCESS_COARSE_LOCATION);
            boolean locationServicesOn = ContextMonitor.locationOn(app);
            ssid.setEnabled(editableNow && on);
            useCurrent.setEnabled(editableNow && on && precise && locationServicesOn);
            useCurrent.setAlpha(on ? 1f : .5f);
            wifiNote.setText(on ? WakeUiModel.wifiConditionNote(precise, approximate, locationServicesOn,
                permanentlyDeniedPermissions.contains(Manifest.permission.ACCESS_FINE_LOCATION)) : "");
            wifiNote.setVisibility(on ? View.VISIBLE : View.GONE);
        };
        ui().toggle(form, "Only while charging", null, part, "charging", null).setEnabled(editable);
        choiceRow(form, editable, "Combine enabled conditions", new String[]{"", "1"},
            new String[]{"All must match", "Any may match"}, part, "any");

        ui().section(form, "Detection");
        String[] sensitivities = new String[WakeUiModel.SENSITIVITY_LABELS.length];
        for (int i = 0; i < sensitivities.length; i++) sensitivities[i] = String.valueOf(i);
        choiceRow(form, editable, "Sensitivity", sensitivities, WakeUiModel.SENSITIVITY_LABELS, part, "sensitivity");
        ui().toggle(form, "Voice activity detection (experimental)", "Skips recognition during silence", part, "vad", null)
            .setEnabled(editable);
        ui().note(form, "The microphone stays active while armed.",
            "Silero VAD skips keyword inference during silence. The microphone stays active while armed; VAD errors fall back to continuous recognition.");
        ui().toggle(form, "Test mode", "Log matches without launching", part, "testMode", null).setEnabled(editable);

        ui().section(form, "After a match");
        ui().toggle(form, "Automatically re-arm", null, part, "autoRearm", null).setEnabled(editable);
        ui().note(form, "Resumes when the microphone is free.",
            "Waits until other apps release the microphone, then resumes after the grace period below. Android does not expose another app's conversation state.");
        String[] graces = new String[WakeUiModel.GRACE_SECONDS.length], graceLabels = new String[graces.length];
        for (int i = 0; i < graces.length; i++) {
            graces[i] = String.valueOf(WakeUiModel.GRACE_SECONDS[i]);
            graceLabels[i] = WakeUiModel.graceLabel(WakeUiModel.GRACE_SECONDS[i]);
        }
        choiceRow(form, editable, "Microphone idle grace", graces, graceLabels, part, "rearmGrace");

        // Permissions with explanation before asking.
        ui().section(form, "Permissions & access");
        ui().note(form, "Asked only after you read why.",
            "Each permission is requested only after you read why Android needs it. Bluetooth and Wi-Fi permissions are needed only when those listening conditions are on.");
        final PermissionCard micCard = permissionCard(form, "Microphone", WakeUiModel.MIC_EXPLANATION);
        final PermissionCard notificationsCard = permissionCard(form, "Notifications", WakeUiModel.NOTIFICATION_EXPLANATION);
        final PermissionCard nearbyCard = Build.VERSION.SDK_INT >= 31
            ? permissionCard(form, "Nearby devices", WakeUiModel.BLUETOOTH_EXPLANATION) : null;
        final PermissionCard locationCard = permissionCard(form, "Precise location", WakeUiModel.LOCATION_EXPLANATION);
        final PermissionCard locationServicesCard = permissionCard(form, "Location services", WakeUiModel.LOCATION_SERVICES_EXPLANATION);
        final PermissionCard overlayCard = permissionCard(form, "Display over other apps", WakeUiModel.OVERLAY_EXPLANATION);
        app.space(form, 10);
        ui().note(form, "Android may block a background launch.",
            "Android can still block background launches. If a wake launch is blocked, the app shows a detection notification you can tap.");

        refreshListeningUi = () -> {
            if (app.isDestroyed()) return;
            boolean editableNow = !running();
            if (has(Manifest.permission.RECORD_AUDIO))
                permanentlyDeniedPermissions.remove(Manifest.permission.RECORD_AUDIO);
            if (Build.VERSION.SDK_INT < 33 || has(Manifest.permission.POST_NOTIFICATIONS))
                permanentlyDeniedPermissions.remove(Manifest.permission.POST_NOTIFICATIONS);
            if (Build.VERSION.SDK_INT < 31 || has(Manifest.permission.BLUETOOTH_CONNECT))
                permanentlyDeniedPermissions.remove(Manifest.permission.BLUETOOTH_CONNECT);
            if (has(Manifest.permission.ACCESS_FINE_LOCATION))
                permanentlyDeniedPermissions.remove(Manifest.permission.ACCESS_FINE_LOCATION);
            refreshWifiUi.run();

            boolean micGranted = has(Manifest.permission.RECORD_AUDIO);
            boolean micDenied = permanentlyDeniedPermissions.contains(Manifest.permission.RECORD_AUDIO);
            Runnable micAction;
            if (micGranted || micDenied) micAction = this::openAppSettings;
            else micAction = () -> askPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, "Microphone",
                WakeUiModel.MIC_EXPLANATION, this::refreshListening);
            micCard.update(micGranted ? "Allowed" : micDenied ? "Denied" : "Needed",
                micGranted ? app.GREEN : micDenied ? app.RED : app.AMBER,
                WakeUiModel.MIC_EXPLANATION,
                micGranted ? "Manage" : micDenied ? "Open settings" : "Allow", editableNow, micAction);

            boolean notifGranted = Build.VERSION.SDK_INT < 33 || has(Manifest.permission.POST_NOTIFICATIONS);
            boolean notifDenied = permanentlyDeniedPermissions.contains(Manifest.permission.POST_NOTIFICATIONS);
            Runnable notifAction;
            if (notifGranted || notifDenied) notifAction = this::openAppSettings;
            else notifAction = () -> askPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, "Notifications",
                WakeUiModel.NOTIFICATION_EXPLANATION, this::refreshListening);
            notificationsCard.update(notifGranted ? "Allowed" : notifDenied ? "Denied" : "Needed",
                notifGranted ? app.GREEN : notifDenied ? app.RED : app.AMBER,
                WakeUiModel.NOTIFICATION_EXPLANATION,
                notifGranted ? "Manage" : notifDenied ? "Open settings" : "Allow", editableNow, notifAction);

            if (nearbyCard != null) {
                boolean btGranted = ContextMonitor.bluetoothAllowed(app);
                boolean btDenied = permanentlyDeniedPermissions.contains(Manifest.permission.BLUETOOTH_CONNECT);
                Runnable btAction;
                if (btGranted || btDenied) btAction = this::openAppSettings;
                else btAction = () -> askPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT}, "Nearby devices",
                    WakeUiModel.BLUETOOTH_EXPLANATION, this::refreshListening);
                nearbyCard.update(btGranted ? "Allowed" : btDenied ? "Denied" : "Needed",
                    btGranted ? app.GREEN : btDenied ? app.RED : app.AMBER,
                    WakeUiModel.BLUETOOTH_EXPLANATION + " Needed only when the Bluetooth condition is on.",
                    btGranted ? "Manage" : btDenied ? "Open settings" : "Allow", editableNow, btAction);
            }

            boolean precise = has(Manifest.permission.ACCESS_FINE_LOCATION);
            boolean approximate = !precise && has(Manifest.permission.ACCESS_COARSE_LOCATION);
            boolean fineDenied = permanentlyDeniedPermissions.contains(Manifest.permission.ACCESS_FINE_LOCATION);
            boolean locationServicesOn = ContextMonitor.locationOn(app);
            String locStatus, locDetail, locButton;
            int locColor;
            Runnable locAction;
            if (precise) {
                locStatus = "Allowed"; locColor = app.GREEN; locButton = "Manage";
                locDetail = WakeUiModel.LOCATION_EXPLANATION + " Needed only when the Wi-Fi condition is on.";
                locAction = this::openAppSettings;
            } else if (approximate) {
                locStatus = "Approximate only"; locColor = app.AMBER; locButton = "Open settings";
                locDetail = WakeUiModel.APPROXIMATE_LOCATION_EXPLANATION;
                locAction = this::openAppSettings;
            } else if (fineDenied) {
                locStatus = "Denied"; locColor = app.RED; locButton = "Open settings";
                locDetail = WakeUiModel.PRECISE_LOCATION_DENIED_EXPLANATION;
                locAction = this::openAppSettings;
            } else {
                locStatus = "Needed"; locColor = app.AMBER; locButton = "Allow";
                locDetail = WakeUiModel.LOCATION_EXPLANATION + " Needed only when the Wi-Fi condition is on.";
                locAction = () -> askPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION}, "Precise location",
                    WakeUiModel.LOCATION_EXPLANATION, this::refreshListening);
            }
            locationCard.update(locStatus, locColor, locDetail, locButton, editableNow, locAction);
            locationServicesCard.update(locationServicesOn ? "Allowed" : "Off",
                locationServicesOn ? app.GREEN : app.AMBER,
                WakeUiModel.LOCATION_SERVICES_EXPLANATION + " Needed only when the Wi-Fi condition is on.",
                locationServicesOn ? "Manage" : "Open settings", editableNow, this::openLocationSettings);
            boolean overlayAllowed = !WakeControl.needsOverlay(app);
            overlayCard.update(overlayAllowed ? "Allowed" : "Off",
                overlayAllowed ? app.GREEN : app.AMBER, WakeUiModel.OVERLAY_EXPLANATION,
                overlayAllowed ? "Manage" : "Open settings", editableNow, this::openOverlaySettings);
        };
        refreshListeningUi.run();
    }

    private void pickBluetoothDevice(final SettingsDraft.Part part) {
        if (!canEdit()) return;
        if (!ContextMonitor.bluetoothAllowed(app)) {
            askPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT}, "Nearby devices",
                WakeUiModel.BLUETOOTH_EXPLANATION, () -> pickBluetoothDevice(part));
            return;
        }
        final List<String[]> devices = pairedDevices();
        final String[] labels = new String[devices.size() + 1];
        labels[0] = "No device";
        int selected = 0;
        for (int i = 0; i < devices.size(); i++) {
            String[] d = devices.get(i);
            labels[i + 1] = (d[1] == null || d[1].isEmpty() ? d[0] : d[1] + " · " + d[0]);
            if (d[0].equals(part.get("address"))) selected = i + 1;
        }
        ui().pick("Paired Bluetooth device", labels, selected, which -> {
            String[] d = which == 0 ? new String[]{"", ""} : devices.get(which - 1);
            part.set("address", d[0]);
            part.set("device", d[1] == null ? d[0] : d[1]);
            ui().refresh();
        });
    }

    private List<String[]> pairedDevices() {
        ArrayList<String[]> out = new ArrayList<>();
        try {
            BluetoothManager bm = (BluetoothManager) app.getSystemService(Context.BLUETOOTH_SERVICE);
            BluetoothAdapter adapter = bm == null ? null : bm.getAdapter();
            if (adapter != null) for (BluetoothDevice d : adapter.getBondedDevices()) {
                String address = d.getAddress();
                String name;
                try { name = d.getName(); } catch (SecurityException e) { name = address; }
                out.add(new String[]{address, name == null ? address : name});
            }
        } catch (SecurityException ignored) {}
        return out;
    }

    private static final class PermissionCard {
        final TextView status, detail, button;
        PermissionCard(TextView status, TextView detail, TextView button) {
            this.status = status; this.detail = detail; this.button = button;
        }
        void update(String statusText, int color, String detailText, String buttonText, boolean enabled, Runnable action) {
            status.setText(statusText);
            status.setTextColor(color);
            detail.setText(detailText == null ? "" : detailText);
            button.setText(buttonText);
            button.setEnabled(enabled);
            button.setAlpha(enabled ? 1f : .5f);
            button.setOnClickListener(v -> { if (enabled && action != null) action.run(); });
        }
    }

    private PermissionCard permissionCard(LinearLayout form, String title, String explanation) {
        LinearLayout card = app.card(); card.setClickable(false);
        LinearLayout head = app.row();
        head.addView(app.text(title, 15, app.FG, true));
        app.expand(head, new View(app));
        TextView status = app.text("", 12, app.AMBER, true);
        head.addView(status);
        card.addView(head); app.space(card, 4);
        TextView detail = app.text(explanation, 12, app.MUTED, false);
        card.addView(detail); app.space(card, 8);
        TextView button = app.button("", false, () -> {});
        card.addView(button);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2); lp.bottomMargin = app.dp(8);
        form.addView(card, lp);
        return new PermissionCard(status, detail, button);
    }

    // ---- Voice training ----

    private void training(LinearLayout form) {
        form.addView(app.text(WakeUiModel.TRAINING_ADVICE, 13, app.AMBER, false)); app.space(form, 12);
        WakeStore store = WakeControl.loadStore(app);
        SpeakerProfile profile = store.speakerProfile();
        boolean ready = profile != null && profile.ready();
        int samples = profile == null ? 0 : profile.count();
        voiceStatus = app.text(WakeUiModel.voiceProfileLine(samples, ready), 16, app.FG, true);
        form.addView(voiceStatus); app.space(form, 4);
        voiceProfileInfo = app.text("", 12, app.MUTED, false); voiceProfileInfo.setLineSpacing(app.dp(2), 1f);
        form.addView(voiceProfileInfo); app.space(form, 10);
        ui().section(form, "Enrollment");
        ui().note(form, "Three samples make a ready profile.",
            "Speak each prompt naturally. Tap Record, say the sentence, and recording stops automatically after ~0.7 s of silence. Raw audio is discarded; only normalized embeddings stay on this device.");
        voicePrompt = app.text(WakeUiModel.voicePrompt(samples), 15, app.FG, false);
        voicePrompt.setLineSpacing(app.dp(2), 1f); form.addView(voicePrompt); app.space(form, 8);
        voiceMeter = new ProgressBar(app, null, android.R.attr.progressBarStyleHorizontal);
        voiceMeter.setMax(100); voiceMeter.setProgress(0);
        form.addView(voiceMeter, new LinearLayout.LayoutParams(-1, app.dp(14)));
        voiceMeterText = app.text("", 12, app.MUTED, false); form.addView(voiceMeterText); app.space(form, 4);
        voiceMessage = app.text("", 12, app.MUTED, false); voiceMessage.setLineSpacing(app.dp(2), 1f); form.addView(voiceMessage); app.space(form, 8);
        LinearLayout enrollActions = app.row();
        voiceRecordButton = app.button(WakeUiModel.voiceSampleButton(samples), false, () -> {
            if (running()) { app.toast("Stop listening before voice training."); return; }
            requireMicThen("voice training", () -> { speaker.recordEnrollSample(); refreshVoice(); });
        });
        enrollActions.addView(voiceRecordButton);
        voiceResetButton = app.button("Reset", false, () -> {
            if (running()) { app.toast("Stop listening before resetting."); return; }
            app.confirm("Delete voice profile?", "The voice profile and its guided samples are deleted. You can enroll again.",
                () -> { speaker.resetProfile(); refreshVoice(); });
        });
        app.marginLeft(enrollActions, voiceResetButton, 6);
        form.addView(enrollActions); app.space(form, 14);

        ui().section(form, "Verification test");
        ui().note(form, "A convenience filter, not authentication.",
            "Record held-out speech and check cosine similarity against your profile. This uses the same 0.6 s minimum speech rule as live candidate verification. Speaker matching is a convenience filter, not secure authentication; short wake phrases are less reliable than the enrollment sentences.");
        final TextView[] labelButton = new TextView[1];
        labelButton[0] = app.button("Test speaker · " + (voiceOwnerLabel ? "My voice" : "Another speaker"), false, () -> {
            app.sheet(new AlertDialog.Builder(app).setTitle("Test speaker label")
                .setSingleChoiceItems(new String[]{"My voice", "Another speaker"}, voiceOwnerLabel ? 0 : 1, (d, which) -> {
                    d.dismiss(); voiceOwnerLabel = which == 0;
                    labelButton[0].setText("Test speaker · " + (voiceOwnerLabel ? "My voice" : "Another speaker"));
                }).setNegativeButton("Cancel", null));
        });
        form.addView(labelButton[0]); app.space(form, 6);
        voiceTestButton = app.button("Record & test", false, () -> {
            if (running()) { app.toast("Stop listening before verification."); return; }
            requireMicThen("verification", () -> { speaker.recordTestSample(voiceOwnerLabel); refreshVoice(); });
        });
        form.addView(voiceTestButton); app.space(form, 8);
        voiceResult = app.text("", 12, app.FG, false); voiceResult.setLineSpacing(app.dp(2), 1f); form.addView(voiceResult); app.space(form, 6);
        voiceCounts = app.text("", 12, app.MUTED, false); voiceCounts.setLineSpacing(app.dp(2), 1f); form.addView(voiceCounts); app.space(form, 10);
        form.addView(app.text("Delete/reset removes the profile so you can enroll again. Without a finished profile, owner-only wake words are refused while restricted and Anyone wake words run for any voice.",
            12, app.MUTED, false));
        refreshVoice();
        startPolling(this::refreshVoice);
    }

    private void refreshVoice() {
        if (voiceStatus == null || app.isDestroyed()) return;
        WakeStore store = WakeControl.loadStore(app);
        SpeakerProfile profile = store.speakerProfile();
        boolean ready = profile != null && profile.ready();
        int samples = profile == null ? 0 : profile.count();
        voiceStatus.setText(WakeUiModel.voiceProfileLine(samples, ready));
        voiceProfileInfo.setText(profile == null ? "" :
            SpeakerProfile.MODEL + " · " + profile.dim + "-d embeddings · cosine threshold "
                + String.format(Locale.US, "%.2f", profile.threshold) + " · normalized embeddings only");
        voicePrompt.setText(ready ? "Voice profile ready — delete it to re-enroll." : WakeUiModel.voicePrompt(samples));
        if (voiceRecordButton != null) {
            voiceRecordButton.setText(WakeUiModel.voiceSampleButton(samples));
            voiceRecordButton.setVisibility(ready ? View.GONE : View.VISIBLE);
            voiceRecordButton.setEnabled(!ready && !running());
            voiceRecordButton.setAlpha(!ready && !running() ? 1f : .5f);
        }
        if (voiceResetButton != null) {
            voiceResetButton.setText(ready ? "Delete profile" : "Reset");
            voiceResetButton.setVisibility(samples > 0 ? View.VISIBLE : View.GONE);
            voiceResetButton.setEnabled(!running());
            voiceResetButton.setAlpha(!running() ? 1f : .5f);
        }
        if (voiceTestButton != null) {
            voiceTestButton.setEnabled(ready && !running());
            voiceTestButton.setAlpha(ready && !running() ? 1f : .5f);
        }
        boolean busy = speaker.isBusy();
        voiceMessage.setText(speaker.message() == null ? "" : speaker.message());
        if (speaker.recordingActive()) {
            voiceMeter.setProgress(Math.round(Math.max(0f, Math.min(1f, speaker.level())) * 100f));
            voiceMeterText.setText(speaker.speech() ? "Speech detected — finish the prompt…" : "Listening… speak now");
        } else {
            voiceMeter.setProgress(0);
            voiceMeterText.setText(busy ? "Analyzing voice…" : "");
        }
        WakeSpeaker.Result r = speaker.lastResult();
        voiceResult.setText(r == null ? "" : WakeUiModel.voiceResultLine(r.ownerLabel, r.accepted, r.speechMs,
            r.similarity, r.threshold, r.reason));
        voiceCounts.setText(WakeUiModel.voiceCounts(speaker.ownerAccepted(), speaker.ownerRejected(),
            speaker.otherAccepted(), speaker.otherRejected()));
    }

    // ---- Diagnostics ----

    private android.media.MediaPlayer player;

    private void stopClip() {
        if (player == null) return;
        try { player.release(); } catch (RuntimeException ignored) {}
        player = null;
        AppAudio.speaking(false);
    }

    // Counts as the app speaking, so listening pauses and does not wake on the playback.
    private void playClip(java.io.File file) {
        stopClip();
        player = new android.media.MediaPlayer();
        AppAudio.speaking(true);
        try {
            player.setDataSource(file.getPath());
            player.setOnCompletionListener(p -> stopClip());
            player.setOnErrorListener((p, what, extra) -> { stopClip(); return true; });
            player.prepare();
            player.start();
        } catch (Exception e) {
            stopClip();
            app.toast("Could not play the clip.");
        }
    }

    private void labelClip(final WakeClips clips, final WakeClips.Clip clip) {
        final List<WakeClips.Label> labels = clips.labels();
        final String[] names = new String[labels.size() + 1];
        for (int i = 0; i < labels.size(); i++) names[i] = labels.get(i).name;
        names[labels.size()] = "New label…";
        app.sheet(new android.app.AlertDialog.Builder(app).setTitle("What is in this clip?")
            .setItems(names, (dialog, which) -> {
                stopClip();
                if (which == labels.size()) newLabel(clips, clip);
                else { clips.label(clip, labels.get(which).id); ui().refresh(); }
            }));
    }

    private void newLabel(final WakeClips clips, final WakeClips.Clip clip) {
        final android.widget.EditText name = new android.widget.EditText(app);
        name.setHint("Name, for example TV");
        name.setSingleLine(true);
        app.sheet(new android.app.AlertDialog.Builder(app).setTitle("New label: is the wake word said?").setView(name)
            .setPositiveButton("Wake word said", (d, w) -> addLabel(clips, clip, name.getText().toString(), true))
            .setNegativeButton("Not said", (d, w) -> addLabel(clips, clip, name.getText().toString(), false))
            .setNeutralButton("Cancel", null));
    }

    private void addLabel(WakeClips clips, WakeClips.Clip clip, String name, boolean wake) {
        try {
            long now = System.currentTimeMillis();
            String error = clips.addLabel(name, wake, now);
            if (error != null) { app.toast(error); return; }
            clips.label(clip, "c" + now);
        } catch (java.io.IOException e) { app.toast("Could not save the label."); }
        ui().refresh();
    }

    private void removeLabels(final WakeClips clips) {
        final List<WakeClips.Label> labels = clips.custom();
        final String[] names = new String[labels.size()];
        for (int i = 0; i < names.length; i++) names[i] = labels.get(i).name;
        app.sheet(new android.app.AlertDialog.Builder(app).setTitle("Remove which label?")
            .setItems(names, (dialog, which) -> {
                try { clips.removeLabel(labels.get(which).id); }
                catch (java.io.IOException e) { app.toast("Could not remove the label."); }
                ui().refresh();
            }));
    }

    private void clips(LinearLayout form) {
        final WakeClips clips = new WakeClips(app.getFilesDir());
        final boolean on = clips.enabled();
        ui().note(form, on ? "Saving is on." : "Saving is off.",
            "While listening, the last " + WakeClips.SECONDS + " seconds are held in memory. They are saved on this phone when a wake word matches, or when you tap Missed me on the listening notification. At most "
                + WakeClips.MAX_CLIPS + " clips; unlabelled ones go first. With Save all speech, each stretch of speech heard while listening is saved too, cut to the speech; very short, quiet or clipped ones are dropped. Clips can contain other people's voices.");
        ui().button(form, on ? "Stop saving clips" : "Start saving clips", () -> {
            try { clips.setEnabled(!on); }
            catch (java.io.IOException e) { app.toast(e.getMessage()); }
            if (running()) app.toast("Stop and start listening to apply.");
            ui().refresh();
        });
        final boolean all = clips.savesAllSpeech();
        if (on) ui().button(form, all ? "Stop saving all speech" : "Save all speech", () -> {
            try { clips.setSavesAllSpeech(!all); }
            catch (java.io.IOException e) { app.toast(e.getMessage()); }
            if (running()) app.toast("Stop and start listening to apply.");
            ui().refresh();
        });
        final List<WakeClips.Clip> list = clips.list();
        if (list.isEmpty()) return;
        ui().button(form, "Export to Documents/AgentLab", () -> {
            if (!Outbox.hasAllFilesAccess(app)) { app.toast("Turn on All files access under Files & storage first."); return; }
            new Thread(() -> {
                String done;
                try {
                    done = "Exported " + clips.export(new java.io.File(android.os.Environment.getExternalStorageDirectory(),
                        "Documents/AgentLab/wake-clips")) + " clips.";
                } catch (java.io.IOException e) { done = "Export failed."; }
                final String notice = done;
                app.runOnUiThread(() -> app.toast(notice));
            }, "wake-clip-export").start();
        });
        if (!clips.custom().isEmpty()) ui().button(form, "Remove a label", () -> removeLabels(clips));
        ui().danger(form, "Delete all clips", () -> app.confirm("Delete all clips?",
            list.size() + " recordings are removed. Exported copies stay.", () -> { stopClip(); clips.deleteAll(); ui().refresh(); }));
        final java.text.DateFormat when = new java.text.SimpleDateFormat("d MMM HH:mm:ss", java.util.Locale.US);
        for (final WakeClips.Clip clip : list) {
            ui().section(form, when.format(new java.util.Date(clip.time))
                + (WakeClips.MISSED.equals(clip.origin) ? " · missed" : WakeClips.HEARD.equals(clip.origin) ? " · heard" : " · woke"));
            LinearLayout row = app.row();
            row.addView(app.button("Play", false, () -> playClip(clip.file)));
            app.marginLeft(row, app.button(clips.labelText(clip.label), false, () -> labelClip(clips, clip)), 6);
            app.marginLeft(row, app.button("Delete", false, () -> { stopClip(); clips.delete(clip); ui().refresh(); }), 6);
            ui().add(form, row);
            if (WakeClips.ME.equals(clip.label)) ui().button(form, "Add to voice profile", () -> {
                ensureControllers();
                speaker.addClip(app.getFilesDir(), clip, result -> app.runOnUiThread(() -> app.toast(result)));
            });
        }
    }

    private void diagnostics(LinearLayout form) {
        final WakeStore store = WakeControl.loadStore(app);
        ui().note(form, "Kept on this phone only.",
            "The last 100 events, observations and test results only. No recordings, notes, transcripts, SSIDs or device identifiers are stored here; recordings are only kept if you turn on Training clips.");
        LinearLayout top = app.row();
        top.addView(app.button("Export JSON", false, this::exportDiagnostics));
        app.marginLeft(top, app.button("Refresh", false, this::refreshDiagnostics), 6);
        app.marginLeft(top, app.button("Clear", false, () -> {
            app.confirm("Clear diagnostics?", "All local wake diagnostics and observations are removed.", () -> {
                store.clearDiagnostics();
                ui().refresh();
            });
        }), 6);
        ui().add(form, top);
        ui().toggle(form, "Test mode", "Log matches without launching", listenPart(store.settings()), "testMode", null)
            .setEnabled(!running());
        ui().note(form, "Mark matches and record missed triggers.",
            "Test mode logs matches without launching profiles, so you can mark Correct / False trigger and record missed triggers.");

        diagnosticsSummary = app.text("", 13, app.GREEN, true); form.addView(diagnosticsSummary); app.space(form, 6);
        final List<WakeStore.WakeWord> words = store.wakeWords();
        if (!words.isEmpty()) {
            if (missedPhrase == null || missedPhrase.isEmpty() || !containsPhrase(words, missedPhrase))
                missedPhrase = WakeUiModel.wakePhraseLabel(words.get(0));
            final TextView[] missedButton = new TextView[1];
            missedButton[0] = app.button("Missed trigger route · " + missedPhrase, false, () -> {
                final String[] labels = new String[words.size()];
                int selected = 0;
                for (int i = 0; i < words.size(); i++) {
                    labels[i] = WakeUiModel.wakePhraseLabel(words.get(i));
                    if (labels[i].equals(missedPhrase)) selected = i;
                }
                app.sheet(new AlertDialog.Builder(app).setTitle("Missed trigger route")
                    .setSingleChoiceItems(labels, selected, (d, which) -> {
                        d.dismiss(); missedPhrase = labels[which];
                        missedButton[0].setText("Missed trigger route · " + missedPhrase);
                    }).setNegativeButton("Cancel", null));
            });
            form.addView(missedButton[0]); app.space(form, 6);
        }
        form.addView(app.button("Record missed trigger", false, () -> {
            WakeStore fresh = WakeControl.loadStore(app);
            WakeStore.Settings s = fresh.settings();
            String live = WakeControl.status();
            if (!WakeControl.isRunning() || !s.testMode || live == null || !live.startsWith("Listening")) {
                app.toast("Start test mode and wait until it is listening."); return;
            }
            if (missedPhrase == null || missedPhrase.isEmpty()) { app.toast("Add a wake word first."); return; }
            fresh.missed(missedPhrase);
            app.toast("Missed trigger recorded.");
            refreshDiagnostics();
        })); app.space(form, 4);
        form.addView(app.text("Available while listening in test mode. No audio or notes are stored.", 12, app.MUTED, false));
        app.space(form, 10);
        ui().section(form, "Event log");
        diagnosticsList = app.column(); form.addView(diagnosticsList);
        diagnosticsSignature = null;
        refreshDiagnostics();
        startPolling(this::refreshDiagnostics);
    }

    private static boolean containsPhrase(List<WakeStore.WakeWord> words, String phrase) {
        if (phrase == null) return false;
        for (WakeStore.WakeWord w : words) if (phrase.equals(WakeUiModel.wakePhraseLabel(w))) return true;
        return false;
    }

    private void refreshDiagnostics() {
        if (diagnosticsList == null || app.isDestroyed()) return;
        WakeStore store = WakeControl.loadStore(app);
        List<WakeStore.Event> events = store.diagnostics();
        diagnosticsSummary.setText(WakeUiModel.diagnosticsSummary(store.observations()));
        StringBuilder sig = new StringBuilder();
        for (WakeStore.Event e : events) sig.append(e.id).append('|').append(e.observation).append(';');
        if (sig.toString().equals(diagnosticsSignature)) return;
        diagnosticsSignature = sig.toString();
        diagnosticsList.removeAllViews();
        if (events.isEmpty()) {
            diagnosticsList.addView(app.text("No events yet. Enable test mode and start listening.", 14, app.MUTED, false));
            return;
        }
        final DateFormat time = DateFormat.getTimeInstance(DateFormat.MEDIUM);
        for (final WakeStore.Event e : events) {
            LinearLayout card = app.card(); card.setClickable(false);
            LinearLayout head = app.row();
            head.addView(app.text(e.kind == null || e.kind.isEmpty() ? "event" : e.kind, 12, app.AMBER, true));
            app.expand(head, new View(app));
            head.addView(app.text(time.format(new Date(e.timestamp)), 11, app.MUTED, false));
            card.addView(head); app.space(card, 4);
            View detail = app.text(WakeUiModel.diagnosticDetail(e), 13, app.FG, false);
            if (detail instanceof TextView) ((TextView) detail).setLineSpacing(app.dp(2), 1f);
            card.addView(detail);
            if (WakeUiModel.showObservationActions(e)) {
                app.space(card, 6);
                String marked = WakeUiModel.observationText(e.observation);
                if (!marked.isEmpty()) card.addView(app.text(marked, 12, app.GREEN, false));
                LinearLayout actions = app.row();
                TextView correct = app.button("Correct", false, () -> markObservation(e.id, "correct"));
                TextView falseTrigger = app.button("False trigger", false, () -> markObservation(e.id, "false_trigger"));
                actions.addView(correct); app.marginLeft(actions, falseTrigger, 6);
                card.addView(actions);
            }
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2); lp.bottomMargin = app.dp(8);
            diagnosticsList.addView(card, lp);
        }
    }

    private void markObservation(String id, String result) {
        String error = WakeControl.loadStore(app).observe(id, result);
        if (!error.isEmpty()) app.toast(error);
        else { diagnosticsSignature = null; refreshDiagnostics(); }
    }

    private void exportDiagnostics() {
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("application/json")
            .putExtra(Intent.EXTRA_TITLE, "agentlab-wake-diagnostics.json");
        try { app.startActivityForResult(intent, REQ_EXPORT); }
        catch (RuntimeException e) { app.toast("No document picker is available."); }
    }

    boolean onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode != REQ_EXPORT) return false;
        if (resultCode != android.app.Activity.RESULT_OK || data == null || data.getData() == null) return true;
        final android.net.Uri uri = data.getData();
        new Thread(() -> {
            try (OutputStream out = app.getContentResolver().openOutputStream(uri, "wt")) {
                if (out == null) throw new IOException("No output stream");
                out.write(WakeControl.loadStore(app).diagnosticsJson().getBytes(StandardCharsets.UTF_8));
                main.post(() -> app.toast("Diagnostics exported."));
            } catch (Exception e) {
                main.post(() -> app.toast("Export failed"));
            }
        }, "wake-diagnostics-export").start();
        return true;
    }
}
