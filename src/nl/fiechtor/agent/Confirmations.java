package nl.fiechtor.agent;

import java.util.*;

// Pure-Java confirmation queue, workspace/grant decisions and countdown deadline.
// MainActivity supplies elapsedRealtime and answers through the responder.
final class Confirmations {
    static final String TIMEOUT_REASON = "The owner did not answer, so the call was refused.";
    static final String DENY_REASON = "The owner denied this call.";

    // How long a newly shown sheet ignores taps.
    static final long TAP_GUARD_MS = 600;
    static boolean takesTaps(long shownMs, long nowMs) { return nowMs - shownMs >= TAP_GUARD_MS; }

    interface Clock { long nowMs(); }
    interface Responder { void answer(Request request, boolean allow, String reason); }

    static final class Request {
        final String id, tool, guardRuleId, guardReason;
        final LinkedHashMap<String,String> canonicalArgs, displayArgs;
        Request(String id, String tool, LinkedHashMap<String,String> canonicalArgs, LinkedHashMap<String,String> displayArgs) {
            this(id, tool, canonicalArgs, displayArgs, null, null);
        }
        Request(String id, String tool, LinkedHashMap<String,String> canonicalArgs, LinkedHashMap<String,String> displayArgs,
                String guardRuleId, String guardReason) {
            this.id = id; this.tool = tool;
            this.canonicalArgs = canonicalArgs == null ? new LinkedHashMap<String,String>() : canonicalArgs;
            this.displayArgs = displayArgs == null ? new LinkedHashMap<String,String>() : displayArgs;
            this.guardRuleId = guardRuleId; this.guardReason = guardReason;
        }
        boolean guarded() { return guardRuleId != null; }
    }

    private final Clock clock;
    private final Responder responder;
    private final ArrayDeque<Request> queue = new ArrayDeque<>();
    private final LinkedHashSet<String> sessionAllowed = new LinkedHashSet<>();
    private Request pending;
    private long deadlineMs;
    private Store.Profile profile;
    private String workspace, homeDir;
    private int timeoutSeconds = Store.DEFAULT_CONFIRM_TIMEOUT;

    Confirmations(Clock clock, Responder responder) {
        this.clock = clock;
        this.responder = responder;
    }

    void enqueue(Request request, Store.Profile activeProfile, String workspacePath, String homePath, int timeout) {
        if (request == null) return;
        profile = activeProfile;
        workspace = workspacePath;
        homeDir = homePath;
        timeoutSeconds = timeout > 0 ? timeout : Store.DEFAULT_CONFIRM_TIMEOUT;
        queue.add(request);
        drain();
    }

    private void drain() {
        if (pending != null) return;
        while (!queue.isEmpty()) {
            Request request = queue.poll();
            if (profile == null) { responder.answer(request, false, "No agent profile is active."); continue; }
            String pathError = Workspace.check(request.tool, request.canonicalArgs, workspace, homeDir);
            if (pathError != null) { responder.answer(request, false, pathError); continue; }
            Grants.Decision decision = Grants.check(profile, request.tool, request.canonicalArgs, sessionAllowed);
            if (Grants.BLOCK.equals(decision.action)) { responder.answer(request, false, decision.reason); continue; }
            // A guard hit always reaches the owner, even under Allow, a matching rule or For this session.
            if (!request.guarded() && Grants.ALLOW.equals(decision.action)) { responder.answer(request, true, null); continue; }
            pending = request;
            deadlineMs = clock.nowMs() + timeoutSeconds * 1000L;
            return;
        }
    }

    boolean hasPending() { return pending != null; }
    Request pending() { return pending; }
    long remainingMs() { return pending == null ? 0 : Math.max(0, deadlineMs - clock.nowMs()); }
    long remainingSeconds() { return (remainingMs() + 999) / 1000; }

    // Returns true when the countdown expired and the pending call was refused.
    boolean tick() {
        if (pending == null || clock.nowMs() < deadlineMs) return false;
        Request request = pending;
        pending = null;
        responder.answer(request, false, TIMEOUT_REASON);
        drain();
        return true;
    }

    void allowOnce() {
        Request request = pending;
        if (request == null) return;
        pending = null;
        responder.answer(request, true, null);
        drain();
    }

    void allowForSession() {
        Request request = pending;
        if (request == null) return;
        sessionAllowed.add(request.tool);
        pending = null;
        responder.answer(request, true, null);
        drain();
    }

    void deny(String reason) {
        Request request = pending;
        if (request == null) return;
        pending = null;
        responder.answer(request, false, reason == null || reason.isEmpty() ? DENY_REASON : reason);
        drain();
    }

    void clear() {
        queue.clear();
        pending = null;
        sessionAllowed.clear();
    }
}
