package nl.fiechtor.agent;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.os.Build;

// Keeps the process alive while a provider sign-in waits for the browser, shown as an ongoing
// notification. Started and stopped by LoginFlow; the sign-in state itself lives in-process.
public class LoginService extends Service {
    static final String ACTION_START = "nl.fiechtor.agent.LOGIN_START";
    static final String ACTION_STOP = "nl.fiechtor.agent.LOGIN_STOP";
    static final String EXTRA_PROVIDER = "provider";
    static final String CHANNEL = "agentlab_login";
    static final int NOTIFICATION_ID = 2000;

    static void start(Context context, String provider) {
        Intent intent = new Intent(context, LoginService.class);
        intent.setAction(ACTION_START);
        intent.putExtra(EXTRA_PROVIDER, provider == null ? "" : provider);
        context.startForegroundService(intent);
    }

    static void stop(Context context) {
        context.stopService(new Intent(context, LoginService.class));
    }

    private void channel() {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        NotificationChannel channel = new NotificationChannel(CHANNEL, "Provider sign-in", NotificationManager.IMPORTANCE_LOW);
        channel.setDescription("Shows a provider sign-in that is waiting for your browser.");
        channel.setShowBadge(false);
        nm.createNotificationChannel(channel);
    }

    private Notification notification(String provider) {
        int icon = getResources().getIdentifier("ic_notify", "drawable", getPackageName());
        if (icon == 0) icon = getResources().getIdentifier("ic_launcher", "drawable", getPackageName());
        if (icon == 0) icon = android.R.drawable.ic_dialog_info;
        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        open.putExtra(Launch.EXTRA_TOKEN, LaunchAuth.token(this));
        PendingIntent content = PendingIntent.getActivity(this, 0, open,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        String name = provider == null || provider.isEmpty() ? "provider" : provider;
        return new Notification.Builder(this, CHANNEL)
            .setSmallIcon(icon)
            .setContentTitle("Signing in")
            .setContentText("Signing in to " + name + " in your browser")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setContentIntent(content)
            .build();
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        channel();
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
            return START_NOT_STICKY;
        }
        String provider = intent == null ? "" : intent.getStringExtra(EXTRA_PROVIDER);
        Notification n = notification(provider);
        if (Build.VERSION.SDK_INT >= 34)
            startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        else startForeground(NOTIFICATION_ID, n);
        return START_NOT_STICKY;
    }

    @Override public android.os.IBinder onBind(Intent intent) { return null; }
}
