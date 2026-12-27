package nl.fiechtor.agent;

import android.app.*;
import android.content.*;
import android.graphics.drawable.Icon;
import android.os.Build;
import java.util.*;

// Notification channels, ids and builders for running, finished and waiting-confirmation sessions.
final class SessionNotifier {
    static final int FG_ID = 1000;
    static final String CHANNEL_PROGRESS = "agentlab_running";
    static final String CHANNEL_FINISHED = "agentlab_finished";
    static final String CHANNEL_CONFIRM = "agentlab_confirmation";
    static final String CHANNEL_ASK = "agentlab_ask";
    static final String CHANNEL_APPROVALS = "agentlab_approvals";
    static final String CHANNEL_TIMED_RUN = "agentlab_timed_run";
    static final String CHANNEL_TIMED = "agentlab_timed";
    static final String CHANNEL_WAKE = "agentlab_wake";

    static final class ProgressItem {
        final String runtimeId, profile, status;
        ProgressItem(String runtimeId, String profile, String status) {
            this.runtimeId = runtimeId; this.profile = profile; this.status = status;
        }
    }

    private final Context app;
    private final NotificationManager nm;
    private final int smallIcon;
    private final String launchToken;

    SessionNotifier(Context context) {
        app = context.getApplicationContext();
        nm = (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
        int icon = app.getResources().getIdentifier("ic_notify", "drawable", app.getPackageName());
        if (icon == 0) icon = app.getResources().getIdentifier("ic_launcher", "drawable", app.getPackageName());
        smallIcon = icon != 0 ? icon : android.R.drawable.ic_dialog_info;
        launchToken = LaunchAuth.token(app);
        ensureChannels();
    }

    private void ensureChannels() {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationChannel progress = new NotificationChannel(CHANNEL_PROGRESS, "Running sessions", NotificationManager.IMPORTANCE_LOW);
        progress.setDescription("Shows replies that are still running, with Stop.");
        progress.setShowBadge(false);
        NotificationChannel finished = new NotificationChannel(CHANNEL_FINISHED, "Finished replies", NotificationManager.IMPORTANCE_DEFAULT);
        finished.setDescription("Tells you when a reply finished while you were not looking at that session.");
        NotificationChannel confirm = new NotificationChannel(CHANNEL_CONFIRM, "Waiting for confirmation", NotificationManager.IMPORTANCE_HIGH);
        confirm.setDescription("Tells you a session needs an answer. Tap to open it.");
        NotificationChannel ask = new NotificationChannel(CHANNEL_ASK, "Questions from the agent", NotificationManager.IMPORTANCE_HIGH);
        ask.setDescription("Tells you the agent asked a question. Tap to open its session.");
        NotificationChannel approvals = new NotificationChannel(CHANNEL_APPROVALS, "Approvals", NotificationManager.IMPORTANCE_HIGH);
        approvals.setDescription("Tells you the Builder submitted a skill or proposed profile changes for review. Tap to review them.");
        NotificationChannel timedRun = new NotificationChannel(CHANNEL_TIMED_RUN, "Running timed commands", NotificationManager.IMPORTANCE_LOW);
        timedRun.setDescription("Shows a scheduled home command while it runs.");
        timedRun.setShowBadge(false);
        NotificationChannel timed = new NotificationChannel(CHANNEL_TIMED, "Timed command results", NotificationManager.IMPORTANCE_DEFAULT);
        timed.setDescription("Tells you a scheduled home command ran, failed or was missed.");
        NotificationChannel wake = new NotificationChannel(CHANNEL_WAKE, "Wake commands", NotificationManager.IMPORTANCE_DEFAULT);
        wake.setDescription("Tells you what a wake command did while the phone was locked.");
        nm.createNotificationChannel(progress);
        nm.createNotificationChannel(finished);
        nm.createNotificationChannel(confirm);
        nm.createNotificationChannel(ask);
        nm.createNotificationChannel(approvals);
        nm.createNotificationChannel(timedRun);
        nm.createNotificationChannel(timed);
        nm.createNotificationChannel(wake);
    }

    private static int id(String prefix, String key) {
        int base = "c".equals(prefix) ? 0x10000000 : 0x20000000;
        return base + ((prefix.hashCode() * 31 + (key == null ? 0 : key.hashCode())) & 0x0fffffff);
    }

    static int finishedId(String profileId, String sessionPath) { return id("f", profileId + "|" + sessionPath); }
    static int approvalId(String kind, String id) { return id(kind, id); }

    private static int flags() { return PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE; }

    private PendingIntent openApp(String profileId, String sessionPath, int requestCode) {
        Intent intent = new Intent(app, MainActivity.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        if (profileId != null) intent.putExtra(MainActivity.EXTRA_PROFILE_ID, profileId);
        if (sessionPath != null) intent.putExtra(MainActivity.EXTRA_SESSION_PATH, sessionPath);
        intent.putExtra(Launch.EXTRA_TOKEN, launchToken);
        return PendingIntent.getActivity(app, requestCode, intent, flags());
    }

    private PendingIntent stopIntent(String runtimeId) {
        Intent intent = new Intent(app, AgentService.class);
        intent.setAction(AgentService.ACTION_STOP);
        intent.putExtra(AgentService.EXTRA_RUNTIME, runtimeId);
        return PendingIntent.getService(app, runtimeId.hashCode(), intent, flags());
    }

    Notification progress(List<ProgressItem> items) {
        ArrayList<SessionNotices.Line> lines = new ArrayList<>();
        for (ProgressItem item : items) lines.add(new SessionNotices.Line(item.profile, item.status));
        String title = SessionNotices.progressTitle(lines);
        String text = SessionNotices.progressText(lines);
        Notification.Builder b = new Notification.Builder(app, CHANNEL_PROGRESS)
            .setSmallIcon(smallIcon)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(new Notification.BigTextStyle().bigText(text))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setContentIntent(openApp(null, null, 4000));
        int actions = Math.min(3, items.size());
        for (int i = 0; i < actions; i++) {
            ProgressItem item = items.get(i);
            String label = SessionNotices.stopLabel(i, items.size());
            b.addAction(new Notification.Action.Builder(Icon.createWithResource(app, smallIcon), label, stopIntent(item.runtimeId)).build());
        }
        return b.build();
    }

    void showConfirmation(SessionRuntime runtime, int notificationId) {
        String profileArg = runtime.profileId;
        String path = runtime.sessionPath;
        Intent open = new Intent(app, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        open.putExtra(MainActivity.EXTRA_PROFILE_ID, profileArg);
        if (path != null) open.putExtra(MainActivity.EXTRA_SESSION_PATH, path);
        open.putExtra(Launch.EXTRA_TOKEN, launchToken);
        PendingIntent content = PendingIntent.getActivity(app, runtime.id.hashCode(), open, flags());
        String title = SessionNotices.confirmTitle(runtime.profileName);
        Notification.Builder b = new Notification.Builder(app, CHANNEL_CONFIRM)
            .setSmallIcon(smallIcon)
            .setContentTitle(title)
            .setContentText(SessionNotices.confirmText())
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setAutoCancel(true)
            .setOnlyAlertOnce(false)
            .setContentIntent(content);
        Notification publicVersion = new Notification.Builder(app, CHANNEL_CONFIRM)
            .setSmallIcon(smallIcon)
            .setContentTitle(SessionNotices.confirmPublicTitle())
            .setContentText("Tap to open Agent Lab")
            .build();
        b.setPublicVersion(publicVersion);
        long remaining = runtime.confirmations.remainingMs();
        if (remaining > 0) b.setTimeoutAfter(remaining);
        nm.notify(notificationId, b.build());
    }


    void showAsk(SessionRuntime runtime, int notificationId) {
        String profileArg = runtime.profileId;
        String path = runtime.sessionPath;
        Intent open = new Intent(app, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        open.putExtra(MainActivity.EXTRA_PROFILE_ID, profileArg);
        if (path != null) open.putExtra(MainActivity.EXTRA_SESSION_PATH, path);
        open.putExtra(Launch.EXTRA_TOKEN, launchToken);
        PendingIntent content = PendingIntent.getActivity(app, runtime.id.hashCode() + 1, open, flags());
        Notification.Builder b = new Notification.Builder(app, CHANNEL_ASK)
            .setSmallIcon(smallIcon)
            .setContentTitle(SessionNotices.askTitle(runtime.profileName))
            .setContentText(SessionNotices.askText())
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setAutoCancel(true)
            .setOnlyAlertOnce(false)
            .setContentIntent(content);
        Notification publicVersion = new Notification.Builder(app, CHANNEL_ASK)
            .setSmallIcon(smallIcon)
            .setContentTitle(SessionNotices.askPublicTitle())
            .setContentText("Tap to open Agent Lab")
            .build();
        b.setPublicVersion(publicVersion);
        long remaining = runtime.asks.remainingMs();
        if (remaining > 0) b.setTimeoutAfter(remaining);
        nm.notify(notificationId, b.build());
    }

    void cancelAsk(int notificationId) {
        nm.cancel(notificationId);
    }
    void cancelConfirmation(int notificationId) {
        nm.cancel(notificationId);
    }

    void cancelProgress() {
        nm.cancel(FG_ID);
    }

    Notification timedOngoing() {
        return new Notification.Builder(app, CHANNEL_TIMED_RUN)
            .setSmallIcon(smallIcon)
            .setContentTitle("Scheduled command")
            .setContentText("Running a scheduled command…")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setContentIntent(openApp(null, null, 5000))
            .build();
    }

    void showTimedResult(String profileName, String utterance, String message, String profileId,
            String sessionPath, String resultId) {
        int notificationId = 0x62000000 + ((resultId == null ? 0 : resultId.hashCode()) & 0x0fffffff);
        String full = McpServers.clean(SessionNotices.timedText(
            McpServers.clean(profileName == null ? "" : profileName),
            McpServers.clean(utterance == null ? "" : utterance),
            McpServers.clean(message == null ? "" : message)));
        String text = clip(full, 160);
        Notification.Builder b = new Notification.Builder(app, CHANNEL_TIMED)
            .setSmallIcon(smallIcon)
            .setContentTitle("Scheduled command")
            .setContentText(text)
            .setStyle(new Notification.BigTextStyle().bigText(full))
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openApp(profileId == null || profileId.isEmpty() ? null : profileId,
                sessionPath == null || sessionPath.isEmpty() ? null : sessionPath, notificationId));
        nm.notify(notificationId, b.build());
    }

    private PendingIntent approvalIntent(String kind, String id, int requestCode) {
        Intent intent = new Intent(app, MainActivity.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        if ("s".equals(kind)) intent.putExtra(MainActivity.EXTRA_APPROVAL_SKILL, id);
        else if ("e".equals(kind)) intent.putExtra(MainActivity.EXTRA_APPROVAL_EXTENSION, id);
        else intent.putExtra(MainActivity.EXTRA_APPROVAL_PROPOSAL, id);
        intent.putExtra(Launch.EXTRA_TOKEN, launchToken);
        return PendingIntent.getActivity(app, requestCode, intent, flags());
    }

    private static String clip(String value, int max) {
        String text = McpServers.clean(value == null ? "" : value);
        return text.length() <= max ? text : text.substring(0, max - 1) + "…";
    }

    void showSkillApproval(String skillId, String skillName, String reason, String server) {
        String kind = "s";
        int notificationId = approvalId(kind, skillId);
        String name = McpServers.clean(skillName == null ? "" : skillName);
        String title = "Skill waiting for approval";
        String text = !server.isEmpty() ? (name.isEmpty() ? "New skill" : "Update of " + name) + " from " + server
            : name.isEmpty() ? "New skill submitted by the Builder"
            : name + (reason != null && !reason.isEmpty() ? " · " + clip(reason, 120) : "");
        Notification.Builder b = new Notification.Builder(app, CHANNEL_APPROVALS)
            .setSmallIcon(smallIcon)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(new Notification.BigTextStyle().bigText(text))
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(approvalIntent(kind, skillId, notificationId));
        Notification publicVersion = new Notification.Builder(app, CHANNEL_APPROVALS)
            .setSmallIcon(smallIcon)
            .setContentTitle("Approval waiting")
            .setContentText("Tap to review in Agent Lab")
            .build();
        b.setPublicVersion(publicVersion);
        nm.notify(notificationId, b.build());
    }

    void showExtensionApproval(String extensionId, String extensionName, String reason) {
        String kind = "e";
        int notificationId = approvalId(kind, extensionId);
        String name = McpServers.clean(extensionName == null ? "" : extensionName);
        String title = "Extension waiting for approval";
        String text = name.isEmpty() ? "New extension submitted by the Builder"
            : name + (reason != null && !reason.isEmpty() ? " · " + clip(reason, 120) : "");
        Notification.Builder b = new Notification.Builder(app, CHANNEL_APPROVALS)
            .setSmallIcon(smallIcon)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(new Notification.BigTextStyle().bigText(text))
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(approvalIntent(kind, extensionId, notificationId));
        Notification publicVersion = new Notification.Builder(app, CHANNEL_APPROVALS)
            .setSmallIcon(smallIcon)
            .setContentTitle("Approval waiting")
            .setContentText("Tap to review in Agent Lab")
            .build();
        b.setPublicVersion(publicVersion);
        nm.notify(notificationId, b.build());
    }

    void showProposalApproval(String proposalId, int changes, String reason) {
        String kind = "p";
        int notificationId = approvalId(kind, proposalId);
        String title = "Builder proposed profile changes";
        String text = changes + " change" + (changes == 1 ? "" : "s") + " waiting for review"
            + (reason != null && !reason.isEmpty() ? " · " + clip(reason, 120) : "");
        Notification.Builder b = new Notification.Builder(app, CHANNEL_APPROVALS)
            .setSmallIcon(smallIcon)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(new Notification.BigTextStyle().bigText(text))
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(approvalIntent(kind, proposalId, notificationId));
        Notification publicVersion = new Notification.Builder(app, CHANNEL_APPROVALS)
            .setSmallIcon(smallIcon)
            .setContentTitle("Approval waiting")
            .setContentText("Tap to review in Agent Lab")
            .build();
        b.setPublicVersion(publicVersion);
        nm.notify(notificationId, b.build());
    }

    void cancelApproval(String kind, String id) {
        nm.cancel(approvalId(kind, id));
    }

    void notifyFinished(SessionRuntime runtime, boolean failed) {
        String profile = runtime.profileName;
        String path = runtime.sessionPath;
        PendingIntent content = openApp(runtime.profileId, path, finishedId(runtime.profileId, path));
        String title = runtime.lastRunSignIn ? SessionNotices.signInTitle(profile)
            : (failed ? SessionNotices.failedTitle(profile) : SessionNotices.finishedTitle(profile));
        Notification.Builder b = new Notification.Builder(app, CHANNEL_FINISHED)
            .setSmallIcon(smallIcon)
            .setContentTitle(title)
            .setContentText(runtime.lastRunSignIn ? SessionNotices.signInText() : SessionNotices.finishedText(runtime.startMs))
            .setWhen(runtime.startMs)
            .setShowWhen(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setAutoCancel(true)
            .setContentIntent(content);
        Notification publicVersion = new Notification.Builder(app, CHANNEL_FINISHED)
            .setSmallIcon(smallIcon)
            .setContentTitle(SessionNotices.publicTitle())
            .setContentText(runtime.lastRunSignIn ? SessionNotices.publicSignInText()
                : (failed ? SessionNotices.publicFailedText() : SessionNotices.publicText()))
            .build();
        b.setPublicVersion(publicVersion);
        nm.notify(finishedId(runtime.profileId, path), b.build());
    }

    // A wake command's short result, refusal or training warning while the phone is locked.
    // It names no utterance and has no answer action.
    void showWakeNotice(String profileId, String profileName, String title, String message, boolean warning) {
        String profile = profileName == null ? "" : profileName.trim();
        String heading = title == null || title.isEmpty() ? "Wake command" : title;
        if (!profile.isEmpty()) heading += " · " + clip(McpServers.clean(profile), 60);
        String text = clip(McpServers.cleanResult(message == null ? "" : message), 240);
        int notificationId = 0x63000000 + (((profileId == null ? "" : profileId) + "|" + text)
            .hashCode() & 0x0fffffff);
        Notification.Builder b = new Notification.Builder(app, CHANNEL_WAKE)
            .setSmallIcon(smallIcon)
            .setContentTitle(heading)
            .setContentText(text)
            .setStyle(new Notification.BigTextStyle().bigText(text))
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setAutoCancel(true)
            .setOnlyAlertOnce(false)
            .setContentIntent(openApp(profileId == null || profileId.isEmpty() ? null : profileId,
                null, notificationId));
        Notification publicVersion = new Notification.Builder(app, CHANNEL_WAKE)
            .setSmallIcon(smallIcon)
            .setContentTitle(warning ? "Wake command warning" : "Wake command")
            .setContentText("Tap to open Agent Lab")
            .build();
        b.setPublicVersion(publicVersion);
        nm.notify(notificationId, b.build());
    }

    void cancelFinished(String profileId, String sessionPath) {
        if (sessionPath == null) return;
        nm.cancel(finishedId(profileId, sessionPath));
    }
}
