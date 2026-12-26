package nl.fiechtor.agent;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

public class SessionReaderTest {
    static int checks = 0;
    static void check(boolean ok, String message) {
        checks++;
        if (!ok) throw new AssertionError(message);
    }
    static void equal(Object expected, Object actual, String message) {
        check(expected == null ? actual == null : expected.equals(actual), message + " (expected " + expected + ", got " + actual + ")");
    }
    static void contains(String haystack, String needle, String message) {
        check(haystack != null && haystack.contains(needle), message + " (missing " + needle + " in " + haystack + ")");
    }
    static void absent(String haystack, String needle, String message) {
        check(haystack == null || !haystack.contains(needle), message + " (found " + needle + ")");
    }

    static void write(Path path, String content) throws Exception {
        Path parent = path.getParent();
        if (parent != null) Files.createDirectories(parent);
        Files.write(path, content.getBytes(StandardCharsets.UTF_8));
    }

    static void deleteTree(Path path) {
        try {
            if (path == null || !Files.exists(path)) return;
            Files.walk(path).sorted(Comparator.reverseOrder()).forEach(p -> {
                try { Files.deleteIfExists(p); } catch (Exception ignored) {}
            });
        } catch (Exception ignored) {}
    }

    static String message(String id, String parent, String role, String content) {
        return "{\"type\":\"message\",\"id\":\"" + id + "\",\"parentId\":" + (parent == null ? "null" : "\"" + parent + "\"")
            + ",\"timestamp\":\"2025-01-02T10:00:00.000Z\",\"message\":{\"role\":\"" + role + "\",\"content\":" + content + ",\"timestamp\":1735812000000}}";
    }

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("agentlab-session-reader-test-");
        try {
            Path dir = root.resolve("sessions");
            Files.createDirectories(dir);

            StringBuilder s1 = new StringBuilder();
            s1.append("{\"type\":\"session\",\"version\":3,\"id\":\"s1\",\"timestamp\":\"2025-01-02T10:00:00.000Z\",\"cwd\":\"/x\"}\n");
            s1.append(message("m1", null, "user", "\"[spoken] Book the train for tomorrow\"")).append('\n');
            s1.append(message("m2", "m1", "assistant",
                "[{\"type\":\"thinking\",\"thinking\":\"SECRET THINKING\"},{\"type\":\"text\",\"text\":\"I will check the timetable.\"},{\"type\":\"toolCall\",\"id\":\"c1\",\"name\":\"read\",\"arguments\":{\"path\":\"timetable.txt\"}}]")).append('\n');
            // An abandoned branch, written before the active continuation: it must not be read.
            s1.append(message("x1", "m2", "user", "\"ABANDONED BRANCH SECRET\"")).append('\n');
            s1.append(message("m3", "m2", "toolResult", "[{\"type\":\"text\",\"text\":\"SECRET TOOL OUTPUT\"}]")).append('\n');
            s1.append(message("m4", "m3", "assistant", "[{\"type\":\"text\",\"text\":\"The next train is at nine.\"}]")).append('\n');
            s1.append("{\"type\":\"message\",\"id\":\"m5\",\"parentId\":\"m4\",\"timestamp\":\"2025-01-02T10:05:00.000Z\",\"message\":{\"role\":\"toolResult\",\"toolCallId\":\"t1\",\"toolName\":\"todo\",\"content\":[{\"type\":\"text\",\"text\":\"Created #1\"}],\"details\":{\"action\":\"create\",\"tasks\":[{\"id\":1,\"subject\":\"Book the train\",\"status\":\"in_progress\"},{\"id\":2,\"subject\":\"Pack\",\"status\":\"pending\"},{\"id\":3,\"subject\":\"Old\",\"status\":\"deleted\"}],\"nextId\":4},\"timestamp\":1735812300000}}\n");            s1.append("{\"type\":\"custom_message\",\"id\":\"m6\",\"parentId\":\"m5\",\"customType\":\"agentlab-route\",\"content\":\"note\",\"display\":false,\"details\":{\"utterance\":\"turn on the kitchen light\",\"calls\":[{\"tool\":\"mcp__ha__intent__HassTurnOn\",\"args\":{\"name\":\"Kitchen light\"}}],\"answer\":\"Turned on Kitchen light.\"}}\n");
            write(dir.resolve("s1.jsonl"), s1.toString());
            write(dir.resolve("s2.jsonl"),
                "{\"type\":\"session\",\"version\":3,\"id\":\"s2\"}\n" + message("n1", null, "user", "\"Pack the bags\"") + "\n");

            StringBuilder longSession = new StringBuilder("{\"type\":\"session\",\"version\":3,\"id\":\"s3\"}\n");
            String parent = null;
            for (int i = 0; i < 60; i++) {
                String id = "l" + i;
                longSession.append(message(id, parent, "user", "\"" + "Line " + i + " " + "x".repeat(120) + "\"")).append('\n');
                parent = id;
            }
            write(dir.resolve("s3.jsonl"), longSession.toString());

            long now = System.currentTimeMillis();
            SessionIndex index = new SessionIndex();
            index.touch("s1.jsonl", "Book the train", now - 3000);
            index.touch("s2.jsonl", "Pack the bags", now - 2000);
            index.touch("s3.jsonl", "Long one", now - 1000);
            index.save(dir.resolve(".index").toFile());

            // Json basics
            Map<String,Object> parsed = Json.object("{\"a\":[1,2.5,true,null,\"x\\ny\\u00e9\"],\"b\":{\"c\":-3}}");
            equal(5, ((List<?>) parsed.get("a")).size(), "json array length");
            equal(1L, ((List<?>) parsed.get("a")).get(0), "json integer");
            equal(2.5, ((List<?>) parsed.get("a")).get(1), "json decimal");
            equal("x\ny\u00e9", ((List<?>) parsed.get("a")).get(4), "json escapes");
            equal(-3L, ((Map<?,?>) parsed.get("b")).get("c"), "json nested object");
            equal(null, Json.object("not json"), "invalid json is null");

            // Transcript: active branch only, no tool results and no thinking.
            List<SessionReader.Entry> entries = SessionReader.transcript(dir.resolve("s1.jsonl").toFile());
            StringBuilder transcript = new StringBuilder();
            for (SessionReader.Entry e : entries) transcript.append(e.speaker).append(": ").append(e.text).append('\n');
            contains(transcript.toString(), "You: Book the train for tomorrow", "owner message is shown without the spoken marker");
            absent(transcript.toString(), "[spoken]", "spoken marker is stripped from saved history");
            contains(transcript.toString(), "Assistant: I will check the timetable.", "reply is shown");
            contains(transcript.toString(), "Tool call: read {\"path\":\"timetable.txt\"}", "tool call is one line with arguments");
            contains(transcript.toString(), "The next train is at nine.", "later reply is shown");
            contains(transcript.toString(), "You: turn on the kitchen light", "routed command is read");
            contains(transcript.toString(), "Tool call: mcp__ha__intent__HassTurnOn {\"name\":\"Kitchen light\"}", "routed call is one line");
            contains(transcript.toString(), "Assistant: Turned on Kitchen light.", "routed result is read");
            absent(transcript.toString(), "SECRET TOOL OUTPUT", "tool results are hidden");
            absent(transcript.toString(), "SECRET THINKING", "thinking is hidden");
            absent(transcript.toString(), "ABANDONED BRANCH SECRET", "abandoned branches are not read");

            // Search: recent list, keyword, exclusions and misses.
            String recent = SessionReader.search(dir.toFile(), index, "", 10, dir.resolve("s1.jsonl").toString());
            contains(recent, "Long one", "recent list shows a session title");
            contains(recent, "Pack the bags", "recent list shows another title");
            absent(recent, "Book the train", "the current session is left out");
            contains(recent, "s3.jsonl", "the session name is shown");
            String keyword = SessionReader.search(dir.toFile(), index, "bags", 10, dir.resolve("s1.jsonl").toString());
            contains(keyword, "Pack the bags", "keyword search finds its session");
            absent(keyword, "Long one", "keyword search drops non-matches");
            String noMatch = SessionReader.search(dir.toFile(), index, "zzz", 10, dir.resolve("s1.jsonl").toString());
            contains(noMatch, "No session in this profile matches", "a miss says so");
            String limited = SessionReader.search(dir.toFile(), index, "", 1, null);
            check(limited.split("\n")[0].startsWith("1. Long one"), "newest first and the limit applies");

            // Read: parts, unknown names and the current session.
            String part1 = SessionReader.read(dir.toFile(), index, "s3.jsonl", 1, null);
            contains(part1, "Part 1 of ", "long session is split into parts");
            contains(part1, "part=2", "the first part says how to continue");
            String part2 = SessionReader.read(dir.toFile(), index, "s3.jsonl", 2, null);
            contains(part2, "Part 2 of ", "the second part is readable");
            String clamped = SessionReader.read(dir.toFile(), index, "s3.jsonl", 99, null);
            contains(clamped, "Part ", "a too large part is clamped");
            String unknown = SessionReader.read(dir.toFile(), index, "nope.jsonl", 1, null);
            contains(unknown, "No session named", "an unknown session says so");
            String current = SessionReader.read(dir.toFile(), index, "s1.jsonl", 1, dir.resolve("s1.jsonl").toString());
            contains(current, "current session", "the current session is refused");

            // A single oversized message is split, so no part exceeds PART_CHARS.
            String huge = "x".repeat(SessionReader.PART_CHARS * 2 + 7);
            List<String> pieces = SessionReader.split(huge);
            equal(3, pieces.size(), "an oversized line is split into parts");
            for (String piece : pieces) check(piece.length() <= SessionReader.PART_CHARS, "no piece is longer than a part");
            equal(huge, String.join("", pieces), "splitting keeps every character");
            List<String> words = SessionReader.split("a".repeat(3000) + " " + "b".repeat(5000));
            check(words.get(0).endsWith(" "), "the split prefers a space near the limit");
            equal(Collections.singletonList("short"), SessionReader.split("short"), "a short line stays whole");
            equal(Collections.emptyList(), SessionReader.split(""), "an empty line has no pieces");

            StringBuilder oversized = new StringBuilder("{\"type\":\"session\",\"version\":3,\"id\":\"s4\"}\n");
            oversized.append(message("h1", null, "user", "\"" + "y".repeat(SessionReader.PART_CHARS * 2) + "\"")).append('\n');
            write(dir.resolve("s4.jsonl"), oversized.toString());
            String bigPart = SessionReader.read(dir.toFile(), index, "s4.jsonl", 1, null);
            contains(bigPart, "Part 1 of 3", "one huge message makes several parts");
            String bigBody = bigPart.substring(bigPart.indexOf("\n\n") + 2);
            check(bigBody.length() <= SessionReader.PART_CHARS, "a read part stays within PART_CHARS even for one huge message");

            // The todo line survives a resume from the latest saved list.
            List<Todos.Task> tasks = SessionReader.lastTodoTasks(dir.resolve("s1.jsonl").toFile());
            equal(3, tasks.size(), "all saved tasks are read back");
            equal("0 of 2 · Book the train", Todos.line(tasks), "the line counts open tasks and names the current one");
            equal("", Todos.line(Collections.singletonList(new Todos.Task(9, "Gone", "deleted"))), "no line without visible tasks");
            equal("✓", Todos.mark(new Todos.Task(1, "Done", "completed")), "completed mark");
            equal("●", Todos.mark(new Todos.Task(1, "Now", "in_progress")), "in progress mark");
            equal("○", Todos.mark(new Todos.Task(1, "Later", "pending")), "pending mark");
            equal("2 of 4 · Now", Todos.line(Arrays.asList(
                new Todos.Task(1, "Done", "completed"), new Todos.Task(2, "Also done", "completed"),
                new Todos.Task(3, "Now", "in_progress"), new Todos.Task(4, "Later", "pending"))), "in progress wins over pending");
        } finally {
            deleteTree(root);
        }
        System.out.println("PASS: " + checks + " checks");
    }
}
