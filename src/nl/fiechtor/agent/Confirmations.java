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
        // Set for a phone tool the app is about to run, null for the gate's question about a call.
        final Map<String,Object> phoneArgs;
        // The notification, event or contact checked before asking; null for other tools.
        final PhoneTargets.Target phoneTarget;
        // The engine's tool call this is about, so the chat can mark it; empty if unknown.
        String callId = "";
        // True for a spoken routed command the app runs itself instead of the engine gate.
        boolean routed;
        // Extra line for the sheet and speech, e.g. what a duration will undo and when.
        String note = "";
        // Timed duration confirmation must reach the owner even when the primary tool is Allow.
        boolean forceConfirm;
        Request(String id, String tool, LinkedHashMap<String,String> canonicalArgs, LinkedHashMap<String,String> displayArgs) {
            this(id, tool, canonicalArgs, displayArgs, null, null, null);
        }
        Request(String id, String tool, LinkedHashMap<String,String> canonicalArgs, LinkedHashMap<String,String> displayArgs, Map<String,Object> phoneArgs) {
            this(id, tool, canonicalArgs, displayArgs, phoneArgs, null, null);
        }
        Request(String id, String tool, LinkedHashMap<String,String> canonicalArgs, LinkedHashMap<String,String> displayArgs,
                String guardRuleId, String guardReason) {
            this(id, tool, canonicalArgs, displayArgs, null, guardRuleId, guardReason);
        }
        Request(String id, String tool, LinkedHashMap<String,String> canonicalArgs, LinkedHashMap<String,String> displayArgs,
                Map<String,Object> phoneArgs, String guardRuleId, String guardReason) {
            this(id, tool, canonicalArgs, displayArgs, phoneArgs, guardRuleId, guardReason, null);
        }
        Request(String id, String tool, LinkedHashMap<String,String> canonicalArgs, LinkedHashMap<String,String> displayArgs,
                Map<String,Object> phoneArgs, String guardRuleId, String guardReason, PhoneTargets.Target phoneTarget) {
            this.id = id; this.tool = tool; this.phoneArgs = phoneArgs; this.phoneTarget = phoneTarget;
            this.canonicalArgs = canonicalArgs == null ? new LinkedHashMap<String,String>() : canonicalArgs;
            this.displayArgs = displayArgs == null ? new LinkedHashMap<String,String>() : displayArgs;
            this.guardRuleId = guardRuleId; this.guardReason = guardReason;
        }
        boolean guarded() { return guardRuleId != null; }
    }

    static final String SKILLS_ONLY = "This profile is not granted file reading; read only opens your own skill files.";

    private final Clock clock;
    private final Responder responder;
    private final ArrayDeque<Request> queue = new ArrayDeque<>();
    private final LinkedHashSet<String> sessionAllowed = new LinkedHashSet<>();
    private Request pending;
    private long deadlineMs;
    private Store.Profile profile;
    private String workspace, homeDir;
    private final ArrayList<String> readRoots = new ArrayList<>();
    private int timeoutSeconds = Store.DEFAULT_CONFIRM_TIMEOUT;

    Confirmations(Clock clock, Responder responder) {
        this.clock = clock;
        this.responder = responder;
    }

    // Folders outside the workspace that this session's read-only file tools may use.
    void readRoots(Collection<String> roots) {
        readRoots.clear();
        readRoots.addAll(roots);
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
            // Phone tools are checked by the bridge when they run; the gate must not approve them.
            if (request.phoneArgs == null && PhoneTools.isPhone(request.tool)) {
                responder.answer(request, false, "Only Agent Lab's phone bridge may call the " + request.tool + " tool.");
                continue;
            }
            if ("read".equals(request.tool) && request.phoneArgs == null) {
                // The session's own skill copies are read without a grant or a confirmation (#130).
                if (Workspace.inRoots(request.canonicalArgs, workspace, homeDir, readRoots)) { responder.answer(request, true, null); continue; }
                if (!readRoots.isEmpty() && !profile.grants.containsKey("read")) { responder.answer(request, false, SKILLS_ONLY); continue; }
            }
            String pathError;
            if (request.phoneArgs == null) pathError = Workspace.check(request.tool, request.canonicalArgs, workspace, homeDir, readRoots);
            else pathError = PhoneTools.tool(request.tool) == null ? "Unknown phone tool." : PhoneTools.problem(request.canonicalArgs);
            if (pathError != null) { responder.answer(request, false, pathError); continue; }
            Grants.Decision decision = Grants.check(profile, request.tool, request.canonicalArgs, sessionAllowed);
            if (Grants.BLOCK.equals(decision.action)) { responder.answer(request, false, decision.reason); continue; }
            // A guard hit always reaches the owner, even under Allow, a matching rule or For this session.
            if (!request.guarded() && !request.forceConfirm && Grants.ALLOW.equals(decision.action)) { responder.answer(request, true, null); continue; }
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

    // Refuses everything that waits, for a reply the owner stopped. Queued calls must not be
    // auto-allowed by drain() while the owner is stopping.
    void denyAll(String reason) {
        String why = reason == null || reason.isEmpty() ? DENY_REASON : reason;
        Request request = pending;
        pending = null;
        if (request != null) responder.answer(request, false, why);
        while (!queue.isEmpty()) responder.answer(queue.poll(), false, why);
    }


    // Refuses pending/queued calls that are not routed spoken commands, keeping a routed
    // confirmation (and any routed queue behind it) for its own answer.
    void denyUnrouted(String reason) {
        String why = reason == null || reason.isEmpty() ? DENY_REASON : reason;
        if (pending != null && !pending.routed) {
            Request request = pending;
            pending = null;
            responder.answer(request, false, why);
        }
        if (!queue.isEmpty()) {
            ArrayDeque<Request> kept = new ArrayDeque<>();
            for (Request request : queue) {
                if (request.routed) kept.add(request);
                else responder.answer(request, false, why);
            }
            queue.clear();
            queue.addAll(kept);
        }
        drain();
    }

    // Drops pending calls that are not spoken routed calls; a routed call keeps waiting for its answer.
    void clearUnrouted() {
        if (pending != null && !pending.routed) pending = null;
        if (!queue.isEmpty()) {
            ArrayDeque<Request> kept = new ArrayDeque<>();
            for (Request r : queue) if (r.routed) kept.add(r);
            queue.clear();
            queue.addAll(kept);
        }
        drain();
    }

    void clear() {
        queue.clear();
        pending = null;
        sessionAllowed.clear();
    }

    // Refuses waiting requests by id; the others keep waiting. Returns whether any was waiting.
    boolean deny(Collection<String> ids, String reason) {
        ArrayList<Request> refused = new ArrayList<>();
        if (pending != null && ids.contains(pending.id)) { refused.add(pending); pending = null; }
        for (Iterator<Request> it = queue.iterator(); it.hasNext();) {
            Request request = it.next();
            if (ids.contains(request.id)) { refused.add(request); it.remove(); }
        }
        for (Request request : refused) responder.answer(request, false, reason);
        if (!refused.isEmpty()) drain();
        return !refused.isEmpty();
    }

    // Removes waiting requests by id without answering them (the caller reports their outcome).
    boolean remove(Collection<String> ids) {
        if (ids == null || ids.isEmpty()) return false;
        boolean changed = false;
        if (pending != null && ids.contains(pending.id)) { pending = null; changed = true; }
        if (!queue.isEmpty()) {
            Iterator<Request> it = queue.iterator();
            while (it.hasNext()) {
                if (ids.contains(it.next().id)) { it.remove(); changed = true; }
            }
        }
        return changed;
    }
}
