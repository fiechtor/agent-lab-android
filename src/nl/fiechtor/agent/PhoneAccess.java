package nl.fiechtor.agent;

import android.Manifest;
import android.app.Activity;
import android.app.NotificationManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.SystemClock;
import android.provider.Settings;

// The Android side of AccessWait: what is granted, and which dialog or settings screen asks for it.
// Access names other than PhoneTools' special tokens are runtime permission names.
final class PhoneAccess implements AccessWait.Host {
    static final int REQUEST = 45;

    private final SessionManager sessions;
    // The activity that can show a request; null without one.
    Activity screen;

    PhoneAccess(SessionManager sessions) { this.sessions = sessions; }

    @Override public boolean granted(String access) {
        Context app = sessions.app;
        if (PhoneTools.ALL_FILES.equals(access)) return Outbox.hasAllFilesAccess(app);
        if (PhoneTools.LOCATION.equals(access)) {
            return app.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                || app.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
        }
        if (PhoneTools.WRITE_SETTINGS.equals(access)) return Settings.System.canWrite(app);
        if (PhoneTools.DND_ACCESS.equals(access)) {
            NotificationManager nm = (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
            return nm != null && nm.isNotificationPolicyAccessGranted();
        }
        if (PhoneTools.NOTIFICATION_LISTENER.equals(access)) {
            PhoneListenerService.register(app);
            NotificationManager nm = (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
            return nm != null && nm.isNotificationListenerAccessGranted(new ComponentName(app, PhoneListenerService.class));
        }
        return app.checkSelfPermission(access) == PackageManager.PERMISSION_GRANTED;
    }

    @Override public boolean visible() { return sessions.appVisible(); }

    @Override public boolean request(String access) {
        Activity activity = screen;
        if (activity == null) return false;
        if (PhoneTools.ALL_FILES.equals(access)) {
            if (Build.VERSION.SDK_INT >= 30) {
                if (open(activity, new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:" + activity.getPackageName())))) return true;
                return open(activity, new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
            }
            access = Manifest.permission.WRITE_EXTERNAL_STORAGE;
        }
        if (PhoneTools.LOCATION.equals(access)) {
            activity.requestPermissions(new String[]{
                Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION}, REQUEST);
            return true;
        }
        if (PhoneTools.WRITE_SETTINGS.equals(access))
            return open(activity, new Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS,
                Uri.parse("package:" + activity.getPackageName())));
        if (PhoneTools.DND_ACCESS.equals(access))
            return open(activity, new Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS));
        if (PhoneTools.NOTIFICATION_LISTENER.equals(access))
            return open(activity, new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
        activity.requestPermissions(new String[]{access}, REQUEST);
        return true;
    }

    private static boolean open(Activity activity, Intent intent) {
        try {
            activity.startActivityForResult(intent, REQUEST);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    @Override public String label(String access) {
        if (PhoneTools.ALL_FILES.equals(access)) return "All files access";
        if (PhoneTools.LOCATION.equals(access)) return "Location";
        if (PhoneTools.WRITE_SETTINGS.equals(access)) return "Modify system settings";
        if (PhoneTools.DND_ACCESS.equals(access)) return "Do Not Disturb access";
        if (PhoneTools.NOTIFICATION_LISTENER.equals(access)) return "Notification access";
        return access.substring(access.lastIndexOf('.') + 1).replace('_', ' ').toLowerCase(java.util.Locale.ROOT);
    }

    @Override public String hint(String access) {
        if (PhoneTools.NOTIFICATION_LISTENER.equals(access) || PhoneTools.READ_SMS.equals(access) || PhoneTools.SEND_SMS.equals(access))
            return "If Android greys out the switch or allow button, open App info for Agent Lab, open the three-dot menu and choose Allow restricted settings.";
        return "";
    }

    @Override public long nowMs() { return SystemClock.elapsedRealtime(); }
}
