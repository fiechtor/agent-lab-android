package nl.fiechtor.agent;

import android.content.Context;
import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;

// Downloads, checks, unpacks and deletes model packages on the phone. The catalog and the
// screens sit on top; speech recognition models can use the same manager later.
final class ModelDownloads {
    static final int IDLE = 0, QUEUED = 1, DOWNLOADING = 2, INSTALLING = 3, FAILED = 4, DELETING = 5;
    static final class Status {
        final int state, percent;
        final long done, total;
        final String error;
        Status(int state, int percent, long done, long total, String error) {
            this.state = state; this.percent = percent; this.done = done; this.total = total;
            this.error = error == null ? "" : error;
        }
        boolean busy() { return state == QUEUED || state == DOWNLOADING || state == INSTALLING || state == DELETING; }
        boolean failed() { return state == FAILED; }
    }
    private static final class Job {
        final String id;
        volatile int state = QUEUED, percent;
        volatile long done, total;
        volatile String error = "";
        Job(String id) { this.id = id; }
    }

    private static ModelDownloads instance;
    private final Context app;
    private final ExecutorService executor;
    private final HashMap<String,Job> jobs = new HashMap<>();

    private ModelDownloads(Context context) {
        app = context.getApplicationContext();
        executor = Executors.newCachedThreadPool(new ThreadFactory() {
            public Thread newThread(Runnable r) {
                Thread t = new Thread(r, "agentlab-model-download");
                t.setDaemon(true);
                return t;
            }
        });
    }

    static synchronized ModelDownloads get(Context context) {
        if (instance == null) instance = new ModelDownloads(context);
        return instance;
    }

    private synchronized Status status(String id) {
        Job j = jobs.get(id);
        if (j == null) return null;
        return new Status(j.state, j.percent, j.done, j.total, j.error);
    }

    Status statusFor(String id) { return status(id); }
    boolean busy(String id) {
        Status s = status(id);
        return s != null && s.busy();
    }
    boolean failed(String id) {
        Status s = status(id);
        return s != null && s.failed();
    }
    String error(String id) {
        Status s = status(id);
        return s == null ? "" : s.error;
    }
    int percent(String id) {
        Status s = status(id);
        return s == null ? 0 : s.percent;
    }
    void clearError(String id) {
        synchronized (this) {
            Job j = jobs.get(id);
            if (j != null && j.state == FAILED) jobs.remove(id);
        }
    }

    // Starts one download. A model already queued or installing is left alone.
    boolean start(final String id, final String url, final long bytes, final String sha256, final File root) {
        if (!ModelArchive.validId(id)) throw new IllegalArgumentException("Invalid model name.");
        final Job job = new Job(id);
        synchronized (this) {
            Job old = jobs.get(id);
            if (old != null && old.state != FAILED) return false;
            jobs.put(id, job);
        }
        job.total = bytes;
        executor.execute(() -> download(job, url, bytes, sha256, root));
        return true;
    }

    private void download(Job job, String url, long expectedBytes, String sha256, File root) {
        File part = new File(app.getCacheDir(), "model-" + job.id + ".part");
        HttpURLConnection connection = null;
        try {
            if (!root.isDirectory() && !root.mkdirs()) throw new IOException("Cannot create the model folder.");
            part.getParentFile().mkdirs();
            connection = (HttpURLConnection) new URL(url).openConnection();
            connection.setInstanceFollowRedirects(true);
            connection.setConnectTimeout(20000);
            connection.setReadTimeout(30000);
            connection.setRequestProperty("Accept", "application/octet-stream");
            connection.setRequestProperty("User-Agent", "AgentLab");
            connection.connect();
            int code = connection.getResponseCode();
            if (code != HttpURLConnection.HTTP_OK) throw new HttpError(code);
            long header = connection.getContentLengthLong();
            if (header > 0 && expectedBytes > 0 && header != expectedBytes)
                throw new IOException("The download was not the expected size.");
            job.state = ModelDownloads.DOWNLOADING;
            job.total = expectedBytes > 0 ? expectedBytes : header;
            long done = 0;
            byte[] buf = new byte[65536];
            try (InputStream in = connection.getInputStream(); FileOutputStream out = new FileOutputStream(part)) {
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    done += n;
                    job.done = done;
                    if (job.total > 0) job.percent = (int) Math.min(99, done * 100 / job.total);
                }
            }
            if (expectedBytes > 0 && part.length() != expectedBytes)
                throw new IOException("The download was not the expected size.");
            job.state = ModelDownloads.INSTALLING;
            job.percent = 0;
            ModelArchive.install(root, job.id, part, sha256, p -> job.percent = p);
            synchronized (this) {
                if (jobs.get(job.id) == job) jobs.remove(job.id);
            }
        } catch (HttpError e) {
            fail(job, "Download failed (HTTP " + e.code + ").");
        } catch (IOException e) {
            String message = e.getMessage();
            fail(job, message != null && (message.startsWith("The download") || message.startsWith("The archive")
                || message.startsWith("Cannot ") || message.startsWith("Could not ")) ? message
                : "Download failed. Check the connection and try again.");
        } catch (RuntimeException e) {
            fail(job, "Download failed. Check the connection and try again.");
        } finally {
            if (connection != null) connection.disconnect();
            //noinspection ResultOfMethodCallIgnored
            part.delete();
        }
    }

    private void fail(Job job, String message) {
        synchronized (this) {
            if (jobs.get(job.id) != job) return;
            job.state = FAILED;
            job.error = message;
        }
    }

    void delete(final File root, final String id) {
        if (!ModelArchive.validId(id) || busy(id)) return;
        final Job job = new Job(id);
        job.state = DELETING;
        synchronized (this) { jobs.put(id, job); }
        executor.execute(() -> {
            try {
                ModelArchive.delete(root, id);
                synchronized (this) { if (jobs.get(id) == job) jobs.remove(id); }
            } catch (IOException e) {
                synchronized (this) {
                    if (jobs.get(id) == job) {
                        job.state = FAILED;
                        job.error = e.getMessage() == null || e.getMessage().isEmpty()
                            ? "Could not delete the model." : e.getMessage();
                    }
                }
            }
        });
    }

    private static final class HttpError extends Exception {
        final int code;
        HttpError(int code) { this.code = code; }
    }
}
