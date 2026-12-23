package nl.fiechtor.agent;

import java.net.URI;
import java.util.*;

// Pure-Java record store for providers and profiles. Android supplies Bytes and Secrets;
// desktop tests supply in-memory versions.
final class Store {
    interface Bytes {
        String get(String key, String def);
        void put(String key, String value);
        void remove(String key);
    }
    interface Secrets {
        void save(Bytes bytes, String slot, String value) throws Exception;
        String load(Bytes bytes, String slot) throws Exception;
    }
    static final String SCHEMA = "2";
    static final String DEFAULT_PROFILE_NAME = "Default";
    static final String DEFAULT_PROMPT = "You are Agent Lab, a concise helpful assistant.";
    static final String DEFAULT_THINKING = "medium";
    static final String[] PRESETS = {"OpenRouter", "OpenCode Go", "Custom"};
    static final String[] PRESET_BASE = {"https://openrouter.ai/api/v1", "https://opencode.ai/inference/go/openai/v1", ""};
    static final String[] PRESET_MODEL = {"openai/gpt-4.1-mini", "kimi-k3", "openai/gpt-4.1-mini"};
    static final String[] THINKING = {"off", "minimal", "low", "medium", "high", "xhigh", "max"};

    static final class Provider {
        final String id;
        String preset, base, key;
        boolean keyError;
        Provider(String id, String preset, String base, String key) {
            this.id = id; this.preset = preset; this.base = base; this.key = key == null ? "" : key;
        }
    }
    static final class Profile {
        final String id;
        String name, systemPrompt, providerId, model, thinking;
        Profile(String id, String name, String systemPrompt, String providerId, String model, String thinking) {
            this.id = id; this.name = name; this.systemPrompt = systemPrompt; this.providerId = providerId;
            this.model = model; this.thinking = thinking;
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

    final Bytes bytes;
    final Secrets secrets;
    final ArrayList<Provider> providers = new ArrayList<>();
    final ArrayList<Profile> profiles = new ArrayList<>();
    String activeProfileId = "";

    Store(Bytes bytes, Secrets secrets) {
        this.bytes = bytes;
        this.secrets = secrets;
    }

    static Store load(Bytes bytes, Secrets secrets, Legacy legacy) {
        Store store = new Store(bytes, secrets);
        store.read();
        if (!SCHEMA.equals(bytes.get("schema", ""))) {
            if (legacy != null && legacy.configured) store.migrate(legacy);
            bytes.put("schema", SCHEMA);
        }
        store.fixActive();
        return store;
    }

    private void read() {
        String pids = bytes.get("provider_ids", "");
        if (!pids.isEmpty()) for (String id : pids.split(",")) {
            if (id.isEmpty()) continue;
            Provider p = new Provider(id, bytes.get("provider." + id + ".preset", "Custom"),
                bytes.get("provider." + id + ".base", ""), "");
            try {
                p.key = secrets.load(bytes, "provider." + id + ".key");
            } catch (Exception e) {
                p.key = "";
                p.keyError = true;
            }
            providers.add(p);
        }
        String fids = bytes.get("profile_ids", "");
        if (!fids.isEmpty()) for (String id : fids.split(",")) {
            if (id.isEmpty()) continue;
            String prompt = bytes.get("profile." + id + ".prompt", DEFAULT_PROMPT);
            profiles.add(new Profile(id, bytes.get("profile." + id + ".name", "Profile"), prompt,
                bytes.get("profile." + id + ".provider", ""), bytes.get("profile." + id + ".model", ""),
                normalizeThinking(bytes.get("profile." + id + ".thinking", DEFAULT_THINKING))));
        }
        activeProfileId = bytes.get("active_profile", "");
    }

    private void migrate(Legacy legacy) {
        int presetIndex = presetIndex(legacy.preset);
        String preset = presetIndex < 0 ? "Custom" : PRESETS[presetIndex];
        String base = legacy.base == null || legacy.base.isEmpty() ? PRESET_BASE[presetIndex < 0 ? PRESETS.length - 1 : presetIndex] : legacy.base;
        String model = legacy.model == null || legacy.model.trim().isEmpty() ? presetModel(preset) : legacy.model.trim();
        Provider provider = findProvider("legacy-p");
        if (provider == null) {
            provider = new Provider("legacy-p", preset, base, legacy.key);
            providers.add(provider);
        } else {
            provider.preset = preset; provider.base = base; provider.key = legacy.key;
        }
        provider.keyError = legacy.keyUnavailable;
        try {
            writeProvider(provider);
        } catch (Exception e) {
            provider.key = "";
            provider.keyError = true;
            try { writeProvider(provider); } catch (Exception ignored) {}
        }
        Profile profile = findProfile("legacy-f");
        if (profile == null) {
            profile = new Profile("legacy-f", DEFAULT_PROFILE_NAME, DEFAULT_PROMPT, provider.id, model, DEFAULT_THINKING);
            profiles.add(profile);
        } else {
            profile.name = DEFAULT_PROFILE_NAME; profile.systemPrompt = DEFAULT_PROMPT;
            profile.providerId = provider.id; profile.model = model; profile.thinking = DEFAULT_THINKING;
        }
        writeProfile(profile);
        writeLists();
        activeProfileId = profile.id;
        bytes.put("active_profile", activeProfileId);
    }

    private void fixActive() {
        if (activeProfileId.isEmpty() || findProfile(activeProfileId) == null) {
            activeProfileId = profiles.isEmpty() ? "" : profiles.get(0).id;
            if (!activeProfileId.isEmpty()) bytes.put("active_profile", activeProfileId);
        }
    }

    private void writeProvider(Provider p) throws Exception {
        bytes.put("provider." + p.id + ".preset", p.preset);
        bytes.put("provider." + p.id + ".base", p.base);
        secrets.save(bytes, "provider." + p.id + ".key", p.key == null ? "" : p.key);
    }
    private void writeProfile(Profile p) {
        bytes.put("profile." + p.id + ".name", p.name);
        bytes.put("profile." + p.id + ".prompt", p.systemPrompt == null ? "" : p.systemPrompt);
        bytes.put("profile." + p.id + ".provider", p.providerId);
        bytes.put("profile." + p.id + ".model", p.model);
        bytes.put("profile." + p.id + ".thinking", normalizeThinking(p.thinking));
    }
    private void writeLists() {
        bytes.put("provider_ids", joinIds(providers));
        bytes.put("profile_ids", joinIdsProfiles(profiles));
    }
    private static String joinIds(List<Provider> list) {
        StringBuilder b = new StringBuilder();
        for (Provider p : list) { if (b.length() > 0) b.append(','); b.append(p.id); }
        return b.toString();
    }
    private static String joinIdsProfiles(List<Profile> list) {
        StringBuilder b = new StringBuilder();
        for (Profile p : list) { if (b.length() > 0) b.append(','); b.append(p.id); }
        return b.toString();
    }

    Provider findProvider(String id) {
        for (Provider p : providers) if (p.id.equals(id)) return p;
        return null;
    }
    Profile findProfile(String id) {
        for (Profile p : profiles) if (p.id.equals(id)) return p;
        return null;
    }
    Profile activeProfile() { return findProfile(activeProfileId); }
    Provider providerFor(Profile profile) { return profile == null ? null : findProvider(profile.providerId); }

    Provider addProvider(String preset, String base, String key) throws Exception {
        String p = normalizePreset(preset);
        String b = normalizeBase(base);
        Provider provider = new Provider(UUID.randomUUID().toString(), p, b, key == null ? "" : key.trim());
        writeProvider(provider);
        providers.add(provider);
        writeLists();
        return provider;
    }
    void updateProvider(String id, String preset, String base, String key) throws Exception {
        Provider provider = findProvider(id);
        if (provider == null) throw new IllegalArgumentException("Provider not found.");
        provider.preset = normalizePreset(preset);
        provider.base = normalizeBase(base);
        provider.key = key == null ? "" : key.trim();
        provider.keyError = false;
        writeProvider(provider);
    }
    Profile addProfile(String name, String systemPrompt, String providerId, String model, String thinking) throws Exception {
        String n = checkName(name);
        String m = checkModel(model);
        if (findProvider(providerId) == null) throw new IllegalArgumentException("Choose a provider.");
        Profile profile = new Profile(UUID.randomUUID().toString(), n,
            systemPrompt == null ? "" : systemPrompt.trim(), providerId, m, normalizeThinking(thinking));
        profiles.add(profile);
        writeProfile(profile);
        writeLists();
        if (activeProfileId.isEmpty()) setActiveProfile(profile.id);
        return profile;
    }
    void updateProfile(String id, String name, String systemPrompt, String providerId, String model, String thinking) throws Exception {
        Profile profile = findProfile(id);
        if (profile == null) throw new IllegalArgumentException("Profile not found.");
        String n = checkName(name);
        String m = checkModel(model);
        if (findProvider(providerId) == null) throw new IllegalArgumentException("Choose a provider.");
        profile.name = n;
        profile.systemPrompt = systemPrompt == null ? "" : systemPrompt.trim();
        profile.providerId = providerId;
        profile.model = m;
        profile.thinking = normalizeThinking(thinking);
        writeProfile(profile);
    }
    void setActiveProfile(String id) {
        if (findProfile(id) == null) throw new IllegalArgumentException("Profile not found.");
        activeProfileId = id;
        bytes.put("active_profile", id);
    }

    static String normalizePreset(String preset) {
        int i = presetIndex(preset);
        return i < 0 ? "Custom" : PRESETS[i];
    }
    static int presetIndex(String preset) {
        if (preset == null) return -1;
        for (int i = 0; i < PRESETS.length; i++) if (PRESETS[i].equals(preset)) return i;
        return -1;
    }
    static String presetBase(String preset) {
        int i = presetIndex(preset);
        return i < 0 ? "" : PRESET_BASE[i];
    }
    static String presetModel(String preset) {
        int i = presetIndex(preset);
        return PRESET_MODEL[i < 0 ? PRESET_MODEL.length - 1 : i];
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
    static String checkModel(String value) {
        String m = value == null ? "" : value.trim();
        if (m.isEmpty() || m.length() > 180 || m.indexOf('\n') >= 0 || m.indexOf('\r') >= 0)
            throw new IllegalArgumentException("Enter a valid model ID.");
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
