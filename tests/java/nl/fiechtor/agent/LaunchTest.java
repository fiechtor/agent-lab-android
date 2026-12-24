package nl.fiechtor.agent;

import java.nio.charset.StandardCharsets;
import java.util.*;

public class LaunchTest {
    static int checks = 0;
    static void check(boolean ok, String message) {
        checks++;
        if (!ok) throw new AssertionError(message);
    }
    static void equal(Object expected, Object actual, String message) {
        check(expected == null ? actual == null : expected.equals(actual),
            message + " (expected " + expected + ", got " + actual + ")");
    }

    static final class Bytes implements Store.Bytes {
        final LinkedHashMap<String,String> map = new LinkedHashMap<>();
        public String get(String key, String def) { return map.containsKey(key) ? map.get(key) : def; }
        public void commit(Map<String,String> puts, Set<String> removals) {
            for (String k : removals) map.remove(k);
            map.putAll(puts);
        }
    }
    static final class Secrets implements Store.Secrets {
        public String[] encrypt(String value) {
            return new String[]{"iv", Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8))};
        }
        public String decrypt(String iv, String data) {
            return new String(Base64.getDecoder().decode(data), StandardCharsets.UTF_8);
        }
    }

    public static void main(String[] args) throws Exception {
        classification();
        requestSanitizing();
        resolution();
        sessionAndPromptRules();
        profileNames();
        shortcuts();
        token();
        System.out.println("LaunchTest: " + checks + " checks passed.");
    }

    static void classification() {
        equal(Launch.Source.WAKE_ROUTER, Launch.classify(true, true, true, false, true), "valid token with wake flag is Wake Router");
        equal(Launch.Source.SHORTCUT, Launch.classify(true, true, false, true, true), "valid token with shortcut flag is shortcut");
        equal(Launch.Source.NOTIFICATION, Launch.classify(true, true, false, false, false), "valid token alone is internal notification");
        equal(Launch.Source.PUBLIC, Launch.classify(true, false, true, false, true), "wrong token cannot mark wake; launch action stays public");
        equal(Launch.Source.PUBLIC, Launch.classify(false, false, false, true, true), "missing token cannot mark shortcut; launch action stays public");
        equal(Launch.Source.PUBLIC, Launch.classify(false, false, false, false, true), "public launch action needs no token");
        equal(Launch.Source.NONE, Launch.classify(false, false, false, false, false), "no launch action and no token is not a launch");
        equal(Launch.Source.NONE, Launch.classify(true, false, false, false, false), "wrong token without launch action is ignored");
    }

    static void requestSanitizing() {
        Launch.Request pub = Launch.request(Launch.Source.PUBLIC, " Work ", "  hello\nworld ", "other-id", "/tmp/session.jsonl");
        equal("Work", pub.profileName, "name trimmed");
        equal("  hello\nworld ", pub.prompt, "prompt content kept");
        equal(null, pub.profileId, "public launch cannot choose a profile id");
        equal(null, pub.sessionPath, "public launch cannot choose a session path");
        check(Launch.fillsPrompt(pub), "public prompt is filled in");
        check(!Launch.sendsPrompt(pub), "public prompt is not sent");

        Launch.Request blank = Launch.request(Launch.Source.PUBLIC, "Work", "   \n ", null, null);
        equal(null, blank.prompt, "blank prompt is absent");

        Launch.Request wake = Launch.request(Launch.Source.WAKE_ROUTER, "Work", "do it", null, "/tmp/session.jsonl");
        equal(null, wake.sessionPath, "Wake Router launch ignores a supplied session path");
        check(Launch.sendsPrompt(wake), "Wake Router prompt is sent at once");
        check(!Launch.fillsPrompt(wake), "Wake Router prompt is not only filled in");

        Launch.Request note = Launch.request(Launch.Source.NOTIFICATION, null, null, "id", "/tmp/session.jsonl");
        equal("id", note.profileId, "internal notification keeps profile id");
        equal("/tmp/session.jsonl", note.sessionPath, "internal notification keeps session path");
        check(Launch.usesExplicitSession(note), "notification opens its explicit session");
        check(!Launch.isBringForward(note), "notification with a session is not just bring-forward");
        check(Launch.isBringForward(Launch.request(Launch.Source.NOTIFICATION, null, null, null, null)), "notification without extras only brings forward");

        Launch.Request shortcut = Launch.request(Launch.Source.SHORTCUT, "Work", null, "id", "/tmp/session.jsonl");
        equal("id", shortcut.profileId, "shortcut keeps profile id");
        equal(null, shortcut.sessionPath, "shortcut ignores session path");
        check(!Launch.usesExplicitSession(shortcut), "shortcut opens last session, not explicit path");

        check(!Launch.isBringForward(Launch.request(Launch.Source.PUBLIC, null, null, null, null)), "missing public name is not a bring-forward");
    }

    static Store storeWithProfiles() throws Exception {
        Bytes bytes = new Bytes();
        Store store = Store.load(bytes, new Secrets(), null);
        Store.Provider provider = store.addProvider("OpenRouter", "https://openrouter.ai/api/v1", "sk");
        store.addProfile("Work", "", provider.id, "m1", "medium");
        store.addProfile("Other", "", provider.id, "m2", "low");
        return store;
    }

    static void resolution() throws Exception {
        Store store = storeWithProfiles();
        Store.Profile work = store.findProfileByName("Work");
        Store.Profile other = store.findProfileByName("Other");
        Store.Profile pub = Launch.resolve(store, Launch.request(Launch.Source.PUBLIC, " Work ", "p", other.id, "path"));
        equal(work.id, pub.id, "public launch resolves by name and ignores internal id");
        equal(null, Launch.resolve(store, Launch.request(Launch.Source.PUBLIC, "Missing", null, work.id, null)), "unknown public name resolves to nothing");
        equal(null, Launch.resolve(store, Launch.request(Launch.Source.PUBLIC, "   ", null, null, null)), "blank public name resolves to nothing");

        Launch.Request shortcut = Launch.request(Launch.Source.SHORTCUT, "Other", null, work.id, null);
        equal(work.id, Launch.resolve(store, shortcut).id, "trusted shortcut resolves its profile id");
        Launch.Request stale = Launch.request(Launch.Source.SHORTCUT, "Other", null, "deleted-id", null);
        equal(null, Launch.resolve(store, stale), "stale shortcut id never falls back to another profile by name");

        Launch.Request notification = Launch.request(Launch.Source.NOTIFICATION, null, null, work.id, "/tmp/s");
        equal(work.id, Launch.resolve(store, notification).id, "notification resolves by profile id");
        equal(null, Launch.resolve(store, Launch.request(Launch.Source.NOTIFICATION, "Work", null, "gone", null)), "stale notification id never resolves by name");
        equal(null, Launch.resolve(null, notification), "missing store resolves to nothing");
    }

    static void sessionAndPromptRules() throws Exception {
        check(Launch.opensNewWhenBusy(Launch.Source.WAKE_ROUTER, true), "Wake Router prompt starts a new session when last is busy");
        check(!Launch.opensNewWhenBusy(Launch.Source.WAKE_ROUTER, false), "Wake Router prompt reuses idle last session");
        check(!Launch.opensNewWhenBusy(Launch.Source.PUBLIC, true), "public launch always opens last session");
        check(!Launch.opensNewWhenBusy(Launch.Source.SHORTCUT, true), "shortcut always opens last session");
        check(!Launch.opensNewWhenBusy(Launch.Source.NOTIFICATION, true), "notification opens its explicit session");

        Store store = storeWithProfiles();
        equal(store.findProfileByName("Work").id, Launch.resolve(store, Launch.request(Launch.Source.PUBLIC, "Work", "p", null, null)).id,
            "prompt travels with the resolved profile");
    }

    static void profileNames() throws Exception {
        Bytes bytes = new Bytes();
        equal(Collections.emptyList(), Launch.profileNames(bytes), "empty store lists no names");
        Store store = Store.load(bytes, new Secrets(), null);
        Store.Provider provider = store.addProvider("OpenRouter", "https://openrouter.ai/api/v1", "sk");
        Store.Profile work = store.addProfile("Work", "", provider.id, "m1", "medium");
        store.addProfile("Other", "", provider.id, "m2", "low");
        equal(Arrays.asList("Work", "Other"), Launch.profileNames(bytes), "profile list exposes names in store order");
        store.updateProfile(work.id, "Renamed", "", provider.id, "m1", "medium");
        equal(Arrays.asList("Renamed", "Other"), Launch.profileNames(bytes), "profile list follows a rename");

        Bytes missingId = new Bytes();
        missingId.map.put("profile_ids", ",,,unknown-id,,");
        equal(Collections.singletonList("Profile"), Launch.profileNames(missingId), "missing name uses store default");
    }

    static void shortcuts() throws Exception {
        Store store = storeWithProfiles();
        Store.Profile work = store.findProfileByName("Work");
        Store.Profile other = store.findProfileByName("Other");
        equal("profile:" + work.id, Launch.shortcutId(work.id), "shortcut id is stable and based on profile id");
        store.updateProfile(other.id, "Renamed", "", store.providers.get(0).id, "m2", "low");
        equal("profile:" + other.id, Launch.shortcutId(other.id), "shortcut id survives a rename");
        equal("Renamed", store.findProfile(other.id).name, "shortcut label follows a rename");
        equal(2, Launch.shortcutProfiles(store.profiles, 5).size(), "one shortcut per profile");
        equal(2, Launch.shortcutProfiles(store.profiles, 2).size(), "limit allows all at the launcher maximum");
        equal(1, Launch.shortcutProfiles(store.profiles, 1).size(), "above the launcher limit is capped, not thrown");
        equal(0, Launch.shortcutProfiles(store.profiles, 0).size(), "zero launcher limit yields no shortcuts");
        equal(0, Launch.shortcutProfiles(null, 5).size(), "missing profiles yield no shortcuts");
        equal(1, Launch.limit(4, 1), "limit helper caps count");
        equal(4, Launch.limit(4, 10), "limit helper keeps smaller count");
        equal(0, Launch.limit(-3, 10), "limit helper handles negative count");
    }

    static void token() {
        check(Launch.tokenMatches("abcdef", "abcdef"), "matching token accepted");
        check(!Launch.tokenMatches("abcdef", "abcdeg"), "different token rejected");
        check(!Launch.tokenMatches("abcdef", null), "missing candidate token rejected");
        check(!Launch.tokenMatches(null, "abcdef"), "missing expected token rejected");
        check(!Launch.tokenMatches("", ""), "empty token rejected");
    }
}
