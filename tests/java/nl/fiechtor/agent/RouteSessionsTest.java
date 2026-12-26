package nl.fiechtor.agent;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;

public class RouteSessionsTest {
    static int checks = 0;
    static void check(boolean ok, String message) {
        checks++;
        if (!ok) throw new AssertionError(message);
    }
    static void equal(Object expected, Object actual, String message) {
        check(expected == null ? actual == null : expected.equals(actual), message + " (expected " + expected + ", got " + actual + ")");
    }

    static Map<String,Object> details(String utterance, String callId, String answer) {
        LinkedHashMap<String,Object> details = new LinkedHashMap<>();
        details.put("routeId", "route-" + callId);
        details.put("utterance", utterance);
        LinkedHashMap<String,Object> call = new LinkedHashMap<>();
        call.put("callId", callId);
        call.put("tool", "mcp__home_assistant__intent__HassTurnOn");
        call.put("args", Collections.singletonMap("name", "Kitchen light"));
        call.put("state", "DONE");
        call.put("output", answer);
        call.put("reason", "");
        details.put("calls", Collections.singletonList(call));
        details.put("answer", answer);
        return details;
    }


    static Map<String,Object> snapshotDetails(String utterance, String routeId, String state, String output) {
        LinkedHashMap<String,Object> details = new LinkedHashMap<>();
        details.put("routeId", routeId);
        details.put("utterance", utterance);
        LinkedHashMap<String,Object> call = new LinkedHashMap<>();
        call.put("callId", "call-" + routeId);
        call.put("tool", "mcp__home_assistant__intent__HassTurnOn");
        call.put("args", Collections.singletonMap("name", "Kitchen light"));
        call.put("state", state);
        call.put("output", output);
        call.put("reason", output);
        details.put("calls", Collections.singletonList(call));
        details.put("answer", output);
        return details;
    }

    static void forceStopSnapshots() throws Exception {
        File root = Files.createTempDirectory("agentlab-route-sessions-snap-").toFile();
        try {
            File profile = new File(root, "profile");
            File sessions = new File(profile, "sessions");
            check(sessions.mkdirs(), "sessions dir created");
            String unknownName = "2026-12-26T00-00-02-000Z_snap-unknown.jsonl";
            File unknownFile = new File(sessions, unknownName);
            String utterance = "turn on the kitchen light";
            String unknownContext = "Spoken command outcome unknown; it may have been carried out, so check before repeating (context only).\n"
                + "The owner said: \"" + utterance + "\"\n- intent__HassTurnOn {\"name\":\"Kitchen light\"} -> " + Routing.UNKNOWN_OUTCOME;
            // Initially journaled before asking/calling: all calls not run. Then the call is sent;
            // the journal entry for the same routeId is replaced with the unknown snapshot.
            check(RouteSessions.record(profile, sessions, unknownFile.getAbsolutePath(), "snap-unknown", "/w",
                utterance, "initial context", snapshotDetails(utterance, "route-snap", "NOT_RUN", Routing.NOT_RUN), 1000L),
                "initial not-run snapshot journaled");
            check(RouteSessions.record(profile, sessions, unknownFile.getAbsolutePath(), "snap-unknown", "/w",
                utterance, unknownContext, snapshotDetails(utterance, "route-snap", "UNKNOWN", Routing.UNKNOWN_OUTCOME), 1100L),
                "same route snapshot updated");
            equal(1, RouteSessions.materializeAll(profile, sessions, new SessionIndex()).size(), "one force-stopped route materialized");
            List<Map<String,Object>> entries = SessionReader.branch(unknownFile);
            equal(1, entries.size(), "snapshot update replaced the same routeId, not duplicated");
            equal("UNKNOWN", ((Map<?,?>) ((List<?>) ((Map<?,?>) entries.get(0).get("details")).get("calls")).get(0)).get("state"),
                "sent unfinished call restored as UNKNOWN");
            ChatModel reopened = new ChatModel(t -> t);
            reopened.history(new ArrayList<Object>(entries), (String) entries.get(0).get("id"));
            ChatModel.Item routedTurn = reopened.items.get(1);
            check(ChatModel.header(routedTurn, true).text.contains("1 unknown"), "reopened snapshot shows unknown outcome");
            check(ChatModel.why(routedTurn.parts.get(0)).contains("check before repeating"), "unknown reason shown on reopen");

            String notRunName = "2026-12-26T00-00-03-000Z_snap-notrun.jsonl";
            File notRunFile = new File(sessions, notRunName);
            String notRunContext = "Spoken command was not carried out by Agent Lab routing (context only).\n"
                + "The owner said: \"" + utterance + "\"\n- intent__HassTurnOn {\"name\":\"Kitchen light\"} -> " + Routing.NOT_RUN;
            check(RouteSessions.record(profile, sessions, notRunFile.getAbsolutePath(), "snap-notrun", "/w",
                utterance, notRunContext, snapshotDetails(utterance, "route-stop", "NOT_RUN", Routing.NOT_RUN), 1200L),
                "force-stop during confirmation journaled as not run");
            RouteSessions.materializeAll(profile, sessions, new SessionIndex());
            List<Map<String,Object>> stoppedEntries = SessionReader.branch(notRunFile);
            ChatModel stopped = new ChatModel(t -> t);
            stopped.history(new ArrayList<Object>(stoppedEntries), (String) stoppedEntries.get(0).get("id"));
            ChatModel.Item stoppedTurn = stopped.items.get(1);
            check(ChatModel.header(stoppedTurn, true).text.contains("1 not run"), "reopened stopped snapshot shows not run");
            check(ChatModel.why(stoppedTurn.parts.get(0)).contains("never sent"), "not-run reason says never sent");
        } finally {
            delete(root);
        }
    }

    public static void main(String[] args) throws Exception {
        journalMaterializes();
        existingSessionAppendsMissingRecord();
        forceStopSnapshots();
        System.out.println("RouteSessionsTest: " + checks + " checks passed.");
    }

    static void journalMaterializes() throws Exception {
        File root = Files.createTempDirectory("agentlab-route-sessions-").toFile();
        try {
            File profile = new File(root, "profile");
            File sessions = new File(profile, "sessions");
            check(sessions.mkdirs(), "sessions dir created");
            String name = "2026-12-26T00-00-00-000Z_session-123.jsonl";
            File target = new File(sessions, name);
            String path = target.getAbsolutePath();
            String context1 = "Spoken command already carried out by Agent Lab routing (context only; do not run it again).\n"
                + "The owner said: \"turn on the kitchen light\"\n"
                + "- intent__HassTurnOn {\"name\":\"Kitchen light\"} -> Turned on Kitchen light.";
            String context2 = "Spoken command was not carried out by Agent Lab routing (context only).\n"
                + "The owner said: \"turn it off\"";
            check(RouteSessions.record(profile, sessions, path, "session-123", "/data/workspace",
                "turn on the kitchen light", context1, details("turn on the kitchen light", "route-1", "Turned on Kitchen light."), 1000L),
                "first routed record journaled");
            check(!target.isFile(), "Pi session file is not written yet");
            check(RouteSessions.record(profile, sessions, path, "session-123", "/data/workspace",
                "turn it off", context2, details("turn it off", "route-2", "Refused: denied"), 2000L),
                "second routed record journaled");
            check(!target.isFile(), "session still does not exist before materialize");

            SessionIndex index = new SessionIndex();
            List<RouteSessions.Materialized> made = RouteSessions.materializeAll(profile, sessions, index);
            equal(1, made.size(), "one routed-only session materialized");
            check(target.isFile(), "Pi session file written");
            equal("turn on the kitchen light", index.scan(sessions).get(0).displayTitle(), "title recorded in session index");
            List<String> lines = Files.readAllLines(target.toPath(), StandardCharsets.UTF_8);
            equal(3, lines.size(), "header plus two custom messages");
            Map<String,Object> header = Json.object(lines.get(0));
            List<Map<String,Object>> entries = SessionReader.branch(target);
            equal(2, entries.size(), "two custom message entries");
            equal("session", header.get("type"), "header type");
            equal(3L, header.get("version"), "Pi session version");
            equal("session-123", header.get("id"), "session id preserved");
            equal("/data/workspace", header.get("cwd"), "workspace cwd preserved");
            check(header.get("timestamp") instanceof String && ((String) header.get("timestamp")).endsWith("Z"), "ISO header timestamp");
            Map<String,Object> first = entries.get(0);
            equal("custom_message", first.get("type"), "custom message entry");
            equal("agentlab-route", first.get("customType"), "route custom type");
            equal(Boolean.FALSE, first.get("display"), "routed context stays hidden in Pi UI");
            equal(context1, first.get("content"), "context preserved");
            equal(null, first.get("parentId"), "first entry has no parent");
            Map<?,?> firstDetails = (Map<?,?>) first.get("details");
            equal("turn on the kitchen light", firstDetails.get("utterance"), "details preserved");
            Map<String,Object> second = entries.get(1);
            equal(first.get("id"), second.get("parentId"), "entries form a parent chain");
            check(!first.get("id").equals(second.get("id")), "entry ids are unique");
            equal(context2, second.get("content"), "second context preserved");

            // Reopened chat and the session reader rebuild both routed exchanges.
            ChatModel chat = new ChatModel(t -> t);
            chat.history(new ArrayList<Object>(entries), (String) second.get("id"));
            equal(4, chat.items.size(), "reopened chat shows both routed owner/turn pairs");
            StringBuilder transcript = new StringBuilder();
            for (SessionReader.Entry e : SessionReader.transcript(target)) {
                if (transcript.length() > 0) transcript.append('\n');
                transcript.append(e.speaker).append(": ").append(e.text);
            }
            check(transcript.toString().contains("You: turn on the kitchen light"), "session reader shows routed owner");
            check(transcript.toString().contains("Tool call: mcp__home_assistant__intent__HassTurnOn"), "session reader shows routed call");
            check(transcript.toString().contains("Assistant: Turned on Kitchen light."), "session reader shows routed result");
            File journalDir = new File(profile, RouteSessions.JOURNAL_DIR);
            equal(0, journalDir.listFiles() == null ? 0 : journalDir.listFiles().length, "journal removed after materialize");
            equal(0, RouteSessions.materializeAll(profile, sessions, index).size(), "materialize twice is a no-op");
        } finally {
            delete(root);
        }
    }

    static void existingSessionAppendsMissingRecord() throws Exception {
        File root = Files.createTempDirectory("agentlab-route-sessions-stale-").toFile();
        try {
            File profile = new File(root, "profile");
            File sessions = new File(profile, "sessions");
            check(sessions.mkdirs(), "sessions dir created");
            String name = "2026-12-26T00-00-01-000Z_s2.jsonl";
            File target = new File(sessions, name);
            String headerLine = "{\"type\":\"session\",\"version\":3,\"id\":\"s2\",\"timestamp\":\"2026-12-26T00:00:01.000Z\",\"cwd\":\"/w\"}";
            String leafLine = "{\"type\":\"message\",\"id\":\"leaf1\",\"parentId\":null,\"timestamp\":\"2026-12-26T00:00:02.000Z\",\"message\":{\"role\":\"user\",\"content\":[]}}";
            Files.write(target.toPath(), (headerLine + "\n" + leafLine + "\n").getBytes(StandardCharsets.UTF_8));
            Map<String,Object> details = details("turn on", "r3", "Done.");
            check(RouteSessions.record(profile, sessions, target.getAbsolutePath(), "s2", "/w",
                "turn on", "context", details, 3000L), "existing session missing routeId journaled");
            equal(1, RouteSessions.materializeAll(profile, sessions, new SessionIndex()).size(), "missing record appended");
            List<String> lines = Files.readAllLines(target.toPath(), StandardCharsets.UTF_8);
            equal(3, lines.size(), "header, existing leaf and appended route record");
            equal(headerLine, lines.get(0), "existing header kept");
            equal(leafLine, lines.get(1), "existing message kept");
            Map<String,Object> added = Json.object(lines.get(2));
            equal("custom_message", added.get("type"), "appended route is a custom message");
            equal("agentlab-route", added.get("customType"), "appended route custom type");
            equal("leaf1", added.get("parentId"), "appended route follows existing leaf");
            Map<?,?> addedDetails = (Map<?,?>) added.get("details");
            equal("route-r3", addedDetails.get("routeId"), "appended route keeps details routeId");

            // Once the routeId is in the file, recording it again creates no journal.
            check(RouteSessions.record(profile, sessions, target.getAbsolutePath(), "s2", "/w",
                "turn on", "context", details, 3000L), "already present route accepted");
            equal(0, RouteSessions.materializeAll(profile, sessions, new SessionIndex()).size(), "already present route not duplicated");
            equal(3, Files.readAllLines(target.toPath(), StandardCharsets.UTF_8).size(), "file unchanged for present route");
        } finally {
            delete(root);
        }
    }

    static void delete(File file) {
        File[] children = file.listFiles();
        if (children != null) for (File c : children) delete(c);
        file.delete();
    }
}
