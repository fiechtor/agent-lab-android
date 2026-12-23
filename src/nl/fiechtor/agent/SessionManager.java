package nl.fiechtor.agent;

import android.app.Notification;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import java.io.File;
import java.io.IOException;
import java.util.*;

// Process-wide session manager: tracks each open session's runtime, the three-session limit,
// foreground service state and notifications. All state changes happen on the main thread.
final class SessionManager {
    static final SessionManager INSTANCE = new SessionManager();

    interface Observer {
        void runtimeChanged(SessionRuntime runtime);
        void runtimeDelta(SessionRuntime runtime);
        void sessionsChanged();
    }

    final Handler main = new Handler(Looper.getMainLooper());
    Context app;
    Store store;
    private SessionNotifier notifier;
    private AgentService service;
    private boolean serviceStarting;
    private Observer observer;
    private boolean appVisible;
    private String lookingId;
    private String focusedId;
    private final LinkedHashMap<String,SessionRuntime> runtimes = new LinkedHashMap<>();
    private final RunQueue queue = new RunQueue();
    private final HashSet<String> shownConfirm = new HashSet<>();
    private boolean tickerRunning;
    private final Runnable ticker = new Runnable() {
        public void run() {
            ArrayList<SessionRuntime> list = new ArrayList<>(runtimes.values());
            for (SessionRuntime r : list) if (!r.closed && r.confirmations.hasPending()) r.tickConfirm();
            boolean still = false;
            for (SessionRuntime r : new ArrayList<>(runtimes.values())) if (!r.closed && r.confirmations.hasPending()) still = true;
            if (still) main.postDelayed(this, 200);
            else tickerRunning = false;
        }
    };

    private SessionManager() {}

    void init(Context context, Store store) {
        if (app == null) {
            app = context.getApplicationContext();
            notifier = new SessionNotifier(app);
        }
        this.store = store;
    }

    void attachObserver(Observer observer) { this.observer = observer; }
    void detachObserver(Observer observer) { if (this.observer == observer) this.observer = null; }

    void attachService(AgentService service) {
        this.service = service;
        serviceStarting = false;
    }

    void detachService(AgentService service) {
        if (this.service == service) this.service = null;
    }

    void onServiceStart() {
        serviceStarting = false;
        syncServiceAndProgress();
    }

    // ---- opening and configuring sessions ----

    private File profileDir(String profileId) {
        return new File(new File(app.getFilesDir(), "profiles"), Engine.safeId(profileId));
    }

    private File sessionDir(String profileId) { return new File(profileDir(profileId), "sessions"); }
    private File indexFile(String profileId) { return new File(sessionDir(profileId), ".index"); }

    SessionIndex indexFor(String profileId) { return SessionIndex.load(indexFile(profileId)); }

    void recordTitle(SessionRuntime runtime, String prompt) {
        if (runtime == null || runtime.sessionPath == null || runtime.sessionPath.isEmpty()) return;
        SessionIndex index = indexFor(runtime.profileId);
        index.touch(new File(runtime.sessionPath).getName(), prompt, System.currentTimeMillis());
        try { index.save(indexFile(runtime.profileId)); } catch (IOException ignored) {}
    }

    String lastSessionPath(String profileId) {
        List<SessionIndex.Session> sessions = indexFor(profileId).scan(sessionDir(profileId));
        return sessions.isEmpty() ? null : sessions.get(0).file.getPath();
    }

    private Engine.Config buildConfig(Store.Profile profile, String resumePath, boolean newSession) {
        if (profile == null || store == null) return null;
        Store.Provider provider = store.providerFor(profile);
        if (provider == null || provider.keyError || profile.model == null || profile.model.isEmpty()) return null;
        return new Engine.Config(profile.id, profile.name, provider.preset, provider.base, profile.model, provider.key,
            profile.systemPrompt, profile.thinking, Grants.grantedTools(profile),
            sessionDir(profile.id).getPath(), newSession ? null : resumePath, false);
    }

    boolean canConfigure(String profileId) {
        if (store == null) return false;
        Store.Profile profile = store.findProfile(profileId);
        if (profile == null) return false;
        Store.Provider provider = store.providerFor(profile);
        return provider != null && !provider.keyError && profile.model != null && !profile.model.isEmpty();
    }

    SessionRuntime openNew(String profileId) {
        Store.Profile profile = store == null ? null : store.findProfile(profileId);
        if (profile == null) return null;
        Engine.Config config = buildConfig(profile, null, true);
        if (config == null) return null;
        SessionRuntime runtime = new SessionRuntime(this, config, profile.id, profile.name, null);
        runtimes.put(runtime.id, runtime);
        runtime.start();
        notifySessions();
        return runtime;
    }

    SessionRuntime openExisting(String profileId, String sessionPath) {
        if (sessionPath == null || sessionPath.isEmpty()) return openNew(profileId);
        SessionRuntime existing = findRuntime(profileId, sessionPath);
        if (existing != null && !existing.closed) return existing;
        if (!new File(sessionPath).isFile()) return openNew(profileId);
        Store.Profile profile = store == null ? null : store.findProfile(profileId);
        if (profile == null) return null;
        Engine.Config config = buildConfig(profile, sessionPath, false);
        if (config == null) return null;
        SessionRuntime runtime = new SessionRuntime(this, config, profile.id, profile.name, sessionPath);
        runtimes.put(runtime.id, runtime);
        runtime.start();
        notifySessions();
        return runtime;
    }

    SessionRuntime openForProfile(String profileId) {
        String last = lastSessionPath(profileId);
        if (last != null) return openExisting(profileId, last);
        return openNew(profileId);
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

    // ---- focus, looking and lifecycle ----

    void focus(SessionRuntime runtime) {
        String next = runtime == null || runtime.closed ? null : runtime.id;
        if (focusedId != null && !focusedId.equals(next)) {
            SessionRuntime old = runtimes.get(focusedId);
            if (old != null && !old.closed && !old.isActive()) removeRuntimes(Collections.singletonList(old), false, false, null);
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
        ensureTicker();
        notifySessions();
    }

    void setAppVisible(boolean visible) {
        if (appVisible == visible) return;
        appVisible = visible;
        syncConfirmNotifications();
        ensureTicker();
        notifySessions();
    }

    boolean isLookingAt(SessionRuntime runtime) {
        return appVisible && runtime != null && runtime.id.equals(lookingId);
    }

    // ---- running prompts and the limit of three ----

    // Returns true when the prompt had to wait for a running session to finish.
    boolean submitPrompt(SessionRuntime runtime, String text) {
        if (runtime == null || runtime.closed) return false;
        if (runtime.running || runtime.queued) return false;
        RunQueue.Result result = queue.request(runtime.id);
        if (result == RunQueue.Result.STARTED) runtime.startPrompt(text, true);
        else runtime.queuePrompt(text);
        return result == RunQueue.Result.QUEUED;
    }

    void stop(SessionRuntime runtime) {
        if (runtime == null || runtime.closed) return;
        if (runtime.queued) {
            queue.cancelWaiting(runtime.id);
            runtime.markQueuedStopped();
            notifyRuntime(runtime);
            return;
        }
        runtime.requestStop();
    }

    void stopRuntimeById(String id) {
        SessionRuntime runtime = runtimes.get(id);
        if (runtime != null) stop(runtime);
    }

    void cancelQueued(SessionRuntime runtime) {
        if (runtime == null) return;
        queue.cancelWaiting(runtime.id);
        runtime.queued = false;
        runtime.queuedPrompt = null;
        runtime.status = "Engine ready";
        notifyRuntime(runtime);
    }

    void queuedFailed(SessionRuntime runtime) {
        if (runtime == null) return;
        queue.cancelWaiting(runtime.id);
        if (observer != null) observer.runtimeChanged(runtime);
        syncServiceAndProgress();
        syncConfirmNotifications();
        ensureTicker();
        notifySessions();
    }

    void sessionPathChanged(SessionRuntime runtime) {
        if (runtime == null) return;
        notifyRuntime(runtime);
        notifySessions();
    }

    void runFinished(SessionRuntime runtime, boolean failed) {
        if (runtime == null || runtime.closed) return;
        if (runtime.confirmations.hasPending()) runtime.confirmations.clear();
        boolean looked = isLookingAt(runtime);
        String next = queue.isRunning(runtime.id) ? queue.finish(runtime.id) : null;
        if (SessionNotices.notifyFinished(appVisible, looked)) notifier.notifyFinished(runtime, failed);
        boolean keep = runtime.id.equals(focusedId) && !runtime.configStale;
        if (keep) {
            notifyRuntime(runtime);
        } else {
            runtimes.remove(runtime.id);
            notifier.cancelConfirmation(runtime.id);
            Engine engine = runtime.detachEngine();
            if (engine != null) engine.close();
        }
        if (next != null) promoteNext(next);
        syncServiceAndProgress();
        syncConfirmNotifications();
        ensureTicker();
        notifySessions();
    }

    private void promoteNext(String nextId) {
        while (nextId != null) {
            SessionRuntime next = runtimes.get(nextId);
            if (next == null || next.closed) { nextId = queue.finish(nextId); continue; }
            if (!next.ready) {
                next.failQueued("The engine is not ready to run the waiting prompt.");
                if (!next.id.equals(focusedId)) {
                    runtimes.remove(next.id);
                    Engine engine = next.detachEngine();
                    if (engine != null) engine.close();
                } else {
                    if (observer != null) observer.runtimeChanged(next);
                }
                nextId = queue.finish(next.id);
                continue;
            }
            String prompt = next.queuedPrompt;
            next.startPrompt(prompt, false);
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
        if (!idle.isEmpty()) removeRuntimes(idle, false, false, null);
        if (after != null) main.post(after);
    }

    private void removeRuntimes(List<SessionRuntime> list, boolean notifyFinish, boolean wait, final Runnable after) {
        ArrayList<Engine> engines = new ArrayList<>();
        ArrayList<String> promoted = new ArrayList<>();
        for (SessionRuntime r : list) if (queue.isWaiting(r.id)) queue.cancelWaiting(r.id);
        for (SessionRuntime r : list) {
            if (!runtimes.containsKey(r.id)) continue;
            boolean looked = isLookingAt(r);
            runtimes.remove(r.id);
            notifier.cancelConfirmation(r.id);
            shownConfirm.remove(r.id);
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
            Engine engine = r.detachEngine();
            if (engine != null) engines.add(engine);
        }
        final ArrayList<String> startList = promoted;
        Runnable finish = () -> {
            for (String id : startList) promoteNext(id);
            syncServiceAndProgress();
            syncConfirmNotifications();
            ensureTicker();
            if (observer != null) observer.sessionsChanged();
            if (after != null) after.run();
        };
        if (wait && !engines.isEmpty()) {
            new Thread(() -> {
                for (Engine engine : engines) engine.closeAndWait();
                main.post(finish);
            }, "close-sessions").start();
        } else {
            for (Engine engine : engines) engine.close();
            finish.run();
        }
    }

    // ---- reporting ----

    void notifyRuntime(SessionRuntime runtime) {
        if (runtime == null) return;
        syncServiceAndProgress();
        syncConfirmNotifications();
        ensureTicker();
        if (observer != null && !runtime.closed) observer.runtimeChanged(runtime);
    }

    void notifyDelta(SessionRuntime runtime) {
        if (observer != null && runtime != null && !runtime.closed) observer.runtimeDelta(runtime);
    }

    void confirmationChanged(SessionRuntime runtime) {
        syncConfirmNotifications();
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

    private void syncServiceAndProgress() {
        if (app == null || notifier == null) return;
        ArrayList<SessionNotifier.ProgressItem> items = new ArrayList<>();
        for (SessionRuntime r : runtimes.values()) {
            if (r.closed || !r.isActive()) continue;
            items.add(new SessionNotifier.ProgressItem(r.id, r.profileName, r.progressStatus()));
        }
        if (!items.isEmpty()) {
            Notification notification = notifier.progress(items);
            if (service != null) {
                service.showForeground(notification);
            } else if (!serviceStarting) {
                serviceStarting = true;
                Intent intent = new Intent(app, AgentService.class);
                app.startForegroundService(intent);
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
        HashSet<String> desired = new HashSet<>();
        for (SessionRuntime r : runtimes.values()) {
            if (r.closed || !r.confirmations.hasPending()) continue;
            if (SessionNotices.showConfirmationOutside(appVisible, isLookingAt(r))) desired.add(r.id);
        }
        for (String id : new ArrayList<>(shownConfirm)) {
            if (!desired.contains(id)) {
                notifier.cancelConfirmation(id);
                shownConfirm.remove(id);
            }
        }
        for (String id : desired) {
            if (shownConfirm.contains(id)) continue;
            SessionRuntime r = runtimes.get(id);
            if (r == null || r.closed || !r.confirmations.hasPending()) continue;
            notifier.showConfirmation(r);
            shownConfirm.add(id);
        }
    }

    private void ensureTicker() {
        boolean any = false;
        for (SessionRuntime r : runtimes.values()) if (!r.closed && r.confirmations.hasPending()) { any = true; break; }
        if (any && !tickerRunning) {
            tickerRunning = true;
            main.postDelayed(ticker, 200);
        }
    }
}
