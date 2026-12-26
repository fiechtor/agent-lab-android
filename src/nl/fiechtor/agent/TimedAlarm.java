package nl.fiechtor.agent;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;

// Android exact-alarm plumbing for timed routed commands.
final class TimedAlarm {
    static final String ACTION_RUN = "nl.fiechtor.agent.action.TIMED_RUN";
    static final String EXTRA_ID = "nl.fiechtor.agent.TIMED_ID";
    private static final String DATA_PREFIX = "agentlab://timed/";

    private TimedAlarm() {}

    static boolean canScheduleExact(Context context) {
        if (context == null) return false;
        if (Build.VERSION.SDK_INT < 31) return true;
        AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        return am != null && am.canScheduleExactAlarms();
    }

    private static PendingIntent pendingIntent(Context context, String id, boolean create) {
        Intent intent = new Intent(context, TimedCommandReceiver.class);
        intent.setAction(ACTION_RUN);
        intent.setData(Uri.parse(DATA_PREFIX + Uri.encode(id == null ? "" : id)));
        intent.putExtra(EXTRA_ID, id);
        int flags = PendingIntent.FLAG_IMMUTABLE | (create ? PendingIntent.FLAG_UPDATE_CURRENT : PendingIntent.FLAG_NO_CREATE);
        return PendingIntent.getBroadcast(context, 0, intent, flags);
    }

    static boolean arm(Context context, TimedCommands.Entry entry) {
        if (context == null || entry == null || entry.id == null || entry.id.isEmpty()) return false;
        if (!canScheduleExact(context)) return false;
        AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return false;
        long trigger = Math.max(entry.dueAt, System.currentTimeMillis());
        try {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, trigger, pendingIntent(context, entry.id, true));
            return true;
        } catch (SecurityException e) {
            return false;
        } catch (RuntimeException e) {
            return false;
        }
    }

    static void cancel(Context context, String id) {
        if (context == null || id == null || id.isEmpty()) return;
        AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        PendingIntent pi = pendingIntent(context, id, false);
        if (am != null && pi != null) am.cancel(pi);
        if (pi != null) pi.cancel();
    }
}
