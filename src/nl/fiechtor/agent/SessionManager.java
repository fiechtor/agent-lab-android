package nl.fiechtor.agent;

import android.app.Notification;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import java.io.File;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.CountDownLatch;

// Process-wide session manager: tracks each open session's runtime, the three-session limit,
// foreground service state and notifications. All state changes happen on the main thread.
final class SessionManager {
    static final SessionManager INSTANCE = new SessionManager();

    interface Observer {
        void runtimeChanged(SessionRuntime runtime);
        void runtimeDelta(SessionRuntime runtime);
        void sessionsChanged();
        void runSettled(SessionRuntime runtime);
        // A spoken routed command finished (handled), or fell back without sending to the LLM.
        void routedFinished(SessionRuntime runtime, String spoken, boolean handled);
        // A restricted wake command finished or was refused. VoiceController must not read it,
        // speak its result or start listening; WakeGuard supplies the headless feedback.
        default void routedFinishedRestricted(SessionRuntime runtime, String spoken, boolean handled) {}
    }

    final Handler main = new Handler(Looper.getMainLooper());
    Context app;
    Store store;
    boolean storeLoaded;
    AuthManager auth;
    LoginFlow loginFlow;
    TimedCommands timed;
    SkillLibrary skills;
    ExtensionLibrary extensions;
    MainActivity activity;
    private SessionNotifier notifier;
    private SpeechOutput wakeSpeaker;
    private BroadcastReceiver screenOffReceiver;
    private AgentService service;
    private boolean serviceStarting;
    // The activity and the assistant's sheet may both watch.
    private final java.util.concurrent.CopyOnWriteArrayList<Observer> observers = new java.util.concurrent.CopyOnWriteArrayList<>();
    private final Observer observer = new Observer() {
        public void runtimeChanged(SessionRuntime r) { for (Observer o : observers) o.runtimeChanged(r); }
        public void runtimeDelta(SessionRuntime r) { for (Observer o : observers) o.runtimeDelta(r); }
        public void sessionsChanged() { for (Observer o : observers) o.sessionsChanged(); }
        public void runSettled(SessionRuntime r) { for (Observer o : observers) o.runSettled(r); }
        public void routedFinished(SessionRuntime r, String spoken, boolean handled) {
            for (Observer o : observers) o.routedFinished(r, spoken, handled);
        }
        public void routedFinishedRestricted(SessionRuntime r, String spoken, boolean handled) {
            for (Observer o : observers) o.routedFinishedRestricted(r, spoken, handled);
        }
    };
    private String assistantId;
    private boolean appVisible;
    final PhoneAccess phoneScreen = new PhoneAccess(this);
    final AccessWait phoneAccess = new AccessWait(phoneScreen);
    private String lookingId;
    private String focusedId;
    private static final class ShownConfirm {
        final int id;
        final Confirmations.Request request;
        ShownConfirm(int id, Confirmations.Request request) { this.id = id; this.request = request; }
    }

    private static final class ShownAsk {
        final int id;
        final Ask.Request request;
        ShownAsk(int id, Ask.Request request) { this.id = id; this.request = request; }
    }

    private final LinkedHashMap<String,SessionRuntime> runtimes = new LinkedHashMap<>();
    private final HashSet<String> shownApprovals = new HashSet<>();
    private final RunQueue queue = new RunQueue();
    private final HashMap<String,ShownConfirm> shownConfirm = new HashMap<>();
    private final HashMap<String,ShownAsk> shownAsk = new HashMap<>();
    private int nextConfirmId = 0x30000000, nextAskId = 0x40000000;
    private final HashSet<String> closingKeys = new HashSet<>();
    private final HashMap<String,Thread> closingThreads = new HashMap<>();
    private final HashMap<String,ArrayList<SessionRuntime>> deferredStarts = new HashMap<>();
    private boolean tickerRunning, routedMaterialized;
    private final Runnable ticker = new Runnable() {
        public void run() {
            ArrayList<SessionRuntime> list = new ArrayList<>(runtimes.values());
            for (SessionRuntime r : list) {
                if (r.closed) continue;
                if (r.confirmations.hasPending()) r.tickConfirm();
                if (r.asks.hasPending()) r.tickAsk();
            }
            boolean still = false;
            for (SessionRuntime r : new ArrayList<>(runtimes.values())) {
                if (!r.closed && (r.confirmations.hasPending() || r.asks.hasPending())) still = true;
            }
            if (still) main.postDelayed(this, 200);
            else tickerRunning = false;
        }
    };

    private SessionManager() {}

    // A fallback store from a failed load is replaced by the next activity, which tries again.
    synchronized void init(Context context, Store store, boolean loaded) {
        if (app == null) {
            app = context.getApplicationContext();
            notifier = new SessionNotifier(app);
        }
        ensureScreenOffReceiver();
        ensureRoutedMaterialized();
        ensureTimed(context);
        if (this.store == null || !storeLoaded) {
            this.store = store;
            storeLoaded = loaded;
            skills = new SkillLibrary(this.store, new File(app.getFilesDir(), "skills"));
            extensions = new ExtensionLibrary(this.store, new File(app.getFilesDir(), "extensions"));
        }
        initAuth(context);
        syncApprovals();
    }

    // Latch a lock event while a wake command is pending or running. A quick screen off/on
    // between sampled checks still restricts every guard created before the event.
    private void ensureScreenOffReceiver() {
        if (app == null || screenOffReceiver != null) return;
        final BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) {
                if (intent != null && Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) WakeGuard.onScreenOff();
            }
        };
        try {
            IntentFilter filter = new IntentFilter(Intent.ACTION_SCREEN_OFF);
            if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
            else app.registerReceiver(receiver, filter);
            screenOffReceiver = receiver;
        } catch (RuntimeException ignored) {}
    }

    // ---- timed routed commands ----

    synchronized void ensureTimed(Context context) {
        if (app == null) app = context.getApplicationContext();
        if (notifier == null) notifier = new SessionNotifier(app);
        if (timed == null) timed = new TimedCommands(new File(app.getFilesDir(), "timed-commands.json"));
    }

    // The background timed-command service loads the store itself if no activity has yet.
    synchronized boolean ensureStore(Context context) {
        ensureTimed(context);
        ensureScreenOffReceiver();
        if (store != null && storeLoaded) return true;
        SharedPreferences prefs = context.getSharedPreferences("provider", Context.MODE_PRIVATE);
        SharedPreferences saved = context.getSharedPreferences("agentlab", Context.MODE_PRIVATE);
        Store loaded = null;
        try {
            Store.Legacy legacy = null;
            if (prefs.getBoolean("configured", false)) {
                String key = "";
                boolean keyFailed = false;
                try { key = new SecretStore().load(prefs); } catch (Exception e) { keyFailed = true; }
                legacy = new Store.Legacy(true, prefs.getString("provider", "OpenRouter"),
                    prefs.getString("base", ""), prefs.getString("model", ""), key, keyFailed);
            }
            loaded = Store.load(new AppStorage.Prefs(saved), new AppStorage.Keys(), legacy);
        } catch (Exception ignored) { loaded = null; }
        if (loaded == null) return false;
        store = loaded;
        storeLoaded = true;
        skills = new SkillLibrary(store, new File(app.getFilesDir(), "skills"));
        extensions = new ExtensionLibrary(store, new File(app.getFilesDir(), "extensions"));
        initAuth(context);
        syncApprovals();
        return true;
    }

    private void initAuth(Context context) {
        final Context appContext = context.getApplicationContext();
        if (auth == null)
            auth = new AuthManager(store, new AuthManager.Refresher() {
                public AuthManager.Result refresh(String providerId, String credentialJson) {
                    return AuthEngine.refreshBlocking(appContext, providerId, credentialJson);
                }
            }, null);
        else auth.setStore(store);
        AuthEngine.cleanupStale(appContext);
        if (loginFlow == null) loginFlow = new LoginFlow(appContext, auth);
        else loginFlow.setAuth(auth);
        loginFlow.setCredentialChanged(new LoginFlow.CredentialChanged() {
            public void providerChanged(final String providerId) {
                main.post(() -> applyProviderChange(providerId, null));
            }
        });
    }

    boolean canScheduleExactAlarms() {
        return app != null && TimedAlarm.canScheduleExact(app);
    }

    boolean addAndArmTimed(TimedCommands.Entry entry) throws IOException {
        if (app == null) return false;
        ensureTimed(app);
        if (timed == null || entry == null) return false;
        if (!TimedAlarm.canScheduleExact(app)) return false;
        timed.add(entry);
        if (!TimedAlarm.arm(app, entry)) {
            try { timed.cancel(entry.id); } catch (IOException ignored) {}
            return false;
        }
        TimedAlarm.armBackstop(app, entry);
        TimedAlarm.armCheck(app, entry);
        return true;
    }

    // Moves an undo to count from when its primary call returned and re-arms both alarms.
    boolean rescheduleTimed(String id, long dueAt) {
        if (timed == null || id == null) return false;
        try { timed.reschedule(id, dueAt); } catch (IOException ignored) {}
        TimedCommands.Entry entry = timed.find(id);
        if (entry == null || entry.dueAt != dueAt) return false;
        if (app != null) {
            if (TimedAlarm.canScheduleExact(app)) TimedAlarm.arm(app, entry);
            TimedAlarm.armBackstop(app, entry);
            TimedAlarm.armCheck(app, entry);
        }
        return true;
    }

    void attachTimed(String id, SessionRuntime runtime, String utterance) {
        if (timed == null || id == null || runtime == null) return;
        try { timed.attach(id, runtime.sessionPath, runtime.sessionId, utterance); } catch (IOException ignored) {}
    }

    // Arms an inexact backstop while a due command is starting, in case the process dies.
    void armTimedBackstop(String id) {
        if (timed == null || app == null || id == null) return;
        TimedCommands.Entry entry = timed.find(id);
        if (entry != null) TimedAlarm.armBackstop(app, entry);
    }

    boolean cancelTimed(String id) {
        if (timed == null) return false;
        try {
            if (!timed.cancel(id)) return false;
            if (app != null) TimedAlarm.cancel(app, id);
            return true;
        } catch (IOException e) { return false; }
    }

    void cancelTimedForProfile(String profileId) {
        if (timed == null || profileId == null) return;
        try {
            List<TimedCommands.Entry> removed = timed.cancelProfile(profileId);
            if (app != null) for (TimedCommands.Entry e : removed) TimedAlarm.cancel(app, e.id);
        } catch (IOException ignored) {}
    }

    // A foreground-service start failed (e.g. background restriction): record it and tell the owner.
    void failTimedStart(Context context, String id) {
        if (id == null || id.isEmpty()) return;
        ensureTimed(context);
        if (timed == null || TimedCommandService.runningIds().contains(id)) return;
        TimedCommands.Entry entry = timed.find(id);
        if (entry == null || entry.inFlight) return;
        TimedCommands.Result result = TimedCommands.result(entry, ChatModel.State.NOT_RUN.name(),
            "Not run: the scheduled command could not be started.", System.currentTimeMillis());
        boolean completed;
        try { completed = timed.complete(id, result); }
        catch (IOException e) { completed = false; }
        if (!completed) return;
        if (app != null) TimedAlarm.cancel(app, id);
        main.post(() -> {
            notifyTimedResult(result);
            deliverTimedResultsToOpen();
        });
    }

    void promptExactAlarm(String message) {
        final MainActivity a = activity;
        if (a == null || a.isDestroyed()) return;
        main.post(() -> a.promptExactAlarm(message));
    }

    // Re-arms waiting entries after a restart or permission change and reports overdue ones.
    // It always runs on the main thread, where markInFlight happens, so a live run is not
    // mistaken for an interrupted one.
    void reconcileTimed(Context context) {
        ensureTimed(context);
        if (timed == null || app == null) return;
        if (Looper.myLooper() != Looper.getMainLooper()) {
            CountDownLatch done = new CountDownLatch(1);
            main.post(() -> { try { reconcileTimedOnMain(); } finally { done.countDown(); } });
            try { done.await(); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            return;
        }
        reconcileTimedOnMain();
    }

    private void reconcileTimedOnMain() {
        long now = System.currentTimeMillis();
        Set<String> active = TimedCommandService.runningIds();
        boolean exact = TimedAlarm.canScheduleExact(app);
        ArrayList<TimedCommands.Result> made = new ArrayList<>();
        try {
            if (!exact) {
                Set<String> skip = new HashSet<>(active);
                skip.addAll(TimedCommandService.pendingPrimaryIds());
                made.addAll(timed.accessMissing(now, skip));
            }
            made.addAll(timed.reconcile(now, active));
        } catch (IOException e) { return; }
        for (TimedCommands.Result r : made) TimedAlarm.cancel(app, r.id);
        for (TimedCommands.Entry e : timed.entries()) {
            if (active.contains(e.id) || TimedCommands.expired(e, now)) continue;
            if (exact) TimedAlarm.arm(app, e);
            TimedAlarm.armBackstop(app, e);
            if (e.dueAt > now) TimedAlarm.armCheck(app, e);
        }
        for (TimedCommands.Result r : made) notifyTimedResult(r);
        if (!made.isEmpty()) {
            for (SessionRuntime r : new ArrayList<>(runtimes.values())) deliverTimedResults(r);
        }
    }

    void notifyTimedResult(TimedCommands.Result result) {
        if (result == null) return;
        if (timed == null || notifier == null) {
            if (app != null) ensureTimed(app);
            if (timed == null || notifier == null) return;
        }
        SessionRuntime rt = result.sessionPath == null || result.sessionPath.isEmpty()
            ? null : findRuntime(result.profileId, result.sessionPath);
        if (result.restricted) {
            Store.Profile profile = store == null ? null : store.findProfile(result.profileId);
            wakeFeedback(profile, WakeGuard.feedback(profile, result.message,
                result.speaker == WakeGuard.Speaker.NOT_TRAINED));
            return;
        }
        if (result.ok() && rt != null && isLookingAt(rt)) return;
        notifier.showTimedResult(result.profileName, Routing.timedCommandLabel(result), result.message,
            result.profileId, result.sessionPath, result.id);
    }

    void deliverTimedResultsToOpen() {
        main.post(() -> {
            for (SessionRuntime r : new ArrayList<>(runtimes.values())) deliverTimedResults(r);
        });
    }

    void deliverTimedResults(SessionRuntime runtime) {
        if (runtime == null || runtime.closed || !runtime.ready || !runtime.historyLoaded || timed == null) return;
        List<TimedCommands.Result> results;
        try { results = timed.takeResults(runtime.profileId, runtime.sessionPath, runtime.sessionId); }
        catch (IOException e) { return; }
        for (TimedCommands.Result result : results) runtime.appendTimedResult(result);
    }

    // Keeps one notification for each pending skill submission and Builder proposal.
    void syncApprovals() {
        if (store == null || notifier == null) return;
        LinkedHashMap<String,Runnable> wanted = new LinkedHashMap<>();
        for (Store.Skill s : store.skills) {
            if (!s.pending()) continue;
            final String id = s.id, name = s.name == null ? "" : s.name, reason = s.pendingReason == null ? "" : s.pendingReason;
            final String server = s.imported() ? store.skillServer(s) : "";
            wanted.put("s:" + id, () -> notifier.showSkillApproval(id, name, reason, server));
        }
        for (Store.Extension e : store.extensions) {
            if (!e.pending()) continue;
            final String id = e.id, name = e.pendingName == null ? "" : e.pendingName,
                reason = e.pendingReason == null ? "" : e.pendingReason;
            wanted.put("e:" + id, () -> notifier.showExtensionApproval(id, name, reason));
        }
        for (Proposals.Proposal p : store.proposals) {
            final String id = p.id, reason = p.reason == null ? "" : p.reason;
            final int count = p.changes.size();
            wanted.put("p:" + id, () -> notifier.showProposalApproval(id, count, reason));
        }
        for (String key : new ArrayList<>(shownApprovals)) {
            if (wanted.containsKey(key)) continue;
            notifier.cancelApproval(key.substring(0, 1), key.substring(2));
            shownApprovals.remove(key);
        }
        for (Map.Entry<String,Runnable> entry : wanted.entrySet()) {
            if (shownApprovals.contains(entry.getKey())) continue;
            entry.getValue().run();
            shownApprovals.add(entry.getKey());
        }
    }

    void attachObserver(Observer watcher) { observers.addIfAbsent(watcher); }
    void detachObserver(Observer watcher) { observers.remove(watcher); }

    // The session the assistant's sheet shows counts as looked at, without the app being open.
    void setAssistantLooking(SessionRuntime runtime) {
        String next = runtime == null || runtime.closed ? null : runtime.id;
        if (Objects.equals(assistantId, next)) return;
        assistantId = next;
        syncConfirmNotifications();
        syncAskNotifications();
        ensureTicker();
    }

    void attachService(AgentService service) {
        this.service = service;
        serviceStarting = false;
    }

    void detachService(AgentService service) {
        if (this.service == service) this.service = null;
    }

    void onServiceStart(AgentService service) {
        this.service = service;
        serviceStarting = false;
        syncServiceAndProgress();
    }

    // ---- opening and configuring sessions ----

    File profileDir(String profileId) {
        return new File(new File(app.getFilesDir(), "profiles"), Engine.safeId(profileId));
    }

    private File sessionDir(String profileId) { return new File(profileDir(profileId), "sessions"); }
    private File indexFile(String profileId) { return new File(sessionDir(profileId), ".index"); }

    SessionIndex indexFor(String profileId) { return SessionIndex.load(indexFile(profileId)); }
    File sessionDirFor(String profileId) { return sessionDir(profileId); }

    private File workspaceDir(String profileId) { return new File(profileDir(profileId), "workspace"); }

    private void ensureRoutedMaterialized() {
        if (routedMaterialized || app == null) return;
        routedMaterialized = true;
        materializeAllRouted();
    }

    // App start after a kill: a routed-only session lives in its app-side journal, not yet
    // in a Pi JSONL file. Materialize every pending journal so it is listed and can be resumed.
    private void materializeAllRouted() {
        File profiles = new File(app.getFilesDir(), "profiles");
        File[] dirs = profiles.listFiles();
        if (dirs == null) return;
        for (File dir : dirs) {
            if (dir == null || !dir.isDirectory()) continue;
            File sessions = new File(dir, "sessions");
            SessionIndex index = SessionIndex.load(new File(sessions, ".index"));
            if (RouteSessions.materializeAll(dir, sessions, index).isEmpty()) continue;
            try { index.save(new File(sessions, ".index")); } catch (IOException ignored) {}
        }
    }

    void materializeRouted(SessionRuntime runtime) {
        if (runtime == null || runtime.unattached || app == null || runtime.sessionPath == null || runtime.sessionPath.isEmpty()) return;
        RouteSessions.Materialized m = RouteSessions.materializeResult(
            profileDir(runtime.profileId), sessionDir(runtime.profileId), runtime.sessionPath);
        if (m == null) return;
        SessionIndex index = indexFor(runtime.profileId);
        index.touch(m.file.getName(), m.title, m.time);
        try { index.save(indexFile(runtime.profileId)); } catch (IOException ignored) {}
    }

    // A routed command completed before Pi wrote a session file: keep it in the app journal
    // until the runtime closes or the next app start materializes it as a Pi session.
    void recordRoutedSession(SessionRuntime runtime, String sessionId, String utterance,
            String context, Map<String,Object> details) {
        if (runtime == null || runtime.unattached || app == null || runtime.sessionPath == null || runtime.sessionPath.isEmpty()) return;
        RouteSessions.record(profileDir(runtime.profileId), sessionDir(runtime.profileId),
            runtime.sessionPath, sessionId, workspaceDir(runtime.profileId).getAbsolutePath(),
            utterance, context, details, System.currentTimeMillis());
    }

    void recordTitle(SessionRuntime runtime, String prompt) {
        if (runtime == null || runtime.unattached || runtime.sessionPath == null || runtime.sessionPath.isEmpty()) return;
        SessionIndex index = indexFor(runtime.profileId);
        index.touch(new File(runtime.sessionPath).getName(), prompt, System.currentTimeMillis());
        try { index.save(indexFile(runtime.profileId)); } catch (IOException ignored) {}
    }

    String lastSessionPath(String profileId) {
        List<SessionIndex.Session> sessions = indexFor(profileId).scan(sessionDir(profileId));
        return sessions.isEmpty() ? null : sessions.get(0).file.getPath();
    }

    // Pi writes a new session's file only once a reply arrives. One still on its first reply is
    // nevertheless the profile's last session.
    SessionRuntime unsavedActive(String profileId) {
        SessionRuntime found = null;
        for (SessionRuntime r : runtimes.values())
            if (!r.closed && !r.unattached && profileId.equals(r.profileId) && r.isActive()
                    && (r.sessionPath == null || !new File(r.sessionPath).isFile())) found = r;
        return found;
    }

    SessionRuntime lastRuntime(String profileId) {
        String last = lastSessionPath(profileId);
        return last == null ? null : findRuntime(profileId, last);
    }

    private Engine.Config buildConfig(Store.Profile profile, String resumePath, boolean newSession) {
        return buildConfig(profile, resumePath, newSession, false);
    }

    private Engine.Config buildConfig(Store.Profile profile, String resumePath, boolean newSession, boolean noSession) {
        if (profile == null || store == null) return null;
        Store.Provider provider = store.providerFor(profile);
        if (provider == null || provider.keyError || provider.needsSignIn()
                || profile.model == null || profile.model.isEmpty()) return null;
        Engine.Config config = new Engine.Config(profile.id, profile.name, provider.preset, provider.base, profile.model, provider.key,
            profile.systemPrompt, profile.thinking, Grants.grantedTools(profile),
            sessionDir(profile.id).getPath(), newSession ? null : resumePath, false);
        config.noSession = noSession;
        config.oauth = provider.isOAuth();
        config.providerFields.putAll(provider.fields);
        config.mcp = McpServers.setup(store.serversFor(profile), config.tools);
        if (EngineFiles.profileAssetsAllowed(noSession)) {
            if (skills == null && app != null) skills = new SkillLibrary(store, new File(app.getFilesDir(), "skills"));
            if (skills != null) {
                SkillLibrary.Selection selection = skills.selection(profile);
                config.skills.addAll(selection.paths);
                config.skillIds.addAll(selection.ids);
                config.skillOrigins.putAll(selection.origins);
                config.skillNotices.addAll(selection.notices);
            }
            if (extensions == null && app != null) extensions = new ExtensionLibrary(store, new File(app.getFilesDir(), "extensions"));
            if (extensions != null) {
                ExtensionLibrary.Selection selection = extensions.selection(profile);
                config.extensions.addAll(selection.extensions);
                config.extensionNotices.addAll(selection.notices);
                for (String tool : selection.toolNames) if (!config.tools.contains(tool)) config.tools.add(tool);
            }
        }
        return config;
    }

    boolean canConfigure(String profileId) {
        if (store == null) return false;
        Store.Profile profile = store.findProfile(profileId);
        if (profile == null) return false;
        Store.Provider provider = store.providerFor(profile);
        return provider != null && !provider.keyError && !provider.needsSignIn()
            && profile.model != null && !profile.model.isEmpty();
    }

    private static String sessionKey(String profileId, String sessionPath) {
        return profileId == null || sessionPath == null || sessionPath.isEmpty() ? null : profileId + "|" + sessionPath;
    }

    boolean isSessionPath(String profileId, String sessionPath) {
        if (app == null || profileId == null || sessionPath == null || sessionPath.isEmpty()) return false;
        return SessionPaths.isInside(sessionDir(profileId), sessionPath);
    }

    // Tells every engine's command guard which other profiles exist, running ones included.
    // Returns null, or why the policies could not be written.
    String publishGuard() {
        if (app == null || store == null) return null;
        ArrayList<String> ids = new ArrayList<>();
        for (Store.Profile p : store.profiles) ids.add(p.id);
        try {
            ShellGuard.publish(new File(app.getApplicationInfo().dataDir), app.getFilesDir(), app.getPackageName(), ids);
            return null;
        } catch (IOException e) { return String.valueOf(e.getMessage()); }
    }

    private SessionRuntime createRuntime(Store.Profile profile, Engine.Config config, String sessionPath) {
        return createRuntime(profile, config, sessionPath, false);
    }

    private SessionRuntime createRuntime(Store.Profile profile, Engine.Config config, String sessionPath,
            boolean unattached) {
        publishGuard(); // Engine.start writes again and fails the session if the disk refuses.
        SessionRuntime runtime = new SessionRuntime(this, config, profile.id, profile.name, sessionPath, unattached);
        runtimes.put(runtime.id, runtime);
        String key = sessionKey(profile.id, sessionPath);
        if (key != null && closingKeys.contains(key)) {
            runtime.status = "Waiting for the previous engine…";
            runtime.starting = true;
            ArrayList<SessionRuntime> waiting = deferredStarts.get(key);
            if (waiting == null) { waiting = new ArrayList<>(); deferredStarts.put(key, waiting); }
            waiting.add(runtime);
        } else {
            runtime.start();
        }
        notifySessions();
        return runtime;
    }

    SessionRuntime openNew(String profileId) {
        Store.Profile profile = store == null ? null : store.findProfile(profileId);
        if (profile == null) return null;
        Engine.Config config = buildConfig(profile, null, true);
        if (config == null) return null;
        return createRuntime(profile, config, null);
    }

    SessionRuntime openExisting(String profileId, String sessionPath) {
        if (sessionPath == null || sessionPath.isEmpty()) return openNew(profileId);
        if (!isSessionPath(profileId, sessionPath)) return null;
        SessionRuntime existing = findRuntime(profileId, sessionPath);
        if (existing != null && !existing.closed) return existing;
        if (!new File(sessionPath).isFile()) return openNew(profileId);
        Store.Profile profile = store == null ? null : store.findProfile(profileId);
        if (profile == null) return null;
        Engine.Config config = buildConfig(profile, sessionPath, false);
        if (config == null) return null;
        return createRuntime(profile, config, sessionPath);
    }

    SessionRuntime openForProfile(String profileId) {
        String last = lastSessionPath(profileId);
        if (last != null) return openExisting(profileId, last);
        return openNew(profileId);
    }

    // At most one restricted command may own a fresh restricted runtime at a time.
    private boolean hasActiveRestrictedWork() {
        for (SessionRuntime r : runtimes.values())
            if (!r.closed && (r.unattached || r.hasRestrictedWork())) return true;
        return false;
    }

    // A restricted wake command gets a fresh engine with no saved session: no resume path,
    // no history request, no todo restore and no session file or last-session update.
    SessionRuntime openRestricted(String profileId) {
        Store.Profile profile = store == null ? null : store.findProfile(profileId);
        if (profile == null) return null;
        Engine.Config config = buildConfig(profile, null, true, true);
        if (config == null) return null;
        return createRuntime(profile, config, null, true);
    }

    SessionRuntime findRuntime(String profileId, String sessionPath) {
        if (profileId == null || sessionPath == null) return null;
        for (SessionRuntime r : runtimes.values())
            if (!r.closed && profileId.equals(r.profileId) && sessionPath.equals(r.sessionPath)) return r;
        return null;
    }

    SessionRuntime findById(String id) { return id == null ? null : runtimes.get(id); }

    List<SessionRuntime> pendingConfirmations() {
        ArrayList<SessionRuntime> out = new ArrayList<>();
        for (SessionRuntime r : runtimes.values())
            if (!r.closed && r.confirmations.hasPending()) out.add(r);
        return out;
    }

    List<SessionRuntime> pendingAsks() {
        ArrayList<SessionRuntime> out = new ArrayList<>();
        for (SessionRuntime r : runtimes.values())
            if (!r.closed && r.asks.hasPending()) out.add(r);
        return out;
    }

    // ---- focus, looking and lifecycle ----

    void focus(SessionRuntime runtime) {
        String next = runtime == null || runtime.closed ? null : runtime.id;
        if (focusedId != null && !focusedId.equals(next)) {
            SessionRuntime old = runtimes.get(focusedId);
            if (old != null && !old.closed && !old.isActive()) removeRuntimes(Collections.singletonList(old), false, true, null);
        }
        focusedId = next;
        notifySessions();
    }

    void setLooking(SessionRuntime runtime) {
        String next = runtime == null || runtime.closed ? null : runtime.id;
        if (Objects.equals(lookingId, next)) return;
        lookingId = next;
        if (runtime != null && !runtime.closed && runtime.sessionPath != null)
            notifier.cancelFinished(runtime.profileId, runtime.sessionPath);
        syncConfirmNotifications();
        syncAskNotifications();
        ensureTicker();
        notifySessions();
    }

    boolean appVisible() { return appVisible; }

    // AccessWait with the deadline ticked: it fails a call nobody answered.
    void needAccess(Object owner, java.util.List<String> access, int timeoutSeconds, AccessWait.Done done) {
        phoneAccess.need(owner, access, timeoutSeconds, done);
        main.postDelayed(phoneAccess::tick, timeoutSeconds * 1000L + 50);
    }

    void setAppVisible(boolean visible) {
        if (appVisible == visible) return;
        appVisible = visible;
        syncConfirmNotifications();
        syncAskNotifications();
        ensureTicker();
        notifySessions();
    }

    boolean isLookingAt(SessionRuntime runtime) {
        return runtime != null && (runtime.id.equals(assistantId) || (appVisible && runtime.id.equals(lookingId)));
    }

    // ---- running prompts and the limit of three ----

    // Returns true when the prompt had to wait for a running session to finish.
    boolean submitPrompt(SessionRuntime runtime, String text) {
        return submitPrompt(runtime, text, false);
    }

    boolean submitPrompt(SessionRuntime runtime, String text, boolean spoken) {
        return submitPrompt(runtime, text, spoken, false, null);
    }

    // An unrouted wake command that began unlocked; its guard stays with it while it waits.
    boolean submitWakePrompt(SessionRuntime runtime, String text, boolean spoken, WakeGuard.Session guard) {
        return submitPrompt(runtime, text, spoken, false, guard);
    }

    // A spoken command the router handed to the LLM keeps its hidden fallback note with it,
    // including when it has to wait for a free run slot.
    boolean submitRoutedFallback(SessionRuntime runtime, String text, boolean spoken, WakeGuard.Session guard) {
        return submitPrompt(runtime, text, spoken, true, guard);
    }

    private boolean submitPrompt(SessionRuntime runtime, String text, boolean spoken, boolean routeFallback,
            WakeGuard.Session guard) {
        if (runtime == null || runtime.closed) return false;
        if (runtime.running || runtime.queued) return false;
        RunQueue.Result result = queue.request(runtime.id);
        if (result == RunQueue.Result.STARTED) runtime.startPrompt(text, true, spoken, routeFallback);
        else runtime.queuePrompt(text, spoken, routeFallback, guard);
        return result == RunQueue.Result.QUEUED;
    }

    // Starts routing a spoken command when its profile has routing on; it may run while the
    // session is busy with the LLM. False means the caller should send it to the LLM as before.
    boolean routeSpokenIfEnabled(SessionRuntime runtime, String text, boolean spoken) {
        return routeSpokenIfEnabled(runtime, text, spoken, null);
    }

    boolean routeSpokenIfEnabled(SessionRuntime runtime, String text, boolean spoken, WakeGuard.Session guard) {
        if (runtime == null || runtime.closed || !runtime.ready || store == null) return false;
        Store.Profile profile = store.findProfile(runtime.profileId);
        if (profile == null) return false;
        boolean typed = !spoken && guard == null;
        if (typed && text.trim().startsWith("/")) return false;
        String skip = !profile.routeSimpleCommands ? "routing_disabled"
            : typed && (text.length() > 200 || text.trim().contains("\n")) ? "long_message" : null;
        if (skip != null) {
            // Only worth telling an owner who has set routing up. A locked command is refused elsewhere.
            if (!(guard != null && guard.restricted()) && store.homeAssistantServer() != null
                    && store.decisionModel != null && !store.decisionModel.trim().isEmpty())
                runtime.traceSkipped(text, spoken, skip);
            return false;
        }
        runtime.routeSpoken(text, spoken, guard);
        return true;
    }

    boolean phoneLockedNow() {
        if (app == null) return true;
        android.app.KeyguardManager km = (android.app.KeyguardManager) app.getSystemService(Context.KEYGUARD_SERVICE);
        if (km == null) return true;
        try { return km.isKeyguardLocked() || km.isDeviceLocked(); }
        catch (RuntimeException e) { return true; }
    }

    // ---- wake word commands ----

    // Entry point for the wake service. A returned Start with unrestricted() true means the caller
    // uses the existing launch flow (UNRESTRICTED). A restricted Start is handled here headless and
    // never reaches the LLM, asks a confirmation, answers another session's question or reads
    // earlier session content aloud. The context overload also loads the stored settings when the
    // wake service starts without an Activity.
    WakeGuard.Start wakeCommand(final Context context, final String profileId, final String utterance,
            final WakeGuard.Facts facts) {
        final WakeGuard.Start start = WakeGuard.begin(facts);
        if (!start.restricted()) return start;
        final Context ctx = context == null ? null : context.getApplicationContext();
        Runnable work = () -> handleRestrictedWake(ctx, profileId, utterance, start);
        boolean needsLoad = ctx != null && (store == null || !storeLoaded);
        if (needsLoad) {
            // Keystore and settings disk I/O happen off the main thread; the wake service has no Activity.
            new Thread(() -> {
                ensureStore(ctx);
                main.post(work);
            }, "wake-load").start();
        } else if (Looper.myLooper() == Looper.getMainLooper()) work.run();
        else main.post(work);
        return start;
    }

    private void handleRestrictedWake(Context context, String profileId, String utterance, WakeGuard.Start start) {
        WakeGuard.Session guard = start.session;
        if (store == null || !storeLoaded || app == null) {
            wakeFeedback(null, WakeGuard.feedback(null, WakeGuard.fallback(guard, "engine_not_ready")));
            return;
        }
        if (start.refused() || WakeGuard.speakerPolicy(guard) == WakeGuard.SpeakerPolicy.REFUSED) {
            wakeDecisionFeedback(profileId, guard, WakeGuard.speakerMismatch(guard));
            return;
        }
        Store.Profile profile = store == null ? null : store.findProfile(profileId);
        if (profile == null) {
            wakeDecisionFeedback(profileId, guard, WakeGuard.profileMissing(guard));
            return;
        }
        if (utterance == null || utterance.trim().isEmpty()) {
            wakeDecisionFeedback(profileId, guard, WakeGuard.unrouted(guard));
            return;
        }
        if (!profile.routeSimpleCommands) {
            wakeDecisionFeedback(profileId, guard, WakeGuard.fallback(guard, "routing_disabled"));
            return;
        }
        if (app == null) {
            wakeDecisionFeedback(profileId, guard, WakeGuard.fallback(guard, "engine_not_ready"));
            return;
        }
        if (!WakeGuard.canStartRestricted(hasActiveRestrictedWork())) {
            wakeDecisionFeedback(profileId, guard, WakeGuard.busy(guard));
            return;
        }
        SessionRuntime runtime = openRestricted(profileId);
        if (runtime == null) {
            wakeDecisionFeedback(profileId, guard, WakeGuard.fallback(guard, "engine_not_ready"));
            return;
        }
        runtime.routeSpokenRestricted(utterance, guard);
    }

    // Logs only the refusal code (never the utterance) and delivers WakeGuard's short feedback.
    void wakeDecisionFeedback(String profileId, WakeGuard.Session guard, WakeGuard.Decision decision) {
        if (decision == null) return;
        String diagnostic = WakeGuard.diagnostic(decision);
        if (!diagnostic.isEmpty()) android.util.Log.i("AgentLabWake", diagnostic);
        Store.Profile profile = store == null ? null : store.findProfile(profileId);
        wakeFeedback(profile, WakeGuard.feedback(profile, decision));
    }

    void wakeResultFeedback(String profileId, WakeGuard.Session guard, String answer) {
        Store.Profile profile = store == null ? null : store.findProfile(profileId);
        wakeFeedback(profile, WakeGuard.feedback(profile, answer, WakeGuard.hasTrainingWarning(guard)));
    }

    // Headless output only: AndroidSpeaker for speech/chime and a notification when silent or
    // warning. It never touches VoiceController or the microphone.
    private int wakeFeedbackSeq;

    void wakeFeedback(Store.Profile profile, WakeGuard.Feedback feedback) {
        if (feedback == null || app == null) return;
        if (notifier == null) notifier = new SessionNotifier(app);
        if (feedback.notify)
            notifier.showWakeNotice(profile == null ? null : profile.id, profile == null ? "" : profile.name,
                feedback.notificationTitle, feedback.notificationText, feedback.warning);
        boolean wantSpeak = feedback.speak && !feedback.speech.isEmpty();
        if (feedback.chime || wantSpeak) {
            if (wakeSpeaker == null) wakeSpeaker = new SpeechOutput(app);
            final int seq = ++wakeFeedbackSeq;
            final int[] remaining = {(feedback.chime ? 1 : 0) + (wantSpeak ? 1 : 0)};
            Runnable oneDone = () -> {
                if (seq != wakeFeedbackSeq) return;
                if (--remaining[0] <= 0) scheduleWakeSpeakerIdle(seq);
            };
            if (feedback.chime) wakeSpeaker.chime(ok -> oneDone.run());
            if (wantSpeak) {
                wakeSpeaker.setEngine(store == null ? "" : store.speechEngine);
                wakeSpeaker.setLanguageVoice(profile == null ? Voice.DEFAULT_LANGUAGE : profile.voiceLanguage,
                    profile == null ? "" : profile.voiceName);
                wakeSpeaker.speak(Voice.cutForSpeech(feedback.speech, Voice.ASK_SPEECH_MAX),
                    ok -> oneDone.run());
            }
            // A stuck TTS engine must not keep the speaker alive forever.
            main.postDelayed(() -> {
                if (seq != wakeFeedbackSeq || wakeSpeaker == null) return;
                wakeSpeaker.shutdown();
                wakeSpeaker = null;
            }, 30000);
        }
    }

    private void scheduleWakeSpeakerIdle(final int seq) {
        main.postDelayed(() -> {
            if (seq != wakeFeedbackSeq || wakeSpeaker == null) return;
            wakeSpeaker.shutdown();
            wakeSpeaker = null;
        }, 1200);
    }

    void routedFinished(SessionRuntime runtime, String spoken, boolean handled) {
        if (observer != null) observer.routedFinished(runtime, spoken, handled);
        syncServiceAndProgress();
        notifySessions();
    }

    void restrictedFinished(SessionRuntime runtime, String spoken, boolean handled) {
        if (observer != null) observer.routedFinishedRestricted(runtime, spoken, handled);
        syncServiceAndProgress();
        notifySessions();
    }

    // Once an unfocused runtime finished its routed work, close it without losing its journaled
    // session; focus changes normally do this when picking another session.
    void pruneIdle(SessionRuntime runtime) {
        if (runtime == null || runtime.closed || runtime.isActive()) return;
        if (runtime.id.equals(focusedId) && !runtime.configStale && !runtime.unattached) return;
        if (runtimes.get(runtime.id) == runtime) removeRuntimes(Collections.singletonList(runtime), false, true, null);
    }

    void stop(SessionRuntime runtime) {
        if (runtime == null || runtime.closed) return;
        runtime.requestStop();
    }

    // Voice mic tap: stop only the LLM reply (or its queued prompt), never routed work.
    void interruptReply(SessionRuntime runtime) {
        if (runtime == null || runtime.closed) return;
        runtime.requestReplyStop();
    }

    void stopRuntimeById(String id) {
        SessionRuntime runtime = runtimes.get(id);
        if (runtime != null) stop(runtime);
    }

    void cancelQueued(SessionRuntime runtime) {
        if (runtime == null) return;
        queue.cancelWaiting(runtime.id);
        runtime.queued = false;
        runtime.clearQueued();
        runtime.status = "Engine ready";
        notifyRuntime(runtime);
    }

    void queuedFailed(SessionRuntime runtime) {
        if (runtime == null) return;
        queue.cancelWaiting(runtime.id);
        if (observer != null) observer.runtimeChanged(runtime);
        syncServiceAndProgress();
        syncConfirmNotifications();
        syncAskNotifications();
        ensureTicker();
        notifySessions();
    }

    void sessionPathChanged(SessionRuntime runtime) {
        if (runtime == null || runtime.unattached) return;
        notifyRuntime(runtime);
        notifySessions();
    }

    void runFinished(SessionRuntime runtime, boolean failed) {
        if (runtime == null || runtime.closed) return;
        if (observer != null) observer.runSettled(runtime);
        else if (app != null) {
            Store.Profile profile = store == null ? null : store.findProfile(runtime.profileId);
            String folder = profile != null && profile.documentsFolder != null && !profile.documentsFolder.isEmpty()
                ? profile.documentsFolder : WorkspaceFiles.profileFolderName(runtime.profileName);
            Outbox.copyAsync(app, runtime.profileId, folder, null);
        }
        runtime.confirmations.clearUnrouted();
        if (runtime.asks.hasPending()) runtime.asks.clear();
        boolean looked = isLookingAt(runtime);
        boolean finishNotice = SessionNotices.notifyFinished(appVisible, looked);
        String next = queue.isRunning(runtime.id) ? queue.finish(runtime.id) : null;
        boolean keep = (runtime.id.equals(focusedId) && !runtime.configStale) || runtime.hasRoutedWork();
        if (keep) {
            if (finishNotice) notifier.notifyFinished(runtime, failed);
            notifyRuntime(runtime);
            if (next != null) promoteNext(next);
            syncServiceAndProgress();
            syncConfirmNotifications();
            syncAskNotifications();
            ensureTicker();
            notifySessions();
        } else {
            runtimes.remove(runtime.id);
            cancelConfirm(runtime.id);
            cancelAsk(runtime.id);
            String key = sessionKey(runtime.profileId, runtime.sessionPath);
            Engine engine = runtime.detachEngine();
            Runnable beforeStart = () -> materializeRouted(runtime);
            Runnable afterClose = () -> {
                if (finishNotice) notifier.notifyFinished(runtime, failed);
                if (next != null) promoteNext(next);
                syncServiceAndProgress();
                syncConfirmNotifications();
                syncAskNotifications();
                ensureTicker();
                notifySessions();
            };
            if (engine != null)
                closeEnginesAndThen(Collections.singletonList(engine),
                    key == null ? Collections.<String>emptyList() : Collections.singletonList(key), beforeStart, afterClose);
            else { beforeStart.run(); afterClose.run(); }
        }
    }

    private void promoteNext(String nextId) {
        while (nextId != null) {
            SessionRuntime next = runtimes.get(nextId);
            if (next == null || next.closed) { nextId = queue.finish(nextId); continue; }
            WakeGuard.Session guard = next.queuedGuard;
            if (guard != null && guard.restricted()) {
                nextId = queue.finish(next.id);
                next.dropRestrictedQueued();
                continue;
            }
            if (!next.ready) {
                next.failQueued("The engine is not ready to run the waiting prompt.");
                if (!next.id.equals(focusedId)) {
                    runtimes.remove(next.id);
                    cancelConfirm(next.id);
                    cancelAsk(next.id);
                    String key = sessionKey(next.profileId, next.sessionPath);
                    Engine engine = next.detachEngine();
                    if (engine != null)
                        closeEnginesAndThen(Collections.singletonList(engine),
                            key == null ? Collections.<String>emptyList() : Collections.singletonList(key),
                            () -> materializeRouted(next), () -> {});
                } else {
                    if (observer != null) observer.runtimeChanged(next);
                }
                nextId = queue.finish(next.id);
                continue;
            }
            String prompt = next.queuedPrompt;
            boolean spoken = next.queuedSpoken;
            boolean routeFallback = next.queuedRouteFallback;
            next.startPrompt(prompt, guard != null, spoken, routeFallback);
            break;
        }
    }

    // ---- closing runtimes for deletion or profile changes ----

    void closeSession(String profileId, String sessionPath, boolean wait, Runnable after) {
        SessionRuntime runtime = findRuntime(profileId, sessionPath);
        if (runtime == null) { if (after != null) main.post(after); return; }
        removeRuntimes(Collections.singletonList(runtime), false, wait, after);
    }

    void closeProfile(String profileId, boolean wait, Runnable after) {
        ArrayList<SessionRuntime> list = new ArrayList<>();
        for (SessionRuntime r : runtimes.values()) if (profileId.equals(r.profileId)) list.add(r);
        removeRuntimes(list, false, wait, after);
    }

    // Removed grants restart at once and stop a reply; other profile changes wait for the next message.
    void applyProfileChange(String profileId, boolean restartRunning, final Runnable after) {
        if (restartRunning) { closeProfile(profileId, true, after); return; }
        ArrayList<SessionRuntime> idle = new ArrayList<>();
        for (SessionRuntime r : runtimes.values()) {
            if (!profileId.equals(r.profileId)) continue;
            if (r.isActive()) r.configStale = true;
            else idle.add(r);
        }
        if (!idle.isEmpty()) removeRuntimes(idle, false, true, after);
        else if (after != null) main.post(after);
    }

    // A saved login, sign-out or new key affects every profile on that provider: idle sessions
    // are closed and restarted on the next open, and a running/queued reply finishes on the old
    // engine but is not kept afterwards.
    void applyProviderChange(String providerId, final Runnable after) {
        if (providerId == null || providerId.isEmpty() || store == null) {
            if (after != null) main.post(after);
            return;
        }
        ArrayList<SessionRuntime> idle = new ArrayList<>();
        for (SessionRuntime r : runtimes.values()) {
            Store.Profile profile = store.findProfile(r.profileId);
            if (profile == null || !providerId.equals(profile.providerId)) continue;
            if (r.isActive()) r.configStale = true;
            else idle.add(r);
        }
        if (!idle.isEmpty()) removeRuntimes(idle, false, true, after);
        else if (after != null) main.post(after);
    }

    // A changed or deleted MCP server ends every session whose engine was started with it, running,
    // waiting or idle, so its old address and token are not used again.
    void restartUsing(String serverId, Runnable after) {
        ArrayList<SessionRuntime> list = new ArrayList<>();
        for (SessionRuntime r : runtimes.values()) if (r.usesServer(serverId)) list.add(r);
        removeRuntimes(list, false, true, after);
    }

    // Removing a skill ends the sessions whose engine loaded it, so no running reply uses a
    // version that is moving to quarantine.
    void restartUsingSkill(String skillId, Runnable after) {
        ArrayList<SessionRuntime> list = new ArrayList<>();
        for (SessionRuntime r : runtimes.values()) if (r.usesSkill(skillId)) list.add(r);
        removeRuntimes(list, false, true, after);
    }

    // Removing an extension ends the sessions whose engine loaded it, so no running reply uses
    // a version that is moving to quarantine.
    void restartUsingExtension(String extensionId, Runnable after) {
        ArrayList<SessionRuntime> list = new ArrayList<>();
        for (SessionRuntime r : runtimes.values()) if (r.usesExtension(extensionId)) list.add(r);
        removeRuntimes(list, false, true, after);
    }

    private void removeRuntimes(List<SessionRuntime> list, boolean notifyFinish, boolean wait, final Runnable after) {
        ArrayList<Engine> engines = new ArrayList<>();
        ArrayList<String> keys = new ArrayList<>();
        ArrayList<String> promoted = new ArrayList<>();
        for (SessionRuntime r : list) if (queue.isWaiting(r.id)) queue.cancelWaiting(r.id);
        for (SessionRuntime r : list) {
            if (!runtimes.containsKey(r.id)) continue;
            boolean looked = isLookingAt(r);
            runtimes.remove(r.id);
            cancelConfirm(r.id);
            cancelAsk(r.id);
            if (r.id.equals(focusedId)) focusedId = null;
            if (queue.isRunning(r.id)) {
                String next = queue.finish(r.id);
                if (next != null) promoted.add(next);
            } else {
                queue.cancelWaiting(r.id);
            }
            if (notifyFinish && SessionNotices.notifyFinished(appVisible, looked)) notifier.notifyFinished(r, r.lastRunFailed);
            r.queued = false;
            r.running = false;
            String key = sessionKey(r.profileId, r.sessionPath);
            if (key != null) keys.add(key);
            Engine engine = r.detachEngine();
            if (engine != null) engines.add(engine);
        }
        final ArrayList<String> startList = promoted;
        Runnable beforeStart = () -> { for (SessionRuntime r : list) materializeRouted(r); };
        Runnable finish = () -> {
            for (String id : startList) promoteNext(id);
            syncServiceAndProgress();
            syncConfirmNotifications();
            syncAskNotifications();
            ensureTicker();
            if (observer != null) observer.sessionsChanged();
            if (after != null) after.run();
        };
        closeEnginesAndThen(engines, keys, beforeStart, finish);
    }

    private void closeEnginesAndThen(List<Engine> engines, List<String> keys, final Runnable beforeStart, final Runnable after) {
        ArrayList<Thread> earlier = new ArrayList<>();
        for (String key : keys) {
            if (key == null) continue;
            Thread thread = closingThreads.get(key);
            if (thread != null) earlier.add(thread);
        }
        if (engines.isEmpty() && earlier.isEmpty()) { beforeStart.run(); after.run(); return; }
        final ArrayList<Thread> waitFor = earlier;
        Thread closing = new Thread(() -> {
            for (Thread thread : waitFor) {
                if (thread == Thread.currentThread()) continue;
                try { thread.join(6000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            }
            for (Engine engine : engines) engine.closeAndWait();
            main.post(() -> {
                beforeStart.run();
                for (String key : keys) {
                    if (key == null) continue;
                    closingKeys.remove(key);
                    closingThreads.remove(key);
                    ArrayList<SessionRuntime> waiting = deferredStarts.remove(key);
                    if (waiting != null) for (SessionRuntime runtime : waiting) if (!runtime.closed) runtime.start();
                }
                after.run();
            });
        }, "close-sessions");
        for (String key : keys) {
            if (key == null) continue;
            closingKeys.add(key);
            closingThreads.put(key, closing);
        }
        closing.start();
    }

    private void cancelConfirm(String runtimeId) {
        ShownConfirm shown = shownConfirm.remove(runtimeId);
        if (shown != null && notifier != null) notifier.cancelConfirmation(shown.id);
    }

    private void cancelAsk(String runtimeId) {
        ShownAsk shown = shownAsk.remove(runtimeId);
        if (shown != null && notifier != null) notifier.cancelAsk(shown.id);
    }

    // ---- reporting ----

    void notifyRuntime(SessionRuntime runtime) {
        if (runtime == null) return;
        syncServiceAndProgress();
        syncConfirmNotifications();
        syncAskNotifications();
        ensureTicker();
        if (observer != null && !runtime.closed) observer.runtimeChanged(runtime);
    }

    void notifyDelta(SessionRuntime runtime) {
        if (observer != null && runtime != null && !runtime.closed) observer.runtimeDelta(runtime);
    }

    void confirmationChanged(SessionRuntime runtime) {
        syncServiceAndProgress();
        syncConfirmNotifications();
        ensureTicker();
        if (observer != null) {
            if (runtime != null && !runtime.closed) observer.runtimeChanged(runtime);
            observer.sessionsChanged();
        }
    }

    void askChanged(SessionRuntime runtime) {
        syncServiceAndProgress();
        syncAskNotifications();
        ensureTicker();
        if (observer != null) {
            if (runtime != null && !runtime.closed) observer.runtimeChanged(runtime);
            observer.sessionsChanged();
        }
    }

    private void notifySessions() {
        if (observer != null) observer.sessionsChanged();
    }

    // ---- foreground service and notifications ----

    private ArrayList<SessionNotifier.ProgressItem> progressItems() {
        ArrayList<SessionNotifier.ProgressItem> items = new ArrayList<>();
        for (SessionRuntime r : runtimes.values()) {
            if (r.closed || !r.isActive()) continue;
            items.add(new SessionNotifier.ProgressItem(r.id, r.profileName, r.progressStatus()));
        }
        return items;
    }

    Notification currentProgressNotification(Context context) {
        if (app == null) app = context.getApplicationContext();
        if (notifier == null) notifier = new SessionNotifier(app);
        return notifier.progress(progressItems());
    }

    private void syncServiceAndProgress() {
        if (app == null || notifier == null) return;
        ArrayList<SessionNotifier.ProgressItem> items = progressItems();
        if (!items.isEmpty()) {
            Notification notification = notifier.progress(items);
            if (service != null) {
                service.showForeground(notification);
            } else if (!serviceStarting) {
                serviceStarting = true;
                Intent intent = new Intent(app, AgentService.class);
                if (!SessionServiceGuard.start(() -> app.startForegroundService(intent)))
                    serviceStarting = false;
            }
        } else {
            serviceStarting = false;
            if (service != null) {
                AgentService old = service;
                service = null;
                old.stopForegroundAndSelf();
            } else {
                notifier.cancelProgress();
            }
        }
    }

    private void syncConfirmNotifications() {
        if (notifier == null) return;
        HashMap<String,Confirmations.Request> desired = new HashMap<>();
        for (SessionRuntime r : runtimes.values()) {
            if (r.closed || !r.confirmations.hasPending()) continue;
            if (SessionNotices.showConfirmationOutside(appVisible, isLookingAt(r)))
                desired.put(r.id, r.confirmations.pending());
        }
        for (String id : new ArrayList<>(shownConfirm.keySet())) {
            ShownConfirm shown = shownConfirm.get(id);
            Confirmations.Request want = desired.get(id);
            if (shown == null || want == null || shown.request != want) {
                if (shown != null) notifier.cancelConfirmation(shown.id);
                shownConfirm.remove(id);
            }
        }
        for (Map.Entry<String,Confirmations.Request> entry : desired.entrySet()) {
            if (shownConfirm.containsKey(entry.getKey())) continue;
            SessionRuntime r = runtimes.get(entry.getKey());
            if (r == null || r.closed || !r.confirmations.hasPending()) continue;
            if (nextConfirmId >= 0x3fffffff) nextConfirmId = 0x30000000;
            int notificationId = nextConfirmId++;
            notifier.showConfirmation(r, notificationId);
            shownConfirm.put(r.id, new ShownConfirm(notificationId, entry.getValue()));
        }
    }

    private void syncAskNotifications() {
        if (notifier == null) return;
        HashMap<String,Ask.Request> desired = new HashMap<>();
        for (SessionRuntime r : runtimes.values()) {
            if (r.closed || !r.asks.hasPending()) continue;
            if (SessionNotices.showAskOutside(appVisible, isLookingAt(r)))
                desired.put(r.id, r.asks.pending());
        }
        for (String id : new ArrayList<>(shownAsk.keySet())) {
            ShownAsk shown = shownAsk.get(id);
            Ask.Request want = desired.get(id);
            if (shown == null || want == null || shown.request != want) {
                if (shown != null) notifier.cancelAsk(shown.id);
                shownAsk.remove(id);
            }
        }
        for (Map.Entry<String,Ask.Request> entry : desired.entrySet()) {
            if (shownAsk.containsKey(entry.getKey())) continue;
            SessionRuntime r = runtimes.get(entry.getKey());
            if (r == null || r.closed || !r.asks.hasPending()) continue;
            if (nextAskId >= 0x4fffffff) nextAskId = 0x40000000;
            int notificationId = nextAskId++;
            notifier.showAsk(r, notificationId);
            shownAsk.put(r.id, new ShownAsk(notificationId, entry.getValue()));
        }
    }

    private void ensureTicker() {
        boolean any = false;
        for (SessionRuntime r : runtimes.values())
            if (!r.closed && (r.confirmations.hasPending() || r.asks.hasPending())) { any = true; break; }
        if (any && !tickerRunning) {
            tickerRunning = true;
            main.postDelayed(ticker, 200);
        }
    }
}
