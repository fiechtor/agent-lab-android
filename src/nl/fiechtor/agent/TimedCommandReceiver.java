package nl.fiechtor.agent;

import android.app.AlarmManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

// Alarm, boot, update and exact-alarm-permission broadcasts for timed routed commands.
public class TimedCommandReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        String action = intent == null ? null : intent.getAction();
        if (TimedAlarm.ACTION_RUN.equals(action)) {
            String id = intent.getStringExtra(TimedAlarm.EXTRA_ID);
            if (id == null || id.isEmpty()) return;
            Intent service = new Intent(context, TimedCommandService.class);
            service.setAction(TimedCommandService.ACTION_RUN);
            service.putExtra(TimedAlarm.EXTRA_ID, id);
            final Context app = context.getApplicationContext();
            try { context.startForegroundService(service); }
            catch (RuntimeException e) {
                final PendingResult pending = goAsync();
                new Thread(() -> {
                    try { SessionManager.INSTANCE.failTimedStart(app, id); }
                    finally { pending.finish(); }
                }, "timed-start-fail").start();
            }
            return;
        }
        if (Intent.ACTION_BOOT_COMPLETED.equals(action)
                || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)
                || AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED.equals(action)
                || TimedAlarm.ACTION_WATCHDOG.equals(action)
                || TimedAlarm.ACTION_CHECK.equals(action)) {
            final PendingResult pending = goAsync();
            final Context app = context.getApplicationContext();
            new Thread(() -> {
                try { SessionManager.INSTANCE.reconcileTimed(app); }
                finally { pending.finish(); }
            }, "timed-reconcile").start();
        }
    }
}
