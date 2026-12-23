package nl.fiechtor.agent;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;

public class SessionIndexTest {
    static int checks = 0;
    static void check(boolean ok, String message) {
        checks++;
        if (!ok) throw new AssertionError(message);
    }
    static void equal(Object expected, Object actual, String message) {
        check(expected == null ? actual == null : expected.equals(actual), message + " (expected " + expected + ", got " + actual + ")");
    }
    static File temp(String prefix) throws Exception {
        File dir = Files.createTempDirectory(prefix).toFile();
        dir.deleteOnExit();
        return dir;
    }
    static File write(File file, String text) throws Exception {
        file.getParentFile().mkdirs();
        try (FileOutputStream out = new FileOutputStream(file)) { out.write(text.getBytes(StandardCharsets.UTF_8)); }
        return file;
    }

    public static void main(String[] args) throws Exception {
        listsFilesNewestFirst();
        titlesRoundTripAndForget();
        skipsSymlinksAndOtherFiles();
        restoreKeepsOriginalTime();
        System.out.println("PASS: " + checks + " checks");
    }

    static void listsFilesNewestFirst() throws Exception {
        File dir = temp("sessions");
        File indexFile = new File(dir, ".index");
        SessionIndex index = SessionIndex.load(indexFile);
        check(index.scan(dir).isEmpty(), "nothing before any session");
        check(SessionIndex.load(indexFile).scan(new File(dir, "missing")).isEmpty(), "missing directory lists nothing");

        File first = write(new File(dir, "--workspace--/2024-01-01_aaa.jsonl"), "{}");
        File second = write(new File(dir, "--workspace--/2024-01-02_bbb.jsonl"), "{}");
        first.setLastModified(1_000_000L);
        second.setLastModified(2_000_000L);
        List<SessionIndex.Session> sessions = index.scan(dir);
        equal(2, sessions.size(), "two sessions found");
        equal(second.getName(), sessions.get(0).file.getName(), "newest first");
        equal("Untitled session", sessions.get(0).displayTitle(), "unknown session has a fallback title");
        equal(first.getName(), sessions.get(1).file.getName(), "older second");
    }

    static void titlesRoundTripAndForget() throws Exception {
        File dir = temp("sessions");
        File indexFile = new File(dir, ".index");
        write(new File(dir, "s1.jsonl"), "{}").setLastModified(4000L);
        write(new File(dir, "s2.jsonl"), "{}").setLastModified(1000L);
        SessionIndex index = SessionIndex.load(indexFile);
        index.touch("s1.jsonl", "Fix the build", 5000L);
        index.touch("s1.jsonl", "Later title", 4000L);
        index.touch("s2.jsonl", "", 6000L);
        index.save(indexFile);
        check(indexFile.isFile(), "index saved");

        SessionIndex loaded = SessionIndex.load(indexFile);
        List<SessionIndex.Session> sessions = loaded.scan(dir);
        equal("Fix the build", sessions.get(1).title, "first title kept, later prompts do not rename");
        equal(5000L, sessions.get(1).lastUsed, "index time is the lower bound for ordering");
        equal("", sessions.get(0).title, "empty title stays empty");
        equal(6000L, sessions.get(0).lastUsed, "indexed time used when newer than the file");
        loaded.forget("s1.jsonl");
        loaded.save(indexFile);
        SessionIndex after = SessionIndex.load(indexFile);
        List<SessionIndex.Session> remaining = after.scan(dir);
        equal(2, remaining.size(), "files are still listed after forget");
        equal("", remaining.get(1).title, "forgotten title is dropped");
    }

    static void restoreKeepsOriginalTime() throws Exception {
        File dir = temp("sessions");
        File file = write(new File(dir, "s.jsonl"), "{}");
        file.setLastModified(1000L);
        SessionIndex index = SessionIndex.load(new File(dir, ".index"));
        index.touch("s.jsonl", "First", 9000L);
        index.restoreAt("s.jsonl", "First", 2000L);
        index.save(new File(dir, ".index"));
        SessionIndex loaded = SessionIndex.load(new File(dir, ".index"));
        equal(2000L, loaded.scan(dir).get(0).lastUsed, "restore keeps the original last-used time, not the later one");
    }

    static void skipsSymlinksAndOtherFiles() throws Exception {
        File dir = temp("sessions");
        File real = write(new File(dir, "real.jsonl"), "{}");
        write(new File(dir, "notes.txt"), "not a session");
        Files.createSymbolicLink(new File(dir, "link.jsonl").toPath(), real.toPath());
        List<SessionIndex.Session> sessions = SessionIndex.load(new File(dir, ".index")).scan(dir);
        equal(1, sessions.size(), "only the regular session file is listed");
        equal("real.jsonl", sessions.get(0).file.getName(), "symlinked session skipped");
    }
}
