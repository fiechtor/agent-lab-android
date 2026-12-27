package nl.fiechtor.agent;

import android.app.AlertDialog;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.View;
import android.widget.*;
import java.util.*;

// The MCP screens: the shared server list in Settings and the server form. Tool lists are
// fetched off the UI thread. Picks and grants are in the profile editor.
final class McpUi {
    private static final int TIMEOUT_MS = 10000;
    // Shared by all screens: a new activity must not let an older request save.
    private static final McpServers.Latest requests = new McpServers.Latest();
    private final MainActivity app;
    private final HashMap<String,String> messages = new HashMap<>();

    McpUi(MainActivity app) { this.app = app; }

    private SettingsUi ui() { return app.settingsUi; }

    private String summary(McpServers.Server s) {
        return s.tools.isEmpty() ? "No tools fetched" : s.tools.size() + " tool" + (s.tools.size() == 1 ? "" : "s");
    }

    void list(LinearLayout form) {
        if (app.store.mcpServers.isEmpty())
            ui().warn(form, "No servers yet. A server gives profiles the tools you grant them.", app.MUTED);
        SettingsDraft draft = ui().draft();
        for (McpServers.Server s : app.store.mcpServers) {
            SettingsDraft.Part part = draft.find("server", s.id);
            String value = s.url + "\n" + summary(s) + (s.keyError ? " · Token unavailable" : "")
                + (McpServers.isCleartext(s.url) ? " · Unencrypted HTTP" : "")
                + (part != null && part.changes() > 0 ? " · unsaved changes" : "");
            ui().link(form, s.name, value, s.keyError ? app.RED : McpServers.isCleartext(s.url) ? app.AMBER : app.MUTED,
                () -> ui().open("server:" + s.id));
        }
        SettingsDraft.Part unsaved = draft.find("server", "new");
        if (unsaved != null && unsaved.changes() > 0)
            ui().link(form, "New server", "Not saved yet", app.AMBER, () -> ui().open("server:new"));
        ui().button(form, "Add server", () -> ui().open("server:new"));
        ui().button(form, "Paste mcpServers JSON", this::paste);
    }

    // Tokens must not reach the keyboard's suggestions or the autofill service.
    private void secretInput(EditText e) {
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        e.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        e.setSaveEnabled(false);
    }

    String title(String key) {
        McpServers.Server s = app.store.findServer(key.substring("server:".length()));
        return s == null ? "Add MCP server" : s.name;
    }

    private static String storedHeaders(McpServers.Server server) {
        StringBuilder stored = new StringBuilder();
        if (server != null) for (String header : server.headers.keySet())
            stored.append(header).append(": ").append(McpServers.KEPT).append('\n');
        return stored.toString().trim();
    }

    void form(LinearLayout form, String key) {
        String id = key.substring("server:".length());
        McpServers.Server existing = id.equals("new") ? null : app.store.findServer(id);
        if (!id.equals("new") && existing == null) { ui().warn(form, "That server no longer exists.", app.MUTED); return; }
        SettingsDraft draft = ui().draft();
        SettingsDraft.Part part = draft.part("server", id);
        part.sync("name", existing == null ? "" : existing.name);
        part.sync("url", existing == null ? "" : existing.url);
        part.sync("headers", storedHeaders(existing));
        part.saver = new Saver();

        ui().note(form, "Streamable HTTP with an Authorization header.", "Streamable HTTP only, with an Authorization header. No OAuth.");
        ui().field(form, "Name", "e.g. home-assistant", part, "name", false);
        EditText url = ui().field(form, "URL", "https://example.com/mcp", part, "url", false);
        TextView warning = ui().warn(form, McpServers.CLEARTEXT_WARNING, app.AMBER);
        url.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            public void onTextChanged(CharSequence s, int a, int b, int c) {}
            public void afterTextChanged(Editable s) {
                warning.setVisibility(McpServers.isCleartext(s.toString().trim()) ? View.VISIBLE : View.GONE);
            }
        });
        warning.setVisibility(McpServers.isCleartext(part.get("url").trim()) ? View.VISIBLE : View.GONE);
        EditText headers = ui().area(form, "Header", "Authorization: Bearer …", part, "headers");
        secretInput(headers);
        headers.setText(part.get("headers"));
        ui().note(form, McpServers.HEADER_RULE,
            "The value is stored using Android Keystore encryption. " + McpServers.KEPT + " keeps the stored value.");
        String message = messages.get(id);
        if (message != null) ui().warn(form, message, app.MUTED);
        if (existing == null) {
            ui().danger(form, "Discard", () -> { draft.remove("server", "new"); ui().close("server:new"); });
            return;
        }
        ui().button(form, "Refresh tools", () -> refresh(existing.id));
        ui().danger(form, "Delete server", () -> app.confirm("Delete server?",
            "\"" + existing.name + "\" and its grants are removed from every profile.", () -> {
                if (app.deleting) { app.toast("Wait for the change to finish"); return; }
                try { app.store.removeServer(existing.id); }
                catch (Exception ex) { app.alert("Delete error", ex.getMessage()); return; }
                app.applyServerChange(existing.id, () -> {
                    draft.remove("server", existing.id);
                    if (ui().at("server:" + existing.id)) ui().open("tools:mcp");
                    else ui().refresh();
                });
            }));
        ui().section(form, "Tools");
        if (existing.tools.isEmpty()) ui().warn(form, "None fetched yet.", app.MUTED);
        for (McpServers.Tool t : existing.tools) {
            app.space(form, 8);
            form.addView(app.text(McpServers.clean(t.name), 14, app.WHITE, true));
            if (!t.description.isEmpty()) form.addView(app.text(McpServers.clean(t.description), 12, app.MUTED, false));
        }
    }

    // Saving a server also fetches its tools.
    private final class Saver extends SettingsDraft.Saver {
        @Override String screen(SettingsDraft.Part part) { return "server:" + part.id; }
        @Override boolean gone(SettingsDraft.Part part) { return !part.id.equals("new") && app.store.findServer(part.id) == null; }
        private LinkedHashMap<String,String> headers(SettingsDraft.Part part, McpServers.Server existing) {
            return McpServers.parseHeaders(part.get("headers"),
                existing == null || existing.keyError ? null : existing.headers);
        }
        @Override SettingsDraft.Problem check(SettingsDraft.Part part) {
            String at = "name";
            try {
                McpServers.Server existing = part.id.equals("new") ? null : app.store.findServer(part.id);
                if (!part.id.equals("new") && existing == null) throw new IllegalArgumentException("Server not found.");
                app.store.checkFreeName(McpServers.checkName(part.get("name")), part.id);
                at = "url";
                McpServers.checkUrl(part.get("url"));
                at = "headers";
                McpServers.checkHeaders(headers(part, existing));
                return null;
            } catch (Exception ex) { return new SettingsDraft.Problem(at, ex.getMessage()); }
        }
        @Override SettingsDraft.Step save(SettingsDraft.Part part) throws Exception {
            McpServers.Server existing = part.id.equals("new") ? null : app.store.findServer(part.id);
            LinkedHashMap<String,String> values = headers(part, existing);
            final String saved;
            final boolean changed;
            if (existing == null) {
                saved = app.store.addServer(part.get("name"), part.get("url"), values).id;
                changed = false;
                part.id = saved;
                ui().renamed("server:new", "server:" + saved);
            } else {
                saved = existing.id;
                changed = McpServers.changed(existing, part.get("name"), part.get("url"), values);
                boolean moved = !existing.url.equals(part.get("url").trim());
                app.store.updateServer(saved, part.get("name"), part.get("url"), values);
                if (moved) app.toast("New URL: its granted tools ask again.");
            }
            // The draft shows the stored headers again, without the typed secret.
            part.set("headers", storedHeaders(app.store.findServer(saved)));
            if (!changed) return done -> { done.run(); refresh(saved); };
            return done -> app.applyServerChange(saved, () -> { done.run(); refresh(saved); });
        }
    }

    private void status(String id, String message) {
        messages.put(id, message);
        if (ui().top().equals("server:" + id) || ui().top().equals("tools:mcp")) ui().refresh();
        else app.toast(message);
    }

    private void refresh(String id) {
        if (app.deleting) { app.toast("Wait for the change to finish"); return; }
        McpServers.Server server = app.store.findServer(id);
        if (server == null) return;
        if (server.keyError) { status(id, "Enter the header values again first."); return; }
        status(id, "Fetching tools…");
        fetch(server, message -> { if (!app.isDestroyed() && app.inSettings()) status(id, message); });
    }

    private interface Done { void done(String message); }

    private void fetch(McpServers.Server server, Done after) {
        final String id = server.id, url = server.url;
        final LinkedHashMap<String,String> headers = new LinkedHashMap<>(server.headers);
        final SessionManager sessions = SessionManager.INSTANCE;
        final int request = requests.begin(id);
        new Thread(() -> {
            List<McpServers.Tool> tools = null;
            String error = "";
            try { tools = McpClient.listTools(url, headers, TIMEOUT_MS); }
            catch (Exception ex) {
                error = ex instanceof java.net.SocketTimeoutException ? "The server did not answer in time."
                    : McpServers.redact(String.valueOf(ex.getMessage()), headers.values());
            }
            final List<McpServers.Tool> list = tools;
            final String problem = error;
            sessions.main.post(() -> {
                // The store of the current screen; the server may have changed meanwhile.
                Store store = sessions.store;
                McpServers.Server now = store == null ? null : store.findServer(id);
                if (!requests.is(id, request) || now == null || !now.url.equals(url) || !now.headers.equals(headers)) return;
                if (list == null) { after.done("Could not fetch the tools: " + problem); return; }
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
        ui().refresh();
        app.alert("Pasted servers", report.length() == 0 ? "The JSON has no servers." : report.toString().trim());
        for (McpServers.Server s : added) fetch(s, message -> {
            if (app.isDestroyed() || app.deleting) return;
            app.toast(s.name + ": " + message);
            if (ui().top().equals("tools:mcp")) ui().refresh();
        });
    }

    // "HassTurnOn on home-assistant" for the confirmation sheet; other tools keep their name.
    String describe(Store.Profile profile, String engineName) {
        for (McpServers.Server server : app.store.serversFor(profile))
            for (Map.Entry<String,String> e : McpServers.engineNames(server).entrySet())
                if (e.getValue().equals(engineName)) return McpServers.clean(e.getKey()) + " on " + server.name;
        return engineName;
    }
}
