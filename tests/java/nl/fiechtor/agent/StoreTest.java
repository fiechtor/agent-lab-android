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
        int commits = 0;
        boolean failCommit = false;
        public String get(String key, String def) { return map.containsKey(key) ? map.get(key) : def; }
        public void commit(Map<String, String> puts, Set<String> removals) {
            if (failCommit) {
                failCommit = false;
                throw new IllegalStateException("commit failed");
            }
            commits++;
            for (Map.Entry<String, String> entry : puts.entrySet()) map.put(entry.getKey(), entry.getValue());
            for (String key : removals) map.remove(key);
        }
    }
    static class FakeSecrets implements Store.Secrets {
        public String[] encrypt(String value) {
            return new String[]{"iv", Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8))};
        }
        public String decrypt(String iv, String data) {
            return new String(Base64.getDecoder().decode(data), StandardCharsets.UTF_8);
        }
    }
    static final class FailEncryptSecrets extends FakeSecrets {
        public String[] encrypt(String value) { throw new IllegalStateException("encrypt failed"); }
    }
    static final class ThrowingDecryptSecrets extends FakeSecrets {
        public String decrypt(String iv, String data) { throw new IllegalStateException("decrypt failed"); }
    }

    public static void main(String[] args) throws Exception {
        upgradeFromToday();
        freshInstall();
        providerAndProfileCrud();
        launchByName();
        validation();
        engineFiles();
        failedDecryptPersistsAcrossReload();
        unreadableStoredKeyIsPersistedAndCleared();
        failedKeyWriteRecoversFromLegacy();
        retryDoesNotOverwriteOwnerSavedKey();
        unwritableUpdateKeepsOldKey();
        commitFailureLeavesOldProvider();
        deleteAndRestoreProfile();
        profileDocumentsFolders();
        schema2UpgradePreservesProfiles();
        schema4UpgradeKeepsProfiles();
        routingSettingsAndProfileFlag();
        homeAssistantServerSetting();
        upgradeMovesMediumToOffOnce();
        profileDefaultsAndGrantCrud();
        rulesLifecycle();
        confirmTimeoutSetting();
        engineToolFlags();
        catalogAndGate();
        providerFieldsAndCredentialRecords();
        keyEditSafety();
        upgradeSchema5DuplicatesAndRouting();
        upgradeEditedBaseStaysCustom();
        upgradeAliasesRestoreProposalsAndLegacyRetry();
        removeProviderClearsRouting();
        System.out.println("PASS: " + checks + " checks");
    }

    static void upgradeFromToday() {
        MapBytes bytes = new MapBytes();
        FakeSecrets secrets = new FakeSecrets();
        Store.Legacy legacy = new Store.Legacy(true, "OpenRouter", "https://openrouter.ai/api/v1",
            "openai/gpt-4.1-mini", "sk-secret", false);
        Store store = Store.load(bytes, secrets, legacy);
        equal(1, bytes.commits, "upgrade commits the whole record set once");
        equal(1, store.providers.size(), "one provider from today's settings");
        Store.Provider provider = store.providers.get(0);
        equal("openrouter", provider.preset, "legacy provider becomes the built-in id");
        equal("OpenRouter", provider.name, "legacy provider keeps its display name");
        equal("https://openrouter.ai/api/v1", provider.base, "legacy provider base");
        equal("sk-secret", provider.key, "legacy key decrypted");
        equal(2, store.profiles.size(), "the default profile and the built-in Builder");
        Store.Profile profile = store.profiles.get(0);
        equal("Default", profile.name, "default profile name");
        equal(provider.id, profile.providerId, "default profile refers to the legacy provider");
        equal("openai/gpt-4.1-mini", profile.model, "legacy model moves into the profile");
        equal("off", profile.thinking, "default thinking level");
        equal(Store.DEFAULT_PROMPT, profile.systemPrompt, "default system prompt");
        equal(profile.id, store.activeProfileId, "default profile is active");
        Store.Profile builder = store.findProfile(Builder.ID);
        check(builder != null, "upgrade adds the built-in Builder");
        equal("Builder", builder.name, "built-in Builder name");
        equal(provider.id, builder.providerId, "Builder starts with the default profile's provider");
        equal("openai/gpt-4.1-mini", builder.model, "Builder starts with the default profile's model");
        equal(Builder.DEFAULT_PROMPT, builder.systemPrompt, "Builder default prompt");
        equal("allow", builder.grants.get("read"), "Builder has ordinary read grants");
        check(!builder.grants.containsKey("bash"), "Builder has no shell by default");
        equal(builder.id, store.findProfileByName("Builder").id, "Builder resolves by name");
        check(!bytes.map.toString().contains("sk-secret"), "raw stored data does not contain the key");
        check(bytes.map.containsKey("provider.openrouter.key_iv")
            && bytes.map.containsKey("provider.openrouter.key_data"), "key pair written in the same commit");

        Store again = Store.load(bytes, secrets, legacy);
        equal(1, bytes.commits, "reload writes nothing");
        equal(1, again.providers.size(), "reload does not duplicate providers");
        equal(2, again.profiles.size(), "reload does not duplicate profiles");
        equal("sk-secret", again.providers.get(0).key, "key survives reload");
        equal(profile.id, again.activeProfileId, "active profile survives reload");
    }

    static void freshInstall() {
        MapBytes bytes = new MapBytes();
        Store store = Store.load(bytes, new FakeSecrets(), null);
        equal(1, bytes.commits, "fresh install records schema once");
        check(store.providers.isEmpty(), "fresh install has no providers");
        equal(1, store.profiles.size(), "fresh install has only the built-in Builder");
        Store.Profile builder = store.findProfile(Builder.ID);
        check(builder != null, "fresh install creates the built-in Builder");
        equal("", builder.providerId, "fresh Builder has no provider yet");
        equal("", builder.model, "fresh Builder has no model yet");
        check(store.activeProfile() == null, "fresh install has no active profile");
        equal("6", bytes.get("schema", ""), "schema is recorded");
        boolean cannotDelete = false;
        try { store.removeProfile(Builder.ID); }
        catch (IllegalArgumentException expected) { cannotDelete = true; }
        check(cannotDelete, "the built-in Builder cannot be deleted");
    }

    static void launchByName() throws Exception {
        MapBytes bytes = new MapBytes();
        Store store = Store.load(bytes, new FakeSecrets(), null);
        Store.Provider provider = store.addProvider("OpenRouter", "https://openrouter.ai/api/v1", "sk");
        Store.Profile a = store.addProfile("Work", "", provider.id, "m", "medium");
        Store.Profile b = store.addProfile("Other", "", provider.id, "m2", "low");
        equal(a.id, store.findProfileByName("Work").id, "find by name returns id");
        equal(null, store.findProfileByName("Nope"), "unknown name returns null");
        equal(null, store.findProfileByName("  "), "blank returns null");
        equal(b.id, store.findProfileByName("Other").id, "second profile by name");
    }
    static void providerAndProfileCrud() throws Exception {
        MapBytes bytes = new MapBytes();
        FakeSecrets secrets = new FakeSecrets();
        Store store = Store.load(bytes, secrets, null);
        int before = bytes.commits;
        Store.Provider provider = store.addProvider("OpenCode Go", "https://opencode.ai/inference/go/openai/v1/", "k2");
        equal(before + 1, bytes.commits, "adding a provider and key is one commit");
        equal("opencode-go", provider.preset, "built-in provider id saved");
        equal("OpenCode Go", provider.name, "built-in provider name saved");
        equal("https://opencode.ai/inference/go/openai/v1", provider.base, "trailing slash stripped");
        check(!bytes.map.toString().contains("k2"), "key is not stored as plain text");
        check(bytes.map.containsKey("provider.opencode-go.key_iv")
            && bytes.map.containsKey("provider.opencode-go.key_data"), "new key pair written together");

        before = bytes.commits;
        Store.Profile profile = store.addProfile("Work", "Be brief.", provider.id, "kimi-k3", "high");
        equal(before + 1, bytes.commits, "adding the first profile and active pointer is one commit");
        equal(profile.id, store.activeProfileId, "first profile becomes active");
        before = bytes.commits;
        Store.Profile second = store.addProfile("Other", "", provider.id, "other-model", "off");
        equal(before + 1, bytes.commits, "adding a second profile is one commit");
        equal(profile.id, store.activeProfileId, "adding a second profile keeps the active one");

        before = bytes.commits;
        Store reloaded = Store.load(bytes, secrets, null);
        equal(before, bytes.commits, "reload writes nothing");
        equal(3, reloaded.profiles.size(), "two added profiles and the Builder reload");
        equal("kimi-k3", reloaded.findProfile(profile.id).model, "profile model reloads");
        equal("high", reloaded.findProfile(profile.id).thinking, "profile thinking reloads");
        equal("k2", reloaded.findProvider(provider.id).key, "provider key reloads");

        Store.Provider customProvider = reloaded.addCustomProvider("https://example.com/v1", "k3");
        before = bytes.commits;
        reloaded.updateProvider(customProvider.id, "Custom", "https://example.com/v2", "");
        equal(before + 1, bytes.commits, "provider fields and key removal are one commit");
        equal("Custom", reloaded.findProvider(customProvider.id).preset, "custom provider updated");
        equal("https://example.com/v2", reloaded.findProvider(customProvider.id).base, "custom base updated");
        equal("", reloaded.findProvider(customProvider.id).key, "cleared key stays empty");
        check(!bytes.map.containsKey("provider." + customProvider.id + ".key_iv")
            && !bytes.map.containsKey("provider." + customProvider.id + ".key_data"), "cleared key pair removed together");

        before = bytes.commits;
        reloaded.updateProfile(second.id, "Renamed", "New prompt.", provider.id, "model-2", "low");
        equal(before + 1, bytes.commits, "updating a profile is one commit");
        before = bytes.commits;
        reloaded.setActiveProfile(second.id);
        equal(before + 1, bytes.commits, "changing active profile is one commit");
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
        equal("off", Store.normalizeThinking("bogus"), "unknown thinking level falls back to off");
        equal("off", Store.normalizeThinking(null), "missing thinking level falls back to off");
        equal("openrouter", ModelCatalog.legacyEngineId("OpenRouter"), "old OpenRouter preset maps to built-in id");
        equal("opencode-go", ModelCatalog.legacyEngineId("OpenCode Go"), "old OpenCode Go preset maps to built-in id");
        equal(null, ModelCatalog.legacyEngineId("Custom"), "Custom stays Custom");
        for (String badModel : new String[]{"has space", "tab\tid", "id with	tab"}) {
            boolean rejected = false;
            try { Store.checkModel(badModel); } catch (IllegalArgumentException expected) { rejected = true; }
            check(rejected, "model id with whitespace rejected: " + badModel);
        }
    }

    static void engineFiles() {
        String models = EngineFiles.modelsJson("Custom", "https://openrouter.ai/api/v1", "openai/gpt-4.1-mini", null, "off");
        check(models.contains("\"baseUrl\": \"https://openrouter.ai/api/v1\""), "models.json base URL");
        check(models.contains("\"apiKey\": \"$AGENT_LAB_KEY\""), "models.json refers to the environment key");
        check(models.contains("\"authHeader\": true"), "models.json sends auth header");
        check(models.contains("\"id\": \"openai/gpt-4.1-mini\""), "models.json model id");
        check(!models.contains("sk-"), "models.json has no provider key");
        check(models.contains("\"reasoning\": true"), "custom model can turn thinking off");
        check(models.contains("\"off\": \"none\""), "custom thinking off sends none");
        String custom = EngineFiles.modelsJson("Custom", "https://example.com/v1", "weird\"model\nline", null, "off");
        check(custom.contains("weird\\\"model\\nline"), "models.json JSON escapes the model id");
        String go = EngineFiles.modelsJson("Custom", "https://opencode.ai/inference/go/openai/v1", "kimi-k3", "ses_abc", "off");
        check(go.contains("\"x-opencode-session\": \"ses_abc\""), "Custom opencode.ai endpoint keeps the OpenCode session header");
        String plain = EngineFiles.modelsJson("Custom", "https://example.com/v1", "m", null, "off");
        check(!plain.contains("x-opencode-session"), "other Custom endpoints get no OpenCode session header");
        String settings = EngineFiles.settingsJson("m\"x", "high");
        check(settings.contains("\"defaultProvider\": \"lab\""), "settings.json provider");
        check(settings.contains("\"defaultModel\": \"m\\\"x\""), "settings.json escaped model");
        check(settings.contains("\"defaultThinkingLevel\": \"high\""), "settings.json thinking level");
        check(EngineFiles.settingsJson("m", "bogus").contains("\"defaultThinkingLevel\": \"off\""), "settings.json invalid level falls back");
        for (String level : new String[]{"off", "minimal", "low", "medium", "high", "xhigh", "max"}) {
            check(EngineFiles.settingsJson("m", level).contains("\"defaultThinkingLevel\": \"" + level + "\""), "settings.json " + level);
            String json = EngineFiles.modelsJson("Custom", "https://openrouter.ai/api/v1", "m", null, level);
            check(json.contains("\"reasoning\": true"), "custom models.json reasoning for " + level);
            check(json.contains("\"thinkingLevelMap\": {\"off\": \"none\", \"xhigh\": \"xhigh\", \"max\": \"max\"}"),
                "custom models.json level map for " + level);
        }
    }

    static void failedDecryptPersistsAcrossReload() {
        MapBytes bytes = new MapBytes();
        FakeSecrets secrets = new FakeSecrets();
        Store.Legacy legacy = new Store.Legacy(true, "OpenRouter", "https://openrouter.ai/api/v1",
            "openai/gpt-4.1-mini", "", true);
        Store first = Store.load(bytes, secrets, legacy);
        equal(1, bytes.commits, "upgrade with unreadable legacy key is one commit");
        check(first.providers.get(0).keyError, "unreadable legacy key is marked unavailable");
        equal("", first.providers.get(0).key, "unreadable legacy key is not invented");
        equal("1", bytes.map.get("provider.openrouter.key_error"), "key error marker is persisted");
        equal("6", bytes.map.get("schema"), "schema marker is written with the failed upgrade");

        Store again = Store.load(bytes, secrets, legacy);
        check(again.providers.get(0).keyError, "key error survives a restart");
        equal("", again.providers.get(0).key, "key stays empty while still unavailable");
        equal(1, bytes.commits, "a persisted error marker needs no extra write");
    }

    static void unreadableStoredKeyIsPersistedAndCleared() throws Exception {
        MapBytes bytes = new MapBytes();
        FakeSecrets good = new FakeSecrets();
        Store store = Store.load(bytes, good, null);
        Store.Provider provider = store.addProvider("OpenRouter", "https://openrouter.ai/api/v1", "sk-secret");
        Store loaded = Store.load(bytes, new ThrowingDecryptSecrets(), null);
        check(loaded.findProvider(provider.id).keyError, "unreadable stored key is marked unavailable");
        equal("", loaded.findProvider(provider.id).key, "unreadable stored key is not silently blank");
        equal("1", bytes.map.get("provider." + provider.id + ".key_error"), "read failure marker is persisted");
        Store brokenAgain = Store.load(bytes, new ThrowingDecryptSecrets(), null);
        check(brokenAgain.findProvider(provider.id).keyError, "read failure survives restart");
        Store recovered = Store.load(bytes, good, null);
        check(!recovered.findProvider(provider.id).keyError, "readable key clears the error");
        equal("sk-secret", recovered.findProvider(provider.id).key, "stored key still readable");
        check(!bytes.map.containsKey("provider." + provider.id + ".key_error"), "stale error marker is cleared");
    }

    static void failedKeyWriteRecoversFromLegacy() throws Exception {
        MapBytes bytes = new MapBytes();
        Store.Legacy legacy = new Store.Legacy(true, "OpenRouter", "https://openrouter.ai/api/v1",
            "openai/gpt-4.1-mini", "sk-old", false);
        Store failed = Store.load(bytes, new FailEncryptSecrets(), legacy);
        equal(1, bytes.commits, "failed key write still commits one complete record set");
        check(failed.providers.get(0).keyError, "failed key write is marked unavailable");
        equal("", failed.providers.get(0).key, "failed key write is not reported as saved");
        equal("1", bytes.map.get("provider.openrouter.key_error"), "failed key write marker is persisted");
        equal("6", bytes.map.get("schema"), "schema is written with the failed key");
        check(!bytes.map.containsKey("provider.openrouter.key_data"), "no partial key data is stored");

        FakeSecrets good = new FakeSecrets();
        int before = bytes.commits;
        Store recovered = Store.load(bytes, good, legacy);
        equal(before + 1, bytes.commits, "legacy retry saves key atomically");
        check(!recovered.providers.get(0).keyError, "legacy retry clears the error");
        equal("sk-old", recovered.providers.get(0).key, "legacy key is recovered");
        check(!bytes.map.containsKey("provider.openrouter.key_error"), "recovered key clears the error marker");
        Store reloaded = Store.load(bytes, good, legacy);
        check(!reloaded.providers.get(0).keyError, "recovered key stays available");
        equal("sk-old", reloaded.providers.get(0).key, "recovered key survives restart");
    }

    static void retryDoesNotOverwriteOwnerSavedKey() throws Exception {
        MapBytes bytes = new MapBytes();
        Store.Legacy legacyOld = new Store.Legacy(true, "OpenRouter", "https://openrouter.ai/api/v1",
            "openai/gpt-4.1-mini", "sk-old", false);
        Store failed = Store.load(bytes, new FailEncryptSecrets(), legacyOld);
        equal("openrouter", failed.providers.get(0).id, "migrated provider id");

        FakeSecrets good = new FakeSecrets();
        Store owner = Store.load(bytes, good, new Store.Legacy(true, "OpenRouter", "https://openrouter.ai/api/v1",
            "openai/gpt-4.1-mini", "", true));
        check(owner.providers.get(0).keyError, "unavailable legacy key leaves the warning in place");
        owner.updateProvider("openrouter", "OpenRouter", "https://openrouter.ai/api/v1", "sk-new");
        check(!owner.providers.get(0).keyError, "owner saving a key clears the error");

        Store after = Store.load(bytes, good, legacyOld);
        equal("sk-new", after.providers.get(0).key, "legacy retry does not overwrite the owner's key");
        check(!after.providers.get(0).keyError, "owner's key stays available");

        // Even when the owner's saved key later fails to decrypt, the legacy copy must not replace it.
        String savedData = bytes.map.get("provider.openrouter.key_data");
        Store unreadable = Store.load(bytes, new ThrowingDecryptSecrets(), legacyOld);
        check(unreadable.providers.get(0).keyError, "unreadable owner's key is marked unavailable");
        equal("", unreadable.providers.get(0).key, "unreadable owner's key is not replaced by legacy");
        equal(savedData, bytes.map.get("provider.openrouter.key_data"), "legacy retry did not overwrite stored key data");
        equal("1", bytes.map.get("provider.openrouter.key_error"), "unreadable owner's key marker is persisted");
        Store back = Store.load(bytes, good, legacyOld);
        equal("sk-new", back.providers.get(0).key, "owner's saved key decrypts again later");
        check(!back.providers.get(0).keyError, "owner's key becomes available again");
    }

    static void unwritableUpdateKeepsOldKey() throws Exception {
        MapBytes bytes = new MapBytes();
        FakeSecrets good = new FakeSecrets();
        Store store = Store.load(bytes, good, null);
        Store.Provider provider = store.addProvider("OpenRouter", "https://openrouter.ai/api/v1", "old-key");
        Store failing = Store.load(bytes, new FailEncryptSecrets(), null);
        int before = bytes.commits;
        boolean threw = false;
        try {
            failing.updateProvider(provider.id, "OpenRouter", "https://new.example.com/v1", "new-key");
        } catch (IllegalStateException expected) {
            threw = true;
        }
        check(threw, "unwritable key fails the update instead of dropping it");
        equal(before, bytes.commits, "failed update commits nothing");
        equal("old-key", failing.findProvider(provider.id).key, "in-memory key unchanged");
        equal("https://openrouter.ai/api/v1", failing.findProvider(provider.id).base, "in-memory base unchanged");
        Store reloaded = Store.load(bytes, good, null);
        equal("old-key", reloaded.findProvider(provider.id).key, "old key survives failed update");
        equal("https://openrouter.ai/api/v1", reloaded.findProvider(provider.id).base, "old base survives failed update");
    }

    static void commitFailureLeavesOldProvider() throws Exception {
        MapBytes bytes = new MapBytes();
        FakeSecrets secrets = new FakeSecrets();
        Store store = Store.load(bytes, secrets, null);
        Store.Provider provider = store.addProvider("OpenRouter", "https://openrouter.ai/api/v1", "old-key");
        bytes.failCommit = true;
        boolean threw = false;
        try {
            store.updateProvider(provider.id, "Custom", "https://example.com/v1", "new-key");
        } catch (IllegalStateException expected) {
            threw = true;
        }
        check(threw, "failed commit surfaces an error");
        equal("old-key", store.findProvider(provider.id).key, "memory is unchanged after failed commit");
        equal("openrouter", store.findProvider(provider.id).preset, "preset unchanged after failed commit");
        Store reloaded = Store.load(bytes, secrets, null);
        equal("old-key", reloaded.findProvider(provider.id).key, "persisted key unchanged after failed commit");
        equal("openrouter", reloaded.findProvider(provider.id).preset, "persisted preset unchanged after failed commit");
    }

    static void deleteAndRestoreProfile() throws Exception {
        MapBytes bytes = new MapBytes();
        FakeSecrets secrets = new FakeSecrets();
        Store store = Store.load(bytes, secrets, null);
        Store.Provider provider = store.addProvider("OpenRouter", "https://openrouter.ai/api/v1", "sk-secret");
        Store.Profile first = store.addProfile("First", "one", provider.id, "m1", "medium");
        Store.Profile second = store.addProfile("Second", "two", provider.id, "m2", "high");
        int before = bytes.commits;
        Store.Profile removed = store.removeProfile(first.id);
        equal(before + 1, bytes.commits, "removing a profile is one commit");
        equal("First", removed.name, "removed profile is returned");
        equal(second.id, store.activeProfileId, "removing the active profile activates another");
        check(store.findProfile(first.id) == null, "removed profile is gone from memory");
        check(store.findProvider(provider.id) != null, "removing a profile keeps its provider");
        check(!bytes.map.containsKey("profile." + first.id + ".name"), "removed profile fields are cleared");
        Store reloaded = Store.load(bytes, secrets, null);
        equal(2, reloaded.profiles.size(), "the second profile and the Builder remain after reload");
        equal(second.id, reloaded.activeProfileId, "new active profile persisted");

        before = bytes.commits;
        Store.Profile restored = reloaded.restoreProfile(first.id, "First", "one", provider.id, "m1", "medium");
        equal(before + 1, bytes.commits, "restoring a profile is one commit");
        equal(first.id, restored.id, "restored profile keeps its id");
        equal(second.id, reloaded.activeProfileId, "restore keeps the current active profile");
        Store after = Store.load(bytes, secrets, null);
        equal(3, after.profiles.size(), "restored profile reloads alongside the Builder");
        equal("one", after.findProfile(first.id).systemPrompt, "restored prompt reloads");
        boolean duplicate = false;
        try { after.restoreProfile(first.id, "First", "one", provider.id, "m1", "medium"); }
        catch (IllegalArgumentException expected) { duplicate = true; }
        check(duplicate, "restoring an existing profile is rejected");
        boolean missingProvider = false;
        try { after.restoreProfile("new-id", "Third", "", "no-such-provider", "m", "low"); }
        catch (IllegalArgumentException expected) { missingProvider = true; }
        check(missingProvider, "restore requires an existing provider");

        Store empty = Store.load(new MapBytes(), secrets, null);
        Store.Provider other = empty.addProvider("Custom", "https://example.com/v1", "");
        empty.addProfile("Only", "", other.id, "m", "low");
        empty.removeProfile(empty.findProfileByName("Only").id);
        equal("", empty.activeProfileId, "removing the last non-Builder profile clears the active one");
        empty.restoreProfile("kept-id", "Again", "", other.id, "m", "low");
        equal("kept-id", empty.activeProfileId, "restoring into an empty store makes it active");
    }

    static void profileDocumentsFolders() throws Exception {
        MapBytes bytes = new MapBytes();
        FakeSecrets secrets = new FakeSecrets();
        Store store = Store.load(bytes, secrets, null);
        Store.Provider provider = store.addProvider("OpenRouter", "https://openrouter.ai/api/v1", "k");
        Store.Profile first = store.addProfile("Research", "", provider.id, "m", "medium");
        Store.Profile second = store.addProfile("Research", "", provider.id, "m", "medium");
        Store.Profile third = store.addProfile("Research", "", provider.id, "m", "medium");
        Store.Profile slash = store.addProfile("A/B", "", provider.id, "m", "medium");
        Store.Profile colon = store.addProfile("A:B", "", provider.id, "m", "medium");
        equal("Research", first.documentsFolder, "first profile keeps the plain folder name");
        equal("Research (2)", second.documentsFolder, "second profile with the same name gets a suffix");
        equal("Research (3)", third.documentsFolder, "third profile with the same name gets the next suffix");
        equal("A_B", slash.documentsFolder, "sanitized folder name");
        equal("A_B (2)", colon.documentsFolder, "names that sanitize to the same folder get a suffix");
        check(!first.documentsFolder.equalsIgnoreCase(second.documentsFolder), "folders differ case-insensitively");

        store.updateProfile(first.id, "Renamed", "", provider.id, "m", "high");
        equal("Research", first.documentsFolder, "renaming a profile keeps its folder");
        Store reloaded = Store.load(bytes, secrets, null);
        equal("Research", reloaded.findProfile(first.id).documentsFolder, "assigned folder survives reload");
        equal("Research (2)", reloaded.findProfile(second.id).documentsFolder, "suffix survives reload");
        equal("A_B (2)", reloaded.findProfile(colon.id).documentsFolder, "sanitized suffix survives reload");

        reloaded.removeProfile(first.id);
        Store afterDelete = Store.load(bytes, secrets, null);
        equal("Research", afterDelete.profileFolders.get(first.id), "deleted profile's folder stays reserved after reload");
        Store.Profile replacement = afterDelete.addProfile("Research", "", provider.id, "m", "medium");
        equal("Research (4)", replacement.documentsFolder, "deleted profile's folder stays taken");
        Store.Profile restored = afterDelete.restoreProfile(first.id, "Renamed", "", provider.id, "m", "high");
        equal("Research", restored.documentsFolder, "restored profile gets its own folder back");
        Store afterRestore = Store.load(bytes, secrets, null);
        equal("Research", afterRestore.findProfile(first.id).documentsFolder, "restored folder survives reload");
        equal("Research (4)", afterRestore.findProfile(replacement.id).documentsFolder, "replacement keeps its suffix");
        check(!replacement.documentsFolder.equals(restored.documentsFolder), "replacement and restored folders differ");
    }

    static void upgradeMovesMediumToOffOnce() {
        for (String schema : new String[]{"2", "3"}) {
            MapBytes bytes = new MapBytes();
            FakeSecrets secrets = new FakeSecrets();
            bytes.map.put("schema", schema);
            bytes.map.put("profile_ids", "m,h");
            bytes.map.put("profile.m.name", "Medium");
            bytes.map.put("profile.m.thinking", "medium");
            bytes.map.put("profile.h.name", "High");
            bytes.map.put("profile.h.thinking", "high");
            Store store = Store.load(bytes, secrets, null);
            equal("6", bytes.map.get("schema"), "schema " + schema + " upgraded");
            equal("off", store.findProfile("m").thinking, "medium moved to off");
            equal("off", bytes.map.get("profile.m.thinking"), "the move is stored");
            equal("high", store.findProfile("h").thinking, "another level stays");
            bytes.map.put("profile.m.thinking", "medium");
            equal("medium", Store.load(bytes, secrets, null).findProfile("m").thinking, "a later medium stays");
        }
        equal("off", Store.savedThinking("medium", ""), "a profile quarantined before the upgrade comes back off");
        equal("medium", Store.savedThinking("medium", "4"), "one quarantined after it keeps medium");
        equal("medium", Store.savedThinking("medium", "5"), "one quarantined at schema 5 keeps medium");
        equal("low", Store.savedThinking("low", ""), "other quarantined levels stay");
    }

    static void schema2UpgradePreservesProfiles() {
        MapBytes bytes = new MapBytes();
        FakeSecrets secrets = new FakeSecrets();
        String keyData = secrets.encrypt("sk-old")[1];
        bytes.map.put("schema", "2");
        bytes.map.put("provider_ids", "p1");
        bytes.map.put("provider.p1.preset", "OpenRouter");
        bytes.map.put("provider.p1.base", "https://openrouter.ai/api/v1");
        bytes.map.put("provider.p1.key_iv", "iv");
        bytes.map.put("provider.p1.key_data", keyData);
        bytes.map.put("profile_ids", "f1");
        bytes.map.put("profile.f1.name", "Work");
        bytes.map.put("profile.f1.prompt", "Be brief.");
        bytes.map.put("profile.f1.provider", "p1");
        bytes.map.put("profile.f1.model", "openai/gpt-4.1-mini");
        bytes.map.put("profile.f1.thinking", "high");
        bytes.map.put("active_profile", "f1");
        Store.Legacy legacy = new Store.Legacy(true, "OpenRouter", "https://openrouter.ai/api/v1",
            "openai/gpt-4.1-mini", "sk-legacy", false);
        Store store = Store.load(bytes, secrets, legacy);
        equal(1, bytes.commits, "schema 2 upgrade commits once");
        equal("6", bytes.get("schema", ""), "schema upgraded to 6");
        equal(1, store.providers.size(), "schema 2 provider kept, legacy not re-migrated");
        equal("openrouter", store.providers.get(0).id, "existing OpenRouter provider becomes the built-in id");
        equal("sk-old", store.providers.get(0).key, "existing provider key still decrypts");
        equal("Work", store.findProfile("f1").name, "schema 2 profile kept");
        equal(2, store.profiles.size(), "schema 2 upgrade adds the built-in Builder");
        equal(store.findProfile("f1").providerId, store.findProfile(Builder.ID).providerId,
            "Builder takes the existing profile's provider");
        equal(store.findProfile("f1").model, store.findProfile(Builder.ID).model,
            "Builder takes the existing profile's model");
        check(store.findProfile("f1").grants.isEmpty(), "new grants start off after upgrade");
        check(store.findProfile("f1").rules.isEmpty(), "no rules after upgrade");
        equal("f1", store.activeProfileId, "active profile kept");
        equal(60, store.confirmTimeoutSeconds, "default confirmation timeout");
        Store again = Store.load(bytes, secrets, legacy);
        equal(1, bytes.commits, "reload after upgrade writes nothing");
        equal("Work", again.findProfile("f1").name, "upgraded profile survives reload");
        check(!again.findProfile("f1").routeSimpleCommands, "routing starts off after schema 2 upgrade");
    }

    static void schema4UpgradeKeepsProfiles() throws Exception {
        MapBytes bytes = new MapBytes();
        FakeSecrets secrets = new FakeSecrets();
        bytes.map.put("schema", "4");
        bytes.map.put("provider_ids", "p1");
        bytes.map.put("provider.p1.preset", "OpenRouter");
        bytes.map.put("provider.p1.base", "https://openrouter.ai/api/v1");
        bytes.map.put("profile_ids", "f1");
        bytes.map.put("profile.f1.name", "Work");
        bytes.map.put("profile.f1.provider", "p1");
        bytes.map.put("profile.f1.model", "m");
        bytes.map.put("profile.f1.thinking", "medium");
        bytes.map.put("active_profile", "f1");
        Store.Legacy legacy = new Store.Legacy(true, "OpenRouter", "https://openrouter.ai/api/v1",
            "openai/gpt-4.1-mini", "sk-legacy", false);
        Store store = Store.load(bytes, secrets, legacy);
        equal(1, bytes.commits, "schema 4 upgrade commits once");
        equal("6", bytes.get("schema", ""), "schema 4 upgraded to 6");
        equal(1, store.providers.size(), "schema 4 provider kept, legacy not re-migrated");
        equal("openrouter", store.providers.get(0).id, "existing OpenRouter provider becomes the built-in id");
        equal("medium", store.findProfile("f1").thinking, "schema 4 keeps a later choice of medium");
        check(!store.findProfile("f1").routeSimpleCommands, "routing starts off after schema 4 upgrade");
        equal("", store.decisionModel, "decision model starts unset");
        equal("", store.extractionModel, "extraction model starts unset");
        Store again = Store.load(bytes, secrets, legacy);
        equal(1, bytes.commits, "reload after schema 4 upgrade writes nothing");
        equal("Work", again.findProfile("f1").name, "schema 4 profile survives reload");
    }

    static void routingSettingsAndProfileFlag() throws Exception {
        MapBytes bytes = new MapBytes();
        FakeSecrets secrets = new FakeSecrets();
        Store store = Store.load(bytes, secrets, null);
        equal("", store.decisionProviderId, "decision provider empty by default");
        equal("", store.decisionModel, "decision model empty by default");
        equal("", store.extractionProviderId, "extraction provider empty by default");
        equal("", store.extractionModel, "extraction model empty by default");
        check(store.decisionProvider() == null && store.extractionProvider() == null, "no routing providers by default");
        Store.Provider provider = store.addProvider("OpenRouter", "https://openrouter.ai/api/v1", "sk-key");
        Store.Provider other = store.addProvider("Custom", "https://example.com/v1", "sk-other");
        Store.Profile profile = store.addProfile("Work", "", provider.id, "m", "low");
        check(!profile.routeSimpleCommands, "routing is off on a new profile");

        int before = bytes.commits;
        store.setDecisionModel(provider.id, " google/gemini-decision-2 ");
        equal(before + 1, bytes.commits, "setting decision model is one commit");
        equal(provider.id, store.decisionProviderId, "decision provider saved");
        equal("google/gemini-decision-2", store.decisionModel, "decision model trimmed");
        check(store.decisionProvider() == provider, "decision provider resolved");
        equal("google/gemini-decision-2", bytes.map.get("decision_model"), "model id stored");
        check(!bytes.map.toString().contains("sk-key"), "provider key never stored with routing settings");
        before = bytes.commits;
        store.setDecisionModel(provider.id, "google/gemini-decision-2");
        equal(before, bytes.commits, "same decision model writes nothing");
        before = bytes.commits;
        store.setExtractionModel(other.id, "cloudflare/clairic");
        equal(before + 1, bytes.commits, "setting extraction model is one commit");
        equal(other.id, store.extractionProviderId, "extraction uses its own provider");
        equal("cloudflare/clairic", store.extractionModel, "extraction model saved");

        Store reloaded = Store.load(bytes, secrets, null);
        equal(provider.id, reloaded.decisionProviderId, "decision provider reloads");
        equal("google/gemini-decision-2", reloaded.decisionModel, "decision model reloads");
        equal(other.id, reloaded.extractionProviderId, "extraction provider reloads");
        equal("cloudflare/clairic", reloaded.extractionModel, "extraction model reloads");

        boolean rejected = false;
        try { reloaded.setDecisionModel("missing", "m"); } catch (IllegalArgumentException expected) { rejected = true; }
        check(rejected, "decision model needs an existing provider");
        rejected = false;
        try { reloaded.setDecisionModel(provider.id, "bad\nmodel"); } catch (IllegalArgumentException expected) { rejected = true; }
        check(rejected, "decision model id validated");
        equal(provider.id, reloaded.decisionProviderId, "rejected update leaves old decision provider");
        before = bytes.commits;
        reloaded.setDecisionModel(provider.id, "");
        equal(before + 1, bytes.commits, "clearing decision model is one commit");
        equal("", reloaded.decisionProviderId, "clearing model clears provider");
        equal("", reloaded.decisionModel, "clearing model clears model");
        check(!bytes.map.containsKey("decision_provider") && !bytes.map.containsKey("decision_model"), "cleared decision keys removed");
        equal(other.id, Store.load(bytes, secrets, null).extractionProviderId, "other routing model untouched");

        before = bytes.commits;
        store.setRouteSimpleCommands(profile.id, true);
        equal(before + 1, bytes.commits, "turning route simple commands on is one commit");
        check(profile.routeSimpleCommands, "flag updated");
        equal("1", bytes.map.get("profile." + profile.id + ".route_commands"), "flag stored");
        before = bytes.commits;
        store.setRouteSimpleCommands(profile.id, true);
        equal(before, bytes.commits, "same routing flag writes nothing");
        Store after = Store.load(bytes, secrets, null);
        check(after.findProfile(profile.id).routeSimpleCommands, "routing flag reloads");
        after.updateProfile(profile.id, "Renamed", "", provider.id, "m2", "high");
        check(after.findProfile(profile.id).routeSimpleCommands, "profile update keeps routing flag");
        check(Store.load(bytes, secrets, null).findProfile(profile.id).routeSimpleCommands, "routing flag survives update reload");
        after.removeProfile(profile.id);
        check(!bytes.map.containsKey("profile." + profile.id + ".route_commands"), "deleting removes routing flag key");
        Store.Profile restored = after.restoreProfile(profile.id, "Renamed", "", provider.id, "m2", "high",
            Voice.MODE_TEXT, "", Voice.DEFAULT_LANGUAGE, true);
        check(restored.routeSimpleCommands, "restore brings routing flag back");
        check(Store.load(bytes, secrets, null).findProfile(profile.id).routeSimpleCommands, "restored routing flag reloads");
        rejected = false;
        try { store.setRouteSimpleCommands("missing", true); } catch (IllegalArgumentException expected) { rejected = true; }
        check(rejected, "route flag needs an existing profile");

        equal(Store.ROUTE_SPEAK, store.findProfile(profile.id).routeVoice, "routed voice defaults to speaking");
        before = bytes.commits;
        store.setRouteVoice(profile.id, "chime");
        equal(before + 1, bytes.commits, "changing routed voice is one commit");
        equal(Store.ROUTE_CHIME, store.findProfile(profile.id).routeVoice, "routed voice saved");
        equal(Store.ROUTE_CHIME, Store.load(bytes, secrets, null).findProfile(profile.id).routeVoice, "routed voice reloads");
        store.setRouteVoice(profile.id, "nonsense");
        equal(Store.ROUTE_SPEAK, store.findProfile(profile.id).routeVoice, "unknown routed voice falls back to speak");
        after = Store.load(bytes, secrets, null);
        after.updateProfile(profile.id, "Renamed", "", provider.id, "m2", "high");
        equal(Store.ROUTE_SPEAK, after.findProfile(profile.id).routeVoice, "profile update keeps routed voice");
        after.removeProfile(profile.id);
        check(!bytes.map.containsKey("profile." + profile.id + ".route_voice"), "deleting removes routed voice key");
        Store.Profile restored2 = after.restoreProfile(profile.id, "Renamed", "", provider.id, "m2", "high",
            Voice.MODE_TEXT, "", Voice.DEFAULT_LANGUAGE, false, Store.ROUTE_SILENCE);
        equal(Store.ROUTE_SILENCE, restored2.routeVoice, "restore brings routed voice back");
        equal(Store.ROUTE_SILENCE, Store.load(bytes, secrets, null).findProfile(profile.id).routeVoice, "restored routed voice reloads");
    }

    static void homeAssistantServerSetting() throws Exception {
        MapBytes bytes = new MapBytes();
        FakeSecrets secrets = new FakeSecrets();
        Store store = Store.load(bytes, secrets, null);
        equal("", store.homeAssistantServerId, "no Home Assistant server by default");
        check(store.homeAssistantServer() == null, "no Home Assistant server resolved by default");
        Store.Provider provider = store.addProvider("Custom", "https://api.example.com/v1", "k");
        store.addProfile("P", "", provider.id, "m", "off");
        McpServers.Server ha = store.addServer("home-assistant", "https://ha/mcp", Collections.<String,String>emptyMap());
        McpServers.Server other = store.addServer("other", "https://other/mcp", Collections.<String,String>emptyMap());
        int before = bytes.commits;
        store.setHomeAssistantServer(ha.id);
        equal(before + 1, bytes.commits, "picking Home Assistant is one commit");
        equal(ha.id, store.homeAssistantServerId, "id saved");
        check(store.homeAssistantServer() == ha, "server resolved");
        before = bytes.commits;
        store.setHomeAssistantServer(ha.id);
        equal(before, bytes.commits, "same Home Assistant server writes nothing");
        Store again = Store.load(bytes, secrets, null);
        equal(ha.id, again.homeAssistantServerId, "Home Assistant server reloads");
        boolean rejected = false;
        try { again.setHomeAssistantServer("missing"); } catch (IllegalArgumentException expected) { rejected = true; }
        check(rejected, "Home Assistant must be an existing server");
        again.removeServer(ha.id);
        equal("", again.homeAssistantServerId, "deleting it clears the setting");
        check(!bytes.map.containsKey("routing_ha_server"), "deleting removes the setting key");
        again.setHomeAssistantServer(other.id);
        before = bytes.commits;
        again.setHomeAssistantServer("");
        equal(before + 1, bytes.commits, "clearing is one commit");
        check(!bytes.map.containsKey("routing_ha_server"), "cleared setting key removed");
        // A stored id whose server no longer exists is ignored on load.
        bytes.map.put("routing_ha_server", "gone");
        equal("", Store.load(bytes, secrets, null).homeAssistantServerId, "stale id ignored on load");
    }


    static void providerFieldsAndCredentialRecords() throws Exception {
        MapBytes bytes = new MapBytes();
        FakeSecrets secrets = new FakeSecrets();
        Store store = Store.load(bytes, secrets, null);
        int before = bytes.commits;
        LinkedHashMap<String,String> fields = new LinkedHashMap<>();
        fields.put("endpoint", "https://res.openai.azure.com");
        Store.Provider p = store.addBuiltInProvider("azure", "Azure", "sk-azure", fields);
        equal(before + 1, bytes.commits, "adding a built-in provider with fields is one commit");
        equal("azure", p.id, "built-in id is the engine provider id");
        equal("Azure", p.name, "display name saved");
        equal("https://res.openai.azure.com", p.fields.get("endpoint"), "extra field saved");
        equal("api_key", p.authType, "credential type ready for login");
        equal("Azure", p.label(), "built-in label is its name");
        check(!bytes.map.toString().contains("sk-azure"), "key is not plain in storage");
        check(!bytes.map.toString().contains("res.openai.azure.com"), "extra field is not plain in storage");
        check(bytes.map.containsKey("provider.azure.fields_iv") && bytes.map.containsKey("provider.azure.fields_data"),
            "extra fields are encrypted in the credential record");
        Store reloaded = Store.load(bytes, secrets, null);
        equal("sk-azure", reloaded.findProvider("azure").key, "key reloads");
        equal("https://res.openai.azure.com", reloaded.findProvider("azure").fields.get("endpoint"), "extra field reloads");
        boolean dup = false;
        try { reloaded.addBuiltInProvider("azure", "Azure", "k", fields); } catch (IllegalArgumentException e) { dup = true; }
        check(dup, "same built-in provider cannot be added twice");
        boolean missing = false;
        try { reloaded.addBuiltInProvider("cloudflare-ai-gateway", "Cloudflare", "k", Collections.singletonMap("account", "a")); }
        catch (IllegalArgumentException e) { missing = true; }
        check(missing, "required extra field enforced by store");
        before = bytes.commits;
        LinkedHashMap<String,String> changed = new LinkedHashMap<>();
        changed.put("endpoint", "my-azure-resource");
        reloaded.updateProvider("azure", "Azure", "", "sk-new", changed);
        equal(before + 1, bytes.commits, "updating a built-in provider is one commit");
        equal("my-azure-resource", reloaded.findProvider("azure").fields.get("endpoint"), "extra field updated");
        equal("sk-new", reloaded.findProvider("azure").key, "key updated");
        equal("my-azure-resource", Store.load(bytes, secrets, null).findProvider("azure").fields.get("endpoint"), "updated field reloads");

        Store.Provider custom = reloaded.addCustomProvider("https://example.com/v1", "k");
        Store.Provider custom2 = reloaded.addCustomProvider("https://other.example.com/v1", "k2");
        check(custom.id.equals(custom2.id) == false, "custom provider ids differ");
        check(!custom.label().equals(custom2.label()), "two unnamed custom providers are told apart by host");
        equal("example.com", custom.label(), "an unnamed custom provider shows its host");
        equal("localhost:8080", reloaded.addCustomProvider("https://localhost:8080/v1", "").label(), "the host keeps its port");
        Store.Provider named = reloaded.addCustomProvider("  Home server ", "https://home.example.com/v1", "k3");
        equal("Home server", named.label(), "a named custom provider shows its name");
        reloaded.updateProvider(named.id, null, "https://home.example.com/v2", "k3", null);
        equal("Home server", named.label(), "no name given keeps the name");
        reloaded.updateProvider(custom.id, "Office", custom.base, "k", null);
        Store named2 = Store.load(bytes, secrets, null);
        equal("Home server", named2.findProvider(named.id).label(), "the name reloads");
        equal("Office", named2.findProvider(custom.id).label(), "an existing custom provider can be named");
        reloaded.updateProvider(custom.id, "", custom.base, "k", null);
        equal("example.com", Store.load(bytes, secrets, null).findProvider(custom.id).label(), "clearing the name shows the host again");
        boolean badName = false;
        try { reloaded.updateProvider(custom.id, "a\nb", custom.base, "k", null); }
        catch (IllegalArgumentException expected) { badName = true; }
        check(badName, "a name with a line break is rejected");
    }

    static void keyEditSafety() throws Exception {
        MapBytes bytes = new MapBytes();
        FakeSecrets secrets = new FakeSecrets();
        Store store = Store.load(bytes, secrets, null);
        Store.Provider custom = store.addCustomProvider("https://example.com/v1", "sk-old");
        Map<String,String> none = Collections.emptyMap();
        equal("sk-old", Store.keyForEdit(custom, true, "", custom.base, none, false), "same Custom URL keeps saved key");
        equal("", Store.keyForEdit(custom, true, "", "https://new.example.com/v1", none, false),
            "changed Custom URL does not reuse the old key");
        equal("sk-new", Store.keyForEdit(custom, true, "sk-new", "https://new.example.com/v1", none, false),
            "changed Custom URL accepts a new key");
        equal("", Store.keyForEdit(custom, true, "", custom.base, none, true), "explicit removal clears the key");
        check(Store.dropsSavedKey(custom, true, "https://new.example.com/v1", none, "", false),
            "changed Custom URL with blank key asks before dropping the saved key");
        check(!Store.dropsSavedKey(custom, true, custom.base, none, "", false),
            "same Custom URL with blank key keeps the saved key without asking");
        check(Store.dropsSavedKey(custom, true, custom.base, none, "", true),
            "explicit removal asks before dropping the key");
        check(!Store.dropsSavedKey(custom, true, "https://new.example.com/v1", none, "sk-new", false),
            "new key replacing the old one does not ask");
        Store.Provider keyless = store.addCustomProvider("https://keyless.example.com/v1", "");
        check(!Store.dropsSavedKey(keyless, true, "https://other.example.com/v1", none, "", false),
            "keyless endpoint dropping nothing does not ask");
        check(Store.providerEndpointChanged(custom, true, "https://new.example.com/v1", none), "Custom URL change detected");
        check(!Store.providerEndpointChanged(custom, true, custom.base, none), "same Custom URL not detected as change");

        LinkedHashMap<String,String> fields = new LinkedHashMap<>();
        fields.put("endpoint", "https://a.openai.azure.com");
        Store.Provider azure = store.addBuiltInProvider("azure", "Azure", "sk-az", fields);
        equal("sk-az", Store.keyForEdit(azure, false, "", "", fields, false), "same Azure endpoint keeps saved key");
        LinkedHashMap<String,String> changed = new LinkedHashMap<>();
        changed.put("endpoint", "https://b.openai.azure.com");
        check(Store.providerEndpointChanged(azure, false, "", changed), "Azure endpoint change detected");
        boolean rejected = false;
        try { Store.keyForEdit(azure, false, "", "", changed, false); }
        catch (IllegalArgumentException expected) { rejected = true; }
        check(rejected, "changed Azure endpoint requires the key again");
        equal("sk-new", Store.keyForEdit(azure, false, "sk-new", "", changed, false), "changed Azure endpoint accepts new key");

        Store.Provider broken = new Store.Provider("broken", Store.Provider.CUSTOM, "https://broken.example.com/v1", "");
        broken.keyError = true;
        rejected = false;
        try { Store.keyForEdit(broken, true, "", broken.base, none, false); }
        catch (IllegalArgumentException expected) { rejected = true; }
        check(rejected, "unreadable saved key is not replaced by blank save");
        equal("", Store.keyForEdit(broken, true, "", broken.base, none, true), "explicit removal can clear an unreadable key");
    }

    static void upgradeSchema5DuplicatesAndRouting() {
        MapBytes bytes = new MapBytes();
        FakeSecrets secrets = new FakeSecrets();
        String k1 = secrets.encrypt("sk-one")[1];
        String k2 = secrets.encrypt("sk-two")[1];
        String k3 = secrets.encrypt("sk-three")[1];
        bytes.map.put("schema", "5");
        bytes.map.put("provider_ids", "p1,p2,p3");
        bytes.map.put("provider.p1.preset", "OpenRouter");
        bytes.map.put("provider.p1.base", "https://openrouter.ai/api/v1");
        bytes.map.put("provider.p1.key_iv", "iv1"); bytes.map.put("provider.p1.key_data", k1);
        bytes.map.put("provider.p2.preset", "OpenRouter");
        bytes.map.put("provider.p2.base", "https://openrouter.ai/api/v1");
        bytes.map.put("provider.p2.key_iv", "iv2"); bytes.map.put("provider.p2.key_data", k2);
        bytes.map.put("provider.p3.preset", "Custom");
        bytes.map.put("provider.p3.base", "https://custom.example.com/v1");
        bytes.map.put("provider.p3.key_iv", "iv3"); bytes.map.put("provider.p3.key_data", k3);
        bytes.map.put("profile_ids", "f1,f2,f3");
        bytes.map.put("profile.f1.name", "One"); bytes.map.put("profile.f1.provider", "p1"); bytes.map.put("profile.f1.model", "m1");
        bytes.map.put("profile.f2.name", "Two"); bytes.map.put("profile.f2.provider", "p2"); bytes.map.put("profile.f2.model", "m2");
        bytes.map.put("profile.f3.name", "Three"); bytes.map.put("profile.f3.provider", "p3"); bytes.map.put("profile.f3.model", "m3");
        bytes.map.put("active_profile", "f1");
        bytes.map.put("decision_provider", "p1"); bytes.map.put("decision_model", "d1");
        bytes.map.put("extraction_provider", "p2"); bytes.map.put("extraction_model", "d2");
        Store store = Store.load(bytes, secrets, null);
        equal("6", bytes.get("schema", ""), "schema 5 upgraded to 6 in one commit");
        equal(1, bytes.commits, "upgrade with duplicates and routing is one commit");
        equal(3, store.providers.size(), "every provider entry kept");
        Store.Provider first = store.findProvider("openrouter");
        check(first != null && !first.custom() && "OpenRouter".equals(first.name), "first OpenRouter entry is the built-in provider");
        equal("sk-one", first.key, "first key kept");
        Store.Provider second = store.findProvider("p2");
        check(second != null && second.custom(), "second OpenRouter entry becomes Custom");
        equal("sk-two", second.key, "second key kept");
        equal("https://openrouter.ai/api/v1", second.base, "second entry keeps a usable custom base URL");
        check(second.label().contains("openrouter.ai"), "converted Custom provider label shows its URL");
        equal("sk-three", store.findProvider("p3").key, "existing Custom key kept");
        equal("openrouter", store.findProfile("f1").providerId, "profile on first entry points to built-in id");
        equal("p2", store.findProfile("f2").providerId, "profile on duplicate entry points to Custom id");
        equal("p3", store.findProfile("f3").providerId, "profile on Custom entry unchanged");
        equal("openrouter", store.decisionProviderId, "routing provider on first entry updated");
        equal("d1", store.decisionModel, "decision model kept");
        equal("p2", store.extractionProviderId, "routing provider on duplicate entry updated to Custom");
        equal("d2", store.extractionModel, "extraction model kept");
        Store again = Store.load(bytes, secrets, null);
        equal(1, bytes.commits, "schema 6 reload writes nothing");
        equal("sk-one", again.findProvider("openrouter").key, "built-in key survives reload");
        equal("sk-two", again.findProvider("p2").key, "converted custom key survives reload");
        equal("p2", again.extractionProviderId, "routing reference survives reload");
        equal("openrouter", store.resolveProviderId("p1"), "old first provider id resolves to built-in id");
        equal("p2", store.resolveProviderId("p2"), "unchanged custom id resolves to itself");
    }

    static void upgradeEditedBaseStaysCustom() throws Exception {
        MapBytes bytes = new MapBytes();
        FakeSecrets secrets = new FakeSecrets();
        String k1 = secrets.encrypt("sk-proxy")[1];
        String k2 = secrets.encrypt("sk-real")[1];
        String k3 = secrets.encrypt("sk-go-proxy")[1];
        bytes.map.put("schema", "5");
        bytes.map.put("provider_ids", "p1,p2,p3");
        bytes.map.put("provider.p1.preset", "OpenRouter");
        bytes.map.put("provider.p1.base", "https://proxy.example.com/v1");
        bytes.map.put("provider.p1.key_iv", "iv1"); bytes.map.put("provider.p1.key_data", k1);
        bytes.map.put("provider.p2.preset", "OpenRouter");
        bytes.map.put("provider.p2.base", "https://openrouter.ai/api/v1");
        bytes.map.put("provider.p2.key_iv", "iv2"); bytes.map.put("provider.p2.key_data", k2);
        bytes.map.put("provider.p3.preset", "OpenCode Go");
        bytes.map.put("provider.p3.base", "https://go-proxy.example.com/v1");
        bytes.map.put("provider.p3.key_iv", "iv3"); bytes.map.put("provider.p3.key_data", k3);
        bytes.map.put("profile_ids", "f1,f2,f3");
        bytes.map.put("profile.f1.name", "One"); bytes.map.put("profile.f1.provider", "p1"); bytes.map.put("profile.f1.model", "m1");
        bytes.map.put("profile.f2.name", "Two"); bytes.map.put("profile.f2.provider", "p2"); bytes.map.put("profile.f2.model", "m2");
        bytes.map.put("profile.f3.name", "Three"); bytes.map.put("profile.f3.provider", "p3"); bytes.map.put("profile.f3.model", "m3");
        bytes.map.put("active_profile", "f1");
        bytes.map.put("decision_provider", "p3"); bytes.map.put("decision_model", "d3");
        bytes.map.put("extraction_provider", "p2"); bytes.map.put("extraction_model", "d2");
        Store store = Store.load(bytes, secrets, null);
        equal(1, bytes.commits, "schema 5 upgrade with edited bases is one commit");
        Store.Provider edited = store.findProvider("p1");
        check(edited != null && edited.custom(), "edited OpenRouter base stays Custom");
        equal("https://proxy.example.com/v1", edited.base, "Custom keeps the edited proxy base");
        equal("sk-proxy", edited.key, "Custom keeps the proxy key");
        equal("https://proxy.example.com/v1", edited.decisionBase(), "decision requests stay on the edited host");
        check(store.findProvider("openrouter") != null, "first entry with the default base takes the built-in id");
        Store.Provider real = store.findProvider("openrouter");
        equal("sk-real", real.key, "default-base entry keeps its own key");
        equal("https://openrouter.ai/api/v1", real.decisionBase(), "built-in entry uses OpenRouter host");
        Store.Provider goEdited = store.findProvider("p3");
        check(goEdited != null && goEdited.custom(), "edited OpenCode Go base stays Custom");
        equal("https://go-proxy.example.com/v1", goEdited.base, "edited OpenCode Go keeps its proxy base");
        equal("sk-go-proxy", goEdited.key, "edited OpenCode Go key stays with it");
        equal("p1", store.findProfile("f1").providerId, "profile on edited OpenRouter stays on p1");
        equal("openrouter", store.findProfile("f2").providerId, "profile on default OpenRouter points to built-in id");
        equal("p3", store.findProfile("f3").providerId, "profile on edited OpenCode Go stays on p3");
        equal("p3", store.decisionProviderId, "routing keeps edited provider");
        equal("openrouter", store.extractionProviderId, "routing remaps default-base provider");

        MapBytes legacyBytes = new MapBytes();
        Store.Legacy legacy = new Store.Legacy(true, "OpenRouter", "https://legacy-proxy.example.com/v1",
            "openai/gpt-4.1-mini", "sk-legacy-proxy", false);
        Store legacyStore = Store.load(legacyBytes, secrets, legacy);
        Store.Provider legacyProvider = legacyStore.providers.get(0);
        equal("legacy-p", legacyProvider.id, "legacy edited OpenRouter becomes Custom legacy-p");
        check(legacyProvider.custom(), "legacy edited OpenRouter is Custom");
        equal("https://legacy-proxy.example.com/v1", legacyProvider.base, "legacy edited base kept");
        equal("sk-legacy-proxy", legacyProvider.key, "legacy edited base key kept");
        check(legacyStore.findProvider("openrouter") == null, "no built-in provider is created for an edited base");
        equal("legacy-p", legacyStore.findProfile("legacy-f").providerId, "legacy profile points at the Custom provider");
    }

    static void upgradeAliasesRestoreProposalsAndLegacyRetry() throws Exception {
        MapBytes bytes = new MapBytes();
        FakeSecrets secrets = new FakeSecrets();
        String key = secrets.encrypt("sk-one")[1];
        bytes.map.put("schema", "5");
        bytes.map.put("provider_ids", "p1");
        bytes.map.put("provider.p1.preset", "OpenRouter");
        bytes.map.put("provider.p1.base", "https://openrouter.ai/api/v1");
        bytes.map.put("provider.p1.key_iv", "iv"); bytes.map.put("provider.p1.key_data", key);
        bytes.map.put("profile_ids", "f1");
        bytes.map.put("profile.f1.name", "One"); bytes.map.put("profile.f1.provider", "p1"); bytes.map.put("profile.f1.model", "m1");
        bytes.map.put("active_profile", "f1");
        Proposals.Proposal proposal = new Proposals.Proposal();
        proposal.id = "prop1"; proposal.reason = "Test"; proposal.time = 1;
        Proposals.Change change = new Proposals.Change();
        change.type = Proposals.CREATE_PROFILE;
        change.name = "New"; change.profile = Proposals.NEW_PREFIX + "New";
        change.systemPrompt = ""; change.provider = "p1"; change.model = "m"; change.thinking = "off";
        change.fields.addAll(Arrays.asList("name", "systemPrompt", "provider", "model", "thinking"));
        proposal.changes.add(change);
        bytes.map.put("proposal_ids", "prop1");
        bytes.map.put("proposal.prop1.data", Proposals.encode(proposal));
        Store store = Store.load(bytes, secrets, null);
        equal("openrouter", store.resolveProviderId("p1"), "old provider id alias resolves after upgrade");
        check(bytes.map.containsKey("provider_aliases"), "alias map persisted");
        Proposals.Proposal loaded = store.findProposal("prop1");
        check(loaded != null && "openrouter".equals(loaded.changes.get(0).provider), "pending proposal provider rewritten");
        check(bytes.map.get("proposal.prop1.data").contains("openrouter")
            && !bytes.map.get("proposal.prop1.data").contains("\"p1\""), "rewritten proposal persisted");
        Proposals.validateApply(store, loaded, new LinkedHashSet<>(Collections.singletonList(0)));
        Store.Profile restored = store.restoreProfile("restored-old", "Old", "", "p1", "m", "off");
        equal("openrouter", restored.providerId, "quarantined profile old provider id resolves on restore");

        MapBytes duplicate = new MapBytes();
        String k1 = secrets.encrypt("sk-real")[1];
        duplicate.map.put("schema", "5");
        duplicate.map.put("provider_ids", "p1,legacy-p");
        duplicate.map.put("provider.p1.preset", "OpenRouter");
        duplicate.map.put("provider.p1.base", "https://openrouter.ai/api/v1");
        duplicate.map.put("provider.p1.key_iv", "iv1"); duplicate.map.put("provider.p1.key_data", k1);
        duplicate.map.put("provider.legacy-p.preset", "OpenRouter");
        duplicate.map.put("provider.legacy-p.base", "https://openrouter.ai/api/v1");
        duplicate.map.put("provider.legacy-p.key_error", "1");
        duplicate.map.put("profile_ids", "f1");
        duplicate.map.put("profile.f1.name", "One"); duplicate.map.put("profile.f1.provider", "p1"); duplicate.map.put("profile.f1.model", "m1");
        duplicate.map.put("active_profile", "f1");
        Store.Legacy legacy = new Store.Legacy(true, "OpenRouter", "https://openrouter.ai/api/v1",
            "openai/gpt-4.1-mini", "sk-legacy", false);
        Store recovered = Store.load(duplicate, secrets, legacy);
        Store.Provider customDuplicate = recovered.findProvider("legacy-p");
        check(customDuplicate != null && customDuplicate.custom(), "legacy-p stays the Custom duplicate");
        equal("sk-legacy", customDuplicate.key, "legacy key retried into the duplicate provider");
        check(!customDuplicate.keyError, "legacy retry clears the duplicate provider error");
        equal("sk-real", recovered.findProvider("openrouter").key, "built-in provider keeps its own key");
    }

    static void removeProviderClearsRouting() throws Exception {
        MapBytes bytes = new MapBytes();
        FakeSecrets secrets = new FakeSecrets();
        Store store = Store.load(bytes, secrets, null);
        Store.Provider p = store.addProvider("OpenRouter", "https://openrouter.ai/api/v1", "k");
        Store.Provider custom = store.addCustomProvider("https://example.com/v1", "k2");
        store.setDecisionModel(p.id, "google/gemini-decision-2");
        store.setExtractionModel(custom.id, "cloudflare/clairic");
        boolean blocked = false;
        try { store.addProfile("P", "", p.id, "m", "off"); store.removeProvider(p.id); }
        catch (IllegalArgumentException e) { blocked = true; }
        check(blocked, "provider used by a profile cannot be removed");
        store.removeProvider(custom.id);
        equal("", store.extractionProviderId, "removing the routing provider clears it");
        equal("", store.extractionModel, "removing the routing provider clears its model");
        check(!bytes.map.containsKey("extraction_provider") && !bytes.map.containsKey("extraction_model"),
            "cleared routing keys are removed from storage");
        equal(p.id, store.decisionProviderId, "other routing setting stays");
        Store.Provider openai = store.addBuiltInProvider("openai", "OpenAI", "sk-o", Collections.<String,String>emptyMap());
        boolean forbidden = false;
        try { store.setDecisionModel(openai.id, "gpt-6-luna"); } catch (IllegalArgumentException e) { forbidden = true; }
        check(forbidden, "non-decision provider rejected");
    }

    static Store.Profile profileFor(Store store, String id) { return store.findProfile(id); }

    static void profileDefaultsAndGrantCrud() throws Exception {
        MapBytes bytes = new MapBytes();
        FakeSecrets secrets = new FakeSecrets();
        Store store = Store.load(bytes, secrets, null);
        Store.Provider provider = store.addProvider("OpenRouter", "https://openrouter.ai/api/v1", "k");
        int before = bytes.commits;
        Store.Profile profile = store.addProfile("Work", "Be brief.", provider.id, "m", "medium", Grants.defaultGrants());
        equal(before + 1, bytes.commits, "new profile and default grants are one commit");
        equal("allow", store.grantFor(profile, "read"), "reading defaults to Allow");
        equal("ask", store.grantFor(profile, "write"), "changing defaults to Ask");
        int defaultCount = (int) Arrays.stream(Grants.CATALOG).filter(t -> t.grantedByDefault).count();
        equal(defaultCount, profile.grants.size(), "default grants cover the granted-by-default tools");
        equal(defaultCount, Grants.grantedTools(profile).size(), "granted tools list covers default grants");
        check(!profile.grants.containsKey("bash"), "shell is off on a new profile until granted");
        for (PhoneTools.Tool t : PhoneTools.CATALOG) check(!profile.grants.containsKey(t.name), "a new profile has no phone tool: " + t.name);

        before = bytes.commits;
        store.setGrant(profile.id, "read", "ask");
        equal(before + 1, bytes.commits, "changing one grant is one commit");
        equal("ask", store.grantFor(profile, "read"), "grant changed to Ask");
        before = bytes.commits;
        store.setGrant(profile.id, "read", "ask");
        equal(before, bytes.commits, "setting the same grant writes nothing");
        before = bytes.commits;
        store.setGrant(profile.id, "read", "off");
        equal(before + 1, bytes.commits, "removing a grant is one commit");
        check(store.grantFor(profile, "read") == null, "removed grant is off");
        before = bytes.commits;
        store.setGrants(profile.id, new LinkedHashMap<String,String>() {{
            put("read", "allow"); put("grep", "off"); put("ls", "ask"); put("write", null);
        }});
        equal(before + 1, bytes.commits, "bulk grant changes are one commit");
        equal("allow", store.grantFor(profile, "read"), "bulk read grant saved");
        check(store.grantFor(profile, "grep") == null, "bulk off grant saved");
        equal("ask", store.grantFor(profile, "ls"), "bulk ask grant saved");
        check(store.grantFor(profile, "write") == null, "bulk null grant saved off");
        boolean bad = false;
        try { store.setGrant(profile.id, "read", "bogus"); } catch (IllegalArgumentException expected) { bad = true; }
        check(bad, "unknown grant level rejected");

        Store reloaded = Store.load(bytes, secrets, null);
        Store.Profile again = reloaded.findProfile(profile.id);
        equal("allow", reloaded.grantFor(again, "read"), "grant survives reload");
        equal("ask", reloaded.grantFor(again, "ls"), "bulk grant survives reload");
        check(reloaded.grantFor(again, "write") == null, "removed grant stays off after reload");

        // The web tools default to Ask, but a saved Allow grant stays Allow.
        store.setGrant(profile.id, "phone_web_search", "allow");
        Store webReloaded = Store.load(bytes, secrets, null);
        equal("allow", webReloaded.grantFor(webReloaded.findProfile(profile.id), "phone_web_search"),
            "saved Allow grant for a web tool survives reload");
    }

    static void rulesLifecycle() throws Exception {
        MapBytes bytes = new MapBytes();
        FakeSecrets secrets = new FakeSecrets();
        Store store = Store.load(bytes, secrets, null);
        Store.Provider provider = store.addProvider("OpenRouter", "https://openrouter.ai/api/v1", "k");
        Store.Profile profile = store.addProfile("Work", "", provider.id, "m", "medium");
        store.setGrant(profile.id, "write", "ask");
        store.setGrant(profile.id, "read", "allow");
        boolean rejected = false;
        Store.Rule firstRule = null;
        try { firstRule = store.addRule(profile.id, "write", Collections.singletonMap("path", "\"a.txt\"")); }
        catch (IllegalArgumentException expected) { rejected = true; }
        check(!rejected && firstRule != null, "rule on Ask grant accepted");
        store.deleteRule(profile.id, firstRule);
        rejected = false;
        try { store.addRule(profile.id, "read", Collections.singletonMap("path", "\"a.txt\"")); }
        catch (IllegalArgumentException expected) { rejected = true; }
        check(rejected, "rule on Allow grant rejected");
        rejected = false;
        try { store.addRule(profile.id, "write", Collections.<String,String>emptyMap()); }
        catch (IllegalArgumentException expected) { rejected = true; }
        check(rejected, "rule with no arguments rejected");

        Map<String,String> pathRule = new LinkedHashMap<>();
        pathRule.put("path", Grants.canonical("notes/a\"b\n.txt"));
        Map<String,String> other = new LinkedHashMap<>();
        other.put("body", Grants.canonical("hello"));
        Store.Rule rule = store.addRule(profile.id, "write", pathRule);
        int before = bytes.commits;
        Store.Rule duplicate = store.addRule(profile.id, "write", pathRule);
        equal(before, bytes.commits, "duplicate rule writes nothing");
        check(duplicate == rule, "duplicate rule returns the existing rule");
        store.addRule(profile.id, "write", other);
        equal(2, store.rulesFor(profile, "write").size(), "two rules stored for tool");

        Map<String,String> matching = new LinkedHashMap<>(pathRule);
        matching.put("body", Grants.canonical("unticked argument is free"));
        check(Grants.ruleMatches(rule, "write", matching), "rule matches ticked args and ignores unticked ones");
        Map<String,String> wrong = new LinkedHashMap<>(pathRule);
        wrong.put("path", Grants.canonical("notes/a\"b\n.txt2"));
        check(!Grants.ruleMatches(rule, "write", wrong), "rule rejects a different value");
        check(!Grants.ruleMatches(rule, "read", matching), "rule rejects another tool");

        before = bytes.commits;
        store.setGrant(profile.id, "write", "allow");
        equal(before + 1, bytes.commits, "switching Ask to Allow is one commit");
        equal(2, store.rulesFor(profile, "write").size(), "rules are kept on Allow");
        store.setGrant(profile.id, "write", "off");
        equal(2, Store.load(bytes, secrets, null).findProfile(profile.id).rules.size(), "rules are kept on Off");
        equal(Grants.BLOCK, Grants.check(profile, "write", matching, null).action, "a frozen rule does not allow a tool that is off");
        LinkedHashMap<String,String> levels = new LinkedHashMap<>();
        levels.put("write", "allow");
        store.setGrants(profile.id, levels);
        equal(2, store.rulesFor(profile, "write").size(), "setting several grants keeps rules too");
        store.setGrant(profile.id, "write", "ask");
        equal(Grants.ALLOW, Grants.check(profile, "write", matching, null).action, "the rule works again on Ask");
        store.deleteRules(profile.id, Collections.singletonList(new Store.Rule("write", other)));
        equal(1, store.rulesFor(profile, "write").size(), "a rule is deleted by its value");
        Store.Rule second = store.rulesFor(profile, "write").get(0);
        before = bytes.commits;
        store.deleteRule(profile.id, second);
        equal(before + 1, bytes.commits, "deleting a rule is one commit");
        check(store.rulesFor(profile, "write").isEmpty(), "rule deleted");
        Store.Rule third = store.addRule(profile.id, "write", pathRule);
        store.deleteRule(profile.id, third);
        store.addRule(profile.id, "write", pathRule);
        Store reloaded = Store.load(bytes, secrets, null);
        Store.Profile again = reloaded.findProfile(profile.id);
        equal(1, reloaded.rulesFor(again, "write").size(), "rule survives reload");
        equal(rule.tool, reloaded.rulesFor(again, "write").get(0).tool, "rule tool reloads");
        check(Grants.ruleMatches(reloaded.rulesFor(again, "write").get(0), "write", matching), "reloaded rule still matches");
        before = bytes.commits;
        store.setGrant(profile.id, "write", "off");
        equal(before + 1, bytes.commits, "turning a grant off is one commit");
        equal(1, store.rulesFor(profile, "write").size(), "rules stay when the grant is removed");
    }

    static void confirmTimeoutSetting() {
        MapBytes bytes = new MapBytes();
        FakeSecrets secrets = new FakeSecrets();
        Store store = Store.load(bytes, secrets, null);
        equal(60, store.confirmTimeoutSeconds, "default timeout is one minute");
        int before = bytes.commits;
        store.setConfirmTimeout(120);
        equal(before + 1, bytes.commits, "changing timeout is one commit");
        equal(120, store.confirmTimeoutSeconds, "timeout changed");
        before = bytes.commits;
        store.setConfirmTimeout(120);
        equal(before, bytes.commits, "same timeout writes nothing");
        Store reloaded = Store.load(bytes, secrets, null);
        equal(120, reloaded.confirmTimeoutSeconds, "timeout survives reload");
        boolean rejected = false;
        try { reloaded.setConfirmTimeout(1); } catch (IllegalArgumentException expected) { rejected = true; }
        check(rejected, "too small timeout rejected");
        rejected = false;
        try { reloaded.setConfirmTimeout(1000); } catch (IllegalArgumentException expected) { rejected = true; }
        check(rejected, "too large timeout rejected");
        MapBytes corrupt = new MapBytes();
        corrupt.map.put("schema", "3");
        corrupt.map.put("confirm_timeout", "not-a-number");
        Store fallback = Store.load(corrupt, secrets, null);
        equal(60, fallback.confirmTimeoutSeconds, "corrupt timeout falls back to default");

        check(reloaded.showThinking, "thinking is shown by default");
        reloaded.setShowThinking(false);
        check(!Store.load(bytes, secrets, null).showThinking, "hidden thinking survives reload");

        equal(Store.VOICE_HOLOGRAM, reloaded.voiceStyle, "the voice screen is a hologram by default");
        reloaded.setVoiceStyle(Store.VOICE_WAVES);
        equal(Store.VOICE_WAVES, Store.load(bytes, secrets, null).voiceStyle, "the voice screen style survives reload");
        reloaded.setVoiceStyle(Store.VOICE_HYBRID);
        equal(Store.VOICE_HYBRID, Store.load(bytes, secrets, null).voiceStyle, "the hybrid look survives reload");
        reloaded.setVoiceStyle("unknown");
        equal(Store.VOICE_HOLOGRAM, reloaded.voiceStyle, "an unknown style falls back to the hologram");
    }

    static void engineToolFlags() {
        equal(Arrays.asList("--no-tools","--no-mcp"), EngineFiles.toolArgs(Collections.<String>emptyList(), false), "no grants disables tools and MCP");
        equal(Arrays.asList("--tools","read,write","--no-mcp"), EngineFiles.toolArgs(Arrays.asList("read","write"), false), "granted tools stay allowlisted, no MCP filter added when no MCP");
        equal(Arrays.asList("--tools","read","--no-mcp"), EngineFiles.toolArgs(Arrays.asList("read","read"), false), "duplicate tool names collapse");
        equal(Arrays.asList("--tools","read"), EngineFiles.toolArgs(Arrays.asList("read"), true), "MCP profile does not pass --no-mcp");
    }

    static void catalogAndGate() {
        equal("Workspace files", Grants.CATALOG[0].area, "catalog area");
        check(Grants.tool("read") != null && !Grants.tool("read").write, "read is a reading tool");
        check(Grants.tool("write").write, "write is a changing tool");
        equal("allow", Grants.tool("read").defaultLevel(), "reading tool defaults Allow");
        equal("ask", Grants.tool("write").defaultLevel(), "changing tool defaults Ask");
        check(Grants.tool("lab_receipt") == null, "removed tool is not in catalog");
        Map<String,String> defaults = Grants.defaultGrants();
        equal((int) Arrays.stream(Grants.CATALOG).filter(t -> t.grantedByDefault).count(), defaults.size(), "default grants cover the granted-by-default tools");
        check(!defaults.containsKey("bash"), "shell starts off until granted");
        for (PhoneTools.Tool t : PhoneTools.CATALOG) check(!defaults.containsKey(t.name), "no phone tool starts granted: " + t.name);

        Store.Profile profile = new Store.Profile("p", "P", "", "prov", "m", "medium");
        Map<String,String> args = new LinkedHashMap<>();
        args.put("path", Grants.canonical("a.txt"));
        equal(Grants.BLOCK, Grants.check(profile, "write", args, new HashSet<String>()).action, "missing grant blocks");
        equal("This profile is not granted the write tool.", Grants.check(profile, "write", args, new HashSet<String>()).reason, "block reason names the tool");
        profile.grants.put("read", "allow");
        equal(Grants.ALLOW, Grants.check(profile, "read", args, new HashSet<String>()).action, "Allow grant runs");
        profile.grants.put("write", "ask");
        equal(Grants.ASK, Grants.check(profile, "write", args, new HashSet<String>()).action, "Ask grant asks");
        Set<String> session = new HashSet<>(Collections.singletonList("write"));
        equal(Grants.ALLOW, Grants.check(profile, "write", args, session).action, "session allowance runs");
        session.clear();
        profile.rules.add(new Store.Rule("write", Collections.singletonMap("path", Grants.canonical("a.txt"))));
        equal(Grants.ALLOW, Grants.check(profile, "write", args, session).action, "matching rule runs");
        args.put("path", Grants.canonical("b.txt"));
        equal(Grants.ASK, Grants.check(profile, "write", args, session).action, "changed argument asks again");
        Map<String,String> extra = new LinkedHashMap<>();
        extra.put("to", Grants.canonical("123"));
        extra.put("cc", Grants.canonical("456"));
        check(Grants.ruleMatches(new Store.Rule("send", Collections.singletonMap("to", Grants.canonical("123"))), "send", extra), "rule matches chosen arg even with extra recipients arg");
        check(!Grants.ruleMatches(new Store.Rule("send", Collections.singletonMap("to", Grants.canonical("123"))), "send", Collections.singletonMap("to", Grants.canonical("123,456"))), "extra recipients in the chosen value do not match");
        check(!Grants.ruleMatches(new Store.Rule("x", Collections.singletonMap("n", Grants.canonical(1))), "x", Collections.singletonMap("n", Grants.canonical("1"))), "string and number values do not match");
        equal("{\"a\":1,\"b\":[true,\"x\"]}", Grants.canonical(new LinkedHashMap<String,Object>() {{
            put("b", Arrays.asList(true, "x")); put("a", 1);
        }}), "canonical JSON sorts keys and preserves types");
        equal("line1line2", Grants.display(Grants.canonical("line1\nline2")), "display unquotes a string and strips controls");
        equal("line1\nline2", Grants.decode(Grants.canonical("line1\nline2")), "decode keeps exact path characters");
        equal("abc", Grants.display(Grants.canonical("a\u200Eb\u202Ec\u0007")), "display strips bidi and control characters");
        equal("abc", Grants.clipForSheet("abc"), "short sheet values are whole");
        char[] big = new char[Grants.SHEET_MAX_CHARS + 100];
        Arrays.fill(big, 'x');
        String clipped = Grants.clipForSheet(new String(big));
        check(clipped.contains("cut off") && clipped.length() < big.length, "long sheet values are cut with a note");
        equal("Runs without asking when path is “a.txt”", Grants.ruleSentence(new Store.Rule("write", Collections.singletonMap("path", Grants.canonical("a.txt")))), "rule sentence");
        equal("Every write call with path set to “a.txt” will run without asking; unticked arguments can be anything.", Grants.alwaysSentence("write", Collections.singleton("path"), Collections.singletonMap("path", Grants.canonical("a.txt"))), "always sentence");
    }
}
