package nl.fiechtor.agent;

import android.app.AlertDialog;
import android.widget.*;
import java.io.IOException;
import java.util.*;

// Which screen a Settings key names, and the category screens that have no class of their
// own: Voice & wake words, Tools & add-ons, Chat & confirmations, Files & storage and About.
final class Screens {
    private final MainActivity app;
    Screens(MainActivity app) { this.app = app; }

    private SettingsUi ui() { return app.settingsUi; }

    // The screens from the main page down to a target, such as a search result.
    List<String> path(String target) {
        ArrayList<String> out = new ArrayList<>();
        String category = SettingsUi.scope(target);
        if (target.startsWith("category:")) out.add(target);
        else if (target.startsWith("profile:")) {
            out.add("category:" + SettingsSearch.PROFILES);
            int slash = target.indexOf('/');
            if (slash >= 0) out.add(target.substring(0, slash));
            out.add(target);
        } else {
            if (category != null) out.add("category:" + category);
            if (target.startsWith("wake:") && !target.equals("wake:listening") && !target.equals("wake:training")
                    && !target.equals("wake:diagnostics") && !target.equals("wake:words")
                    && !target.equals("wake:clips")) out.add("wake:words");
            if (target.startsWith("server:")) out.add("tools:mcp");
            if (target.startsWith("extension:")) out.add("tools:extensions");
            out.add(target);
        }
        return out;
    }

    String title(String key) {
        if (key.startsWith("category:")) return SettingsSearch.title(key.substring(9));
        if (key.startsWith("profile:")) return app.profilesUi.title(key);
        if (key.equals("providers:add")) return "Add provider";
        if (key.startsWith("provider:")) return app.providerUi.title(key);
        if (key.startsWith("wake:")) return app.wakeUi.title(key);
        if (key.startsWith("server:")) return app.mcpUi.title(key);
        if (key.startsWith("extension:")) return app.extensionsUi.title(key);
        switch (key) {
            case "tools:mcp": return "MCP servers";
            case "tools:skills": return "Skills";
            case "tools:extensions": return "Extensions";
            case "tools:waiting": return "Waiting for approval";
            default: return "Settings";
        }
    }

    void draw(String key, LinearLayout form) {
        if (key.startsWith("profile:")) app.profilesUi.editor(form, key);
        else if (key.equals("providers:add")) app.providerUi.add(form);
        else if (key.startsWith("provider:")) app.providerUi.form(form, key);
        else if (key.startsWith("wake:")) app.wakeUi.draw(key, form);
        else if (key.startsWith("server:")) app.mcpUi.form(form, key);
        else if (key.startsWith("extension:")) app.extensionsUi.page(form, key);
        else if (key.equals("tools:mcp")) app.mcpUi.list(form);
        else if (key.equals("tools:skills")) app.skillsUi.list(form);
        else if (key.equals("tools:extensions")) app.extensionsUi.list(form);
        else if (key.equals("tools:waiting")) waiting(form);
        else switch (key.substring(9)) {
            case SettingsSearch.PROFILES: app.profilesUi.list(form); break;
            case SettingsSearch.PROVIDERS: app.providerUi.list(form); break;
            case SettingsSearch.VOICE: voice(form); break;
            case SettingsSearch.ROUTING: app.routingUi.screen(form); break;
            case SettingsSearch.TOOLS: tools(form); break;
            case SettingsSearch.CHAT: chat(form); break;
            case SettingsSearch.FILES: files(form); break;
            default: about(form);
        }
    }

    // ---- Voice & wake words ----

    private void voice(LinearLayout form) {
        SettingsDraft.Part part = ui().draft().part("speech", "");
        part.sync("engine", app.store.speechEngine);
        part.sync("recognition", app.store.recognitionEngine);
        part.sync("style", app.store.voiceStyle);
        part.saver = new SettingsDraft.Saver() {
            @Override String screen(SettingsDraft.Part p) { return "category:" + SettingsSearch.VOICE; }
            @Override SettingsDraft.Step save(SettingsDraft.Part p) {
                app.setSpeechEngine(p.get("engine"));
                app.setRecognitionEngine(p.get("recognition"));
                app.store.setVoiceStyle(p.get("style"));
                return null;
            }
        };
        ui().section(form, "Voice");
        List<String[]> engines = app.speechEngines();
        String[] values = new String[engines.size() + 1], labels = new String[values.length];
        values[0] = "";
        labels[0] = "System default";
        for (int i = 0; i < engines.size(); i++) {
            values[i + 1] = engines.get(i)[0];
            labels[i + 1] = SpeechModels.isModelEngine(engines.get(i)[0]) ? engines.get(i)[1]
                : engines.get(i)[1] + " (" + engines.get(i)[0] + ")";
        }
        if (!part.get("engine").isEmpty() && !Arrays.asList(values).contains(part.get("engine"))) {
            values = Arrays.copyOf(values, values.length + 1);
            labels = Arrays.copyOf(labels, labels.length + 1);
            values[values.length - 1] = part.get("engine");
            labels[labels.length - 1] = SpeechModels.engineLabel(part.get("engine"));
        }
        ui().choice(form, "Speech engine", values, labels, part, "engine", null);
        ui().note(form, "Audio stays on the phone.", "App-wide text-to-speech engine with offline voices, or a downloaded on-device speech model. Audio stays on the phone.");
        app.speechModelsUi.section(form);
        ui().choice(form, "Recognition engine", new String[]{Store.RECOGNITION_ANDROID, Store.RECOGNITION_SHERPA},
            new String[]{"Android on-device", "sherpa-onnx"}, part, "recognition", null);
        ui().note(form, "Recognition stays on the phone.",
            "Android on-device is the default and needs Android 12 or later. sherpa-onnx uses a downloaded English model and never sends audio online. Language is set in each profile (active: "
                + languageForVoice() + ").");
        ui().choice(form, "Voice screen", new String[]{Store.VOICE_HOLOGRAM, Store.VOICE_WAVES, Store.VOICE_HYBRID},
            new String[]{"Hologram", "Waves", "Hybrid"}, part, "style", null);
        Store.Profile active = app.store.activeProfile();
        final String language = active == null ? Voice.DEFAULT_LANGUAGE : Voice.normalizeLanguage(active.voiceLanguage);
        final TextView status = app.text("", 12, app.MUTED, false);
        ui().button(form, "Check recognition model · " + language, () -> app.checkRecognition(language, status));
        form.addView(status);
        ui().note(form, "sherpa-onnx English model · " + SherpaModel.sizeText(),
            "Stored in " + SherpaModel.storedLocation() + ". Downloaded on request; audio stays on the phone. Model: Kroko-ASR community model, CC-BY-SA 4.0.");
        final TextView modelStatus = app.text(app.sherpaModelSummary(), 12, app.MUTED, false);
        form.addView(modelStatus);
        ui().button(form, "Download speech model (" + SherpaModel.sizeText() + ")",
            () -> app.downloadRecognition(language, modelStatus));
        ui().danger(form, "Delete speech model", () -> app.confirm("Delete speech model?",
            "The downloaded English speech model (" + SherpaModel.sizeText() + ") is removed from the phone. You can download it again here.",
            () -> app.deleteSherpaModel(modelStatus)));
        app.wakeUi.settingsSection(form);
        assistant(form);
    }

    private String languageForVoice() {
        Store.Profile active = app.store.activeProfile();
        return active == null ? Voice.DEFAULT_LANGUAGE : Voice.normalizeLanguage(active.voiceLanguage);
    }

    // The profile that answers when Agent Lab is the phone's default assistant.
    private void assistant(LinearLayout form) {
        SettingsDraft.Part part = ui().draft().part("assistant", "");
        // A deleted profile answers nothing, so it shows as none.
        String stored = app.assistantProfileId();
        String picked = part.sync("profile", app.store.findProfile(stored) == null ? "" : stored);
        if (!picked.isEmpty() && app.store.findProfile(picked) == null) part.reset("profile");
        part.saver = new SettingsDraft.Saver() {
            @Override String screen(SettingsDraft.Part p) { return "category:" + SettingsSearch.VOICE; }
            @Override SettingsDraft.Step save(SettingsDraft.Part p) {
                app.setAssistantProfile(p.get("profile"));
                return null;
            }
        };
        ui().section(form, "Assistant");
        String[] ids = new String[app.store.profiles.size() + 1], names = new String[ids.length];
        ids[0] = "";
        names[0] = "None";
        for (int i = 1; i < ids.length; i++) {
            ids[i] = app.store.profiles.get(i - 1).id;
            names[i] = app.store.profiles.get(i - 1).name;
        }
        ui().choice(form, "Answering profile", ids, names, part, "profile", null);
        ui().note(form, "Talk to Agent Lab over any app.",
            "Make Agent Lab the phone's default assistant. On a locked phone only your trained voice can run home commands.");
        ui().button(form, "Default assistant setting", app::openAssistantSetting);
    }

    // ---- Tools & add-ons ----

    private void tools(LinearLayout form) {
        int waiting = SettingsSearch.waiting(app.store);
        if (waiting > 0)
            ui().link(form, "Waiting for approval", SettingsSearch.count(waiting, "item"), app.AMBER, () -> ui().open("tools:waiting"));
        ui().link(form, "MCP servers", SettingsSearch.count(app.store.mcpServers.size(), "server"), () -> ui().open("tools:mcp"));
        int skills = app.sessions.skills == null ? 0 : app.sessions.skills.approved().size();
        ui().link(form, "Skills", SettingsSearch.count(skills, "skill"), () -> ui().open("tools:skills"));
        int extensions = app.sessions.extensions == null ? 0 : app.sessions.extensions.approved().size();
        ui().link(form, "Extensions", SettingsSearch.count(extensions, "extension"), () -> ui().open("tools:extensions"));
        ui().note(form, "Profiles pick what they may use.",
            "Add servers, skills and extensions here. Each profile picks its own and grants their tools.");
    }

    private void waiting(LinearLayout form) {
        if (SettingsSearch.waiting(app.store) == 0) { ui().warn(form, "Nothing is waiting.", app.MUTED); return; }
        app.approvalsUi.pending(form);
        app.skillsUi.pending(form);
        app.extensionsUi.pending(form);
    }

    // ---- Chat & confirmations ----

    private void chat(LinearLayout form) {
        SettingsDraft.Part part = ui().draft().part("chat", "");
        part.sync("timeout", String.valueOf(app.store.confirmTimeoutSeconds));
        part.sync("thinking", app.store.showThinking ? "1" : "");
        part.saver = new SettingsDraft.Saver() {
            @Override String screen(SettingsDraft.Part p) { return "category:" + SettingsSearch.CHAT; }
            @Override SettingsDraft.Step save(SettingsDraft.Part p) {
                app.store.setConfirmTimeout(Integer.parseInt(p.get("timeout")));
                app.store.setShowThinking(p.on("thinking"));
                return null;
            }
        };
        LinkedHashSet<Integer> seconds = new LinkedHashSet<>(Arrays.asList(15, 30, 60, 120, 300));
        seconds.add(app.store.confirmTimeoutSeconds);
        String[] values = new String[seconds.size()], labels = new String[seconds.size()];
        int i = 0;
        for (int s : seconds) {
            values[i] = String.valueOf(s);
            labels[i++] = SettingsSearch.timeoutLabel(s);
        }
        ui().section(form, "Confirmations");
        ui().choice(form, "Confirmation timeout", values, labels, part, "timeout", null);
        ui().note(form, "An unanswered Ask call is refused.", "With no answer in this time, an Ask call is refused.");
        ui().section(form, "Chat");
        ui().toggle(form, "Show thinking", null, part, "thinking", null);
        ui().note(form, "What the model writes while it thinks.",
            "Shown in each reply's steps. App-wide; a profile's thinking level is separate.");
    }

    // ---- Files & storage ----

    private void files(LinearLayout form) {
        ui().section(form, "Shared files");
        ui().note(form, "Each profile has a private workspace.",
            "Attached and shared files go to inbox/. Files in outbox/ are copied to the profile's folder under Documents/AgentLab/.");
        app.filesAccessStatus = ui().warn(form, "", app.AMBER);
        app.filesAccessButton = app.button("", false, app::requestAllFilesAccess);
        ui().add(form, app.filesAccessButton);
        app.updateFilesAccessText();

        ui().section(form, "Quarantine");
        SettingsDraft.Part part = ui().draft().part("files", "");
        part.sync("retention", String.valueOf(app.retentionDays));
        part.saver = new SettingsDraft.Saver() {
            @Override String screen(SettingsDraft.Part p) { return "category:" + SettingsSearch.FILES; }
            @Override SettingsDraft.Step save(SettingsDraft.Part p) {
                app.setRetention(Integer.parseInt(p.get("retention")));
                return null;
            }
        };
        ui().warn(form, Quarantine.formatSize(app.quarantine.size()) + " held", app.MUTED);
        int[] days = {0, 30, 90, 365};
        String[] values = new String[days.length], labels = new String[days.length];
        for (int i = 0; i < days.length; i++) {
            values[i] = String.valueOf(days[i]);
            labels[i] = SettingsSearch.retentionLabel(days[i]);
        }
        ui().choice(form, "Keep deleted items", values, labels, part, "retention", null);
        ui().note(form, "No agent can read quarantine.",
            "Deleted profiles, sessions, skills and extensions are kept here. No agent can read them.");
        List<Quarantine.Item> items = app.quarantine.list();
        if (items.isEmpty()) ui().warn(form, "Nothing deleted yet.", app.MUTED);
        for (Quarantine.Item item : items) {
            String kind = Quarantine.KIND_PROFILE.equals(item.kind) ? "Profile" : Quarantine.KIND_SESSION.equals(item.kind) ? "Session"
                : Quarantine.KIND_EXTENSION.equals(item.kind) ? "Extension" : "Skill";
            LinearLayout card = app.column();
            app.pad(card, 14, 11);
            card.setBackground(app.shape(app.PANEL, app.LINE, 12));
            card.addView(app.text(item.label.isEmpty() ? "Untitled" : item.label, 16, app.FG, true));
            app.space(card, 3);
            card.addView(app.text(kind + " · " + app.date(item.time), 12, app.MUTED, false));
            app.space(card, 8);
            LinearLayout actions = app.row();
            actions.addView(app.button("Restore", false, () -> app.restore(item)));
            app.marginLeft(actions, app.button("Delete forever", false, () -> {
                try { app.quarantine.purge(item); ui().refresh(); }
                catch (IOException ex) { app.alert("Delete error", ex.getMessage()); }
            }), 6);
            card.addView(actions);
            ui().add(form, card);
        }
    }

    // ---- About ----

    private void about(LinearLayout form) {
        ui().item(form, "Agent Lab " + app.version(), "Pi-Bolt · arm64", app.GREEN, null);
        ui().note(form, "Bundled native engine.",
            "Bundled native engine, JSON-RPC, gate-checked tools. No Termux or MCP server required.");
        ui().warn(form, app.runtimeState(), app.FG);
        ui().button(form, "Third-party licenses", () -> {
            try {
                String notice = Engine.read(app.getAssets().open("engine/licenses/THIRD_PARTY_NOTICES.md"));
                notice += "\n\nopensec-pi-todo 2.13.2 (Apache-2.0)\n" + Engine.read(app.getAssets().open("todo/NOTICE"))
                    + "\n\n" + Engine.read(app.getAssets().open("todo/LICENSE"));
                notice += "\n\ncc-safety-net 2.11.0 (MIT)\n" + Engine.read(app.getAssets().open("ccsn/LICENSE"));
                notice += "\n\n" + Engine.read(app.getAssets().open("licenses/LIBRARIES.md")) + "\n"
                    + Engine.read(app.getAssets().open("licenses/Apache-2.0"));
                app.sheet(new AlertDialog.Builder(app).setTitle("Third-party licenses").setMessage(notice).setPositiveButton("Close", null));
            } catch (Exception e) { app.toast("License files are included in APK assets."); }
        });
    }
}
