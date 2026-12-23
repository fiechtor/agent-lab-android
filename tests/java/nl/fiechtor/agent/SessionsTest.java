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
        System.out.println("PASS: " + checks + " checks");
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
        check(SessionNotices.finishedTitle("Default").contains("Default"), "finished title names the profile");
        check(SessionNotices.finishedTitle("Default").contains("Reply finished"), "finished title says finished");
        check(SessionNotices.finishedText(start).startsWith("Started "), "finished text includes the reply start");
        check(SessionNotices.failedTitle("Default").contains("Default"), "failed title names the profile");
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
