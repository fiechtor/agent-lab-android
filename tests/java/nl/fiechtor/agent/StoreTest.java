package nl.fiechtor.agent;

import java.nio.charset.StandardCharsets;
import java.util.*;

public class StoreTest {
    static int checks = 0;
    static void check(boolean ok, String message) {
        checks++;
        if (!ok) throw new AssertionError(message);
    }
    static void equal(Object expected, Object actual, String message) {
        check(expected == null ? actual == null : expected.equals(actual), message + " (expected " + expected + ", got " + actual + ")");
    }

    static final class MapBytes implements Store.Bytes {
        final LinkedHashMap<String, String> map = new LinkedHashMap<>();
        public String get(String key, String def) { return map.containsKey(key) ? map.get(key) : def; }
        public void put(String key, String value) { map.put(key, value); }
        public void remove(String key) { map.remove(key); }
    }
    static final class FakeSecrets implements Store.Secrets {
        public void save(Store.Bytes bytes, String slot, String value) {
            if (value == null || value.isEmpty()) {
                bytes.remove(slot + "_iv");
                bytes.remove(slot + "_data");
                return;
            }
            bytes.put(slot + "_iv", "iv");
            bytes.put(slot + "_data", Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8)));
        }
        public String load(Store.Bytes bytes, String slot) {
            String data = bytes.get(slot + "_data", "");
            if (data.isEmpty()) return "";
            return new String(Base64.getDecoder().decode(data), StandardCharsets.UTF_8);
        }
    }
    static final class BrokenSecrets implements Store.Secrets {
        public void save(Store.Bytes bytes, String slot, String value) { throw new IllegalStateException("broken"); }
        public String load(Store.Bytes bytes, String slot) { throw new IllegalStateException("broken"); }
    }

    public static void main(String[] args) throws Exception {
        upgradeFromToday();
        freshInstall();
        providerAndProfileCrud();
        validation();
        engineFiles();
        brokenKeyOnUpgrade();
        System.out.println("PASS: " + checks + " checks");
    }

    static void upgradeFromToday() {
        MapBytes bytes = new MapBytes();
        FakeSecrets secrets = new FakeSecrets();
        Store.Legacy legacy = new Store.Legacy(true, "OpenRouter", "https://openrouter.ai/api/v1",
            "openai/gpt-4.1-mini", "sk-secret", false);
        Store store = Store.load(bytes, secrets, legacy);
        equal(1, store.providers.size(), "one provider from today's settings");
        Store.Provider provider = store.providers.get(0);
        equal("OpenRouter", provider.preset, "legacy provider preset");
        equal("https://openrouter.ai/api/v1", provider.base, "legacy provider base");
        equal("sk-secret", provider.key, "legacy key decrypted");
        equal(1, store.profiles.size(), "one profile from today's settings");
        Store.Profile profile = store.profiles.get(0);
        equal("Default", profile.name, "default profile name");
        equal(provider.id, profile.providerId, "default profile refers to the legacy provider");
        equal("openai/gpt-4.1-mini", profile.model, "legacy model moves into the profile");
        equal("medium", profile.thinking, "default thinking level");
        equal(Store.DEFAULT_PROMPT, profile.systemPrompt, "default system prompt");
        equal(profile.id, store.activeProfileId, "default profile is active");
        check(!bytes.map.toString().contains("sk-secret"), "raw stored data does not contain the key");

        Store again = Store.load(bytes, secrets, legacy);
        equal(1, again.providers.size(), "reload does not duplicate providers");
        equal(1, again.profiles.size(), "reload does not duplicate profiles");
        equal("sk-secret", again.providers.get(0).key, "key survives reload");
        equal(profile.id, again.activeProfileId, "active profile survives reload");
    }

    static void freshInstall() {
        MapBytes bytes = new MapBytes();
        Store store = Store.load(bytes, new FakeSecrets(), null);
        check(store.providers.isEmpty(), "fresh install has no providers");
        check(store.profiles.isEmpty(), "fresh install has no profiles");
        check(store.activeProfile() == null, "fresh install has no active profile");
        equal("2", bytes.get("schema", ""), "schema is recorded");
    }

    static void providerAndProfileCrud() throws Exception {
        MapBytes bytes = new MapBytes();
        FakeSecrets secrets = new FakeSecrets();
        Store store = Store.load(bytes, secrets, null);
        Store.Provider provider = store.addProvider("OpenCode Go", "https://opencode.ai/inference/go/openai/v1/", "k2");
        equal("OpenCode Go", provider.preset, "provider preset saved");
        equal("https://opencode.ai/inference/go/openai/v1", provider.base, "trailing slash stripped");
        check(!bytes.map.toString().contains("k2"), "key is not stored as plain text");
        Store.Profile profile = store.addProfile("Work", "Be brief.", provider.id, "kimi-k3", "high");
        equal(profile.id, store.activeProfileId, "first profile becomes active");
        Store.Profile second = store.addProfile("Other", "", provider.id, "other-model", "off");
        equal(profile.id, store.activeProfileId, "adding a second profile keeps the active one");

        Store reloaded = Store.load(bytes, secrets, null);
        equal(2, reloaded.profiles.size(), "two profiles reload");
        equal("kimi-k3", reloaded.findProfile(profile.id).model, "profile model reloads");
        equal("high", reloaded.findProfile(profile.id).thinking, "profile thinking reloads");
        equal("k2", reloaded.findProvider(provider.id).key, "provider key reloads");

        reloaded.updateProvider(provider.id, "Custom", "https://example.com/v1", "");
        equal("Custom", reloaded.findProvider(provider.id).preset, "provider updated");
        equal("", reloaded.findProvider(provider.id).key, "cleared key stays empty");

        reloaded.updateProfile(second.id, "Renamed", "New prompt.", provider.id, "model-2", "low");
        reloaded.setActiveProfile(second.id);
        Store finalStore = Store.load(bytes, secrets, null);
        equal(second.id, finalStore.activeProfileId, "active profile persisted");
        equal("Renamed", finalStore.findProfile(second.id).name, "profile update persisted");
        equal("model-2", finalStore.findProfile(second.id).model, "profile model update persisted");
        equal("low", finalStore.findProfile(second.id).thinking, "profile thinking update persisted");

        boolean missingProvider = false;
        try { finalStore.addProfile("Bad", "", "no-such-provider", "m", "medium"); }
        catch (IllegalArgumentException expected) { missingProvider = true; }
        check(missingProvider, "profile requires an existing provider");
    }

    static void validation() {
        equal("https://example.com/v1", Store.normalizeBase(" https://example.com/v1/ "), "base URL normalized");
        for (String bad : new String[]{"http://example.com/v1", "https://example.com/v1?x=1", "https://example.com/v1#f",
            "https://user:pass@example.com/v1", "not a url", ""}) {
            boolean rejected = false;
            try { Store.normalizeBase(bad); } catch (IllegalArgumentException expected) { rejected = true; }
            check(rejected, "base URL rejected: " + bad);
        }
        equal("openai/gpt-4.1-mini", Store.checkModel(" openai/gpt-4.1-mini "), "model trimmed");
        for (String bad : new String[]{"", "a\nb", new String(new char[181]).replace('\0', 'x')}) {
            boolean rejected = false;
            try { Store.checkModel(bad); } catch (IllegalArgumentException expected) { rejected = true; }
            check(rejected, "model rejected");
        }
        equal("Work", Store.checkName(" Work "), "profile name trimmed");
        boolean emptyName = false;
        try { Store.checkName("  "); } catch (IllegalArgumentException expected) { emptyName = true; }
        check(emptyName, "empty profile name rejected");
        equal("high", Store.normalizeThinking("high"), "known thinking level kept");
        equal("medium", Store.normalizeThinking("bogus"), "unknown thinking level falls back to medium");
        equal("medium", Store.normalizeThinking(null), "missing thinking level falls back to medium");
        equal("OpenRouter", Store.normalizePreset("OpenRouter"), "known preset kept");
        equal("Custom", Store.normalizePreset("unknown"), "unknown preset becomes Custom");
    }

    static void engineFiles() {
        String models = EngineFiles.modelsJson("OpenRouter", "https://openrouter.ai/api/v1", "openai/gpt-4.1-mini", null);
        check(models.contains("\"baseUrl\": \"https://openrouter.ai/api/v1\""), "models.json base URL");
        check(models.contains("\"apiKey\": \"$AGENT_LAB_KEY\""), "models.json refers to the environment key");
        check(models.contains("\"authHeader\": true"), "models.json sends auth header");
        check(models.contains("\"id\": \"openai/gpt-4.1-mini\""), "models.json model id");
        check(!models.contains("sk-"), "models.json has no provider key");
        String custom = EngineFiles.modelsJson("Custom", "https://example.com/v1", "weird\"model\nline", null);
        check(custom.contains("weird\\\"model\\nline"), "models.json JSON escapes the model id");
        String go = EngineFiles.modelsJson("OpenCode Go", "https://opencode.ai/inference/go/openai/v1", "kimi-k3", "ses_abc");
        check(go.contains("\"x-opencode-session\": \"ses_abc\""), "OpenCode Go session header");
        String settings = EngineFiles.settingsJson("m\"x", "high");
        check(settings.contains("\"defaultProvider\": \"lab\""), "settings.json provider");
        check(settings.contains("\"defaultModel\": \"m\\\"x\""), "settings.json escaped model");
        check(settings.contains("\"defaultThinkingLevel\": \"high\""), "settings.json thinking level");
        check(EngineFiles.settingsJson("m", "bogus").contains("\"defaultThinkingLevel\": \"medium\""), "settings.json invalid level falls back");
    }

    static void brokenKeyOnUpgrade() {
        MapBytes bytes = new MapBytes();
        Store store = Store.load(bytes, new BrokenSecrets(),
            new Store.Legacy(true, "OpenCode Go", "https://opencode.ai/inference/go/openai/v1", "kimi-k3", "secret", false));
        equal(1, store.providers.size(), "provider still upgraded when key storage fails");
        equal("", store.providers.get(0).key, "unavailable key becomes blank");
        check(store.providers.get(0).keyError, "key error is surfaced");
    }
}
