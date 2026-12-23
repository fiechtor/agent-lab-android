package nl.fiechtor.agent;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;

// Keeps the process alive while replies run and owns the ongoing notification.
public class AgentService extends Service {
    static final String ACTION_STOP = "nl.fiechtor.agent.STOP_SESSION";
    static final String EXTRA_RUNTIME = "runtime";
    private boolean foregroundShown;
    private PowerManager.WakeLock wakeLock;
    private final Handler wakeHandler = new Handler(Looper.getMainLooper());
    private boolean wakeScheduled;

    private final SessionWake wake = new SessionWake(new SessionWake.Handle() {
        public void acquire(long timeoutMs) {
            if (wakeLock == null) {
                PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AgentLab:sessions");
                wakeLock.setReferenceCounted(false);
            }
            wakeLock.acquire(timeoutMs);
        }
        public void release() {
            if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        }
    });

    private final Runnable renewWake = new Runnable() {
        public void run() {
            wakeScheduled = false;
            if (!wake.isHeld()) return;
            wake.update(true, SystemClock.elapsedRealtime());
            scheduleWakeRenewal();
        }
    };

    private void scheduleWakeRenewal() {
        if (wakeScheduled || !wake.isHeld()) return;
        wakeScheduled = true;
        wakeHandler.postDelayed(renewWake, SessionWake.RENEW_MS);
    }

    private void releaseWake() {
        wakeHandler.removeCallbacks(renewWake);
        wakeScheduled = false;
        wake.release();
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
    }

    @Override public void onCreate() {
        super.onCreate();
        SessionManager.INSTANCE.attachService(this);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        // A started foreground service must call startForeground before it may stop, even if the
        // session finished before this command arrived or the command is only a Stop action.
        Notification notification = SessionManager.INSTANCE.currentProgressNotification(this);
        if (notification != null) showForeground(notification);
        if (intent != null && ACTION_STOP.equals(intent.getAction()))
            SessionManager.INSTANCE.stopRuntimeById(intent.getStringExtra(EXTRA_RUNTIME));
        SessionManager.INSTANCE.onServiceStart(this);
        return START_NOT_STICKY;
    }

    void showForeground(Notification notification) {
        if (notification == null) return;
        if (Build.VERSION.SDK_INT >= 34) startForeground(SessionNotifier.FG_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        else startForeground(SessionNotifier.FG_ID, notification);
        foregroundShown = true;
        wake.update(true, SystemClock.elapsedRealtime());
        scheduleWakeRenewal();
    }

    void stopForegroundAndSelf() {
        releaseWake();
        if (foregroundShown) {
            foregroundShown = false;
            if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE);
            else stopForeground(true);
        }
        stopSelf();
    }

    @Override public void onDestroy() {
        releaseWake();
        SessionManager.INSTANCE.detachService(this);
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
