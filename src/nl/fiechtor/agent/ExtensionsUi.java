package nl.fiechtor.agent;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Typeface;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.*;

import java.io.File;
import java.util.*;

// The Extensions screens: the shared list and each extension's settings in Settings, the
// approval screen and the Builder's draft test prompt. Picks and grants are in the profile editor.
final class ExtensionsUi {
    private final MainActivity app;
    private boolean importing;
    private TestPrompt activeTestPrompt;
    private boolean activeTestRunning;

    ExtensionsUi(MainActivity app) { this.app = app; }

    private static final String TEST = "tools:test", RESULT = "tools:testresult";

    private SettingsUi ui() { return app.settingsUi; }

    private static String message(Throwable e) {
        String m = e == null ? null : e.getMessage();
        return m == null || m.trim().isEmpty() ? "The extension change could not be made." : m;
    }

    private static String versionLabel(String version) {
        if (version == null || version.length() < 2 || version.charAt(0) != 'v') return version == null ? "" : version;
        return version.substring(1);
    }

    // ---- Settings: shared list ----

    void list(LinearLayout form) {
        ExtensionLibrary library = app.sessions == null ? null : app.sessions.extensions;
        List<Store.Extension> list = library == null ? Collections.<Store.Extension>emptyList() : library.approved();
        if (list.isEmpty())
            ui().warn(form, "No extensions yet. Only the Builder can submit one; approve it here to use its tools.", app.MUTED);
        for (Store.Extension ext : list) {
            String info = "Version " + versionLabel(ext.currentVersion)
                + " · " + SettingsSearch.count(ext.tools.size(), "tool")
                + (ext.previousVersion.isEmpty() ? "" : " · previous version kept")
                + (ext.pending() ? " · update waiting for approval" : "");
            ui().link(form, ext.name, McpServers.clean(ext.description) + "\n" + info, () -> ui().open("extension:" + ext.id));
        }
        ui().note(form, "Extensions come only from the Builder.",
            "Approved code runs inside the engine process and is as trusted as the shell.");
    }

    void pending(LinearLayout form) {
        ExtensionLibrary library = app.sessions == null ? null : app.sessions.extensions;
        if (library == null) return;
        for (Store.Extension ext : library.pending()) {
            String name = ext.pendingName == null || ext.pendingName.isEmpty() ? ext.displayName() : ext.pendingName;
            String title = name == null || name.isEmpty() ? "New extension" : name + (ext.approved() ? " update" : "");
            String reason = ext.pendingReason == null || ext.pendingReason.isEmpty()
                ? "No reason given." : McpServers.clean(ext.pendingReason);
            ui().link(form, title, reason, () -> showApproval(ext.id));
        }
    }

    private void remove(Store.Extension ext) {
        if (app.deleting) { app.toast("Wait for the change to finish"); return; }
        app.confirm("Remove extension?", "\"" + ext.name + "\" is removed from every profile and moved to quarantine.", () ->
            app.removeExtensionAndQuarantine(ext.id, () -> {
                Store.Extension left = app.store.findExtension(ext.id);
                if (left != null && left.approved()) { ui().refresh(); return; }
                ui().draft(SettingsSearch.TOOLS).remove("extension", ext.id);
                if (ui().at("extension:" + ext.id)) ui().open("tools:extensions");
                else ui().refresh();
            }));
    }

    private void goBack(Store.Extension ext) {
        if (app.deleting) { app.toast("Wait for the change to finish"); return; }
        try {
            Store.Extension changed = app.sessions.extensions.goBack(ext.id);
            app.toast("Now using the previous version of " + changed.name + " in new sessions");
            ui().refresh();
        } catch (Exception ex) {
            app.alert("Extension error", message(ex));
        }
    }

    // ---- settings form shared by the extension settings, test and approval screens ----

    interface ValueCollector { Map<String,String> collect(); }

    private ValueCollector buildSettingsForm(LinearLayout container, Extensions.Manifest manifest,
            LinkedHashMap<String,String> values, Set<String> newSettingKeys) {
        final ArrayList<Object[]> fields = new ArrayList<>();
        for (Extensions.Setting setting : manifest.settings) {
            container.addView(app.text(setting.label + (setting.required ? " *" : "")
                + (newSettingKeys != null && !newSettingKeys.contains(setting.key) && setting.required ? " · new, required" : ""),
                14, app.WHITE, true));
            if (setting.required) app.space(container, 2);
            String current = values == null ? null : values.get(setting.key);
            if (current == null) current = "";
            if (Extensions.TYPE_SWITCH.equals(setting.type)) {
                Switch sw = new Switch(app);
                sw.setChecked("true".equals(current));
                sw.setContentDescription(setting.label);
                container.addView(sw);
                fields.add(new Object[]{setting.key, "switch", sw});
            } else if (Extensions.TYPE_CHOICE.equals(setting.type)) {
                RadioGroup group = new RadioGroup(app);
                group.setOrientation(RadioGroup.VERTICAL);
                int checkedId = -1;
                for (String choice : setting.choices) {
                    RadioButton button = new RadioButton(app);
                    button.setId(View.generateViewId());
                    button.setText(choice);
                    button.setTextSize(14);
                    button.setTextColor(app.WHITE);
                    group.addView(button);
                    if (choice.equals(current)) checkedId = button.getId();
                }
                if (checkedId >= 0) group.check(checkedId);
                container.addView(group);
                fields.add(new Object[]{setting.key, "choice", group});
            } else {
                EditText edit = new EditText(app);
                edit.setSingleLine(true);
                edit.setTextSize(15);
                edit.setTextColor(app.WHITE);
                edit.setHintTextColor(app.MUTED);
                edit.setText(current);
                if (Extensions.TYPE_NUMBER.equals(setting.type)) {
                    edit.setHint("Number");
                    edit.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL | InputType.TYPE_NUMBER_FLAG_SIGNED);
                } else if (Extensions.TYPE_SECRET.equals(setting.type)) {
                    edit.setHint("Secret value");
                    edit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD
                        | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
                    edit.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
                    edit.setSaveEnabled(false);
                } else {
                    edit.setHint(setting.label);
                    edit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
                }
                edit.setBackground(app.shape(app.PANEL, app.LINE, 10));
                app.pad(edit, 13, 12);
                container.addView(edit);
                fields.add(new Object[]{setting.key, "edit", edit});
            }
            app.space(container, 12);
        }
        return () -> {
            LinkedHashMap<String,String> out = new LinkedHashMap<>();
            for (Object[] field : fields) {
                String key = (String) field[0], type = (String) field[1];
                if ("switch".equals(type)) out.put(key, ((Switch) field[2]).isChecked() ? "true" : "false");
                else if ("choice".equals(type)) {
                    RadioGroup group = (RadioGroup) field[2];
                    int checked = group.getCheckedRadioButtonId();
                    String chosen = "";
                    if (checked >= 0) for (int i = 0; i < group.getChildCount(); i++) {
                        View child = group.getChildAt(i);
                        if (child.getId() == checked && child instanceof RadioButton) chosen = ((RadioButton) child).getText().toString();
                    }
                    out.put(key, chosen);
                } else out.put(key, ((EditText) field[2]).getText().toString());
            }
            return out;
        };
    }

    String title(String key) {
        Store.Extension ext = app.store.findExtension(key.substring("extension:".length()));
        return ext == null ? "Extension" : ext.name;
    }

    // One extension: its settings (part of the draft), going back a version and removing it.
    void page(LinearLayout form, String key) {
        final ExtensionLibrary library = app.sessions.extensions;
        final String extensionId = key.substring("extension:".length());
        Store.Extension ext = app.store.findExtension(extensionId);
        if (ext == null || !ext.approved()) { ui().warn(form, "That extension is not available.", app.MUTED); return; }
        final Extensions.Manifest manifest;
        try { manifest = library.approvedManifest(ext); }
        catch (Exception ex) {
            ui().warn(form, message(ex), app.RED);
            ui().danger(form, "Remove", () -> remove(ext));
            return;
        }
        ui().warn(form, McpServers.clean(manifest.description), app.MUTED);
        ui().section(form, "Settings");
        if (manifest.settings.isEmpty()) {
            ui().draft().remove("extension", extensionId);
            ui().warn(form, "This extension has no settings.", app.MUTED);
        } else {
            ui().note(form, "Shared by every profile. * is required.",
                "One set of values is shared by every profile. Secrets are stored encrypted. Required settings are marked *; without them its tools are unavailable.");
            SettingsDraft.Part part = ui().draft().part("extension", extensionId);
            Map<String,String> values = Extensions.formValues(manifest, library.settingsFor(manifest.name));
            part.startSync();
            for (Extensions.Setting setting : manifest.settings) part.sync("set." + setting.key, values.get(setting.key));
            part.endSync();
            part.saver = new Saver(manifest, ext.currentVersion);
            for (Extensions.Setting setting : manifest.settings) input(form, part, setting);
        }
        if (!ext.previousVersion.isEmpty()) ui().button(form, "Go back", () -> goBack(ext));
        ui().danger(form, "Remove", () -> remove(ext));
    }

    private void input(LinearLayout form, SettingsDraft.Part part, Extensions.Setting setting) {
        String name = "set." + setting.key, label = setting.label + (setting.required ? " *" : "");
        if (Extensions.TYPE_SWITCH.equals(setting.type)) {
            LinearLayout r = ui().item(form, label, null, app.MUTED, null);
            Switch sw = new Switch(app);
            sw.setContentDescription(setting.label);
            sw.setChecked("true".equals(part.get(name)));
            sw.setOnCheckedChangeListener((v, on) -> { part.set(name, on ? "true" : "false"); ui().changed(); });
            r.addView(sw);
        } else if (Extensions.TYPE_CHOICE.equals(setting.type)) {
            String[] choices = setting.choices.toArray(new String[0]);
            ui().choice(form, label, choices, choices, part, name, null);
        } else {
            boolean secret = Extensions.TYPE_SECRET.equals(setting.type);
            EditText e = ui().field(form, label, secret ? "Secret value" : setting.label, part, name, secret);
            if (Extensions.TYPE_NUMBER.equals(setting.type))
                e.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL | InputType.TYPE_NUMBER_FLAG_SIGNED);
            else if (!secret) e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        }
    }

    private final class Saver extends SettingsDraft.Saver {
        final Extensions.Manifest manifest;
        final String version;
        Saver(Extensions.Manifest manifest, String version) { this.manifest = manifest; this.version = version; }
        private Map<String,String> raw(SettingsDraft.Part part) {
            LinkedHashMap<String,String> out = new LinkedHashMap<>();
            for (Extensions.Setting setting : manifest.settings) out.put(setting.key, part.get("set." + setting.key));
            return out;
        }
        @Override String screen(SettingsDraft.Part part) { return "extension:" + part.id; }
        @Override boolean gone(SettingsDraft.Part part) {
            Store.Extension ext = app.store.findExtension(part.id);
            return ext == null || !version.equals(ext.currentVersion);
        }
        @Override SettingsDraft.Problem check(SettingsDraft.Part part) {
            Map<String,String> raw = raw(part);
            for (Extensions.Setting setting : manifest.settings) {
                try { Extensions.checkSettingValue(setting, raw.get(setting.key)); }
                catch (Exception ex) { return new SettingsDraft.Problem("set." + setting.key, message(ex)); }
            }
            return null;
        }
        @Override SettingsDraft.Step save(SettingsDraft.Part part) throws Exception {
            app.sessions.extensions.saveSettings(manifest.name, manifest, raw(part));
            return done -> app.sessions.restartUsingExtension(part.id, done);
        }
    }

    // ---- approval ----

    private void addFileSide(LinearLayout form, String label, Skills.PreviewText side) {
        if (side == null || !side.present) return;
        form.addView(app.text(label, 11, app.MUTED, true));
        app.space(form, 3);
        if (!side.shown) {
            TextView note = app.text(side.note(), 13, app.AMBER, false);
            note.setLineSpacing(app.dp(1), 1f);
            form.addView(note);
            app.space(form, 8);
            return;
        }
        String shown = Proposals.visibleText(side.text);
        if (shown.isEmpty()) shown = "(empty file)";
        TextView content = app.text(shown, 12, app.WHITE, false);
        content.setTypeface(Typeface.MONOSPACE);
        content.setTextIsSelectable(true);
        content.setLineSpacing(app.dp(1), 1f);
        content.setBackground(app.shape(app.BG, app.LINE, 8));
        app.pad(content, 10, 8);
        form.addView(content);
        app.space(form, 8);
    }

    private boolean stillPending(String extensionId, String version) {
        Store.Extension e = app.store == null ? null : app.store.findExtension(extensionId);
        return e != null && e.pending() && version.equals(e.pendingVersion);
    }

    void showApproval(final String extensionId) {
        if (app.deleting) { app.toast("Wait for the change to finish"); return; }
        final Store.Extension live = app.store == null ? null : app.store.findExtension(extensionId);
        if (live == null || !live.pending()) {
            app.toast("That extension is no longer waiting for approval.");
            app.showSettings();
            return;
        }
        ui().open(new SettingsUi.Screen("tools:approve-extension:" + extensionId, "Approve extension",
            form -> loadApproval(form, extensionId)));
    }

    private void loadApproval(final LinearLayout form, final String extensionId) {
        final Store.Extension live = app.store.findExtension(extensionId);
        if (live == null || !live.pending()) {
            form.addView(app.text("That extension is no longer waiting for approval.", 14, app.MUTED, false));
            return;
        }
        final String shownVersion = live.pendingVersion;
        final String currentVersion = live.currentVersion == null ? "" : live.currentVersion;
        final String pendingName = live.pendingName == null ? "" : live.pendingName;
        final Store.ExtensionTest storedTest = app.store.extensionTest(
            pendingName.isEmpty() ? live.displayName() : pendingName);
        final LinkedHashMap<String,String> storedSettings = app.store.extensionSettings(
            pendingName.isEmpty() ? live.displayName() : pendingName);
        form.addView(app.text("Loading the submission…", 14, app.MUTED, false));
        final View screen = app.frame;
        final ExtensionLibrary library = app.sessions.extensions;
        new Thread(() -> {
            String error = null;
            Extensions.Manifest manifest = null, oldManifest = null;
            List<Skills.FilePreview> previews = null;
            List<Extensions.Tool> addedTools = null;
            LinkedHashMap<String,String> hashes = null;
            HashSet<String> oldKeys = new HashSet<>();
            try {
                File pendingDir = library.versionDir(extensionId, shownVersion);
                manifest = Extensions.inspect(pendingDir);
                File before = currentVersion.isEmpty() ? null : library.versionDir(extensionId, currentVersion);
                if (before != null) {
                    oldManifest = Extensions.read(before);
                    for (Extensions.Setting s : oldManifest.settings) oldKeys.add(s.key);
                }
                previews = Extensions.reviewChanges(before, pendingDir);
                addedTools = Extensions.addedTools(oldManifest, manifest);
                hashes = Extensions.fileHashes(pendingDir);
            } catch (Exception ex) { error = message(ex); }
            final String failure = error;
            final Extensions.Manifest loadedManifest = manifest;
            final List<Skills.FilePreview> loadedPreviews = previews;
            final List<Extensions.Tool> loadedAdded = addedTools;
            final LinkedHashMap<String,String> loadedHashes = hashes;
            final HashSet<String> loadedOldKeys = oldKeys;
            SessionManager.INSTANCE.main.post(() -> {
                if (app.isDestroyed() || !ui().showing(screen)) return;
                if (!stillPending(extensionId, shownVersion)) {
                    app.toast("That extension changed. Open it again.");
                    ui().close("tools:approve-extension:");
                    return;
                }
                if (failure != null) {
                    app.alert("Extension error", failure);
                    ui().close("tools:approve-extension:");
                    return;
                }
                buildApproval(form, extensionId, shownVersion, loadedManifest, loadedPreviews, loadedAdded,
                    loadedHashes, storedTest, storedSettings, loadedOldKeys, library);
            });
        }, "extension-review").start();
    }

    private void buildApproval(LinearLayout form, final String extensionId, final String shownVersion,
            Extensions.Manifest manifest, List<Skills.FilePreview> previews, List<Extensions.Tool> addedTools,
            LinkedHashMap<String,String> hashes, Store.ExtensionTest storedTest,
            LinkedHashMap<String,String> storedSettings, Set<String> oldKeys, ExtensionLibrary library) {
        form.removeAllViews();
        form.addView(app.text("Extension", 11, app.MUTED, true));
        form.addView(app.text(Proposals.visibleText(manifest.name), 19, app.WHITE, true));
        app.space(form, 4);
        form.addView(app.text(Proposals.visibleText(manifest.description), 14, app.MUTED, false));
        app.space(form, 14);
        form.addView(app.heading("Builder's reason"));
        Store.Extension live = app.store.findExtension(extensionId);
        form.addView(app.text(Proposals.visibleText(live == null ? "" : live.pendingReason), 15, app.WHITE, false));
        app.space(form, 14);
        form.addView(app.heading("Tools added"));
        if (addedTools == null || addedTools.isEmpty()) {
            form.addView(app.text("None. This update adds no tools.", 14, app.MUTED, false));
            app.space(form, 8);
        } else {
            for (Extensions.Tool tool : addedTools) {
                form.addView(app.text(tool.name, 14, app.WHITE, true));
                app.space(form, 2);
                form.addView(app.text(McpServers.clean(tool.description), 12, app.MUTED, false));
                app.space(form, 6);
            }
        }
        app.space(form, 14);
        form.addView(app.heading("Files"));
        if (previews == null || previews.isEmpty()) {
            form.addView(app.text("No file changes.", 14, app.MUTED, false));
            app.space(form, 8);
        } else {
            for (Skills.FilePreview preview : previews) {
                String verb = "added".equals(preview.type) ? "Added"
                    : "removed".equals(preview.type) ? "Removed" : "Changed";
                int color = "added".equals(preview.type) ? app.GREEN
                    : "removed".equals(preview.type) ? app.RED : app.WHITE;
                form.addView(app.text(verb + " · " + Proposals.visibleText(preview.path), 13, color, true));
                app.space(form, 4);
                if ("removed".equals(preview.type)) addFileSide(form, "Old", preview.oldText);
                else if ("added".equals(preview.type)) addFileSide(form, "New", preview.newText);
                else { addFileSide(form, "Old", preview.oldText); addFileSide(form, "New", preview.newText); }
                app.space(form, 10);
            }
        }
        form.addView(app.heading("Last test run"));
        Store.Extension liveState = app.store.findExtension(extensionId);
        LinkedHashMap<String,String> approvalValues = new LinkedHashMap<>();
        if (liveState != null && liveState.approved()) approvalValues.putAll(storedSettings);
        boolean testedFilesMatch = storedTest != null && hashes != null && hashes.equals(storedTest.files);
        if (testedFilesMatch) approvalValues.putAll(storedTest.values);
        String testDigest = Extensions.settingsDigest(Extensions.settingsJson(manifest, approvalValues));
        if (storedTest == null) {
            form.addView(app.text("Not tested yet. The Builder should run test_extension before submitting.", 14, app.MUTED, false));
            app.space(form, 8);
        } else {
            form.addView(app.text((storedTest.passed ? "Passed" : "Failed") + " · " + app.date(storedTest.time),
                14, storedTest.passed ? app.GREEN : app.RED, true));
            app.space(form, 4);
            TextView summary = app.text(Proposals.visibleText(storedTest.summary), 13, app.WHITE, false);
            summary.setLineSpacing(app.dp(1), 1f);
            form.addView(summary);
            app.space(form, 4);
            boolean filesMatch = hashes != null && hashes.equals(storedTest.files);
            boolean settingsMatch = testDigest.equals(storedTest.settingsDigest);
            if (!filesMatch) form.addView(app.text("The submitted files differ from the last tested version.", 12, app.AMBER, false));
            else if (!settingsMatch) form.addView(app.text("Settings changed since the last test.", 12, app.AMBER, false));
            app.space(form, 10);
        }
        final ValueCollector collector;
        if (!manifest.settings.isEmpty()) {
            form.addView(app.heading("Settings"));
            form.addView(app.text("These values are shared by every profile and stored encrypted when secret. Required settings are marked *; without them the extension's tools are unavailable.",
                13, app.MUTED, false));
            app.space(form, 10);
            LinkedHashMap<String,String> formValues = Extensions.formValues(manifest, approvalValues);
            collector = buildSettingsForm(form, manifest, formValues, oldKeys);
        } else collector = null;
        app.space(form, 8);
        TextView warning = app.text("Approved code is fully trusted: it runs inside the engine process, like the shell, and can reach the provider key and all app data.",
            13, app.RED, true);
        warning.setLineSpacing(app.dp(2), 1f);
        form.addView(warning);
        app.space(form, 14);
        final boolean[] busy = {false};
        form.addView(app.button("Approve extension", true, () -> {
            if (busy[0] || app.deleting) return;
            if (!stillPending(extensionId, shownVersion)) {
                app.toast("That extension changed. Open it again.");
                ui().close("tools:approve-extension:");
                return;
            }
            busy[0] = true;
            try {
                Map<String,String> raw = collector == null
                    ? Collections.<String,String>emptyMap() : collector.collect();
                Store.Extension saved = library.approvePending(extensionId, shownVersion, raw);
                app.sessions.syncApprovals();
                app.hideKeyboardIfAny();
                app.toast("Approved " + saved.name + ". Pick it in a profile to use it.");
                ui().close("tools:approve-extension:");
            } catch (Exception ex) {
                busy[0] = false;
                app.alert("Extension error", message(ex));
            }
        }));
        app.space(form, 10);
        form.addView(app.text("Reject", 11, app.MUTED, true));
        app.space(form, 4);
        final EditText note = new EditText(app);
        note.setTextSize(15); note.setTextColor(app.WHITE); note.setHintTextColor(app.MUTED);
        note.setHint("Optional note to the Builder");
        note.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        note.setMinLines(2); note.setMaxLines(5);
        note.setBackground(app.shape(app.PANEL, app.LINE, 10));
        app.pad(note, 13, 12);
        form.addView(note);
        app.space(form, 8);
        TextView reject = app.button("Reject extension", false, () -> {
            if (busy[0] || app.deleting) return;
            if (!stillPending(extensionId, shownVersion)) {
                app.toast("That extension changed. Open it again.");
                ui().close("tools:approve-extension:");
                return;
            }
            busy[0] = true;
            app.hideKeyboard(note);
            try {
                Store.Extension saved = library.rejectPending(extensionId, note.getText().toString().trim());
                app.sessions.syncApprovals();
                app.toast("Rejected " + (saved.rejectedName.isEmpty() ? "the extension" : saved.rejectedName));
                ui().close("tools:approve-extension:");
            } catch (Exception ex) {
                busy[0] = false;
                app.alert("Extension error", message(ex));
            }
        });
        reject.setTextColor(app.RED);
        form.addView(reject);
    }

    // ---- Builder draft test prompt ----

    static final class TestRequest {
        final String name, description;
        final Extensions.Manifest manifest;
        final List<Skills.FilePreview> previews;
        final boolean firstTest, settingsChanged;
        final LinkedHashMap<String,String> formValues;
        final long lastTime;
        final boolean lastPassed;
        final String lastSummary;
        TestRequest(String name, String description, Extensions.Manifest manifest, List<Skills.FilePreview> previews,
                boolean firstTest, boolean settingsChanged, LinkedHashMap<String,String> formValues,
                long lastTime, boolean lastPassed, String lastSummary) {
            this.name = name; this.description = description; this.manifest = manifest; this.previews = previews;
            this.firstTest = firstTest; this.settingsChanged = settingsChanged; this.formValues = formValues;
            this.lastTime = lastTime; this.lastPassed = lastPassed; this.lastSummary = lastSummary;
        }
    }

    interface TestResultSink { void done(boolean passed, String summary); }

    interface TestPrompt {
        void cancel();
        void run(Map<String,String> values, TestResultSink sink);
    }

    // A pending test prompt cannot be answered after the screen is replaced; cancel its Builder call.
    void onScreenReplaced() {
        if (app.settingsUi == null) return;
        // A redraw of the test screen keeps its prompt. Anything else drawn over it ends it.
        if (app.inSettings() && TEST.equals(ui().top())) return;
        if (app.inSettings()) ui().drop(TEST);
        cancelTestPrompt();
    }
    private void cancelTestPrompt() {
        if (activeTestPrompt != null && !activeTestRunning) {
            TestPrompt pending = activeTestPrompt;
            activeTestPrompt = null;
            pending.cancel();
        }
    }

    // A pending test prompt cannot be answered after the activity is gone; cancel its Builder call.
    void destroy() {
        cancelTestPrompt();
    }

    // Back on the test screens returns to the chat; it cancels a pending test prompt but
    // never a running test.
    boolean onBackPressed() {
        String top = ui().top();
        if (!TEST.equals(top) && !RESULT.equals(top)) return false;
        if (activeTestRunning) { app.toast("The test is still running"); return true; }
        app.showChat();
        return true;
    }

    void promptTest(final TestRequest request, final TestPrompt prompt) {
        if (app.deleting) { prompt.cancel(); return; }
        final boolean[] running = {false};
        final View[] screen = {null};
        cancelTestPrompt();
        ui().open(new SettingsUi.Screen(TEST, "Test extension", form -> drawTest(form, request, prompt, running, screen)));
        activeTestPrompt = prompt;
        activeTestRunning = false;
    }

    private void drawTest(LinearLayout form, final TestRequest request, final TestPrompt prompt,
            final boolean[] running, final View[] screen) {
        screen[0] = app.frame;
        form.addView(app.text("Draft · not yet approved. Runs in a separate test process without the provider key.",
            13, app.AMBER, false));
        app.space(form, 12);
        form.addView(app.text(Proposals.visibleText(request.name), 19, app.WHITE, true));
        app.space(form, 4);
        form.addView(app.text(Proposals.visibleText(request.description), 14, app.MUTED, false));
        app.space(form, 14);
        form.addView(app.heading(request.firstTest ? "Files in this draft" : "Changes since the last test"));
        if (request.previews == null || request.previews.isEmpty()) {
            form.addView(app.text(request.firstTest ? "No files." : "No file changes since the last test.",
                14, app.MUTED, false));
        } else {
            for (Skills.FilePreview preview : request.previews) {
                String verb = "added".equals(preview.type) ? "Added"
                    : "removed".equals(preview.type) ? "Removed" : "Changed";
                int color = "added".equals(preview.type) ? app.GREEN
                    : "removed".equals(preview.type) ? app.RED : app.WHITE;
                form.addView(app.text(verb + " · " + Proposals.visibleText(preview.path), 13, color, true));
                app.space(form, 4);
                if (!"removed".equals(preview.type)) addFileSide(form, "New", preview.newText);
                app.space(form, 8);
            }
        }
        if (request.settingsChanged) {
            app.space(form, 4);
            form.addView(app.text("Settings changed since the last test.", 12, app.AMBER, false));
        }
        if (!request.firstTest) {
            app.space(form, 8);
            form.addView(app.text("Last test: " + (request.lastPassed ? "passed" : "failed") + " · " + app.date(request.lastTime),
                12, request.lastPassed ? app.GREEN : app.RED, false));
        }
        app.space(form, 14);
        final ValueCollector collector;
        if (!request.manifest.settings.isEmpty()) {
            form.addView(app.heading("Settings (not yet approved)"));
            form.addView(app.text("Filled-in values reach the draft extension and are kept for the approval. You may leave fields empty.",
                13, app.MUTED, false));
            app.space(form, 10);
            collector = buildSettingsForm(form, request.manifest, request.formValues, null);
        } else collector = null;
        app.space(form, 8);
        final TextView status = app.text("Every run needs a tap. This is not a sandbox.", 12, app.MUTED, false);
        form.addView(status);
        app.space(form, 10);
        final TextView[] runButton = new TextView[1];
        runButton[0] = app.button("Run test", true, () -> {
            if (running[0] || app.deleting) return;
            if (activeTestPrompt != prompt) { app.toast("That test is no longer pending."); return; }
            Map<String,String> raw = collector == null ? new LinkedHashMap<String,String>() : collector.collect();
            try {
                Extensions.normalizeValues(request.manifest, raw);
            } catch (Exception ex) {
                app.alert("Settings error", message(ex));
                return;
            }
            running[0] = true;
            activeTestRunning = true;
            app.hideKeyboardIfAny();
            status.setText("Running the draft in a test process without the provider key…");
            runButton[0].setEnabled(false);
            runButton[0].setAlpha(.55f);
            prompt.run(raw, (passed, summary) -> {
                // A newer test may have taken over meanwhile; leave its state alone.
                if (activeTestPrompt == prompt) {
                    activeTestPrompt = null;
                    activeTestRunning = false;
                }
                running[0] = false;
                if (app.isDestroyed()) return;
                if (ui().showing(screen[0])) showTestResult(passed, summary);
                else app.toast("Extension test " + (passed ? "passed" : "failed") + ": " + summary);
            });
        });
        form.addView(runButton[0]);
    }

    private void showTestResult(boolean passed, String summary) {
        ui().open(new SettingsUi.Screen(RESULT, "Test result", form -> {
            form.addView(app.text(passed ? "Test passed" : "Test failed", 22, passed ? app.GREEN : app.RED, true));
            app.space(form, 10);
            TextView text = app.text(Proposals.visibleText(summary), 15, app.WHITE, false);
            text.setTextIsSelectable(true);
            text.setLineSpacing(app.dp(2), 1f);
            text.setBackground(app.shape(app.BG, app.LINE, 10));
            app.pad(text, 12, 10);
            form.addView(text);
            app.space(form, 14);
            form.addView(app.text("The result is kept for the extension's approval screen.", 13, app.MUTED, false));
            app.space(form, 14);
            form.addView(app.button("Done", true, app::showChat));
        }));
        ui().drop(TEST);
    }
}
