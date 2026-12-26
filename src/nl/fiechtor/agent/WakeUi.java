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
    private String currentPage = "";

    // Main Wake words section status views.
    private TextView wakePill, wakeHeadline, wakeDetail, wakePermissions, wakeArmButton;
    // Editor personalisation views.
    private WakeStore.WakeWord editorWord;
    private boolean editorExisting;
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
        if ("listening".equals(currentPage)) refreshListening();
        if ("diagnostics".equals(currentPage)) { refreshDiagnostics(); startPolling(this::refreshDiagnostics); }
        if ("voice".equals(currentPage)) { ensureControllers(); refreshVoice(); startPolling(this::refreshVoice); }
        if ("editor".equals(currentPage)) { ensureControllers(); refreshPersonalization(); startPolling(this::refreshPersonalization); }
        if ("settings".equals(currentPage)) { refreshWakeStatus(); startPolling(this::refreshWakeStatus); }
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
        if ("listening".equals(currentPage) && refreshListeningUi != null) refreshListeningUi.run();
    }

    private void refreshCurrentPage() {
        if ("listening".equals(currentPage)) refreshListening();
        else if ("voice".equals(currentPage)) { ensureControllers(); refreshVoice(); }
        else if ("editor".equals(currentPage)) { ensureControllers(); refreshPersonalization(); }
        else if ("diagnostics".equals(currentPage)) refreshDiagnostics();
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
        new AlertDialog.Builder(app).setTitle("Precise location needed")
            .setMessage(WakeUiModel.APPROXIMATE_LOCATION_EXPLANATION)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Open settings", (d, w) -> openAppSettings()).show();
    }

    private void showPermanentDenialDialog(String[] permissions) {
        new AlertDialog.Builder(app).setTitle("Permission needed")
            .setMessage(WakeUiModel.permanentDenialMessage(permissions))
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Open settings", (d, w) -> openAppSettings()).show();
    }

    boolean onBackPressed() {
        if (!currentPage.isEmpty() && !"settings".equals(currentPage)) {
            app.showSettings();
            return true;
        }
        return false;
    }

    // ---- Settings section ----

    void settingsSection(LinearLayout form) {
        currentPage = "settings";
        ensureControllers();
        form.addView(app.heading("Wake words"));
        form.addView(app.text("On-device wake words open Agent Lab profiles, by voice or text. The microphone is released before the profile opens. Only Agent Lab profiles are launched; other apps are not routing targets.",
            13, app.MUTED, false));
        app.space(form, 10);
        LinearLayout status = app.card();
        status.setClickable(false);
        LinearLayout top = app.row();
        wakePill = app.text("", 11, app.MUTED, true);
        top.addView(wakePill);
        app.expand(top, new View(app));
        wakeHeadline = app.text("", 16, app.WHITE, true);
        status.addView(top); app.space(status, 4); status.addView(wakeHeadline);
        app.space(status, 4);
        wakeDetail = app.text("", 12, app.MUTED, false); wakeDetail.setLineSpacing(app.dp(2), 1f); status.addView(wakeDetail);
        app.space(status, 4);
        wakePermissions = app.text("", 12, app.AMBER, false); wakePermissions.setLineSpacing(app.dp(2), 1f); status.addView(wakePermissions);
        app.space(status, 8);
        wakeArmButton = app.button("Start listening", true, this::toggleArm);
        status.addView(wakeArmButton);
        form.addView(status); app.space(form, 8);

        final List<WakeStore.WakeWord> words = WakeControl.loadStore(app).wakeWords();
        form.addView(app.button("Wake words · " + words.size(), false, this::showWords)); app.space(form, 8);
        form.addView(app.button("Listening conditions & permissions", false, this::showListening)); app.space(form, 8);
        form.addView(app.button("Voice training", false, this::showVoice)); app.space(form, 8);
        form.addView(app.button("Wake diagnostics", false, this::showDiagnostics)); app.space(form, 10);

        TextView locked = app.text(WakeUiModel.LOCKED_PHONE_NOTE, 12, app.AMBER, false);
        locked.setLineSpacing(app.dp(2), 1f); form.addView(locked); app.space(form, 8);
        TextView migration = app.text(WakeUiModel.MIGRATION_NOTE, 12, app.AMBER, false);
        migration.setLineSpacing(app.dp(2), 1f); form.addView(migration); app.space(form, 8);
        TextView own = app.text(WakeUiModel.SELF_NOTE, 12, app.MUTED, false);
        own.setLineSpacing(app.dp(2), 1f); form.addView(own);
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
            new AlertDialog.Builder(app).setTitle("Location services")
                .setMessage(WakeUiModel.LOCATION_SERVICES_EXPLANATION)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Open settings", (d, w) -> app.startActivity(WakeControl.locationSettingsIntent()))
                .show();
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
        new AlertDialog.Builder(app).setTitle(title)
            .setMessage(explanation)
            .setNegativeButton("Not now", (d, w) -> { pendingPermissionAction = null; pendingPermissions = null; })
            .setPositiveButton("Continue", (d, w) -> {
                try { app.requestPermissions(permissions, REQ_PERMISSION); }
                catch (RuntimeException e) {
                    pendingPermissionAction = null; pendingPermissions = null;
                    app.toast("Permission request failed.");
                }
            }).show();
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

    private void showWords() {
        if (app.deleting) return;
        stopPolling();
        currentPage = "words";
        LinearLayout form = app.page("Wake words", "Done", app::showSettings);
        WakeStore store = WakeControl.loadStore(app);
        List<WakeStore.WakeWord> words = store.wakeWords();
        form.addView(app.text("Wake words listen on this phone. A match opens the selected Agent Lab profile with the selected voice or text view.", 13, app.MUTED, false));
        app.space(form, 10);
        TextView add = app.button("Add wake word", true, () -> { if (canEdit()) showEditor(null); });
        add.setEnabled(!running()); add.setAlpha(running() ? .5f : 1f);
        form.addView(add); app.space(form, 12);
        if (words.isEmpty()) {
            form.addView(app.text("No wake words yet. Add one to choose a phrase and an Agent Lab profile.", 14, app.MUTED, false));
        }
        for (final WakeStore.WakeWord w : words) {
            LinearLayout card = app.card(); card.setClickable(false);
            card.addView(app.text(w.phrase == null || w.phrase.trim().isEmpty() ? "Unnamed wake word" : w.phrase, 16, app.WHITE, true));
            app.space(card, 4);
            String profile = WakeUiModel.profileLabel(app.store, w);
            TextView sub = app.text(WakeUiModel.wordSubtitle(app.store, w), 12,
                WakeStore.PROFILE_MISSING.equals(profile) ? app.RED : app.MUTED, false);
            card.addView(sub); app.space(card, 4);
            card.addView(app.text(WakeUiModel.wordBadges(w), 12, app.GREEN, false));
            if (WakeStore.PROFILE_MISSING.equals(profile)) {
                app.space(card, 4);
                card.addView(app.text("profile missing — edit to choose an Agent Lab profile", 12, app.RED, false));
            }
            app.space(card, 8);
            LinearLayout actions = app.row();
            TextView edit = app.button("Edit", false, () -> { if (canEdit()) showEditor(w.id); });
            actions.addView(edit);
            TextView test = app.button("Test launch", false, () -> testLaunch(w));
            app.marginLeft(actions, test, 6);
            edit.setEnabled(!running()); edit.setAlpha(running() ? .5f : 1f);
            test.setEnabled(!running()); test.setAlpha(running() ? .5f : 1f);
            card.addView(actions); app.space(card, 6);
            TextView del = app.button("Delete", false, () -> { if (canEdit()) deleteWord(w); });
            del.setTextColor(app.RED); del.setTextSize(12); del.setEnabled(!running()); del.setAlpha(running() ? .5f : 1f);
            card.addView(del);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2); lp.bottomMargin = app.dp(8);
            form.addView(card, lp);
        }
        app.space(form, 8);
        form.addView(app.text(WakeUiModel.LOCKED_PHONE_NOTE, 12, app.AMBER, false));
    }

    private void deleteWord(final WakeStore.WakeWord word) {
        app.confirm("Delete wake word?", "\"" + (word.phrase == null ? "Wake word" : word.phrase)
            + "\" and its personalization examples are removed from this device.", () -> {
            boolean ok = WakeControl.loadStore(app).removeWakeWord(word.id);
            app.toast(ok ? "Wake word deleted." : "That wake word was already gone.");
            showWords();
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

    private void showEditor(String id) {
        if (!canEdit()) return;
        stopPolling();
        ensureControllers();
        currentPage = "editor";
        WakeStore store = WakeControl.loadStore(app);
        WakeStore.WakeWord existing = id == null ? null : store.findWakeWord(id);
        if (id != null && existing == null) { app.toast("That wake word no longer exists."); showWords(); return; }
        final WakeStore.WakeWord word = existing == null ? new WakeStore.WakeWord() : existing.copy();
        editorWord = word; editorExisting = existing != null;
        final String savedId = existing == null ? null : existing.id;
        evalPending = false;
        LinearLayout form = app.page(existing == null ? "New wake word" : "Edit wake word", "Done", app::showSettings);
        form.addView(app.text("A wake word opens one Agent Lab profile. It does not launch other apps.", 13, app.MUTED, false));
        app.space(form, 12);
        final EditText phrase = app.field(form, "Wake phrase", "e.g. hey computer", word.phrase, false);
        final Switch variants = new Switch(app);
        variants.setText("Natural prefixes"); variants.setTextColor(app.WHITE); variants.setTextSize(15);
        variants.setChecked(word.variants);
        form.addView(variants);
        app.space(form, 4);
        form.addView(app.text("Allows hey, okay, ok and uh/um variations around the phrase.", 12, app.MUTED, false));
        app.space(form, 12);
        final EditText aliases = app.field(form, "Extra aliases", "Other ways you say it, comma separated", word.aliases, false);
        final EditText prompt = app.field(form, "Optional prompt", "Sent when no command follows the wake phrase", word.prompt, false);

        final String[] profileIds = new String[app.store.profiles.size()];
        final String[] profileLabels = new String[app.store.profiles.size()];
        for (int i = 0; i < app.store.profiles.size(); i++) {
            profileIds[i] = app.store.profiles.get(i).id;
            profileLabels[i] = app.store.profiles.get(i).name;
        }
        final String[] chosenProfile = {word.profileId == null ? "" : word.profileId};
        final String[] profileText = {"Choose Agent Lab profile"};
        for (int i = 0; i < profileIds.length; i++) if (profileIds[i].equals(chosenProfile[0])) profileText[0] = "Profile · " + profileLabels[i];
        if (!chosenProfile[0].isEmpty() && !profileText[0].startsWith("Profile · ")) profileText[0] = "Profile · " + WakeStore.PROFILE_MISSING;
        final TextView[] profileButton = new TextView[1];
        profileButton[0] = app.button(profileText[0], false, () -> {
            if (profileIds.length == 0) { app.toast("Add an Agent Lab profile first."); return; }
            final String[] labels = new String[profileIds.length + 1];
            labels[0] = "Choose profile";
            int selected = 0;
            for (int i = 0; i < profileIds.length; i++) {
                labels[i + 1] = profileLabels[i];
                if (profileIds[i].equals(chosenProfile[0])) selected = i + 1;
            }
            new AlertDialog.Builder(app).setTitle("Agent Lab profile")
                .setSingleChoiceItems(labels, selected, (d, which) -> {
                    d.dismiss();
                    if (which == 0) { chosenProfile[0] = ""; profileButton[0].setText("Choose Agent Lab profile"); }
                    else { chosenProfile[0] = profileIds[which - 1]; profileButton[0].setText("Profile · " + profileLabels[which - 1]); }
                }).setNegativeButton("Cancel", null).show();
        });
        form.addView(profileButton[0]); app.space(form, 12);

        final String[] modeChoice = {Voice.normalizeMode(word.mode)};
        final TextView[] modeButton = new TextView[1];
        modeButton[0] = app.button("Open as · " + WakeUiModel.modeLabel(modeChoice[0]), false, () -> {
            final String[] labels = {"Voice", "Text"};
            final String[] values = {Voice.MODE_VOICE, Voice.MODE_TEXT};
            int selected = Voice.MODE_TEXT.equals(modeChoice[0]) ? 1 : 0;
            new AlertDialog.Builder(app).setTitle("Open Agent Lab as")
                .setSingleChoiceItems(labels, selected, (d, which) -> {
                    d.dismiss(); modeChoice[0] = values[which];
                    modeButton[0].setText("Open as · " + WakeUiModel.modeLabel(modeChoice[0]));
                }).setNegativeButton("Cancel", null).show();
        });
        form.addView(modeButton[0]); app.space(form, 12);

        final String[] speakerChoice = {WakeStore.SPEAKER_OWNER.equals(word.speaker) ? WakeStore.SPEAKER_OWNER : WakeStore.SPEAKER_ANYONE};
        final TextView[] speakerButton = new TextView[1];
        final TextView[] speakerDesc = new TextView[1];
        speakerButton[0] = app.button("Speaker · " + WakeUiModel.speakerLabel(speakerChoice[0]), false, () -> {
            String[] labels = {"Anyone", "Enrolled owner only"};
            String[] values = {WakeStore.SPEAKER_ANYONE, WakeStore.SPEAKER_OWNER};
            int selected = WakeStore.SPEAKER_OWNER.equals(speakerChoice[0]) ? 1 : 0;
            new AlertDialog.Builder(app).setTitle("Who may use this wake word?")
                .setSingleChoiceItems(labels, selected, (d, which) -> {
                    d.dismiss(); speakerChoice[0] = values[which];
                    speakerButton[0].setText("Speaker · " + WakeUiModel.speakerLabel(speakerChoice[0]));
                    speakerDesc[0].setText(WakeUiModel.speakerDescription(speakerChoice[0]));
                }).setNegativeButton("Cancel", null).show();
        });
        form.addView(speakerButton[0]); app.space(form, 4);
        speakerDesc[0] = app.text(WakeUiModel.speakerDescription(speakerChoice[0]), 12, app.MUTED, false);
        speakerDesc[0].setLineSpacing(app.dp(2), 1f); form.addView(speakerDesc[0]);
        app.space(form, 8);
        TextView advice = app.text(WakeUiModel.TRAINING_ADVICE, 12, app.AMBER, false);
        advice.setLineSpacing(app.dp(2), 1f); form.addView(advice);
        app.space(form, 14);

        final Switch personal = new Switch(app);
        if (savedId != null) {
            personal.setText("Use personalized verifier"); personal.setTextColor(app.WHITE); personal.setTextSize(15);
            personal.setChecked(word.personal);
            form.addView(personal); app.space(form, 4);
            form.addView(app.text("Opt-in. Needs at least 2 positive examples; otherwise baseline detection stays active.", 12, app.MUTED, false));
            app.space(form, 10);
        }

        // Personalisation panel for a saved wake word.
        if (savedId != null) {
            form.addView(app.text("Personalization", 18, app.WHITE, true)); app.space(form, 4);
            form.addView(app.text("Experimental, opt-in per wake word. Tap Record, say the phrase, and recording stops after a short silence. Raw audio is discarded; only compact templates stay on this device (at most 5 positive and 5 negative takes).",
                12, app.MUTED, false)); app.space(form, 6);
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
            form.addView(app.text("Held-out comparison · not stored", 13, app.WHITE, true)); app.space(form, 4);
            final String[] evalLabel = {"positive"};
            final String[] evalSpeakerChoice = {"self"};
            LinearLayout evalRow = app.row();
            final TextView[] evalLabelButton = new TextView[1];
            final TextView[] evalSpeakerButton = new TextView[1];
            evalLabelButton[0] = app.button("Sample · Wake phrase", false, () -> {
                String[] labels = {"Wake phrase", "Not wake phrase"};
                int selected = "positive".equals(evalLabel[0]) ? 0 : 1;
                new AlertDialog.Builder(app).setTitle("Evaluation sample")
                    .setSingleChoiceItems(labels, selected, (d, which) -> {
                        d.dismiss(); evalLabel[0] = which == 0 ? "positive" : "negative";
                        evalLabelButton[0].setText("Sample · " + labels[which]);
                    }).setNegativeButton("Cancel", null).show();
            });
            evalRow.addView(evalLabelButton[0]);
            evalSpeakerButton[0] = app.button("Speaker · Same speaker (me)", false, () -> {
                String[] labels = {"Same speaker (me)", "Different speaker"};
                int selected = "other".equals(evalSpeakerChoice[0]) ? 1 : 0;
                new AlertDialog.Builder(app).setTitle("Evaluation speaker")
                    .setSingleChoiceItems(labels, selected, (d, which) -> {
                        d.dismiss(); evalSpeakerChoice[0] = which == 0 ? "self" : "other";
                        evalSpeakerButton[0].setText("Speaker · " + labels[which]);
                    }).setNegativeButton("Cancel", null).show();
            });
            app.marginLeft(evalRow, evalSpeakerButton[0], 6);
            form.addView(evalRow); app.space(form, 6);
            form.addView(app.button("Record & compare", false, () -> recordEval(savedId, "positive".equals(evalLabel[0]), evalSpeakerChoice[0]))); app.space(form, 4);
            form.addView(app.text("Tap, say the phrase, and recording stops after ~0.7 s of silence. Compare same-speaker and different-speaker results before keeping personalization on.",
                12, app.MUTED, false)); app.space(form, 6);
            evalResult = app.text("", 12, app.WHITE, false); evalResult.setLineSpacing(app.dp(2), 1f); form.addView(evalResult); app.space(form, 6);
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
        errorView = app.text("", 12, app.RED, false); errorView.setLineSpacing(app.dp(2), 1f); form.addView(errorView); app.space(form, 8);
        LinearLayout actions = app.row();
        actions.addView(app.button("Save wake word", true, () -> saveEditor(savedId, phrase, variants, aliases, prompt, chosenProfile, modeChoice, speakerChoice, personal)));
        if (editorExisting) {
            TextView del = app.button("Delete", false, () -> { if (canEdit()) deleteWord(word); });
            del.setTextColor(app.RED); app.marginLeft(actions, del, 6); actions.addView(del);
        }
        form.addView(actions); app.space(form, 8);
        form.addView(app.button("Test launch", false, () -> {
            if (!canEdit()) return;
            WakeStore.WakeWord draft = word.copy();
            draft.phrase = phrase.getText().toString();
            draft.variants = variants.isChecked();
            draft.aliases = aliases.getText().toString();
            draft.profileId = chosenProfile[0];
            draft.mode = modeChoice[0];
            draft.prompt = prompt.getText().toString();
            draft.speaker = speakerChoice[0];
            draft.personal = personal != null && personal.isChecked();
            testLaunch(draft);
        }));
        editorWord = word;
        refreshPersonalization();
        startPolling(this::refreshPersonalization);
    }

    private void saveEditor(String savedId, EditText phrase, Switch variants, EditText aliases, EditText prompt,
            String[] chosenProfile, String[] modeChoice, String[] speakerChoice, Switch personal) {
        if (!canEdit()) return;
        WakeStore store = WakeControl.loadStore(app);
        WakeStore.WakeWord candidate = savedId == null ? new WakeStore.WakeWord() : (store.findWakeWord(savedId) == null ? new WakeStore.WakeWord() : store.findWakeWord(savedId));
        candidate.phrase = phrase.getText().toString();
        candidate.variants = variants.isChecked();
        candidate.aliases = aliases.getText().toString();
        candidate.profileId = chosenProfile[0];
        candidate.mode = modeChoice[0];
        candidate.prompt = prompt.getText().toString();
        candidate.speaker = speakerChoice[0];
        candidate.personal = personal != null && personal.isChecked();
        String error = store.wakeWordProblem(candidate);
        if (error == null) {
            List<WakeStore.WakeWord> all = store.wakeWords();
            boolean replaced = false;
            for (int i = 0; i < all.size(); i++) if (all.get(i).id.equals(candidate.id)) { all.set(i, candidate); replaced = true; }
            if (!replaced) all.add(candidate);
            try { error = store.keywordProblem(all, ModelFiles.dictionary(app)); }
            catch (IOException e) { error = message(e); }
            catch (IllegalArgumentException e) { error = e.getMessage(); }
        }
        if (error != null) { if (errorView != null) errorView.setText(error); return; }
        try {
            if (savedId == null) store.addWakeWord(candidate);
            else store.updateWakeWord(candidate);
            app.toast("Wake word saved.");
            showWords();
        } catch (Exception e) {
            if (errorView != null) errorView.setText(message(e));
            else app.alert("Wake word error", message(e));
        }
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

    private void showListening() {
        stopPolling();
        currentPage = "listening";
        LinearLayout form = app.page("Wake listening", "Done", app::showSettings);
        final WakeStore store = WakeControl.loadStore(app);
        final WakeStore.Settings draft = store.settings();
        final boolean editable = !running();
        form.addView(app.text("Choose when the microphone may listen. Changes are saved together; stop listening before changing them.", 13, app.MUTED, false));
        app.space(form, 12);

        // Listening conditions.
        form.addView(app.text("Listening conditions", 18, app.WHITE, true)); app.space(form, 4);
        form.addView(app.text("With no condition on, the microphone may listen whenever the service is armed. Conditions use Android callbacks and broadcasts, never scans; unmet conditions release the microphone and pause.", 12, app.MUTED, false)); app.space(form, 10);
        final Switch bluetooth = new Switch(app);
        bluetooth.setText("Only with a selected paired Bluetooth device"); bluetooth.setTextColor(app.WHITE); bluetooth.setTextSize(14);
        bluetooth.setChecked(draft.bluetooth); bluetooth.setEnabled(editable);
        form.addView(bluetooth); app.space(form, 4);
        final TextView bluetoothLine = app.text("", 12, app.MUTED, false); form.addView(bluetoothLine); app.space(form, 6);
        final TextView bluetoothPermission = app.text("", 12, app.AMBER, false); form.addView(bluetoothPermission); app.space(form, 6);
        final TextView[] deviceButton = new TextView[1];
        final String[] deviceAddress = {draft.address == null ? "" : draft.address};
        final String[] deviceName = {draft.device == null ? "" : draft.device};
        final Runnable updateDevice = () -> deviceButton[0].setText("Paired device · "
            + (deviceAddress[0].isEmpty() ? "Choose" : (deviceName[0].isEmpty() ? deviceAddress[0] : deviceName[0])));
        final Runnable refreshDeviceUi = () -> {
            boolean needBt = bluetooth.isChecked();
            boolean btAllowed = ContextMonitor.bluetoothAllowed(app);
            bluetoothPermission.setText(needBt && !btAllowed ? WakeUiModel.BLUETOOTH_EXPLANATION : "");
            bluetoothPermission.setVisibility(needBt && !btAllowed ? View.VISIBLE : View.GONE);
            deviceButton[0].setVisibility(needBt && btAllowed ? View.VISIBLE : View.GONE);
            bluetoothLine.setVisibility(needBt ? View.VISIBLE : View.GONE);
            bluetoothLine.setText(needBt && btAllowed ? "No Bluetooth scan is run; the paired device is matched from Android's bonded list." : "");
            updateDevice.run();
        };
        bluetooth.setOnCheckedChangeListener((v, on) -> { draft.bluetooth = on; refreshDeviceUi.run(); });
        deviceButton[0] = app.button("Paired device · Choose", false, () ->
            pickBluetoothDeviceFor(deviceAddress, deviceName, deviceButton[0]));
        form.addView(deviceButton[0]); app.space(form, 6);
        refreshDeviceUi.run();

        final Switch wifi = new Switch(app);
        wifi.setText("Only on a named Wi-Fi network"); wifi.setTextColor(app.WHITE); wifi.setTextSize(14);
        wifi.setChecked(draft.wifi); wifi.setEnabled(editable);
        form.addView(wifi); app.space(form, 4);
        final TextView wifiNote = app.text("", 12, app.MUTED, false); wifiNote.setLineSpacing(app.dp(2), 1f); form.addView(wifiNote); app.space(form, 4);
        final EditText ssid = app.field(form, "Network name (SSID)", "Wi-Fi SSID", draft.ssid == null ? "" : draft.ssid, false);
        ssid.setEnabled(editable && draft.wifi);
        final TextView[] useCurrent = {app.button("Use current Wi-Fi", false, () -> {
            if (!canEdit()) return;
            String current = ContextMonitor.currentSsid(app);
            if (current == null || current.isEmpty()) { app.toast("No visible Wi-Fi network."); return; }
            ssid.setText(current); draft.ssid = current;
        })};
        form.addView(useCurrent[0]); app.space(form, 4);
        final Runnable refreshWifiUi = () -> {
            boolean on = wifi.isChecked();
            boolean editableNow = !running();
            boolean precise = has(Manifest.permission.ACCESS_FINE_LOCATION);
            boolean approximate = !precise && has(Manifest.permission.ACCESS_COARSE_LOCATION);
            boolean locationServicesOn = ContextMonitor.locationOn(app);
            ssid.setEnabled(editableNow && on);
            useCurrent[0].setEnabled(editableNow && on && precise && locationServicesOn);
            useCurrent[0].setAlpha(on ? 1f : .5f);
            wifiNote.setText(on ? WakeUiModel.wifiConditionNote(precise, approximate, locationServicesOn,
                permanentlyDeniedPermissions.contains(Manifest.permission.ACCESS_FINE_LOCATION)) : "");
            wifiNote.setVisibility(on ? View.VISIBLE : View.GONE);
        };
        wifi.setOnCheckedChangeListener((v, on) -> { draft.wifi = on; refreshWifiUi.run(); });
        refreshWifiUi.run(); app.space(form, 8);

        final Switch charging = new Switch(app);
        charging.setText("Only while charging"); charging.setTextColor(app.WHITE); charging.setTextSize(14);
        charging.setChecked(draft.charging); charging.setEnabled(editable);
        charging.setOnCheckedChangeListener((v, on) -> draft.charging = on);
        form.addView(charging); app.space(form, 8);
        final boolean[] any = {draft.any};
        final TextView[] anyButton = new TextView[1];
        anyButton[0] = app.button("Combine enabled conditions · " + (any[0] ? "Any may match" : "All must match"), false, () -> {
            if (!canEdit()) return;
            String[] labels = {"All must match", "Any may match"};
            int selected = any[0] ? 1 : 0;
            new AlertDialog.Builder(app).setTitle("Combine enabled conditions")
                .setSingleChoiceItems(labels, selected, (d, which) -> {
                    d.dismiss(); any[0] = which == 1;
                    anyButton[0].setText("Combine enabled conditions · " + labels[which]);
                }).setNegativeButton("Cancel", null).show();
        });
        anyButton[0].setEnabled(editable);
        form.addView(anyButton[0]); app.space(form, 14);

        // Detection.
        form.addView(app.text("Detection", 18, app.WHITE, true)); app.space(form, 4);
        final String[] sensitivity = {String.valueOf(draft.sensitivity)};
        final TextView[] sensitivityButton = new TextView[1];
        sensitivityButton[0] = app.button("Sensitivity · " + WakeUiModel.sensitivityLabel(draft.sensitivity), false, () -> {
            if (!canEdit()) return;
            new AlertDialog.Builder(app).setTitle("Sensitivity")
                .setSingleChoiceItems(WakeUiModel.SENSITIVITY_LABELS, Integer.parseInt(sensitivity[0]), (d, which) -> {
                    d.dismiss(); sensitivity[0] = String.valueOf(which);
                    sensitivityButton[0].setText("Sensitivity · " + WakeUiModel.sensitivityLabel(which));
                }).setNegativeButton("Cancel", null).show();
        });
        sensitivityButton[0].setEnabled(editable); form.addView(sensitivityButton[0]); app.space(form, 8);
        final Switch vad = new Switch(app);
        vad.setText("Voice activity detection (experimental)"); vad.setTextColor(app.WHITE); vad.setTextSize(14);
        vad.setChecked(draft.vad); vad.setEnabled(editable);
        form.addView(vad); app.space(form, 4);
        form.addView(app.text("Silero VAD skips keyword inference during silence. The microphone stays active while armed; VAD errors fall back to continuous recognition.", 12, app.MUTED, false));
        app.space(form, 8);
        final Switch testMode = new Switch(app);
        testMode.setText("Test mode (log matches without launching)"); testMode.setTextColor(app.WHITE); testMode.setTextSize(14);
        testMode.setChecked(draft.testMode); testMode.setEnabled(editable);
        form.addView(testMode); app.space(form, 14);

        // After a match.
        form.addView(app.text("After a match", 18, app.WHITE, true)); app.space(form, 4);
        final Switch autoRearm = new Switch(app);
        autoRearm.setText("Automatically re-arm"); autoRearm.setTextColor(app.WHITE); autoRearm.setTextSize(14);
        autoRearm.setChecked(draft.autoRearm); autoRearm.setEnabled(editable);
        form.addView(autoRearm); app.space(form, 4);
        form.addView(app.text("Waits until other apps release the microphone, then resumes after the grace period below. Android does not expose another app's conversation state.", 12, app.MUTED, false));
        app.space(form, 6);
        final String[] grace = {String.valueOf(draft.rearmGrace)};
        final TextView[] graceButton = new TextView[1];
        graceButton[0] = app.button("Microphone idle grace · " + WakeUiModel.graceLabel(draft.rearmGrace), false, () -> {
            if (!canEdit()) return;
            String[] labels = new String[WakeUiModel.GRACE_SECONDS.length];
            int selected = 0;
            for (int i = 0; i < labels.length; i++) {
                labels[i] = WakeUiModel.graceLabel(WakeUiModel.GRACE_SECONDS[i]);
                if (WakeUiModel.GRACE_SECONDS[i] == Integer.parseInt(grace[0])) selected = i;
            }
            new AlertDialog.Builder(app).setTitle("Microphone idle grace period")
                .setSingleChoiceItems(labels, selected, (d, which) -> {
                    d.dismiss(); grace[0] = String.valueOf(WakeUiModel.GRACE_SECONDS[which]);
                    graceButton[0].setText("Microphone idle grace · " + labels[which]);
                }).setNegativeButton("Cancel", null).show();
        });
        graceButton[0].setEnabled(editable); form.addView(graceButton[0]); app.space(form, 14);

        // Save controls before permissions so status changes after granting remain visible.
        final Runnable applyDraft = () -> {
            draft.bluetooth = bluetooth.isChecked();
            draft.wifi = wifi.isChecked();
            draft.charging = charging.isChecked();
            draft.any = any[0];
            draft.sensitivity = Integer.parseInt(sensitivity[0]);
            draft.vad = vad.isChecked();
            draft.testMode = testMode.isChecked();
            draft.autoRearm = autoRearm.isChecked();
            draft.rearmGrace = Integer.parseInt(grace[0]);
            draft.ssid = ssid.getText().toString();
            draft.address = deviceAddress[0];
            draft.device = deviceName[0];
        };
        final TextView error = app.text("", 12, app.RED, false); form.addView(error); app.space(form, 6);
        TextView save = app.button("Save listening settings", true, () -> {
            if (!canEdit()) return;
            applyDraft.run();
            try {
                store.saveSettings(draft);
                app.toast("Listening settings saved.");
                showListening();
            } catch (Exception e) { error.setText(message(e)); }
        });
        save.setEnabled(editable); save.setAlpha(editable ? 1f : .5f);
        form.addView(save);
        if (!editable) { app.space(form, 4); form.addView(app.text("Stop listening to change these settings.", 12, app.AMBER, false)); }
        app.space(form, 16);

        // Permissions with explanation before asking.
        form.addView(app.text("Permissions & access", 18, app.WHITE, true)); app.space(form, 6);
        form.addView(app.text("Each permission is requested only after you read why Android needs it. Bluetooth and Wi-Fi permissions are needed only when those listening conditions are on.", 12, app.MUTED, false));
        app.space(form, 8);
        final PermissionCard micCard = permissionCard(form, "Microphone", WakeUiModel.MIC_EXPLANATION);
        final PermissionCard notificationsCard = permissionCard(form, "Notifications", WakeUiModel.NOTIFICATION_EXPLANATION);
        final PermissionCard nearbyCard = Build.VERSION.SDK_INT >= 31
            ? permissionCard(form, "Nearby devices", WakeUiModel.BLUETOOTH_EXPLANATION) : null;
        final PermissionCard locationCard = permissionCard(form, "Precise location", WakeUiModel.LOCATION_EXPLANATION);
        final PermissionCard locationServicesCard = permissionCard(form, "Location services", WakeUiModel.LOCATION_SERVICES_EXPLANATION);
        final PermissionCard overlayCard = permissionCard(form, "Display over other apps", WakeUiModel.OVERLAY_EXPLANATION);
        app.space(form, 10);
        form.addView(app.text("Android can still block background launches. If a wake launch is blocked, the app shows a detection notification you can tap.", 12, app.MUTED, false));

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
            refreshDeviceUi.run();
            deviceButton[0].setEnabled(editableNow);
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
        refreshListening();
    }

    private void pickBluetoothDeviceFor(final String[] address, final String[] name, final TextView button) {
        if (!canEdit()) return;
        if (!ContextMonitor.bluetoothAllowed(app)) {
            askPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT}, "Nearby devices",
                WakeUiModel.BLUETOOTH_EXPLANATION, () -> pickBluetoothDeviceFor(address, name, button));
            return;
        }
        final List<String[]> devices = pairedDevices();
        final String[] labels = new String[devices.size() + 1];
        labels[0] = "No device";
        int selected = 0;
        for (int i = 0; i < devices.size(); i++) {
            String[] d = devices.get(i);
            labels[i + 1] = (d[1] == null || d[1].isEmpty() ? d[0] : d[1] + " · " + d[0]);
            if (d[0].equals(address[0])) selected = i + 1;
        }
        new AlertDialog.Builder(app).setTitle("Paired Bluetooth device")
            .setSingleChoiceItems(labels, selected, (dial, which) -> {
                dial.dismiss();
                if (which == 0) { address[0] = ""; name[0] = ""; button.setText("Paired device · Choose"); }
                else {
                    String[] d = devices.get(which - 1);
                    address[0] = d[0]; name[0] = d[1] == null ? d[0] : d[1];
                    button.setText("Paired device · " + name[0]);
                }
            }).setNegativeButton("Cancel", null).show();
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
        head.addView(app.text(title, 15, app.WHITE, true));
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

    private void showVoice() {
        stopPolling();
        ensureControllers();
        currentPage = "voice";
        LinearLayout form = app.page("Voice training", "Done", app::showSettings);
        form.addView(app.text(WakeUiModel.TRAINING_ADVICE, 13, app.AMBER, false)); app.space(form, 12);
        WakeStore store = WakeControl.loadStore(app);
        SpeakerProfile profile = store.speakerProfile();
        boolean ready = profile != null && profile.ready();
        int samples = profile == null ? 0 : profile.count();
        voiceStatus = app.text(WakeUiModel.voiceProfileLine(samples, ready), 16, app.WHITE, true);
        form.addView(voiceStatus); app.space(form, 4);
        voiceProfileInfo = app.text("", 12, app.MUTED, false); voiceProfileInfo.setLineSpacing(app.dp(2), 1f);
        form.addView(voiceProfileInfo); app.space(form, 10);
        form.addView(app.text("Enrollment", 18, app.WHITE, true)); app.space(form, 6);
        form.addView(app.text("Speak each prompt naturally. Tap Record, say the sentence, and recording stops automatically after ~0.7 s of silence. Raw audio is discarded; only normalized embeddings stay on this device. Three samples are needed for a ready profile.",
            12, app.MUTED, false)); app.space(form, 8);
        voicePrompt = app.text(WakeUiModel.voicePrompt(samples), 15, app.WHITE, false);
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
        app.marginLeft(enrollActions, voiceResetButton, 6); enrollActions.addView(voiceResetButton);
        form.addView(enrollActions); app.space(form, 14);

        form.addView(app.text("Verification test", 18, app.WHITE, true)); app.space(form, 6);
        form.addView(app.text("Record held-out speech and check cosine similarity against your profile. This uses the same 0.6 s minimum speech rule as live candidate verification. Speaker matching is a convenience filter, not secure authentication; short wake phrases are less reliable than the enrollment sentences.",
            12, app.MUTED, false)); app.space(form, 8);
        final TextView[] labelButton = new TextView[1];
        labelButton[0] = app.button("Test speaker · My voice", false, () -> {
            new AlertDialog.Builder(app).setTitle("Test speaker label")
                .setSingleChoiceItems(new String[]{"My voice", "Another speaker"}, voiceOwnerLabel ? 0 : 1, (d, which) -> {
                    d.dismiss(); voiceOwnerLabel = which == 0;
                    labelButton[0].setText("Test speaker · " + (voiceOwnerLabel ? "My voice" : "Another speaker"));
                }).setNegativeButton("Cancel", null).show();
        });
        form.addView(labelButton[0]); app.space(form, 6);
        voiceTestButton = app.button("Record & test", false, () -> {
            if (running()) { app.toast("Stop listening before verification."); return; }
            requireMicThen("verification", () -> { speaker.recordTestSample(voiceOwnerLabel); refreshVoice(); });
        });
        form.addView(voiceTestButton); app.space(form, 8);
        voiceResult = app.text("", 12, app.WHITE, false); voiceResult.setLineSpacing(app.dp(2), 1f); form.addView(voiceResult); app.space(form, 6);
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

    private void showDiagnostics() {
        stopPolling();
        ensureControllers();
        currentPage = "diagnostics";
        LinearLayout form = app.page("Wake diagnostics", "Done", app::showSettings);
        final WakeStore store = WakeControl.loadStore(app);
        form.addView(app.text("Diagnostics are local: the last 100 events, observations and test results only. No recordings, notes, transcripts, SSIDs or device identifiers are stored.",
            13, app.MUTED, false)); app.space(form, 10);
        LinearLayout top = app.row();
        top.addView(app.button("Export JSON", false, this::exportDiagnostics));
        app.marginLeft(top, app.button("Refresh", false, this::refreshDiagnostics), 6);
        app.marginLeft(top, app.button("Clear", false, () -> {
            app.confirm("Clear diagnostics?", "All local wake diagnostics and observations are removed.", () -> {
                store.clearDiagnostics();
                showDiagnostics();
            });
        }), 6);
        form.addView(top); app.space(form, 10);
        final WakeStore.Settings settings = store.settings();
        final Switch testMode = new Switch(app);
        testMode.setText("Test mode (log matches without launching)"); testMode.setTextColor(app.WHITE); testMode.setTextSize(14);
        testMode.setChecked(settings.testMode);
        testMode.setEnabled(!running());
        testMode.setOnCheckedChangeListener((v, on) -> {
            if (running()) { v.setChecked(settings.testMode); return; }
            try {
                WakeStore fresh = WakeControl.loadStore(app);
                WakeStore.Settings s = fresh.settings();
                s.testMode = on;
                fresh.saveSettings(s);
            } catch (Exception e) { app.toast(message(e)); v.setChecked(!on); }
        });
        form.addView(testMode); app.space(form, 4);
        form.addView(app.text("Test mode logs matches without launching profiles, so you can mark Correct / False trigger and record missed triggers.", 12, app.MUTED, false));
        app.space(form, 10);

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
                new AlertDialog.Builder(app).setTitle("Missed trigger route")
                    .setSingleChoiceItems(labels, selected, (d, which) -> {
                        d.dismiss(); missedPhrase = labels[which];
                        missedButton[0].setText("Missed trigger route · " + missedPhrase);
                    }).setNegativeButton("Cancel", null).show();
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
        form.addView(app.text("Event log", 18, app.WHITE, true)); app.space(form, 6);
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
            View detail = app.text(WakeUiModel.diagnosticDetail(e), 13, app.WHITE, false);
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
