package nl.fiechtor.agent;

public class WakeServiceStateTest {
    static int checks = 0;
    static void check(boolean ok, String message) {
        checks++;
        if (!ok) throw new AssertionError(message);
    }
    static void equal(Object expected, Object actual, String message) {
        check(expected == null ? actual == null : expected.equals(actual),
            message + " (expected " + expected + ", got " + actual + ")");
    }

    static WakeStore.Settings settings() {
        WakeStore.Settings s = new WakeStore.Settings();
        s.rearmGrace = 10;
        return s;
    }

    public static void main(String[] args) {
        conditionsAndOwnAudio();
        handoff();
        retry();
        System.out.println("WakeServiceStateTest: " + checks + " checks passed.");
    }

    static void conditionsAndOwnAudio() {
        WakeServiceState state = new WakeServiceState();
        WakeServiceState.Step step = state.start(settings(), true, false, true, false, 1000);
        equal(WakeServiceState.Mode.LISTENING, step.mode, "start listening");
        check(step.startCapture && !step.resumed && !step.stopped, "first capture starts not resumed");
        step = state.reconcile(true, false, true, false, 1100);
        check(!step.startCapture && step.mode == WakeServiceState.Mode.LISTENING, "active capture is not restarted");

        step = state.reconcile(true, true, true, false, 2000);
        equal(WakeServiceState.Mode.PAUSED_OWN_AUDIO, step.mode, "Agent Lab own audio pauses");
        check(step.cancelCapture && !step.startCapture, "own audio cancels the active capture");
        check(!state.captureActive(), "capture inactive while paused");
        step = state.reconcile(true, true, true, false, 2100);
        check(!step.startCapture && step.mode == WakeServiceState.Mode.PAUSED_OWN_AUDIO, "stays paused while own audio runs");
        step = state.reconcile(true, false, true, false, 3000);
        equal(WakeServiceState.Mode.LISTENING, step.mode, "own audio end resumes listening");
        check(step.startCapture && step.resumed, "resumes after own audio");
        check(!step.cancelCapture, "no cancel when resuming");

        step = state.reconcile(false, false, true, false, 4000);
        equal(WakeServiceState.Mode.PAUSED_CONDITIONS, step.mode, "conditions mismatch pauses");
        check(step.cancelCapture && !step.startCapture, "conditions mismatch cancels capture");
        step = state.reconcile(false, false, true, false, 4100);
        check(!step.startCapture && step.mode == WakeServiceState.Mode.PAUSED_CONDITIONS, "stays paused while conditions mismatch");
        step = state.reconcile(true, false, true, false, 5000);
        equal(WakeServiceState.Mode.LISTENING, step.mode, "conditions return resumes listening");
        check(step.startCapture && step.resumed, "resumed capture after conditions");
        step = state.reconcile(true, false, true, false, 5100);
        check(!step.startCapture && !state.captureActive() == false, "capture active after start");

        // A context mismatch while a resumed state would wait for an idle microphone.
        state = new WakeServiceState();
        state.start(settings(), false, false, true, false, 0);
        step = state.reconcile(true, false, true, true, 1000);
        equal(WakeServiceState.Mode.HANDOFF, step.mode, "busy microphone after resume waits in handoff");
        check(step.handoffTick && !step.startCapture, "busy mic schedules handoff tick");
        step = state.reconcile(true, false, true, false, 2000);
        check(step.mode == WakeServiceState.Mode.HANDOFF && !step.startCapture, "handoff waits for grace");
        step = state.reconcile(true, false, true, false, 11999);
        check(step.mode == WakeServiceState.Mode.HANDOFF && !step.startCapture, "handoff waits until the full grace");
        step = state.reconcile(true, false, true, false, 12000);
        equal(WakeServiceState.Mode.LISTENING, step.mode, "idle handoff starts listening after grace");
        check(step.startCapture && step.resumed, "capture resumes after handoff");
    }

    static void handoff() {
        WakeServiceState state = new WakeServiceState();
        state.start(settings(), true, false, true, false, 0);
        state.reconcile(true, false, true, false, 100);
        WakeServiceState.Step step = state.captureMatched(true, 1000);
        equal(WakeServiceState.Mode.HANDOFF, step.mode, "matched auto rearm handoff");
        check(step.handoffTick && !step.stopped && !step.startCapture, "handoff tick scheduled");
        step = state.reconcile(true, false, false, false, 1000);
        check(step.mode == WakeServiceState.Mode.HANDOFF && step.handoffTick, "handoff unknown mic state stays waiting");
        step = state.reconcile(true, false, true, true, 2000);
        check(step.mode == WakeServiceState.Mode.HANDOFF && step.handoffTick, "handoff busy mic stays waiting");
        step = state.reconcile(false, false, true, false, 3000);
        equal(WakeServiceState.Mode.PAUSED_CONDITIONS, step.mode, "handoff reports paused conditions");
        check(step.handoffTick, "handoff continues ticking on conditions mismatch");
        step = state.reconcile(true, false, true, false, 4000);
        check(!step.startCapture && step.handoffTick, "handoff grace restarts after conditions show");
        step = state.reconcile(true, false, true, false, 13999);
        check(!step.startCapture && step.handoffTick, "one ms before grace ends");
        step = state.reconcile(true, false, true, false, 14000);
        equal(WakeServiceState.Mode.LISTENING, step.mode, "handoff grace completes and listens");
        check(step.startCapture && step.resumed && !step.handoffTick, "handoff ends with new capture");
        step = state.reconcile(true, false, true, false, 14100);
        check(!step.startCapture, "already active capture not restarted");

        WakeServiceState noRearm = new WakeServiceState();
        noRearm.start(settings(), true, false, true, false, 0);
        step = noRearm.captureMatched(false, 1000);
        equal(WakeServiceState.Mode.STOPPED, step.mode, "matched without auto rearm stops");
        check(step.stopped && !step.handoffTick && !step.startCapture, "no rearm stops service");

        WakeServiceState cancel = new WakeServiceState();
        cancel.start(settings(), true, false, true, false, 0);
        step = cancel.captureCancelled(false, false, true, false, 1000);
        equal(WakeServiceState.Mode.PAUSED_CONDITIONS, step.mode, "cancelled with context mismatch pauses");
        check(!step.stopped, "context cancellation does not stop service");
        step = cancel.captureCancelled(true, false, true, false, 1100);
        check(step.startCapture && step.mode == WakeServiceState.Mode.LISTENING, "cancel resumes capture");
    }

    static void retry() {
        WakeServiceState state = new WakeServiceState();
        state.start(settings(), false, false, true, false, 0);
        state.reconcile(true, false, true, false, 1000);
        WakeServiceState.Step step = state.captureFailed(true, true, true, false, true, false, 2000);
        equal(WakeServiceState.Mode.MIC_RETRY, step.mode, "resumed mic failure schedules retry");
        check(!step.stopped && step.retryDelayMs == 2000, "first retry delay");
        check(state.awaitingRetry() && state.failures() == 1, "retry state recorded");
        step = state.reconcile(true, false, true, false, 3999);
        equal(WakeServiceState.Mode.MIC_RETRY, step.mode, "still waiting before retry");
        check(step.retryDelayMs == 1 && !step.startCapture, "remaining retry delay");
        step = state.reconcile(true, false, true, false, 4000);
        equal(WakeServiceState.Mode.LISTENING, step.mode, "retry timer fires and listens");
        check(step.startCapture && step.resumed, "retry capture resumes");
        int[] expected = {4000, 8000, 16000};
        for (int i = 0; i < expected.length; i++) {
            long at = 5000 + i * 30000;
            step = state.captureFailed(true, true, true, false, true, false, at);
            equal(WakeServiceState.Mode.MIC_RETRY, step.mode, "retry " + (i + 2));
            equal((long) expected[i], step.retryDelayMs, "retry " + (i + 2) + " delay");
            step = state.reconcile(true, false, true, false, at + expected[i]);
            equal(WakeServiceState.Mode.LISTENING, step.mode, "retry " + (i + 2) + " resumes");
        }
        step = state.captureFailed(true, true, true, false, true, false, 200000);
        equal(WakeServiceState.Mode.ERROR, step.mode, "fifth mic failure stops");
        check(step.stopped && step.retryDelayMs == 0, "give-up stops service");

        WakeServiceState notResumed = new WakeServiceState();
        notResumed.start(settings(), true, false, true, false, 0);
        step = notResumed.captureFailed(true, false, true, false, true, false, 1000);
        equal(WakeServiceState.Mode.ERROR, step.mode, "first mic failure without resume stops");
        check(step.stopped, "non-resumed mic failure stops service");

        WakeServiceState nonMic = new WakeServiceState();
        nonMic.start(settings(), true, false, true, false, 0);
        step = nonMic.captureFailed(false, true, true, false, true, false, 1000);
        equal(WakeServiceState.Mode.ERROR, step.mode, "other recognition error stops");
        check(step.stopped, "recognition error stops service");

        WakeServiceState healthy = new WakeServiceState();
        healthy.start(settings(), false, false, true, false, 0);
        healthy.reconcile(true, false, true, false, 1000);
        healthy.captureFailed(true, true, true, false, true, false, 2000);
        equal(1, healthy.failures(), "one failure recorded");
        healthy.reconcile(true, false, true, false, 4000);
        healthy.healthy();
        equal(0, healthy.failures(), "healthy resets retry failures");
        step = healthy.captureFailed(true, true, true, false, true, false, 5000);
        equal(2000L, step.retryDelayMs, "fresh failure after healthy starts backoff over");

        WakeServiceState contextFailure = new WakeServiceState();
        contextFailure.start(settings(), true, false, true, false, 0);
        step = contextFailure.captureFailed(true, true, false, false, true, false, 1000);
        equal(WakeServiceState.Mode.PAUSED_CONDITIONS, step.mode, "failure during context mismatch pauses");
        check(!step.stopped, "context mismatch beats mic failure stop");

        WakeServiceState stop = new WakeServiceState();
        stop.start(settings(), true, false, true, false, 0);
        step = stop.stop();
        equal(WakeServiceState.Mode.STOPPED, step.mode, "stop resets state");
        check(step.stopped && step.cancelCapture && !step.startCapture, "stop cancels and stops");
    }
}
