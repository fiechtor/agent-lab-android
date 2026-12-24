package nl.fiechtor.agent;

import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import java.io.File;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;

// Android wrapper around WorkspaceFiles.copyOutboxResult: checks All files access, runs off
// the UI thread and reports one result per profile copy. A request during a running copy
// queues one follow-up instead of being dropped.
final class Outbox {
    static final int COPIED = 1, NOTHING = 0, NEED_PERMISSION = -1, FAILED = -2;

    interface Callback { void done(int result, int count, int failed, String error); }

    private static final class Pending {
        final String profileName;
        final Callback callback;
        Pending(String profileName, Callback callback) { this.profileName = profileName; this.callback = callback; }
    }

    private static final Object lock = new Object();
    private static final HashSet<String> running = new HashSet<>();
    private static final HashMap<String, Pending> pending = new HashMap<>();

    private Outbox() {}

    static boolean hasAllFilesAccess(Context context) {
        if (Build.VERSION.SDK_INT >= 30) return Environment.isExternalStorageManager();
        return context.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
            == PackageManager.PERMISSION_GRANTED;
    }

    static void copyAsync(Context context, final String profileId, final String profileName, final Callback callback) {
        final Context app = context.getApplicationContext();
        final String key = profileId == null ? "" : profileId;
        synchronized (lock) {
            if (running.contains(key)) {
                pending.put(key, new Pending(profileName, callback));
                return;
            }
            running.add(key);
        }
        start(app, key, profileId, profileName, callback);
    }

    private static void start(final Context app, final String key, final String profileId,
            final String profileName, final Callback callback) {
        new Thread(() -> {
            int result = NOTHING, count = 0, failed = 0;
            String error = null;
            final boolean allowed = hasAllFilesAccess(app);
            try {
                File workspace = WorkspaceFiles.workspaceDir(app.getFilesDir(), profileId);
                List<File> files = WorkspaceFiles.outboxFiles(workspace);
                if (!files.isEmpty()) {
                    if (!allowed) result = NEED_PERMISSION;
                    else {
                        File documents = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS);
                        WorkspaceFiles.CopyResult copied = WorkspaceFiles.copyOutboxResult(workspace, documents, profileName);
                        count = copied.copied;
                        failed = copied.failed;
                        error = copied.error;
                        if (count > 0) result = COPIED;
                        else if (failed > 0) result = FAILED;
                    }
                }
            } catch (Exception e) {
                result = FAILED;
                error = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            }
            final int res = result, copiedCount = count, failedCount = failed;
            final String err = error;
            new Handler(Looper.getMainLooper()).post(() -> {
                if (callback != null) callback.done(res, copiedCount, failedCount, err);
            });
            Pending next;
            synchronized (lock) {
                running.remove(key);
                next = pending.remove(key);
                if (next != null) running.add(key);
            }
            if (next != null) start(app, key, profileId, next.profileName, next.callback);
        }, "outbox-copy").start();
    }
}
