package nl.fiechtor.agent;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

// Keeps the process alive while replies run and owns the ongoing notification.
public class AgentService extends Service {
    static final String ACTION_STOP = "nl.fiechtor.agent.STOP_SESSION";
    static final String EXTRA_RUNTIME = "runtime";
    private boolean foregroundShown;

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
    }

    void stopForegroundAndSelf() {
        if (foregroundShown) {
            foregroundShown = false;
            if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE);
            else stopForeground(true);
        }
        stopSelf();
    }

    @Override public void onDestroy() {
        SessionManager.INSTANCE.detachService(this);
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
