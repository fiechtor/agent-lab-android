package nl.fiechtor.agent;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;

// Installs, reports and deletes the pinned sherpa-onnx speech model in app-private storage.
// Downloads only when asked; recognition itself never uses the network.
final class SherpaModelManager {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Object LOCK = new Object();
    private static final ArrayList<VoiceIO.Input.ModelCallback> waiting = new ArrayList<>();
    private static boolean downloading, cancelled;
    private static long doneBytes;
    private static int lastPercent = -1;
    private static Thread worker;

    private SherpaModelManager() {}

    static File dir(Context context) {
        return new File(context.getApplicationContext().getFilesDir(), SherpaModel.DIR);
    }

    static boolean installed(Context context) {
        return SherpaModel.installed(dir(context));
    }

    static String summary(Context context) {
        synchronized (LOCK) {
            if (downloading) {
                return SherpaModel.downloadingMessage(doneBytes, SherpaModel.TOTAL_BYTES)
                    + " · " + SherpaModel.storedLocation();
            }
            if (installed(context)) {
                return "Installed · " + SherpaModel.sizeText() + " · stored in " + SherpaModel.storedLocation();
            }
        }
        return "Not downloaded · " + SherpaModel.sizeText() + " · downloads to " + SherpaModel.storedLocation();
    }

    static void status(Context context, String language, VoiceIO.Input.ModelCallback callback) {
        if (callback == null) return;
        if (!SherpaModel.supportsLanguage(language)) {
            post(callback, VoiceIO.Input.MODEL_UNSUPPORTED, SherpaModel.unsupportedMessage(language));
            return;
        }
        synchronized (LOCK) {
            if (downloading) {
                post(callback, VoiceIO.Input.MODEL_DOWNLOADING,
                    SherpaModel.downloadingMessage(doneBytes, SherpaModel.TOTAL_BYTES));
                return;
            }
            if (installed(context)) {
                post(callback, VoiceIO.Input.MODEL_READY, SherpaModel.readyMessage());
                return;
            }
        }
        post(callback, VoiceIO.Input.MODEL_NEEDS_DOWNLOAD, SherpaModel.missingMessage());
    }

    static void request(Context context, String language, VoiceIO.Input.ModelCallback callback) {
        if (callback == null) return;
        if (!SherpaModel.supportsLanguage(language)) {
            post(callback, VoiceIO.Input.MODEL_UNSUPPORTED, SherpaModel.unsupportedMessage(language));
            return;
        }
        final Context app = context.getApplicationContext();
        boolean start = false;
        synchronized (LOCK) {
            if (installed(app)) {
                post(callback, VoiceIO.Input.MODEL_READY, SherpaModel.readyMessage());
                return;
            }
            if (downloading) {
                waiting.add(callback);
                post(callback, VoiceIO.Input.MODEL_DOWNLOADING,
                    SherpaModel.downloadingMessage(doneBytes, SherpaModel.TOTAL_BYTES));
                return;
            }
            downloading = true;
            cancelled = false;
            doneBytes = 0;
            lastPercent = -1;
            waiting.clear();
            waiting.add(callback);
            worker = new Thread(() -> download(app), "sherpa-model-download");
            start = true;
        }
        post(callback, VoiceIO.Input.MODEL_DOWNLOADING, SherpaModel.downloadingMessage(0, SherpaModel.TOTAL_BYTES));
        if (start) {
            Thread started;
            synchronized (LOCK) { started = worker; }
            if (started != null) started.start();
        }
    }

    // Stops any download and deletes the stored files, then calls done on the main thread.
    static void delete(Context context, Runnable done) {
        final Context app = context.getApplicationContext();
        new Thread(() -> {
            Thread current;
            synchronized (LOCK) {
                cancelled = true;
                current = worker;
            }
            if (current != null) {
                try { current.join(5000L); } catch (InterruptedException ignored) {}
            }
            deleteTree(dir(app));
            synchronized (LOCK) {
                downloading = false;
                worker = null;
                waiting.clear();
                doneBytes = 0;
                lastPercent = -1;
            }
            if (done != null) MAIN.post(done);
        }, "sherpa-model-delete").start();
    }

    private static void download(Context app) {
        IOException failure = null;
        try {
            File dir = dir(app);
            if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("Cannot create the speech model directory");
            long base = 0;
            for (SherpaModel.Entry entry : SherpaModel.FILES) {
                checkCancelled();
                File out = new File(dir, entry.name);
                if (SherpaModel.validationError(out, entry) == null) {
                    base += entry.size;
                    updateProgress(base);
                    continue;
                }
                long size = fetch(entry, new File(dir, entry.name + ".part"), base);
                if (size != entry.size) throw new IOException(entry.name + " has the wrong size");
                File tmp = new File(dir, entry.name + ".part");
                String error = SherpaModel.validationError(tmp, entry);
                if (error != null) {
                    tmp.delete();
                    throw new IOException(error);
                }
                if (out.exists() && !out.delete()) {
                    tmp.delete();
                    throw new IOException("Cannot replace " + entry.name);
                }
                if (!tmp.renameTo(out)) {
                    tmp.delete();
                    throw new IOException("Cannot store " + entry.name);
                }
                base += entry.size;
                updateProgress(base);
            }
        } catch (IOException | RuntimeException e) {
            failure = e instanceof IOException ? (IOException) e : new IOException(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        }
        List<VoiceIO.Input.ModelCallback> listeners;
        synchronized (LOCK) {
            boolean wasCancelled = cancelled;
            downloading = false;
            worker = null;
            cancelled = false;
            listeners = new ArrayList<>(waiting);
            waiting.clear();
            if (wasCancelled && failure != null) {
                // The owner asked to delete the model while it was downloading.
            }
            if (wasCancelled && failure == null) failure = new IOException("Download cancelled.");
        }
        if (failure == null) {
            for (VoiceIO.Input.ModelCallback cb : listeners) post(cb, VoiceIO.Input.MODEL_READY, SherpaModel.readyMessage());
        } else {
            String message = "Download cancelled.".equals(failure.getMessage())
                ? failure.getMessage() : SherpaModel.failedMessage(failure.getMessage());
            for (VoiceIO.Input.ModelCallback cb : listeners) post(cb, VoiceIO.Input.MODEL_ERROR, message);
        }
    }

    private static long fetch(SherpaModel.Entry entry, File tmp, long base) throws IOException {
        if (tmp.exists() && !tmp.delete()) throw new IOException("Cannot replace " + tmp.getName());
        long wrote = 0;
        MessageDigest digest;
        try { digest = MessageDigest.getInstance("SHA-256"); }
        catch (Exception e) { throw new IOException("SHA-256 is unavailable"); }
        HttpURLConnection connection = null;
        try (OutputStream out = new FileOutputStream(tmp)) {
            connection = open(entry.url);
            try (InputStream in = connection.getInputStream()) {
                byte[] buffer = new byte[65536];
                int n;
                while ((n = in.read(buffer)) > 0) {
                    checkCancelled();
                    out.write(buffer, 0, n);
                    digest.update(buffer, 0, n);
                    wrote += n;
                    if (wrote > entry.size) throw new IOException(entry.name + " is larger than pinned");
                    updateProgress(base + wrote);
                }
            }
        } catch (IOException e) {
            tmp.delete();
            throw e;
        } finally {
            if (connection != null) connection.disconnect();
        }
        String hash = hex(digest.digest());
        if (!entry.sha256.equals(hash)) {
            tmp.delete();
            throw new IOException(entry.name + " failed its checksum");
        }
        return wrote;
    }

    private static HttpURLConnection open(String address) throws IOException {
        URL current = new URL(address);
        for (int hop = 0; hop < 6; hop++) {
            HttpURLConnection connection = (HttpURLConnection) current.openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(30000);
            connection.setReadTimeout(30000);
            connection.setRequestProperty("User-Agent", "AgentLab");
            int code = connection.getResponseCode();
            if (code == 200) return connection;
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String location = connection.getHeaderField("Location");
                connection.disconnect();
                if (location == null || location.isEmpty()) throw new IOException("Redirect without a location");
                current = new URL(current, location);
                continue;
            }
            connection.disconnect();
            throw new IOException("HTTP " + code);
        }
        throw new IOException("Too many redirects");
    }

    private static void checkCancelled() throws IOException {
        synchronized (LOCK) {
            if (cancelled) throw new IOException("Download cancelled.");
        }
    }

    private static void updateProgress(long done) {
        List<VoiceIO.Input.ModelCallback> listeners;
        int percent;
        String message;
        synchronized (LOCK) {
            doneBytes = done;
            percent = (int) (Math.min(done, SherpaModel.TOTAL_BYTES) * 100 / SherpaModel.TOTAL_BYTES);
            if (percent == lastPercent) return;
            lastPercent = percent;
            listeners = new ArrayList<>(waiting);
            message = SherpaModel.downloadingMessage(done, SherpaModel.TOTAL_BYTES);
        }
        for (VoiceIO.Input.ModelCallback cb : listeners) post(cb, VoiceIO.Input.MODEL_DOWNLOADING, message);
    }

    private static String hex(byte[] hash) {
        StringBuilder out = new StringBuilder(hash.length * 2);
        for (byte b : hash) {
            out.append(Character.forDigit((b >>> 4) & 0xf, 16));
            out.append(Character.forDigit(b & 0xf, 16));
        }
        return out.toString();
    }

    private static void deleteTree(File file) {
        if (file == null) return;
        File[] children = file.listFiles();
        if (children != null) for (File child : children) deleteTree(child);
        if (file.exists()) file.delete();
    }

    private static void post(VoiceIO.Input.ModelCallback cb, int status, String message) {
        if (cb == null) return;
        MAIN.post(() -> {
            try { cb.status(status, message); } catch (RuntimeException ignored) {}
        });
    }
}
