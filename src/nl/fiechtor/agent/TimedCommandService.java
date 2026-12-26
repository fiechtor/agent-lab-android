package nl.fiechtor.agent;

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

    static Set<String> runningIds() {
        synchronized (running) { return new HashSet<>(running); }
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private SessionNotifier notifier;
    private PowerManager.WakeLock wake;
    private int active;

    @Override public void onCreate() {
        super.onCreate();
        SessionManager.INSTANCE.ensureTimed(this);
        notifier = new SessionNotifier(this);
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        if (pm != null) {
            wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AgentLab:timed");
            wake.setReferenceCounted(false);
            wake.acquire(WAKELOCK_MS);
        }
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        final String id = intent == null ? null : intent.getStringExtra(TimedAlarm.EXTRA_ID);
        if (id == null || id.isEmpty()) {
            if (active == 0) stopSelf(startId);
            return START_NOT_STICKY;
        }
        synchronized (running) {
            if (running.contains(id)) return START_NOT_STICKY;
            running.add(id);
        }
        active++;
        try { startForeground(ONGOING_ID, notifier.timedOngoing()); }
        catch (RuntimeException ignored) {}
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
        stopSelf();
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
        String grantError = TimedCommands.checkGrant(profile, engine, entry.askConfirmed);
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
        final long deadline = TimedCommands.deadline(first);
        while (true) {
            TimedCommands.Entry current = store.find(id);
            if (current == null) return; // cancelled
            long now = System.currentTimeMillis();
            if (TimedCommands.expired(current, now)) {
                finish(mgr, store, id, ChatModel.State.NOT_RUN.name(),
                    "Not run: the scheduled command was more than two minutes overdue.", now);
                return;
            }
            Attempt attempt = onMain(() -> attempt(mgr, store, id));
            if (attempt == null || attempt.abort) return;
            if (attempt.blockReason != null) {
                finish(mgr, store, id, ChatModel.State.NOT_RUN.name(),
                    "Not run: " + attempt.blockReason, System.currentTimeMillis());
                return;
            }
            McpClient.CallResult callResult = null;
            String failure = null;
            boolean retryable = false;
            try {
                callResult = McpClient.callTool(attempt.url, attempt.headers,
                    attempt.entry.tool, attempt.entry.args, MCP_TIMEOUT_MS);
            } catch (McpClient.UnsentException e) {
                retryable = true;
                failure = e.getMessage();
            } catch (Exception e) {
                failure = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            }
            if (callResult != null) {
                String text = McpServers.redact(callResult.text, attempt.headers.values());
                Routing.Result result = Routing.result(text, callResult.isError,
                    new Router.Call(attempt.entry.tool, attempt.entry.args, 0, null));
                finish(mgr, store, id, result.ok ? ChatModel.State.DONE.name() : ChatModel.State.FAILED.name(),
                    result.message, System.currentTimeMillis());
                return;
            }
            if (!retryable) {
                String why = failure == null ? "" : McpServers.clean(McpServers.redact(failure, attempt.headers.values()));
                String message = "Home Assistant did not answer" + (why.isEmpty() ? "." : ": " + why)
                    + " The command was not retried so it cannot run twice.";
                finish(mgr, store, id, ChatModel.State.FAILED.name(), message, System.currentTimeMillis());
                return;
            }
            try { store.clearInFlight(id); }
            catch (IOException e) {
                finish(mgr, store, id, ChatModel.State.FAILED.name(),
                    "Home Assistant could not be reached and the attempt could not be recorded.", System.currentTimeMillis());
                return;
            }
            now = System.currentTimeMillis();
            if (TimedCommands.expired(current, now) || now >= deadline) {
                finish(mgr, store, id, ChatModel.State.NOT_RUN.name(),
                    "Not run: Home Assistant could not be reached within two minutes.", now);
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
        TimedCommands.Entry entry = store.find(id);
        if (entry == null) return;
        TimedCommands.Result result = TimedCommands.result(entry, state,
            McpServers.clean(message == null ? "" : message), now);
        boolean completed;
        try { completed = store.complete(id, result); }
        catch (IOException e) { completed = false; }
        if (!completed) return;
        mgr.main.post(() -> {
            mgr.notifyTimedResult(result);
            mgr.deliverTimedResultsToOpen();
        });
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
