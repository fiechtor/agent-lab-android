package nl.fiechtor.agent;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;

// Pure-Java record store for providers and profiles. Android supplies Bytes and Secrets;
// desktop tests supply in-memory versions.
final class Store {
    interface Bytes {
        String get(String key, String def);
        // Applies all puts and removals in one durable commit.
        void commit(Map<String,String> puts, Set<String> removals);
    }
    interface Secrets {
        // Returns {iv, data} using authenticated encryption.
        String[] encrypt(String value) throws Exception;
        String decrypt(String iv, String data) throws Exception;
    }
    static final String SCHEMA = "6";
    static final String DEFAULT_PROFILE_NAME = "Default";
    static final String GRANT_ASK = "ask", GRANT_ALLOW = "allow";
    static final int DEFAULT_CONFIRM_TIMEOUT = 60, MIN_CONFIRM_TIMEOUT = 5, MAX_CONFIRM_TIMEOUT = 600;
    static final String DEFAULT_PROMPT = "You are Agent Lab, a concise helpful assistant.";
    static final String DEFAULT_THINKING = "off";
    static final String SUGGESTED_DECISION_MODEL = "google/gemini-decision-2";
    static final String SUGGESTED_EXTRACTION_MODEL = "cloudflare/clairic";
    // Spoken routed commands: read a short sentence (default), play a chime, or stay silent.
    static final String ROUTE_SPEAK = "speak", ROUTE_CHIME = "chime", ROUTE_SILENCE = "silence";
    // On-device speech recognition: Android's own recognizer (default) or sherpa-onnx.
    static final String RECOGNITION_ANDROID = "android", RECOGNITION_SHERPA = "sherpa";
    static final String RECOGNITION_ENGINE_KEY = "recognition_engine";
    static final String[] THINKING = {"off", "minimal", "low", "medium", "high", "xhigh", "max"};

    static final class Provider {
        static final String CUSTOM = "Custom", API_KEY = "api_key", OAUTH = "oauth";
        final String id;
        // "Custom" for a user endpoint; the engine provider id for a built-in provider.
        String preset, name, base, key;
        // Extra provider fields (Azure endpoint, Bedrock region, Cloudflare ids), kept encrypted.
        final LinkedHashMap<String,String> fields = new LinkedHashMap<>();
        String authType = API_KEY;
        // Encrypted OAuth credential JSON (access, refresh, expiry and Pi extras). Never public.
        String credential = "";
        boolean keyError, loginError;
        // In-memory owner revision, bumped only by owner changes (key/fields save, sign-out,
        // new login) and never by background token refresh/rejection, so an owner login is
        // not discarded when a session refreshes or rejects the old token meanwhile.
        long revision;
        Provider(String id, String preset, String base, String key) {
            this.id = id; this.preset = preset; this.base = base; this.key = key == null ? "" : key;
            this.name = CUSTOM.equals(preset) ? CUSTOM : preset;
        }
        boolean custom() { return CUSTOM.equals(preset); }
        String engineId() { return custom() ? "" : preset; }
        boolean isOAuth() { return OAUTH.equals(authType); }
        boolean hasLogin() { return isOAuth() && !loginError && credential != null && !credential.isEmpty(); }
        boolean needsSignIn() { return isOAuth() && !hasLogin(); }
        // Custom endpoints are told apart by their URL wherever a provider is named.
        String label() {
            if (custom()) {
                if (named()) return name;
                String host = host();
                return host.isEmpty() ? CUSTOM : host;
            }
            return name == null || name.isEmpty() ? id : name;
        }
        // A custom provider without a name is stored as "Custom" and shown by its host.
        boolean named() { return name != null && !name.isEmpty() && !(custom() && CUSTOM.equals(name)); }
        String host() {
            if (base == null || base.isEmpty()) return "";
            try {
                java.net.URI uri = new java.net.URI(base);
                if (uri.getHost() != null) return uri.getPort() < 0 ? uri.getHost() : uri.getHost() + ":" + uri.getPort();
            } catch (java.net.URISyntaxException ignored) {}
            return base;
        }
        String decisionBase() { return custom() ? base : ModelCatalog.decisionBase(engineId()); }
        String decisionBaseFor(String accessToken) {
            return ModelCatalog.decisionBaseFor(engineId(), custom(), base, accessToken);
        }
        boolean decisionAllowed() { return ModelCatalog.decisionProviderAllowed(engineId(), custom()); }
    }
    static final class Rule {
        final String tool;
        final LinkedHashMap<String,String> args;
        Rule(String tool, Map<String,String> args) {
            this.tool = tool;
            this.args = new LinkedHashMap<>(args);
        }
    }
    static final class Skill {
        final String id;
        String name = "", description = "";
        String currentVersion = "", previousVersion = "", pendingVersion = "";
        String pendingReason = "";
        long pendingTime;
        int nextVersion = 1;
        String rejectedName = "", rejectedReason = "", rejectionNote = "";
        long rejectedTime;
        // An imported skill is known by its server and its address there. serverName is the last known
        // name, for when the server is deleted; use skillServer() to show it.
        String serverId = "", serverName = "", uri = "";
        Skill(String id) { this.id = id; }
        Skill copy() {
            Skill s = new Skill(id);
            s.name = name; s.description = description;
            s.currentVersion = currentVersion; s.previousVersion = previousVersion;
            s.pendingVersion = pendingVersion; s.pendingReason = pendingReason; s.pendingTime = pendingTime;
            s.nextVersion = nextVersion;
            s.rejectedName = rejectedName; s.rejectedReason = rejectedReason;
            s.rejectionNote = rejectionNote; s.rejectedTime = rejectedTime;
            s.serverId = serverId; s.serverName = serverName; s.uri = uri;
            return s;
        }
        boolean approved() { return !currentVersion.isEmpty(); }
        boolean pending() { return !pendingVersion.isEmpty(); }
        boolean imported() { return !uri.isEmpty(); }
    }
    static final class Extension {
        final String id;
        String name = "", description = "";
        String currentVersion = "", previousVersion = "", pendingVersion = "";
        String digest = "", previousDigest = "";
        String pendingName = "", pendingDescription = "", pendingReason = "";
        long pendingTime;
        int nextVersion = 1;
        String rejectedName = "", rejectedReason = "", rejectionNote = "";
        long rejectedTime;
        // Tool names the approved current manifest lists.
        final LinkedHashSet<String> tools = new LinkedHashSet<>();
        Extension(String id) { this.id = id; }
        Extension copy() {
            Extension e = new Extension(id);
            e.name = name; e.description = description;
            e.currentVersion = currentVersion; e.previousVersion = previousVersion;
            e.digest = digest; e.previousDigest = previousDigest;
            e.pendingVersion = pendingVersion; e.pendingName = pendingName;
            e.pendingDescription = pendingDescription; e.pendingReason = pendingReason;
            e.pendingTime = pendingTime; e.nextVersion = nextVersion;
            e.rejectedName = rejectedName; e.rejectedReason = rejectedReason;
            e.rejectionNote = rejectionNote; e.rejectedTime = rejectedTime;
            e.tools.addAll(tools);
            return e;
        }
        boolean approved() { return !currentVersion.isEmpty(); }
        boolean pending() { return !pendingVersion.isEmpty(); }
        String displayName() {
            if (name != null && !name.isEmpty()) return name;
            if (pendingName != null && !pendingName.isEmpty()) return pendingName;
            return rejectedName == null ? "" : rejectedName;
        }
    }
    static final class ExtensionTest {
        String name = "", settingsDigest = "", summary = "";
        boolean passed;
        long time;
        final LinkedHashMap<String,String> files = new LinkedHashMap<>();
        final LinkedHashMap<String,String> values = new LinkedHashMap<>();
    }
    static final class Profile {
        final String id;
        String name, systemPrompt, providerId, model, thinking, documentsFolder;
        String voiceMode, voiceName, voiceLanguage;
        // Whether spoken commands may take the fast routing path. Off by default.
        boolean routeSimpleCommands;
        // What a spoken routed command does with its result: speak, chime or silence.
        String routeVoice = ROUTE_SPEAK;
        final LinkedHashMap<String,String> grants = new LinkedHashMap<>();
        final ArrayList<Rule> rules = new ArrayList<>();
        // Skill ids picked for this profile, in the order picked.
        final LinkedHashSet<String> skills = new LinkedHashSet<>();
        // Extension ids picked for this profile, in the order picked.
        final LinkedHashSet<String> extensions = new LinkedHashSet<>();
        Profile(String id, String name, String systemPrompt, String providerId, String model, String thinking) {
            this(id, name, systemPrompt, providerId, model, thinking, "");
        }
        Profile(String id, String name, String systemPrompt, String providerId, String model, String thinking,
                String documentsFolder) {
            this(id, name, systemPrompt, providerId, model, thinking, documentsFolder,
                Voice.MODE_TEXT, "", Voice.DEFAULT_LANGUAGE);
        }
        Profile(String id, String name, String systemPrompt, String providerId, String model, String thinking,
                String documentsFolder, String voiceMode, String voiceName, String voiceLanguage) {
            this.id = id; this.name = name; this.systemPrompt = systemPrompt; this.providerId = providerId;
            this.model = model; this.thinking = thinking;
            this.documentsFolder = documentsFolder == null ? "" : documentsFolder;
            this.voiceMode = Voice.normalizeMode(voiceMode);
            this.voiceName = Voice.normalizeVoiceName(voiceName);
            this.voiceLanguage = Voice.normalizeLanguage(voiceLanguage);
        }
    }
    static final class Legacy {
        final boolean configured;
        final String preset, base, model, key;
        final boolean keyUnavailable;
        Legacy(boolean configured, String preset, String base, String model, String key, boolean keyUnavailable) {
            this.configured = configured; this.preset = preset; this.base = base; this.model = model;
            this.key = key == null ? "" : key; this.keyUnavailable = keyUnavailable;
        }
    }
    private static final class Write {
        final LinkedHashMap<String,String> puts = new LinkedHashMap<>();
        final LinkedHashSet<String> removals = new LinkedHashSet<>();
        void put(String key, String value) { puts.put(key, value); removals.remove(key); }
        void remove(String key) { puts.remove(key); removals.add(key); }
        void commit(Bytes bytes) {
            if (!puts.isEmpty() || !removals.isEmpty()) bytes.commit(puts, removals);
        }
    }

    final Bytes bytes;
    final Secrets secrets;
    final List<Provider> providers = new CopyOnWriteArrayList<>();
    private long providerRevision;
    final ArrayList<Profile> profiles = new ArrayList<>();
    // Persistent profileId -> Documents/AgentLab folder. Entries stay after deletion so a
    // deleted profile's folder is not reused and restore gives the profile its own folder back.
    final LinkedHashMap<String,String> profileFolders = new LinkedHashMap<>();
    final ArrayList<McpServers.Server> mcpServers = new ArrayList<>();
    // The shared skill list. Skill files live outside the workspace; SkillLibrary owns them.
    final ArrayList<Skill> skills = new ArrayList<>();
    // The shared extension list. Extension files live outside the workspace; ExtensionLibrary owns them.
    final ArrayList<Extension> extensions = new ArrayList<>();
    // One set of setting values per extension name; secret values are encrypted.
    final LinkedHashMap<String,LinkedHashMap<String,String>> extensionSettings = new LinkedHashMap<>();
    // Last test run per extension name.
    final LinkedHashMap<String,ExtensionTest> extensionTests = new LinkedHashMap<>();
    // Builder proposals waiting for the owner's review.
    final ArrayList<Proposals.Proposal> proposals = new ArrayList<>();
    // Profile id to the ids of the MCP servers it has picked.
    private final HashMap<String,LinkedHashSet<String>> profileServers = new HashMap<>();
    String activeProfileId = "";
    int confirmTimeoutSeconds = DEFAULT_CONFIRM_TIMEOUT;
    boolean showThinking = true;
    // What the full voice screen draws behind its text.
    static final String VOICE_HOLOGRAM = "hologram", VOICE_WAVES = "waves", VOICE_HYBRID = "hybrid";
    String voiceStyle = VOICE_HOLOGRAM;
    String speechEngine = "";
    String recognitionEngine = RECOGNITION_ANDROID;
    // App-wide decision and extraction models, each a provider id and a model id.
    String decisionProviderId = "", decisionModel = "";
    String extractionProviderId = "", extractionModel = "";
    // App-wide MCP server that is Home Assistant, and a profile's routed-result voice.
    String homeAssistantServerId = "";
    // Old provider id -> current id after schema 6 migration, for quarantined profiles and proposals.
    final LinkedHashMap<String,String> providerAliases = new LinkedHashMap<>();

    Store(Bytes bytes, Secrets secrets) {
        this.bytes = bytes;
        this.secrets = secrets;
    }

    static Store load(Bytes bytes, Secrets secrets, Legacy legacy) {
        Store store = new Store(bytes, secrets);
        store.read();
        String schema = bytes.get("schema", "");
        boolean current = SCHEMA.equals(schema);
        if (!current) {
            if ("2".equals(schema) || "3".equals(schema) || "4".equals(schema) || "5".equals(schema)) {
                Write w = new Write();
                w.put("schema", SCHEMA);
                // Schema 4 already defaulted new profiles to off; a later choice of medium stays.
                if ("2".equals(schema) || "3".equals(schema)) store.dropOldThinkingDefault(w);
                store.assignMissingFolders(w);
                store.ensureBuilder(w);
                store.upgradeProviders(w);
                w.commit(bytes);
                store.retryLegacyKey(legacy);
            } else if (legacy != null && legacy.configured) store.migrate(legacy);
            else {
                Write w = new Write();
                w.put("schema", SCHEMA);
                store.assignMissingFolders(w);
                store.ensureBuilder(w);
                w.commit(bytes);
            }
        } else {
            Write w = new Write();
            boolean changed = store.assignMissingFolders(w);
            changed |= store.ensureBuilder(w);
            changed |= store.clearMissingRouting(w);
            if (changed) w.commit(bytes);
            store.retryLegacyKey(legacy);
        }
        store.persistKeyErrors();
        store.fixActive();
        return store;
    }

    private static String field(String id, String name) { return "provider." + id + "." + name; }
    private static String keyIv(String id) { return field(id, "key_iv"); }
    private static String keyData(String id) { return field(id, "key_data"); }
    private static String keyErrorKey(String id) { return field(id, "key_error"); }
    private static String loginIv(String id) { return field(id, "login_iv"); }
    private static String loginData(String id) { return field(id, "login_data"); }
    private static String loginErrorKey(String id) { return field(id, "login_error"); }
    private static String fieldsIv(String id) { return field(id, "fields_iv"); }
    private static String fieldsData(String id) { return field(id, "fields_data"); }
    private static String grantsKey(String id) { return "profile." + id + ".grants"; }
    private static String rulesKey(String id) { return "profile." + id + ".rules"; }
    private static String profileSkillsKey(String id) { return "profile." + id + ".skills"; }
    private static String profileExtensionsKey(String id) { return "profile." + id + ".extensions"; }
    private static String skillKey(String id, String name) { return "skill." + id + "." + name; }
    private static String extensionKey(String id, String name) { return "extension." + id + "." + name; }
    private static String extensionSettingsKey(String name) { return "extension.settings." + name; }
    private static String extensionTestKey(String name, String field) { return "extension_test." + name + "." + field; }
    private static String b64(String s) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(s.getBytes(StandardCharsets.UTF_8));
    }
    private static String unb64(String s) {
        int pad = (4 - s.length() % 4) % 4;
        StringBuilder b = new StringBuilder(s); for (int i = 0; i < pad; i++) b.append('=');
        return new String(Base64.getUrlDecoder().decode(b.toString()), StandardCharsets.UTF_8);
    }
    private static String encodeGrants(Map<String,String> grants) {
        StringBuilder b = new StringBuilder();
        for (Map.Entry<String,String> e : grants.entrySet()) {
            String level = normalizeGrantLevel(e.getValue());
            if (level == null) continue;
            if (b.length() > 0) b.append(',');
            b.append(b64(e.getKey())).append(':').append(level);
        }
        return b.toString();
    }
    private static void decodeGrants(String s, Map<String,String> out) {
        out.clear();
        if (s == null || s.isEmpty()) return;
        for (String part : s.split(",")) {
            int i = part.indexOf(':');
            if (i <= 0 || i + 1 >= part.length()) continue;
            String level = normalizeGrantLevel(part.substring(i + 1));
            if (level == null) continue;
            try { out.put(unb64(part.substring(0, i)), level); } catch (IllegalArgumentException ignored) {}
        }
    }
    private static String encodeFields(Map<String,String> fields) {
        StringBuilder b = new StringBuilder();
        for (Map.Entry<String,String> e : fields.entrySet()) {
            if (e.getKey() == null || e.getKey().isEmpty() || e.getValue() == null || e.getValue().isEmpty()) continue;
            if (b.length() > 0) b.append(',');
            b.append(b64(e.getKey())).append(':').append(b64(e.getValue()));
        }
        return b.toString();
    }
    private static void decodeFields(String s, Map<String,String> out) {
        out.clear();
        if (s == null || s.isEmpty()) return;
        for (String part : s.split(",")) {
            int i = part.indexOf(':');
            if (i <= 0 || i + 1 >= part.length()) continue;
            try { out.put(unb64(part.substring(0, i)), unb64(part.substring(i + 1))); }
            catch (IllegalArgumentException ignored) {}
        }
    }

    private static String encodeRules(List<Rule> rules) {
        StringBuilder b = new StringBuilder();
        for (Rule r : rules) {
            if (r == null || r.tool == null || r.args.isEmpty()) continue;
            if (b.length() > 0) b.append(';');
            b.append(b64(r.tool)).append('|');
            boolean first = true;
            for (Map.Entry<String,String> e : r.args.entrySet()) {
                if (e.getKey() == null || e.getValue() == null) continue;
                if (!first) b.append('&');
                first = false;
                b.append(b64(e.getKey())).append('=').append(b64(e.getValue()));
            }
        }
        return b.toString();
    }
    private static ArrayList<Rule> decodeRules(String s) {
        ArrayList<Rule> rules = new ArrayList<>();
        if (s == null || s.isEmpty()) return rules;
        for (String part : s.split(";")) {
            int bar = part.indexOf('|');
            if (bar <= 0) continue;
            LinkedHashMap<String,String> args = new LinkedHashMap<>();
            String argText = part.substring(bar + 1);
            if (!argText.isEmpty()) for (String arg : argText.split("&")) {
                int eq = arg.indexOf('=');
                if (eq <= 0) continue;
                try { args.put(unb64(arg.substring(0, eq)), unb64(arg.substring(eq + 1))); }
                catch (IllegalArgumentException ignored) {}
            }
            if (args.isEmpty()) continue;
            try { rules.add(new Rule(unb64(part.substring(0, bar)), args)); }
            catch (IllegalArgumentException ignored) {}
        }
        return rules;
    }
    private static String encodeProfileFolders(Map<String,String> folders) {
        StringBuilder b = new StringBuilder();
        for (Map.Entry<String,String> e : folders.entrySet()) {
            if (e.getKey() == null || e.getKey().isEmpty() || e.getValue() == null || e.getValue().isEmpty()) continue;
            if (b.length() > 0) b.append(',');
            b.append(b64(e.getKey())).append(':').append(b64(e.getValue()));
        }
        return b.toString();
    }
    private static void decodeProfileFolders(String s, Map<String,String> out) {
        out.clear();
        if (s == null || s.isEmpty()) return;
        for (String part : s.split(",")) {
            int i = part.indexOf(':');
            if (i <= 0 || i + 1 >= part.length()) continue;
            try {
                String id = unb64(part.substring(0, i));
                String folder = unb64(part.substring(i + 1));
                if (!id.isEmpty() && !folder.isEmpty()) out.put(id, folder);
            } catch (IllegalArgumentException ignored) {}
        }
    }

    private static String normalizeGrantLevel(String level) {
        if (level == null || level.isEmpty() || "off".equals(level)) return null;
        if (GRANT_ASK.equals(level) || GRANT_ALLOW.equals(level)) return level;
        throw new IllegalArgumentException("Unknown grant level.");
    }

    private void read() {
        readSkills();
        readExtensions();
        readExtensionSettings();
        readExtensionTests();
        readProposals();
        String pids = bytes.get("provider_ids", "");
        if (!pids.isEmpty()) for (String id : pids.split(",")) {
            if (id.isEmpty()) continue;
            String preset = bytes.get(field(id, "preset"), Provider.CUSTOM);
            if (!Provider.CUSTOM.equals(preset)) preset = ModelCatalog.legacyEngineId(preset) != null
                ? ModelCatalog.legacyEngineId(preset) : preset;
            Provider p = new Provider(id, preset, bytes.get(field(id, "base"), ""), "");
            String savedName = bytes.get(field(id, "name"), "");
            p.name = savedName.isEmpty() ? (p.custom() ? Provider.CUSTOM
                : (ModelCatalog.legacyName(preset) != null ? ModelCatalog.legacyName(preset) : preset)) : savedName;
            p.authType = bytes.get(field(id, "auth"), Provider.API_KEY);
            boolean marker = "1".equals(bytes.get(keyErrorKey(id), ""));
            String data = bytes.get(keyData(id), "");
            if (!data.isEmpty()) {
                try {
                    p.key = secrets.decrypt(bytes.get(keyIv(id), ""), data);
                    p.keyError = false;
                } catch (Exception e) {
                    p.key = "";
                    p.keyError = true;
                }
            } else {
                p.key = "";
                p.keyError = marker;
            }
            String login = bytes.get(loginData(id), "");
            if (!login.isEmpty()) {
                try {
                    String raw = secrets.decrypt(bytes.get(loginIv(id), ""), login);
                    AuthCredential.parse(raw);
                    p.credential = raw;
                    p.loginError = false;
                } catch (Exception e) {
                    p.credential = "";
                    p.loginError = true;
                }
            } else {
                p.credential = "";
                p.loginError = "1".equals(bytes.get(loginErrorKey(id), ""));
            }
            String fields = bytes.get(fieldsData(id), "");
            if (!fields.isEmpty()) {
                try {
                    decodeFields(secrets.decrypt(bytes.get(fieldsIv(id), ""), fields), p.fields);
                } catch (Exception e) {
                    p.fields.clear();
                    p.keyError = true;
                }
            }
            providers.add(p);
        }
        decodeFields(bytes.get("provider_aliases", ""), providerAliases);
        decodeProfileFolders(bytes.get("profile_folders", ""), profileFolders);
        String fids = bytes.get("profile_ids", "");
        if (!fids.isEmpty()) for (String id : fids.split(",")) {
            if (id.isEmpty()) continue;
            String prompt = bytes.get("profile." + id + ".prompt", DEFAULT_PROMPT);
            Profile profile = new Profile(id, bytes.get("profile." + id + ".name", "Profile"), prompt,
                bytes.get("profile." + id + ".provider", ""), bytes.get("profile." + id + ".model", ""),
                normalizeThinking(bytes.get("profile." + id + ".thinking", DEFAULT_THINKING)),
                profileFolders.get(id),
                bytes.get("profile." + id + ".voice", Voice.MODE_TEXT),
                bytes.get("profile." + id + ".voice_name", ""),
                bytes.get("profile." + id + ".language", Voice.DEFAULT_LANGUAGE));
            profile.routeSimpleCommands = "1".equals(bytes.get("profile." + id + ".route_commands", ""));
            profile.routeVoice = normalizeRouteVoice(bytes.get("profile." + id + ".route_voice", ROUTE_SPEAK));
            decodeGrants(bytes.get(grantsKey(id), ""), profile.grants);
            profile.grants.keySet().removeIf(Builder::isTool);
            profile.rules.addAll(decodeRules(bytes.get(rulesKey(id), "")));
            readProfileSkills(profile);
            readProfileExtensions(profile);
            profiles.add(profile);
        }
        readMcp();
        activeProfileId = bytes.get("active_profile", "");
        String timeout = bytes.get("confirm_timeout", "");
        if (!timeout.isEmpty()) try {
            int value = Integer.parseInt(timeout);
            if (value >= MIN_CONFIRM_TIMEOUT && value <= MAX_CONFIRM_TIMEOUT) confirmTimeoutSeconds = value;
        } catch (NumberFormatException ignored) {}
        speechEngine = bytes.get("speech_engine", "").trim();
        recognitionEngine = normalizeRecognitionEngine(bytes.get(RECOGNITION_ENGINE_KEY, RECOGNITION_ANDROID));
        voiceStyle = voiceStyle(bytes.get("voice_style", ""));
        showThinking = !"false".equals(bytes.get("show_thinking", ""));
        decisionProviderId = bytes.get("decision_provider", "");
        decisionModel = bytes.get("decision_model", "");
        extractionProviderId = bytes.get("extraction_provider", "");
        extractionModel = bytes.get("extraction_model", "");
        homeAssistantServerId = bytes.get("routing_ha_server", "");
        if (!homeAssistantServerId.isEmpty() && findServer(homeAssistantServerId) == null) homeAssistantServerId = "";
    }

    static String normalizeRouteVoice(String value) {
        if (value == null) return ROUTE_SPEAK;
        String mode = value.trim().toLowerCase(Locale.ROOT);
        if (ROUTE_CHIME.equals(mode)) return ROUTE_CHIME;
        if (ROUTE_SILENCE.equals(mode)) return ROUTE_SILENCE;
        return ROUTE_SPEAK;
    }

    // "medium" was the default before schema 4 and some providers reject it. Moved once; a later
    // choice of "medium" stays.
    private void dropOldThinkingDefault(Write w) {
        for (Profile p : profiles) {
            String next = savedThinking(p.thinking, "");
            if (next.equals(p.thinking)) continue;
            p.thinking = next;
            w.put("profile." + p.id + ".thinking", next);
        }
    }
    // A level saved outside the store, such as a quarantined profile's. No schema means it was
    // saved before the default changed.
    static String savedThinking(String thinking, String schema) {
        return schema.isEmpty() && "medium".equals(thinking) ? DEFAULT_THINKING : thinking;
    }

    private boolean assignMissingFolders(Write w) {
        boolean changed = false;
        for (Profile p : profiles) {
            if (p.documentsFolder == null || p.documentsFolder.isEmpty()) {
                String folder = WorkspaceFiles.uniqueProfileFolder(p.name, profileFolders.values());
                profileFolders.put(p.id, folder);
                p.documentsFolder = folder;
                changed = true;
            }
        }
        if (changed) w.put("profile_folders", encodeProfileFolders(profileFolders));
        return changed;
    }
    private static String uniqueProfileName(String base, List<Profile> profiles) {
        HashSet<String> taken = new HashSet<>();
        for (Profile p : profiles) if (p.name != null) taken.add(p.name.toLowerCase(Locale.ROOT));
        String candidate;
        int n = 2;
        do { candidate = base + " (" + (n++) + ")"; }
        while (taken.contains(candidate.toLowerCase(Locale.ROOT)));
        return candidate;
    }

    private boolean ensureBuilder(Write w) {
        if (findProfile(Builder.ID) != null) return false;
        Profile source = findProfile("legacy-f");
        if (source == null) for (Profile p : profiles)
            if (p.name != null && p.name.equals(DEFAULT_PROFILE_NAME)) { source = p; break; }
        if (source == null) {
            Profile active = findProfile(activeProfileId);
            if (active != null && !Builder.isBuiltin(active)) source = active;
        }
        if (source == null) for (Profile p : profiles) if (!Builder.isBuiltin(p)) { source = p; break; }
        // An older profile may already be called Builder; give it a free name so the
        // fixed built-in Builder can take the name without making the old profile unsavable.
        for (Profile p : profiles) {
            if (Builder.isBuiltin(p) || p.name == null || !p.name.equalsIgnoreCase(Builder.NAME)) continue;
            String renamed = uniqueProfileName(p.name, profiles);
            Profile staged = new Profile(p.id, renamed, p.systemPrompt, p.providerId, p.model, p.thinking, p.documentsFolder);
            staged.routeSimpleCommands = p.routeSimpleCommands;
            staged.routeVoice = p.routeVoice;
            putProfile(w, staged);
            p.name = renamed;
        }
        String providerId = source == null ? "" : source.providerId;
        String model = source == null ? "" : source.model;
        String folder = profileFolders.get(Builder.ID);
        if (folder == null || folder.isEmpty()) {
            folder = WorkspaceFiles.uniqueProfileFolder(Builder.NAME, profileFolders.values());
            profileFolders.put(Builder.ID, folder);
        }
        Profile built = Builder.create(providerId, model, folder);
        profiles.add(built);
        putProfile(w, built);
        putGrants(w, built);
        w.put("profile_folders", encodeProfileFolders(profileFolders));
        w.put("profile_ids", joinProfileIds(profiles));
        return true;
    }

    private String legacyProviderId(Legacy legacy) {
        String engineId = legacy == null ? null : ModelCatalog.legacyEngineId(legacy.preset);
        return engineId != null && defaultBuiltInBase(engineId, legacy.base) ? engineId : "legacy-p";
    }

    private static String legacyDefaultModel(String preset) {
        if ("OpenCode Go".equals(preset)) return "kimi-k3";
        return "openai/gpt-4.1-mini";
    }

    // A built-in id is only safe when the saved base is empty or the provider's own base; an
    // edited base means the user pointed that key at another host, so it stays Custom.
    private static boolean defaultBuiltInBase(String engineId, String base) {
        if (base == null || base.trim().isEmpty()) return true;
        String legacy = ModelCatalog.legacyBase(engineId);
        if (legacy.isEmpty()) return false;
        String b = base.trim().replaceAll("/+$", "");
        String l = legacy.trim().replaceAll("/+$", "");
        return b.equalsIgnoreCase(l);
    }

    private void remapProposals(Write w, Map<String,String> mapping) {
        if (mapping.isEmpty()) return;
        for (Proposals.Proposal p : proposals) {
            boolean changed = false;
            for (Proposals.Change c : p.changes) {
                if (c.provider == null) continue;
                String mapped = mapping.get(c.provider);
                if (mapped == null) mapped = resolveProviderId(c.provider);
                if (mapped != null && !mapped.equals(c.provider)) {
                    c.provider = mapped;
                    changed = true;
                }
            }
            if (changed) w.put(proposalKey(p.id, "data"), Proposals.encode(p));
        }
    }

    private void migrate(Legacy legacy) {
        String legacyEngine = ModelCatalog.legacyEngineId(legacy.preset);
        boolean builtIn = legacyEngine != null && defaultBuiltInBase(legacyEngine, legacy.base);
        String engineId = builtIn ? legacyEngine : null;
        String engineName = builtIn ? ModelCatalog.legacyName(legacy.preset) : null;
        String legacyPreset = engineId != null ? engineId : Provider.CUSTOM;
        String base = legacy.base == null || legacy.base.trim().isEmpty()
            ? (legacyEngine != null ? ModelCatalog.legacyBase(legacyEngine) : "")
            : legacy.base.trim();
        String model = legacy.model == null || legacy.model.trim().isEmpty()
            ? legacyDefaultModel(legacy.preset) : legacy.model.trim();
        String id = legacyProviderId(legacy);
        Provider provider = findProvider(id);
        if (provider == null) {
            provider = new Provider(id, legacyPreset, base, legacy.keyUnavailable ? "" : legacy.key);
            provider.name = engineName != null ? engineName : Provider.CUSTOM;
            provider.keyError = legacy.keyUnavailable;
            providers.add(provider);
        } else {
            provider.preset = legacyPreset;
            provider.name = engineName != null ? engineName : Provider.CUSTOM;
            provider.base = base;
            provider.key = legacy.keyUnavailable ? "" : legacy.key;
            provider.keyError = legacy.keyUnavailable;
        }
        Profile profile = findProfile("legacy-f");
        if (profile == null) {
            profile = new Profile("legacy-f", DEFAULT_PROFILE_NAME, DEFAULT_PROMPT, provider.id, model, DEFAULT_THINKING);
            profiles.add(profile);
        } else {
            profile.name = DEFAULT_PROFILE_NAME; profile.systemPrompt = DEFAULT_PROMPT;
            profile.providerId = provider.id; profile.model = model; profile.thinking = DEFAULT_THINKING;
        }
        if (profile.documentsFolder == null || profile.documentsFolder.isEmpty()) {
            String folder = WorkspaceFiles.uniqueProfileFolder(profile.name, profileFolders.values());
            profileFolders.put(profile.id, folder);
            profile.documentsFolder = folder;
        }
        Write w = new Write();
        try {
            putProvider(w, provider);
        } catch (Exception e) {
            provider.key = "";
            provider.keyError = true;
            try { putProvider(w, provider); } catch (Exception ignored) {}
        }
        putProfile(w, profile);
        ensureBuilder(w);
        w.put("profile_folders", encodeProfileFolders(profileFolders));
        putLists(w);
        w.put("active_profile", profile.id);
        if (!"legacy-p".equals(provider.id)) providerAliases.put("legacy-p", provider.id);
        if (!providerAliases.isEmpty()) w.put("provider_aliases", encodeFields(providerAliases));
        remapProposals(w, providerAliases);
        w.put("schema", SCHEMA);
        w.commit(bytes);
        activeProfileId = profile.id;
    }

    // Retries the old provider preference while it is still the only readable copy of the key.
    private void retryLegacyKey(Legacy legacy) {
        if (legacy == null || !legacy.configured) return;
        if (legacy.keyUnavailable || legacy.key == null || legacy.key.isEmpty()) return;
        Provider provider = findProvider(resolveProviderId("legacy-p"));
        if (provider == null) provider = findProvider(legacyProviderId(legacy));
        if (provider == null || !provider.keyError || !provider.key.isEmpty()) return;
        if (!bytes.get(keyData(provider.id), "").isEmpty()) return;
        Provider staged = new Provider(provider.id, provider.preset, provider.base, legacy.key);
        staged.name = provider.name;
        staged.keyError = false;
        staged.authType = provider.authType;
        staged.fields.putAll(provider.fields);
        Write w = new Write();
        try {
            putProvider(w, staged);
        } catch (Exception e) {
            return;
        }
        w.commit(bytes);
        provider.key = staged.key;
        provider.keyError = false;
    }

    // Persists credential-error state so a failure survives restarts.
    private void persistKeyErrors() {
        Write w = new Write();
        for (Provider p : providers) {
            String marker = bytes.get(keyErrorKey(p.id), "");
            if (p.keyError && !"1".equals(marker)) w.put(keyErrorKey(p.id), "1");
            else if (!p.keyError && "1".equals(marker)) w.remove(keyErrorKey(p.id));
            String loginMarker = bytes.get(loginErrorKey(p.id), "");
            if (p.loginError && !"1".equals(loginMarker)) w.put(loginErrorKey(p.id), "1");
            else if (!p.loginError && "1".equals(loginMarker)) w.remove(loginErrorKey(p.id));
        }
        w.commit(bytes);
    }

    private void fixActive() {
        if (activeProfileId.isEmpty() || findProfile(activeProfileId) == null) {
            String next = "";
            for (Profile p : profiles) if (!Builder.isBuiltin(p)) { next = p.id; break; }
            if (!next.equals(activeProfileId)) {
                Write w = new Write();
                if (next.isEmpty()) w.remove("active_profile");
                else w.put("active_profile", next);
                w.commit(bytes);
                activeProfileId = next;
            }
        }
    }

    private void removeProviderFields(Write w, String id) {
        for (String name : new String[]{"preset", "name", "base", "auth", "key_iv", "key_data", "key_error",
                "login_iv", "login_data", "login_error", "fields_iv", "fields_data"})
            w.remove(field(id, name));
    }

    private boolean clearMissingRouting(Write w) {
        boolean changed = false;
        if (!decisionProviderId.isEmpty() && findProvider(decisionProviderId) == null) {
            decisionProviderId = ""; decisionModel = "";
            w.remove("decision_provider"); w.remove("decision_model");
            changed = true;
        }
        if (!extractionProviderId.isEmpty() && findProvider(extractionProviderId) == null) {
            extractionProviderId = ""; extractionModel = "";
            w.remove("extraction_provider"); w.remove("extraction_model");
            changed = true;
        }
        return changed;
    }

    private void putProvider(Write w, Provider p) throws Exception {
        w.put(field(p.id, "preset"), p.preset);
        w.put(field(p.id, "name"), p.name == null || p.name.isEmpty() ? (p.custom() ? Provider.CUSTOM : p.preset) : p.name);
        w.put(field(p.id, "base"), p.base == null ? "" : p.base);
        w.put(field(p.id, "auth"), p.authType == null || p.authType.isEmpty() ? Provider.API_KEY : p.authType);
        if (p.key == null || p.key.isEmpty()) {
            w.remove(keyIv(p.id));
            w.remove(keyData(p.id));
        } else {
            String[] pair = secrets.encrypt(p.key);
            w.put(keyIv(p.id), pair[0]);
            w.put(keyData(p.id), pair[1]);
        }
        if (p.credential == null || p.credential.isEmpty()) {
            w.remove(loginIv(p.id));
            w.remove(loginData(p.id));
        } else {
            String[] pair = secrets.encrypt(p.credential);
            w.put(loginIv(p.id), pair[0]);
            w.put(loginData(p.id), pair[1]);
        }
        if (p.fields.isEmpty()) {
            w.remove(fieldsIv(p.id));
            w.remove(fieldsData(p.id));
        } else {
            String[] pair = secrets.encrypt(encodeFields(p.fields));
            w.put(fieldsIv(p.id), pair[0]);
            w.put(fieldsData(p.id), pair[1]);
        }
        if (p.keyError) w.put(keyErrorKey(p.id), "1");
        else w.remove(keyErrorKey(p.id));
        if (p.loginError) w.put(loginErrorKey(p.id), "1");
        else w.remove(loginErrorKey(p.id));
    }

    // Schema 5 -> 6: OpenRouter/OpenCode Go entries become built-in providers keyed by engine id;
    // a second entry on one built-in provider becomes a Custom provider so no key is lost.
    private void upgradeProviders(Write w) {
        ArrayList<Provider> next = new ArrayList<>();
        LinkedHashMap<String,String> mapping = new LinkedHashMap<>();
        LinkedHashSet<String> used = new LinkedHashSet<>();
        LinkedHashMap<String,String> rawIv = new LinkedHashMap<>(), rawData = new LinkedHashMap<>();
        for (Provider old : providers) {
            rawIv.put(old.id, bytes.get(keyIv(old.id), ""));
            rawData.put(old.id, bytes.get(keyData(old.id), ""));
        }
        for (Provider old : providers) {
            String engineId = old.custom() ? null : old.preset;
            boolean builtIn = engineId != null && !engineId.isEmpty() && !used.contains(engineId)
                && defaultBuiltInBase(engineId, old.base);
            Provider np;
            String newId;
            if (builtIn) {
                newId = engineId;
                String base = old.base == null || old.base.trim().isEmpty()
                    ? ModelCatalog.legacyBase(engineId) : old.base.trim();
                np = new Provider(newId, engineId, base, old.key);
                String display = old.name == null || old.name.isEmpty() || old.name.equals(old.preset)
                    ? (ModelCatalog.legacyName(engineId) != null ? ModelCatalog.legacyName(engineId) : engineId)
                    : old.name;
                np.name = display;
            } else {
                newId = old.id;
                while (used.contains(newId) || newId.equals("Custom") || ModelCatalog.legacyEngineId(newId) != null)
                    newId = "custom-" + UUID.randomUUID();
                String base = old.base == null ? "" : old.base.trim();
                if (base.isEmpty() && engineId != null) base = ModelCatalog.legacyBase(engineId);
                np = new Provider(newId, Provider.CUSTOM, base, old.key);
                np.name = Provider.CUSTOM;
            }
            np.keyError = old.keyError;
            np.authType = old.authType == null || old.authType.isEmpty() ? Provider.API_KEY : old.authType;
            if (builtIn) np.fields.putAll(old.fields);
            if (rawData.get(old.id) != null && !rawData.get(old.id).isEmpty() && !rawData.containsKey(np.id)) {
                rawIv.put(np.id, rawIv.get(old.id));
                rawData.put(np.id, rawData.get(old.id));
            }
            used.add(newId);
            mapping.put(old.id, newId);
            if (!old.id.equals(newId)) providerAliases.put(old.id, newId);
            next.add(np);
        }
        for (Provider old : providers) removeProviderFields(w, old.id);
        // Encrypted copies whose old id was replaced by a new id stay available for a later decrypt retry.
        for (Provider np : next) {
            try {
                putProvider(w, np);
            } catch (Exception e) {
                np.key = "";
                np.keyError = true;
                try { putProvider(w, np); } catch (Exception ignored) {}
            }
            String iv = rawIv.get(np.id), data = rawData.get(np.id);
            if (np.keyError && np.key.isEmpty() && data != null && !data.isEmpty()) {
                w.put(keyIv(np.id), iv);
                w.put(keyData(np.id), data);
            }
        }
        providers.clear();
        providers.addAll(next);
        w.put("provider_ids", joinProviderIds(providers));
        for (Profile p : profiles) {
            String mapped = mapping.get(p.providerId);
            if (mapped != null && !mapped.equals(p.providerId)) {
                p.providerId = mapped;
                w.put("profile." + p.id + ".provider", mapped);
            }
        }
        String d = mapping.get(decisionProviderId);
        if (d != null && !d.equals(decisionProviderId)) {
            decisionProviderId = d; w.put("decision_provider", d);
        }
        String x = mapping.get(extractionProviderId);
        if (x != null && !x.equals(extractionProviderId)) {
            extractionProviderId = x; w.put("extraction_provider", x);
        }
        if (!providerAliases.isEmpty()) w.put("provider_aliases", encodeFields(providerAliases));
        remapProposals(w, providerAliases);
        clearMissingRouting(w);
    }
    private void putProfile(Write w, Profile p) {
        w.put("profile." + p.id + ".name", p.name);
        w.put("profile." + p.id + ".prompt", p.systemPrompt == null ? "" : p.systemPrompt);
        w.put("profile." + p.id + ".provider", p.providerId);
        w.put("profile." + p.id + ".model", p.model);
        w.put("profile." + p.id + ".thinking", normalizeThinking(p.thinking));
        w.put("profile." + p.id + ".voice", Voice.normalizeMode(p.voiceMode));
        w.put("profile." + p.id + ".voice_name", Voice.normalizeVoiceName(p.voiceName));
        w.put("profile." + p.id + ".language", Voice.normalizeLanguage(p.voiceLanguage));
        w.put("profile." + p.id + ".route_commands", p.routeSimpleCommands ? "1" : "0");
        w.put("profile." + p.id + ".route_voice", normalizeRouteVoice(p.routeVoice));
    }
    private void putGrants(Write w, Profile p) { w.put(grantsKey(p.id), encodeGrants(p.grants)); }
    private void putRules(Write w, Profile p) { w.put(rulesKey(p.id), encodeRules(p.rules)); }
    private void putLists(Write w) {
        w.put("provider_ids", joinProviderIds(providers));
        w.put("profile_ids", joinProfileIds(profiles));
    }
    private static String joinProviderIds(List<Provider> list) {
        StringBuilder b = new StringBuilder();
        for (Provider p : list) { if (b.length() > 0) b.append(','); b.append(p.id); }
        return b.toString();
    }
    private long nextProviderRevision() { return ++providerRevision; }

    private static String joinProfileIds(List<Profile> list) {
        StringBuilder b = new StringBuilder();
        for (Profile p : list) { if (b.length() > 0) b.append(','); b.append(p.id); }
        return b.toString();
    }

    synchronized Provider findProvider(String id) {
        for (Provider p : providers) if (p.id.equals(id)) return p;
        return null;
    }
    // Follows schema 6 id aliases so old quarantined profiles and proposals still resolve.
    String resolveProviderId(String id) {
        String cur = id == null ? "" : id;
        LinkedHashSet<String> seen = new LinkedHashSet<>();
        while (!cur.isEmpty() && seen.add(cur)) {
            String next = providerAliases.get(cur);
            if (next == null || next.isEmpty()) break;
            cur = next;
        }
        return cur;
    }
    Profile findProfile(String id) {
        for (Profile p : profiles) if (p.id.equals(id)) return p;
        return null;
    }
    Profile findProfileByName(String name) {
        if (name == null) return null;
        String n = name.trim();
        for (Profile p : profiles) if (p.name.equals(n)) return p;
        return null;
    }
    Profile activeProfile() { return findProfile(activeProfileId); }
    Provider providerFor(Profile profile) { return profile == null ? null : findProvider(profile.providerId); }

    private static String cleanKey(String key) {
        String k = key == null ? "" : key.trim();
        if (k.length() > 4000) throw new IllegalArgumentException("The API key is too long.");
        for (int i = 0; i < k.length(); i++) {
            char c = k.charAt(i);
            if (c < 0x20 || c == 0x7f) throw new IllegalArgumentException("The API key contains an invalid character.");
        }
        return k;
    }

    private synchronized Provider addBuiltInProvider(String engineId, String name, String base, String key,
            Map<String,String> fields) throws Exception {
        String id = engineId == null ? "" : engineId.trim();
        if (id.isEmpty() || id.length() > 80 || !id.matches("[A-Za-z0-9._-]+"))
            throw new IllegalArgumentException("Unknown provider.");
        if (Provider.CUSTOM.equals(id)) throw new IllegalArgumentException("Unknown provider.");
        if (findProvider(id) != null) throw new IllegalArgumentException("That provider is already added.");
        String k = cleanKey(key);
        if (k.isEmpty()) throw new IllegalArgumentException("Enter an API key.");
        String n = name == null || name.trim().isEmpty() ? id : name.trim();
        if (n.length() > 120 || n.indexOf('\n') >= 0 || n.indexOf('\r') >= 0)
            throw new IllegalArgumentException("Enter a shorter provider name.");
        String b = base == null || base.trim().isEmpty() ? "" : normalizeBase(base);
        LinkedHashMap<String,String> f = ModelCatalog.normalizeFields(id, fields);
        Provider provider = new Provider(id, id, b, k);
        provider.name = n;
        provider.fields.putAll(f);
        provider.keyError = false;
        provider.authType = Provider.API_KEY;
        Write w = new Write();
        putProvider(w, provider);
        w.put("provider_ids", joinProviderIds(providers).isEmpty() ? provider.id : joinProviderIds(providers) + "," + provider.id);
        w.commit(bytes);
        provider.revision = nextProviderRevision();
        providers.add(provider);
        return provider;
    }

    Provider addBuiltInProvider(String engineId, String name, String key, Map<String,String> fields) throws Exception {
        return addBuiltInProvider(engineId, name, "", key, fields);
    }

    Provider addCustomProvider(String base, String key) throws Exception { return addCustomProvider("", base, key); }

    // An empty name is allowed: the provider is then shown by its host.
    static String checkCustomName(String name) {
        String n = name == null ? "" : name.trim();
        if (n.length() > 60) throw new IllegalArgumentException("Use a name of 60 characters or fewer.");
        for (int i = 0; i < n.length(); i++)
            if (Character.isISOControl(n.charAt(i))) throw new IllegalArgumentException("Use one line for the name.");
        return n.isEmpty() ? Provider.CUSTOM : n;
    }

    synchronized Provider addCustomProvider(String name, String base, String key) throws Exception {
        String n = checkCustomName(name);
        String b = normalizeBase(base);
        String k = cleanKey(key);
        Provider provider = new Provider(UUID.randomUUID().toString(), Provider.CUSTOM, b, k);
        provider.name = n;
        provider.keyError = false;
        provider.authType = Provider.API_KEY;
        Write w = new Write();
        putProvider(w, provider);
        w.put("provider_ids", joinProviderIds(providers).isEmpty() ? provider.id : joinProviderIds(providers) + "," + provider.id);
        w.commit(bytes);
        provider.revision = nextProviderRevision();
        providers.add(provider);
        return provider;
    }

    // Old three-argument form used by existing tests and old callers: maps the old presets.
    Provider addProvider(String preset, String base, String key) throws Exception {
        String engineId = ModelCatalog.legacyEngineId(preset);
        if (engineId != null)
            return addBuiltInProvider(engineId, ModelCatalog.legacyName(preset), base, key, null);
        return addCustomProvider(base, key);
    }

    synchronized void updateProvider(String id, String name, String base, String key, Map<String,String> fields) throws Exception {
        Provider existing = findProvider(id);
        if (existing == null) throw new IllegalArgumentException("Provider not found.");
        Provider staged;
        if (existing.custom()) {
            staged = new Provider(id, Provider.CUSTOM, normalizeBase(base), cleanKey(key));
            staged.name = name == null ? existing.name : checkCustomName(name);
        } else {
            String k = cleanKey(key);
            if (k.isEmpty()) throw new IllegalArgumentException("Enter an API key.");
            String n = name == null || name.trim().isEmpty() ? existing.name : name.trim();
            if (n.length() > 120 || n.indexOf('\n') >= 0 || n.indexOf('\r') >= 0)
                throw new IllegalArgumentException("Enter a shorter provider name.");
            String b = base == null || base.trim().isEmpty() ? existing.base : normalizeBase(base);
            staged = new Provider(id, existing.preset, b, k);
            staged.name = n;
            staged.fields.putAll(ModelCatalog.normalizeFields(existing.engineId(), fields));
        }
        staged.keyError = false;
        staged.authType = Provider.API_KEY;
        staged.credential = "";
        staged.loginError = false;
        Write w = new Write();
        putProvider(w, staged);
        w.commit(bytes);
        existing.name = staged.name;
        existing.base = staged.base;
        existing.key = staged.key;
        existing.keyError = false;
        existing.authType = staged.authType;
        existing.credential = "";
        existing.loginError = false;
        existing.fields.clear();
        existing.fields.putAll(staged.fields);
        existing.revision = nextProviderRevision();
    }

    synchronized void updateProvider(String id, String preset, String base, String key) throws Exception {
        Provider existing = findProvider(id);
        if (existing == null) throw new IllegalArgumentException("Provider not found.");
        if (existing.custom()) updateProvider(id, existing.name, base, key, Collections.<String,String>emptyMap());
        else updateProvider(id, existing.name, base == null || base.trim().isEmpty() ? existing.base : base, key, existing.fields);
    }

    // Snapshot used to abandon an in-flight login if the provider changed meanwhile.
    static final class LoginSnapshot {
        final boolean exists;
        final String authType, credential, key, preset;
        final long revision;
        LoginSnapshot(boolean exists, String authType, String credential, String key, String preset, long revision) {
            this.exists = exists; this.authType = authType == null ? "" : authType;
            this.credential = credential == null ? "" : credential;
            this.key = key == null ? "" : key; this.preset = preset == null ? "" : preset;
            this.revision = revision;
        }
    }

    synchronized LoginSnapshot loginSnapshot(String id) {
        Provider p = findProvider(id);
        return p == null ? new LoginSnapshot(false, "", "", "", "", -1)
            : new LoginSnapshot(true, p.authType, p.credential, p.key, p.preset, p.revision);
    }

    // Commits a login credential only after the login succeeded, replacing any saved API key
    // atomically. Returns false (and writes nothing) when the provider changed while login ran.
    synchronized boolean commitLoginCredential(String id, String engineId, String name,
            LoginSnapshot expected, String credentialJson) throws Exception {
        AuthCredential parsed = AuthCredential.parse(credentialJson);
        String providerId = id == null ? "" : id.trim();
        if (providerId.isEmpty() || providerId.length() > 80 || !providerId.matches("[A-Za-z0-9._-]+")
            || Provider.CUSTOM.equals(providerId))
            throw new IllegalArgumentException("Unknown provider.");
        Provider existing = findProvider(providerId);
        boolean exists = existing != null;
        if (expected != null) {
            if (exists != expected.exists) return false;
            if (exists && expected.revision != existing.revision) return false;
        }
        if (existing != null && existing.custom())
            throw new IllegalArgumentException("Custom providers do not support sign-in.");
        String display = existing != null ? existing.name : (name == null || name.trim().isEmpty() ? providerId : name.trim());
        if (display == null || display.length() > 120 || display.indexOf('\n') >= 0 || display.indexOf('\r') >= 0)
            throw new IllegalArgumentException("Enter a shorter provider name.");
        Provider staged;
        if (existing == null) {
            String preset = engineId == null || engineId.trim().isEmpty() ? providerId : engineId.trim();
            staged = new Provider(providerId, preset, "", "");
            staged.name = display;
        } else {
            staged = new Provider(existing.id, existing.preset, existing.base, "");
            staged.name = existing.name;
            staged.fields.putAll(existing.fields);
        }
        staged.authType = Provider.OAUTH;
        staged.credential = parsed.raw;
        staged.key = "";
        staged.keyError = false;
        staged.loginError = false;
        Write w = new Write();
        putProvider(w, staged);
        if (existing == null) {
            String ids = joinProviderIds(providers);
            w.put("provider_ids", ids.isEmpty() ? staged.id : ids + "," + staged.id);
        }
        w.commit(bytes);
        if (existing == null) {
            staged.revision = nextProviderRevision();
            providers.add(staged);
        } else {
            existing.preset = staged.preset;
            existing.name = staged.name;
            existing.base = staged.base;
            existing.key = "";
            existing.keyError = false;
            existing.authType = Provider.OAUTH;
            existing.credential = parsed.raw;
            existing.loginError = false;
            existing.fields.clear();
            existing.fields.putAll(staged.fields);
            existing.revision = nextProviderRevision();
        }
        return true;
    }

    // Replaces a rotated credential only if it is still the one that was refreshed.
    synchronized boolean commitRefreshedCredential(String id, String oldCredential, String newCredentialJson) throws Exception {
        AuthCredential parsed = AuthCredential.parse(newCredentialJson);
        Provider existing = findProvider(id);
        if (existing == null || !existing.isOAuth()) return false;
        String old = oldCredential == null ? "" : oldCredential;
        if (!old.equals(existing.credential == null ? "" : existing.credential)) return false;
        Provider staged = new Provider(existing.id, existing.preset, existing.base, "");
        staged.name = existing.name;
        staged.fields.putAll(existing.fields);
        staged.authType = Provider.OAUTH;
        staged.credential = parsed.raw;
        staged.key = "";
        staged.keyError = false;
        staged.loginError = false;
        Write w = new Write();
        putProvider(w, staged);
        w.commit(bytes);
        existing.key = "";
        existing.keyError = false;
        existing.authType = Provider.OAUTH;
        existing.credential = parsed.raw;
        existing.loginError = false;
        return true;
    }

    // A rejected refresh leaves the provider entry needing sign-in; only a new login restores it.
    synchronized boolean rejectLoginCredential(String id, String expectedCredential) {
        Provider existing = findProvider(id);
        if (existing == null || !existing.isOAuth()) return false;
        String expected = expectedCredential == null ? "" : expectedCredential;
        if (!expected.equals(existing.credential == null ? "" : existing.credential)) return false;
        Provider staged = new Provider(existing.id, existing.preset, existing.base, "");
        staged.name = existing.name;
        staged.fields.putAll(existing.fields);
        staged.authType = Provider.OAUTH;
        staged.credential = "";
        staged.key = "";
        staged.keyError = false;
        staged.loginError = false;
        Write w = new Write();
        try { putProvider(w, staged); }
        catch (Exception e) { throw new IllegalStateException("Could not save sign-in state.", e); }
        w.commit(bytes);
        existing.credential = "";
        existing.key = "";
        existing.keyError = false;
        existing.loginError = false;
        return true;
    }

    // Signing out removes only the credential; the provider entry and its profiles remain.
    synchronized void signOutProvider(String id) {
        Provider existing = findProvider(id);
        if (existing == null) throw new IllegalArgumentException("Provider not found.");
        Provider staged = new Provider(existing.id, existing.preset, existing.base, "");
        staged.name = existing.name;
        staged.fields.putAll(existing.fields);
        staged.authType = Provider.OAUTH;
        staged.credential = "";
        staged.key = "";
        staged.keyError = false;
        staged.loginError = false;
        Write w = new Write();
        try { putProvider(w, staged); }
        catch (Exception e) { throw new IllegalStateException("Could not save sign-in state.", e); }
        w.commit(bytes);
        existing.authType = Provider.OAUTH;
        existing.credential = "";
        existing.key = "";
        existing.keyError = false;
        existing.loginError = false;
        existing.revision = nextProviderRevision();
    }

    synchronized void removeProvider(String id) {
        Provider existing = findProvider(id);
        if (existing == null) throw new IllegalArgumentException("Provider not found.");
        for (Profile p : profiles)
            if (id.equals(p.providerId)) throw new IllegalArgumentException("Profiles still use this provider.");
        ArrayList<Provider> remaining = new ArrayList<>();
        for (Provider p : providers) if (!p.id.equals(id)) remaining.add(p);
        Write w = new Write();
        removeProviderFields(w, id);
        w.put("provider_ids", joinProviderIds(remaining));
        if (id.equals(decisionProviderId)) {
            decisionProviderId = ""; decisionModel = "";
            w.remove("decision_provider"); w.remove("decision_model");
        }
        if (id.equals(extractionProviderId)) {
            extractionProviderId = ""; extractionModel = "";
            w.remove("extraction_provider"); w.remove("extraction_model");
        }
        w.commit(bytes);
        providers.remove(existing);
    }
    Profile addProfile(String name, String systemPrompt, String providerId, String model, String thinking) throws Exception {
        return addProfile(name, systemPrompt, providerId, model, thinking, null);
    }
    Profile addProfile(String name, String systemPrompt, String providerId, String model, String thinking,
            Map<String,String> initialGrants) throws Exception {
        return addProfile(name, systemPrompt, providerId, model, thinking, initialGrants,
            Voice.MODE_TEXT, "", Voice.DEFAULT_LANGUAGE);
    }
    Profile addProfile(String name, String systemPrompt, String providerId, String model, String thinking,
            Map<String,String> initialGrants, String voiceMode, String voiceName, String voiceLanguage) throws Exception {
        String n = checkName(name);
        if (Builder.NAME.equalsIgnoreCase(n))
            throw new IllegalArgumentException("That name is reserved for the built-in Builder.");
        String m = checkModel(model);
        if (findProvider(providerId) == null) throw new IllegalArgumentException("Choose a provider.");
        String id = UUID.randomUUID().toString();
        String folder = WorkspaceFiles.uniqueProfileFolder(n, profileFolders.values());
        Profile profile = new Profile(id, n,
            systemPrompt == null ? "" : systemPrompt.trim(), providerId, m, normalizeThinking(thinking), folder,
            voiceMode, voiceName, voiceLanguage);
        profileFolders.put(id, folder);
        if (initialGrants != null) {
            for (Map.Entry<String,String> e : initialGrants.entrySet()) {
                if (e.getKey() == null || e.getKey().isEmpty()) continue;
                if (Builder.isTool(e.getKey()))
                    throw new IllegalArgumentException("The Builder's own tools cannot be granted to another profile.");
                String level = normalizeGrantLevel(e.getValue());
                if (level != null) profile.grants.put(e.getKey(), level);
            }
        }
        // The built-in Builder starts with the first profile's provider and model when it has none.
        Profile builder = findProfile(Builder.ID);
        boolean copyToBuilder = builder != null && (builder.providerId == null || builder.providerId.isEmpty()
            || builder.model == null || builder.model.isEmpty());
        Write w = new Write();
        putProfile(w, profile);
        if (copyToBuilder) {
            Profile staged = new Profile(builder.id, builder.name, builder.systemPrompt,
                providerId, m, builder.thinking, builder.documentsFolder);
            staged.routeSimpleCommands = builder.routeSimpleCommands;
            staged.routeVoice = builder.routeVoice;
            putProfile(w, staged);
        }
        w.put("profile_folders", encodeProfileFolders(profileFolders));
        if (!profile.grants.isEmpty()) putGrants(w, profile);
        w.put("profile_ids", joinProfileIds(profiles).isEmpty() ? profile.id : joinProfileIds(profiles) + "," + profile.id);
        boolean first = activeProfileId.isEmpty();
        if (first) w.put("active_profile", profile.id);
        w.commit(bytes);
        profiles.add(profile);
        if (copyToBuilder) { builder.providerId = providerId; builder.model = m; }
        if (first) activeProfileId = profile.id;
        return profile;
    }
    void updateProfile(String id, String name, String systemPrompt, String providerId, String model, String thinking) throws Exception {
        Profile profile = findProfile(id);
        if (profile == null) throw new IllegalArgumentException("Profile not found.");
        updateProfile(id, name, systemPrompt, providerId, model, thinking,
            profile.voiceMode, profile.voiceName, profile.voiceLanguage);
    }
    void updateProfile(String id, String name, String systemPrompt, String providerId, String model, String thinking,
            String voiceMode, String voiceName, String voiceLanguage) throws Exception {
        Profile profile = findProfile(id);
        if (profile == null) throw new IllegalArgumentException("Profile not found.");
        String n = checkName(name);
        if (Builder.isBuiltin(profile)) {
            if (!Builder.NAME.equals(n)) throw new IllegalArgumentException("The built-in Builder cannot be renamed.");
            n = Builder.NAME;
        } else if (Builder.NAME.equalsIgnoreCase(n) && (profile.name == null || !profile.name.equalsIgnoreCase(n))) {
            throw new IllegalArgumentException("That name is reserved for the built-in Builder.");
        }
        String m = checkModel(model);
        if (findProvider(providerId) == null) throw new IllegalArgumentException("Choose a provider.");
        Profile staged = new Profile(id, n, systemPrompt == null ? "" : systemPrompt.trim(), providerId, m, normalizeThinking(thinking),
            profile.documentsFolder, voiceMode, voiceName, voiceLanguage);
        staged.routeSimpleCommands = profile.routeSimpleCommands;
        staged.routeVoice = profile.routeVoice;
        Write w = new Write();
        putProfile(w, staged);
        w.commit(bytes);
        profile.name = staged.name;
        profile.systemPrompt = staged.systemPrompt;
        profile.providerId = staged.providerId;
        profile.model = staged.model;
        profile.thinking = staged.thinking;
        profile.voiceMode = staged.voiceMode;
        profile.voiceName = staged.voiceName;
        profile.voiceLanguage = staged.voiceLanguage;
    }
    void setRouteSimpleCommands(String profileId, boolean on) {
        Profile profile = findProfile(profileId);
        if (profile == null) throw new IllegalArgumentException("Profile not found.");
        if (on == profile.routeSimpleCommands) return;
        Write w = new Write();
        w.put("profile." + profileId + ".route_commands", on ? "1" : "0");
        w.commit(bytes);
        profile.routeSimpleCommands = on;
    }
    void setRouteVoice(String profileId, String value) {
        Profile profile = findProfile(profileId);
        if (profile == null) throw new IllegalArgumentException("Profile not found.");
        String next = normalizeRouteVoice(value);
        if (next.equals(profile.routeVoice)) return;
        Write w = new Write();
        w.put("profile." + profileId + ".route_voice", next);
        w.commit(bytes);
        profile.routeVoice = next;
    }
    void setHomeAssistantServer(String serverId) {
        String next = serverId == null ? "" : serverId.trim();
        if (!next.isEmpty() && findServer(next) == null) throw new IllegalArgumentException("Server not found.");
        if (next.equals(homeAssistantServerId)) return;
        Write w = new Write();
        if (next.isEmpty()) w.remove("routing_ha_server");
        else w.put("routing_ha_server", next);
        w.commit(bytes);
        homeAssistantServerId = next;
    }
    McpServers.Server homeAssistantServer() {
        return homeAssistantServerId.isEmpty() ? null : findServer(homeAssistantServerId);
    }
    String grantFor(Profile profile, String tool) {
        return profile == null || tool == null ? null : profile.grants.get(tool);
    }
    List<Rule> rulesFor(Profile profile, String tool) {
        ArrayList<Rule> out = new ArrayList<>();
        if (profile == null || tool == null) return out;
        for (Rule r : profile.rules) if (tool.equals(r.tool)) out.add(r);
        return out;
    }
    // Rules only work while their tool is on Ask. On Allow or Off they are kept but frozen.
    static boolean rulesFrozen(String level) { return !GRANT_ASK.equals(level); }
    void setGrant(String profileId, String tool, String level) {
        if (tool == null || tool.isEmpty()) throw new IllegalArgumentException("Tool not found.");
        if (Builder.isTool(tool)) throw new IllegalArgumentException("The Builder's own tools cannot be changed.");
        Profile profile = findProfile(profileId);
        if (profile == null) throw new IllegalArgumentException("Profile not found.");
        String nextLevel = normalizeGrantLevel(level);
        LinkedHashMap<String,String> next = new LinkedHashMap<>(profile.grants);
        if (nextLevel == null) next.remove(tool); else next.put(tool, nextLevel);
        if (next.equals(profile.grants)) return;
        Write w = new Write();
        w.put(grantsKey(profile.id), encodeGrants(next));
        w.commit(bytes);
        profile.grants.clear(); profile.grants.putAll(next);
    }
    void setGrants(String profileId, Map<String,String> levels) {
        Profile profile = findProfile(profileId);
        if (profile == null) throw new IllegalArgumentException("Profile not found.");
        if (levels == null) return;
        LinkedHashMap<String,String> next = new LinkedHashMap<>(profile.grants);
        ArrayList<Rule> kept = new ArrayList<>(profile.rules);
        for (Map.Entry<String,String> e : levels.entrySet()) {
            if (e.getKey() == null || e.getKey().isEmpty()) throw new IllegalArgumentException("Tool not found.");
            if (Builder.isTool(e.getKey())) throw new IllegalArgumentException("The Builder's own tools cannot be changed.");
            String level = normalizeGrantLevel(e.getValue());
            if (level == null) next.remove(e.getKey()); else next.put(e.getKey(), level);
        }
        Set<String> valid = mcpToolNames(profile);
        next.keySet().removeIf(t -> t.startsWith(McpServers.PREFIX) && !valid.contains(t));
        kept.removeIf(r -> r.tool.startsWith(McpServers.PREFIX) && !valid.contains(r.tool));
        Set<String> allExt = allExtensionTools();
        Set<String> selectedExt = extensionToolsFor(profile);
        next.keySet().removeIf(t -> allExt.contains(t) && !selectedExt.contains(t));
        kept.removeIf(r -> allExt.contains(r.tool) && !selectedExt.contains(r.tool));
        boolean grantsChanged = !next.equals(profile.grants);
        boolean rulesChanged = kept.size() != profile.rules.size();
        if (!grantsChanged && !rulesChanged) return;
        Write w = new Write();
        if (grantsChanged) w.put(grantsKey(profile.id), encodeGrants(next));
        if (rulesChanged) w.put(rulesKey(profile.id), encodeRules(kept));
        w.commit(bytes);
        if (grantsChanged) { profile.grants.clear(); profile.grants.putAll(next); }
        if (rulesChanged) { profile.rules.clear(); profile.rules.addAll(kept); }
    }
    Rule addRule(String profileId, String tool, Map<String,String> args) {
        if (tool == null || tool.isEmpty()) throw new IllegalArgumentException("Tool not found.");
        Profile profile = findProfile(profileId);
        if (profile == null) throw new IllegalArgumentException("Profile not found.");
        if (!GRANT_ASK.equals(profile.grants.get(tool)))
            throw new IllegalArgumentException("Rules need an Ask grant.");
        if (args == null || args.isEmpty()) throw new IllegalArgumentException("Choose at least one argument.");
        LinkedHashMap<String,String> copy = new LinkedHashMap<>();
        for (Map.Entry<String,String> e : args.entrySet()) {
            if (e.getKey() == null || e.getValue() == null) throw new IllegalArgumentException("Invalid rule argument.");
            copy.put(e.getKey(), e.getValue());
        }
        for (Rule existing : profile.rules) if (existing.tool.equals(tool) && existing.args.equals(copy)) return existing;
        Rule rule = new Rule(tool, copy);
        ArrayList<Rule> next = new ArrayList<>(profile.rules);
        next.add(rule);
        Write w = new Write();
        w.put(rulesKey(profile.id), encodeRules(next));
        w.commit(bytes);
        profile.rules.add(rule);
        return rule;
    }
    void deleteRule(String profileId, Rule rule) {
        if (rule != null) deleteRules(profileId, Collections.singletonList(rule));
    }
    // Matches by value, so rules picked before a reload are still found.
    void deleteRules(String profileId, Collection<Rule> rules) {
        Profile profile = findProfile(profileId);
        if (profile == null) throw new IllegalArgumentException("Profile not found.");
        ArrayList<Rule> next = new ArrayList<>(profile.rules);
        next.removeIf(r -> { for (Rule gone : rules) if (r.tool.equals(gone.tool) && r.args.equals(gone.args)) return true; return false; });
        if (next.size() == profile.rules.size()) return;
        Write w = new Write();
        w.put(rulesKey(profile.id), encodeRules(next));
        w.commit(bytes);
        profile.rules.clear();
        profile.rules.addAll(next);
    }
    void setConfirmTimeout(int seconds) {
        if (seconds < MIN_CONFIRM_TIMEOUT || seconds > MAX_CONFIRM_TIMEOUT)
            throw new IllegalArgumentException("Confirmation timeout must be between " + MIN_CONFIRM_TIMEOUT + " and " + MAX_CONFIRM_TIMEOUT + " seconds.");
        if (seconds == confirmTimeoutSeconds) return;
        Write w = new Write();
        w.put("confirm_timeout", String.valueOf(seconds));
        w.commit(bytes);
        confirmTimeoutSeconds = seconds;
    }

    void setShowThinking(boolean show) {
        if (show == showThinking) return;
        Write w = new Write();
        w.put("show_thinking", String.valueOf(show));
        w.commit(bytes);
        showThinking = show;
    }

    private static String voiceStyle(String saved) {
        return VOICE_WAVES.equals(saved) || VOICE_HYBRID.equals(saved) ? saved : VOICE_HOLOGRAM;
    }

    void setVoiceStyle(String style) {
        String next = voiceStyle(style);
        if (next.equals(voiceStyle)) return;
        Write w = new Write();
        w.put("voice_style", next);
        w.commit(bytes);
        voiceStyle = next;
    }

    void setSpeechEngine(String engine) {
        String next = engine == null ? "" : engine.trim();
        if (next.equals(speechEngine)) return;
        Write w = new Write();
        if (next.isEmpty()) w.remove("speech_engine");
        else w.put("speech_engine", next);
        w.commit(bytes);
        speechEngine = next;
    }

    static String normalizeRecognitionEngine(String engine) {
        return RECOGNITION_SHERPA.equals(engine == null ? "" : engine.trim().toLowerCase(Locale.ROOT))
            ? RECOGNITION_SHERPA : RECOGNITION_ANDROID;
    }

    void setRecognitionEngine(String engine) {
        String next = normalizeRecognitionEngine(engine);
        if (next.equals(recognitionEngine)) return;
        Write w = new Write();
        w.put(RECOGNITION_ENGINE_KEY, next);
        w.commit(bytes);
        recognitionEngine = next;
    }

    void setDecisionModel(String providerId, String model) { setRoutingModel(true, providerId, model); }
    void setExtractionModel(String providerId, String model) { setRoutingModel(false, providerId, model); }
    private void setRoutingModel(boolean decision, String providerId, String model) {
        String p = providerId == null ? "" : providerId.trim();
        String m = model == null ? "" : model.trim();
        if (m.isEmpty()) p = "";
        else {
            Provider chosen = findProvider(p);
            if (chosen == null) throw new IllegalArgumentException("Choose a provider.");
            if (!chosen.decisionAllowed())
                throw new IllegalArgumentException("That provider cannot be used for decision models.");
            m = checkModel(m);
        }
        String oldProvider = decision ? decisionProviderId : extractionProviderId;
        String oldModel = decision ? decisionModel : extractionModel;
        if (p.equals(oldProvider) && m.equals(oldModel)) return;
        Write w = new Write();
        String providerKey = decision ? "decision_provider" : "extraction_provider";
        String modelKey = decision ? "decision_model" : "extraction_model";
        if (p.isEmpty()) { w.remove(providerKey); w.remove(modelKey); }
        else { w.put(providerKey, p); w.put(modelKey, m); }
        w.commit(bytes);
        if (decision) { decisionProviderId = p; decisionModel = m; }
        else { extractionProviderId = p; extractionModel = m; }
    }
    Provider decisionProvider() { return decisionProviderId.isEmpty() ? null : findProvider(decisionProviderId); }
    Provider extractionProvider() { return extractionProviderId.isEmpty() ? null : findProvider(extractionProviderId); }

    void setActiveProfile(String id) {
        if (findProfile(id) == null) throw new IllegalArgumentException("Profile not found.");
        Write w = new Write();
        w.put("active_profile", id);
        w.commit(bytes);
        activeProfileId = id;
    }
    // Removes one profile record (its provider stays) in one commit and returns it.
    Profile removeProfile(String id) {
        if (Builder.isBuiltinId(id)) throw new IllegalArgumentException("The built-in Builder cannot be deleted.");
        Profile profile = findProfile(id);
        if (profile == null) throw new IllegalArgumentException("Profile not found.");
        ArrayList<Profile> remaining = new ArrayList<>();
        for (Profile p : profiles) if (!p.id.equals(id)) remaining.add(p);
        String nextActive = activeProfileId;
        if (activeProfileId.equals(id)) {
            nextActive = "";
            for (Profile p : remaining) if (!Builder.isBuiltin(p)) { nextActive = p.id; break; }
        }
        Write w = new Write();
        w.remove("profile." + id + ".name");
        w.remove("profile." + id + ".prompt");
        w.remove("profile." + id + ".provider");
        w.remove("profile." + id + ".model");
        w.remove("profile." + id + ".thinking");
        w.remove("profile." + id + ".voice");
        w.remove("profile." + id + ".voice_name");
        w.remove("profile." + id + ".language");
        w.remove("profile." + id + ".route_commands");
        w.remove("profile." + id + ".route_voice");
        w.put("profile_ids", joinProfileIds(remaining));
        if (!nextActive.equals(activeProfileId)) {
            if (nextActive.isEmpty()) w.remove("active_profile");
            else w.put("active_profile", nextActive);
        }
        w.commit(bytes);
        profiles.remove(profile);
        activeProfileId = nextActive;
        return profile;
    }
    // Puts a removed profile record back under its original id, in one commit.
    Profile restoreProfile(String id, String name, String systemPrompt, String providerId, String model, String thinking) throws Exception {
        return restoreProfile(id, name, systemPrompt, providerId, model, thinking,
            Voice.MODE_TEXT, "", Voice.DEFAULT_LANGUAGE, false);
    }
    Profile restoreProfile(String id, String name, String systemPrompt, String providerId, String model, String thinking,
            String voiceMode, String voiceName, String voiceLanguage) throws Exception {
        return restoreProfile(id, name, systemPrompt, providerId, model, thinking,
            voiceMode, voiceName, voiceLanguage, false);
    }
    Profile restoreProfile(String id, String name, String systemPrompt, String providerId, String model, String thinking,
            String voiceMode, String voiceName, String voiceLanguage, boolean routeSimpleCommands) throws Exception {
        return restoreProfile(id, name, systemPrompt, providerId, model, thinking,
            voiceMode, voiceName, voiceLanguage, routeSimpleCommands, ROUTE_SPEAK);
    }
    Profile restoreProfile(String id, String name, String systemPrompt, String providerId, String model, String thinking,
            String voiceMode, String voiceName, String voiceLanguage, boolean routeSimpleCommands,
            String routeVoice) throws Exception {
        if (id == null || id.isEmpty() || findProfile(id) != null) throw new IllegalArgumentException("Profile already exists.");
        if (Builder.isBuiltinId(id)) throw new IllegalArgumentException("The built-in Builder cannot be restored.");
        providerId = resolveProviderId(providerId);
        if (findProvider(providerId) == null) throw new IllegalArgumentException("Choose a provider.");
        String n = checkName(name);
        if (Builder.NAME.equalsIgnoreCase(n)) throw new IllegalArgumentException("That name is reserved for the built-in Builder.");
        String folder = profileFolders.get(id);
        if (folder == null || folder.isEmpty()) {
            folder = WorkspaceFiles.uniqueProfileFolder(n, profileFolders.values());
            profileFolders.put(id, folder);
        }
        Profile profile = new Profile(id, n, systemPrompt == null ? "" : systemPrompt.trim(),
            providerId, checkModel(model), normalizeThinking(thinking), folder, voiceMode, voiceName, voiceLanguage);
        profile.routeSimpleCommands = routeSimpleCommands;
        profile.routeVoice = normalizeRouteVoice(routeVoice);
        // The grants, rules, skill picks and server picks of a deleted profile stay stored under its id.
        decodeGrants(bytes.get(grantsKey(id), ""), profile.grants);
        profile.grants.keySet().removeIf(Builder::isTool);
        profile.rules.addAll(decodeRules(bytes.get(rulesKey(id), "")));
        readProfileSkills(profile);
        readProfileExtensions(profile);
        readProfileServers(profile);
        Write w = new Write();
        putProfile(w, profile);
        w.put("profile_folders", encodeProfileFolders(profileFolders));
        putGrants(w, profile);
        putRules(w, profile);
        w.put(profileSkillsKey(id), String.join(",", profile.skills));
        w.put(profileExtensionsKey(id), String.join(",", profile.extensions));
        ArrayList<Profile> all = new ArrayList<>(profiles);
        all.add(profile);
        w.put("profile_ids", joinProfileIds(all));
        boolean first = activeProfileId.isEmpty();
        if (first) w.put("active_profile", profile.id);
        w.commit(bytes);
        profiles.add(profile);
        if (first) activeProfileId = profile.id;
        return profile;
    }

    // ---- Skills: one shared list, picked per profile ----

    private void readSkills() {
        String ids = bytes.get("skill_ids", "");
        if (!ids.isEmpty()) for (String id : ids.split(",")) {
            if (id.isEmpty() || findSkill(id) != null) continue;
            Skill s = new Skill(id);
            s.name = bytes.get(skillKey(id, "name"), "");
            s.description = bytes.get(skillKey(id, "description"), "");
            s.currentVersion = bytes.get(skillKey(id, "current"), "");
            s.previousVersion = bytes.get(skillKey(id, "previous"), "");
            s.pendingVersion = bytes.get(skillKey(id, "pending"), "");
            s.pendingReason = bytes.get(skillKey(id, "pending_reason"), "");
            s.pendingTime = parseLong(bytes.get(skillKey(id, "pending_time"), "0"));
            s.nextVersion = Math.max(1, parseInt(bytes.get(skillKey(id, "next_version"), "1"), 1));
            s.rejectedName = bytes.get(skillKey(id, "rejected_name"), "");
            s.rejectedReason = bytes.get(skillKey(id, "rejected_reason"), "");
            s.rejectionNote = bytes.get(skillKey(id, "rejected_note"), "");
            s.rejectedTime = parseLong(bytes.get(skillKey(id, "rejected_time"), "0"));
            s.serverId = bytes.get(skillKey(id, "server"), "");
            s.serverName = bytes.get(skillKey(id, "server_name"), "");
            s.uri = bytes.get(skillKey(id, "uri"), "");
            skills.add(s);
        }
    }

    private static long parseLong(String value) {
        try { return Long.parseLong(value); } catch (NumberFormatException e) { return 0; }
    }
    private static int parseInt(String value, int fallback) {
        try { return Integer.parseInt(value); } catch (NumberFormatException e) { return fallback; }
    }

    private void readProfileSkills(Profile profile) {
        profile.skills.clear();
        String ids = bytes.get(profileSkillsKey(profile.id), "");
        if (ids.isEmpty()) return;
        for (String id : ids.split(",")) {
            if (id.isEmpty()) continue;
            Skill skill = findSkill(id);
            if (skill != null && skill.approved()) profile.skills.add(id);
        }
    }

    Skill findSkill(String id) {
        if (id == null) return null;
        for (Skill s : skills) if (s.id.equals(id)) return s;
        return null;
    }

    // The name of the server an imported skill came from.
    String skillServer(Skill s) {
        McpServers.Server server = findServer(s.serverId);
        return server == null ? s.serverName : server.name;
    }

    List<Skill> skillsFrom(String serverId) {
        ArrayList<Skill> out = new ArrayList<>();
        for (Skill s : skills) if (s.imported() && s.serverId.equals(serverId)) out.add(s);
        return out;
    }

    Skill findImported(String serverId, String uri) {
        for (Skill s : skillsFrom(serverId)) if (s.uri.equals(uri)) return s;
        return null;
    }

    List<Skill> skillsFor(Profile profile) {
        ArrayList<Skill> out = new ArrayList<>();
        if (profile == null) return out;
        for (String id : profile.skills) {
            Skill s = findSkill(id);
            if (s != null && s.approved()) out.add(s);
        }
        return out;
    }

    List<String> profilesUsingSkill(String skillId) {
        ArrayList<String> out = new ArrayList<>();
        if (skillId == null) return out;
        for (Profile p : profiles) if (p.skills.contains(skillId)) out.add(p.id);
        return out;
    }

    private void putSkillFields(Write w, Skill s) {
        w.put(skillKey(s.id, "name"), s.name == null ? "" : s.name);
        w.put(skillKey(s.id, "description"), s.description == null ? "" : s.description);
        w.put(skillKey(s.id, "current"), s.currentVersion == null ? "" : s.currentVersion);
        w.put(skillKey(s.id, "previous"), s.previousVersion == null ? "" : s.previousVersion);
        w.put(skillKey(s.id, "pending"), s.pendingVersion == null ? "" : s.pendingVersion);
        w.put(skillKey(s.id, "pending_reason"), s.pendingReason == null ? "" : s.pendingReason);
        w.put(skillKey(s.id, "pending_time"), String.valueOf(s.pendingTime));
        w.put(skillKey(s.id, "next_version"), String.valueOf(Math.max(1, s.nextVersion)));
        w.put(skillKey(s.id, "rejected_name"), s.rejectedName == null ? "" : s.rejectedName);
        w.put(skillKey(s.id, "rejected_reason"), s.rejectedReason == null ? "" : s.rejectedReason);
        w.put(skillKey(s.id, "rejected_note"), s.rejectionNote == null ? "" : s.rejectionNote);
        w.put(skillKey(s.id, "rejected_time"), String.valueOf(s.rejectedTime));
        if (s.imported()) {
            w.put(skillKey(s.id, "server"), s.serverId);
            w.put(skillKey(s.id, "server_name"), s.serverName);
            w.put(skillKey(s.id, "uri"), s.uri);
        }
    }
    private void copySkillFields(Skill from, Skill to) {
        to.name = from.name; to.description = from.description;
        to.currentVersion = from.currentVersion; to.previousVersion = from.previousVersion;
        to.pendingVersion = from.pendingVersion; to.pendingReason = from.pendingReason; to.pendingTime = from.pendingTime;
        to.nextVersion = from.nextVersion;
        to.rejectedName = from.rejectedName; to.rejectedReason = from.rejectedReason;
        to.rejectionNote = from.rejectionNote; to.rejectedTime = from.rejectedTime;
        to.serverId = from.serverId; to.serverName = from.serverName; to.uri = from.uri;
    }
    private static String joinSkillIds(List<Skill> list, Skill extra) {
        StringBuilder b = new StringBuilder();
        for (Skill s : list) { if (b.length() > 0) b.append(','); b.append(s.id); }
        if (extra != null) { if (b.length() > 0) b.append(','); b.append(extra.id); }
        return b.toString();
    }

    // Adds a new skill record (when add is true) or replaces an existing one in one commit.
    Skill saveSkill(Skill desired, boolean add) {
        if (desired == null || desired.id == null || desired.id.isEmpty())
            throw new IllegalArgumentException("Skill not found.");
        Skill existing = findSkill(desired.id);
        if (add && existing != null) throw new IllegalArgumentException("Skill already exists.");
        if (!add && existing == null) throw new IllegalArgumentException("Skill not found.");
        Write w = new Write();
        putSkillFields(w, desired);
        if (add) w.put("skill_ids", joinSkillIds(skills, desired));
        w.commit(bytes);
        if (add) {
            skills.add(desired);
            return desired;
        }
        copySkillFields(desired, existing);
        return existing;
    }

    // Removes a skill record and its picks from every profile in one commit.
    Skill removeSkill(String id) {
        Skill existing = findSkill(id);
        if (existing == null) throw new IllegalArgumentException("Skill not found.");
        ArrayList<Skill> remaining = new ArrayList<>();
        for (Skill s : skills) if (!s.id.equals(id)) remaining.add(s);
        Write w = new Write();
        for (String name : new String[]{"name", "description", "current", "previous", "pending", "pending_reason",
                "pending_time", "next_version", "rejected_name", "rejected_reason", "rejected_note", "rejected_time",
                "server", "server_name", "uri"})
            w.remove(skillKey(id, name));
        w.put("skill_ids", joinSkillIds(remaining, null));
        for (Profile p : profiles) {
            if (!p.skills.contains(id)) continue;
            LinkedHashSet<String> next = new LinkedHashSet<>(p.skills);
            next.remove(id);
            w.put(profileSkillsKey(p.id), String.join(",", next));
        }
        // Deleted profiles keep their picks under their id; a restore must not bring this one back.
        for (String profileId : profileFolders.keySet()) {
            if (findProfile(profileId) != null) continue;
            LinkedHashSet<String> next = new LinkedHashSet<>(Arrays.asList(bytes.get(profileSkillsKey(profileId), "").split(",")));
            if (next.remove(id)) w.put(profileSkillsKey(profileId), String.join(",", next));
        }
        w.commit(bytes);
        skills.remove(existing);
        for (Profile p : profiles) p.skills.remove(id);
        return existing;
    }

    // Puts a quarantined skill record back under its id. Its profile picks are not restored.
    Skill restoreSkill(Skill skill) {
        if (skill == null || skill.id == null || skill.id.isEmpty() || findSkill(skill.id) != null)
            throw new IllegalArgumentException("Skill already exists.");
        Write w = new Write();
        putSkillFields(w, skill);
        w.put("skill_ids", joinSkillIds(skills, skill));
        w.commit(bytes);
        skills.add(skill);
        return skill;
    }

    void setProfileSkills(String profileId, Collection<String> ids) {
        Profile profile = findProfile(profileId);
        if (profile == null) throw new IllegalArgumentException("Profile not found.");
        LinkedHashSet<String> next = new LinkedHashSet<>();
        if (ids != null) for (String id : ids) {
            Skill skill = findSkill(id);
            if (skill != null && skill.approved()) next.add(id);
        }
        if (next.equals(profile.skills)) return;
        Write w = new Write();
        w.put(profileSkillsKey(profileId), String.join(",", next));
        w.commit(bytes);
        profile.skills.clear();
        profile.skills.addAll(next);
    }

    // Clears rejection notes for a skill name once a new submission has delivered them.
    void clearRejections(String name, String exceptId) {
        if (name == null || name.isEmpty()) return;
        ArrayList<Skill> originals = new ArrayList<>(), cleared = new ArrayList<>();
        for (Skill s : skills) {
            if (exceptId != null && s.id.equals(exceptId)) continue;
            if (s.rejectedTime <= 0 || !name.equals(s.rejectedName)) continue;
            Skill next = s.copy();
            next.rejectedName = ""; next.rejectedReason = ""; next.rejectionNote = ""; next.rejectedTime = 0;
            originals.add(s); cleared.add(next);
        }
        if (cleared.isEmpty()) return;
        Write w = new Write();
        for (Skill s : cleared) putSkillFields(w, s);
        w.commit(bytes);
        for (int i = 0; i < originals.size(); i++) copySkillFields(cleared.get(i), originals.get(i));
    }

    // ---- Extensions: one shared list, picked per profile ----

    private void readExtensions() {
        String ids = bytes.get("extension_ids", "");
        if (ids.isEmpty()) return;
        for (String id : ids.split(",")) {
            if (id.isEmpty() || findExtension(id) != null) continue;
            Extension e = new Extension(id);
            e.name = bytes.get(extensionKey(id, "name"), "");
            e.description = bytes.get(extensionKey(id, "description"), "");
            e.currentVersion = bytes.get(extensionKey(id, "current"), "");
            e.previousVersion = bytes.get(extensionKey(id, "previous"), "");
            e.digest = bytes.get(extensionKey(id, "digest"), "");
            e.previousDigest = bytes.get(extensionKey(id, "previous_digest"), "");
            e.pendingVersion = bytes.get(extensionKey(id, "pending"), "");
            e.pendingName = bytes.get(extensionKey(id, "pending_name"), "");
            e.pendingDescription = bytes.get(extensionKey(id, "pending_desc"), "");
            e.pendingReason = bytes.get(extensionKey(id, "pending_reason"), "");
            e.pendingTime = parseLong(bytes.get(extensionKey(id, "pending_time"), "0"));
            e.nextVersion = Math.max(1, parseInt(bytes.get(extensionKey(id, "next_version"), "1"), 1));
            e.rejectedName = bytes.get(extensionKey(id, "rejected_name"), "");
            e.rejectedReason = bytes.get(extensionKey(id, "rejected_reason"), "");
            e.rejectionNote = bytes.get(extensionKey(id, "rejected_note"), "");
            e.rejectedTime = parseLong(bytes.get(extensionKey(id, "rejected_time"), "0"));
            String tools = bytes.get(extensionKey(id, "tools"), "");
            if (!tools.isEmpty()) for (String tool : tools.split(",")) if (!tool.isEmpty()) e.tools.add(tool);
            extensions.add(e);
        }
    }

    private static String joinNames(Collection<String> names, String extra) {
        StringBuilder b = new StringBuilder();
        for (String name : names) {
            if (name == null || name.isEmpty()) continue;
            if (b.length() > 0) b.append(',');
            b.append(name);
        }
        if (extra != null && !extra.isEmpty()) {
            if (b.length() > 0) b.append(',');
            b.append(extra);
        }
        return b.toString();
    }

    private void readExtensionSettings() {
        String names = bytes.get("extension_settings_names", "");
        if (names.isEmpty()) return;
        for (String name : names.split(",")) {
            if (name.isEmpty() || extensionSettings.containsKey(name)) continue;
            extensionSettings.put(name, Extensions.decodeValues(bytes.get(extensionSettingsKey(name), ""), secrets));
        }
    }

    LinkedHashMap<String,String> extensionSettings(String name) {
        LinkedHashMap<String,String> found = name == null ? null : extensionSettings.get(name);
        return found == null ? new LinkedHashMap<String,String>() : new LinkedHashMap<>(found);
    }

    void setExtensionSettings(String name, Map<String,String> values) throws Exception {
        if (name == null || name.isEmpty()) throw new IllegalArgumentException("Extension name is missing.");
        LinkedHashMap<String,String> next = new LinkedHashMap<>();
        if (values != null) for (Map.Entry<String,String> e : values.entrySet())
            if (e.getKey() != null && e.getValue() != null) next.put(e.getKey(), e.getValue());
        LinkedHashMap<String,String> old = extensionSettings.get(name);
        if (old == null && next.isEmpty()) return;
        if (old != null && old.equals(next)) return;
        String encoded = Extensions.encodeValues(next, secrets);
        Write w = new Write();
        if (encoded.isEmpty()) w.remove(extensionSettingsKey(name));
        else w.put(extensionSettingsKey(name), encoded);
        if (!extensionSettings.containsKey(name) && !next.isEmpty())
            w.put("extension_settings_names", joinNames(extensionSettings.keySet(), name));
        w.commit(bytes);
        if (next.isEmpty()) extensionSettings.remove(name);
        else extensionSettings.put(name, next);
    }

    private void readExtensionTests() {
        String names = bytes.get("extension_test_names", "");
        if (names.isEmpty()) return;
        for (String name : names.split(",")) {
            if (name.isEmpty() || extensionTests.containsKey(name)) continue;
            ExtensionTest t = new ExtensionTest();
            t.name = name;
            t.files.putAll(Extensions.decodeHashes(bytes.get(extensionTestKey(name, "files"), "")));
            t.settingsDigest = bytes.get(extensionTestKey(name, "settings"), "");
            t.passed = "1".equals(bytes.get(extensionTestKey(name, "passed"), ""));
            t.summary = bytes.get(extensionTestKey(name, "summary"), "");
            t.time = parseLong(bytes.get(extensionTestKey(name, "time"), "0"));
            t.values.putAll(Extensions.decodeValues(bytes.get(extensionTestKey(name, "values"), ""), secrets));
            extensionTests.put(name, t);
        }
    }

    ExtensionTest extensionTest(String name) {
        return name == null ? null : extensionTests.get(name);
    }

    void saveExtensionTest(String name, Map<String,String> files, String settingsDigest,
            boolean passed, String summary, long time) {
        saveExtensionTestEncoded(name, files, settingsDigest, passed, summary, "", null, time);
    }

    void saveExtensionTest(String name, Map<String,String> files, String settingsDigest,
            boolean passed, String summary, Map<String,String> values, long time) throws Exception {
        LinkedHashMap<String,String> copied = new LinkedHashMap<>();
        if (values != null) for (Map.Entry<String,String> e : values.entrySet())
            if (e.getKey() != null && e.getValue() != null) copied.put(e.getKey(), e.getValue());
        String encoded = copied.isEmpty() ? "" : Extensions.encodeValues(copied, secrets);
        saveExtensionTestEncoded(name, files, settingsDigest, passed, summary, encoded, copied, time);
    }

    private void saveExtensionTestEncoded(String name, Map<String,String> files, String settingsDigest,
            boolean passed, String summary, String encodedValues, Map<String,String> values, long time) {
        if (name == null || name.isEmpty()) throw new IllegalArgumentException("Extension name is missing.");
        ExtensionTest t = new ExtensionTest();
        t.name = name;
        if (files != null) t.files.putAll(files);
        t.settingsDigest = settingsDigest == null ? "" : settingsDigest;
        t.passed = passed;
        t.summary = summary == null ? "" : summary;
        t.time = time;
        if (values != null) t.values.putAll(values);
        Write w = new Write();
        w.put(extensionTestKey(name, "files"), Extensions.encodeHashes(t.files));
        w.put(extensionTestKey(name, "settings"), t.settingsDigest);
        w.put(extensionTestKey(name, "passed"), passed ? "1" : "0");
        w.put(extensionTestKey(name, "summary"), t.summary);
        w.put(extensionTestKey(name, "time"), String.valueOf(t.time));
        if (encodedValues == null || encodedValues.isEmpty()) w.remove(extensionTestKey(name, "values"));
        else w.put(extensionTestKey(name, "values"), encodedValues);
        if (!extensionTests.containsKey(name))
            w.put("extension_test_names", joinNames(extensionTests.keySet(), name));
        w.commit(bytes);
        extensionTests.put(name, t);
    }

    private void removeExtensionTestIn(Write w, String name) {
        if (name == null || name.isEmpty() || !extensionTests.containsKey(name)) return;
        for (String field : new String[]{"files", "settings", "passed", "summary", "time", "values"})
            w.remove(extensionTestKey(name, field));
        ArrayList<String> remaining = new ArrayList<>(extensionTests.keySet());
        remaining.remove(name);
        w.put("extension_test_names", joinNames(remaining, null));
    }

    void clearExtensionTest(String name) {
        if (name == null || name.isEmpty() || !extensionTests.containsKey(name)) return;
        Write w = new Write();
        removeExtensionTestIn(w, name);
        w.commit(bytes);
        extensionTests.remove(name);
    }

    private void readProfileExtensions(Profile profile) {
        profile.extensions.clear();
        String ids = bytes.get(profileExtensionsKey(profile.id), "");
        if (!ids.isEmpty()) for (String id : ids.split(",")) {
            if (id.isEmpty()) continue;
            Extension e = findExtension(id);
            if (e != null && e.approved()) profile.extensions.add(id);
        }
        Set<String> all = allExtensionTools();
        Set<String> valid = extensionToolsFor(profile);
        profile.grants.keySet().removeIf(t -> all.contains(t) && !valid.contains(t));
        profile.rules.removeIf(r -> all.contains(r.tool) && !valid.contains(r.tool));
    }

    Extension findExtension(String id) {
        if (id == null) return null;
        for (Extension e : extensions) if (e.id.equals(id)) return e;
        return null;
    }

    List<Extension> extensionsFor(Profile profile) {
        ArrayList<Extension> out = new ArrayList<>();
        if (profile == null) return out;
        for (String id : profile.extensions) {
            Extension e = findExtension(id);
            if (e != null && e.approved()) out.add(e);
        }
        return out;
    }

    List<String> profilesUsingExtension(String extensionId) {
        ArrayList<String> out = new ArrayList<>();
        if (extensionId == null) return out;
        for (Profile p : profiles) if (p.extensions.contains(extensionId)) out.add(p.id);
        return out;
    }

    private Set<String> allExtensionTools() {
        HashSet<String> out = new HashSet<>();
        for (Extension e : extensions) out.addAll(e.tools);
        return out;
    }

    private Set<String> extensionToolsFor(Profile profile) {
        return extensionToolsForIds(profile == null ? Collections.<String>emptySet() : profile.extensions);
    }

    private Set<String> extensionToolsForIds(Collection<String> ids) {
        HashSet<String> out = new HashSet<>();
        if (ids != null) for (String id : ids) {
            Extension e = findExtension(id);
            if (e != null && e.approved()) out.addAll(e.tools);
        }
        return out;
    }

    private void putExtensionFields(Write w, Extension e) {
        w.put(extensionKey(e.id, "name"), e.name == null ? "" : e.name);
        w.put(extensionKey(e.id, "description"), e.description == null ? "" : e.description);
        w.put(extensionKey(e.id, "current"), e.currentVersion == null ? "" : e.currentVersion);
        w.put(extensionKey(e.id, "previous"), e.previousVersion == null ? "" : e.previousVersion);
        w.put(extensionKey(e.id, "digest"), e.digest == null ? "" : e.digest);
        w.put(extensionKey(e.id, "previous_digest"), e.previousDigest == null ? "" : e.previousDigest);
        w.put(extensionKey(e.id, "pending"), e.pendingVersion == null ? "" : e.pendingVersion);
        w.put(extensionKey(e.id, "pending_name"), e.pendingName == null ? "" : e.pendingName);
        w.put(extensionKey(e.id, "pending_desc"), e.pendingDescription == null ? "" : e.pendingDescription);
        w.put(extensionKey(e.id, "pending_reason"), e.pendingReason == null ? "" : e.pendingReason);
        w.put(extensionKey(e.id, "pending_time"), String.valueOf(e.pendingTime));
        w.put(extensionKey(e.id, "next_version"), String.valueOf(Math.max(1, e.nextVersion)));
        w.put(extensionKey(e.id, "rejected_name"), e.rejectedName == null ? "" : e.rejectedName);
        w.put(extensionKey(e.id, "rejected_reason"), e.rejectedReason == null ? "" : e.rejectedReason);
        w.put(extensionKey(e.id, "rejected_note"), e.rejectionNote == null ? "" : e.rejectionNote);
        w.put(extensionKey(e.id, "rejected_time"), String.valueOf(e.rejectedTime));
        w.put(extensionKey(e.id, "tools"), String.join(",", e.tools));
    }

    private void copyExtensionFields(Extension from, Extension to) {
        to.name = from.name; to.description = from.description;
        to.currentVersion = from.currentVersion; to.previousVersion = from.previousVersion;
        to.digest = from.digest; to.previousDigest = from.previousDigest;
        to.pendingVersion = from.pendingVersion; to.pendingName = from.pendingName;
        to.pendingDescription = from.pendingDescription; to.pendingReason = from.pendingReason;
        to.pendingTime = from.pendingTime; to.nextVersion = from.nextVersion;
        to.rejectedName = from.rejectedName; to.rejectedReason = from.rejectedReason;
        to.rejectionNote = from.rejectionNote; to.rejectedTime = from.rejectedTime;
        to.tools.clear(); to.tools.addAll(from.tools);
    }

    private static String joinExtensionIds(List<Extension> list, Extension extra) {
        StringBuilder b = new StringBuilder();
        for (Extension e : list) { if (b.length() > 0) b.append(','); b.append(e.id); }
        if (extra != null) { if (b.length() > 0) b.append(','); b.append(extra.id); }
        return b.toString();
    }

    Extension saveExtension(Extension desired, boolean add) {
        if (desired == null || desired.id == null || desired.id.isEmpty())
            throw new IllegalArgumentException("Extension not found.");
        Extension existing = findExtension(desired.id);
        if (add && existing != null) throw new IllegalArgumentException("Extension already exists.");
        if (!add && existing == null) throw new IllegalArgumentException("Extension not found.");
        Write w = new Write();
        putExtensionFields(w, desired);
        if (add) w.put("extension_ids", joinExtensionIds(extensions, desired));
        w.commit(bytes);
        if (add) {
            extensions.add(desired);
            return desired;
        }
        copyExtensionFields(desired, existing);
        return existing;
    }

    // Removes grants and rules for extension tools no current manifest offers anymore.
    void pruneExtensionTools(Collection<String> removedTools) {
        if (removedTools == null || removedTools.isEmpty()) return;
        HashSet<String> gone = new HashSet<>(removedTools);
        Write w = new Write();
        ArrayList<Runnable> apply = new ArrayList<>();
        for (Profile p : profiles) {
            LinkedHashMap<String,String> grants = new LinkedHashMap<>(p.grants);
            grants.keySet().removeIf(gone::contains);
            ArrayList<Rule> rules = new ArrayList<>(p.rules);
            rules.removeIf(r -> gone.contains(r.tool));
            boolean grantsChanged = !grants.equals(p.grants);
            boolean rulesChanged = rules.size() != p.rules.size();
            if (grantsChanged) w.put(grantsKey(p.id), encodeGrants(grants));
            if (rulesChanged) w.put(rulesKey(p.id), encodeRules(rules));
            if (grantsChanged || rulesChanged) apply.add(() -> {
                if (grantsChanged) { p.grants.clear(); p.grants.putAll(grants); }
                if (rulesChanged) { p.rules.clear(); p.rules.addAll(rules); }
            });
        }
        if (apply.isEmpty()) return;
        w.commit(bytes);
        for (Runnable r : apply) r.run();
    }

    // Removes an extension record and its picks, grants and rules from profiles in one commit.
    Extension removeExtension(String id) {
        Extension existing = findExtension(id);
        if (existing == null) throw new IllegalArgumentException("Extension not found.");
        ArrayList<Extension> remaining = new ArrayList<>();
        for (Extension e : extensions) if (!e.id.equals(id)) remaining.add(e);
        HashSet<String> ownTools = new HashSet<>(existing.tools);
        Write w = new Write();
        for (String field : new String[]{"name", "description", "current", "previous", "digest", "previous_digest", "pending", "pending_name",
                "pending_desc", "pending_reason", "pending_time", "next_version", "rejected_name",
                "rejected_reason", "rejected_note", "rejected_time", "tools"})
            w.remove(extensionKey(id, field));
        w.put("extension_ids", joinExtensionIds(remaining, null));
        ArrayList<Runnable> apply = new ArrayList<>();
        for (Profile p : profiles) {
            boolean picked = p.extensions.contains(id);
            LinkedHashSet<String> nextPicks = new LinkedHashSet<>(p.extensions);
            nextPicks.remove(id);
            LinkedHashMap<String,String> grants = new LinkedHashMap<>(p.grants);
            grants.keySet().removeIf(ownTools::contains);
            ArrayList<Rule> rules = new ArrayList<>(p.rules);
            rules.removeIf(r -> ownTools.contains(r.tool));
            boolean grantsChanged = !grants.equals(p.grants);
            boolean rulesChanged = rules.size() != p.rules.size();
            if (picked) w.put(profileExtensionsKey(p.id), String.join(",", nextPicks));
            if (grantsChanged) w.put(grantsKey(p.id), encodeGrants(grants));
            if (rulesChanged) w.put(rulesKey(p.id), encodeRules(rules));
            if (picked || grantsChanged || rulesChanged) apply.add(() -> {
                if (picked) { p.extensions.clear(); p.extensions.addAll(nextPicks); }
                if (grantsChanged) { p.grants.clear(); p.grants.putAll(grants); }
                if (rulesChanged) { p.rules.clear(); p.rules.addAll(rules); }
            });
        }
        for (String profileId : profileFolders.keySet()) {
            if (findProfile(profileId) != null) continue;
            LinkedHashSet<String> next = new LinkedHashSet<>(Arrays.asList(bytes.get(profileExtensionsKey(profileId), "").split(",")));
            if (next.remove(id)) w.put(profileExtensionsKey(profileId), String.join(",", next));
        }
        String testName = existing.name == null ? "" : existing.name;
        removeExtensionTestIn(w, testName);
        w.commit(bytes);
        for (Runnable r : apply) r.run();
        extensionTests.remove(testName);
        extensions.remove(existing);
        return existing;
    }

    // Saves an approved extension record and its merged shared settings in one commit.
    Extension saveApprovedExtension(Extension desired, String settingsName, Map<String,String> values,
            boolean clearTest) throws Exception {
        Extension existing = findExtension(desired.id);
        if (existing == null) throw new IllegalArgumentException("Extension not found.");
        LinkedHashMap<String,String> next = new LinkedHashMap<>();
        if (values != null) for (Map.Entry<String,String> e : values.entrySet())
            if (e.getKey() != null && e.getValue() != null) next.put(e.getKey(), e.getValue());
        String encoded = next.isEmpty() ? "" : Extensions.encodeValues(next, secrets);
        Write w = new Write();
        putExtensionFields(w, desired);
        if (settingsName != null && !settingsName.isEmpty()) {
            if (encoded.isEmpty()) w.remove(extensionSettingsKey(settingsName));
            else w.put(extensionSettingsKey(settingsName), encoded);
            if (!extensionSettings.containsKey(settingsName) && !next.isEmpty())
                w.put("extension_settings_names", joinNames(extensionSettings.keySet(), settingsName));
        }
        if (clearTest) removeExtensionTestIn(w, settingsName);
        w.commit(bytes);
        copyExtensionFields(desired, existing);
        if (settingsName != null && !settingsName.isEmpty()) {
            if (next.isEmpty()) extensionSettings.remove(settingsName);
            else extensionSettings.put(settingsName, next);
        }
        if (clearTest) extensionTests.remove(settingsName);
        return existing;
    }

    Extension restoreExtension(Extension extension) {
        if (extension == null || extension.id == null || extension.id.isEmpty() || findExtension(extension.id) != null)
            throw new IllegalArgumentException("Extension already exists.");
        Write w = new Write();
        putExtensionFields(w, extension);
        w.put("extension_ids", joinExtensionIds(extensions, extension));
        w.commit(bytes);
        extensions.add(extension);
        return extension;
    }

    void setProfileExtensions(String profileId, Collection<String> ids) {
        Profile profile = findProfile(profileId);
        if (profile == null) throw new IllegalArgumentException("Profile not found.");
        LinkedHashSet<String> next = new LinkedHashSet<>();
        if (ids != null) for (String id : ids) {
            Extension e = findExtension(id);
            if (e != null && e.approved()) next.add(id);
        }
        if (next.equals(profile.extensions)) return;
        Set<String> allExt = allExtensionTools();
        Set<String> valid = extensionToolsForIds(next);
        LinkedHashMap<String,String> grants = new LinkedHashMap<>(profile.grants);
        grants.keySet().removeIf(t -> allExt.contains(t) && !valid.contains(t));
        ArrayList<Rule> rules = new ArrayList<>(profile.rules);
        rules.removeIf(r -> allExt.contains(r.tool) && !valid.contains(r.tool));
        Write w = new Write();
        w.put(profileExtensionsKey(profileId), String.join(",", next));
        boolean grantsChanged = !grants.equals(profile.grants);
        boolean rulesChanged = rules.size() != profile.rules.size();
        if (grantsChanged) w.put(grantsKey(profileId), encodeGrants(grants));
        if (rulesChanged) w.put(rulesKey(profileId), encodeRules(rules));
        w.commit(bytes);
        profile.extensions.clear(); profile.extensions.addAll(next);
        if (grantsChanged) { profile.grants.clear(); profile.grants.putAll(grants); }
        if (rulesChanged) { profile.rules.clear(); profile.rules.addAll(rules); }
    }

    // Clears rejection notes for an extension name once a new submission has delivered them.
    void clearExtensionRejections(String name, String exceptId) {
        if (name == null || name.isEmpty()) return;
        ArrayList<Extension> originals = new ArrayList<>(), cleared = new ArrayList<>();
        for (Extension e : extensions) {
            if (exceptId != null && e.id.equals(exceptId)) continue;
            if (e.rejectedTime <= 0 || !name.equals(e.rejectedName)) continue;
            Extension next = e.copy();
            next.rejectedName = ""; next.rejectedReason = ""; next.rejectionNote = ""; next.rejectedTime = 0;
            originals.add(e); cleared.add(next);
        }
        if (cleared.isEmpty()) return;
        Write w = new Write();
        for (Extension e : cleared) putExtensionFields(w, e);
        w.commit(bytes);
        for (int i = 0; i < originals.size(); i++) copyExtensionFields(cleared.get(i), originals.get(i));
    }

    // ---- Builder proposals: pending review ----

    private static String proposalKey(String id, String name) { return "proposal." + id + "." + name; }

    private void readProposals() {
        String ids = bytes.get("proposal_ids", "");
        if (ids.isEmpty()) return;
        for (String id : ids.split(",")) {
            if (id.isEmpty() || findProposal(id) != null) continue;
            String data = bytes.get(proposalKey(id, "data"), "");
            if (data.isEmpty()) continue;
            try { proposals.add(Proposals.decode(this, id, data)); }
            catch (RuntimeException ignored) {}
        }
    }

    Proposals.Proposal findProposal(String id) {
        if (id == null) return null;
        for (Proposals.Proposal p : proposals) if (p.id.equals(id)) return p;
        return null;
    }

    private static String joinProposalIds(List<Proposals.Proposal> list) {
        StringBuilder b = new StringBuilder();
        for (Proposals.Proposal p : list) {
            if (b.length() > 0) b.append(',');
            b.append(p.id);
        }
        return b.toString();
    }

    void addProposal(Proposals.Proposal p) {
        if (p == null || p.id == null || p.id.isEmpty())
            throw new IllegalArgumentException("Invalid proposal.");
        if (findProposal(p.id) != null) throw new IllegalArgumentException("Proposal already exists.");
        Write w = new Write();
        w.put(proposalKey(p.id, "data"), Proposals.encode(p));
        ArrayList<Proposals.Proposal> all = new ArrayList<>(proposals);
        all.add(p);
        w.put("proposal_ids", joinProposalIds(all));
        w.commit(bytes);
        proposals.add(p);
    }

    void removeProposal(String id) {
        Proposals.Proposal p = findProposal(id);
        if (p == null) throw new IllegalArgumentException("Proposal not found.");
        Write w = new Write();
        w.remove(proposalKey(id, "data"));
        ArrayList<Proposals.Proposal> remaining = new ArrayList<>();
        for (Proposals.Proposal other : proposals) if (!other.id.equals(id)) remaining.add(other);
        w.put("proposal_ids", joinProposalIds(remaining));
        w.commit(bytes);
        proposals.remove(p);
    }

    // ---- MCP servers: one shared list, picked per profile ----

    private static String mcpField(String id, String name) { return "mcp." + id + "." + name; }
    private static String profileMcpKey(String profileId) { return "profile." + profileId + ".mcp"; }

    private void readMcp() {
        String ids = bytes.get("mcp_ids", "");
        if (!ids.isEmpty()) for (String id : ids.split(",")) {
            if (id.isEmpty()) continue;
            McpServers.Server server = new McpServers.Server(id, bytes.get(mcpField(id, "name"), "server"), bytes.get(mcpField(id, "url"), ""));
            try { server.urlRevision = Integer.parseInt(bytes.get(mcpField(id, "revision"), "0")); }
            catch (NumberFormatException ignored) {}
            for (String part : bytes.get(mcpField(id, "headers"), "").split(",")) {
                String[] f = part.split(":", -1);
                if (f.length != 3) continue;
                try {
                    String name = unb64(f[0]);
                    try { server.headers.put(name, secrets.decrypt(unb64(f[1]), unb64(f[2]))); }
                    catch (Exception e) { server.headers.put(name, ""); server.keyError = true; }
                } catch (IllegalArgumentException ignored) {}
            }
            for (String part : bytes.get(mcpField(id, "tools"), "").split(",")) {
                int colon = part.indexOf(':');
                if (colon <= 0) continue;
                try { server.tools.add(new McpServers.Tool(unb64(part.substring(0, colon)), unb64(part.substring(colon + 1)))); }
                catch (IllegalArgumentException ignored) {}
            }
            mcpServers.add(server);
        }
        for (Profile profile : profiles) readProfileServers(profile);
    }

    // Reads a profile's picks and drops MCP grants that no picked server's tool stands behind,
    // so a server added later under an old name never inherits them.
    private void readProfileServers(Profile profile) {
        LinkedHashSet<String> picked = new LinkedHashSet<>();
        for (String id : bytes.get(profileMcpKey(profile.id), "").split(",")) if (findServer(id) != null) picked.add(id);
        profileServers.put(profile.id, picked);
        Set<String> valid = mcpToolNames(profile);
        profile.grants.keySet().removeIf(t -> t.startsWith(McpServers.PREFIX) && !valid.contains(t));
        profile.rules.removeIf(r -> r.tool.startsWith(McpServers.PREFIX) && !valid.contains(r.tool));
        askIfMoved(profile);
    }

    private static String profileRevisionsKey(String profileId) { return "profile." + profileId + ".mcp_revisions"; }
    private String revisions(Collection<String> picked, McpServers.Server moved) {
        ArrayList<String> out = new ArrayList<>();
        for (String id : picked) {
            McpServers.Server s = moved != null && moved.id.equals(id) ? moved : findServer(id);
            if (s != null) out.add(id + ":" + s.urlRevision);
        }
        return String.join(",", out);
    }
    // A deleted profile misses URL changes made meanwhile. Catch up when it is read back.
    private void askIfMoved(Profile profile) {
        HashSet<String> seen = new HashSet<>(Arrays.asList(bytes.get(profileRevisionsKey(profile.id), "").split(",")));
        HashSet<String> moved = new HashSet<>();
        for (McpServers.Server s : serversFor(profile))
            if (s.urlRevision > 0 && !seen.contains(s.id + ":" + s.urlRevision)) moved.addAll(McpServers.engineNames(s).values());
        if (moved.isEmpty()) return;
        for (Map.Entry<String,String> g : profile.grants.entrySet()) if (moved.contains(g.getKey())) g.setValue(GRANT_ASK);
        profile.rules.removeIf(r -> moved.contains(r.tool));
        Write w = new Write();
        putGrants(w, profile);
        putRules(w, profile);
        w.put(profileRevisionsKey(profile.id), revisions(profileServers.get(profile.id), null));
        w.commit(bytes);
    }

    McpServers.Server findServer(String id) {
        for (McpServers.Server s : mcpServers) if (s.id.equals(id)) return s;
        return null;
    }
    List<McpServers.Server> serversFor(Profile profile) {
        ArrayList<McpServers.Server> out = new ArrayList<>();
        Set<String> picked = profile == null ? null : profileServers.get(profile.id);
        if (picked != null) for (McpServers.Server s : mcpServers) if (picked.contains(s.id)) out.add(s);
        return out;
    }
    // Profiles that picked a server, so their sessions can be restarted when it changes.
    List<String> profilesUsing(String serverId) {
        ArrayList<String> out = new ArrayList<>();
        for (Profile p : profiles) {
            Set<String> picked = profileServers.get(p.id);
            if (picked != null && picked.contains(serverId)) out.add(p.id);
        }
        return out;
    }
    private Set<String> mcpToolNames(Profile profile) {
        HashSet<String> names = new HashSet<>();
        for (McpServers.Server s : serversFor(profile)) names.addAll(McpServers.engineNames(s).values());
        return names;
    }

    void checkFreeName(String name, String exceptId) {
        for (McpServers.Server s : mcpServers)
            if (!s.id.equals(exceptId) && McpServers.normalName(s.name).equalsIgnoreCase(McpServers.normalName(name)))
                throw new IllegalArgumentException("There is already a server called " + s.name + ".");
    }
    private McpServers.Server stagedServer(String id, String name, String url, Map<String,String> headers) {
        McpServers.Server server = new McpServers.Server(id, McpServers.checkName(name), McpServers.checkUrl(url));
        checkFreeName(server.name, id);
        McpServers.checkHeaders(headers);
        for (Map.Entry<String,String> h : headers.entrySet()) server.headers.put(h.getKey(), h.getValue());
        return server;
    }
    private void putServer(Write w, McpServers.Server server) throws Exception {
        StringBuilder b = new StringBuilder();
        for (Map.Entry<String,String> h : server.headers.entrySet()) {
            String[] pair = secrets.encrypt(h.getValue());
            if (b.length() > 0) b.append(',');
            b.append(b64(h.getKey())).append(':').append(b64(pair[0])).append(':').append(b64(pair[1]));
        }
        w.put(mcpField(server.id, "name"), server.name);
        w.put(mcpField(server.id, "url"), server.url);
        w.put(mcpField(server.id, "headers"), b.toString());
        w.put(mcpField(server.id, "revision"), String.valueOf(server.urlRevision));
    }
    private String serverIds(McpServers.Server without, McpServers.Server extra) {
        ArrayList<String> ids = new ArrayList<>();
        for (McpServers.Server s : mcpServers) if (s != without) ids.add(s.id);
        if (extra != null) ids.add(extra.id);
        return String.join(",", ids);
    }

    McpServers.Server addServer(String name, String url, Map<String,String> headers) throws Exception {
        McpServers.Server server = stagedServer(UUID.randomUUID().toString(), name, url, headers);
        Write w = new Write();
        putServer(w, server);
        w.put("mcp_ids", serverIds(null, server));
        w.commit(bytes);
        mcpServers.add(server);
        return server;
    }

    void updateServer(String id, String name, String url, Map<String,String> headers) throws Exception {
        McpServers.Server server = findServer(id);
        if (server == null) throw new IllegalArgumentException("Server not found.");
        McpServers.Server staged = stagedServer(id, name, url, headers);
        staged.tools.addAll(server.tools);
        boolean moved = !staged.url.equals(server.url);
        staged.urlRevision = server.urlRevision + (moved ? 1 : 0);
        Write w = new Write();
        putServer(w, staged);
        // A new name renames the engine's tools; grants and rules move with them. A new URL may be
        // another server, so every grant goes back to Ask and the rules go.
        List<Runnable> apply = remapTools(w, id, McpServers.engineNames(server), McpServers.engineNames(staged), moved);
        if (moved) for (String profileId : profilesUsing(id))
            w.put(profileRevisionsKey(profileId), revisions(profileServers.get(profileId), staged));
        w.commit(bytes);
        for (Runnable r : apply) r.run();
        server.name = staged.name;
        server.url = staged.url;
        server.headers.clear();
        server.headers.putAll(staged.headers);
        server.urlRevision = staged.urlRevision;
        server.keyError = false;
    }

    // Replaces a server's tool list after a fetch. New tools stay off; grants of dropped tools go.
    // Returns the profiles where a granted tool was dropped or got another engine name.
    List<String> setServerTools(String id, List<McpServers.Tool> tools) {
        McpServers.Server server = findServer(id);
        if (server == null) return new ArrayList<>();
        McpServers.Server staged = new McpServers.Server(id, server.name, server.url);
        staged.tools.addAll(tools);
        StringBuilder b = new StringBuilder();
        for (McpServers.Tool t : tools) {
            if (b.length() > 0) b.append(',');
            b.append(b64(t.name)).append(':').append(b64(t.description));
        }
        LinkedHashMap<String,String> before = McpServers.engineNames(server), after = McpServers.engineNames(staged);
        ArrayList<String> lost = new ArrayList<>();
        for (String profileId : profilesUsing(id)) {
            Profile p = findProfile(profileId);
            for (Map.Entry<String,String> e : before.entrySet())
                if (p.grants.containsKey(e.getValue()) && !e.getValue().equals(after.get(e.getKey()))) { lost.add(profileId); break; }
        }
        Write w = new Write();
        w.put(mcpField(id, "tools"), b.toString());
        List<Runnable> apply = remapTools(w, id, before, after, false);
        w.commit(bytes);
        for (Runnable r : apply) r.run();
        server.tools.clear();
        server.tools.addAll(tools);
        return lost;
    }

    // Deleting a server removes it and its grants from every profile. Its imported skills stay.
    void removeServer(String id) {
        McpServers.Server server = findServer(id);
        if (server == null) return;
        Write w = new Write();
        List<String> users = profilesUsing(id);
        List<Runnable> apply = remapTools(w, id, McpServers.engineNames(server), new HashMap<String,String>(), false);
        for (String profileId : users) {
            LinkedHashSet<String> picked = new LinkedHashSet<>(profileServers.get(profileId));
            picked.remove(id);
            w.put(profileMcpKey(profileId), String.join(",", picked));
            apply.add(() -> profileServers.put(profileId, picked));
        }
        for (String field : new String[]{"name", "url", "headers", "tools", "revision"}) w.remove(mcpField(id, field));
        w.put("mcp_ids", serverIds(server, null));
        if (id.equals(homeAssistantServerId)) w.remove("routing_ha_server");
        for (Skill s : skillsFrom(id)) {
            w.put(skillKey(s.id, "server_name"), server.name);
            apply.add(() -> s.serverName = server.name);
        }
        w.commit(bytes);
        for (Runnable r : apply) r.run();
        mcpServers.remove(server);
        if (id.equals(homeAssistantServerId)) homeAssistantServerId = "";
    }

    // Stages the move of grants and rules from a server's old engine tool names to its new ones;
    // a tool with no new name loses them. Run the returned actions after the commit.
    private List<Runnable> remapTools(Write w, String serverId, Map<String,String> before, Map<String,String> after, boolean askAgain) {
        HashMap<String,String> move = new HashMap<>();
        for (Map.Entry<String,String> e : before.entrySet()) move.put(e.getValue(), after.get(e.getKey()));
        ArrayList<Runnable> apply = new ArrayList<>();
        for (String profileId : profilesUsing(serverId)) {
            Profile p = findProfile(profileId);
            LinkedHashMap<String,String> grants = new LinkedHashMap<>();
            for (Map.Entry<String,String> g : p.grants.entrySet()) {
                String to = move.containsKey(g.getKey()) ? move.get(g.getKey()) : g.getKey();
                if (to != null) grants.put(to, askAgain && move.containsKey(g.getKey()) ? GRANT_ASK : g.getValue());
            }
            ArrayList<Rule> rules = new ArrayList<>();
            for (Rule r : p.rules) {
                if (!move.containsKey(r.tool)) rules.add(r);
                else if (!askAgain && move.get(r.tool) != null) rules.add(r.tool.equals(move.get(r.tool)) ? r : new Rule(move.get(r.tool), r.args));
            }
            w.put(grantsKey(p.id), encodeGrants(grants));
            w.put(rulesKey(p.id), encodeRules(rules));
            apply.add(() -> {
                p.grants.clear(); p.grants.putAll(grants);
                p.rules.clear(); p.rules.addAll(rules);
            });
        }
        return apply;
    }

    void setProfileServers(String profileId, Collection<String> ids) {
        Profile profile = findProfile(profileId);
        if (profile == null) throw new IllegalArgumentException("Profile not found.");
        LinkedHashSet<String> picked = new LinkedHashSet<>();
        for (String id : ids) if (findServer(id) != null) picked.add(id);
        LinkedHashSet<String> old = profileServers.get(profileId);
        if (old == null ? picked.isEmpty() : old.equals(picked)) return;
        HashSet<String> valid = new HashSet<>();
        for (String id : picked) valid.addAll(McpServers.engineNames(findServer(id)).values());
        LinkedHashMap<String,String> grants = new LinkedHashMap<>(profile.grants);
        grants.keySet().removeIf(t -> t.startsWith(McpServers.PREFIX) && !valid.contains(t));
        ArrayList<Rule> rules = new ArrayList<>(profile.rules);
        rules.removeIf(r -> r.tool.startsWith(McpServers.PREFIX) && !valid.contains(r.tool));
        Write w = new Write();
        w.put(profileMcpKey(profileId), String.join(",", picked));
        w.put(profileRevisionsKey(profileId), revisions(picked, null));
        w.put(grantsKey(profileId), encodeGrants(grants));
        w.put(rulesKey(profileId), encodeRules(rules));
        w.commit(bytes);
        profileServers.put(profileId, picked);
        profile.grants.clear(); profile.grants.putAll(grants);
        profile.rules.clear(); profile.rules.addAll(rules);
    }

    static String normalizeThinking(String thinking) {
        if (thinking != null) for (String level : THINKING) if (level.equals(thinking)) return level;
        return DEFAULT_THINKING;
    }
    static String normalizeBase(String value) {
        String b = value == null ? "" : value.trim().replaceAll("/+$", "");
        URI u;
        try {
            u = new URI(b);
        } catch (Exception e) {
            throw new IllegalArgumentException("Enter an HTTPS base URL without query parameters.");
        }
        if (!"https".equalsIgnoreCase(u.getScheme()) || u.getHost() == null || u.getUserInfo() != null
            || u.getQuery() != null || u.getFragment() != null)
            throw new IllegalArgumentException("Enter an HTTPS base URL without query parameters.");
        return b;
    }

    // True when the edited endpoint would send a request to a different URL than the saved one.
    static boolean providerEndpointChanged(Provider existing, boolean custom, String base, Map<String,String> fields) {
        if (existing == null) return false;
        if (custom) return !existing.base.equals(base);
        if ("azure".equals(existing.engineId())) {
            String oldEndpoint = existing.fields.get("endpoint");
            String newEndpoint = fields == null ? null : fields.get("endpoint");
            if (oldEndpoint == null) oldEndpoint = "";
            if (newEndpoint == null) newEndpoint = "";
            return !oldEndpoint.equals(newEndpoint);
        }
        return false;
    }

    // Reuses a saved key only for the same endpoint; a changed URL must not receive the old key.
    static String loginReplacesKeyNote() {
        return "Signing in replaces the saved API key only after sign-in succeeds.";
    }
    static String keyReplacesLoginNote() {
        return "Saving an API key replaces the saved sign-in only after the key is saved.";
    }
    static String keyForEdit(Provider existing, boolean custom, String typed, String base,
            Map<String,String> fields, boolean removeKey) {
        String k = typed == null ? "" : typed.trim();
        if (existing == null) return k;
        if (removeKey) return "";
        if (!k.isEmpty()) return k;
        if (existing.keyError)
            throw new IllegalArgumentException("The stored key is unavailable. Enter it again or remove the saved key.");
        if (providerEndpointChanged(existing, custom, base, fields)) {
            if (!custom) throw new IllegalArgumentException("Enter the API key again when the endpoint changes.");
            return "";
        }
        return existing.key;
    }

    // True when saving this edit removes the stored key, so the UI can ask first.
    static boolean dropsSavedKey(Provider existing, boolean custom, String base, Map<String,String> fields,
            String nextKey, boolean removeKey) {
        if (existing == null) return false;
        if (!existing.keyError && (existing.key == null || existing.key.isEmpty())) return false;
        String k = nextKey == null ? "" : nextKey.trim();
        if (!k.isEmpty()) return false;
        return removeKey || (custom && providerEndpointChanged(existing, true, base, fields));
    }
    static String checkModel(String value) {
        String m = value == null ? "" : value.trim();
        if (m.isEmpty() || m.length() > 180)
            throw new IllegalArgumentException("Enter a valid model ID.");
        for (int i = 0; i < m.length(); i++) {
            char c = m.charAt(i);
            if (Character.isWhitespace(c) || c < 0x20 || c == 0x7f)
                throw new IllegalArgumentException("A model ID cannot contain spaces or control characters.");
        }
        return m;
    }
    static String checkName(String value) {
        String n = value == null ? "" : value.trim();
        if (n.isEmpty()) throw new IllegalArgumentException("Enter a profile name.");
        if (n.length() > 80 || n.indexOf('\n') >= 0 || n.indexOf('\r') >= 0)
            throw new IllegalArgumentException("Enter a shorter profile name without a newline.");
        return n;
    }
}
