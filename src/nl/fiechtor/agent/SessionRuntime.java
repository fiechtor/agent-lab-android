package nl.fiechtor.agent;

import android.os.SystemClock;
import org.json.*;
import java.io.File;
import java.time.ZonedDateTime;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

// One running or open session: its engine, chat entries, confirmations and run state.
// All mutable state is touched on the main thread.
final class SessionRuntime {
    final String id = UUID.randomUUID().toString();
    final SessionManager manager;
    final String profileId, profileName;
    final ChatModel chat = new ChatModel(this::redact);
    final Confirmations confirmations;
    final Ask asks;
    List<Todos.Task> todoTasks = new ArrayList<>();
    boolean todoExpanded;

    final boolean unattached;
    String sessionPath, sessionId = "";
    String status = "";
    boolean ready, starting, gateReady, bootOk, closed;
    boolean historyLoaded;
    boolean queued, running, stopping;
    boolean routeWasRestricted;
    long startMs;
    int runNumber;
    String queuedPrompt;
    WakeGuard.Session queuedGuard;
    boolean queuedSpoken, lastRunSpoken, queuedRouteFallback, routeFallbackPromptPending;
    boolean lastRunFailed;
    boolean lastRunSignIn;
    boolean configStale;
    private boolean pendingSignIn;
    private String pendingTokenError;
    private Engine.Config config;
    // MCP servers and skills this session started without. Kept apart so loading the history keeps them.
    private final ArrayList<String> mcpNotices = new ArrayList<>();
    private final ArrayList<String> skillNotices = new ArrayList<>();
    private final ArrayList<String> extensionNotices = new ArrayList<>();
    private Engine engine;
    private SkillCopies skillCopies;
    private ExtensionCopies extensionCopies;
    // Per session: the last routed spoken command, cleared whenever a message goes to the LLM.
    String previousRoutedCommand;
    private final HashMap<String,RoutedCall> routedCalls = new HashMap<>();
    // A cold start can slow the first Home Assistant and model calls; the whole routing wait
    // before falling back to the LLM is capped at about 20 s, shared by metadata and models.
    private static final long ROUTE_TOTAL_BUDGET_MS = 20000L;
    private static final int ROUTE_MODEL_TIMEOUT_MS = 15000;
    private static final int ROUTE_MCP_TIMEOUT_MS = 8000, ROUTE_METADATA_TIMEOUT_MS = 15000;
    // Bumped on every routed utterance and every message sent to the LLM; a route only records
    // the previous routed command while its generation is still current.
    private long routeGeneration;
    private final ArrayDeque<RoutedRequest> routeQueue = new ArrayDeque<>();
    private RoutedRequest activeRoute;

    private static final class RoutedRequest {
        LinkedHashMap<String,Object> trace;
        boolean traced;
        final String utterance, previous;
        final boolean spoken;
        final long generation;
        final WakeGuard.Session guard;
        RoutedRequest(String utterance, String previous, boolean spoken, long generation, WakeGuard.Session guard) {
            this.utterance = utterance; this.previous = previous; this.spoken = spoken; this.generation = generation;
            trace = RouteTrace.start(utterance, guard != null ? "wake" : spoken ? "spoken" : "typed", System.currentTimeMillis());
            this.guard = guard;
        }
        boolean restricted() { return guard != null && guard.restricted(); }
    }
    private static final class RoutedJob {
        final RoutedRequest request;
        final String routeId;
        final String serverId, serverUrl, sessionId;
        final int serverRevision;
        final LinkedHashMap<String,String> serverHeaders;
        final List<Routing.Prepared> calls;
        final ChatModel.Item owner, turn;
        final ChatModel viewChat;
        final Routing.Result[] results;
        final ChatModel.Part[] parts;
        final ChatModel.State[] states;
        final Routing.Prepared[] inverse;
        final long[] dueAt, inverseDueAt;
        final boolean anyTimed;
        final ArrayList<TimedCommands.Entry> scheduledEntries = new ArrayList<>();
        final String[] undoIds, undoSummaries;
        final boolean[] undoCancelled, undoSettled, started;
        int remaining;
        boolean finished, enqueuing, applied;
        RoutedJob(RoutedRequest request, String serverId, int serverRevision, String serverUrl, String sessionId,
                LinkedHashMap<String,String> serverHeaders, List<Routing.Prepared> calls, ChatModel.Item owner, ChatModel.Item turn,
                ChatModel viewChat, Routing.Prepared[] inverse, long[] dueAt, long[] inverseDueAt, boolean anyTimed) {
            this.request = request; this.routeId = UUID.randomUUID().toString();
            this.viewChat = viewChat;
            this.serverId = serverId; this.serverRevision = serverRevision;
            this.serverUrl = serverUrl; this.sessionId = sessionId;
            this.serverHeaders = serverHeaders; this.calls = calls; this.owner = owner; this.turn = turn;
            this.inverse = inverse; this.dueAt = dueAt; this.inverseDueAt = inverseDueAt;
            this.anyTimed = anyTimed;
            results = new Routing.Result[calls.size()];
            parts = new ChatModel.Part[calls.size()];
            states = new ChatModel.State[calls.size()];
            undoIds = new String[calls.size()];
            undoSummaries = new String[calls.size()];
            undoCancelled = new boolean[calls.size()];
            undoSettled = new boolean[calls.size()];
            started = new boolean[calls.size()];
            remaining = calls.size();
        }
    }
    private static final class RoutedCall {
        final String id;
        final RoutedJob job;
        final int index;
        final ChatModel.Part part;
        boolean started, decided, allowed;
        RoutedCall(String id, RoutedJob job, int index, ChatModel.Part part) {
            this.id = id; this.job = job; this.index = index; this.part = part;
        }
    }
    private static final class DecisionBox {
        final CountDownLatch latch = new CountDownLatch(1);
        volatile DecisionsClient.Reply reply;
        volatile long ms = -1;
        void done(DecisionsClient.Reply value) { reply = value; latch.countDown(); }
    }

    SessionRuntime(SessionManager manager, Engine.Config config, String profileId, String profileName, String sessionPath) {
        this(manager, config, profileId, profileName, sessionPath, false);
    }

    SessionRuntime(SessionManager manager, Engine.Config config, String profileId, String profileName, String sessionPath,
            boolean unattached) {
        this.manager = manager;
        this.config = config;
        this.profileId = profileId;
        this.profileName = profileName;
        this.sessionPath = sessionPath;
        this.unattached = unattached;
        this.confirmations = new Confirmations(
            new Confirmations.Clock() { public long nowMs() { return SystemClock.elapsedRealtime(); } },
            new Confirmations.Responder() {
                public void answer(Confirmations.Request request, boolean allow, String reason) {
                    if (request.routed) answerRouted(request, allow, reason);
                    else answerGate(request, allow, reason);
                }
            });
        this.asks = new Ask(
            new Ask.Clock() { public long nowMs() { return SystemClock.elapsedRealtime(); } },
            new Ask.Responder() {
                public void answer(Ask.Request request, String answer, boolean cancelled) {
                    if (closed || engine == null) return;
                    waiting(request.callId, false);
                    if (cancelled) engine.cancelExtension(request.id);
                    else engine.respondExtension(request.id, answer);
                }
            });
    }

    boolean usesServer(String serverId) { return config.mcp.servers.contains(serverId); }
    boolean usesSkill(String skillId) { return config != null && config.skillIds.contains(skillId); }
    // The / commands: the skills this session's engine was started with.
    List<Slash.Command> slashCommands() { return skillCopies == null ? Collections.<Slash.Command>emptyList() : skillCopies.commands; }
    boolean usesExtension(String extensionId) {
        if (config == null || extensionId == null) return false;
        for (ExtensionLibrary.Runtime ext : config.extensions) if (extensionId.equals(ext.id)) return true;
        return false;
    }

    void start() {
        starting = true;
        ready = false;
        bootOk = false;
        gateReady = false;
        historyLoaded = false;
        status = "Starting engine…";
        final Engine started = new Engine(manager.app, new Engine.Listener() {
            public void status(final String s) {
                manager.main.post(() -> { if (closed) return; status = s; manager.notifyRuntime(SessionRuntime.this); });
            }
            public void event(final JSONObject e) {
                manager.main.post(() -> { if (!closed) handle(e); });
            }
            public void failure(final String s) {
                manager.main.post(() -> { if (!closed) fail(s); });
            }
            public void skills(final SkillCopies copies) {
                manager.main.post(() -> {
                    if (closed) return;
                    skillCopies = copies;
                    confirmations.readRoots(copies.paths);
                    for (String notice : copies.notices) addSkillNotice(notice);
                    if (!copies.notices.isEmpty()) manager.notifyRuntime(SessionRuntime.this);
                });
            }
            public void extensions(final ExtensionCopies copies) {
                manager.main.post(() -> {
                    if (closed) return;
                    extensionCopies = copies;
                    for (String notice : copies.notices) addExtensionNotice(McpServers.clean(notice));
                    if (!copies.notices.isEmpty()) manager.notifyRuntime(SessionRuntime.this);
                });
            }
        });
        engine = started;
        for (String notice : config.mcp.notices) addMcpNotice(notice);
        for (String notice : config.skillNotices) addSkillNotice(notice);
        for (String notice : config.extensionNotices) addExtensionNotice(McpServers.clean(notice));
        started.start(config);
        manager.main.postDelayed(() -> {
            if (closed || !starting) return;
            final Engine old = engine;
            if (old != null) new Thread(() -> {
                old.closeAndWait();
                manager.main.post(() -> { if (engine == old) engine = null; });
            }, "timeout-engine").start();
            starting = false;
            ready = false;
            boolean hadRestricted = hasRestrictedWork();
            if (bootOk) { status = "Gate not loaded"; if (!hadRestricted) chat.notice("The gate extension did not load, so the session did not start."); }
            else { status = "Startup timeout"; if (!hadRestricted) chat.notice("Pi-Bolt did not respond to the runtime check within 60 seconds."); }
            if (hadRestricted) refuseDroppedRestricted("engine_not_ready");
            continueRouteQueue();
            manager.notifyRuntime(SessionRuntime.this);
        }, 60000);
    }

    // A wake prompt keeps its guard while it waits and is shown and titled only once it starts:
    // the phone may lock first, and then it leaves nothing.
    void queuePrompt(String text, boolean spoken, boolean routeFallback, WakeGuard.Session guard) {
        invalidateRouteContext();
        routeWasRestricted = false;
        if (guard == null) {
            chat.owner(text);
            manager.recordTitle(this, text);
        }
        queuedGuard = guard;
        queued = true;
        queuedPrompt = text;
        queuedSpoken = spoken;
        queuedRouteFallback = routeFallback;
        status = SessionNotices.STATUS_QUEUED;
        manager.notifyRuntime(this);
    }

    void clearQueued() {
        queuedPrompt = null;
        queuedSpoken = false;
        queuedRouteFallback = false;
        queuedGuard = null;
    }

    // A waiting wake prompt whose phone locked, even if unlocked again: feedback only.
    void dropRestrictedQueued() {
        WakeGuard.Session guard = queuedGuard;
        queued = false;
        clearQueued();
        status = "Engine ready";
        manager.wakeDecisionFeedback(profileId, guard, WakeGuard.unrouted(guard));
        manager.notifyRuntime(this);
        manager.routedFinished(this, "", true);
        manager.pruneIdle(this);
    }

    void startPrompt(String text, boolean append) { startPrompt(text, append, false, false); }

    void startPrompt(String text, boolean append, boolean spoken) { startPrompt(text, append, spoken, false); }

    void startPrompt(String text, boolean append, boolean spoken, boolean routeFallback) {
        invalidateRouteContext();
        routeWasRestricted = false;
        if (append) {
            chat.owner(text);
            manager.recordTitle(this, text);
        }
        queued = false;
        clearQueued();
        lastRunSpoken = spoken;
        running = true;
        runNumber++;
        stopping = false;
        lastRunFailed = false;
        lastRunSignIn = false;
        pendingSignIn = false;
        pendingTokenError = null;
        startMs = System.currentTimeMillis();
        status = SessionNotices.STATUS_WORKING;
        sendPromptToEngine(text, routeFallback);
        manager.notifyRuntime(this);
    }


    private void invalidateRouteContext() { routeGeneration++; previousRoutedCommand = null; }
    private void sendPromptToEngine(String text, boolean routeFallback) {
        if (engine == null || closed) {
            fail("Engine not started");
            return;
        }
        routeFallbackPromptPending = routeFallback;
        if (routeFallback) engine.prompt(Routing.fallbackRouteCommand(text, lastRunSpoken));
        else engine.prompt(Voice.enginePrompt(Slash.engineText(text, slashCommands()), lastRunSpoken));
    }

    // Explicit Stop (chat button or ongoing-notification action): stops the LLM reply and
    // cancels routed planning, pending routed confirmations and queued routed commands.
    void requestStop() {
        boolean stopQueued = queued;
        if (stopQueued) {
            manager.cancelQueued(this);
            chat.notice("Stopped before it ran.");
        }
        boolean stopRunning = running && !stopping;
        if (!stopQueued && !stopRunning && !hasRoutedWork() && !confirmations.hasPending()) return;
        String reason = stopRunning ? "The owner stopped this reply." : "The owner stopped this command.";
        if (stopRunning) {
            stopping = true;
            status = SessionNotices.STATUS_STOPPING;
        }
        cancelRoutedWork(reason);
        if (stopRunning) {
            manager.phoneAccess.cancel(this);
            if (asks.hasPending()) asks.cancel();
            if (engine != null) engine.abort();
        }
        manager.confirmationChanged(this);
        if (asks.hasPending()) manager.askChanged(this);
        manager.notifyRuntime(this);
    }

    // Voice mic tap: stops only the LLM reply (or queued prompt); routed work is left alone,
    // and routed confirmations stay pending while LLM confirmations are refused.
    void requestReplyStop() {
        if (queued) {
            manager.cancelQueued(this);
            chat.notice("Stopped before it ran.");
            manager.notifyRuntime(this);
            return;
        }
        if (!running || stopping) return;
        stopping = true;
        status = SessionNotices.STATUS_STOPPING;
        if (confirmations.hasPending()) confirmations.denyUnrouted("The owner stopped this reply.");
        manager.phoneAccess.cancel(this);
        if (asks.hasPending()) asks.cancel();
        if (engine != null) engine.abort();
        manager.confirmationChanged(this);
        if (asks.hasPending()) manager.askChanged(this);
        manager.notifyRuntime(this);
    }

    private String stoppedBeforeNotice(String utterance) {
        String shown = utterance == null ? "" : utterance.replaceAll("\\s+", " ").trim();
        if (shown.length() > 120) shown = shown.substring(0, 119) + "…";
        return "Stopped before it ran." + (shown.isEmpty() ? "" : " \"" + shown + "\"");
    }

    // STOP on the ongoing notification cancels the active routed planning/confirmations and
    // every queued route; pending routed confirmations become refused and nothing is sent.
    private void cancelRoutedWork(String reason) {
        boolean changed = false;
        if (!routeQueue.isEmpty()) {
            for (RoutedRequest req : routeQueue) {
                if (req.restricted()) manager.wakeDecisionFeedback(profileId, req.guard, WakeGuard.stopped(req.guard));
                else chat.notice(stoppedBeforeNotice(req.utterance));
            }
            routeQueue.clear();
            changed = true;
        }
        if (activeRoute != null && routedCalls.isEmpty()) {
            RoutedRequest req = activeRoute;
            activeRoute = null;
            chat.clearRouteNotice();
            if (req.restricted()) {
                manager.wakeDecisionFeedback(profileId, req.guard, WakeGuard.stopped(req.guard));
                manager.restrictedFinished(this, "", false);
            } else {
                chat.notice(stoppedBeforeNotice(req.utterance));
                manager.routedFinished(this, "", true);
            }
            changed = true;
        }
        if (confirmations.hasPending()) {
            confirmations.denyAll(reason);
            changed = true;
        }
        if (closed) return;
        refreshRestrictedFlag();
        if (changed) {
            manager.confirmationChanged(this);
            continueRouteQueue();
        }
    }

    void tickConfirm() {
        if (!confirmations.hasPending()) return;
        // A command that began unlocked and needs Ask is refused once the phone locks, instead of
        // waiting in the chat and keeping later locked commands out.
        ArrayList<String> locked = new ArrayList<>();
        for (RoutedCall rc : routedCalls.values()) if (rc.job.request.restricted()) locked.add(rc.id);
        if (confirmations.deny(locked, WakeGuard.UNLOCK_MESSAGE) | confirmations.tick()) manager.confirmationChanged(this);
    }

    void tickAsk() {
        if (asks.hasPending() && asks.tick()) manager.askChanged(this);
    }

    void failQueued(String reason) {
        queued = false;
        clearQueued();
        status = "Engine error";
        chat.notice(reason);
    }

    // ---- routed spoken commands ----

    void routeSpoken(final String utterance) { routeSpoken(utterance, true); }

    // In-app voice mode and typed messages: no wake guard at all (same as master).
    void routeSpoken(final String utterance, boolean spoken) {
        routeSpoken(utterance, spoken, null);
    }

    // A wake-originated prompt carries its speaker/lock facts as a guard all the way.
    void routeSpoken(final String utterance, boolean spoken, WakeGuard.Session guard) {
        if (closed || utterance == null || utterance.trim().isEmpty()) return;
        routeGeneration++;
        String said = utterance.trim();
        String previous = WakeGuard.previousCommand(guard, previousRoutedCommand);
        RoutedRequest req = new RoutedRequest(said, previous, spoken, routeGeneration, guard);
        if (guard != null) routeWasRestricted = routeWasRestricted || req.restricted();
        else routeWasRestricted = false;
        if (WakeGuard.records(guard)) previousRoutedCommand = null;
        routeQueue.add(req);
        if (req.restricted()) manager.notifyRuntime(this);
        else {
            chat.routeNotice(spoken ? "Routing spoken command…" : "Routing…");
            manager.notifyRuntime(this);
        }
        startNextRoute();
    }

    // A wake command from the locked-phone restricted path: never LLM, never saved, no confirmations.
    void routeSpokenRestricted(String utterance, WakeGuard.Session guard) {
        if (closed || utterance == null || utterance.trim().isEmpty()
                || guard == null || !guard.restricted()) return;
        routeGeneration++;
        String said = utterance.trim();
        RoutedRequest req = new RoutedRequest(said, null, true, routeGeneration, guard);
        routeWasRestricted = true;
        routeQueue.add(req);
        armRestrictedDeadline();
        manager.notifyRuntime(this);
        startNextRoute();
    }

    // A restricted engine that never becomes ready must refuse its command, not wait forever.
    private void armRestrictedDeadline() {
        manager.main.postDelayed(() -> {
            if (closed) return;
            if (!WakeGuard.restrictedDeadlineExpired(hasRestrictedWork(), ready)) return;
            refuseDroppedRestricted("engine_not_ready");
            continueRouteQueue();
            manager.notifyRuntime(this);
        }, WakeGuard.RESTRICTED_START_DEADLINE_MS);
    }

    // What the router did with a message it looked at, or why it did not look.
    private void traceDone(RoutedRequest req, String outcome, String reason) {
        if (req.traced) return;
        req.traced = true;
        req.trace.put("ms", System.currentTimeMillis() - ((Number) req.trace.get("at")).longValue());
        saveTrace(req.trace, outcome, reason, req.restricted());
    }

    void traceSkipped(String utterance, boolean spoken, String reason) {
        saveTrace(RouteTrace.start(utterance.trim(), spoken ? "spoken" : "typed", System.currentTimeMillis()),
            RouteTrace.SKIPPED, reason, false);
    }

    // A locked-phone command keeps no words and nothing in the chat.
    private void saveTrace(LinkedHashMap<String,Object> trace, String outcome, String reason, boolean restricted) {
        trace.put("outcome", outcome);
        if (reason != null) trace.put("reason", reason);
        if (restricted) trace.put("utterance", "");
        else trace.put("nth", chat.ownerCount((String) trace.get("utterance")));
        android.util.Log.i("AgentLabRouting", "Routing outcome=" + outcome + (reason == null ? "" : " reason=" + reason)
            + (trace.get("ms") == null ? "" : " (" + trace.get("ms") + " ms)"));
        File dir = manager.profileDir(profileId);
        if (dir == null || unattached) return;
        RouteTrace.append(dir, restricted ? "locked" : traceSession(), trace);
        if (!restricted) chat.addRoute(trace);
    }

    private String traceSession() {
        if (sessionId != null && !sessionId.isEmpty()) return sessionId;
        if (sessionPath == null || sessionPath.isEmpty()) return "";
        return RouteSessions.sessionIdFromName(new File(sessionPath).getName());
    }

    boolean routePlanning() { return activeRoute != null || !routeQueue.isEmpty(); }

    // Runs one routed request at a time; later spoken commands wait instead of racing the
    // previous one and finishing in any order.
    private void startNextRoute() {
        if (closed || activeRoute != null) return;
        final RoutedRequest req = routeQueue.poll();
        if (req == null) { chat.clearRouteNotice(); manager.notifyRuntime(this); return; }
        activeRoute = req;
        if (!ready) {
            if (req.restricted() && starting && !closed) {
                // Headless wake: wait for the engine it started, then route without any LLM fallback.
                activeRoute = null;
                routeQueue.addFirst(req);
                return;
            }
            fallbackOnMain(req, "engine_not_ready"); return;
        }
        final Store store = manager.store;
        final Store.Profile profile = store == null ? null : store.findProfile(profileId);
        final McpServers.Server server = store == null ? null : store.homeAssistantServer();
        if (profile == null || server == null || server.keyError
                || !Routing.usesServer(store, profile, server)) {
            fallbackOnMain(req, profile == null ? "profile_missing"
                : server == null ? "home_assistant_server_missing"
                : server.keyError ? "home_assistant_server_key_error"
                : "home_assistant_server_not_selected");
            return;
        }
        if (req.restricted() && !profile.routeSimpleCommands) {
            fallbackOnMain(req, "routing_disabled");
            return;
        }
        if (req.restricted() && WakeGuard.speakerPolicy(req.guard) == WakeGuard.SpeakerPolicy.REFUSED) {
            refuseRestricted(req, WakeGuard.speakerMismatch(req.guard));
            return;
        }
        final Store.Provider decisionProvider = store.decisionProvider();
        final String decisionModel = store.decisionModel;
        final String decisionBase = decisionProvider == null ? "" : decisionProvider.decisionBase();
        if (decisionProvider == null || decisionProvider.keyError || decisionProvider.needsSignIn()
                || !decisionProvider.decisionAllowed()
                || decisionBase == null || decisionBase.isEmpty()
                || (!decisionProvider.isOAuth() && decisionProvider.key == null)) {
            fallbackOnMain(req, "decision_provider_unavailable");
            return;
        }
        if (decisionModel == null || decisionModel.trim().isEmpty()) {
            fallbackOnMain(req, "decision_model_unset");
            return;
        }
        final Store.Provider extractionProvider = store.extractionProvider();
        final String extractionModel = store.extractionModel;
        final String extractionBase = extractionProvider == null ? "" : extractionProvider.decisionBase();
        final boolean hasExtraction = extractionProvider != null && !extractionProvider.keyError
            && !extractionProvider.needsSignIn()
            && extractionProvider.decisionAllowed()
            && extractionBase != null && !extractionBase.isEmpty()
            && (extractionProvider.isOAuth() || extractionProvider.key != null)
            && extractionModel != null && !extractionModel.trim().isEmpty();
        final String decBase = decisionBase, decKey = decisionProvider.key;
        final boolean decOAuth = decisionProvider.isOAuth();
        final String decProviderId = decisionProvider.id, decEngine = decisionProvider.engineId();
        final boolean decCustom = decisionProvider.custom();
        final String extBase = hasExtraction ? extractionBase : null;
        final String extKey = hasExtraction ? extractionProvider.key : null;
        final boolean extOAuth = hasExtraction && extractionProvider.isOAuth();
        final String extProviderId = hasExtraction ? extractionProvider.id : "";
        final String extEngine = hasExtraction ? extractionProvider.engineId() : "";
        final boolean extCustom = hasExtraction && extractionProvider.custom();
        final String serverUrl = server.url;
        final LinkedHashMap<String,String> serverHeaders = new LinkedHashMap<>(server.headers);
        new Thread(() -> runRoute(req, serverUrl, serverHeaders,
            decOAuth, decProviderId, decEngine, decCustom, decBase, decKey, decisionModel.trim(),
            extOAuth, extProviderId, extEngine, extCustom, extBase, extKey, hasExtraction ? extractionModel.trim() : null), "route-command").start();
    }

    private void runRoute(RoutedRequest req, String serverUrl,
            LinkedHashMap<String,String> headers,
            boolean decOAuth, String decProviderId, String decEngine, boolean decCustom,
            String decBaseIn, String decKeyIn, String decModel,
            boolean extOAuth, String extProviderId, String extEngine, boolean extCustom,
            String extBaseIn, String extKeyIn, String extModel) {
        try {
            String resolvedDecKey = decKeyIn, resolvedDecBase = decBaseIn;
            if (decOAuth) {
                try {
                    resolvedDecKey = manager.auth.accessToken(decProviderId);
                    resolvedDecBase = ModelCatalog.decisionBaseFor(decEngine, decCustom, decBaseIn, resolvedDecKey);
                } catch (AuthManager.AuthError e) {
                    fallbackFromWorker(req, "decision_provider_unavailable");
                    return;
                }
                if (resolvedDecBase == null || resolvedDecBase.isEmpty()) {
                    fallbackFromWorker(req, "decision_provider_unavailable");
                    return;
                }
            }
            String resolvedExtKey = extKeyIn, resolvedExtBase = extBaseIn;
            if (extOAuth) {
                try {
                    resolvedExtKey = manager.auth.accessToken(extProviderId);
                    resolvedExtBase = ModelCatalog.decisionBaseFor(extEngine, extCustom, extBaseIn, resolvedExtKey);
                } catch (AuthManager.AuthError e) {
                    resolvedExtBase = null;
                    resolvedExtKey = null;
                }
                if (resolvedExtBase == null || resolvedExtBase.isEmpty()) {
                    resolvedExtBase = null;
                    resolvedExtKey = null;
                }
            }
            final String decBase = resolvedDecBase, decKey = resolvedDecKey;
            final String extBase = resolvedExtBase, extKey = resolvedExtKey;
            final long routeDeadline = System.currentTimeMillis() + ROUTE_TOTAL_BUDGET_MS;
            final long homeStart = System.currentTimeMillis();
            Routing.LiveContextRead read = Routing.readLiveContext(
                (timeoutMs, totalMs) -> McpClient.callTool(serverUrl, headers, Routing.LIVE_CONTEXT,
                    Collections.<String,Object>emptyMap(), timeoutMs, totalMs),
                headers.values(), routeDeadline, ROUTE_METADATA_TIMEOUT_MS);
            req.trace.put("homeMs", System.currentTimeMillis() - homeStart);
            if (!read.ok()) { fallbackFromWorker(req, read.failure); return; }
            Routing.Home home = read.home;
            req.trace.put("devices", home.devices.size());
            android.util.Log.i("AgentLabRouting", "Read " + home.devices.size() + " devices in "
                + req.trace.get("homeMs") + " ms");
            Router router = new Router(home.areas, home.devices,
                WakeGuard.previousCommand(req.guard, req.previous), req.utterance);
            final Map<String,Object> decisionQuestions = router.decisionQuestions();
            final Map<String,Object> extractionQuestions = Router.extractionQuestions();
            long remaining = routeDeadline - System.currentTimeMillis();
            if (remaining <= 0) { fallbackFromWorker(req, "routing_deadline"); return; }
            final int modelTimeout = (int) Math.min((long) ROUTE_MODEL_TIMEOUT_MS, Math.max(1L, remaining));
            final DecisionBox decision = new DecisionBox();
            Thread decisionThread = new Thread(() -> askInto(decision, "decision",
                decBase, decKey, decModel, router.state(), decisionQuestions, modelTimeout),
                "route-decision");
            decisionThread.setDaemon(true);
            decisionThread.start();
            final DecisionBox extraction = new DecisionBox();
            if (extBase != null) {
                Thread extractionThread = new Thread(() -> askInto(extraction, "extraction",
                    extBase, extKey, extModel, router.state(), extractionQuestions, modelTimeout),
                    "route-extraction");
                extractionThread.setDaemon(true);
                extractionThread.start();
            }
            DecisionsClient.Reply decided = await(decision, routeDeadline);
            req.trace.put("decision", RouteTrace.call(decModel, decision.ms, decided));
            if (decided == null) { fallbackFromWorker(req, "decision_model_timed_out"); return; }
            if (!decided.ok()) { fallbackFromWorker(req, "decision_model_failed"); return; }
            Router.Outcome outcome = router.sort(decided.answers);
            if (outcome.kind == Router.Outcome.Kind.VALUES) {
                if (extBase == null) { fallbackFromWorker(req, "extraction_provider_unavailable"); return; }
                DecisionsClient.Reply values = await(extraction, routeDeadline);
                req.trace.put("extraction", RouteTrace.call(extModel, extraction.ms, values));
                if (values == null) { fallbackFromWorker(req, "extraction_model_timed_out"); return; }
                if (!values.ok()) { fallbackFromWorker(req, "extraction_model_failed"); return; }
                outcome = router.finish(decided.answers, values.answers, ZonedDateTime.now());
            } else if (extBase != null) {
                LinkedHashMap<String,Object> spare = RouteTrace.call(extModel, extraction.ms,
                    extraction.latch.getCount() == 0 ? extraction.reply : null);
                spare.put("unused", true);
                req.trace.put("extraction", spare);
            }
            if (outcome.kind != Router.Outcome.Kind.ACT || outcome.calls.isEmpty()) {
                fallbackFromWorker(req, outcome.kind == Router.Outcome.Kind.LLM
                    ? "router_handed_to_llm" : "router_no_action");
                return;
            }
            final List<Router.Call> calls = outcome.calls;
            manager.main.post(() -> deliverRouteCalls(req, calls));
        } catch (Throwable e) {
            fallbackFromWorker(req, "router_error_" + e.getClass().getSimpleName());
        }
    }

    private static void askInto(DecisionBox box, String kind, String base, String key, String model,
            String state, Map<String,Object> questions, int timeoutMs) {
        long start = System.currentTimeMillis();
        DecisionsClient.Reply reply = askModel(base, key, model, state, questions, timeoutMs);
        box.ms = System.currentTimeMillis() - start;
        // Never the utterance, key or headers: only the model, timing and its answers or error.
        android.util.Log.i("AgentLabRouting", kind + " model " + model + " after " + box.ms + " ms: "
            + (reply == null ? "no answer" : reply.ok() ? "HTTP " + reply.status + " "
                + RouteTrace.answers(reply.answers) : "HTTP " + reply.status + " " + reply.error));
        box.done(reply);
    }

    private static DecisionsClient.Reply askModel(String base, String key, String model, String state,
            Map<String,Object> questions, int timeoutMs) {
        try {
            return new DecisionsClient(base, key, timeoutMs).ask(model, state, questions);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static DecisionsClient.Reply await(DecisionBox box, long deadline) {
        long remaining = deadline - System.currentTimeMillis();
        if (remaining <= 0) return box.latch.getCount() == 0 ? box.reply : null;
        try {
            return box.latch.await(remaining, TimeUnit.MILLISECONDS) ? box.reply : null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    private void deliverRouteCalls(RoutedRequest req, List<Router.Call> calls) {
        if (closed || activeRoute != req) return;
        finishRoutePipeline(req, calls);
    }

    private void finishRoutePipeline(RoutedRequest req, List<Router.Call> calls) {
        Store store = manager.store;
        Store.Profile profile = store == null ? null : store.findProfile(profileId);
        McpServers.Server server = store == null ? null : store.homeAssistantServer();
        if (profile == null || server == null || server.keyError || !profile.routeSimpleCommands
                || !Routing.usesServer(store, profile, server)) {
            fallbackOnMain(req, profile == null ? "profile_missing"
                : server == null ? "home_assistant_server_missing"
                : server.keyError ? "home_assistant_server_key_error"
                : !profile.routeSimpleCommands ? "routing_disabled"
                : "home_assistant_server_not_selected");
            return;
        }
        List<Routing.Prepared> prepared;
        if (req.restricted()) {
            WakeGuard.Plan plan = WakeGuard.plan(req.guard, profile, server, calls);
            if (!plan.allowed()) {
                refuseRestricted(req, plan.refusal());
                return;
            }
            prepared = plan.prepared();
        } else {
            prepared = Routing.prepare(profile, server, calls);
            if (prepared == null) {
                fallbackOnMain(req, "tools_not_granted");
                return;
            }
        }
        boolean anyTimed = false;
        for (Routing.Prepared p : prepared) anyTimed |= Routing.isTimed(p);
        if (anyTimed && !manager.canScheduleExactAlarms()) {
            String reason = "Timed commands need Alarms & reminders access. Allow it in Settings > Routing.";
            if (req.restricted()) {
                refuseRestricted(req, WakeGuard.fallback(req.guard, "routing_disabled"));
                return;
            }
            refuseRouted(req, prepared, reason);
            manager.promptExactAlarm(reason);
            return;
        }
        for (Routing.Prepared p : prepared) {
            if (p.call.forSeconds > 0 && Routing.inverse(profile, server, p) == null) {
                String reason = "This profile is not granted the tool needed to undo the change later.";
                if (req.restricted()) {
                    refuseRestricted(req, WakeGuard.unrouted(req.guard));
                    return;
                }
                refuseRouted(req, prepared, reason);
                return;
            }
        }
        startRouted(req, prepared, server, new LinkedHashMap<>(server.headers));
    }

    private void startRouted(RoutedRequest req, List<Routing.Prepared> prepared, McpServers.Server server,
            LinkedHashMap<String,String> serverHeaders) {
        Store.Profile profile = manager.store == null ? null : manager.store.findProfile(profileId);
        if (profile == null) { fallbackOnMain(req, "profile_missing"); return; }
        int n = prepared.size();
        Routing.Prepared[] inverse = new Routing.Prepared[n];
        long[] dueAt = new long[n], inverseDueAt = new long[n];
        String[] notes = new String[n];
        boolean[] forceConfirm = new boolean[n];
        boolean anyTimed = false;
        for (int i = 0; i < n; i++) {
            Routing.Prepared p = prepared.get(i);
            if (p.call.at != null) {
                anyTimed = true;
                dueAt[i] = p.call.at.toInstant().toEpochMilli();
                notes[i] = "Runs " + TimedCommands.at(dueAt[i]) + " without asking again.";
            } else if (p.call.forSeconds > 0) {
                anyTimed = true;
                inverse[i] = Routing.inverse(profile, server, p);
                if (inverse[i] == null) {
                    refuseRouted(req, prepared,
                        "This profile is not granted the tool needed to undo the change later.");
                    return;
                }
                notes[i] = Routing.durationNote(p.call, inverse[i].call, p.call.forSeconds);
                String primaryLevel = profile.grants.get(p.engineTool), inverseLevel = profile.grants.get(inverse[i].engineTool);
                forceConfirm[i] = Store.GRANT_ASK.equals(primaryLevel) || Store.GRANT_ASK.equals(inverseLevel);
            }
        }
        traceDone(req, anyTimed ? RouteTrace.SCHEDULED : RouteTrace.ACTED, null);
        boolean record = WakeGuard.records(req.guard);
        ChatModel view = record ? chat : new ChatModel(this::redact);
        if (record) {
            chat.clearRouteNotice();
            if (!WakeGuard.recordsAtEnd(req.guard)) manager.recordTitle(this, req.utterance);
        }
        ChatModel.Item owner = view.spokenOwner(req.utterance);
        ChatModel.Item turn = view.routedTurn();
        RoutedJob job = new RoutedJob(req, server.id, server.urlRevision, server.url, sessionId,
            serverHeaders, prepared, owner, turn, view, inverse, dueAt, inverseDueAt, anyTimed);
        ArrayList<Confirmations.Request> requests = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            Routing.Prepared p = prepared.get(i);
            String callId = "route-" + UUID.randomUUID().toString();
            ChatModel.Part part = view.routedCall(turn, callId, p.engineTool, p.call.args);
            view.routedCall(turn, part, ChatModel.State.WAITING, "", "");
            job.parts[i] = part;
            RoutedCall routed = new RoutedCall(callId, job, i, part);
            routedCalls.put(callId, routed);
            Confirmations.Request request = new Confirmations.Request(callId, p.engineTool, p.canonical, p.display);
            request.callId = callId;
            request.routed = true;
            if (notes[i] != null) request.note = notes[i];
            request.forceConfirm = forceConfirm[i];
            requests.add(request);
        }
        if (record) {
            manager.notifyDelta(this);
            journalRoutedSnapshot(job);
        }
        if (req.restricted()) {
            // No confirmation is queued, shown or answerable: WakeGuard.plan already proved
            // every call and later undo allowed without one. Nothing touches the session chat.
            for (RoutedCall rc : routedCalls.values()) if (rc.job == job) { rc.decided = true; rc.allowed = true; }
            job.enqueuing = false;
            if (anyTimed) applyTimedBatch(job);
            else for (int i = 0; i < n; i++) {
                RoutedCall rc = routedCalls.get(job.parts[i] == null ? "" : job.parts[i].callId);
                if (rc != null) beginRoutedCall(rc, prepared.get(i));
            }
            return;
        }
        String workspace = engine != null ? engine.workspaceFor(profileId) : null;
        String home = engine != null ? engine.homeFor(profileId) : null;
        int timeout = manager.store == null ? Store.DEFAULT_CONFIRM_TIMEOUT : manager.store.confirmTimeoutSeconds;
        job.enqueuing = true;
        for (Confirmations.Request request : requests) {
            if (job.applied || job.finished) break;
            confirmations.enqueue(request, profile, workspace, home, timeout);
        }
        job.enqueuing = false;
        if (anyTimed) maybeApplyTimedBatch(job);
        if (confirmations.hasPending()) manager.confirmationChanged(this);
        else manager.notifyDelta(this);
    }

    // Starts one already allowed routed call and journals it before it is sent.
    private void beginRoutedCall(RoutedCall routed, Routing.Prepared prepared) {
        RoutedJob job = routed.job;
        if (job.finished || routed.started) return;
        routed.started = true;
        job.started[routed.index] = true;
        if (!job.request.restricted()) {
            journalRoutedSnapshot(job);
            job.viewChat.routedCall(job.turn, routed.part, ChatModel.State.RUNNING, "", "");
            manager.notifyDelta(this);
        }
        startRoutedNetwork(job, routed, prepared);
    }

    private void refuseRouted(RoutedRequest req, List<Routing.Prepared> prepared, String reason) {
        if (closed || activeRoute != req) return;
        traceDone(req, RouteTrace.REFUSED, reason);
        if (req.restricted()) { refuseRestricted(req, WakeGuard.fallback(req.guard, "router_no_action")); return; }
        chat.clearRouteNotice();
        manager.recordTitle(this, req.utterance);
        ChatModel.Item owner = chat.spokenOwner(req.utterance);
        ChatModel.Item turn = chat.routedTurn();
        ArrayList<Routing.Result> results = new ArrayList<>();
        ArrayList<Object> callList = new ArrayList<>();
        for (Routing.Prepared p : prepared) {
            String callId = "route-" + UUID.randomUUID().toString();
            ChatModel.Part part = chat.routedCall(turn, callId, p.engineTool, p.call.args);
            chat.routedCall(turn, part, ChatModel.State.NOT_RUN, reason, reason);
            results.add(new Routing.Result(false, "", reason));
            LinkedHashMap<String,Object> entry = new LinkedHashMap<>();
            entry.put("callId", callId);
            entry.put("tool", p.engineTool);
            entry.put("args", p.call.args);
            entry.put("state", ChatModel.State.NOT_RUN.name());
            entry.put("output", reason);
            entry.put("reason", reason);
            callList.add(entry);
        }
        String answer = "Not scheduled: " + reason;
        chat.routedAnswer(turn, answer);
        manager.notifyDelta(this);
        LinkedHashMap<String,Object> details = new LinkedHashMap<>();
        details.put("routeId", UUID.randomUUID().toString());
        details.put("utterance", req.utterance);
        details.put("calls", callList);
        details.put("answer", answer);
        LinkedHashMap<String,Object> payload = new LinkedHashMap<>();
        payload.put("context", Routing.notRunContextText(req.utterance, prepared, results));
        payload.put("details", details);
        manager.recordRoutedSession(this, sessionId, req.utterance, (String) payload.get("context"), details);
        sendRouteContext(payload);
        endActiveRoute(req);
        manager.routedFinished(this, req.spoken ? answer : "", true);
        continueRouteQueue();
    }

    private void answerRouted(final Confirmations.Request request, boolean allow, String reason) {
        if (closed) return;
        final RoutedCall routed = routedCalls.get(request.id);
        if (routed == null) return;
        RoutedJob job = routed.job;
        if (job.anyTimed) { answerTimedRouted(routed, request, allow, reason); return; }
        if (!allow) {
            String why = reason == null || reason.isEmpty() ? Confirmations.DENY_REASON : reason;
            finishRoutedCall(routed, new Routing.Result(false, "", ChatModel.REFUSED + why), ChatModel.State.REFUSED);
            return;
        }
        Store store = manager.store;
        Store.Profile current = store == null ? null : store.findProfile(profileId);
        McpServers.Server server = store == null ? null : store.findServer(job.serverId);
        String level = current == null ? null : current.grants.get(request.tool);
        if (current == null || !Store.GRANT_ASK.equals(level) && !Store.GRANT_ALLOW.equals(level)) {
            finishRoutedCall(routed, new Routing.Result(false, "",
                ChatModel.REFUSED + "This profile is not granted the " + request.tool + " tool."), ChatModel.State.REFUSED);
            return;
        }
        if (server == null || !Routing.usesServer(store, current, server)) {
            finishRoutedCall(routed, new Routing.Result(false, "",
                ChatModel.REFUSED + "The Home Assistant server is no longer selected for this profile."), ChatModel.State.REFUSED);
            return;
        }
        routed.started = true;
        job.started[routed.index] = true;
        final Routing.Prepared prepared = job.calls.get(routed.index);
        if (!job.request.restricted()) {
            journalRoutedSnapshot(job);
            job.viewChat.routedCall(job.turn, routed.part, ChatModel.State.RUNNING, "", "");
            manager.notifyDelta(this);
        }
        startRoutedNetwork(job, routed, prepared);
    }

    private void startRoutedNetwork(final RoutedJob job, final RoutedCall routed, final Routing.Prepared prepared) {
        new Thread(() -> {
            // Re-check right before each call is sent; a phone locked in between is restricted.
            if (job.request.guard != null && job.request.guard.beforeCall()) {
                if (WakeGuard.speakerPolicy(job.request.guard) == WakeGuard.SpeakerPolicy.REFUSED) {
                    manager.main.post(() -> finishRoutedCall(routed, new Routing.Result(false, "", WakeGuard.SPEAKER_REFUSAL), ChatModel.State.REFUSED));
                    return;
                }
                Store.Profile current = manager.store == null ? null : manager.store.findProfile(profileId);
                WakeGuard.GrantCheck grant = current == null ? null
                    : WakeGuard.checkGrant(current, prepared.engineTool, prepared.canonical);
                if (grant == null || !grant.allowed()) {
                    String why = grant == null ? WakeGuard.PROFILE_MESSAGE : grant.message;
                    manager.main.post(() -> {
                        if (closed) return;
                        finishRoutedCall(routed, new Routing.Result(false, "", why), ChatModel.State.REFUSED);
                    });
                    return;
                }
            }
            Routing.Result result;
            try {
                McpClient.CallResult callResult = McpClient.callTool(job.serverUrl, job.serverHeaders,
                    prepared.call.tool, prepared.call.args, ROUTE_MCP_TIMEOUT_MS, ROUTE_MCP_TIMEOUT_MS);
                String text = McpServers.redact(callResult.text, job.serverHeaders.values());
                result = Routing.result(text, callResult.isError, prepared.call);
            } catch (Exception e) {
                result = Routing.callFailure(e, job.serverHeaders.values());
            }
            Routing.Result done = result;
            ChatModel.State endState = done.ok ? ChatModel.State.DONE
                : done.maybeHappened ? ChatModel.State.UNKNOWN : ChatModel.State.FAILED;
            manager.main.post(() -> {
                if (closed) {
                    if (job.undoIds[routed.index] == null) return;
                    Routing.Result settled = settleUndo(job, routed.index, done);
                    job.results[routed.index] = settled;
                    job.states[routed.index] = endState;
                    reportClosedPrimary(job, routed.index, settled, endState, System.currentTimeMillis());
                    return;
                }
                finishRoutedCall(routed, done, endState);
            });
        }, "route-call").start();
    }

    private void answerTimedRouted(final RoutedCall routed, final Confirmations.Request request,
            boolean allow, String reason) {
        RoutedJob job = routed.job;
        if (job.applied || job.finished) return;
        if (!allow) {
            String why = reason == null || reason.isEmpty() ? Confirmations.DENY_REASON : reason;
            denyTimedBatch(job, routed, ChatModel.REFUSED + why,
                "Another part of this command was refused, so nothing was scheduled.");
            return;
        }
        Store store = manager.store;
        Store.Profile current = store == null ? null : store.findProfile(profileId);
        McpServers.Server server = store == null ? null : store.findServer(job.serverId);
        String level = current == null ? null : current.grants.get(request.tool);
        if (current == null || !Store.GRANT_ASK.equals(level) && !Store.GRANT_ALLOW.equals(level)) {
            denyTimedBatch(job, routed, ChatModel.REFUSED + "This profile is not granted the " + request.tool + " tool.",
                "Another part of this command was refused, so nothing was scheduled.");
            return;
        }
        if (server == null || !Routing.usesServer(store, current, server)) {
            denyTimedBatch(job, routed,
                ChatModel.REFUSED + "The Home Assistant server is no longer selected for this profile.",
                "Another part of this command was refused, so nothing was scheduled.");
            return;
        }
        routed.decided = true;
        routed.allowed = true;
        maybeApplyTimedBatch(job);
    }

    private void maybeApplyTimedBatch(RoutedJob job) {
        if (job == null || job.applied || job.finished || job.enqueuing) return;
        for (RoutedCall rc : new ArrayList<>(routedCalls.values()))
            if (rc.job == job && !rc.decided) return;
        applyTimedBatch(job);
    }

    private void denyTimedBatch(RoutedJob job, RoutedCall denied, String deniedMessage, String othersMessage) {
        if (job.applied || job.finished) return;
        job.applied = true;
        ArrayList<String> ids = new ArrayList<>();
        ArrayList<RoutedCall> calls = new ArrayList<>();
        for (RoutedCall rc : new ArrayList<>(routedCalls.values())) {
            if (rc.job != job) continue;
            ids.add(rc.id);
            calls.add(rc);
        }
        if (confirmations.remove(ids)) manager.confirmationChanged(this);
        for (RoutedCall rc : calls) {
            if (rc == denied)
                finishRoutedCall(rc, new Routing.Result(false, "", deniedMessage), ChatModel.State.REFUSED);
            else
                finishRoutedCall(rc, new Routing.Result(false, "", othersMessage), ChatModel.State.NOT_RUN);
        }
    }

    private void applyTimedBatch(RoutedJob job) {
        if (job.applied || job.finished || closed) return;
        job.applied = true;
        Store store = manager.store;
        Store.Profile profile = store == null ? null : store.findProfile(profileId);
        McpServers.Server server = store == null ? null : store.findServer(job.serverId);
        if (profile == null || server == null || server.keyError || server.urlRevision != job.serverRevision
                || store.homeAssistantServer() == null || !server.id.equals(store.homeAssistantServer().id)
                || !Routing.usesServer(store, profile, server)) {
            failTimedBatchInner(job, "The Home Assistant server or profile is no longer available.");
            return;
        }
        boolean restricted = job.request.restricted();
        for (RoutedCall rc : new ArrayList<>(routedCalls.values())) {
            if (rc.job != job) continue;
            String why = null;
            Routing.Prepared p = job.calls.get(rc.index);
            if (restricted) {
                WakeGuard.GrantCheck grant = WakeGuard.checkGrant(profile, p.engineTool, p.canonical);
                if (!grant.allowed()) why = grant.message;
                if (why == null && p.call.forSeconds > 0) {
                    Routing.Prepared inv = job.inverse[rc.index];
                    WakeGuard.GrantCheck invGrant = inv == null ? null
                        : WakeGuard.checkGrant(profile, inv.engineTool, inv.canonical);
                    if (invGrant == null || !invGrant.allowed())
                        why = invGrant == null ? WakeGuard.NOT_GRANTED_MESSAGE : invGrant.message;
                }
            } else {
                String level = profile.grants.get(p.engineTool);
                if (!Store.GRANT_ASK.equals(level) && !Store.GRANT_ALLOW.equals(level))
                    why = "This profile is not granted the " + p.engineTool + " tool.";
                if (why == null && p.call.forSeconds > 0) {
                    Routing.Prepared inv = job.inverse[rc.index];
                    String invLevel = inv == null ? null : profile.grants.get(inv.engineTool);
                    if (inv == null || !Store.GRANT_ASK.equals(invLevel) && !Store.GRANT_ALLOW.equals(invLevel))
                        why = "This profile is not granted the tool needed to undo the change later.";
                }
            }
            if (why != null) { failTimedBatchInner(job, why); return; }
            if (!rc.allowed) { failTimedBatchInner(job, "The command was refused."); return; }
        }
        ArrayList<TimedCommands.Entry> entries = new ArrayList<>();
        String[] pendingUndoIds = new String[job.calls.size()];
        String[] pendingUndoSummaries = new String[job.calls.size()];
        long[] pendingUndoAt = new long[job.calls.size()];
        long applyNow = System.currentTimeMillis();
        for (int i = 0; i < job.calls.size(); i++) {
            Routing.Prepared p = job.calls.get(i);
            if (p.call.at != null) {
                entries.add(timedEntry(profile, server, p, job.dueAt[i],
                    !restricted && Store.GRANT_ASK.equals(profile.grants.get(p.engineTool)),
                    job.request.guard, job.request.utterance, restricted, job.request.guard == null
                        ? WakeGuard.Speaker.MISMATCH : job.request.guard.speaker()));
            } else if (p.call.forSeconds > 0) {
                Routing.Prepared inv = job.inverse[i];
                long provisional = applyNow + p.call.forSeconds * 1000L;
                TimedCommands.Entry invEntry = timedEntry(profile, server, inv, provisional,
                    !restricted && Store.GRANT_ASK.equals(profile.grants.get(inv.engineTool)),
                    job.request.guard, job.request.utterance, restricted, job.request.guard == null
                        ? WakeGuard.Speaker.MISMATCH : job.request.guard.speaker());
                invEntry.undo = true;
                entries.add(invEntry);
                pendingUndoIds[i] = invEntry.id;
                pendingUndoAt[i] = provisional;
                pendingUndoSummaries[i] = Routing.undoSummary(inv.call, provisional);
            }
        }
        ArrayList<TimedCommands.Entry> added = new ArrayList<>();
        for (TimedCommands.Entry entry : entries) {
            boolean ok;
            try { ok = manager.addAndArmTimed(entry); }
            catch (Exception e) { ok = false; }
            if (!ok) {
                for (TimedCommands.Entry done : added) manager.cancelTimed(done.id);
                failTimedBatchInner(job, "Could not schedule the timed command.");
                return;
            }
            added.add(entry);
        }
        job.scheduledEntries.addAll(entries);
        for (int i = 0; i < job.calls.size(); i++) {
            job.undoIds[i] = pendingUndoIds[i];
            job.undoSummaries[i] = pendingUndoSummaries[i];
            job.inverseDueAt[i] = pendingUndoAt[i];
        }
        for (int i = 0; i < job.calls.size(); i++) {
            Routing.Prepared p = job.calls.get(i);
            RoutedCall rc = job.parts[i] == null ? null : routedCalls.get(job.parts[i].callId);
            if (rc == null) continue;
            if (p.call.at != null) {
                String msg = "Scheduled for " + TimedCommands.forTime(job.dueAt[i]) + ".";
                finishRoutedCall(rc, new Routing.Result(true, msg, msg), ChatModel.State.SCHEDULED);
            } else if (!rc.started) {
                rc.started = true;
                job.started[i] = true;
                if (job.undoIds[i] != null) TimedCommandService.primaryStarted(job.undoIds[i]);
                if (!job.request.restricted()) {
                    job.viewChat.routedCall(job.turn, rc.part, ChatModel.State.RUNNING, "", "");
                    journalRoutedSnapshot(job);
                    manager.notifyDelta(this);
                }
                startRoutedNetwork(job, rc, p);
            }
        }
    }

    private void failTimedBatchInner(RoutedJob job, String reason) {
        String message = "Not scheduled: " + reason;
        ArrayList<RoutedCall> calls = new ArrayList<>();
        for (RoutedCall rc : new ArrayList<>(routedCalls.values()))
            if (rc.job == job && !rc.started) calls.add(rc);
        for (RoutedCall rc : calls)
            finishRoutedCall(rc, new Routing.Result(false, "", message), ChatModel.State.NOT_RUN);
    }

    private TimedCommands.Entry timedEntry(Store.Profile profile, McpServers.Server server,
            Routing.Prepared prepared, long dueAt, boolean askConfirmed, WakeGuard.Session guard, String utterance,
            boolean restricted, WakeGuard.Speaker speaker) {
        TimedCommands.Entry e = new TimedCommands.Entry();
        e.id = "timed-" + UUID.randomUUID().toString();
        e.profileId = profile.id; e.profileName = profile.name == null ? "" : profile.name;
        // A wake command's entry is linked to its chat only when the command ends unrestricted.
        if (!restricted && !WakeGuard.recordsAtEnd(guard)) {
            e.sessionPath = sessionPath == null ? "" : sessionPath;
            e.sessionId = sessionId == null ? "" : sessionId;
            e.utterance = utterance == null ? "" : utterance;
        }
        e.speaker = speaker == null ? WakeGuard.Speaker.MISMATCH : speaker;
        e.serverId = server.id; e.serverRevision = server.urlRevision;
        e.tool = prepared.call.tool; e.engineTool = prepared.engineTool;
        e.args = new LinkedHashMap<>(prepared.call.args);
        e.canonical = new LinkedHashMap<>(prepared.canonical);
        e.display = new LinkedHashMap<>(prepared.display);
        e.dueAt = dueAt; e.askConfirmed = askConfirmed; e.restricted = restricted;
        return e;
    }

    // Settles the undo of a duration call when the primary returns: cancel it when the call
    // definitely did not happen, otherwise count the duration from this result and re-arm it.
    private Routing.Result settleUndo(RoutedJob job, int index, Routing.Result result) {
        if (job == null || index < 0 || index >= job.calls.size() || job.undoIds[index] == null
                || job.undoSettled[index]) return result;
        Routing.Prepared prepared = job.calls.get(index);
        if (prepared == null || prepared.call.forSeconds <= 0) return result;
        job.undoSettled[index] = true;
        String undoId = job.undoIds[index];
        try {
            if (Routing.cancelsUndo(prepared.call, result)) {
                if (manager.cancelTimed(undoId)) {
                    job.undoCancelled[index] = true;
                    job.undoSummaries[index] = "";
                    for (int i = job.scheduledEntries.size() - 1; i >= 0; i--) {
                        TimedCommands.Entry scheduled = job.scheduledEntries.get(i);
                        if (scheduled != null && undoId.equals(scheduled.id)) job.scheduledEntries.remove(i);
                    }
                    result = Routing.withUndoCancelled(result, job.inverseDueAt[index]);
                }
            } else {
                long newDue = System.currentTimeMillis() + prepared.call.forSeconds * 1000L;
                if (manager.rescheduleTimed(undoId, newDue)) {
                    job.inverseDueAt[index] = newDue;
                    Routing.Prepared inv = job.inverse[index];
                    if (inv != null) job.undoSummaries[index] = Routing.undoSummary(inv.call, newDue);
                    for (TimedCommands.Entry scheduled : job.scheduledEntries)
                        if (scheduled != null && undoId.equals(scheduled.id)) scheduled.dueAt = newDue;
                } else {
                    // The entry may have been cancelled by the owner while the primary ran.
                    boolean found = false;
                    for (TimedCommands.Entry scheduled : job.scheduledEntries)
                        if (scheduled != null && undoId.equals(scheduled.id)) found = true;
                    if (!found) job.undoSummaries[index] = "";
                }
            }
        } finally {
            TimedCommandService.primaryFinished(undoId);
        }
        return result;
    }

    // The session closed (restart or removal) while a duration primary was in flight. Its undo
    // was settled and its result put into the job above; rebuild the full snapshot (other
    // in-flight calls stay unknown and scheduled entries stay listed), journal it, and notify.
    private void reportClosedPrimary(RoutedJob job, int index, Routing.Result result, ChatModel.State state, long now) {
        if (index < 0 || index >= job.calls.size()) return;
        Store.Profile profile = manager.store == null ? null : manager.store.findProfile(profileId);
        if (profile == null) return;
        boolean restricted = job.request.restricted();
        if (!restricted) {
            recordRouted(job, snapshotPayload(job));
        }
        Routing.Prepared prepared = job.calls.get(index);
        TimedCommands.Result r = new TimedCommands.Result();
        r.id = "primary-" + UUID.randomUUID().toString();
        r.profileId = profileId;
        r.profileName = profile.name == null ? "" : profile.name;
        if (!restricted) {
            r.sessionPath = sessionPath == null ? "" : sessionPath;
            r.sessionId = sessionId == null ? "" : sessionId;
            r.utterance = job.request.utterance;
        }
        r.speaker = job.request.guard == null ? WakeGuard.Speaker.MISMATCH : job.request.guard.speaker();
        r.tool = prepared.call.tool;
        r.engineTool = prepared.engineTool;
        r.args = new LinkedHashMap<>(prepared.call.args);
        r.canonical = new LinkedHashMap<>(prepared.canonical);
        r.display = new LinkedHashMap<>(prepared.display);
        r.state = (state == null ? ChatModel.State.FAILED : state).name();
        r.message = result.message;
        r.maybeHappened = result.maybeHappened;
        r.partial = result.partial;
        r.dueAt = job.inverseDueAt[index] > 0 ? job.inverseDueAt[index] : now;
        r.finishedAt = now;
        r.restricted = restricted;
        manager.notifyTimedResult(r);
    }

    private void finishRoutedCall(RoutedCall routed, Routing.Result result, ChatModel.State state) {
        RoutedJob job = routed.job;
        if (job.finished) return;
        routedCalls.remove(routed.id);
        int index = routed.index;
        result = settleUndo(job, index, result);
        job.results[index] = result;
        job.states[index] = state;
        job.viewChat.routedCall(job.turn, routed.part, state, result.message,
            state == ChatModel.State.DONE || state == ChatModel.State.SCHEDULED ? "" : result.message);
        hideRestricted(job);
        if (--job.remaining <= 0) completeRoutedJob(job);
        else if (!job.request.restricted()) {
            journalRoutedSnapshot(job);
            manager.notifyDelta(this);
        }
    }

    private void completeRoutedJob(RoutedJob job) {
        if (job.finished) return;
        job.finished = true;
        boolean restricted = !WakeGuard.records(job.request.guard);
        boolean anyProgress = false;
        for (Routing.Result r : job.results) if (r != null && r.progressed()) { anyProgress = true; break; }
        if (!restricted && anyProgress && activeRoute == job.request && job.request.generation == routeGeneration)
            previousRoutedCommand = job.request.utterance;
        String answer = Routing.summary(Arrays.asList(job.results));
        StringBuilder undo = new StringBuilder();
        for (String summary : job.undoSummaries) {
            if (summary == null || summary.isEmpty()) continue;
            if (undo.length() > 0) undo.append(' ');
            undo.append(summary);
        }
        if (undo.length() > 0) answer = answer.isEmpty() ? undo.toString() : answer + " " + undo;
        if (answer.isEmpty()) answer = "Done.";
        job.viewChat.routedAnswer(job.turn, answer);
        if (!restricted) {
            manager.notifyDelta(this);
            LinkedHashMap<String,Object> payload = routePayload(job, answer);
            recordRouted(job, payload);
            sendRouteContext(payload);
        }
        hideRestricted(job);
        endActiveRoute(job.request);
        if (restricted) {
            manager.wakeResultFeedback(profileId, job.request.guard, answer);
            manager.restrictedFinished(this, answer, true);
            refreshRestrictedFlag();
        } else {
            manager.routedFinished(this, job.request.spoken ? answer : "", true);
        }
        continueRouteQueue();
    }

    private LinkedHashMap<String,Object> routePayload(RoutedJob job, String answer) {
        return buildRoutePayload(job, job.results, job.states, answer);
    }

    // A journal snapshot before asking/calling and on each state change: never sent calls show
    // NOT_RUN, calls already sent show UNKNOWN until their real result replaces it.
    private LinkedHashMap<String,Object> snapshotPayload(RoutedJob job) {
        int n = job.calls.size();
        Routing.Result[] results = new Routing.Result[n];
        ChatModel.State[] states = new ChatModel.State[n];
        for (int i = 0; i < n; i++) {
            if (job.results[i] != null) {
                results[i] = job.results[i];
                states[i] = job.states[i] == null
                    ? (results[i].ok ? ChatModel.State.DONE
                        : results[i].maybeHappened ? ChatModel.State.UNKNOWN : ChatModel.State.FAILED)
                    : job.states[i];
                continue;
            }
            if (job.started[i]) {
                results[i] = new Routing.Result(false, false, true, "", Routing.UNKNOWN_OUTCOME);
                states[i] = ChatModel.State.UNKNOWN;
            } else {
                results[i] = new Routing.Result(false, false, false, "", Routing.NOT_RUN);
                states[i] = ChatModel.State.NOT_RUN;
            }
        }
        String answer = Routing.summary(Arrays.asList(results));
        StringBuilder undo = new StringBuilder();
        for (String summary : job.undoSummaries) {
            if (summary == null || summary.isEmpty()) continue;
            if (undo.length() > 0) undo.append(' ');
            undo.append(summary);
        }
        if (undo.length() > 0) answer = answer.isEmpty() ? undo.toString() : answer + " " + undo;
        if (answer.isEmpty()) answer = Routing.NOT_RUN;
        return buildRoutePayload(job, results, states, answer);
    }

    private LinkedHashMap<String,Object> buildRoutePayload(RoutedJob job, Routing.Result[] results,
            ChatModel.State[] states, String answer) {
        LinkedHashMap<String,Object> details = new LinkedHashMap<>();
        details.put("routeId", job.routeId);
        details.put("utterance", job.request.utterance);
        ArrayList<Object> calls = new ArrayList<>();
        for (int i = 0; i < job.calls.size(); i++) {
            Routing.Prepared p = job.calls.get(i);
            LinkedHashMap<String,Object> entry = new LinkedHashMap<>();
            entry.put("callId", job.parts[i] == null ? "" : job.parts[i].callId);
            entry.put("tool", p.engineTool);
            entry.put("args", p.call.args);
            ChatModel.State state = states[i] == null ? ChatModel.State.DONE : states[i];
            Routing.Result result = results[i];
            entry.put("state", state.name());
            entry.put("output", result == null ? "" : result.message);
            entry.put("reason", state == ChatModel.State.DONE || state == ChatModel.State.SCHEDULED || result == null ? "" : result.message);
            calls.add(entry);
        }
        details.put("calls", calls);
        details.put("answer", answer);
        LinkedHashMap<String,Object> payload = new LinkedHashMap<>();
        boolean allScheduled = !job.scheduledEntries.isEmpty();
        boolean anyProgress = false, anyMaybe = false;
        for (int i = 0; i < results.length; i++) {
            Routing.Result r = results[i];
            if (r != null && r.progressed()) anyProgress = true;
            else if (r != null && r.maybeHappened) anyMaybe = true;
            if (i >= states.length || states[i] != ChatModel.State.SCHEDULED) allScheduled = false;
        }
        String context;
        if (allScheduled) context = Routing.scheduledContextText(job.request.utterance, job.scheduledEntries);
        else if (!anyProgress && !anyMaybe && job.anyTimed && job.scheduledEntries.isEmpty())
            context = Routing.notRunContextText(job.request.utterance, job.calls, Arrays.asList(results));
        else context = Routing.contextText(job.request.utterance, job.calls, Arrays.asList(results), job.scheduledEntries);
        payload.put("context", context);
        payload.put("details", details);
        return payload;
    }

    private void journalRoutedSnapshot(RoutedJob job) {
        if (closed || WakeGuard.recordsAtEnd(job.request.guard)) return;
        recordRouted(job, snapshotPayload(job));
    }

    // Journals a routed command; a wake command also gets its title and timed links only here.
    private void recordRouted(RoutedJob job, LinkedHashMap<String,Object> payload) {
        if (!WakeGuard.records(job.request.guard)) return;
        if (WakeGuard.recordsAtEnd(job.request.guard)) {
            manager.recordTitle(this, job.request.utterance);
            for (TimedCommands.Entry e : job.scheduledEntries) manager.attachTimed(e.id, this, job.request.utterance);
        }
        @SuppressWarnings("unchecked")
        Map<String,Object> details = (Map<String,Object>) payload.get("details");
        manager.recordRoutedSession(this, job.sessionId, job.request.utterance,
            (String) payload.get("context"), details);
    }

    // Takes a command that began unlocked out of the chat once it is restricted.
    private void hideRestricted(RoutedJob job) {
        if (WakeGuard.records(job.request.guard) || job.viewChat != chat) return;
        chat.removeRouted(job.owner, job.turn);
        manager.notifyDelta(this);
    }

    private void sendRouteContext(Map<String,Object> payload) {
        if (closed || engine == null || !ready) return;
        try { engine.prompt("/agentlab-route " + Grants.canonical(payload)); }
        catch (RuntimeException ignored) {}
    }

    private void fallbackFromWorker(final RoutedRequest req, final String reason) {
        manager.main.post(() -> {
            if (!closed && activeRoute == req) fallbackOnMain(req, reason);
        });
    }

    private void fallbackOnMain(RoutedRequest req, String reason) {
        if (closed || activeRoute != req) return;
        traceDone(req, req.restricted() ? RouteTrace.REFUSED : RouteTrace.MODEL, reason);
        if (req.restricted()) {
            refuseRestricted(req, WakeGuard.fallback(req.guard, reason));
            return;
        }
        endActiveRoute(req);
        previousRoutedCommand = null;
        String utterance = req.utterance;
        if (ready && !running && !queued) {
            manager.submitRoutedFallback(this, utterance, req.spoken, req.guard);
            continueRouteQueue();
            return;
        }
        String shown = utterance.replaceAll("\\s+", " ").trim();
        if (shown.length() > 120) shown = shown.substring(0, 119) + "…";
        chat.notice("Could not send the spoken command to the LLM while the engine is busy: \"" + shown + "\"");
        manager.notifyRuntime(this);
        manager.routedFinished(this, "", false);
        continueRouteQueue();
    }

    private void endActiveRoute(RoutedRequest req) {
        if (activeRoute != req) return;
        activeRoute = null;
        if (!req.restricted()) chat.clearRouteNotice();
    }

    private void refreshRestrictedFlag() {
        routeWasRestricted = hasRestrictedWork();
    }

    // A refused or unrouted restricted command leaves no chat entry, title, context or journal;
    // only short feedback and a diagnostic without the utterance are produced.
    private void refuseRestricted(RoutedRequest req, WakeGuard.Decision decision) {
        traceDone(req, RouteTrace.REFUSED, "locked_phone_rules");
        if (closed || activeRoute != req) return;
        endActiveRoute(req);
        manager.wakeDecisionFeedback(profileId, req.guard, decision);
        manager.restrictedFinished(this, "", false);
        refreshRestrictedFlag();
        continueRouteQueue();
    }

    private void continueRouteQueue() {
        if (closed || activeRoute != null) return;
        if (!routeQueue.isEmpty()) {
            RoutedRequest next = routeQueue.peek();
            if (next == null || !next.restricted()) {
                if (!chat.hasRouteNotice()) chat.routeNotice(next == null || next.spoken ? "Routing spoken command…" : "Routing…");
            }
            manager.notifyRuntime(this);
            startNextRoute();
            return;
        }
        chat.clearRouteNotice();
        refreshRestrictedFlag();
        manager.notifyRuntime(this);
        manager.pruneIdle(this);
    }

    private void abandonRoutedPending(String reason) {
        for (RoutedCall routed : new ArrayList<>(routedCalls.values())) {
            if (routed.started) continue;
            routedCalls.remove(routed.id);
            RoutedJob job = routed.job;
            boolean restricted = job.request.restricted();
            Routing.Result result = new Routing.Result(false, "", reason);
            job.results[routed.index] = result;
            job.states[routed.index] = ChatModel.State.NOT_RUN;
            if (!restricted) job.viewChat.routedCall(job.turn, routed.part, ChatModel.State.NOT_RUN, reason, reason);
            if (--job.remaining <= 0 && !job.finished) {
                job.finished = true;
                if (!restricted && WakeGuard.recordsAtEnd(job.request.guard)) recordRouted(job, snapshotPayload(job));
                hideRestricted(job);
                endActiveRoute(job.request);
                if (restricted) {
                    manager.wakeDecisionFeedback(profileId, job.request.guard, WakeGuard.stopped(job.request.guard));
                    manager.restrictedFinished(this, "", false);
                } else {
                    manager.routedFinished(this, "", true);
                }
            }
        }
        refreshRestrictedFlag();
    }

    // A scheduled command's result, shown in this session's chat and added to its hidden context.
    void appendTimedResult(TimedCommands.Result result) {
        if (closed || result == null || result.restricted || result.utterance == null || result.utterance.isEmpty()) return;
        LinkedHashMap<String,Object> details = result.details();
        String context = Routing.timedResultContextText(result);
        manager.recordRoutedSession(this, sessionId, result.utterance, context, details);
        chat.routedTimedResult(details);
        manager.notifyDelta(this);
        LinkedHashMap<String,Object> payload = new LinkedHashMap<>();
        payload.put("context", context);
        payload.put("details", details);
        sendRouteContext(payload);
    }

    void answerGate(Confirmations.Request request, boolean allow, String reason) {
        waiting(request.callId, false);
        if (request.phoneArgs != null) {
            if (allow) runPhoneTool(request);
            else refusePhone(request.id, reason);
        } else if (engine != null) engine.respondExtension(request.id, gateAnswer(allow, reason));
    }

    private void waiting(String callId, boolean waiting) {
        chat.waiting(callId, waiting);
        manager.notifyRuntime(this);
    }

    // The call passed the grant and confirmation check: get the Android access it needs, then run it.
    private void runPhoneTool(final Confirmations.Request request) {
        final int run = runNumber;
        PhoneTools.Tool tool = PhoneTools.tool(request.tool);
        if (tool == null) { refusePhone(request.id, "Unknown phone tool."); return; }
        if (!running || stopping) { refusePhone(request.id, "The owner stopped this reply."); return; }
        int timeout = manager.store == null ? Store.DEFAULT_CONFIRM_TIMEOUT : manager.store.confirmTimeoutSeconds;
        waiting(request.callId, true);
        manager.needAccess(this, tool.access, timeout, error -> {
            if (closed || !ready) return;
            waiting(request.callId, false);
            if (error != null) { refusePhone(request.id, error); return; }
            // The wait can outlast the reply or the grant.
            Store.Profile profile = manager.store == null ? null : manager.store.findProfile(profileId);
            if (!running || stopping || run != runNumber) { refusePhone(request.id, "The owner stopped this reply."); return; }
            if (profile == null || !profile.grants.containsKey(request.tool)) {
                refusePhone(request.id, "This profile is not granted the " + request.tool + " tool.");
                return;
            }
            new Thread(() -> {
                String text;
                boolean ok = true;
                boolean changed = false;
                try {
                    Map<String,Object> callArgs = request.phoneArgs;
                    if (request.phoneTarget != null) {
                        PhoneTargets.Result now = PhoneTargets.resolve(request.tool, request.phoneArgs, DroidTools.source(manager.app));
                        if (now.error != null || now.target == null || !now.target.snapshot.equals(request.phoneTarget.snapshot))
                        {
                            changed = true;
                            throw new Exception(PhoneTargets.changedMessage(request.tool, now));
                        }
                        if (now.target.callArgs != null) callArgs = now.target.callArgs;
                    }
                    text = DroidTools.call(manager.app, request.tool, callArgs);
                } catch (Throwable e) { ok = false; text = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage(); }
                final boolean done = ok;
                final String result = (changed ? ChatModel.REFUSED : "") + PhoneTools.clip(text);
                manager.main.post(() -> { if (!closed && ready) answerPhone(request.id, done, result); });
            }, "phone-tool").start();
        });
    }

    private void answerPhone(String id, boolean ok, String text) {
        if (engine == null) return;
        try { engine.respondExtension(id, new JSONObject().put("ok", ok).put("text", text == null ? "" : text).toString()); }
        catch (JSONException e) { engine.cancelExtension(id); }
    }

    // The app did not let the call run. The prefix is saved with the session, unlike any state.
    private void refusePhone(String id, String reason) {
        String why = reason == null ? "The call was refused." : reason;
        answerPhone(id, false, why.startsWith(ChatModel.REFUSED) ? why : ChatModel.REFUSED + why);
    }

    private static String gateAnswer(boolean allow, String reason) {
        try {
            JSONObject d = new JSONObject();
            d.put("allow", allow);
            if (!allow && reason != null && !reason.isEmpty()) d.put("reason", reason);
            return d.toString();
        } catch (Exception e) { return allow ? "{\"allow\":true}" : "{\"allow\":false}"; }
    }

    private void failPromptStart(String error) {
        String message = error == null || error.trim().isEmpty() ? "The prompt could not be started." : error;
        chat.notice(redact(message));
        routeFallbackPromptPending = false;
        if (running) {
            running = false; stopping = false; status = "Engine ready";
            lastRunFailed = true;
            manager.runFinished(this, true);
        } else {
            status = "Engine ready";
            manager.notifyRuntime(this);
        }
    }

    private void handle(JSONObject e) {
        String type = e.optString("type");
        if ("extension_error".equals(type)) {
            if (routeFallbackPromptPending
                    && Routing.isFallbackPromptFailure(e.optString("extensionPath"), e.optString("event"))) {
                failPromptStart(e.optString("error"));
            }
            return;
        }
        if ("extension_ui_request".equals(type)) { handleExtensionUi(e); return; }
        if ("response".equals(type)) {
            String id = e.optString("id");
            if ("history".equals(id)) {
                if (unattached) return;
                JSONObject data = e.optJSONObject("data");
                if (e.optBoolean("success") && data != null) loadHistory(data.optJSONArray("entries"), data.optString("leafId"));
                historyLoaded = true;
                manager.notifyRuntime(this);
                manager.deliverTimedResults(this);
                return;
            }
            if ("skills".equals(id)) {
                JSONObject data = e.optJSONObject("data");
                JSONArray commands = data == null ? null : data.optJSONArray("commands");
                if (commands == null || skillCopies == null) return;
                HashSet<String> loaded = new HashSet<>();
                for (int i = 0; i < commands.length(); i++) {
                    JSONObject command = commands.optJSONObject(i);
                    if (command != null && "skill".equals(command.optString("source"))) loaded.add(command.optString("name"));
                }
                for (String notice : skillCopies.missing(loaded)) addSkillNotice(notice);
                manager.notifyRuntime(this);
                return;
            }
            if ("boot".equals(id)) {
                JSONObject data = e.optJSONObject("data");
                if (data != null && !unattached) {
                    String sid = data.optString("sessionId", "");
                    if (!sid.isEmpty()) sessionId = sid;
                    String file = data.optString("sessionFile", "");
                    if (!file.isEmpty() && !file.equals(sessionPath)) {
                        sessionPath = file;
                        manager.sessionPathChanged(this);
                    }
                }
                final String bootFile = unattached ? null : sessionPath;
                Store.Profile bootProfile = manager.store == null ? null : manager.store.findProfile(profileId);
                boolean todoGranted = bootProfile != null && Grants.grantedTools(bootProfile).contains("todo");
                if (bootFile != null && !bootFile.isEmpty() && todoGranted) new Thread(() -> {
                    List<Todos.Task> tasks = SessionReader.lastTodoTasks(new File(bootFile));
                    manager.main.post(() -> {
                        if (closed) return;
                        if (bootFile.equals(sessionPath) && todoTasks.isEmpty()) {
                            todoTasks = tasks;
                            manager.notifyRuntime(SessionRuntime.this);
                        }
                    });
                }, "todo-restore").start();
                if (e.optBoolean("success")) { bootOk = true; maybeReady(); manager.deliverTimedResults(this); }
                else {
                    boolean hadRestricted = hasRestrictedWork();
                    starting = false; ready = false; status = "Engine check failed";
                    if (hadRestricted) refuseDroppedRestricted("engine_not_ready");
                    else chat.notice(redact(e.optString("error")));
                    continueRouteQueue();
                    manager.notifyRuntime(this);
                }
                return;
            }
            if (!e.optBoolean("success") && "prompt".equals(e.optString("command"))) {
                failPromptStart(e.optString("error"));
            }
            return;
        }
        if (!type.startsWith("message_") && !type.startsWith("tool_execution_") && !"agent_settled".equals(type)) return;
        if (routeFallbackPromptPending) {
            if ("agent_settled".equals(type)) routeFallbackPromptPending = false;
            else if ("message_start".equals(type)) {
                JSONObject message = e.optJSONObject("message");
                if (message != null && "user".equals(message.optString("role"))) routeFallbackPromptPending = false;
            }
        }
        if ("message_end".equals(type)) {
            JSONObject msg = e.optJSONObject("message");
            if (msg != null && "assistant".equals(msg.optString("role"))
                    && !msg.optString("errorMessage", "").isEmpty()) {
                if (pendingSignIn) {
                    try { msg.put("errorMessage", AuthManager.SIGN_IN_AGAIN); } catch (JSONException ignored) {}
                    lastRunSignIn = true;
                } else if (pendingTokenError != null && !pendingTokenError.isEmpty()) {
                    try { msg.put("errorMessage", pendingTokenError); } catch (JSONException ignored) {}
                }
            }
        }
        boolean changed = chat.event((Map<?,?>) plain(e));
        if ("message_update".equals(type)) {
            if (changed) manager.notifyDelta(this);
        } else if ("message_end".equals(type)) {
            JSONObject msg = e.optJSONObject("message");
            if (msg != null && !msg.optString("errorMessage", "").isEmpty()) lastRunFailed = true;
            if (changed) manager.notifyRuntime(this);
        } else if ("tool_execution_start".equals(type)) {
            status = "Running local tool…";
            manager.notifyRuntime(this);
        } else if ("tool_execution_update".equals(type)) {
            manager.notifyDelta(this);
        } else if ("tool_execution_end".equals(type)) {
            status = running ? SessionNotices.STATUS_WORKING : "Engine ready";
            JSONObject result = e.optJSONObject("result");
            if ("todo".equals(e.optString("toolName")) && result != null) {
                JSONObject details = result.optJSONObject("details");
                JSONArray tasks = details == null ? null : details.optJSONArray("tasks");
                if (tasks != null) {
                    ArrayList<Todos.Task> parsed = new ArrayList<>();
                    for (int i = 0; i < tasks.length(); i++) {
                        JSONObject task = tasks.optJSONObject(i);
                        if (task != null) parsed.add(new Todos.Task(task.optInt("id"), task.optString("subject", ""), task.optString("status", "")));
                    }
                    todoTasks = parsed;
                }
            }
            manager.notifyRuntime(this);
        } else if ("agent_settled".equals(type)) {
            if (running) {
                running = false;
                stopping = false;
                status = "Engine ready";
                manager.runFinished(this, lastRunFailed);
            } else {
                status = "Engine ready";
                manager.notifyRuntime(this);
            }
        }
    }

    private void handleExtensionUi(JSONObject e) {
        String method = e.optString("method");
        if ("notify".equals(method)) {
            if (Grants.GATE_READY.equals(e.optString("message"))) { gateReady = true; maybeReady(); }
            String extPayload = Extensions.statusPayload(e.optString("message"));
            if (extPayload != null) {
                List<Extensions.Status> statuses = Extensions.parseStatus(extPayload);
                boolean failed = false;
                for (Extensions.Status status : statuses) if (!status.ok) {
                    addExtensionNotice(McpServers.clean(Extensions.failedNotice(status)));
                    failed = true;
                }
                if (failed) manager.notifyRuntime(this);
                return;
            }
            List<String> problems = McpServers.startupProblems(e.optString("message"));
            for (String problem : problems) addMcpNotice(redact(problem));
            if (!problems.isEmpty()) manager.notifyRuntime(this);
            return;
        }
        if ("input".equals(method) && AuthProtocol.TOKEN_TAG.equals(e.optString("title"))) {
            final String requestId = e.optString("id");
            if (config == null || !config.oauth) {
                if (engine != null) engine.cancelExtension(requestId);
                return;
            }
            final String requested = e.optString("placeholder", "");
            final String providerId = Engine.providerId(config);
            final int run = runNumber;
            final boolean runActive = running && !stopping;
            new Thread(() -> {
                String answer;
                int errKind = 0;
                String errMessage = null;
                try {
                    answer = manager.auth == null
                        ? failToken()
                        : manager.auth.sessionToken(providerId, requested);
                } catch (AuthManager.AuthError ex) {
                    errKind = ex.kind;
                    errMessage = ex.getMessage();
                    answer = ex.kind == AuthManager.KIND_SIGN_IN
                        ? AuthProtocol.TOKEN_SIGN_IN
                        : AuthProtocol.TOKEN_RETRY_PREFIX + (errMessage == null ? "" : errMessage);
                } catch (RuntimeException ex) {
                    errKind = AuthManager.KIND_RETRY;
                    errMessage = "Could not refresh sign-in. Try again.";
                    answer = AuthProtocol.TOKEN_RETRY_PREFIX + errMessage;
                }
                final String reply = answer;
                final int kind = errKind;
                final String failure = errMessage;
                manager.main.post(() -> {
                    if (closed) return;
                    if (kind != 0) {
                        if (kind == AuthManager.KIND_SIGN_IN) pendingSignIn = true;
                        else pendingTokenError = failure;
                        if (runActive && run == runNumber && kind == AuthManager.KIND_SIGN_IN)
                            lastRunSignIn = true;
                    }
                    if (engine != null) engine.respondExtension(requestId, reply);
                });
            }, "session-token").start();
            return;
        }
        boolean phone = PhoneTools.CALL_TAG.equals(e.optString("title"));
        if ("input".equals(method) && (phone || Grants.GATE_TAG.equals(e.optString("title")))) {
            String requestId = e.optString("id");
            try {
                JSONObject payload = new JSONObject(e.optString("placeholder", ""));
                String tool = payload.optString("tool", "");
                final String callId = payload.optString("toolCallId", "");
                Object raw = plain(payload.opt("args"));
                Map<?,?> rawArgs = raw instanceof Map ? (Map<?,?>) raw : Collections.emptyMap();
                Map<String,Object> phoneArgs = null;
                LinkedHashMap<String,String> canonical;
                if (phone) {
                    phoneArgs = new LinkedHashMap<>();
                    for (Map.Entry<?,?> entry : rawArgs.entrySet())
                        phoneArgs.put(String.valueOf(entry.getKey()), Grants.normalizedArg(entry.getValue()));
                    canonical = Grants.canonicalArgs(phoneArgs);
                } else {
                    canonical = Grants.canonicalArgs(rawArgs);
                }
                LinkedHashMap<String,String> display = new LinkedHashMap<>();
                for (Map.Entry<String,String> entry : canonical.entrySet()) display.put(entry.getKey(), Grants.display(entry.getValue()));
                boolean guardClaimed = payload.has("guard");
                Object guardValue = guardClaimed ? plain(payload.opt("guard")) : null;
                String[] guardFields = Grants.guardFields(guardClaimed, guardValue);
                String guardRuleId = guardFields == null ? null : guardFields[0];
                String guardReason = guardFields == null ? null : guardFields[1];
                Store.Profile profile = manager.store == null ? null : manager.store.findProfile(profileId);
                String workspace = engine != null ? engine.workspaceFor(profileId) : null;
                String home = engine != null ? engine.homeFor(profileId) : null;
                int timeout = manager.store == null ? Store.DEFAULT_CONFIRM_TIMEOUT : manager.store.confirmTimeoutSeconds;
                PhoneTools.Tool phoneTool = phone ? PhoneTools.tool(tool) : null;
                if (phoneTool != null && PhoneTargets.needsTarget(tool) && profile != null && profile.grants.containsKey(tool)) {
                    final String reqId = requestId, toolName = tool;
                    final LinkedHashMap<String,String> canonicalArgs = canonical, displayArgs = display;
                    final Map<String,Object> args = phoneArgs;
                    final String ruleId = guardRuleId, ruleReason = guardReason, ws = workspace, homeDir = home;
                    final int timeoutSec = timeout, run = runNumber;
                    waiting(callId, true);
                    manager.needAccess(this, phoneTool.access, timeout, error -> {
                        if (closed || !ready) return;
                        waiting(callId, false);
                        if (error != null) { refusePhone(reqId, error); return; }
                        new Thread(() -> {
                            PhoneTargets.Result result;
                            try { result = PhoneTargets.resolve(toolName, args, DroidTools.source(manager.app)); }
                            catch (Throwable ex) {
                                result = PhoneTargets.Result.error("The details of the call could not be read: "
                                    + (ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage()));
                            }
                            final PhoneTargets.Result resolved = result;
                            manager.main.post(() -> {
                                if (closed || !ready) return;
                                if (!running || stopping || run != runNumber) { refusePhone(reqId, "The owner stopped this reply."); return; }
                                if (resolved.error != null || resolved.target == null) {
                                    refusePhone(reqId, resolved.error == null ? "The target could not be found." : resolved.error);
                                    return;
                                }
                                Store.Profile current = manager.store == null ? null : manager.store.findProfile(profileId);
                                LinkedHashMap<String,String> shown = PhoneTargets.displayArgs(displayArgs, resolved.target);
                                Confirmations.Request asked = new Confirmations.Request(reqId, toolName, canonicalArgs, shown, args, ruleId, ruleReason, resolved.target);
                                asked.callId = callId;
                                waiting(callId, true);
                                confirmations.enqueue(asked, current, ws, homeDir, timeoutSec);
                                manager.confirmationChanged(SessionRuntime.this);
                            });
                        }, "phone-target").start();
                    });
                    return;
                }
                Confirmations.Request asked = new Confirmations.Request(requestId, tool, canonical, display, phoneArgs, guardRuleId, guardReason);
                asked.callId = callId;
                // Cleared again at once when a grant or rule answers without the owner.
                waiting(callId, true);
                confirmations.enqueue(asked, profile, workspace, home, timeout);
                manager.confirmationChanged(this);
                return;
            } catch (Exception ex) {
                if (phone) refusePhone(requestId, "The phone tool request was invalid.");
                else if (engine != null) engine.respondExtension(requestId, gateAnswer(false, "The gate request was invalid."));
            }
            return;
        }
        if ("input".equals(method) && Grants.ASK_TAG.equals(e.optString("title"))) {
            JSONObject payload = null;
            try { payload = new JSONObject(e.optString("placeholder", "")); } catch (JSONException ignored) {}
            if (payload == null) { if (engine != null) engine.cancelExtension(e.optString("id")); return; }
            ArrayList<String> choices = new ArrayList<>();
            JSONArray raw = payload.optJSONArray("choices");
            if (raw != null) for (int i = 0; i < raw.length(); i++) {
                String choice = raw.optString(i, "");
                if (!choice.isEmpty()) choices.add(choice);
            }
            int timeout = manager.store == null ? Store.DEFAULT_CONFIRM_TIMEOUT : manager.store.confirmTimeoutSeconds;
            Ask.Request question = new Ask.Request(e.optString("id"), payload.optString("question", ""), choices);
            question.callId = payload.optString("toolCallId", "");
            waiting(question.callId, true);
            asks.enqueue(question, timeout);
            manager.askChanged(this);
            return;
        }
        if ("input".equals(method) && Grants.SESSIONS_TAG.equals(e.optString("title"))) {
            handleSessionTool(e.optString("id"), e.optString("placeholder", ""));
            return;
        }
        if ("input".equals(method) && Builder.TAG.equals(e.optString("title"))) {
            handleBuilderTool(e.optString("id"), e.optString("placeholder", ""));
            return;
        }
        if ("select".equals(method) || "confirm".equals(method) || "input".equals(method) || "editor".equals(method)) {
            if (engine != null) engine.cancelExtension(e.optString("id"));
        }
    }

    // Builder tool calls: skills and extensions are staged and placed off the UI thread, records
    // committed here. Extensions also get a draft test run after the owner taps. Proposals are
    // validated against the store and kept pending until the owner reviews them.
    private void handleBuilderTool(final String extensionId, String payloadText) {
        if (!Builder.isBuiltinId(profileId) || manager.store == null || manager.skills == null) {
            respondBuilder(extensionId, BuilderTools.error(ChatModel.REFUSED + "Only the built-in Builder can use this tool."));
            return;
        }
        final String workspace = engine != null ? engine.workspaceFor(profileId) : null;
        final String home = engine != null ? engine.homeFor(profileId) : null;
        final SkillLibrary skills = manager.skills;
        final ExtensionLibrary extensions = manager.extensions;
        new Thread(() -> {
            BuilderTools.Request request;
            try {
                request = BuilderTools.parse(payloadText, workspace, home);
            } catch (Exception ex) {
                manager.main.post(() -> respondBuilder(extensionId, BuilderTools.error(builderMessage(ex))));
                return;
            }
            if (Builder.PROPOSE_CHANGES.equals(request.tool)) {
                manager.main.post(() -> submitBuilderProposal(extensionId, request.reason, request.changes));
                return;
            }
            if (Builder.SUBMIT_SKILL.equals(request.tool)) {
                SkillLibrary.Staged staged;
                try {
                    staged = skills.stage(request.folder, request.folder.getName());
                } catch (Exception ex) {
                    final String failure = builderMessage(ex);
                    manager.main.post(() -> respondBuilder(extensionId, BuilderTools.error(failure)));
                    return;
                }
                try {
                    skills.checkSubmission(staged);
                } catch (Exception ex) {
                    new Thread(staged::discard, "builder-skill-discard").start();
                    final String failure = builderMessage(ex);
                    manager.main.post(() -> respondBuilder(extensionId, BuilderTools.error(failure)));
                    return;
                }
                manager.main.post(() -> planBuilderSkill(extensionId, staged, request.reason));
                return;
            }
            if (Builder.SUBMIT_EXTENSION.equals(request.tool) || Builder.TEST_EXTENSION.equals(request.tool)) {
                if (extensions == null) {
                    manager.main.post(() -> respondBuilder(extensionId, BuilderTools.error("The extension store is not ready.")));
                    return;
                }
                ExtensionLibrary.Staged staged;
                try {
                    staged = extensions.stage(request.folder);
                } catch (Exception ex) {
                    final String failure = builderMessage(ex);
                    manager.main.post(() -> respondBuilder(extensionId, BuilderTools.error(failure)));
                    return;
                }
                if (Builder.SUBMIT_EXTENSION.equals(request.tool)) {
                    try {
                        extensions.checkSubmission(staged);
                    } catch (Exception ex) {
                        new Thread(staged::discard, "builder-ext-discard").start();
                        final String failure = builderMessage(ex);
                        manager.main.post(() -> respondBuilder(extensionId, BuilderTools.error(failure)));
                        return;
                    }
                    manager.main.post(() -> planBuilderExtension(extensionId, staged, request.reason));
                } else {
                    final LinkedHashMap<String,String> hashes;
                    final LinkedHashMap<String,Skills.PreviewText> previews;
                    try {
                        extensions.checkSubmission(staged);
                        hashes = Extensions.fileHashes(staged.dir);
                        previews = Extensions.filePreviews(staged.dir);
                    } catch (Exception ex) {
                        new Thread(staged::discard, "builder-ext-discard").start();
                        final String failure = builderMessage(ex);
                        manager.main.post(() -> respondBuilder(extensionId, BuilderTools.error(failure)));
                        return;
                    }
                    manager.main.post(() -> promptBuilderExtensionTest(extensionId, staged, hashes, previews));
                }
                return;
            }
            manager.main.post(() -> respondBuilder(extensionId, BuilderTools.error("Unknown Builder tool.")));
        }, "builder-tool").start();
    }

    private void planBuilderSkill(final String extensionId, final SkillLibrary.Staged staged, String reason) {
        if (closed || manager.skills == null) {
            new Thread(staged::discard, "builder-skill-discard").start();
            return;
        }
        final SkillLibrary.PendingSave save;
        try {
            save = manager.skills.planPending("", staged, reason);
        } catch (Exception ex) {
            new Thread(staged::discard, "builder-skill-discard").start();
            respondBuilder(extensionId, BuilderTools.error(builderMessage(ex)));
            return;
        }
        final SkillLibrary skills = manager.skills;
        new Thread(() -> {
            String failure = null;
            try { save.place(); }
            catch (Exception ex) { failure = builderMessage(ex); }
            final String placedError = failure;
            manager.main.post(() -> commitBuilderSkill(extensionId, skills, save, placedError));
        }, "builder-skill-place").start();
    }

    private void commitBuilderSkill(final String extensionId, final SkillLibrary skills,
            final SkillLibrary.PendingSave save, String placedError) {
        Store.Skill saved = null;
        String error = placedError;
        if (error == null) {
            try { saved = save.commit(); }
            catch (Exception ex) { error = builderMessage(ex); }
        }
        if (saved == null) {
            new Thread(save::cleanUp, "builder-skill-clean").start();
            respondBuilder(extensionId, BuilderTools.error(error));
            return;
        }
        String name = save.staged.info.name;
        manager.syncApprovals();
        String message = "Submitted skill " + name
            + " for the owner's approval. It is not available until the owner approves it.";
        if (save.rejectionNotice != null && !save.rejectionNotice.isEmpty())
            message += "\n\n" + save.rejectionNotice;
        respondBuilder(extensionId, BuilderTools.ok(message));
    }

    private void planBuilderExtension(final String extensionId, final ExtensionLibrary.Staged staged, String reason) {
        if (closed || manager.extensions == null) {
            new Thread(staged::discard, "builder-ext-discard").start();
            return;
        }
        final ExtensionLibrary.PendingSave save;
        try {
            save = manager.extensions.planPending("", staged, reason);
        } catch (Exception ex) {
            new Thread(staged::discard, "builder-ext-discard").start();
            respondBuilder(extensionId, BuilderTools.error(builderMessage(ex)));
            return;
        }
        final ExtensionLibrary extensions = manager.extensions;
        new Thread(() -> {
            String failure = null;
            try { save.place(); }
            catch (Exception ex) { failure = builderMessage(ex); }
            final String placedError = failure;
            manager.main.post(() -> commitBuilderExtension(extensionId, extensions, save, placedError));
        }, "builder-ext-place").start();
    }

    private void commitBuilderExtension(final String extensionId, final ExtensionLibrary extensions,
            final ExtensionLibrary.PendingSave save, String placedError) {
        Store.Extension saved = null;
        String error = placedError;
        if (error == null) {
            try { saved = save.commit(); }
            catch (Exception ex) { error = builderMessage(ex); }
        }
        if (saved == null) {
            new Thread(save::cleanUp, "builder-ext-clean").start();
            respondBuilder(extensionId, BuilderTools.error(error));
            return;
        }
        String name = save.staged.manifest.name;
        manager.syncApprovals();
        String message = "Submitted extension " + name
            + " for the owner's approval. It is not available until the owner approves it.";
        if (save.rejectionNotice != null && !save.rejectionNotice.isEmpty())
            message += "\n\n" + save.rejectionNotice;
        respondBuilder(extensionId, BuilderTools.ok(message));
    }

    private void promptBuilderExtensionTest(final String builderCallId, final ExtensionLibrary.Staged staged,
            final LinkedHashMap<String,String> hashes,
            final LinkedHashMap<String,Skills.PreviewText> filePreviews) {
        if (closed || manager.store == null) {
            new Thread(staged::discard, "builder-ext-discard").start();
            return;
        }
        final MainActivity activity = manager.activity;
        if (activity == null || activity.isDestroyed() || activity.deleting || !manager.appVisible()
                || activity.runtime != this) {
            new Thread(staged::discard, "builder-ext-discard").start();
            respondBuilder(builderCallId, BuilderTools.error(
                "Open the Builder session in Agent Lab so the owner can tap to run the test."));
            return;
        }
        final Extensions.Manifest manifest = staged.manifest;
        final Store.ExtensionTest previous = manager.store.extensionTest(manifest.name);
        final List<Skills.Change> changes = Extensions.changedPaths(
            previous == null ? Collections.<String,String>emptyMap() : previous.files, hashes);
        final List<Skills.FilePreview> previewChanges = Extensions.draftPreviews(changes, filePreviews);
        final LinkedHashMap<String,String> form = Extensions.formValues(manifest, Collections.<String,String>emptyMap());
        final ExtensionsUi.TestRequest request = new ExtensionsUi.TestRequest(
            manifest.name, manifest.description, manifest, previewChanges, previous == null, false,
            form, previous == null ? 0 : previous.time, previous != null && previous.passed,
            previous == null ? "" : previous.summary);
        activity.extensionsUi.promptTest(request, new ExtensionsUi.TestPrompt() {
            public void cancel() {
                new Thread(staged::discard, "builder-ext-discard").start();
                respondBuilder(builderCallId, BuilderTools.error(ChatModel.REFUSED + "The owner cancelled the test run."));
            }
            public void run(final Map<String,String> rawValues, final ExtensionsUi.TestResultSink sink) {
                if (closed || engine == null) {
                    new Thread(staged::discard, "builder-ext-discard").start();
                    sink.done(false, "The engine is not running.");
                    respondBuilder(builderCallId, BuilderTools.error("The engine is not running."));
                    return;
                }
                final LinkedHashMap<String,String> normalized;
                try {
                    normalized = Extensions.normalizeValues(manifest, rawValues);
                } catch (Exception ex) {
                    new Thread(staged::discard, "builder-ext-discard").start();
                    String message = builderMessage(ex);
                    sink.done(false, message);
                    respondBuilder(builderCallId, BuilderTools.error(message));
                    return;
                }
                final String testDigest = Extensions.settingsDigest(Extensions.settingsJson(manifest, normalized));
                engine.testExtension(staged.dir, manifest, normalized, (passed, summary) ->
                    manager.main.post(() -> {
                        if (manager.store != null) try {
                            manager.store.saveExtensionTest(manifest.name, hashes, testDigest, passed, summary,
                                normalized, System.currentTimeMillis());
                        } catch (Exception ignored) {}
                        new Thread(staged::discard, "builder-ext-discard").start();
                        sink.done(passed, summary);
                        if (closed) return;
                        respondBuilder(builderCallId, passed
                            ? BuilderTools.ok("Test passed: " + summary)
                            : BuilderTools.error("Test failed: " + summary));
                    }));
            }
        });
    }

    private void submitBuilderProposal(final String extensionId, String reason, List<?> changes) {
        if (closed || manager.store == null) return;
        try {
            Proposals.Proposal proposal = Proposals.create(manager.store, reason, changes);
            manager.store.addProposal(proposal);
            manager.syncApprovals();
            respondBuilder(extensionId, BuilderTools.ok("Proposed " + proposal.changes.size()
                + " change" + (proposal.changes.size() == 1 ? "" : "s")
                + " for the owner's review. Nothing is applied until the owner accepts them."));
        } catch (Exception ex) {
            respondBuilder(extensionId, BuilderTools.error(builderMessage(ex)));
        }
    }

    private void respondBuilder(String extensionId, String answer) {
        if (closed || engine == null) return;
        engine.respondExtension(extensionId, answer);
    }

    private static String builderMessage(Throwable ex) {
        String message = ex == null ? null : ex.getMessage();
        return message == null || message.trim().isEmpty()
            ? (ex == null ? "The Builder request failed." : ex.getClass().getSimpleName()) : message;
    }

    // Reads this runtime's profile session files off the UI thread and answers through this engine.
    private void handleSessionTool(final String extensionId, String payloadText) {
        JSONObject payload;
        try { payload = new JSONObject(payloadText); } catch (JSONException ex) {
            if (engine != null) engine.respondExtension(extensionId, "Error: invalid session request.");
            return;
        }
        Store.Profile profile = manager.store == null ? null : manager.store.findProfile(profileId);
        if (profile == null) { if (engine != null) engine.respondExtension(extensionId, "Error: no agent profile is active."); return; }
        final String tool = payload.optString("tool");
        final JSONObject params = payload.optJSONObject("params");
        final String current = sessionPath;
        new Thread(() -> {
            String result;
            try {
                File dir = manager.sessionDirFor(profileId);
                SessionIndex index = manager.indexFor(profileId);
                if ("search_sessions".equals(tool))
                    result = SessionReader.search(dir, index,
                        params == null ? "" : params.optString("query", ""),
                        params == null ? 0 : params.optInt("limit", 0), current);
                else if ("read_session".equals(tool))
                    result = SessionReader.read(dir, index,
                        params == null ? "" : params.optString("session", ""),
                        params == null ? 1 : params.optInt("part", 1), current);
                else result = "Error: unknown session tool.";
            } catch (Exception ex) {
                result = "Error: " + (ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage());
            }
            final String value = result;
            manager.main.post(() -> {
                if (!closed && engine != null) engine.respondExtension(extensionId, value);
            });
        }, "session-tool").start();
    }

    private static String failToken() throws AuthManager.AuthError {
        throw new AuthManager.AuthError(AuthManager.KIND_SIGN_IN, AuthManager.SIGN_IN_AGAIN);
    }

    private static Object plain(Object value) {
        if (value == null || value == JSONObject.NULL) return null;
        if (value instanceof JSONObject) {
            JSONObject o = (JSONObject) value;
            LinkedHashMap<String,Object> map = new LinkedHashMap<>();
            Iterator<String> keys = o.keys();
            while (keys.hasNext()) { String k = keys.next(); map.put(k, plain(o.opt(k))); }
            return map;
        }
        if (value instanceof JSONArray) {
            JSONArray a = (JSONArray) value;
            ArrayList<Object> list = new ArrayList<>();
            for (int i = 0; i < a.length(); i++) list.add(plain(a.opt(i)));
            return list;
        }
        return value;
    }

    private void maybeReady() {
        if (!bootOk || !gateReady || ready || closed) return;
        ready = true;
        starting = false;
        status = "Engine ready";
        manager.notifyRuntime(this);
        manager.deliverTimedResults(this);
        if (activeRoute == null && !routeQueue.isEmpty()) startNextRoute();
    }

    private void addMcpNotice(String text) {
        if (mcpNotices.contains(text)) return;
        mcpNotices.add(text);
        chat.notice(text);
    }

    private void addSkillNotice(String text) {
        if (skillNotices.contains(text)) return;
        skillNotices.add(text);
        chat.notice(text);
    }

    private void addExtensionNotice(String text) {
        if (extensionNotices.contains(text)) return;
        extensionNotices.add(text);
        chat.notice(text);
    }

    private void loadHistory(JSONArray entries, String leafId) {
        if (unattached || entries == null || running || queued) return;
        ChatModel loaded = new ChatModel(this::redact);
        List<?> saved = (List<?>) plain(entries);
        loaded.history(saved, leafId);
        if (loaded.isEmpty()) return;
        chat.history(saved, leafId);
        File dir = manager.profileDir(profileId);
        if (dir != null) chat.setRoutes(RouteTrace.session(dir, traceSession()));
        for (String notice : mcpNotices) chat.notice(notice);
        for (String notice : skillNotices) chat.notice(notice);
        for (String notice : extensionNotices) chat.notice(notice);
        manager.notifyRuntime(this);
    }

    private String redact(String s) {
        if (s == null) return "Unknown error";
        if (config == null) return s;
        s = McpServers.redact(s, config.mcp.env.values());
        return config.key.isEmpty() ? s : s.replace(config.key, "[redacted]");
    }

    private void fail(String s) {
        boolean hadRestricted = hasRestrictedWork();
        ready = false;
        starting = false;
        stopping = false;
        routeFallbackPromptPending = false;
        if (!hadRestricted) chat.clearRouteNotice();
        if (confirmations.hasPending()) confirmations.clear();
        abandonRoutedPending("The session ended before the call ran.");
        if (hadRestricted) refuseDroppedRestricted("engine_not_ready");
        manager.phoneAccess.cancel(this);
        if (asks.hasPending()) asks.clear();
        if (!hadRestricted) {
            chat.settle();
            chat.notice(redact(s));
        }
        status = "Engine error";
        if (running) {
            running = false;
            lastRunFailed = true;
            manager.runFinished(this, true);
        } else if (queued) {
            queued = false;
            clearQueued();
            manager.queuedFailed(this);
        } else {
            manager.confirmationChanged(this);
            manager.notifyRuntime(this);
        }
        continueRouteQueue();
    }

    // Drops every queued/active restricted request with feedback; never leaves one to run later.
    private void refuseDroppedRestricted(String reason) {
        boolean any = false;
        if (activeRoute != null && activeRoute.restricted()) {
            RoutedRequest req = activeRoute;
            manager.wakeDecisionFeedback(profileId, req.guard, WakeGuard.fallback(req.guard, reason));
            activeRoute = null;
            any = true;
        }
        ArrayList<RoutedRequest> keep = new ArrayList<>();
        for (RoutedRequest req : routeQueue) {
            if (req.restricted()) {
                manager.wakeDecisionFeedback(profileId, req.guard, WakeGuard.fallback(req.guard, reason));
                any = true;
            } else keep.add(req);
        }
        routeQueue.clear();
        routeQueue.addAll(keep);
        for (RoutedCall rc : new ArrayList<>(routedCalls.values())) {
            if (rc.job.request.restricted()) {
                routedCalls.remove(rc.id);
                rc.job.finished = true;
                hideRestricted(rc.job);
                if (!any) {
                    manager.wakeDecisionFeedback(profileId, rc.job.request.guard, WakeGuard.stopped(rc.job.request.guard));
                    any = true;
                }
            }
        }
        if (any) manager.restrictedFinished(this, "", false);
        refreshRestrictedFlag();
    }

    Engine detachEngine() {
        closed = true;
        routeFallbackPromptPending = false;
        routeGeneration++;
        boolean hadRestricted = hasRestrictedWork();
        if (hadRestricted) {
            for (RoutedRequest req : routeQueue)
                if (req.restricted()) manager.wakeDecisionFeedback(profileId, req.guard, WakeGuard.stopped(req.guard));
            if (activeRoute != null && activeRoute.restricted())
                manager.wakeDecisionFeedback(profileId, activeRoute.guard, WakeGuard.stopped(activeRoute.guard));
            for (RoutedCall rc : routedCalls.values())
                if (rc.job.request.restricted()) {
                    manager.wakeDecisionFeedback(profileId, rc.job.request.guard, WakeGuard.stopped(rc.job.request.guard));
                    break;
                }
            manager.restrictedFinished(this, "", false);
        }
        // An unfinished wake command gets no record here: the phone may still lock before it ends.
        for (RoutedCall rc : routedCalls.values()) hideRestricted(rc.job);
        routeQueue.clear();
        activeRoute = null;
        chat.clearRouteNotice();
        routedCalls.clear();
        confirmations.clear();
        manager.phoneAccess.cancel(this);
        asks.clear();
        routeWasRestricted = false;
        Engine e = engine;
        engine = null;
        return e;
    }

    String progressStatus() {
        if (queued) return SessionNotices.STATUS_QUEUED;
        if (confirmations.hasPending()) return SessionNotices.STATUS_CONFIRM;
        if (asks.hasPending()) return SessionNotices.STATUS_ASK;
        if (stopping) return SessionNotices.STATUS_STOPPING;
        if (hasRoutedWork()) return SessionNotices.STATUS_ROUTING;
        return SessionNotices.STATUS_WORKING;
    }

    // In-flight routing keeps the runtime alive across focus changes and runFinished.
    boolean hasRoutedWork() {
        return activeRoute != null || !routeQueue.isEmpty() || !routedCalls.isEmpty();
    }

    boolean hasRestrictedWork() {
        if (activeRoute != null && activeRoute.restricted()) return true;
        for (RoutedRequest req : routeQueue) if (req.restricted()) return true;
        for (RoutedCall rc : routedCalls.values()) if (rc.job.request.restricted()) return true;
        return false;
    }

    boolean isActive() {
        return running || queued || confirmations.hasPending() || asks.hasPending() || hasRoutedWork();
    }
}
