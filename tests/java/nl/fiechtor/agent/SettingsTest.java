package nl.fiechtor.agent;

import java.util.*;

public class SettingsTest {
    static int checks = 0;
    static void check(boolean ok, String message) {
        checks++;
        if (!ok) throw new AssertionError(message);
    }
    static void equal(Object expected, Object actual, String message) {
        check(expected == null ? actual == null : expected.equals(actual), message + " (expected " + expected + ", got " + actual + ")");
    }

    public static void main(String[] args) throws Exception {
        draftKeepsEditsAcrossRedraws();
        draftChecksEverythingBeforeSaving();
        draftStopsAtAFailedSave();
        stepsRunOneAfterAnother();
        searchAndStatus();
        System.out.println("SettingsTest: " + checks + " checks passed.");
    }

    static void draftKeepsEditsAcrossRedraws() {
        SettingsDraft draft = new SettingsDraft();
        SettingsDraft.Part part = draft.part("chat", "");
        equal("30", part.sync("timeout", "30"), "shows the stored value");
        equal(0, draft.changes(), "nothing changed");
        equal("60", part.sync("timeout", "60"), "an untouched field follows the store");
        part.set("timeout", "120");
        equal("120", part.sync("timeout", "60"), "an edit survives a redraw");
        equal(1, draft.changes(), "one change");
        check(part == draft.part("chat", ""), "the same part comes back");
        part.set("timeout", "60");
        equal(0, draft.changes(), "setting the stored value again is no change");
        part.set("grant:bash", "ask");
        equal(1, draft.changes(), "a field without a stored value counts");
        equal(Collections.singletonList("grant:bash"), part.fields("grant:"), "fields by prefix");
        part.reset("grant:bash");
        equal(0, draft.changes(), "reset");
        part.sync("ext:gone", "");
        part.set("ext:gone", "1");
        part.startSync();
        part.sync("timeout", "60");
        part.endSync();
        equal(0, draft.changes(), "a field no longer synced is dropped");
        check(part.fields("ext:").isEmpty(), "and not listed");
        draft.remove("chat", "");
        check(draft.find("chat", "") == null, "removed");
        SettingsDraft.Part gone = draft.part("p", "x");
        gone.set("name", "new");
        gone.saver = new SettingsDraft.Saver() {
            boolean gone(SettingsDraft.Part p) { return true; }
            SettingsDraft.Step save(SettingsDraft.Part p) { return null; }
        };
        draft.prune();
        equal(0, draft.changes(), "a removed record's changes are dropped");
    }

    static SettingsDraft.Saver saver(List<String> log, String bad, boolean fails) {
        return new SettingsDraft.Saver() {
            SettingsDraft.Problem check(SettingsDraft.Part part) {
                return part.get("name").equals(bad) ? new SettingsDraft.Problem("name", "Bad name.") : null;
            }
            SettingsDraft.Step save(SettingsDraft.Part part) throws Exception {
                if (fails) throw new IllegalArgumentException("No room.");
                log.add("save " + part.id);
                return done -> { log.add("step " + part.id); done.run(); };
            }
        };
    }

    static SettingsDraft.Part part(SettingsDraft draft, String id, String name, SettingsDraft.Saver saver) {
        SettingsDraft.Part part = draft.part("p", id);
        part.saver = saver;
        part.sync("name", "old");
        if (name != null) part.set("name", name);
        return part;
    }

    static void draftChecksEverythingBeforeSaving() {
        List<String> log = new ArrayList<>();
        SettingsDraft draft = new SettingsDraft();
        part(draft, "a", "new", saver(log, "bad", false));
        SettingsDraft.Part wrong = part(draft, "b", "bad", saver(log, "bad", false));
        part(draft, "c", null, saver(log, "old", false));
        SettingsDraft.Result result = draft.save();
        check(result.part == wrong, "the invalid part is named");
        equal("name", result.problem.field, "and its field");
        equal(0, log.size(), "nothing is saved");
        equal(2, draft.changes(), "the edits are kept");
        wrong.set("name", "good");
        result = draft.save();
        check(result.problem == null, "saved");
        equal(Arrays.asList("save a", "save b"), log, "unchanged parts are not saved");
        equal(0, draft.changes(), "no changes left");
        equal(2, result.steps.size(), "steps collected");
    }

    static void draftStopsAtAFailedSave() {
        List<String> log = new ArrayList<>();
        SettingsDraft draft = new SettingsDraft();
        part(draft, "a", "new", saver(log, "", false));
        SettingsDraft.Part failing = part(draft, "b", "new", saver(log, "", true));
        SettingsDraft.Result result = draft.save();
        check(result.part == failing, "the failing part");
        equal("No room.", result.problem.message, "its message");
        equal(1, draft.changes(), "only the saved part is clean");
        equal(1, result.steps.size(), "the saved part's step still runs");
    }

    static void stepsRunOneAfterAnother() {
        List<String> log = new ArrayList<>();
        List<Runnable> waiting = new ArrayList<>();
        List<SettingsDraft.Step> steps = new ArrayList<>();
        steps.add(done -> { log.add("one"); waiting.add(done); });
        steps.add(done -> { log.add("two"); done.run(); });
        SettingsDraft.run(steps, () -> log.add("after"));
        equal(Collections.singletonList("one"), log, "the second step waits");
        waiting.get(0).run();
        equal(Arrays.asList("one", "two", "after"), log, "then the rest");
    }

    static List<String> targets(List<SettingsSearch.Entry> entries) {
        List<String> out = new ArrayList<>();
        for (SettingsSearch.Entry e : entries) out.add(e.target);
        return out;
    }

    static void searchAndStatus() throws Exception {
        Store store = new Store(new StoreTest.MapBytes(), new StoreTest.FakeSecrets());
        SettingsSearch.Facts facts = new SettingsSearch.Facts();
        facts.retentionDays = 30;
        equal("No profiles yet", SettingsSearch.status(SettingsSearch.PROFILES, store, facts), "empty profiles");
        equal("No providers yet", SettingsSearch.status(SettingsSearch.PROVIDERS, store, facts), "empty providers");
        Store.Provider provider = store.addCustomProvider("Home box", "https://llm.example.com/v1", "sk-secret-key");
        Store.Profile profile = store.addProfile("Work", "prompt-text-marker", provider.id, "tiny-model", "off",
            new LinkedHashMap<>(Collections.singletonMap(Grants.BASH, Store.GRANT_ASK)), Voice.MODE_TEXT, "", "en-US");
        store.setActiveProfile(profile.id);
        store.addRule(profile.id, Grants.BASH, Collections.singletonMap("command", "echo rule-argument"));
        store.addServer("hass", "https://ha.example.com/mcp",
            Collections.singletonMap("Authorization", "Bearer header-token"));
        equal("1 profile · Work active", SettingsSearch.status(SettingsSearch.PROFILES, store, facts), "profiles");
        equal("1 provider", SettingsSearch.status(SettingsSearch.PROVIDERS, store, facts), "providers");
        equal("All files access off · deleted items kept for 30 days",
            SettingsSearch.status(SettingsSearch.FILES, store, facts), "files");
        equal("1 minute", SettingsSearch.timeoutLabel(60), "minute");

        List<SettingsSearch.Entry> index = SettingsSearch.index(store, facts);
        equal("profile:" + profile.id + "/tools", targets(SettingsSearch.search(index, "work bash")).get(0), "a grant in a profile");
        check(targets(SettingsSearch.search(index, "tiny-model")).contains("profile:" + profile.id + "/model"), "a value");
        equal("provider:" + provider.id, targets(SettingsSearch.search(index, "home box")).get(0), "title matches come first");
        check(targets(SettingsSearch.search(index, "routing")).contains("category:routing"), "a category");
        check(targets(SettingsSearch.search(index, "recognition engine")).contains("category:voice"), "recognition engine is searchable");
        check(targets(SettingsSearch.search(index, "sherpa")).contains("category:voice"), "sherpa model is searchable");
        store.setRecognitionEngine(Store.RECOGNITION_SHERPA);
        List<SettingsSearch.Entry> sherpaIndex = SettingsSearch.index(store, facts);
        equal("sherpa-onnx", SettingsSearch.search(sherpaIndex, "recognition engine").get(0).value, "recognition engine status follows the store");
        check(SettingsSearch.search(index, "  ").isEmpty(), "no query, no results");
        for (String secret : new String[]{"sk-secret", "prompt-text", "rule-argument", "header-token"})
            check(SettingsSearch.search(index, secret).isEmpty(), "not searchable: " + secret);
    }
}
