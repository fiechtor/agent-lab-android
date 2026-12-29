package nl.fiechtor.agent;

import android.app.*;
import android.content.*;
import android.graphics.drawable.Icon;
import android.os.Build;

// Channels and notifications for the wake word service and its background-launch fallback.
final class WakeNotifier {
    static final String CHANNEL_ONGOING = "agentlab_wake";
    static final String CHANNEL_DETECTED = "agentlab_wake_detected";
    static final int ONGOING_ID = 2100;
    static final int DETECTED_ID = 2101;
    static final int STOPPED_ID = 2102;

    private WakeNotifier() {}

    private static int smallIcon(Context app) {
        int icon = app.getResources().getIdentifier("ic_notify", "drawable", app.getPackageName());
        if (icon == 0) icon = app.getResources().getIdentifier("ic_launcher", "drawable", app.getPackageName());
        return icon != 0 ? icon : android.R.drawable.ic_dialog_info;
    }

    static void ensureChannels(Context context) {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        NotificationChannel ongoing = new NotificationChannel(CHANNEL_ONGOING, "Wake words", NotificationManager.IMPORTANCE_LOW);
        ongoing.setDescription("Shows that Agent Lab is listening for wake words, with Stop.");
        ongoing.setShowBadge(false);
        NotificationChannel detected = new NotificationChannel(CHANNEL_DETECTED, "Wake word launches", NotificationManager.IMPORTANCE_DEFAULT);
        detected.setDescription("Shown when Android blocks opening Agent Lab from the background.");
        nm.createNotificationChannel(ongoing);
        nm.createNotificationChannel(detected);
    }

    static Notification ongoing(Context context, String status) {
        ensureChannels(context);
        Intent open = new Intent(context, MainActivity.class)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent content = PendingIntent.getActivity(context, 4100, open,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Intent stop = new Intent(context, WakeService.class).setAction(WakeService.ACTION_STOP);
        PendingIntent stopPi = PendingIntent.getService(context, 4101, stop,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder = new Notification.Builder(context, CHANNEL_ONGOING);
        WakeClips clips = new WakeClips(context.getFilesDir());
        if (clips.enabled()) {
            if (clips.savesAllSpeech()) {
                builder.setContentText(status + " · saving speech");
                builder.setStyle(new Notification.BigTextStyle().bigText(status + " · saving speech"));
            }
            Intent missed = new Intent(context, WakeService.class).setAction(WakeService.ACTION_MISSED);
            builder.addAction(new Notification.Action.Builder(smallIcon(context), "Missed me",
                PendingIntent.getService(context, 4104, missed,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE)).build());
        }
        return builder
            .setSmallIcon(smallIcon(context))
            .setContentTitle("Agent Lab wake words")
            .setContentText(status)
            .setStyle(new Notification.BigTextStyle().bigText(status))
            .setOngoing(true)
            .setShowWhen(false)
            .setContentIntent(content)
            .addAction(new Notification.Action.Builder(smallIcon(context), "Stop", stopPi).build())
            .build();
    }

    static void detected(Context context, String phrase, Intent launch) {
        ensureChannels(context);
        NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        PendingIntent open = PendingIntent.getActivity(context, 4102, launch,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(context, CHANNEL_DETECTED)
            .setSmallIcon(smallIcon(context))
            .setContentTitle("Detected: " + (phrase == null ? "wake word" : phrase))
            .setContentText("Tap to open Agent Lab.")
            .setAutoCancel(true)
            .setContentIntent(open)
            .build();
        nm.notify(DETECTED_ID, n);
    }

    static void terminal(Context context, String title, String text) {
        ensureChannels(context);
        NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        Intent open = new Intent(context, MainActivity.class)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent content = PendingIntent.getActivity(context, 4103, open,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(context, CHANNEL_DETECTED)
            .setSmallIcon(smallIcon(context))
            .setContentTitle(title == null ? "Wake words stopped" : title)
            .setContentText(text == null ? "Tap to open Agent Lab." : text)
            .setStyle(new Notification.BigTextStyle().bigText(text == null ? "Tap to open Agent Lab." : text))
            .setAutoCancel(true)
            .setContentIntent(content)
            .build();
        nm.notify(STOPPED_ID, n);
    }

    static void clearStopped(Context context) {
        try {
            NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.cancel(STOPPED_ID);
        } catch (RuntimeException ignored) {}
    }
}
