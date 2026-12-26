package nl.fiechtor.agent;

// Pure-Java service state machine: conditions, own-audio pause, handoff/re-arm, mic retry
// and failure decisions. Android WakeService supplies facts and performs the Steps.
final class WakeServiceState {
    enum Mode { STOPPED, LISTENING, PAUSED_CONDITIONS, PAUSED_OWN_AUDIO, HANDOFF, MIC_RETRY, ERROR }

    static final class Step {
        final Mode mode;
        final boolean startCapture, cancelCapture, handoffTick, stopped;
        final long retryDelayMs, handoffDelayMs;
        final boolean resumed;

        Step(Mode mode, boolean startCapture, boolean cancelCapture, boolean handoffTick,
                boolean stopped, long retryDelayMs, long handoffDelayMs, boolean resumed) {
            this.mode = mode; this.startCapture = startCapture; this.cancelCapture = cancelCapture;
            this.handoffTick = handoffTick; this.stopped = stopped;
            this.retryDelayMs = retryDelayMs; this.handoffDelayMs = handoffDelayMs;
            this.resumed = resumed;
        }
    }

    static final long HANDOFF_TICK_MS = 1000L;

    private final RearmFlow flow = new RearmFlow();
    private RearmPolicy handoff;
    private boolean awaitingRetry, captureActive;
    private long retryAt;
    private int graceSeconds = 10;
    private Mode mode = Mode.STOPPED;

    Mode mode() { return mode; }
    boolean captureActive() { return captureActive; }
    boolean awaitingRetry() { return awaitingRetry; }
    boolean handoffActive() { return handoff != null; }
    int failures() { return flow.failures(); }

    void configure(WakeStore.Settings settings) {
        graceSeconds = RearmPolicy.clamp(settings == null ? 10 : settings.rearmGrace);
    }

    Step start(WakeStore.Settings settings, boolean contextMatches, boolean ownAudioBusy,
            boolean micKnown, boolean micBusy, long now) {
        configure(settings);
        flow.reset();
        handoff = null;
        awaitingRetry = false;
        retryAt = 0;
        captureActive = false;
        mode = Mode.STOPPED;
        return reconcile(contextMatches, ownAudioBusy, micKnown, micBusy, now);
    }

    Step reconcile(boolean contextMatches, boolean ownAudioBusy, boolean micKnown, boolean micBusy, long now) {
        if (handoff != null) {
            boolean ready = handoff.ready(now, micKnown, micBusy, contextMatches && !ownAudioBusy);
            if (ready) {
                handoff = null;
                flow.handoffReady();
            } else {
                mode = !contextMatches ? Mode.PAUSED_CONDITIONS : ownAudioBusy ? Mode.PAUSED_OWN_AUDIO : Mode.HANDOFF;
                boolean cancel = captureActive;
                captureActive = false;
                return new Step(mode, false, cancel, true, false, 0, HANDOFF_TICK_MS, false);
            }
        }
        if (!contextMatches) {
            flow.contextUnmatched();
            awaitingRetry = false;
            retryAt = 0;
            boolean cancel = captureActive;
            captureActive = false;
            mode = Mode.PAUSED_CONDITIONS;
            return new Step(mode, false, cancel, false, false, 0, 0, false);
        }
        if (ownAudioBusy) {
            flow.contextUnmatched();
            awaitingRetry = false;
            retryAt = 0;
            boolean cancel = captureActive;
            captureActive = false;
            mode = Mode.PAUSED_OWN_AUDIO;
            return new Step(mode, false, cancel, false, false, 0, 0, false);
        }
        if (awaitingRetry) {
            if (now < retryAt) {
                mode = Mode.MIC_RETRY;
                return new Step(mode, false, false, false, false, retryAt - now, 0, false);
            }
            awaitingRetry = false;
            retryAt = 0;
        }
        if (captureActive) {
            mode = Mode.LISTENING;
            return new Step(mode, false, false, false, false, 0, 0, false);
        }
        boolean resumed = flow.beginCapture();
        boolean micIdle = micKnown && !micBusy;
        if (flow.waitForIdle(resumed, micIdle)) {
            handoff = new RearmPolicy(graceSeconds);
            captureActive = false;
            mode = Mode.HANDOFF;
            return new Step(mode, false, false, true, false, 0, HANDOFF_TICK_MS, resumed);
        }
        captureActive = true;
        mode = Mode.LISTENING;
        return new Step(mode, true, false, false, false, 0, 0, resumed);
    }

    Step captureMatched(boolean autoRearm, long now) {
        captureActive = false;
        flow.clearRetry();
        if (!autoRearm) {
            mode = Mode.STOPPED;
            return new Step(mode, false, false, false, true, 0, 0, false);
        }
        handoff = new RearmPolicy(graceSeconds);
        mode = Mode.HANDOFF;
        return new Step(mode, false, false, true, false, 0, HANDOFF_TICK_MS, false);
    }

    Step captureCancelled(boolean contextMatches, boolean ownAudioBusy, boolean micKnown, boolean micBusy, long now) {
        captureActive = false;
        if (!contextMatches) flow.contextUnmatched();
        flow.clearRetry();
        return reconcile(contextMatches, ownAudioBusy, micKnown, micBusy, now);
    }

    Step captureFailed(boolean micFailure, boolean resumed, boolean contextMatches, boolean ownAudioBusy,
            boolean micKnown, boolean micBusy, long now) {
        captureActive = false;
        if (!contextMatches) {
            flow.contextUnmatched();
            flow.clearRetry();
            return reconcile(contextMatches, ownAudioBusy, micKnown, micBusy, now);
        }
        if (ownAudioBusy) {
            flow.contextUnmatched();
            flow.clearRetry();
            return reconcile(contextMatches, ownAudioBusy, micKnown, micBusy, now);
        }
        if (micFailure && resumed) {
            if (flow.failure()) {
                long delay = flow.delayMs();
                awaitingRetry = true;
                retryAt = now + delay;
                mode = Mode.MIC_RETRY;
                return new Step(mode, false, false, false, false, delay, 0, resumed);
            }
            flow.clearRetry();
            mode = Mode.ERROR;
            return new Step(mode, false, false, false, true, 0, 0, resumed);
        }
        flow.clearRetry();
        mode = Mode.ERROR;
        return new Step(mode, false, false, false, true, 0, 0, resumed);
    }

    void healthy() { flow.healthy(); }

    Step stop() {
        handoff = null;
        awaitingRetry = false;
        retryAt = 0;
        captureActive = false;
        flow.reset();
        mode = Mode.STOPPED;
        return new Step(mode, false, true, false, true, 0, 0, false);
    }
}
