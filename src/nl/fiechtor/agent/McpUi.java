package nl.fiechtor.agent;

import android.app.AlertDialog;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.View;
import android.widget.*;
import java.util.*;

// The MCP screens: the shared server list in Settings, the server form, and the picks and
// per-tool grants in the profile editor. Tool lists are fetched off the UI thread.
final class McpUi {
    static final int TIMEOUT_MS = 10000;
    // Shared by all screens: a new activity must not let an older request save.
    private static final McpServers.Latest requests = new McpServers.Latest();
    // The skills each server listed at its last fetch, with the server details it was asked with.
    // Kept in memory only: a refresh is what looks for updates.
    private static final HashMap<String,Listed> listed = new HashMap<>();
    private static final class Listed {
        final String url;
        // A hash, so that no token stays behind here.
        final String headers;
        final McpSkills.Listing skills;
        Listed(String url, Map<String,String> headers, McpSkills.Listing skills) { this.url = url; this.headers = hash(headers); this.skills = skills; }
    }
    private static String hash(Map<String,String> headers) { return McpServers.sha256(new TreeMap<>(headers).toString()); }
    private final MainActivity app;

    McpUi(MainActivity app) { this.app = app; }

    private String summary(McpServers.Server s) {
        return s.tools.isEmpty() ? "No tools fetched" : s.tools.size() + " tool" + (s.tools.size() == 1 ? "" : "s");
    }

    void settingsSection(LinearLayout form) {
        form.addView(app.heading("MCP servers"));
        if (app.store.mcpServers.isEmpty()) {
            form.addView(app.text("No servers yet. A server gives profiles the tools you grant them.", 14, app.MUTED, false));
            app.space(form, 10);
        }
        for (McpServers.Server s : app.store.mcpServers) {
            LinearLayout c = app.card();
            c.addView(app.text(s.name, 16, app.WHITE, true));
            app.space(c, 4);
            TextView sub = app.text(s.url, 12, app.MUTED, false);
            sub.setMaxLines(1);
            sub.setEllipsize(android.text.TextUtils.TruncateAt.END);
            c.addView(sub);
            c.addView(app.text(summary(s) + (s.keyError ? " · Token unavailable" : ""), 12, s.keyError ? app.RED : app.MUTED, false));
            if (McpServers.isCleartext(s.url)) c.addView(app.text("Unencrypted HTTP", 12, app.AMBER, false));
            c.setOnClickListener(v -> showForm(s.id, ""));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.bottomMargin = app.dp(8);
            form.addView(c, lp);
        }
        form.addView(app.button("Add server", false, () -> showForm(null, "")));
        app.space(form, 8);
        form.addView(app.button("Paste mcpServers JSON", false, this::paste));
    }

    // Tokens must not reach the keyboard's suggestions or the autofill service.
    private void secretInput(EditText e) {
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        e.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        e.setSaveEnabled(false);
    }

    private void showForm(String id, String message) {
        if (app.deleting) { app.toast("Wait for the change to finish"); return; }
        McpServers.Server existing = id == null ? null : app.store.findServer(id);
        LinearLayout form = app.page(existing == null ? "Add MCP server" : "MCP server", app::showSettings);
        form.addView(app.text("Streamable HTTP only, with an Authorization header. No OAuth.", 14, app.MUTED, false));
        app.space(form, 18);
        EditText name = app.field(form, "Name", "e.g. home-assistant", existing == null ? "" : existing.name, false);
        EditText url = app.field(form, "URL", "https://example.com/mcp", existing == null ? "" : existing.url, false);
        TextView warning = app.text(McpServers.CLEARTEXT_WARNING, 13, app.AMBER, false);
        form.addView(warning);
        TextWatcher watcher = new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            public void onTextChanged(CharSequence s, int a, int b, int c) {}
            public void afterTextChanged(Editable s) {
                warning.setVisibility(McpServers.isCleartext(s.toString().trim()) ? View.VISIBLE : View.GONE);
            }
        };
        url.addTextChangedListener(watcher);
        watcher.afterTextChanged(url.getText());
        app.space(form, 6);
        StringBuilder stored = new StringBuilder();
        if (existing != null) for (String header : existing.headers.keySet())
            stored.append(header).append(": ").append(McpServers.KEPT).append('\n');
        EditText headers = app.area(form, "Header", "Authorization: Bearer …", stored.toString().trim());
        secretInput(headers);
        form.addView(app.text(McpServers.HEADER_RULE, 12, app.MUTED, false));
        form.addView(app.text("The value is stored using Android Keystore encryption. " + McpServers.KEPT + " keeps the stored value.", 12, app.MUTED, false));
        app.space(form, 14);
        form.addView(app.button("Save and fetch tools", true, () -> {
            if (app.deleting) { app.toast("Wait for the change to finish"); return; }
            try {
                LinkedHashMap<String,String> values = McpServers.parseHeaders(headers.getText().toString(),
                    existing == null || existing.keyError ? null : existing.headers);
                app.hideKeyboard(name);
                String saved;
                if (existing == null) saved = app.store.addServer(name.getText().toString(), url.getText().toString(), values).id;
                else {
                    boolean changed = McpServers.changed(existing, name.getText().toString(), url.getText().toString(), values);
                    boolean moved = !existing.url.equals(url.getText().toString().trim());
                    app.store.updateServer(existing.id, name.getText().toString(), url.getText().toString(), values);
                    saved = existing.id;
                    if (moved) app.toast("New URL: its granted tools ask again.");
                    if (changed) {
                        View screen = app.frame;
                        app.applyServerChange(saved, () -> {
                            McpServers.Server now = app.store.findServer(saved);
                            if (app.frame == screen) refresh(saved);
                            else if (now != null) fetch(now, app::toast);
                        });
                        return;
                    }
                }
                refresh(saved);
            } catch (Exception ex) { app.alert("Server error", ex.getMessage()); }
        }));
        if (!message.isEmpty()) {
            app.space(form, 10);
            form.addView(app.text(message, 13, app.MUTED, false));
        }
        if (existing == null) return;
        app.space(form, 10);
        form.addView(app.button("Refresh tools and skills", false, () -> refresh(existing.id)));
        app.space(form, 8);
        TextView delete = app.button("Delete server", false, () -> app.confirm("Delete server?",
            "\"" + existing.name + "\" and its grants are removed from every profile." + keptSkills(existing), () -> {
                if (app.deleting) { app.toast("Wait for the change to finish"); return; }
                try { app.store.removeServer(existing.id); }
                catch (Exception ex) { app.alert("Delete error", ex.getMessage()); return; }
                app.applyServerChange(existing.id, app::showSettings);
            }));
        delete.setTextColor(app.RED);
        form.addView(delete);
        app.space(form, 18);
        form.addView(app.heading("Tools"));
        if (existing.tools.isEmpty()) form.addView(app.text("None fetched yet.", 14, app.MUTED, false));
        for (McpServers.Tool t : existing.tools) {
            app.space(form, 8);
            form.addView(app.text(McpServers.clean(t.name), 14, app.WHITE, true));
            if (!t.description.isEmpty()) form.addView(app.text(McpServers.clean(t.description), 12, app.MUTED, false));
        }
        app.space(form, 18);
        skillsSection(form, existing);
    }

    private String keptSkills(McpServers.Server server) {
        StringBuilder names = new StringBuilder();
        for (Store.Skill s : app.store.skillsFrom(server.id))
            names.append(names.length() == 0 ? "" : ", ").append(s.name.isEmpty() ? s.uri + " (not approved yet)" : s.name);
        return names.length() == 0 ? "" : "\n\nThese skills imported from it stay, without updates: " + names + ".";
    }

    private void skillsSection(LinearLayout form, McpServers.Server server) {
        form.addView(app.heading("Skills"));
        Listed last = listed.get(server.id);
        SkillLibrary library = app.sessions == null ? null : app.sessions.skills;
        if (library == null || last == null || !last.url.equals(server.url) || !last.headers.equals(hash(server.headers))) {
            form.addView(app.text("Refresh to see the skills this server offers, and updates of the ones you imported.", 14, app.MUTED, false));
            return;
        }
        if (last.skills.problem != null) form.addView(app.text(last.skills.problem, 13, app.AMBER, false));
        else if (last.skills.skills.isEmpty()) form.addView(app.text("This server offers no skills.", 14, app.MUTED, false));
        for (McpSkills.Entry e : last.skills.skills) {
            app.space(form, 12);
            form.addView(app.text(McpServers.clean(e.name.isEmpty() ? e.uri : e.name), 14, app.WHITE, true));
            if (!e.description.isEmpty()) {
                TextView description = app.text(McpServers.clean(e.description), 12, app.MUTED, false);
                description.setMaxLines(4);
                description.setEllipsize(android.text.TextUtils.TruncateAt.END);
                form.addView(description);
            }
            form.addView(app.text(e.uri, 11, app.MUTED, false));
            String state = library.importState(server.id, e);
            if (state.equals(SkillLibrary.PENDING)) {
                Store.Skill skill = app.store.findImported(server.id, e.uri);
                form.addView(app.text("Waiting for your approval", 12, app.AMBER, false));
                app.space(form, 4);
                form.addView(app.button("Review", false, () -> app.approvalsUi.showSkillApproval(skill.id)));
                continue;
            }
            if (state.equals(SkillLibrary.CURRENT)) { form.addView(app.text("Imported, up to date", 12, app.GREEN, false)); continue; }
            boolean update = state.equals(SkillLibrary.UPDATE);
            if (update) form.addView(app.text("Imported; the server has a different version", 12, app.AMBER, false));
            if (e.problem != null) { form.addView(app.text("Can't be imported. " + e.problem, 12, app.AMBER, false)); continue; }
            app.space(form, 4);
            form.addView(app.button(update ? "Import update" : "Import", false, () -> app.skillsUi.importFromServer(server, e, last.skills.modern)));
        }
    }

    private void refresh(String id) {
        if (app.deleting) { app.toast("Wait for the change to finish"); return; }
        McpServers.Server server = app.store.findServer(id);
        if (server == null) return;
        if (server.keyError) { showForm(id, "Enter the header values again first."); return; }
        showForm(id, "Fetching tools and skills…");
        View screen = app.frame;
        fetch(server, message -> { if (app.frame == screen && !app.isDestroyed()) showForm(id, message); });
    }

    private interface Done { void done(String message); }

    private void fetch(McpServers.Server server, Done after) {
        final String id = server.id, url = server.url;
        final LinkedHashMap<String,String> headers = new LinkedHashMap<>(server.headers);
        final SessionManager sessions = SessionManager.INSTANCE;
        final int request = requests.begin(id);
        new Thread(() -> {
            McpClient.Listing answer = null;
            String error = "";
            try { answer = McpClient.list(url, headers, TIMEOUT_MS); }
            catch (Exception ex) {
                error = ex instanceof java.net.SocketTimeoutException ? "The server did not answer in time."
                    : McpServers.redact(String.valueOf(ex.getMessage()), headers.values());
            }
            final List<McpServers.Tool> list = answer == null ? null : answer.tools;
            final McpSkills.Listing skills = answer == null ? null : answer.skills;
            final String problem = error;
            sessions.main.post(() -> {
                // The store of the current screen; the server may have changed meanwhile.
                Store store = sessions.store;
                McpServers.Server now = store == null ? null : store.findServer(id);
                if (!requests.is(id, request) || now == null || !now.url.equals(url) || !now.headers.equals(headers)) return;
                if (skills == null) { after.done("Could not fetch the tools: " + problem); return; }
                listed.put(id, new Listed(url, headers, skills));
                // Skills but no tools: the server has no session protocol.
                if (list == null) { after.done("The server gave no tools over the session protocol; those saved here are kept."); return; }
                List<String> lost;
                try { lost = store.setServerTools(id, list); }
                catch (Exception ex) { after.done("Could not save the tools: " + ex.getMessage()); return; }
                String message = "Fetched " + list.size() + " tool" + (list.size() == 1 ? "" : "s") + ". New tools are off until you grant them.";
                if (lost.isEmpty()) after.done(message);
                else if (app.isDestroyed() || app.deleting) sessions.restartUsing(id, null);
                else app.applyServerChange(id, () -> after.done(message));
            });
        }, "mcp-tools").start();
    }

    private void paste() {
        if (app.deleting) { app.toast("Wait for the change to finish"); return; }
        EditText input = new EditText(app);
        secretInput(input);
        input.setHint("{\"mcpServers\": {\"name\": {\"url\": \"…\", \"headers\": {…}}}}");
        input.setMinLines(6);
        input.setMaxLines(12);
        new AlertDialog.Builder(app).setTitle("Paste mcpServers JSON").setView(input)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Add", (d, which) -> addPasted(input.getText().toString())).show();
    }

    private void addPasted(String text) {
        McpServers.Pasted pasted;
        try { pasted = McpServers.parsePaste(text); }
        catch (Exception ex) { app.alert("Paste error", ex.getMessage()); return; }
        StringBuilder report = new StringBuilder();
        ArrayList<McpServers.Server> added = new ArrayList<>();
        for (McpServers.Server s : pasted.servers) {
            try {
                McpServers.Server saved = app.store.addServer(s.name, s.url, s.headers);
                added.add(saved);
                report.append("Added ").append(saved.name).append('\n');
                if (McpServers.isCleartext(saved.url)) report.append(McpServers.CLEARTEXT_WARNING).append('\n');
            } catch (Exception ex) { pasted.skipped.add(s.name + ": " + ex.getMessage()); }
        }
        for (String skipped : pasted.skipped) report.append("Skipped ").append(skipped).append('\n');
        app.showSettings();
        app.alert("Pasted servers", report.length() == 0 ? "The JSON has no servers." : report.toString().trim());
        final View[] screen = {app.frame};
        for (McpServers.Server s : added) fetch(s, message -> {
            if (app.isDestroyed() || app.deleting) return;
            app.toast(s.name + ": " + message);
            if (app.frame == screen[0]) { app.showSettings(); screen[0] = app.frame; }
        });
    }

    // ---- profile editor ----

    void profileSection(LinearLayout form, Map<String,String> grants, Set<String> picked, Store.Profile existing) {
        form.addView(app.text("MCP servers", 14, app.WHITE, true));
        app.space(form, 4);
        form.addView(app.text(app.store.mcpServers.isEmpty() ? "Add servers in Settings."
            : "Pick a server, then grant its tools one by one.", 13, app.MUTED, false));
        app.space(form, 10);
        LinearLayout box = app.column();
        form.addView(box);
        app.space(form, 18);
        render(box, grants, picked, existing, new HashSet<String>());
    }

    private void render(LinearLayout box, Map<String,String> grants, Set<String> picked, Store.Profile existing, Set<String> open) {
        box.removeAllViews();
        Runnable again = () -> render(box, grants, picked, existing, open);
        for (McpServers.Server server : app.store.mcpServers) {
            boolean on = picked.contains(server.id), expanded = on && open.contains(server.id);
            LinkedHashMap<String,String> names = McpServers.engineNames(server);
            int granted = 0;
            for (String name : names.values()) if (grants.get(name) != null) granted++;
            LinearLayout card = app.column();
            app.pad(card, 15, 12);
            card.setBackground(app.shape(app.PANEL, app.LINE, 12));
            LinearLayout head = app.row();
            LinearLayout title = app.column();
            title.addView(app.text((on ? (expanded ? "▾ " : "▸ ") : "") + server.name, 16, app.WHITE, true));
            title.addView(app.text(!on ? summary(server) : granted + " of " + names.size() + " tools granted", 12, app.MUTED, false));
            title.setClickable(true);
            title.setOnClickListener(v -> { if (!open.remove(server.id)) open.add(server.id); again.run(); });
            app.expand(head, title);
            Switch pick = new Switch(app);
            pick.setChecked(on);
            pick.setContentDescription("Use " + server.name);
            pick.setOnCheckedChangeListener((v, checked) -> {
                if (checked) { picked.add(server.id); open.add(server.id); }
                else { picked.remove(server.id); for (String name : names.values()) grants.remove(name); }
                again.run();
            });
            head.addView(pick);
            card.addView(head);
            if (expanded) for (McpServers.Tool tool : server.tools) toolRow(card, tool, names.get(tool.name), grants, existing, again);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.bottomMargin = app.dp(8);
            box.addView(card, lp);
        }
    }

    private void toolRow(LinearLayout card, McpServers.Tool tool, String name, Map<String,String> grants,
            Store.Profile existing, Runnable again) {
        String level = grants.get(name);
        LinearLayout box = app.column();
        app.pad(box, 0, 8);
        box.addView(app.text(McpServers.clean(tool.name), 15, app.WHITE, true));
        if (!tool.description.isEmpty()) {
            TextView description = app.text(McpServers.clean(tool.description), 12, app.MUTED, false);
            description.setMaxLines(3);
            description.setEllipsize(android.text.TextUtils.TruncateAt.END);
            box.addView(description);
        }
        if (name == null) {
            box.addView(app.text("Cannot be granted: its name clashes with another tool's.", 12, app.AMBER, false));
            card.addView(box);
            return;
        }
        LinearLayout choices = app.row();
        choices.setBackground(app.shape(app.BG, app.LINE, 9));
        app.pad(choices, 2, 2);
        String[] values = {null, Store.GRANT_ASK, Store.GRANT_ALLOW}, labels = {"Off", "Ask", "Allow"};
        for (int i = 0; i < values.length; i++) {
            String value = values[i];
            boolean selected = value == null ? level == null : value.equals(level);
            TextView chip = app.text(labels[i], 12, selected ? app.INK : app.MUTED, true);
            app.pad(chip, 14, 6);
            chip.setClickable(true);
            chip.setBackground(app.shape(!selected ? app.BG : value == null ? app.MUTED
                : value.equals(Store.GRANT_ASK) ? app.AMBER : app.GREEN, 0, 7));
            chip.setOnClickListener(v -> { if (value == null) grants.remove(name); else grants.put(name, value); again.run(); });
            choices.addView(chip);
        }
        app.space(box, 4);
        box.addView(choices, new LinearLayout.LayoutParams(-2, -2));
        if (Store.GRANT_ASK.equals(level) && existing != null) for (Store.Rule rule : app.store.rulesFor(existing, name)) {
            LinearLayout r = app.row();
            app.pad(r, 0, 6);
            app.expand(r, app.text("↷ " + Grants.ruleSentence(rule), 12, app.GREEN, false));
            app.marginLeft(r, app.button("Delete", false, () -> {
                try { app.store.deleteRule(existing.id, rule); again.run(); }
                catch (Exception ex) { app.toast(ex.getMessage()); }
            }), 8);
            box.addView(r);
        }
        card.addView(box);
    }

    // "HassTurnOn on home-assistant" for the confirmation sheet; other tools keep their name.
    String describe(Store.Profile profile, String engineName) {
        for (McpServers.Server server : app.store.serversFor(profile))
            for (Map.Entry<String,String> e : McpServers.engineNames(server).entrySet())
                if (e.getValue().equals(engineName)) return McpServers.clean(e.getKey()) + " on " + server.name;
        return engineName;
    }
}
