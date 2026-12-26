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
    static final String ACTION_WATCHDOG = "nl.fiechtor.agent.action.TIMED_WATCHDOG";
    static final String ACTION_CHECK = "nl.fiechtor.agent.action.TIMED_CHECK";
    static final String EXTRA_ID = "nl.fiechtor.agent.TIMED_ID";
    private static final String DATA_PREFIX = "agentlab://timed/";
    // Inexact backstop after the run window; it only reconciles and notifies, never runs a command.
    static final long BACKSTOP_MARGIN_MS = 15000L;
    // Inexact due-time check: as early as Android allows when exact-alarm access is gone.
    static final long CHECK_MARGIN_MS = 1000L;

    private TimedAlarm() {}

    static boolean canScheduleExact(Context context) {
        if (context == null) return false;
        if (Build.VERSION.SDK_INT < 31) return true;
        AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        return am != null && am.canScheduleExactAlarms();
    }

    private static PendingIntent pendingIntent(Context context, String action, String id, boolean create) {
        Intent intent = new Intent(context, TimedCommandReceiver.class);
        intent.setAction(action);
        intent.setData(Uri.parse(DATA_PREFIX + Uri.encode(id == null ? "" : id)));
        intent.putExtra(EXTRA_ID, id);
        int flags = PendingIntent.FLAG_IMMUTABLE | (create ? PendingIntent.FLAG_UPDATE_CURRENT : PendingIntent.FLAG_NO_CREATE);
        return PendingIntent.getBroadcast(context, 0, intent, flags);
    }

    static boolean armAt(Context context, String id, long trigger) {
        if (context == null || id == null || id.isEmpty()) return false;
        if (!canScheduleExact(context)) return false;
        AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return false;
        try {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, Math.max(trigger, System.currentTimeMillis()),
                pendingIntent(context, ACTION_RUN, id, true));
            return true;
        } catch (SecurityException e) {
            return false;
        } catch (RuntimeException e) {
            return false;
        }
    }

    static boolean arm(Context context, TimedCommands.Entry entry) {
        if (context == null || entry == null) return false;
        return armAt(context, entry.id, entry.dueAt);
    }

    // Inexact backstop: works without SCHEDULE_EXACT_ALARM and survives an exact alarm that was
    // lost or a process that died mid-run. It wakes the receiver to reconcile and notify.
    static boolean armBackstop(Context context, TimedCommands.Entry entry) {
        if (context == null || entry == null || entry.id == null || entry.id.isEmpty()) return false;
        AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return false;
        long trigger = Math.max(entry.dueAt + TimedCommands.WINDOW_MS + BACKSTOP_MARGIN_MS,
            System.currentTimeMillis() + 1000L);
        try {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, trigger,
                pendingIntent(context, ACTION_WATCHDOG, entry.id, true));
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    // Inexact alarm around the due time: wakes the receiver to report missing exact-alarm
    // access rather than waiting for the late backstop. Never runs the command itself.
    static boolean armCheck(Context context, TimedCommands.Entry entry) {
        if (context == null || entry == null || entry.id == null || entry.id.isEmpty()) return false;
        AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return false;
        long trigger = Math.max(entry.dueAt + CHECK_MARGIN_MS, System.currentTimeMillis() + 1000L);
        try {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, trigger,
                pendingIntent(context, ACTION_CHECK, entry.id, true));
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    static void cancel(Context context, String id) {
        if (context == null || id == null || id.isEmpty()) return;
        AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        for (String action : new String[]{ACTION_RUN, ACTION_WATCHDOG, ACTION_CHECK}) {
            PendingIntent pi = pendingIntent(context, action, id, false);
            if (am != null && pi != null) am.cancel(pi);
            if (pi != null) pi.cancel();
        }
    }
}
