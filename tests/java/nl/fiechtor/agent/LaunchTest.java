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
        wakeWiring();
        replayPolicy();
        pendingQueue();
        System.out.println("LaunchTest: " + checks + " checks passed.");
    }

    static void classification() {
        equal(Launch.Source.WAKE, Launch.classify(true, true, true, false, true), "valid token with wake flag is internal wake");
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

        Launch.Request wake = Launch.request(Launch.Source.WAKE, "Work", "do it", null, "/tmp/session.jsonl");
        equal(null, wake.sessionPath, "internal wake launch ignores a supplied session path");
        check(Launch.sendsPrompt(wake), "internal wake prompt is sent at once");
        check(!Launch.fillsPrompt(wake), "internal wake prompt is not only filled in");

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
        check(Launch.opensNewWhenBusy(Launch.Source.WAKE, true), "internal wake prompt starts a new session when last is busy");
        check(!Launch.opensNewWhenBusy(Launch.Source.WAKE, false), "internal wake prompt reuses idle last session");
        check(!Launch.opensNewWhenBusy(Launch.Source.PUBLIC, true), "public launch always opens last session");
        check(!Launch.opensNewWhenBusy(Launch.Source.SHORTCUT, true), "shortcut always opens last session");
        check(!Launch.opensNewWhenBusy(Launch.Source.NOTIFICATION, true), "notification opens its explicit session");

        equal(Launch.Delivery.WAIT, Launch.delivery(false, true, false, false), "prompt waits for the engine");
        equal(Launch.Delivery.WAIT, Launch.delivery(false, true, false, true), "prompt waits for readiness after history");
        equal(Launch.Delivery.WAIT, Launch.delivery(false, false, true, false), "prompt waits for the history");
        equal(Launch.Delivery.SEND, Launch.delivery(false, false, true, true), "prompt is sent with engine and history ready");
        equal(Launch.Delivery.FILL, Launch.delivery(false, false, false, false), "failed start keeps the prompt in the box");
        equal(Launch.Delivery.FILL, Launch.delivery(true, false, true, true), "closed session keeps the prompt in the box");

        Store store = storeWithProfiles();
        equal(store.findProfileByName("Work").id, Launch.resolve(store, Launch.request(Launch.Source.PUBLIC, "Work", "p", null, null)).id,
            "prompt travels with the resolved profile");
    }

    static void wakeWiring() {
        equal(Launch.Intake.PROCESS, Launch.intake(Launch.Source.WAKE, true, false),
            "locked internal wake is processed immediately, never queued");
        equal(Launch.Intake.QUEUE, Launch.intake(Launch.Source.PUBLIC, true, false),
            "locked public launch is queued");
        equal(Launch.Intake.REFUSE, Launch.intake(Launch.Source.WAKE, false, true),
            "saved/history wake intent is refused, not replayed");
        equal(Launch.Intake.REFUSE, Launch.intake(Launch.Source.PUBLIC, true, true),
            "saved history public launch is refused");
        equal(Launch.Intake.PROCESS, Launch.intake(Launch.Source.SHORTCUT, false, false),
            "unlocked shortcut is processed");
        equal(Launch.Intake.PROCESS, Launch.intake(Launch.Source.WAKE, false, false),
            "unlocked internal wake goes through wakeCommand launch-flow decision");

        equal(Launch.WakeDelivery.WAIT, Launch.wakeDelivery(false, true, false, false, true),
            "locked wake prompt waits for its engine");
        equal(Launch.WakeDelivery.RESTRICTED, Launch.wakeDelivery(false, false, true, true, true),
            "locked wake prompt takes restricted path at delivery");
        equal(Launch.WakeDelivery.RESTRICTED, Launch.wakeDelivery(true, false, false, false, true),
            "failed engine restricted wake prompt is refused, never filled or sent");
        equal(Launch.WakeDelivery.SEND, Launch.wakeDelivery(false, false, true, true, false),
            "unlocked wake prompt uses launch flow");
        equal(Launch.WakeDelivery.FILL, Launch.wakeDelivery(true, false, false, false, false),
            "unrestricted failed session fills prompt as before");
        equal(WakeGuard.Speaker.MATCH, Launch.wakeSpeaker(Launch.WAKE_SPEAKER_MATCH), "match speaker extra parsed");
        equal(WakeGuard.Speaker.NOT_TRAINED, Launch.wakeSpeaker(Launch.WAKE_SPEAKER_NOT_TRAINED), "untrained speaker extra parsed");
        equal(WakeGuard.Speaker.MISMATCH, Launch.wakeSpeaker(Launch.WAKE_SPEAKER_MISMATCH), "mismatch speaker extra parsed");
        equal(WakeGuard.Speaker.MISMATCH, Launch.wakeSpeaker(null), "missing speaker extra is mismatch");
        equal(WakeGuard.Speaker.MISMATCH, Launch.wakeSpeaker("unknown"), "unknown speaker extra is mismatch");
        check(Launch.wakeLockedAtDetection(true, false), "locked-at-detection extra keeps detection lock");
        check(Launch.wakeLockedAtDetection(false, true), "locked receipt counts as locked at detection");
        check(!Launch.wakeLockedAtDetection(false, false), "unlocked stays unlocked");

        WakeGuard.Session unlockedGuard = WakeGuard.begin(new WakeGuard.Facts(false,
            WakeGuard.Speaker.MATCH, () -> false)).session();
        check(!Launch.pendingWakeRestricted(unlockedGuard, false),
            "unlocked pending wake guard with unlocked phone is not restricted");
        check(Launch.pendingWakeRestricted(unlockedGuard, true),
            "locked phone makes a pending wake prompt restricted");
        WakeGuard.Session restrictedGuard = WakeGuard.begin(new WakeGuard.Facts(true,
            WakeGuard.Speaker.MATCH, () -> false)).session();
        check(Launch.pendingWakeRestricted(restrictedGuard, false),
            "a restricted pending wake guard stays restricted");
        check(Launch.pendingWakeRestricted(null, false),
            "a missing pending wake guard fails closed");
    }

    static void profileNames() throws Exception {
        Bytes bytes = new Bytes();
        equal(Collections.emptyList(), Launch.profileNames(bytes), "empty store lists no names");
        Store store = Store.load(bytes, new Secrets(), null);
        Store.Provider provider = store.addProvider("OpenRouter", "https://openrouter.ai/api/v1", "sk");
        Store.Profile work = store.addProfile("Work", "", provider.id, "m1", "medium");
        store.addProfile("Other", "", provider.id, "m2", "low");
        equal(Arrays.asList("Builder", "Work", "Other"), Launch.profileNames(bytes), "profile list exposes names in store order");
        store.updateProfile(work.id, "Renamed", "", provider.id, "m1", "medium");
        equal(Arrays.asList("Builder", "Renamed", "Other"), Launch.profileNames(bytes), "profile list follows a rename");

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
        equal(3, Launch.shortcutProfiles(store.profiles, 5).size(), "one shortcut per profile including the Builder");
        equal(3, Launch.shortcutProfiles(store.profiles, 3).size(), "limit allows all at the launcher maximum");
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

    static void replayPolicy() {
        check(Launch.replayBlocked(true, false), "launch from Recents/history is not replayed");
        check(Launch.replayBlocked(false, true), "saved state marking launch processed blocks replay");
        check(Launch.replayBlocked(true, true), "history and saved state together block replay");
        check(!Launch.replayBlocked(false, false), "a fresh launch is processed");
    }

    static void pendingQueue() {
        Launch.Pending<String> q = new Launch.Pending<>();
        check(q.isEmpty(), "new queue is empty");
        q.add("first");
        q.add("second");
        q.add("third");
        q.add(null);
        equal(3, q.size(), "all locked-screen launches are kept, null ignored");
        equal(Arrays.asList("first", "second", "third"), q.snapshot(), "snapshot keeps FIFO order without draining");
        equal(3, q.size(), "snapshot does not clear the queue");
        equal("first", q.poll(), "poll returns the earliest launch");
        equal("second", q.poll(), "poll continues in order");
        equal(1, q.size(), "poll removed one entry");
        equal(Collections.singletonList("third"), q.snapshot(), "remaining launch survives earlier polls");
        q.clear();
        check(q.isEmpty(), "clear empties the queue");
        equal(null, q.poll(), "poll on empty returns null");
    }
}
