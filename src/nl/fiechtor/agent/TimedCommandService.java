package nl.fiechtor.agent;

import android.app.KeyguardManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;

// Runs one due timed command off the UI thread, with one foreground notification and a wake
// lock. Retries only failures where the action was never sent, and never past the two-minute window.
public class TimedCommandService extends Service {
    static final String ACTION_RUN = "nl.fiechtor.agent.action.TIMED_SERVICE_RUN";
    private static final int ONGOING_ID = 0x61000001;
    private static final int MCP_TIMEOUT_MS = 8000;
    private static final long WAKELOCK_MS = 5 * 60 * 1000L;

    private static final HashSet<String> running = new HashSet<>();
    private static final HashSet<String> pendingPrimaries = new HashSet<>();

    static Set<String> runningIds() {
        synchronized (running) { return new HashSet<>(running); }
    }

    // A duration primary is in flight: its undo must not run until it returns.
    static void primaryStarted(String undoId) {
        if (undoId == null || undoId.isEmpty()) return;
        synchronized (pendingPrimaries) { pendingPrimaries.add(undoId); }
    }

    static void primaryFinished(String undoId) {
        if (undoId == null || undoId.isEmpty()) return;
        synchronized (pendingPrimaries) { pendingPrimaries.remove(undoId); }
    }

    private static boolean primaryPending(String undoId) {
        synchronized (pendingPrimaries) { return pendingPrimaries.contains(undoId); }
    }

    static Set<String> pendingPrimaryIds() {
        synchronized (pendingPrimaries) { return new HashSet<>(pendingPrimaries); }
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private SessionNotifier notifier;
    private PowerManager.WakeLock wake;
    private int active, latestStartId;

    @Override public void onCreate() {
        super.onCreate();
        SessionManager.INSTANCE.ensureTimed(this);
        notifier = new SessionNotifier(this);
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        if (pm != null) {
            wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AgentLab:timed");
            wake.setReferenceCounted(false);
        }
    }

    private void wakeUp() {
        if (wake == null) return;
        try { wake.acquire(WAKELOCK_MS); } catch (RuntimeException ignored) {}
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        latestStartId = startId;
        final String id = intent == null ? null : intent.getStringExtra(TimedAlarm.EXTRA_ID);
        if (id == null || id.isEmpty()) {
            if (active == 0) stopSelf(startId);
            return START_NOT_STICKY;
        }
        try { startForeground(ONGOING_ID, notifier.timedOngoing()); }
        catch (RuntimeException ignored) {}
        synchronized (running) {
            if (running.contains(id)) return START_NOT_STICKY;
            running.add(id);
        }
        active++;
        wakeUp();
        new Thread(() -> {
            try { runEntry(id); }
            finally {
                synchronized (running) { running.remove(id); }
                main.post(this::jobDone);
            }
        }, "timed-run").start();
        return START_NOT_STICKY;
    }

    private void jobDone() {
        active--;
        if (active > 0) return;
        active = 0;
        try { stopForeground(true); } catch (RuntimeException ignored) {}
        if (wake != null && wake.isHeld()) wake.release();
        stopSelf(latestStartId);
    }

    @Override public void onDestroy() {
        if (wake != null && wake.isHeld()) wake.release();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    private static final class Attempt {
        final TimedCommands.Entry entry;
        final String blockReason, url;
        final LinkedHashMap<String,String> headers;
        final boolean abort;
        Attempt(TimedCommands.Entry entry, String blockReason, boolean abort, String url,
                LinkedHashMap<String,String> headers) {
            this.entry = entry; this.blockReason = blockReason; this.abort = abort;
            this.url = url; this.headers = headers;
        }
    }

    private Attempt attempt(final SessionManager mgr, final TimedCommands store, final String id) {
        TimedCommands.Entry entry = store.find(id);
        if (entry == null) return new Attempt(null, null, true, null, null);
        long now = System.currentTimeMillis();
        if (TimedCommands.expired(entry, now))
            return new Attempt(null, "the scheduled command was more than two minutes overdue.", false, null, null);
        Store s = mgr.store;
        if (s == null) return new Attempt(null, "the app's stored settings could not be read.", false, null, null);
        McpServers.Server server = s.findServer(entry.serverId);
        if (!Objects.equals(s.homeAssistantServerId, entry.serverId))
            return new Attempt(null, "the Home Assistant server is no longer selected.", false, null, null);
        if (server == null) return new Attempt(null, "the Home Assistant server no longer exists.", false, null, null);
        if (server.keyError) return new Attempt(null, "the Home Assistant server's token is unavailable.", false, null, null);
        if (server.urlRevision != entry.serverRevision)
            return new Attempt(null, "the Home Assistant server's address changed.", false, null, null);
        Store.Profile profile = s.findProfile(entry.profileId);
        if (profile == null) return new Attempt(null, "the profile no longer exists.", false, null, null);
        if (!Routing.usesServer(s, profile, server))
            return new Attempt(null, "the profile no longer picks that Home Assistant server.", false, null, null);
        String engine = McpServers.engineNames(server).get(entry.tool);
        if (engine == null)
            return new Attempt(null, "the Home Assistant server no longer offers " + entry.tool + ".", false, null, null);
        boolean restrictedNow = WakeGuard.timedRestricted(entry);
        String grantError = WakeGuard.timedGrantError(profile, engine, entry.args, restrictedNow, entry.askConfirmed);
        if (grantError != null) return new Attempt(null, grantError, false, null, null);
        try {
            if (!store.markInFlight(id)) return new Attempt(null, null, true, null, null);
        } catch (IOException e) {
            return new Attempt(null, "the scheduled command could not be recorded as running.", false, null, null);
        }
        return new Attempt(entry.copy(), null, false, server.url, new LinkedHashMap<>(server.headers));
    }

    private void runEntry(String id) {
        final Context context = getApplicationContext();
        final SessionManager mgr = SessionManager.INSTANCE;
        mgr.ensureTimed(context);
        final TimedCommands store = mgr.timed;
        if (store == null) return;
        TimedCommands.Entry first = store.find(id);
        if (first == null) return;
        final Boolean loaded = onMain(() -> mgr.ensureStore(context));
        if (loaded == null || !loaded) {
            finish(mgr, store, id, ChatModel.State.NOT_RUN.name(),
                "Not run: the app's stored settings could not be read.", System.currentTimeMillis());
            return;
        }
        mgr.armTimedBackstop(id);
        final long deadline = TimedCommands.deadline(first);
        String lastUnsent = null;
        while (true) {
            TimedCommands.Entry current = store.find(id);
            if (current == null) return; // cancelled
            if (primaryPending(id)) {
                // Its duration primary is still in flight; try again shortly, never early.
                TimedAlarm.armAt(context, id, System.currentTimeMillis() + 1000L);
                return;
            }
            long now = System.currentTimeMillis();
            if (now < current.dueAt) {
                // An older postponed alarm fired before a rescheduled due time; wait for it.
                TimedAlarm.armAt(context, id, current.dueAt);
                return;
            }
            if (TimedCommands.expired(current, now)) {
                finish(mgr, store, id, ChatModel.State.NOT_RUN.name(),
                    lastUnsent == null
                        ? "Not run: the scheduled command was more than two minutes overdue."
                        : "Not run: " + lastUnsent + " The two-minute window has passed.", now);
                return;
            }
            Attempt attempt = onMain(() -> attempt(mgr, store, id));
            if (attempt == null || attempt.abort) return;
            if (attempt.blockReason != null) {
                finish(mgr, store, id, ChatModel.State.NOT_RUN.name(),
                    "Not run: " + attempt.blockReason, System.currentTimeMillis());
                return;
            }
            long remaining = deadline - System.currentTimeMillis();
            if (remaining <= 0) {
                finish(mgr, store, id, ChatModel.State.NOT_RUN.name(),
                    lastUnsent == null
                        ? "Not run: the scheduled command was more than two minutes overdue."
                        : "Not run: " + lastUnsent + " The two-minute window has passed.",
                    System.currentTimeMillis());
                return;
            }
            int timeout = (int) Math.min(MCP_TIMEOUT_MS, Math.max(1L, remaining));
            McpClient.CallResult callResult = null;
            Exception failureCause = null;
            boolean retryable = false;
            try {
                callResult = McpClient.callTool(attempt.url, attempt.headers,
                    attempt.entry.tool, attempt.entry.args, timeout, remaining);
            } catch (McpClient.UnsentException e) {
                retryable = true;
                lastUnsent = Routing.timedFailureText(e, attempt.headers.values());
            } catch (Exception e) {
                failureCause = e;
            }
            if (callResult != null) {
                String text = McpServers.redact(callResult.text, attempt.headers.values());
                Routing.Result result = Routing.result(text, callResult.isError,
                    new Router.Call(attempt.entry.tool, attempt.entry.args, 0, null));
                finish(mgr, store, id, result.ok ? ChatModel.State.DONE.name() : ChatModel.State.FAILED.name(),
                    result.message, System.currentTimeMillis(), result.maybeHappened, result.partial);
                return;
            }
            if (!retryable) {
                boolean definite = failureCause instanceof McpClient.RejectedException;
                String message = Routing.timedFailureText(failureCause, attempt.headers.values());
                finish(mgr, store, id, definite ? ChatModel.State.FAILED.name() : ChatModel.State.UNKNOWN.name(),
                    message, System.currentTimeMillis(), !definite, false);
                return;
            }
            try { store.clearInFlight(id); }
            catch (IOException e) {
                String why = lastUnsent != null ? lastUnsent : McpClient.UnsentException.UNSENT_MESSAGE;
                finish(mgr, store, id, ChatModel.State.FAILED.name(),
                    "Not run: " + why + " The attempt could not be recorded.", System.currentTimeMillis());
                return;
            }
            now = System.currentTimeMillis();
            if (TimedCommands.expired(current, now) || now >= deadline) {
                String why = lastUnsent != null ? lastUnsent : McpClient.UnsentException.UNSENT_MESSAGE;
                finish(mgr, store, id, ChatModel.State.NOT_RUN.name(),
                    "Not run: " + why + " The two-minute window has passed.", now);
                return;
            }
            long sleep = Math.min(TimedCommands.RETRY_MS, deadline - now);
            try { Thread.sleep(Math.max(1, sleep)); }
            catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                finish(mgr, store, id, ChatModel.State.NOT_RUN.name(),
                    "Not run: the scheduled command was interrupted.", System.currentTimeMillis());
                return;
            }
        }
    }

    private void finish(SessionManager mgr, TimedCommands store, String id, String state,
            String message, long now) {
        finish(mgr, store, id, state, message, now, false, false);
    }

    private void finish(SessionManager mgr, TimedCommands store, String id, String state,
            String message, long now, boolean maybeHappened, boolean partial) {
        TimedCommands.Entry entry = store.find(id);
        if (entry == null) return;
        TimedCommands.Result result = TimedCommands.result(entry, state,
            McpServers.clean(message == null ? "" : message), now, maybeHappened, partial);
        boolean completed;
        try { completed = store.complete(id, result); }
        catch (IOException e) { completed = false; }
        if (!completed) return;
        TimedAlarm.cancel(getApplicationContext(), id);
        mgr.main.post(() -> {
            mgr.notifyTimedResult(result);
            mgr.deliverTimedResultsToOpen();
        });
    }

    private boolean deviceLocked() {
        KeyguardManager km = (KeyguardManager) getSystemService(KEYGUARD_SERVICE);
        if (km == null) return true;
        try { return km.isKeyguardLocked() || km.isDeviceLocked(); }
        catch (RuntimeException e) { return true; }
    }

    private <T> T onMain(java.util.concurrent.Callable<T> task) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            try { return task.call(); } catch (Exception e) { return null; }
        }
        final AtomicReference<T> result = new AtomicReference<>();
        final CountDownLatch latch = new CountDownLatch(1);
        main.post(() -> {
            try { result.set(task.call()); }
            catch (Exception ignored) {}
            finally { latch.countDown(); }
        });
        try { latch.await(); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        return result.get();
    }
}
