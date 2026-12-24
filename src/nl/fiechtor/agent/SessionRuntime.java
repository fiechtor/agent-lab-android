package nl.fiechtor.agent;

import android.os.SystemClock;
import org.json.*;
import java.io.File;
import java.util.*;

// One running or open session: its engine, chat entries, confirmations and run state.
// All mutable state is touched on the main thread.
final class SessionRuntime {
    static final class Entry {
        final String role;
        String text;
        Entry(String role, String text) { this.role = role; this.text = text; }
    }

    final String id = UUID.randomUUID().toString();
    final SessionManager manager;
    final String profileId, profileName;
    final ArrayList<Entry> entries = new ArrayList<>();
    final Confirmations confirmations;
    final Ask asks;
    List<Todos.Task> todoTasks = new ArrayList<>();
    boolean todoExpanded;

    String sessionPath;
    String status = "";
    int streamingIndex = -1;
    boolean ready, starting, gateReady, bootOk, closed;
    boolean historyLoaded;
    boolean queued, running, stopping;
    long startMs;
    int runNumber;
    String queuedPrompt;
    boolean queuedSpoken, lastRunSpoken;
    boolean lastRunFailed;
    boolean configStale;
    private Engine.Config config;
    // MCP servers and skills this session started without. Kept apart so loading the history keeps them.
    private final ArrayList<String> mcpNotices = new ArrayList<>();
    private final ArrayList<String> skillNotices = new ArrayList<>();
    private final ArrayList<String> extensionNotices = new ArrayList<>();
    private Engine engine;
    private SkillCopies skillCopies;
    private ExtensionCopies extensionCopies;

    SessionRuntime(SessionManager manager, Engine.Config config, String profileId, String profileName, String sessionPath) {
        this.manager = manager;
        this.config = config;
        this.profileId = profileId;
        this.profileName = profileName;
        this.sessionPath = sessionPath;
        this.confirmations = new Confirmations(
            new Confirmations.Clock() { public long nowMs() { return SystemClock.elapsedRealtime(); } },
            new Confirmations.Responder() {
                public void answer(Confirmations.Request request, boolean allow, String reason) { answerGate(request, allow, reason); }
            });
        this.asks = new Ask(
            new Ask.Clock() { public long nowMs() { return SystemClock.elapsedRealtime(); } },
            new Ask.Responder() {
                public void answer(Ask.Request request, String answer, boolean cancelled) {
                    if (closed || engine == null) return;
                    if (cancelled) engine.cancelExtension(request.id);
                    else engine.respondExtension(request.id, answer);
                }
            });
    }

    boolean usesServer(String serverId) { return config.mcp.servers.contains(serverId); }
    boolean usesSkill(String skillId) { return config != null && config.skillIds.contains(skillId); }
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
            if (bootOk) { status = "Gate not loaded"; appendEntry("Error", "The gate extension did not load, so the session did not start."); }
            else { status = "Startup timeout"; appendEntry("Error", "Pi-Bolt did not respond to the runtime check within 60 seconds."); }
            manager.notifyRuntime(SessionRuntime.this);
        }, 60000);
    }

    void queuePrompt(String text) { queuePrompt(text, false); }

    void queuePrompt(String text, boolean spoken) {
        streamingIndex = -1;
        entries.add(new Entry("You", text));
        manager.recordTitle(this, text);
        queued = true;
        queuedPrompt = text;
        queuedSpoken = spoken;
        status = SessionNotices.STATUS_QUEUED;
        manager.notifyRuntime(this);
    }

    void startPrompt(String text, boolean append) { startPrompt(text, append, false); }

    void startPrompt(String text, boolean append, boolean spoken) {
        streamingIndex = -1;
        if (append) {
            entries.add(new Entry("You", text));
            manager.recordTitle(this, text);
        }
        queued = false;
        queuedPrompt = null;
        queuedSpoken = false;
        lastRunSpoken = spoken;
        running = true;
        runNumber++;
        stopping = false;
        lastRunFailed = false;
        startMs = System.currentTimeMillis();
        status = SessionNotices.STATUS_WORKING;
        sendPromptToEngine(text);
        manager.notifyRuntime(this);
    }

    private void sendPromptToEngine(String text) {
        if (engine == null || closed) {
            fail("Engine not started");
            return;
        }
        engine.prompt(Voice.enginePrompt(text, lastRunSpoken));
    }

    void requestStop() {
        if (queued) {
            manager.cancelQueued(this);
            return;
        }
        if (!running || stopping) return;
        stopping = true;
        status = SessionNotices.STATUS_STOPPING;
        if (confirmations.hasPending()) confirmations.denyAll("The owner stopped this reply.");
        manager.phoneAccess.cancel(this);
        if (asks.hasPending()) asks.cancel();
        if (engine != null) engine.abort();
        manager.confirmationChanged(this);
        if (asks.hasPending()) manager.askChanged(this);
        manager.notifyRuntime(this);
    }

    void tickConfirm() {
        if (confirmations.hasPending() && confirmations.tick()) manager.confirmationChanged(this);
    }

    void tickAsk() {
        if (asks.hasPending() && asks.tick()) manager.askChanged(this);
    }

    void markQueuedStopped() {
        queued = false;
        queuedPrompt = null;
        queuedSpoken = false;
        status = "Engine ready";
        appendEntry("Error", "Stopped before it ran.");
    }

    void failQueued(String reason) {
        queued = false;
        queuedPrompt = null;
        queuedSpoken = false;
        status = "Engine error";
        appendEntry("Error", reason);
    }

    void answerGate(Confirmations.Request request, boolean allow, String reason) {
        if (request.phoneArgs != null) {
            if (allow) runPhoneTool(request);
            else answerPhone(request.id, false, reason);
        } else if (engine != null) engine.respondExtension(request.id, gateAnswer(allow, reason));
    }

    // The call passed the grant and confirmation check: get the Android access it needs, then run it.
    private void runPhoneTool(final Confirmations.Request request) {
        final int run = runNumber;
        PhoneTools.Tool tool = PhoneTools.tool(request.tool);
        if (tool == null) { answerPhone(request.id, false, "Unknown phone tool."); return; }
        if (!running || stopping) { answerPhone(request.id, false, "The owner stopped this reply."); return; }
        int timeout = manager.store == null ? Store.DEFAULT_CONFIRM_TIMEOUT : manager.store.confirmTimeoutSeconds;
        manager.needAccess(this, tool.access, timeout, error -> {
            if (closed || !ready) return;
            if (error != null) { answerPhone(request.id, false, error); return; }
            // The wait can outlast the reply or the grant.
            Store.Profile profile = manager.store == null ? null : manager.store.findProfile(profileId);
            if (!running || stopping || run != runNumber) { answerPhone(request.id, false, "The owner stopped this reply."); return; }
            if (profile == null || !profile.grants.containsKey(request.tool)) {
                answerPhone(request.id, false, "This profile is not granted the " + request.tool + " tool.");
                return;
            }
            new Thread(() -> {
                String text;
                boolean ok = true;
                try {
                    Map<String,Object> callArgs = request.phoneArgs;
                    if (request.phoneTarget != null) {
                        PhoneTargets.Result now = PhoneTargets.resolve(request.tool, request.phoneArgs, DroidTools.source(manager.app));
                        if (now.error != null || now.target == null || !now.target.snapshot.equals(request.phoneTarget.snapshot))
                            throw new Exception(PhoneTargets.changedMessage(request.tool, now));
                        if (now.target.callArgs != null) callArgs = now.target.callArgs;
                    }
                    text = DroidTools.call(manager.app, request.tool, callArgs);
                } catch (Throwable e) { ok = false; text = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage(); }
                final boolean done = ok;
                final String result = PhoneTools.clip(text);
                manager.main.post(() -> { if (!closed && ready) answerPhone(request.id, done, result); });
            }, "phone-tool").start();
        });
    }

    private void answerPhone(String id, boolean ok, String text) {
        if (engine == null) return;
        try { engine.respondExtension(id, new JSONObject().put("ok", ok).put("text", text == null ? "" : text).toString()); }
        catch (JSONException e) { engine.cancelExtension(id); }
    }

    private static String gateAnswer(boolean allow, String reason) {
        try {
            JSONObject d = new JSONObject();
            d.put("allow", allow);
            if (!allow && reason != null && !reason.isEmpty()) d.put("reason", reason);
            return d.toString();
        } catch (Exception e) { return allow ? "{\"allow\":true}" : "{\"allow\":false}"; }
    }

    private void appendEntry(String role, String text) {
        entries.add(new Entry(role, text));
    }

    private void handle(JSONObject e) {
        String type = e.optString("type");
        if ("extension_ui_request".equals(type)) { handleExtensionUi(e); return; }
        if ("response".equals(type)) {
            String id = e.optString("id");
            if ("history".equals(id)) {
                JSONObject data = e.optJSONObject("data");
                if (e.optBoolean("success") && data != null) loadHistory(data.optJSONArray("messages"));
                historyLoaded = true;
                manager.notifyRuntime(this);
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
                if (data != null) {
                    String file = data.optString("sessionFile", "");
                    if (!file.isEmpty() && !file.equals(sessionPath)) {
                        sessionPath = file;
                        manager.sessionPathChanged(this);
                    }
                }
                final String bootFile = sessionPath;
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
                if (e.optBoolean("success")) { bootOk = true; maybeReady(); }
                else {
                    starting = false; ready = false; status = "Engine check failed";
                    appendEntry("Error", redact(e.optString("error")));
                    manager.notifyRuntime(this);
                }
                return;
            }
            if (!e.optBoolean("success") && "prompt".equals(e.optString("command"))) {
                streamingIndex = -1;
                appendEntry("Error", redact(e.optString("error")));
                if (running) {
                    running = false; stopping = false; status = "Engine ready";
                    lastRunFailed = true;
                    manager.runFinished(this, true);
                } else {
                    status = "Engine ready";
                    manager.notifyRuntime(this);
                }
            }
            return;
        }
        if ("message_update".equals(type)) {
            JSONObject update = e.optJSONObject("assistantMessageEvent");
            if (update != null && "text_delta".equals(update.optString("type"))) appendDelta(update.optString("delta"));
        } else if ("message_end".equals(type)) {
            JSONObject msg = e.optJSONObject("message");
            if (msg != null && "assistant".equals(msg.optString("role"))) {
                String err = msg.optString("errorMessage", "");
                String complete = content(msg);
                if (streamingIndex < 0 && !complete.isEmpty()) {
                    streamingIndex = entries.size();
                    entries.add(new Entry("Assistant", complete));
                }
                if (!err.isEmpty()) {
                    streamingIndex = -1;
                    lastRunFailed = true;
                    appendEntry("Error", redact(err));
                }
                streamingIndex = -1;
                manager.notifyRuntime(this);
            }
        } else if ("tool_execution_start".equals(type)) {
            streamingIndex = -1;
            appendEntry("Tool · " + e.optString("toolName"), String.valueOf(e.opt("args")));
            status = "Running local tool…";
            manager.notifyRuntime(this);
        } else if ("tool_execution_end".equals(type)) {
            JSONObject result = e.optJSONObject("result");
            String value = content(result);
            if (value.isEmpty()) value = String.valueOf(e.opt("result"));
            String shown = redact(value);
            if (e.optString("toolName", "").startsWith(McpServers.PREFIX)) shown = McpServers.cleanResult(shown);
            appendEntry(e.optBoolean("isError") ? "Error" : "Tool result", shown);
            status = running ? SessionNotices.STATUS_WORKING : "Engine ready";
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
            streamingIndex = -1;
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

    private void appendDelta(String d) {
        if (streamingIndex < 0) {
            streamingIndex = entries.size();
            entries.add(new Entry("Assistant", d));
            manager.notifyRuntime(this);
        } else {
            entries.get(streamingIndex).text += d;
            manager.notifyDelta(this);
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
        boolean phone = PhoneTools.CALL_TAG.equals(e.optString("title"));
        if ("input".equals(method) && (phone || Grants.GATE_TAG.equals(e.optString("title")))) {
            String requestId = e.optString("id");
            try {
                JSONObject payload = new JSONObject(e.optString("placeholder", ""));
                String tool = payload.optString("tool", "");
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
                    manager.needAccess(this, phoneTool.access, timeout, error -> {
                        if (closed || !ready) return;
                        if (error != null) { answerPhone(reqId, false, error); return; }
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
                                if (!running || stopping || run != runNumber) { answerPhone(reqId, false, "The owner stopped this reply."); return; }
                                if (resolved.error != null || resolved.target == null) {
                                    answerPhone(reqId, false, resolved.error == null ? "The target could not be found." : resolved.error);
                                    return;
                                }
                                Store.Profile current = manager.store == null ? null : manager.store.findProfile(profileId);
                                LinkedHashMap<String,String> shown = PhoneTargets.displayArgs(displayArgs, resolved.target);
                                confirmations.enqueue(new Confirmations.Request(reqId, toolName, canonicalArgs, shown, args, ruleId, ruleReason, resolved.target), current, ws, homeDir, timeoutSec);
                                manager.confirmationChanged(SessionRuntime.this);
                            });
                        }, "phone-target").start();
                    });
                    return;
                }
                confirmations.enqueue(new Confirmations.Request(requestId, tool, canonical, display, phoneArgs, guardRuleId, guardReason), profile, workspace, home, timeout);
                manager.confirmationChanged(this);
                return;
            } catch (Exception ex) {
                if (phone) answerPhone(requestId, false, "The phone tool request was invalid.");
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
            asks.enqueue(new Ask.Request(e.optString("id"), payload.optString("question", ""), choices), timeout);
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
            respondBuilder(extensionId, BuilderTools.error("Only the built-in Builder can use this tool."));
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
        final String digest = Extensions.settingsDigest(
            Extensions.settingsJson(manifest, Collections.<String,String>emptyMap()));
        final boolean settingsChanged = previous != null && !digest.equals(previous.settingsDigest);
        // Draft test forms start from manifest defaults only; live or earlier owner-typed values
        // are never prefilled into unapproved code.
        final LinkedHashMap<String,String> form = Extensions.formValues(manifest, Collections.<String,String>emptyMap());
        final ExtensionsUi.TestRequest request = new ExtensionsUi.TestRequest(
            manifest.name, manifest.description, manifest, previewChanges, previous == null, settingsChanged,
            form, previous == null ? 0 : previous.time, previous != null && previous.passed,
            previous == null ? "" : previous.summary);
        activity.extensionsUi.promptTest(request, new ExtensionsUi.TestPrompt() {
            public void cancel() {
                new Thread(staged::discard, "builder-ext-discard").start();
                respondBuilder(builderCallId, BuilderTools.error("The owner cancelled the test run."));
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
    }

    private void addMcpNotice(String text) {
        if (mcpNotices.contains(text)) return;
        mcpNotices.add(text);
        appendEntry("Error", text);
    }

    private void addSkillNotice(String text) {
        if (skillNotices.contains(text)) return;
        skillNotices.add(text);
        appendEntry("Error", text);
    }

    private void addExtensionNotice(String text) {
        if (extensionNotices.contains(text)) return;
        extensionNotices.add(text);
        appendEntry("Error", text);
    }

    private void loadHistory(JSONArray messages) {
        if (messages == null || running || queued) return;
        ArrayList<Entry> loaded = new ArrayList<>();
        for (int i = 0; i < messages.length(); i++) {
            JSONObject m = messages.optJSONObject(i);
            if (m == null) continue;
            String role = m.optString("role");
            if ("user".equals(role)) loaded.add(new Entry("You", Voice.ownerText(content(m))));
            else if ("assistant".equals(role)) {
                String text = content(m);
                if (!text.isEmpty()) loaded.add(new Entry("Assistant", text));
                JSONArray blocks = m.optJSONArray("content");
                if (blocks != null) for (int j = 0; j < blocks.length(); j++) {
                    JSONObject block = blocks.optJSONObject(j);
                    if (block != null && "toolCall".equals(block.optString("type")))
                        loaded.add(new Entry("Tool · " + block.optString("name"), String.valueOf(block.opt("arguments"))));
                }
            } else if ("toolResult".equals(role)) loaded.add(new Entry(m.optBoolean("isError") ? "Error" : "Tool result", content(m)));
        }
        if (loaded.isEmpty()) return;
        entries.clear();
        entries.addAll(loaded);
        for (String notice : mcpNotices) appendEntry("Error", notice);
        for (String notice : skillNotices) appendEntry("Error", notice);
        for (String notice : extensionNotices) appendEntry("Error", notice);
        streamingIndex = -1;
        manager.notifyRuntime(this);
    }

    static String content(JSONObject msg) {
        if (msg == null) return "";
        Object content = msg.opt("content");
        if (content instanceof String) return (String) content;
        JSONArray arr = msg.optJSONArray("content");
        if (arr == null) return "";
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject x = arr.optJSONObject(i);
            if (x != null && "text".equals(x.optString("type"))) {
                if (out.length() > 0) out.append('\n');
                out.append(x.optString("text"));
            }
        }
        return out.toString();
    }

    private String redact(String s) {
        if (s == null) return "Unknown error";
        if (config == null) return s;
        s = McpServers.redact(s, config.mcp.env.values());
        return config.key.isEmpty() ? s : s.replace(config.key, "[redacted]");
    }

    private void fail(String s) {
        ready = false;
        starting = false;
        stopping = false;
        if (confirmations.hasPending()) confirmations.clear();
        manager.phoneAccess.cancel(this);
        if (asks.hasPending()) asks.clear();
        appendEntry("Error", redact(s));
        status = "Engine error";
        if (running) {
            running = false;
            lastRunFailed = true;
            manager.runFinished(this, true);
        } else if (queued) {
            queued = false;
            queuedPrompt = null;
            manager.queuedFailed(this);
        } else {
            manager.confirmationChanged(this);
            manager.notifyRuntime(this);
        }
    }

    Engine detachEngine() {
        closed = true;
        confirmations.clear();
        manager.phoneAccess.cancel(this);
        asks.clear();
        Engine e = engine;
        engine = null;
        return e;
    }

    String progressStatus() {
        if (queued) return SessionNotices.STATUS_QUEUED;
        if (confirmations.hasPending()) return SessionNotices.STATUS_CONFIRM;
        if (asks.hasPending()) return SessionNotices.STATUS_ASK;
        if (stopping) return SessionNotices.STATUS_STOPPING;
        return SessionNotices.STATUS_WORKING;
    }

    boolean isActive() { return running || queued || confirmations.hasPending() || asks.hasPending(); }
}
