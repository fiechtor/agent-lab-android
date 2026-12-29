package nl.fiechtor.agent;

import java.util.*;

// What the Settings main page shows without opening a screen: the eight categories, their
// status lines and the search over categories, items and values. Keys, tokens, header
// values, extension settings and system prompt text are never indexed.
// A target names a screen: "category:routing", "profile:<id>/tools", "provider:<id>".
final class SettingsSearch {
    static final String PROFILES = "profiles", PROVIDERS = "providers", VOICE = "voice", ROUTING = "routing",
        TOOLS = "tools", CHAT = "chat", FILES = "files", ABOUT = "about";
    static final String[] CATEGORIES = {PROFILES, PROVIDERS, VOICE, ROUTING, TOOLS, CHAT, FILES, ABOUT};

    static String title(String category) {
        switch (category) {
            case PROFILES: return "Profiles";
            case PROVIDERS: return "Providers";
            case VOICE: return "Voice & wake words";
            case ROUTING: return "Routing";
            case TOOLS: return "Tools & add-ons";
            case CHAT: return "Chat & confirmations";
            case FILES: return "Files & storage";
            default: return "About";
        }
    }

    // What only Android or files know.
    static final class Facts {
        List<WakeStore.WakeWord> wakeWords = new ArrayList<>();
        boolean listening, filesAccess;
        int retentionDays, deletedItems, timedCommands;
        String version = "";
    }

    static final class Entry {
        final String title, value, target;
        Entry(String title, String value, String target) {
            this.title = title; this.value = value == null ? "" : value; this.target = target;
        }
    }

    static String providerStatus(Store.Provider p) {
        if (p.keyError) return "Key unavailable";
        if (p.needsSignIn()) return "Needs sign-in";
        if (p.isOAuth()) return "Signed in";
        return p.custom() ? "Custom endpoint" : "API key saved";
    }

    static String timeoutLabel(int seconds) {
        if (seconds < 60) return seconds + " seconds";
        return count(seconds / 60, "minute");
    }

    static String retentionLabel(int days) { return days == 0 ? "Forever" : days + " days"; }

    static String count(int n, String noun) { return n + " " + noun + (n == 1 ? "" : "s"); }

    static int waiting(Store store) {
        int n = store.proposals.size();
        for (Store.Skill s : store.skills) if (s.pending()) n++;
        for (Store.Extension e : store.extensions) if (e.pending()) n++;
        return n;
    }

    static String status(String category, Store store, Facts facts) {
        switch (category) {
            case PROFILES: {
                if (store.profiles.isEmpty()) return "No profiles yet";
                Store.Profile active = store.activeProfile();
                return count(store.profiles.size(), "profile") + (active == null ? "" : " · " + active.name + " active");
            }
            case PROVIDERS: {
                if (store.providers.isEmpty()) return "No providers yet";
                int broken = 0;
                for (Store.Provider p : store.providers) if (p.keyError || p.needsSignIn()) broken++;
                return count(store.providers.size(), "provider") + (broken == 0 ? "" : " · " + broken + (broken == 1 ? " needs attention" : " need attention"));
            }
            case VOICE:
                return (facts.listening ? "Listening" : "Not listening") + " · " + count(facts.wakeWords.size(), "wake word");
            case ROUTING: {
                McpServers.Server home = store.homeAssistantServer();
                return (home == null ? "No Home Assistant server" : "Home Assistant · " + home.name)
                    + (facts.timedCommands == 0 ? "" : " · " + facts.timedCommands + " timed");
            }
            case TOOLS: {
                int skills = 0, extensions = 0;
                for (Store.Skill s : store.skills) if (s.approved()) skills++;
                for (Store.Extension e : store.extensions) if (e.approved()) extensions++;
                return count(store.mcpServers.size(), "MCP server") + " · " + count(skills, "skill")
                    + " · " + count(extensions, "extension");
            }
            case CHAT:
                return "Ask expires after " + timeoutLabel(store.confirmTimeoutSeconds)
                    + " · thinking " + (store.showThinking ? "shown" : "hidden");
            case FILES:
                return "All files access " + (facts.filesAccess ? "on" : "off") + " · deleted items kept "
                    + (facts.retentionDays == 0 ? "forever" : "for " + retentionLabel(facts.retentionDays));
            default:
                return facts.version.isEmpty() ? "Runtime and licenses" : "Version " + facts.version;
        }
    }

    static List<Entry> index(Store store, Facts facts) {
        ArrayList<Entry> out = new ArrayList<>();
        for (String c : CATEGORIES) out.add(new Entry(title(c), status(c, store, facts), "category:" + c));
        for (Store.Profile p : store.profiles) profile(out, store, p);
        for (Store.Provider p : store.providers) {
            String target = "provider:" + p.id;
            out.add(new Entry(p.label(), providerStatus(p) + (p.custom() ? " · " + p.host() : ""), target));
        }
        for (WakeStore.WakeWord w : facts.wakeWords) {
            Store.Profile p = store.findProfile(w.profileId);
            out.add(new Entry(w.phrase, "Wake word" + (p == null ? "" : " · " + p.name), "wake:" + w.id));
        }
        out.add(new Entry("Speech engine", store.speechEngine.isEmpty() ? "System default" : store.speechEngine, "category:voice"));
        out.add(new Entry("Recognition engine", Store.RECOGNITION_SHERPA.equals(store.recognitionEngine) ? "sherpa-onnx" : "Android on-device", "category:voice"));
        out.add(new Entry("sherpa-onnx speech model", SherpaModel.sizeText() + " · English", "category:voice"));
        out.add(new Entry("Voice screen", Store.VOICE_WAVES.equals(store.voiceStyle) ? "Waves" : Store.VOICE_HYBRID.equals(store.voiceStyle) ? "Hybrid" : "Hologram", "category:voice"));
        out.add(new Entry("Answering profile", "The phone's default assistant", "category:voice"));
        out.add(new Entry("Listening conditions & permissions", "Microphone, Bluetooth, Wi-Fi, charging", "wake:listening"));
        out.add(new Entry("Voice training", "Speaker profile", "wake:training"));
        out.add(new Entry("Wake diagnostics", "Test mode, event log", "wake:diagnostics"));
        McpServers.Server home = store.homeAssistantServer();
        out.add(new Entry("Home Assistant", home == null ? "None" : home.name, "category:routing"));
        model(out, store, "Decision model", store.decisionModel, store.decisionProvider());
        model(out, store, "Extraction model", store.extractionModel, store.extractionProvider());
        out.add(new Entry("Timed commands", count(facts.timedCommands, "scheduled command"), "category:routing"));
        for (McpServers.Server s : store.mcpServers) {
            out.add(new Entry(s.name, "MCP server", "server:" + s.id));
            for (McpServers.Tool t : s.tools)
                out.add(new Entry(McpServers.clean(t.name), "Tool of " + s.name, "server:" + s.id));
        }
        for (Store.Skill s : store.skills)
            if (s.approved()) out.add(new Entry(s.name, "Skill · " + McpServers.clean(s.description), "tools:skills"));
        for (Store.Extension e : store.extensions) if (e.approved())
            out.add(new Entry(e.name, "Extension · " + McpServers.clean(e.description), "extension:" + e.id));
        if (waiting(store) > 0) out.add(new Entry("Waiting for approval", count(waiting(store), "item"), "tools:waiting"));
        out.add(new Entry("Confirmation timeout", timeoutLabel(store.confirmTimeoutSeconds), "category:chat"));
        out.add(new Entry("Show thinking", store.showThinking ? "On" : "Off", "category:chat"));
        out.add(new Entry("All files access", facts.filesAccess ? "On" : "Off", "category:files"));
        out.add(new Entry("Quarantine", count(facts.deletedItems, "deleted item") + " · kept " + retentionLabel(facts.retentionDays),
            "category:files"));
        out.add(new Entry("Third-party licenses", "", "category:about"));
        return out;
    }

    private static void model(List<Entry> out, Store store, String title, String model, Store.Provider provider) {
        out.add(new Entry(title, model.isEmpty() ? "None" : model + (provider == null ? "" : " · " + provider.label()),
            "category:routing"));
    }

    private static void profile(List<Entry> out, Store store, Store.Profile p) {
        String base = "profile:" + p.id, prefix = p.name + " · ";
        Store.Provider provider = store.providerFor(p);
        String model = (provider == null ? "No provider" : provider.label()) + " · "
            + (p.model == null || p.model.isEmpty() ? "No model" : p.model);
        out.add(new Entry(p.name, "Profile · " + model, base));
        out.add(new Entry(prefix + "Model", model + " · thinking " + p.thinking, base + "/model"));
        out.add(new Entry(prefix + "System prompt", "", base + "/prompt"));
        out.add(new Entry(prefix + "Voice", (Voice.MODE_VOICE.equals(p.voiceMode) ? "Voice" : "Text") + " · " + p.voiceLanguage
            + (p.voiceName.isEmpty() ? "" : " · " + p.voiceName), base + "/voice"));
        out.add(new Entry(prefix + "Routing", p.routeSimpleCommands ? "Routes simple commands · " + p.routeVoice : "Off",
            base + "/routing"));
        for (Map.Entry<String,String> g : p.grants.entrySet()) {
            int rules = store.rulesFor(p, g.getKey()).size();
            out.add(new Entry(prefix + g.getKey(), (Store.GRANT_ALLOW.equals(g.getValue()) ? "Allow" : "Ask")
                + (rules == 0 ? "" : " · " + count(rules, "rule")), base + (Grants.tool(g.getKey()) != null ? "/tools" : "/addons")));
        }
        for (McpServers.Server s : store.serversFor(p))
            out.add(new Entry(prefix + s.name, "MCP server picked", base + "/addons"));
        for (Store.Skill s : store.skills)
            if (p.skills.contains(s.id)) out.add(new Entry(prefix + s.name, "Skill picked", base + "/addons"));
        for (Store.Extension e : store.extensions)
            if (p.extensions.contains(e.id)) out.add(new Entry(prefix + e.name, "Extension picked", base + "/addons"));
    }

    // Every word of the query must appear; matches in the title come first.
    static List<Entry> search(List<Entry> entries, String query) {
        ArrayList<Entry> first = new ArrayList<>(), then = new ArrayList<>();
        String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        if (q.isEmpty()) return first;
        String[] words = q.split("\\s+");
        for (Entry e : entries) {
            String title = e.title.toLowerCase(Locale.ROOT), all = title + " " + e.value.toLowerCase(Locale.ROOT);
            boolean inAll = true, inTitle = true;
            for (String w : words) {
                inAll &= all.contains(w);
                inTitle &= title.contains(w);
            }
            if (inTitle) first.add(e);
            else if (inAll) then.add(e);
        }
        first.addAll(then);
        return first;
    }
}
