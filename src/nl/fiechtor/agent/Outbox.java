package nl.fiechtor.agent;

import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import java.io.File;
import java.util.HashSet;
import java.util.List;

// Android wrapper around WorkspaceFiles.copyOutbox: checks All files access, runs off the UI
// thread and reports one result per profile copy.
final class Outbox {
    static final int COPIED = 1, NOTHING = 0, NEED_PERMISSION = -1, FAILED = -2;

    interface Callback { void done(int result, int count, String error); }

    private static final HashSet<String> running = new HashSet<>();

    private Outbox() {}

    static boolean hasAllFilesAccess(Context context) {
        if (Build.VERSION.SDK_INT >= 30) return Environment.isExternalStorageManager();
        return context.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
            == PackageManager.PERMISSION_GRANTED;
    }

    static void copyAsync(Context context, final String profileId, final String profileName, final Callback callback) {
        final Context app = context.getApplicationContext();
        final String key = profileId == null ? "" : profileId;
        synchronized (running) {
            if (!running.add(key)) return;
        }
        final boolean allowed = hasAllFilesAccess(app);
        new Thread(() -> {
            int result = NOTHING, count = 0;
            String error = null;
            try {
                File workspace = WorkspaceFiles.workspaceDir(app.getFilesDir(), profileId);
                List<File> files = WorkspaceFiles.outboxFiles(workspace);
                if (!files.isEmpty()) {
                    if (!allowed) result = NEED_PERMISSION;
                    else {
                        File documents = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS);
                        count = WorkspaceFiles.copyOutbox(workspace, documents, profileName);
                        result = count > 0 ? COPIED : NOTHING;
                    }
                }
            } catch (Exception e) {
                result = FAILED;
                error = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            }
            final int res = result, copied = count;
            final String err = error;
            synchronized (running) { running.remove(key); }
            new Handler(Looper.getMainLooper()).post(() -> {
                if (callback != null) callback.done(res, copied, err);
            });
        }, "outbox-copy").start();
    }
}
