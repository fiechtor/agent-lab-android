package nl.fiechtor.agent;

import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.*;
import java.util.*;

// The Profiles screen and the profile editor with its subpages. The editor's values are one
// draft per profile, saved as a whole.
final class ProfilesUi {
    static final String NEW = "new";
    private static final String[] SUBPAGES = {"prompt", "model", "voice", "routing", "tools", "addons"};
    private final MainActivity app;
    // Thinking levels the model lists, by provider and model; null when it lists none.
    private final HashMap<String,List<String>> levels = new HashMap<>();
    // Model lists that could not be loaded; tried again after a visit to the editor's main page.
    private final Set<String> failed = new HashSet<>();
    private final HashSet<String> open = new HashSet<>();

    ProfilesUi(MainActivity app) { this.app = app; }

    private SettingsUi ui() { return app.settingsUi; }

    // ---- the list ----

    void list(LinearLayout form) {
        if (app.store.profiles.isEmpty()) ui().warn(form, "No profiles yet.", app.MUTED);
        for (Store.Profile p : app.store.profiles) {
            Store.Provider provider = app.store.providerFor(p);
            String sub = provider == null ? "No provider" : provider.needsSignIn() ? provider.label() + " · needs sign-in"
                : provider.label() + " · " + (p.model == null || p.model.isEmpty() ? "No model" : p.model);
            LinearLayout r = ui().item(form, p.name, sub, app.MUTED, () -> use(p));
            if (Builder.isBuiltin(p)) mark(r, "BUILT-IN", app.MUTED);
            if (p.id.equals(app.store.activeProfileId)) mark(r, "ACTIVE", app.GREEN);
            r.addView(ui().icon(Icons.PENCIL, "Edit " + p.name, () -> ui().open("profile:" + p.id)));
        }
        ui().button(form, "Add profile", () -> {
            if (app.store.providers.isEmpty()) { app.toast("Add a provider first"); return; }
            ui().open("profile:" + NEW);
        });
    }
    private void mark(LinearLayout row, String text, int color) {
        TextView t = app.text(text, 11, color, true);
        app.pad(t, 6, 4);
        row.addView(t);
    }
    private void use(Store.Profile p) {
        if (app.deleting) { app.toast("Wait for the deletion to finish"); return; }
        // The active profile keeps the session that is open.
        if (p.id.equals(app.store.activeProfileId)) app.showChat();
        else app.switchProfile(p.id);
    }

    // ---- the editor's draft ----

    static String id(String key) {
        int slash = key.indexOf('/');
        return key.substring("profile:".length(), slash < 0 ? key.length() : slash);
    }
    static String sub(String key) {
        int slash = key.indexOf('/');
        return slash < 0 ? "" : key.substring(slash + 1);
    }
    String title(String key) {
        switch (sub(key)) {
            case "prompt": return "System prompt";
            case "model": return "Model";
            case "voice": return "Voice";
            case "routing": return "Routing";
            case "tools": return "Tools";
            case "addons": return "MCP, skills, extensions";
            default: {
                Store.Profile p = app.store.findProfile(id(key));
                return p == null ? "New profile" : p.name;
            }
        }
    }

    private static final class ToolInfo {
        final String name, description;
        ToolInfo(String name, String description) { this.name = name; this.description = description; }
    }
    private List<ToolInfo> extensionTools(Store.Extension ext) {
        ArrayList<ToolInfo> out = new ArrayList<>();
        try {
            for (Extensions.Tool t : app.sessions.extensions.approvedManifest(ext).tools) out.add(new ToolInfo(t.name, t.description));
        } catch (Exception ignored) {
            for (String name : ext.tools) out.add(new ToolInfo(name, ""));
        }
        return out;
    }
    private List<Store.Skill> skills() {
        return app.sessions.skills == null ? Collections.<Store.Skill>emptyList() : app.sessions.skills.approved();
    }
    private List<Store.Extension> extensions() {
        return app.sessions.extensions == null ? Collections.<Store.Extension>emptyList() : app.sessions.extensions.approved();
    }

    // Every field is synced on each draw, so a value is there whichever subpage was opened.
    private SettingsDraft.Part sync(SettingsDraft draft, String id) {
        Store.Profile p = id.equals(NEW) ? null : app.store.findProfile(id);
        SettingsDraft.Part part = draft.part("profile", id);
        part.startSync();
        part.sync("name", p == null ? "" : p.name);
        part.sync("prompt", p == null ? Store.DEFAULT_PROMPT : p.systemPrompt);
        Store.Profile active = app.store.activeProfile();
        String first = active != null && app.store.findProvider(active.providerId) != null ? active.providerId
            : app.store.providers.isEmpty() ? "" : app.store.providers.get(0).id;
        part.sync("provider", p == null ? first : p.providerId);
        part.sync("model", p == null ? "" : p.model);
        part.sync("thinking", p == null ? Store.DEFAULT_THINKING : Store.normalizeThinking(p.thinking));
        part.sync("voiceMode", p == null ? Voice.MODE_TEXT : Voice.normalizeMode(p.voiceMode));
        part.sync("voiceLang", p == null ? Voice.DEFAULT_LANGUAGE : Voice.normalizeLanguage(p.voiceLanguage));
        part.sync("voiceName", p == null ? "" : Voice.normalizeVoiceName(p.voiceName));
        part.sync("routeSimple", p != null && p.routeSimpleCommands ? "1" : "");
        part.sync("routeVoice", p == null ? Store.ROUTE_SPEAK : Store.normalizeRouteVoice(p.routeVoice));
        Map<String,String> grants = p == null ? Grants.defaultGrants() : p.grants;
        for (String area : Grants.areas())
            for (Grants.Tool t : Grants.areaTools(area, null)) part.sync("grant:" + t.name, grants.get(t.name));
        Set<String> servers = new HashSet<>();
        for (McpServers.Server s : app.store.serversFor(p)) servers.add(s.id);
        for (McpServers.Server s : app.store.mcpServers) {
            part.sync("server:" + s.id, servers.contains(s.id) ? "1" : "");
            for (String tool : McpServers.engineNames(s).values()) part.sync("grant:" + tool, grants.get(tool));
        }
        for (Store.Skill s : skills()) part.sync("skill:" + s.id, p != null && p.skills.contains(s.id) ? "1" : "");
        for (Store.Extension e : extensions()) {
            part.sync("ext:" + e.id, p != null && p.extensions.contains(e.id) ? "1" : "");
            for (ToolInfo tool : extensionTools(e)) part.sync("grant:" + tool.name, grants.get(tool.name));
        }
        // Grants of tools no card lists are kept as they are.
        if (p != null) for (String tool : p.grants.keySet()) part.sync("grant:" + tool, p.grants.get(tool));
        if (p != null) for (Store.Rule rule : p.rules) part.sync(ruleField(rule), "");
        part.endSync();
        part.saver = new Saver();
        return part;
    }
    private static String ruleField(Store.Rule rule) { return "delrule:" + rule.tool + " " + rule.args; }

    private Set<String> picked(SettingsDraft.Part part, String prefix) {
        LinkedHashSet<String> out = new LinkedHashSet<>();
        for (String field : part.fields(prefix)) if (part.on(field)) out.add(field.substring(prefix.length()));
        return out;
    }
    // The draft's grants, without tools of servers and extensions that are not picked.
    private LinkedHashMap<String,String> grants(SettingsDraft.Part part) {
        HashSet<String> hidden = new HashSet<>();
        for (McpServers.Server s : app.store.mcpServers)
            if (!part.on("server:" + s.id)) hidden.addAll(McpServers.engineNames(s).values());
        for (Store.Extension e : extensions())
            if (!part.on("ext:" + e.id)) for (ToolInfo tool : extensionTools(e)) hidden.add(tool.name);
        LinkedHashMap<String,String> out = new LinkedHashMap<>();
        for (String field : part.fields("grant:")) {
            String tool = field.substring(6);
            if (!part.get(field).isEmpty() && !hidden.contains(tool)) out.put(tool, part.get(field));
        }
        return out;
    }

    private final class Saver extends SettingsDraft.Saver {
        @Override boolean gone(SettingsDraft.Part part) {
            return !part.id.equals(NEW) && app.store.findProfile(part.id) == null;
        }
        @Override String screen(SettingsDraft.Part part) {
            SettingsDraft.Problem problem = check(part);
            boolean model = problem != null && (problem.field.equals("provider") || problem.field.equals("model"));
            return "profile:" + part.id + (model ? "/model" : "");
        }
        @Override SettingsDraft.Problem check(SettingsDraft.Part part) {
            String at = "name";
            try {
                if (!part.id.equals(NEW) && app.store.findProfile(part.id) == null)
                    throw new IllegalArgumentException("Profile not found.");
                String name = Store.checkName(part.get("name"));
                Store.Profile existing = part.id.equals(NEW) ? null : app.store.findProfile(part.id);
                boolean builtin = existing != null && Builder.isBuiltin(existing);
                if (!builtin && Builder.NAME.equalsIgnoreCase(name) && (existing == null || !name.equalsIgnoreCase(existing.name)))
                    throw new IllegalArgumentException("That name is reserved for the built-in Builder.");
                at = "provider";
                if (app.store.findProvider(part.get("provider")) == null) throw new IllegalArgumentException("Choose a provider.");
                at = "model";
                if (part.get("model").trim().isEmpty()) throw new IllegalArgumentException("Choose a model.");
                Store.checkModel(part.get("model"));
                return null;
            } catch (Exception ex) { return new SettingsDraft.Problem(at, ex.getMessage()); }
        }
        @Override SettingsDraft.Step save(SettingsDraft.Part part) throws Exception {
            Store.Profile existing = part.id.equals(NEW) ? null : app.store.findProfile(part.id);
            String name = Store.checkName(part.get("name")), prompt = part.get("prompt").trim(), provider = part.get("provider");
            String model = Store.checkModel(part.get("model")), thinking = Store.normalizeThinking(part.get("thinking"));
            String mode = part.get("voiceMode"), voice = part.get("voiceName"), language = part.get("voiceLang");
            LinkedHashMap<String,String> grants = grants(part);
            Set<String> servers = picked(part, "server:"), skills = picked(part, "skill:"), extensions = picked(part, "ext:");
            String savedId;
            boolean removed = false;
            if (existing == null) {
                savedId = app.store.addProfile(name, prompt, provider, model, thinking, grants, mode, voice, language).id;
                app.publishGuard();
                part.id = savedId;
                ui().renamed("profile:" + NEW, "profile:" + savedId);
                app.store.setProfileServers(savedId, servers);
                app.store.setProfileSkills(savedId, skills);
                app.store.setProfileExtensions(savedId, extensions);
            } else {
                savedId = existing.id;
                ArrayList<Store.Rule> deleted = new ArrayList<>();
                for (Store.Rule rule : existing.rules) if (part.on(ruleField(rule))) deleted.add(rule);
                boolean grantsChanged = !existing.grants.equals(grants);
                for (String tool : existing.grants.keySet()) if (!grants.containsKey(tool)) removed = true;
                for (String skill : existing.skills) if (!skills.contains(skill)) removed = true;
                for (String ext : existing.extensions) if (!extensions.contains(ext)) removed = true;
                app.store.updateProfile(savedId, name, prompt, provider, model, thinking, mode, voice, language);
                app.store.setProfileServers(savedId, servers);
                app.store.setProfileSkills(savedId, skills);
                app.store.setProfileExtensions(savedId, extensions);
                if (grantsChanged) {
                    LinkedHashMap<String,String> changes = new LinkedHashMap<>(grants);
                    for (String tool : existing.grants.keySet()) if (!changes.containsKey(tool)) changes.put(tool, "off");
                    app.store.setGrants(savedId, changes);
                }
                if (!deleted.isEmpty()) app.store.deleteRules(savedId, deleted);
            }
            app.store.setRouteSimpleCommands(savedId, part.on("routeSimple"));
            app.store.setRouteVoice(savedId, part.get("routeVoice"));
            if (app.store.activeProfileId == null || app.store.activeProfileId.isEmpty()) app.store.setActiveProfile(savedId);
            app.scheduleShortcuts();
            if (!savedId.equals(app.store.activeProfileId)) return null;
            final boolean restart = removed;
            return done -> app.applyProfileChange(savedId, restart, done);
        }
    }

    // ---- the editor ----

    void editor(LinearLayout form, String key) {
        String id = id(key);
        Store.Profile existing = id.equals(NEW) ? null : app.store.findProfile(id);
        if (!id.equals(NEW) && existing == null) { ui().warn(form, "That profile no longer exists.", app.MUTED); return; }
        SettingsDraft draft = ui().draft();
        SettingsDraft.Part part = sync(draft, id);
        boolean builtin = existing != null && Builder.isBuiltin(existing);
        switch (sub(key)) {
            case "prompt": prompt(form, part, builtin); break;
            case "model": model(form, part); break;
            case "voice": voice(form, part); break;
            case "routing": routing(form, part); break;
            case "tools": tools(form, part, existing, builtin); break;
            case "addons": addons(form, part, existing); break;
            default: main(form, part, existing, builtin, key);
        }
    }

    private void main(LinearLayout form, SettingsDraft.Part part, Store.Profile existing, boolean builtin, String key) {
        failed.clear();
        EditText name = ui().field(form, "Name", "e.g. Default", part, "name", false);
        if (builtin) { name.setEnabled(false); name.setAlpha(.6f); }
        String prompt = part.get("prompt").trim().replace('\n', ' ');
        Store.Provider provider = app.store.findProvider(part.get("provider"));
        String model = part.get("model").isEmpty() ? "Choose a model"
            : (provider == null ? "" : provider.label() + " · ") + part.get("model") + " · thinking " + part.get("thinking");
        String voice = (Voice.MODE_VOICE.equals(part.get("voiceMode")) ? "Voice" : "Text") + " · " + part.get("voiceLang")
            + (part.get("voiceName").isEmpty() ? "" : " · " + part.get("voiceName"));
        String routing = part.on("routeSimple") ? "Routes simple commands · " + part.get("routeVoice") : "Off";
        LinkedHashMap<String,String> grants = grants(part);
        int tools = 0;
        for (String tool : grants.keySet()) if (Grants.tool(tool) != null) tools++;
        int rules = 0;
        if (existing != null) for (Store.Rule rule : existing.rules) if (!part.on(ruleField(rule))) rules++;
        int[] picks = {picked(part, "server:").size(), picked(part, "skill:").size(), picked(part, "ext:").size()};
        String[] values = {
            prompt.isEmpty() ? "Empty" : prompt, model, voice, routing,
            SettingsSearch.count(tools, "tool") + (rules == 0 ? "" : " · " + SettingsSearch.count(rules, "rule")),
            SettingsSearch.count(picks[0], "server") + " · " + SettingsSearch.count(picks[1], "skill") + " · "
                + SettingsSearch.count(picks[2], "extension")};
        for (int i = 0; i < SUBPAGES.length; i++) {
            final String sub = key + "/" + SUBPAGES[i];
            ui().link(form, title(sub), values[i], () -> ui().open(sub));
        }
        if (existing != null && !builtin) ui().danger(form, "Delete profile", () -> app.deleteProfile(existing));
    }

    private void prompt(LinearLayout form, SettingsDraft.Part part, boolean builtin) {
        EditText prompt = ui().area(form, "System prompt", "Instructions for this profile", part, "prompt");
        if (builtin) ui().button(form, "Reset system prompt", () -> prompt.setText(Builder.DEFAULT_PROMPT));
    }

    private void model(LinearLayout form, SettingsDraft.Part part) {
        Store.Provider provider = app.store.findProvider(part.get("provider"));
        ui().section(form, "Provider");
        for (Store.Provider p : app.store.providers) {
            boolean on = p.id.equals(part.get("provider"));
            LinearLayout r = ui().item(form, p.label(), p.custom() ? p.base : SettingsSearch.providerStatus(p),
                p.keyError || p.needsSignIn() ? app.RED : app.MUTED, () -> {
                    if (p.id.equals(part.get("provider"))) return;
                    part.set("provider", p.id);
                    // Going back to the saved provider brings its model back.
                    if (p.id.equals(part.saved("provider"))) part.reset("model");
                    else part.set("model", "");
                    ui().refresh();
                });
            r.setBackground(app.shape(on ? app.SELECTED : app.PANEL, on ? app.GREEN : app.LINE, 12));
            r.setSelected(on);
        }
        String model = part.get("model");
        ui().link(form, "Model", model.isEmpty() ? "Choose" : model, () ->
            app.showModelSelector("Profile model", app.store.findProvider(part.get("provider")), part.get("model"), false, (picked, listed) -> {
                part.set("model", picked);
                levels.put(part.get("provider") + "\n" + picked, listed == null || listed.isEmpty() ? null : new ArrayList<>(listed));
                ui().refresh();
            }));
        String cache = part.get("provider") + "\n" + model;
        if (provider != null && !provider.custom() && !model.isEmpty() && !levels.containsKey(cache) && !failed.contains(cache)) {
            app.loadModels(provider, false, model, (models, error) -> {
                List<String> found = null;
                if (error == null && models != null)
                    for (ModelCatalog.Model m : models)
                        if (m.id.equals(model) && m.thinkingLevels != null && !m.thinkingLevels.isEmpty()) found = m.thinkingLevels;
                if (app.isDestroyed()) return;
                if (error != null) failed.add(cache);
                else levels.put(cache, found);
                // Also when the page was redrawn while loading.
                if (ui().at("profile:" + part.id + "/model")) ui().refresh();
            });
        }
        boolean unknown = failed.contains(cache) || levels.containsKey(cache) && levels.get(cache) == null;
        List<String> allowed = levels.get(cache) != null ? levels.get(cache) : Arrays.asList(Store.THINKING);
        ui().section(form, "Thinking level");
        String thinking = part.get("thinking");
        boolean offUnsupported = "off".equals(thinking) && (!allowed.contains("off") || unknown);
        // Only a model or provider the owner just chose moves the level.
        if (!offUnsupported && !allowed.contains(thinking) && (part.changed("model") || part.changed("provider"))) {
            thinking = allowed.get(0);
            part.set("thinking", thinking);
        }
        for (int from = 0; from < Store.THINKING.length; from += 4) {
            ArrayList<String> values = new ArrayList<>(), labels = new ArrayList<>();
            for (int i = from; i < Math.min(from + 4, Store.THINKING.length); i++) {
                String level = Store.THINKING[i];
                if (!allowed.contains(level)) continue;
                values.add(level);
                labels.add(level.equals("xhigh") ? "X-High" : Character.toUpperCase(level.charAt(0)) + level.substring(1));
            }
            if (!values.isEmpty()) ui().segments(form, values.toArray(new String[0]), labels.toArray(new String[0]), thinking, value -> {
                part.set("thinking", value);
                ui().refresh();
            });
        }
        if (!offUnsupported && !allowed.contains(thinking))
            ui().warn(form, "The saved level " + thinking + " is not listed for this model.", app.AMBER);
        if (offUnsupported) ui().warn(form, allowed.contains("off") ? "Unlisted model: Off uses provider default."
            : "Off not supported: provider default.", app.AMBER);
    }

    private void voice(LinearLayout form, SettingsDraft.Part part) {
        ui().note(form, "For voice launches and replies.",
            "Default view for a voice launch, the spoken language and the voice. Typed messages still get silent replies.");
        ui().section(form, "Opens as");
        ui().segments(form, new String[]{Voice.MODE_TEXT, Voice.MODE_VOICE}, new String[]{"Text", "Voice"}, part.get("voiceMode"),
            value -> { part.set("voiceMode", value); ui().refresh(); });
        ui().section(form, "Language");
        for (int from = 0; from < Voice.LANGUAGES.length; from += 3) {
            String[] codes = Arrays.copyOfRange(Voice.LANGUAGES, from, Math.min(from + 3, Voice.LANGUAGES.length));
            ui().segments(form, codes, codes, part.get("voiceLang"), code -> {
                part.set("voiceLang", code);
                if (code.equals(part.saved("voiceLang"))) part.reset("voiceName");
                else part.set("voiceName", "");
                ui().refresh();
            });
        }
        String voice = part.get("voiceName");
        ui().link(form, "Voice", voice.isEmpty() ? "System default" : voice, () ->
            app.chooseProfileVoice(part.get("voiceLang"), part.get("voiceName"), picked -> {
                part.set("voiceName", picked);
                ui().refresh();
            }));
    }

    private void routing(LinearLayout form, SettingsDraft.Part part) {
        ui().note(form, "Spoken commands may skip the LLM.",
            "Spoken commands may skip the LLM and use the app-wide decision and extraction models. Off by default.");
        ui().toggle(form, "Route simple commands", null, part, "routeSimple", null);
        ui().section(form, "Result feedback");
        ui().segments(form, new String[]{Store.ROUTE_SPEAK, Store.ROUTE_CHIME, Store.ROUTE_SILENCE},
            new String[]{"Speak", "Chime", "Silence"}, part.get("routeVoice"),
            value -> { part.set("routeVoice", value); ui().refresh(); });
    }

    // ---- tools ----

    private LinearLayout card(LinearLayout form) {
        LinearLayout card = app.column();
        app.pad(card, 15, 12);
        card.setBackground(app.shape(app.PANEL, app.LINE, 12));
        ui().add(form, card);
        return card;
    }
    private void flip(String key) {
        if (!open.remove(key)) open.add(key);
        ui().refresh();
    }
    private List<Store.Rule> rules(Store.Profile existing, String tool) {
        return existing == null ? Collections.<Store.Rule>emptyList() : app.store.rulesFor(existing, tool);
    }

    private void tools(LinearLayout form, SettingsDraft.Part part, Store.Profile existing, boolean builtin) {
        ui().note(form, "Turn on an area to grant its tools.",
            "Reading defaults to Allow; changing, shell, extension and MCP tools default to Ask.");
        if (builtin) ui().note(form, "The Builder also holds its own tools.",
            "The built-in Builder always holds submit_skill and propose_profile_changes. They cannot be granted to another profile or switched off.");
        for (String area : Grants.areas()) {
            List<Grants.Tool> all = Grants.areaTools(area, null);
            int on = 0, rules = 0;
            for (Grants.Tool t : all) {
                if (!part.get("grant:" + t.name).isEmpty()) on++;
                for (Store.Rule rule : rules(existing, t.name)) if (!part.on(ruleField(rule))) rules++;
            }
            String id = "area:" + area;
            boolean expanded = open.contains(id);
            LinearLayout card = card(form);
            LinearLayout head = app.row();
            LinearLayout title = app.column();
            title.addView(app.text((expanded ? "▾ " : "▸ ") + area, 16, app.WHITE, true));
            title.addView(app.text(on + " of " + all.size() + " tools"
                + (rules == 0 ? "" : " · " + SettingsSearch.count(rules, "rule")), 12, app.MUTED, false));
            title.setClickable(true);
            title.setOnClickListener(v -> flip(id));
            app.expand(head, title);
            for (boolean write : new boolean[]{false, true}) {
                List<Grants.Tool> list = Grants.areaTools(area, write);
                if (list.isEmpty()) continue;
                boolean any = false;
                for (Grants.Tool t : list) if (!part.get("grant:" + t.name).isEmpty()) any = true;
                LinearLayout col = app.column();
                col.setGravity(Gravity.CENTER_HORIZONTAL);
                col.addView(app.text(write ? "Write" : "Read", 11, app.MUTED, false));
                Switch sw = new Switch(app);
                sw.setContentDescription(area + (write ? " write" : " read"));
                sw.setChecked(any);
                sw.setOnCheckedChangeListener((v, checked) -> {
                    boolean shell = false;
                    for (Grants.Tool t : list)
                        if (checked && part.get("grant:" + t.name).isEmpty() && Grants.BASH.equals(t.name)) shell = true;
                    Runnable apply = () -> {
                        ArrayList<String> added = new ArrayList<>();
                        for (Grants.Tool t : list) {
                            if (!checked) part.set("grant:" + t.name, "");
                            else if (part.get("grant:" + t.name).isEmpty()) {
                                part.set("grant:" + t.name, t.defaultLevel());
                                added.add(t.name);
                            }
                        }
                        app.requestPhoneAccess(added);
                    };
                    if (shell) app.confirmShellGrant(apply, ui()::refresh);
                    else { apply.run(); ui().refresh(); }
                });
                col.addView(sw);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
                lp.leftMargin = app.dp(10);
                head.addView(col, lp);
            }
            card.addView(head);
            if (expanded) for (Grants.Tool t : all) toolRow(card, t.name, t.name, t.description, part, existing);
        }
    }

    private void toolRow(LinearLayout card, String tool, String title, String description, SettingsDraft.Part part,
            Store.Profile existing) {
        String field = "grant:" + tool, level = part.get(field);
        LinearLayout box = app.column();
        app.pad(box, 0, 8);
        box.addView(app.text(title, 15, app.WHITE, true));
        if (!description.isEmpty()) {
            TextView d = app.text(description, 12, app.MUTED, false);
            d.setMaxLines(3);
            d.setEllipsize(TextUtils.TruncateAt.END);
            box.addView(d);
        }
        LinearLayout choices = app.row();
        choices.setBackground(app.shape(app.BG, app.LINE, 9));
        app.pad(choices, 2, 2);
        String[] values = {"", Store.GRANT_ASK, Store.GRANT_ALLOW}, labels = {"Off", "Ask", "Allow"};
        for (int i = 0; i < values.length; i++) {
            final String value = values[i];
            boolean selected = value.equals(level);
            TextView chip = app.text(labels[i], 12, selected ? app.INK : app.MUTED, true);
            app.pad(chip, 14, 6);
            chip.setClickable(true);
            chip.setSelected(selected);
            chip.setBackground(app.shape(!selected ? app.BG : value.isEmpty() ? app.MUTED
                : value.equals(Store.GRANT_ASK) ? app.AMBER : app.GREEN, 0, 7));
            chip.setOnClickListener(v -> {
                boolean added = !value.isEmpty() && part.get(field).isEmpty();
                Runnable apply = () -> {
                    part.set(field, value);
                    if (added) app.requestPhoneAccess(Collections.singletonList(tool));
                };
                if (added && Grants.BASH.equals(tool)) app.confirmShellGrant(apply, ui()::refresh);
                else { apply.run(); ui().refresh(); }
            });
            choices.addView(chip);
        }
        app.space(box, 4);
        LinearLayout line = app.row();
        line.addView(choices);
        List<Store.Rule> rules = rules(existing, tool);
        String id = "rules:" + tool;
        if (!rules.isEmpty()) {
            boolean frozen = Store.rulesFrozen(level);
            TextView count = app.text((open.contains(id) ? "▾ " : "▸ ") + SettingsSearch.count(rules.size(), "rule")
                + (frozen ? " · frozen" : ""), 12, frozen ? app.MUTED : app.GREEN, true);
            app.pad(count, 10, 8);
            count.setClickable(true);
            count.setOnClickListener(v -> flip(id));
            line.addView(count);
        }
        box.addView(line);
        if (!rules.isEmpty() && open.contains(id)) {
            if (Store.rulesFrozen(level))
                box.addView(app.text("Frozen: no effect until this tool is back on Ask.", 12, app.MUTED, false));
            for (Store.Rule rule : rules) {
                String delete = ruleField(rule);
                boolean gone = part.on(delete);
                LinearLayout r = app.row();
                app.pad(r, 0, 6);
                app.expand(r, app.text("↷ " + Grants.ruleSentence(rule) + (gone ? "\nDeleted when you save." : ""), 12,
                    gone ? app.RED : Store.rulesFrozen(level) ? app.MUTED : app.GREEN, false));
                app.marginLeft(r, app.button(gone ? "Undo" : "Delete", false, () -> {
                    part.set(delete, gone ? "" : "1");
                    ui().refresh();
                }), 8);
                box.addView(r);
            }
        }
        card.addView(box);
    }

    // ---- MCP servers, skills and extensions ----

    private void addons(LinearLayout form, SettingsDraft.Part part, Store.Profile existing) {
        ui().section(form, "MCP servers");
        if (app.store.mcpServers.isEmpty()) ui().warn(form, "Add servers under Tools & add-ons.", app.MUTED);
        for (McpServers.Server server : app.store.mcpServers) {
            LinkedHashMap<String,String> names = McpServers.engineNames(server);
            LinearLayout card = pickCard(form, part, "server:" + server.id, server.name, names.values(),
                server.tools.isEmpty() ? "No tools fetched" : SettingsSearch.count(server.tools.size(), "tool"));
            if (card == null) continue;
            for (McpServers.Tool tool : server.tools) {
                String name = names.get(tool.name);
                if (name == null) {
                    card.addView(app.text(McpServers.clean(tool.name), 15, app.WHITE, true));
                    card.addView(app.text("Cannot be granted: its name clashes with another tool's.", 12, app.AMBER, false));
                } else toolRow(card, name, McpServers.clean(tool.name), McpServers.clean(tool.description), part, existing);
            }
        }
        ui().section(form, "Skills");
        if (skills().isEmpty()) ui().warn(form, "No skills yet. Add one under Tools & add-ons.", app.MUTED);
        else ui().note(form, "Pick the shared skills this profile may use.", "Removing a picked skill stops a running reply for this profile.");
        for (Store.Skill skill : skills()) {
            boolean there = skill.imported() && app.store.findServer(skill.serverId) != null;
            String from = !skill.imported() ? ""
                : "From " + app.store.skillServer(skill) + (there ? "" : " · server deleted, no updates") + "\n";
            ui().toggle(form, skill.name, from + McpServers.clean(skill.description), part, "skill:" + skill.id, null);
            if (there && !part.on("server:" + skill.serverId))
                ui().warn(form, "That server is not picked in this profile, so its tools are missing here.", app.AMBER);
        }
        ui().section(form, "Extensions");
        if (extensions().isEmpty()) ui().warn(form, "No approved extensions yet. The Builder submits them for your approval.", app.MUTED);
        for (Store.Extension ext : extensions()) {
            List<ToolInfo> tools = extensionTools(ext);
            ArrayList<String> names = new ArrayList<>();
            for (ToolInfo tool : tools) names.add(tool.name);
            LinearLayout card = pickCard(form, part, "ext:" + ext.id, ext.name, names, SettingsSearch.count(tools.size(), "tool"));
            if (card == null) continue;
            for (ToolInfo tool : tools)
                toolRow(card, tool.name, tool.name, McpServers.clean(tool.description == null ? "" : tool.description), part, existing);
        }
    }

    // A server or extension with its pick switch; the card when its tools are shown, else null.
    private LinearLayout pickCard(LinearLayout form, SettingsDraft.Part part, String field, String name,
            Collection<String> tools, String summary) {
        boolean on = part.on(field), expanded = on && open.contains(field);
        int granted = 0;
        for (String tool : tools) if (!part.get("grant:" + tool).isEmpty()) granted++;
        LinearLayout card = card(form);
        LinearLayout head = app.row();
        LinearLayout title = app.column();
        title.addView(app.text((on ? (expanded ? "▾ " : "▸ ") : "") + name, 16, app.WHITE, true));
        title.addView(app.text(on ? granted + " of " + tools.size() + " tools granted" : summary, 12, app.MUTED, false));
        title.setClickable(true);
        title.setOnClickListener(v -> flip(field));
        app.expand(head, title);
        Switch pick = new Switch(app);
        pick.setChecked(on);
        pick.setContentDescription("Use " + name);
        pick.setOnCheckedChangeListener((v, checked) -> {
            part.set(field, checked ? "1" : "");
            if (checked) open.add(field);
            else for (String tool : tools) part.reset("grant:" + tool);
            ui().refresh();
        });
        head.addView(pick);
        card.addView(head);
        return expanded ? card : null;
    }
}
