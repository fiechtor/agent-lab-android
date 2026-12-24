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

// The Extensions screens: the shared list and settings in Settings, the per-profile picks
// and tool grants, the approval screen and the Builder's draft test prompt.
final class ExtensionsUi {
    private final MainActivity app;
    private boolean importing;
    private TestPrompt activeTestPrompt;
    private boolean activeTestRunning;

    ExtensionsUi(MainActivity app) { this.app = app; }

    private static String message(Throwable e) {
        String m = e == null ? null : e.getMessage();
        return m == null || m.trim().isEmpty() ? "The extension change could not be made." : m;
    }

    private static String versionLabel(String version) {
        if (version == null || version.length() < 2 || version.charAt(0) != 'v') return version == null ? "" : version;
        return version.substring(1);
    }

    // ---- Settings: shared list ----

    void settingsSection(LinearLayout form) {
        form.addView(app.heading("Extensions"));
        ExtensionLibrary library = app.sessions == null ? null : app.sessions.extensions;
        List<Store.Extension> list = library == null ? Collections.<Store.Extension>emptyList() : library.approved();
        if (list.isEmpty()) {
            form.addView(app.text("No extensions yet. Only the Builder can submit one; approve it in Settings to use its tools.",
                14, app.MUTED, false));
            app.space(form, 10);
        }
        for (Store.Extension ext : list) {
            LinearLayout c = app.card();
            c.setClickable(false);
            c.addView(app.text(ext.name, 16, app.WHITE, true));
            app.space(c, 4);
            TextView desc = app.text(McpServers.clean(ext.description), 12, app.MUTED, false);
            desc.setMaxLines(3);
            desc.setEllipsize(TextUtils.TruncateAt.END);
            c.addView(desc);
            app.space(c, 4);
            String info = "Version " + versionLabel(ext.currentVersion)
                + " · " + ext.tools.size() + " tool" + (ext.tools.size() == 1 ? "" : "s")
                + (ext.previousVersion.isEmpty() ? "" : " · previous version kept")
                + (ext.pending() ? " · update waiting for approval" : "");
            c.addView(app.text(info, 12, app.GREEN, false));
            app.space(c, 8);
            LinearLayout actions = app.row();
            actions.addView(app.button("Settings", false, () -> showSettingsForm(ext.id)));
            if (!ext.previousVersion.isEmpty()) {
                app.marginLeft(actions, app.button("Go back", false, () -> goBack(ext)), 6);
                TextView remove = app.button("Remove", false, () -> remove(ext));
                remove.setTextColor(app.RED);
                app.marginLeft(actions, remove, 6);
            } else {
                TextView remove = app.button("Remove", false, () -> remove(ext));
                remove.setTextColor(app.RED);
                app.marginLeft(actions, remove, 6);
            }
            c.addView(actions);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.bottomMargin = app.dp(8);
            form.addView(c, lp);
        }
        List<Store.Extension> pending = library == null ? Collections.<Store.Extension>emptyList() : library.pending();
        if (!pending.isEmpty()) {
            app.space(form, 8);
            form.addView(app.heading("Waiting for approval"));
            for (Store.Extension ext : pending) {
                LinearLayout c = app.card();
                String name = ext.pendingName == null || ext.pendingName.isEmpty() ? ext.displayName() : ext.pendingName;
                String title = name == null || name.isEmpty() ? "New extension" : name
                    + (ext.approved() ? " update" : "");
                c.addView(app.text(title, 16, app.WHITE, true));
                app.space(c, 4);
                String reason = ext.pendingReason == null || ext.pendingReason.isEmpty()
                    ? "No reason given." : McpServers.clean(ext.pendingReason);
                TextView why = app.text(reason, 12, app.MUTED, false);
                why.setMaxLines(3);
                why.setEllipsize(TextUtils.TruncateAt.END);
                c.addView(why);
                app.space(c, 4);
                c.addView(app.text("Submitted by the Builder · waiting for your approval", 12, app.AMBER, false));
                app.space(c, 8);
                c.addView(app.button("Review", false, () -> showApproval(ext.id)));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
                lp.bottomMargin = app.dp(8);
                form.addView(c, lp);
            }
            app.space(form, 8);
        }
        form.addView(app.text("Extensions come only from the Builder. Approved code runs inside the engine process and is as trusted as the shell.",
            12, app.MUTED, false));
    }

    private void remove(Store.Extension ext) {
        if (app.deleting) { app.toast("Wait for the change to finish"); return; }
        app.confirm("Remove extension?", "\"" + ext.name + "\" is removed from every profile and moved to quarantine.", () ->
            app.removeExtensionAndQuarantine(ext.id, app::showSettings));
    }

    private void goBack(Store.Extension ext) {
        if (app.deleting) { app.toast("Wait for the change to finish"); return; }
        try {
            Store.Extension changed = app.sessions.extensions.goBack(ext.id);
            app.toast("Now using the previous version of " + changed.name + " in new sessions");
            app.showSettings();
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

    private void showSettingsForm(String extensionId) {
        if (app.deleting) { app.toast("Wait for the change to finish"); return; }
        final ExtensionLibrary library = app.sessions.extensions;
        Store.Extension ext = app.store.findExtension(extensionId);
        if (ext == null || !ext.approved()) { app.toast("That extension is not available."); app.showSettings(); return; }
        final Extensions.Manifest manifest;
        try { manifest = library.approvedManifest(ext); }
        catch (Exception ex) { app.alert("Extension error", message(ex)); app.showSettings(); return; }
        LinearLayout form = app.page("Extension settings", "Done", app::showSettings);
        form.addView(app.text(manifest.name, 22, app.WHITE, true));
        app.space(form, 4);
        form.addView(app.text(McpServers.clean(manifest.description), 14, app.MUTED, false));
        app.space(form, 16);
        if (manifest.settings.isEmpty()) {
            form.addView(app.text("This extension has no settings.", 14, app.MUTED, false));
            return;
        }
        form.addView(app.text("One set of values is shared by every profile. Secrets are stored encrypted. Required settings are marked *; without them its tools are unavailable.",
            13, app.MUTED, false));
        app.space(form, 16);
        LinkedHashMap<String,String> values = Extensions.formValues(manifest, library.settingsFor(manifest.name));
        final ValueCollector collector = buildSettingsForm(form, manifest, values, null);
        app.space(form, 8);
        form.addView(app.button("Save settings", true, () -> {
            if (app.deleting) { app.toast("Wait for the change to finish"); return; }
            Map<String,String> raw = collector.collect();
            try {
                library.saveSettings(manifest.name, manifest, raw);
                app.hideKeyboardIfAny();
                app.sessions.restartUsingExtension(extensionId, () -> {
                    app.toast("Saved settings for " + manifest.name);
                    app.showSettings();
                });
            } catch (Exception ex) {
                app.alert("Settings error", message(ex));
            }
        }));
    }

    // ---- profile editor ----

    void profileSection(LinearLayout form, LinkedHashMap<String,String> grants, LinkedHashSet<String> picked,
            Store.Profile existing) {
        form.addView(app.text("Extensions", 14, app.WHITE, true));
        app.space(form, 4);
        form.addView(app.text("Pick an extension, then grant its tools one by one. New tools start off until granted.",
            13, app.MUTED, false));
        app.space(form, 10);
        LinearLayout box = app.column();
        form.addView(box);
        app.space(form, 18);
        render(box, grants, picked, existing, new HashSet<String>());
    }

    private static final class ToolInfo {
        final String name, description;
        ToolInfo(String name, String description) { this.name = name; this.description = description; }
    }

    private List<ToolInfo> toolsOf(ExtensionLibrary library, Store.Extension ext) {
        ArrayList<ToolInfo> out = new ArrayList<>();
        try {
            Extensions.Manifest manifest = library.approvedManifest(ext);
            for (Extensions.Tool tool : manifest.tools) out.add(new ToolInfo(tool.name, tool.description));
        } catch (Exception ignored) {
            for (String name : ext.tools) out.add(new ToolInfo(name, ""));
        }
        return out;
    }

    private void render(LinearLayout box, LinkedHashMap<String,String> grants, LinkedHashSet<String> picked,
            Store.Profile existing, Set<String> open) {
        box.removeAllViews();
        Runnable again = () -> render(box, grants, picked, existing, open);
        ExtensionLibrary library = app.sessions.extensions;
        if (library == null) return;
        List<Store.Extension> list = library.approved();
        if (list.isEmpty()) {
            box.addView(app.text("No approved extensions yet. The Builder submits them for your approval in Settings.", 13, app.MUTED, false));
            return;
        }
        for (Store.Extension ext : list) {
            List<ToolInfo> tools = toolsOf(library, ext);
            boolean on = picked.contains(ext.id), expanded = on && open.contains(ext.id);
            int granted = 0;
            for (ToolInfo tool : tools) if (grants.get(tool.name) != null) granted++;
            LinearLayout card = app.column();
            app.pad(card, 15, 12);
            card.setBackground(app.shape(app.PANEL, app.LINE, 12));
            LinearLayout head = app.row();
            LinearLayout title = app.column();
            title.addView(app.text((on ? (expanded ? "▾ " : "▸ ") : "") + ext.name, 16, app.WHITE, true));
            title.addView(app.text(!on ? tools.size() + " tool" + (tools.size() == 1 ? "" : "s")
                : granted + " of " + tools.size() + " tools granted", 12, app.MUTED, false));
            title.setClickable(true);
            title.setOnClickListener(v -> { if (!open.remove(ext.id)) open.add(ext.id); again.run(); });
            app.expand(head, title);
            Switch pick = new Switch(app);
            pick.setChecked(on);
            pick.setContentDescription("Use " + ext.name);
            pick.setOnCheckedChangeListener((v, checked) -> {
                if (checked) { picked.add(ext.id); open.add(ext.id); }
                else {
                    picked.remove(ext.id);
                    for (ToolInfo tool : tools) grants.remove(tool.name);
                }
                again.run();
            });
            head.addView(pick);
            card.addView(head);
            if (expanded) for (ToolInfo tool : tools) {
                String level = grants.get(tool.name);
                LinearLayout toolBox = app.column();
                app.pad(toolBox, 0, 8);
                toolBox.addView(app.text(tool.name, 15, app.WHITE, true));
                if (tool.description != null && !tool.description.isEmpty()) {
                    TextView desc = app.text(McpServers.clean(tool.description), 12, app.MUTED, false);
                    desc.setMaxLines(3);
                    desc.setEllipsize(TextUtils.TruncateAt.END);
                    toolBox.addView(desc);
                }
                LinearLayout choices = app.row();
                choices.setBackground(app.shape(app.BG, app.LINE, 9));
                app.pad(choices, 2, 2);
                String[] values = {null, Store.GRANT_ASK, Store.GRANT_ALLOW}, labels = {"Off", "Ask", "Allow"};
                for (int i = 0; i < values.length; i++) {
                    final String value = values[i];
                    boolean selected = value == null ? level == null : value.equals(level);
                    TextView chip = app.text(labels[i], 12, selected ? app.INK : app.MUTED, true);
                    app.pad(chip, 14, 6);
                    chip.setClickable(true);
                    chip.setBackground(app.shape(!selected ? app.BG : value == null ? app.MUTED
                        : value.equals(Store.GRANT_ASK) ? app.AMBER : app.GREEN, 0, 7));
                    chip.setOnClickListener(v -> {
                        if (value == null) grants.remove(tool.name); else grants.put(tool.name, value);
                        again.run();
                    });
                    choices.addView(chip);
                }
                app.space(toolBox, 4);
                toolBox.addView(choices, new LinearLayout.LayoutParams(-2, -2));
                if (Store.GRANT_ASK.equals(level) && existing != null) {
                    for (Store.Rule rule : app.store.rulesFor(existing, tool.name)) {
                        LinearLayout r = app.row();
                        app.pad(r, 0, 6);
                        app.expand(r, app.text("↷ " + Grants.ruleSentence(rule), 12, app.GREEN, false));
                        app.marginLeft(r, app.button("Delete", false, () -> {
                            try { app.store.deleteRule(existing.id, rule); again.run(); }
                            catch (Exception ex) { app.toast(ex.getMessage()); }
                        }), 8);
                        toolBox.addView(r);
                    }
                }
                card.addView(toolBox);
            }
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.bottomMargin = app.dp(8);
            box.addView(card, lp);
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
        final String shownVersion = live.pendingVersion;
        final String currentVersion = live.currentVersion == null ? "" : live.currentVersion;
        final String pendingName = live.pendingName == null ? "" : live.pendingName;
        final Store.ExtensionTest storedTest = app.store.extensionTest(
            pendingName.isEmpty() ? live.displayName() : pendingName);
        final LinkedHashMap<String,String> storedSettings = app.store.extensionSettings(
            pendingName.isEmpty() ? live.displayName() : pendingName);
        final LinearLayout form = app.page("Approve extension", app::showSettings);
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
                if (app.isDestroyed() || app.frame != screen) return;
                if (!stillPending(extensionId, shownVersion)) {
                    app.toast("That extension changed. Open it again.");
                    app.showSettings();
                    return;
                }
                if (failure != null) {
                    app.alert("Extension error", failure);
                    app.showSettings();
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
        form.addView(app.text("Approve extension", 22, app.WHITE, true));
        app.space(form, 6);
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
                app.showSettings();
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
                app.showSettings();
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
                app.showSettings();
                return;
            }
            busy[0] = true;
            app.hideKeyboard(note);
            try {
                Store.Extension saved = library.rejectPending(extensionId, note.getText().toString().trim());
                app.sessions.syncApprovals();
                app.toast("Rejected " + (saved.rejectedName.isEmpty() ? "the extension" : saved.rejectedName));
                app.showSettings();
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
        if (activeTestPrompt != null && !activeTestRunning) {
            TestPrompt pending = activeTestPrompt;
            activeTestPrompt = null;
            pending.cancel();
        }
    }

    // A pending test prompt cannot be answered after the activity is gone; cancel its Builder call.
    void destroy() {
        onScreenReplaced();
    }

    // Back cancels a pending test prompt (but never a running test).
    boolean onBackPressed() {
        if (activeTestPrompt == null) return false;
        if (activeTestRunning) { app.toast("The test is still running"); return true; }
        TestPrompt pending = activeTestPrompt;
        activeTestPrompt = null;
        pending.cancel();
        return false;
    }

    void promptTest(final TestRequest request, final TestPrompt prompt) {
        if (app.deleting) { prompt.cancel(); return; }
        final boolean[] running = {false};
        final View[] screen = {null};
        final LinearLayout form = app.page("Test extension", "Cancel", () -> {
            if (running[0]) { app.toast("The test is still running"); return; }
            activeTestPrompt = null;
            activeTestRunning = false;
            prompt.cancel();
            app.showChat();
        });
        activeTestPrompt = prompt;
        activeTestRunning = false;
        screen[0] = app.frame;
        form.addView(app.text("Test extension", 22, app.WHITE, true));
        app.space(form, 4);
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
                activeTestPrompt = null;
                activeTestRunning = false;
                if (app.isDestroyed()) return;
                if (app.frame == screen[0]) showTestResult(passed, summary);
                else app.toast("Extension test " + (passed ? "passed" : "failed") + ": " + summary);
            });
        });
        form.addView(runButton[0]);
    }

    private void showTestResult(boolean passed, String summary) {
        LinearLayout form = app.page("Test result", "Done", app::showChat);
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
    }
}
