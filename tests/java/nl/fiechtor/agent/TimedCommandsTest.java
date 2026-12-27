package nl.fiechtor.agent;

import java.io.*;
import java.util.*;

public class TimedCommandsTest {
    static int checks = 0;
    static void check(boolean ok, String message) {
        checks++;
        if (!ok) throw new AssertionError(message);
    }
    static void equal(Object expected, Object actual, String message) {
        check(expected == null ? actual == null : expected.equals(actual), message + " (expected " + expected + ", got " + actual + ")");
    }

    static Map<String,Object> args(String name, int brightness) {
        LinkedHashMap<String,Object> m = new LinkedHashMap<>();
        m.put("name", name);
        m.put("domain", Collections.singletonList("light"));
        m.put("brightness", brightness);
        return m;
    }

    static TimedCommands.Entry entry(String id, String profileId, String session, long dueAt) {
        TimedCommands.Entry e = new TimedCommands.Entry();
        e.id = id;
        e.profileId = profileId;
        e.profileName = "Default";
        e.sessionPath = session;
        e.utterance = "dim the kitchen light in ten minutes";
        e.serverId = "s1";
        e.serverRevision = 2;
        e.tool = Routing.LIGHT_SET;
        e.engineTool = "mcp__home_assistant__light__HassLightSet";
        e.args = args("Kitchen light", 40);
        e.canonical.put("brightness", "40");
        e.canonical.put("domain", "[\"light\"]");
        e.canonical.put("name", "\"Kitchen light\"");
        e.display.put("brightness", "40");
        e.display.put("name", "Kitchen light");
        e.dueAt = dueAt;
        e.askConfirmed = true;
        return e;
    }

    static void persistence() throws Exception {
        File dir = Files.tempDir();
        File file = new File(dir, "timed-commands.json");
        long due = 1_800_000_000_000L;
        TimedCommands store = new TimedCommands(file);
        store.add(entry("e1", "p1", "/sessions/a", due));
        store.add(entry("e2", "p2", "/sessions/b", due + 1000));
        check(file.isFile(), "schedule written");

        TimedCommands reloaded = new TimedCommands(file);
        equal(2, reloaded.entries().size(), "entries survive reload");
        TimedCommands.Entry first = reloaded.find("e1");
        equal("dim the kitchen light in ten minutes", first.utterance, "utterance survives");
        equal(due, first.dueAt, "due time survives");
        equal(2, first.serverRevision, "server revision survives");
        equal(40L, ((Number) first.args.get("brightness")).longValue(), "number survives as number");
        equal(Collections.singletonList("light"), first.args.get("domain"), "list survives");
        check(first.askConfirmed, "confirmation flag survives");
        check(!first.inFlight, "starts not in flight");

        check(reloaded.cancel("e1"), "waiting entry can be cancelled");
        equal(1, reloaded.entries().size(), "cancelled entry removed");
        check(!new TimedCommands(file).contains("e1"), "cancellation persisted");
        check(!reloaded.cancel("missing"), "missing cancel is false");

        check(reloaded.markInFlight("e2"), "can mark in flight");
        check(!reloaded.cancel("e2"), "in-flight entry cannot be cancelled");
        check(!reloaded.reschedule("e2", due + 10000), "in-flight entry cannot be rescheduled");
        check(reloaded.find("e2").inFlight, "in-flight flag set");
        reloaded.clearInFlight("e2");
        check(!reloaded.find("e2").inFlight, "in-flight flag cleared");

        TimedCommands.Entry done = reloaded.find("e2");
        check(reloaded.reschedule("e2", due + 9000), "waiting entry can be rescheduled");
        equal(due + 9000, reloaded.find("e2").dueAt, "rescheduled due time");
        equal(due + 9000, new TimedCommands(file).find("e2").dueAt, "rescheduled due time persisted");
        TimedCommands.Result result = TimedCommands.result(done, ChatModel.State.DONE.name(), "Set Kitchen light to 40%.", 5000);
        check(reloaded.complete("e2", result), "complete removes entry and records result");
        check(!reloaded.complete("e2", result), "cannot complete twice");
        equal(0, reloaded.entries().size(), "no entries left");
        equal(1, reloaded.results().size(), "result recorded");
        TimedCommands.Result saved = new TimedCommands(file).results().get(0);
        equal("Set Kitchen light to 40%.", saved.message, "result survives reload");
        equal("e2", saved.id, "result keeps id");
        check(Boolean.TRUE.equals(saved.details().get("timedResult")), "details mark timed result");

        List<TimedCommands.Result> wrong = reloaded.takeResults("p2", "/sessions/other");
        check(wrong.isEmpty(), "results match session path");
        List<TimedCommands.Result> taken = reloaded.takeResults("p2", "/sessions/b");
        equal(1, taken.size(), "result taken for matching session");
        check(new TimedCommands(file).results().isEmpty(), "taken result persisted away");

        TimedCommands.Entry byId = entry("e3", "p2", "/sessions/other", 6000);
        byId.sessionId = "session-7";
        reloaded.add(byId);
        reloaded.complete("e3", TimedCommands.result(byId, ChatModel.State.FAILED.name(), "may have run", 7000, true, false));
        TimedCommands.Result unknown = new TimedCommands(file).results().get(0);
        check(unknown.maybeHappened && !unknown.partial, "maybe-happened result flag survives reload");
        check(!unknown.progressed(), "maybe-happened result has not progressed");
        equal(1, reloaded.takeResults("p2", "/different", "session-7").size(), "result matches by session id");
        check(new TimedCommands(file).results().isEmpty(), "session-id match persisted away");
        TimedCommands.Entry partialEntry = entry("e4", "p3", "/sessions/partial", 8000);
        reloaded.add(partialEntry);
        reloaded.complete("e4", TimedCommands.result(partialEntry, ChatModel.State.FAILED.name(), "partial", 9000, false, true));
        TimedCommands.Result savedPartial = new TimedCommands(file).results().get(0);
        check(savedPartial.partial && savedPartial.progressed(), "partial result flag survives reload");
        Files.delete(dir);
    }

    static void profileCancel() throws Exception {
        File dir = Files.tempDir();
        File file = new File(dir, "timed-commands.json");
        TimedCommands store = new TimedCommands(file);
        store.add(entry("e1", "p1", "/s", 1000));
        store.add(entry("e2", "p2", "/s", 2000));
        store.complete("e2", null);
        TimedCommands.Entry e3 = entry("e3", "p1", "/s", 3000);
        store.add(e3);
        store.complete("e3", TimedCommands.result(e3, ChatModel.State.DONE.name(), "done", 4000));
        List<TimedCommands.Entry> removed = store.cancelProfile("p1");
        equal(1, removed.size(), "one waiting entry removed with profile");
        equal("e1", removed.get(0).id, "removed entry id");
        equal(0, store.entries().size(), "all p1 entries gone");
        equal(0, store.results().size(), "all p1 results gone");
        Files.delete(dir);
    }

    static void window() throws Exception {
        File dir = Files.tempDir();
        TimedCommands store = new TimedCommands(new File(dir, "schedule.json"));
        long due = 10_000_000L;
        TimedCommands.Entry e = entry("e1", "p1", "/s", due);
        store.add(e);
        check(!TimedCommands.expired(e, due), "not expired at due");
        check(!TimedCommands.expired(e, due + TimedCommands.WINDOW_MS), "not expired at exactly two minutes");
        check(TimedCommands.expired(e, due + TimedCommands.WINDOW_MS + 1), "expired just after two minutes");
        equal(due + TimedCommands.WINDOW_MS, TimedCommands.deadline(e), "deadline is due plus window");

        List<TimedCommands.Result> made = store.reconcile(due + TimedCommands.WINDOW_MS, Collections.<String>emptySet());
        check(made.isEmpty(), "entry exactly two minutes late stays");
        equal(1, store.entries().size(), "entry remains armed");

        made = store.reconcile(due + TimedCommands.WINDOW_MS + 1, Collections.<String>emptySet());
        equal(1, made.size(), "entry more than two minutes late is reported");
        check(made.get(0).message.contains("overdue"), "late result says overdue");
        equal(ChatModel.State.NOT_RUN.name(), made.get(0).state, "late entry not run");
        equal(0, store.entries().size(), "late entry removed");
        equal(1, store.results().size(), "late result kept for the session");

        TimedCommands.Entry flight = entry("e2", "p1", "/s", due + 500_000);
        store.add(flight);
        store.markInFlight("e2");
        made = store.reconcile(due + 600_000, Collections.singleton("e2"));
        check(made.isEmpty(), "an active in-flight entry is left alone");
        check(store.contains("e2"), "active entry stays");
        made = store.reconcile(due + 600_000, Collections.<String>emptySet());
        equal(1, made.size(), "interrupted entry is reported");
        equal(ChatModel.State.UNKNOWN.name(), made.get(0).state, "interrupted entry outcome is unknown");
        check(made.get(0).maybeHappened && !made.get(0).partial, "interrupted entry may have happened");
        check(made.get(0).message.startsWith("Outcome unknown:") && made.get(0).message.contains("may have run")
            && made.get(0).message.contains("was not run again"), "interrupted result wording");
        check(!store.contains("e2"), "interrupted entry is not run again");

        TimedCommands.Entry waiting = entry("e3", "p1", "/s", due + 700_000);
        store.add(waiting);
        TimedCommands.Entry running = entry("e4", "p1", "/s", due + 800_000);
        store.add(running);
        store.markInFlight("e4");
        made = store.accessMissing(due + 750_000, Collections.singleton("e4"));
        equal(1, made.size(), "access-missing reports waiting entry");
        equal("e3", made.get(0).id, "access-missing entry id");
        equal(ChatModel.State.NOT_RUN.name(), made.get(0).state, "access-missing entry is not run");
        check(made.get(0).message.contains("Alarms & reminders access is missing")
            && made.get(0).message.contains("Settings > Routing"), "access-missing message names access and fix");
        check(!store.contains("e3"), "access-missing waiting entry removed");
        check(store.contains("e4"), "access-missing leaves in-flight entry");
        Files.delete(dir);
    }

    static void undoWording() throws Exception {
        File dir = Files.tempDir();
        File file = new File(dir, "timed-commands.json");
        TimedCommands store = new TimedCommands(file);
        long now = 1_800_000_000_000L;
        TimedCommands.Entry undo = entry("u1", "p1", "/s", now + 300_000);
        undo.undo = true;
        undo.tool = Routing.TURN_OFF;
        undo.engineTool = "mcp__home_assistant__intent__HassTurnOff";
        undo.utterance = "turn on the kitchen light for 5 minutes";
        store.add(undo);
        check(store.find("u1").undo, "undo flag persists");
        List<TimedCommands.Result> made = store.accessMissing(now, Collections.<String>emptySet());
        equal(1, made.size(), "undo access-missing reported");
        TimedCommands.Result r = made.get(0);
        check(r.undo, "undo flag kept on result");
        check(r.message.contains("switch it back by hand"), "undo access-missing says switch it back by hand: " + r.message);
        check(!r.message.contains("schedule the command again"), "undo access-missing does not say schedule again");
        TimedCommands.Entry unknown = entry("u2", "p1", "/s", now + 400_000);
        unknown.undo = true;
        store.add(unknown);
        TimedCommands.Result unknownResult = TimedCommands.result(unknown, ChatModel.State.UNKNOWN.name(),
            "Outcome unknown: the scheduled command may have run.", now, true, false);
        check(unknownResult.message.contains("by hand"), "unknown undo also says switch it back by hand");
        TimedCommands.Result saved = new TimedCommands(file).results().get(0);
        check(saved.undo && saved.message.contains("switch it back by hand"), "undo result wording survives reload");
        Files.delete(dir);
    }

    static void wording() {
        java.time.ZoneId utc = java.time.ZoneId.of("UTC");
        long now = java.time.ZonedDateTime.of(2026, 12, 26, 20, 0, 0, 0, utc).toInstant().toEpochMilli();
        long laterToday = java.time.ZonedDateTime.of(2026, 12, 26, 23, 30, 0, 0, utc).toInstant().toEpochMilli();
        long tomorrowMorning = java.time.ZonedDateTime.of(2026, 12, 27, 7, 5, 0, 0, utc).toInstant().toEpochMilli();
        equal("at 23:30", TimedCommands.at(laterToday, now, utc), "today keeps clock wording");
        equal("23:30", TimedCommands.forTime(laterToday, now, utc), "today for-time keeps clock");
        equal("tomorrow at 07:05", TimedCommands.at(tomorrowMorning, now, utc), "tomorrow time says tomorrow");
        equal("tomorrow at 07:05", TimedCommands.forTime(tomorrowMorning, now, utc), "tomorrow for-time says tomorrow");
        check(!TimedCommands.tomorrow(laterToday, now, utc), "today is not tomorrow");
        check(TimedCommands.tomorrow(tomorrowMorning, now, utc), "next calendar day is tomorrow");
    }

    static void grants() {
        Store.Profile p = new Store.Profile("p", "P", "", "prov", "m", "off");
        p.grants.put("allow_tool", Store.GRANT_ALLOW);
        p.grants.put("ask_tool", Store.GRANT_ASK);
        equal(null, TimedCommands.checkGrant(p, "allow_tool", false), "Allow needs no confirmation");
        equal(null, TimedCommands.checkGrant(p, "ask_tool", true), "confirmed Ask may run");
        check(TimedCommands.checkGrant(p, "ask_tool", false) != null, "unconfirmed Ask stops");
        check(TimedCommands.checkGrant(p, "off_tool", true) != null, "removed grant stops");
        check(TimedCommands.checkGrant(null, "allow_tool", true) != null, "deleted profile stops");
        p.grants.put("ask_tool", Store.GRANT_ALLOW);
        equal(null, TimedCommands.checkGrant(p, "ask_tool", false), "Ask changed to Allow may run");
        p.grants.put("allow_tool", Store.GRANT_ASK);
        check(TimedCommands.checkGrant(p, "allow_tool", false) != null, "Allow changed to Ask needs confirmation");
    }

    static final class Files {
        static File tempDir() throws IOException {
            File dir = java.nio.file.Files.createTempDirectory("agentlab-timed-test").toFile();
            return dir;
        }
        static void delete(File dir) {
            if (dir == null) return;
            File[] files = dir.listFiles();
            if (files != null) for (File f : files) delete(f);
            dir.delete();
        }
    }

    static void restrictedPersistence() throws Exception {
        File dir = Files.tempDir();
        File file = new File(dir, "timed-commands.json");
        try {
            TimedCommands store = new TimedCommands(file);
            TimedCommands.Entry e = entry("r1", "p1", "/sessions/private", 1_900_000_000_000L);
            e.restricted = true;
            e.utterance = "turn on the private gate";
            e.sessionId = "session-private";
            e.speaker = WakeGuard.Speaker.NOT_TRAINED;
            store.add(e);
            TimedCommands.Entry saved = store.find("r1");
            equal("", saved.utterance, "restricted entry hides utterance in memory");
            equal("", saved.sessionPath, "restricted entry hides session path in memory");
            equal("", saved.sessionId, "restricted entry hides session id in memory");
            equal(WakeGuard.Speaker.NOT_TRAINED, saved.speaker, "restricted entry keeps speaker state");
            String raw = new String(java.nio.file.Files.readAllBytes(file.toPath()), java.nio.charset.StandardCharsets.UTF_8);
            check(!raw.contains("private gate") && !raw.contains("/sessions/private") && !raw.contains("session-private"),
                "restricted entry metadata is absent from disk");
            check(raw.contains("NOT_TRAINED"), "restricted entry speaker state is written");
            TimedCommands reloaded = new TimedCommands(file);
            equal("", reloaded.find("r1").utterance, "restricted entry utterance stays absent after reload");
            equal(WakeGuard.Speaker.NOT_TRAINED, reloaded.find("r1").speaker, "restricted speaker state reloads");

            TimedCommands.Result result = TimedCommands.result(saved, ChatModel.State.DONE.name(), "turned on", 5000);
            check(result.restricted, "restricted result flag");
            equal(WakeGuard.Speaker.NOT_TRAINED, result.speaker, "restricted result carries speaker state");
            equal("", result.utterance, "restricted result has no utterance");
            check(store.complete("r1", result), "restricted entry completes");
            check(store.results().isEmpty(), "restricted result is not stored");
            TimedCommands after = new TimedCommands(file);
            equal(0, after.entries().size(), "restricted entry removed");
            equal(0, after.results().size(), "no restricted result persisted");

            TimedCommands.Entry interrupted = entry("r2", "p1", "/sessions/private2", 2_000_000_000_000L);
            interrupted.restricted = true;
            interrupted.utterance = "hidden";
            interrupted.speaker = WakeGuard.Speaker.MATCH;
            store.add(interrupted);
            store.markInFlight("r2");
            List<TimedCommands.Result> made = store.reconcile(2_000_000_000_000L + 1000, Collections.<String>emptySet());
            equal(1, made.size(), "restricted interrupted entry reports feedback");
            check(made.get(0).restricted && made.get(0).speaker == WakeGuard.Speaker.MATCH, "restricted feedback keeps speaker state");
            equal("", made.get(0).utterance, "restricted feedback has no utterance");
            check(store.results().isEmpty(), "restricted interrupted result is not persisted");
            equal(0, new TimedCommands(file).results().size(), "restricted interrupted result stays unpersisted");

            TimedCommands.Entry missing = entry("r3", "p1", "/sessions/private3", 2_100_000_000_000L);
            missing.restricted = true;
            missing.utterance = "hidden";
            missing.speaker = WakeGuard.Speaker.NOT_TRAINED;
            store.add(missing);
            made = store.accessMissing(2_099_000_000_000L, Collections.<String>emptySet());
            equal(1, made.size(), "restricted access-missing result produced for feedback");
            check(made.get(0).restricted && made.get(0).speaker == WakeGuard.Speaker.NOT_TRAINED, "access-missing warning state kept");
            check(store.results().isEmpty(), "access-missing restricted result not persisted");
        } finally {
            Files.delete(dir);
        }
    }

    static void wakeLinks() throws Exception {
        java.nio.file.Path dir = java.nio.file.Files.createTempDirectory("timed-links");
        File file = dir.resolve("timed.json").toFile();
        try {
            TimedCommands store = new TimedCommands(file);
            for (String id : new String[]{"kept", "dropped", "closed"}) {
                TimedCommands.Entry e = entry(id, "p1", "", 1000L);
                e.sessionId = ""; e.utterance = "";
                e.restricted = "closed".equals(id);
                store.add(e);
            }
            store.attach("kept", "/sessions/a", "s1", "turn on the lamp for 5 minutes");
            store.attach("closed", "/sessions/a", "s1", "turn on the gate");
            store.attach("missing", "/sessions/a", "s1", "nothing");
            TimedCommands again = new TimedCommands(file);
            equal("turn on the lamp for 5 minutes", again.find("kept").utterance, "an unrestricted wake command is linked at its end");
            equal("/sessions/a", again.find("kept").sessionPath, "with its session");
            equal("", again.find("closed").utterance, "a restricted entry is never linked");
            store.complete("kept", TimedCommands.result(store.find("kept"), ChatModel.State.DONE.name(), "ok", 2000L));
            store.complete("dropped", TimedCommands.result(store.find("dropped"), ChatModel.State.DONE.name(), "ok", 2000L));
            equal(1, store.results().size(), "an entry of a command that became restricted leaves no result for a chat");
            check(store.takeResults("p1", "", "").isEmpty(), "nor for a new session without a path");
            equal(1, store.takeResults("p1", "/sessions/a", "s1").size(), "the linked result reaches its session");
        } finally {
            java.nio.file.Files.deleteIfExists(file.toPath()); java.nio.file.Files.delete(dir);
        }
    }

    public static void main(String[] args) throws Exception {
        wakeLinks();
        persistence();
        profileCancel();
        window();
        undoWording();
        restrictedPersistence();
        wording();
        grants();
        System.out.println("TimedCommandsTest passed " + checks + " checks.");
    }
}
