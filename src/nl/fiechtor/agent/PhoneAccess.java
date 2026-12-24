package nl.fiechtor.agent;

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
// Access names other than ALL_FILES and NOTIFICATION_ACCESS are runtime permission names.
final class PhoneAccess implements AccessWait.Host {
    static final int REQUEST = 45;

    private final SessionManager sessions;
    // The activity that can show a request; null without one.
    Activity screen;

    PhoneAccess(SessionManager sessions) { this.sessions = sessions; }

    @Override public boolean granted(String access) {
        Context app = sessions.app;
        if (PhoneTools.ALL_FILES.equals(access)) return Outbox.hasAllFilesAccess(app);
        if (PhoneTools.NOTIFICATION_ACCESS.equals(access)) {
            NotificationManager nm = (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
            return nm != null && nm.isNotificationListenerAccessGranted(
                new ComponentName(app, DroidTools.PhoneNotificationService.class));
        }
        return app.checkSelfPermission(access) == PackageManager.PERMISSION_GRANTED;
    }

    @Override public boolean visible() { return sessions.appVisible(); }

    @Override public boolean request(String access) {
        Activity activity = screen;
        if (activity == null) return false;
        if (PhoneTools.ALL_FILES.equals(access)) {
            if (Build.VERSION.SDK_INT >= 30) {
                try {
                    activity.startActivityForResult(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:" + activity.getPackageName())), REQUEST);
                    return true;
                } catch (Exception ignored) {}
                try {
                    activity.startActivityForResult(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION), REQUEST);
                    return true;
                } catch (Exception e) { return false; }
            }
            access = android.Manifest.permission.WRITE_EXTERNAL_STORAGE;
        }
        if (PhoneTools.NOTIFICATION_ACCESS.equals(access)) {
            try {
                activity.startActivityForResult(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS), REQUEST);
                return true;
            } catch (Exception e) { return false; }
        }
        activity.requestPermissions(new String[]{access}, REQUEST);
        return true;
    }

    @Override public String label(String access) {
        if (PhoneTools.ALL_FILES.equals(access)) return "All files access";
        if (PhoneTools.NOTIFICATION_ACCESS.equals(access)) return "notification access";
        return access.substring(access.lastIndexOf('.') + 1).replace('_', ' ').toLowerCase(java.util.Locale.ROOT);
    }

    @Override public String hint(String access) {
        if (PhoneTools.NOTIFICATION_ACCESS.equals(access) || PhoneTools.READ_SMS.equals(access) || PhoneTools.SEND_SMS.equals(access))
            return "If Android greys out the switch or allow button, open App info for Agent Lab, open the three-dot menu and choose Allow restricted settings.";
        return "";
    }

    @Override public long nowMs() { return SystemClock.elapsedRealtime(); }
}
