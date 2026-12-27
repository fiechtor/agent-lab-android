package nl.fiechtor.agent;

import java.nio.file.*;
import java.util.*;

public class SessionsTest {
    static int checks = 0;
    static void check(boolean ok, String message) {
        checks++;
        if (!ok) throw new AssertionError(message);
    }
    static void equal(Object expected, Object actual, String message) {
        check(expected == null ? actual == null : expected.equals(actual), message + " (expected " + expected + ", got " + actual + ")");
    }

    public static void main(String[] args) throws Exception {
        runQueueLimit();
        runQueueOrderAndCancel();
        notificationWording();
        visibilityDecisions();
        sessionPathConfinement();
        atomicFileWrites();
        wakeLockLifecycle();
        System.out.println("PASS: " + checks + " checks");
    }

    static void atomicFileWrites() throws Exception {
        Path root = Files.createTempDirectory("agentlab-atomic-test-");
        try {
            java.io.File dest = root.resolve("scripts/gate.js").toFile();
            AtomicFiles.write(dest, "first");
            equal("first", new String(Files.readAllBytes(dest.toPath()), "UTF-8"), "write creates a missing parent and content");
            AtomicFiles.write(dest, "second");
            equal("second", new String(Files.readAllBytes(dest.toPath()), "UTF-8"), "write replaces existing content");
            AtomicFiles.copy(new java.io.ByteArrayInputStream("third".getBytes("UTF-8")), dest);
            equal("third", new String(Files.readAllBytes(dest.toPath()), "UTF-8"), "copy replaces existing content");

            boolean failed = false;
            try {
                AtomicFiles.copy(new java.io.InputStream() {
                    public int read() throws java.io.IOException { throw new java.io.IOException("boom"); }
                }, dest);
            } catch (java.io.IOException expected) { failed = true; }
            check(failed, "a failed copy throws");
            equal("third", new String(Files.readAllBytes(dest.toPath()), "UTF-8"), "a failed copy leaves the old file intact");
            equal(1, dest.getParentFile().list().length, "no temporary file is left behind");

            final String[] contents = new String[4];
            for (int i = 0; i < contents.length; i++) {
                StringBuilder b = new StringBuilder();
                for (int j = 0; j < 20000; j++) b.append((char) ('a' + i));
                contents[i] = b.toString();
            }
            final List<String> allowed = Arrays.asList(contents);
            AtomicFiles.write(dest, contents[0]);
            final java.util.concurrent.atomic.AtomicReference<String> bad = new java.util.concurrent.atomic.AtomicReference<>();
            Thread[] writers = new Thread[contents.length];
            for (int i = 0; i < writers.length; i++) {
                final String content = contents[i];
                writers[i] = new Thread(() -> {
                    try { for (int j = 0; j < 20; j++) AtomicFiles.write(dest, content); }
                    catch (Exception e) { bad.compareAndSet(null, e.toString()); }
                });
                writers[i].start();
            }
            for (Thread writer : writers) {
                while (writer.isAlive()) {
                    try {
                        String seen = new String(Files.readAllBytes(dest.toPath()), "UTF-8");
                        if (!allowed.contains(seen)) { bad.compareAndSet(null, "partial content of length " + seen.length()); break; }
                    } catch (Exception e) { bad.compareAndSet(null, e.toString()); break; }
                }
                writer.join();
            }
            check(bad.get() == null, "concurrent writes never expose partial contents: " + bad.get());
            check(allowed.contains(new String(Files.readAllBytes(dest.toPath()), "UTF-8")), "final content is one complete write");
        } finally {
            java.nio.file.Files.walk(root).sorted(Comparator.reverseOrder()).forEach(p -> {
                try { java.nio.file.Files.deleteIfExists(p); } catch (Exception ignored) {}
            });
        }
    }

    static void wakeLockLifecycle() {
        final int[] acquires = {0}, releases = {0};
        final long[] lastTimeout = {0};
        SessionWake wake = new SessionWake(new SessionWake.Handle() {
            public void acquire(long timeoutMs) { acquires[0]++; lastTimeout[0] = timeoutMs; }
            public void release() { releases[0]++; }
        });
        check(!wake.isHeld(), "wake lock starts released");
        check(!wake.update(false, 0), "idle does not acquire");
        equal(0, acquires[0], "no acquire while idle");
        check(wake.update(true, 1000), "first active session acquires");
        check(wake.isHeld(), "wake lock is held while active");
        equal(1, acquires[0], "one wake lock acquire");
        equal(SessionWake.TIMEOUT_MS, lastTimeout[0], "acquire uses the safety timeout");
        check(!wake.update(true, 1000 + SessionWake.RENEW_MS - 1), "no renewal before the renewal interval");
        equal(1, acquires[0], "still one acquire before the interval");
        check(wake.update(true, 1000 + SessionWake.RENEW_MS), "work continues and renews before the timeout");
        equal(2, acquires[0], "renewal acquires with a fresh timeout");
        equal(0, releases[0], "renewal does not release");
        check(wake.update(false, 1000 + SessionWake.RENEW_MS + 1), "going idle releases");
        check(!wake.isHeld(), "wake lock is not held when idle");
        equal(1, releases[0], "one release when going idle");
        check(!wake.update(false, 1000 + SessionWake.RENEW_MS + 2), "idle again does not release twice");
        equal(1, releases[0], "release is idempotent while already idle");
        check(wake.update(true, 1000000), "active work after idle acquires again");
        equal(3, acquires[0], "reacquire after idle");
        check(wake.release(), "explicit release on service teardown");
        check(!wake.release(), "explicit release is idempotent");
        equal(2, releases[0], "two releases total");
        check(SessionWake.TIMEOUT_MS >= SessionWake.RENEW_MS * 2, "safety timeout is generous relative to renewal");
    }

    static void runQueueLimit() {
        RunQueue q = new RunQueue();
        equal(RunQueue.Result.STARTED, q.request("a"), "first session starts");
        equal(RunQueue.Result.STARTED, q.request("b"), "second session starts");
        equal(RunQueue.Result.STARTED, q.request("c"), "third session starts");
        equal(3, q.runningCount(), "three sessions run at once");
        equal(RunQueue.Result.QUEUED, q.request("d"), "a fourth session waits");
        equal(1, q.waitingCount(), "one session waits");
        equal(3, q.runningCount(), "a queued prompt does not run");
        check(q.isRunning("c"), "third session still running");
        check(q.isWaiting("d"), "fourth session waits");
        boolean duplicate = false;
        try { q.request("a"); } catch (IllegalStateException expected) { duplicate = true; }
        check(duplicate, "a running session cannot be requested twice");
        boolean duplicateWaiting = false;
        try { q.request("d"); } catch (IllegalStateException expected) { duplicateWaiting = true; }
        check(duplicateWaiting, "a waiting session cannot be requested twice");
    }

    static void runQueueOrderAndCancel() {
        RunQueue q = new RunQueue();
        q.request("a");
        q.request("b");
        q.request("c");
        q.request("d");
        q.request("e");
        equal(Arrays.asList("d", "e"), q.waitingKeys(), "waiting prompts keep arrival order");
        equal("d", q.finish("b"), "finishing a running session promotes the oldest waiting one");
        check(q.isRunning("d"), "promoted session runs");
        equal(1, q.waitingCount(), "the rest keep waiting");
        equal(null, q.finish("nobody"), "finishing an unknown session does nothing");

        check(q.cancelWaiting("e"), "a waiting prompt can be cancelled");
        check(!q.isWaiting("e"), "cancelled prompt is gone");
        check(!q.cancelWaiting("e"), "cancelling twice reports nothing removed");
        // A session waiting for a confirmation still holds its slot until it finishes.
        equal(3, q.runningCount(), "a, c and the promoted d are running");
        equal(null, q.finish("a"), "finishing with an empty queue promotes nothing");
        equal(null, q.finish("c"), "finishing the last earlier running session promotes nothing");
        equal(1, q.runningCount(), "promoted d is still running");
        check(q.isRunning("d"), "oldest waiting session is running after slots free");
    }


    static void sessionPathConfinement() throws Exception {
        Path root = Files.createTempDirectory("agentlab-session-path-test-");
        try {
            Path sessions = root.resolve("sessions");
            Path sibling = root.resolve("sessions-extra");
            Files.createDirectories(sessions);
            Files.createDirectories(sibling);
            Path inside = sessions.resolve("one.jsonl");
            Path outside = sibling.resolve("other.jsonl");
            Files.write(inside, new byte[]{1});
            Files.write(outside, new byte[]{2});
            Path linkOut = sessions.resolve("link-out.jsonl");
            Files.createSymbolicLink(linkOut, outside);
            Path linkIn = sessions.resolve("link-in.jsonl");
            Files.createSymbolicLink(linkIn, inside);

            check(SessionPaths.isInside(sessions.toFile(), inside.toString()), "session file inside sessions directory is allowed");
            check(!SessionPaths.isInside(sessions.toFile(), outside.toString()), "session file in a sibling directory is refused");
            check(!SessionPaths.isInside(sessions.toFile(), sessions.resolve("../sessions-extra/other.jsonl").toString()), "dot-dot escape is refused");
            check(!SessionPaths.isInside(sessions.toFile(), linkOut.toString()), "symlink pointing outside is refused");
            check(SessionPaths.isInside(sessions.toFile(), linkIn.toString()), "symlink staying inside is allowed");
            check(!SessionPaths.isInside(sessions.toFile(), sessions.toString()), "sessions directory itself is not a session file");
            check(!SessionPaths.isInside(sessions.toFile(), ""), "empty path is refused");
            check(!SessionPaths.isInside(sessions.toFile(), null), "null path is refused");
        } finally {
            Files.walk(root).sorted(Comparator.reverseOrder()).forEach(p -> {
                try { Files.deleteIfExists(p); } catch (Exception ignored) {}
            });
        }
    }
    static void notificationWording() {
        SessionNotices.Line one = new SessionNotices.Line("Default", SessionNotices.STATUS_WORKING);
        equal("Default", SessionNotices.progressTitle(Collections.singletonList(one)), "single progress title names the profile");
        equal("Working…", SessionNotices.progressText(Collections.singletonList(one)), "single progress text shows status");
        List<SessionNotices.Line> many = Arrays.asList(
            new SessionNotices.Line("Default", SessionNotices.STATUS_WORKING),
            new SessionNotices.Line("Work", SessionNotices.STATUS_CONFIRM),
            new SessionNotices.Line("Default", SessionNotices.STATUS_QUEUED));
        equal("3 sessions active", SessionNotices.progressTitle(many), "multiple progress title shows count");
        equal("Default · Working…\nWork · Waiting for confirmation\nDefault · Waiting for a free slot",
            SessionNotices.progressText(many), "multiple progress text lists each session");
        equal("Stop", SessionNotices.stopLabel(0, 1), "single stop label");
        equal("Stop 1", SessionNotices.stopLabel(0, 2), "numbered stop labels");
        equal("Stop 2", SessionNotices.stopLabel(1, 2), "second stop label");

        long start = 3600000L;
        String timedNotRun = SessionNotices.timedText("Default", "turn off the kitchen light at 19:00",
            "Not run: the scheduled command was more than two minutes overdue.");
        check(timedNotRun.contains("Default") && timedNotRun.contains("turn off the kitchen light at 19:00")
            && timedNotRun.contains("Not run"), "timed not-run notification names the command");
        String timedUnknown = SessionNotices.timedText("Default", "turn on the fan for 5 minutes",
            "Outcome unknown: the scheduled command may have run.");
        check(timedUnknown.contains("turn on the fan for 5 minutes") && timedUnknown.contains("Outcome unknown"),
            "timed unknown notification names the command");
        check(SessionNotices.finishedTitle("Default").contains("Default"), "finished title names the profile");
        check(SessionNotices.finishedTitle("Default").contains("Reply finished"), "finished title says finished");
        check(SessionNotices.finishedText(start).startsWith("Started "), "finished text includes the reply start");
        check(SessionNotices.failedTitle("Default").contains("Default"), "failed title names the profile");
        check(SessionNotices.signInTitle("Default").contains("Default")
            && SessionNotices.signInTitle("Default").contains("Sign in again"), "sign-in notification names the profile");
        equal("Sign in again", SessionNotices.publicSignInText(), "public sign-in notice hides profile");
        check(SessionNotices.signInText().contains("Tap"), "sign-in notice says to tap");
        check(!SessionNotices.publicTitle().contains("Default"), "public title hides the profile");
        check(!SessionNotices.publicText().contains("Reply finished ·"), "public text hides the full notice");
        check(SessionNotices.confirmTitle("Default").contains("Default"), "confirmation title names the profile");
        check(SessionNotices.confirmPublicTitle().contains("Confirmation"), "confirmation public title is generic");
        check(SessionNotices.bannerText("Default").contains("Default"), "banner names the profile");
        check(SessionNotices.bannerTextMultiple(2).contains("2"), "banner with multiple shows count");
        check(SessionNotices.askTitle("Default").contains("Default"), "ask title names the profile");
        check(SessionNotices.askText().contains("Tap"), "ask notice says to tap");
        check(!SessionNotices.askPublicTitle().contains("Default"), "ask public title hides the profile");
        check(SessionNotices.askBannerText("Default").contains("Default"), "ask banner names the profile");
        equal(SessionNotices.STATUS_ASK, "Waiting for your answer", "ask status wording");
        equal(SessionNotices.STATUS_ASK,
            SessionNotices.progressText(Collections.singletonList(new SessionNotices.Line("Default", SessionNotices.STATUS_ASK))),
            "ongoing notification text shows the waiting-for-answer state");
        equal(SessionNotices.STATUS_CONFIRM,
            SessionNotices.progressText(Collections.singletonList(new SessionNotices.Line("Default", SessionNotices.STATUS_CONFIRM))),
            "ongoing notification text shows the waiting-for-confirmation state");
    }

    static void visibilityDecisions() {
        check(!SessionNotices.notifyFinished(true, true), "a reply finished in view does not notify");
        check(SessionNotices.notifyFinished(true, false), "a reply finished on another screen notifies");
        check(SessionNotices.notifyFinished(false, true), "a reply finished with the app background notifies");
        check(!SessionNotices.showConfirmationOutside(true, true), "no outside confirmation notice while looking at the session");
        check(SessionNotices.showConfirmationOutside(true, false), "confirmation outside notice while looking elsewhere");
        check(SessionNotices.showConfirmationOutside(false, false), "confirmation outside notice with the app background");
        check(!SessionNotices.showAskOutside(true, true), "no ask notice while looking at the session");
        check(SessionNotices.showAskOutside(true, false), "ask notice while looking elsewhere");
        check(SessionNotices.showAskOutside(false, false), "ask notice with the app background");
    }
}
