package nl.fiechtor.agent;

import java.util.*;

// Pure-Java queue for the ask tool: one question is shown at a time, with the same
// countdown as a confirmation. No answer in time cancels it, and the agent is told so.
final class Ask {
    interface Clock { long nowMs(); }
    interface Responder { void answer(Request request, String answer, boolean cancelled); }

    static final class Request {
        final String id, question;
        final List<String> choices;
        // The engine's tool call that asks, so the chat can mark it; empty if unknown.
        String callId = "";
        Request(String id, String question, List<String> choices) {
            this.id = id;
            this.question = question == null ? "" : question;
            this.choices = choices == null ? Collections.<String>emptyList() : new ArrayList<>(choices);
        }
    }

    private final Clock clock;
    private final Responder responder;
    private final ArrayDeque<Request> queue = new ArrayDeque<>();
    private Request pending;
    private long deadlineMs;
    private int timeoutSeconds = Store.DEFAULT_CONFIRM_TIMEOUT;

    Ask(Clock clock, Responder responder) {
        this.clock = clock;
        this.responder = responder;
    }

    void enqueue(Request request, int timeout) {
        if (request == null) return;
        timeoutSeconds = timeout > 0 ? timeout : Store.DEFAULT_CONFIRM_TIMEOUT;
        queue.add(request);
        drain();
    }

    private void drain() {
        if (pending != null || queue.isEmpty()) return;
        pending = queue.poll();
        deadlineMs = clock.nowMs() + timeoutSeconds * 1000L;
    }

    boolean hasPending() { return pending != null; }
    Request pending() { return pending; }
    long remainingMs() { return pending == null ? 0 : Math.max(0, deadlineMs - clock.nowMs()); }
    long remainingSeconds() { return (remainingMs() + 999) / 1000; }

    // Returns true when the countdown expired and the pending question was cancelled.
    boolean tick() {
        if (pending == null || clock.nowMs() < deadlineMs) return false;
        Request request = pending;
        pending = null;
        responder.answer(request, null, true);
        drain();
        return true;
    }

    void answer(String text) {
        Request request = pending;
        if (request == null) return;
        pending = null;
        responder.answer(request, text == null ? "" : text, false);
        drain();
    }

    void cancel() {
        Request request = pending;
        if (request == null) return;
        pending = null;
        responder.answer(request, null, true);
        drain();
    }

    void clear() {
        queue.clear();
        pending = null;
    }
}
