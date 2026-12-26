package nl.fiechtor.agent;

import android.content.Context;

// Guided personalisation take recording for one wake word. PCM stays in memory only.
final class WakePersonalization {
    private final Context app;
    private final Object lock = new Object();
    private boolean busy;
    private String message = "";
    private volatile PersonalizationRecorder recorder;

    WakePersonalization(Context context) { app = context.getApplicationContext(); }

    boolean isBusy() { synchronized (lock) { return busy; } }
    String message() { synchronized (lock) { return message; } }
    boolean recordingActive() { PersonalizationRecorder r = recorder; return r != null && r.active; }
    int elapsedMs() { PersonalizationRecorder r = recorder; return r == null ? 0 : r.elapsedMs; }
    boolean speech() { PersonalizationRecorder r = recorder; return r != null && r.speech; }
    float level() { PersonalizationRecorder r = recorder; return r == null ? 0 : r.level; }

    void recordTake(final String wakeWordId, final boolean positive) {
        final PersonalizationRecorder activeRecorder = new PersonalizationRecorder();
        synchronized (lock) {
            if (busy) return;
            busy = true; recorder = activeRecorder; message = "Listening — speak now…";
        }
        new Thread(() -> {
            String result;
            try {
                short[] pcm = activeRecorder.record();
                if (!activeRecorder.speech) result = "No speech detected — tap record and speak clearly.";
                else {
                    WakeStore store = WakeControl.loadStore(app);
                    String error = store.addPersonalization(wakeWordId, positive, pcm);
                    if (error == null) {
                        WakeStore.Personalization profile = store.personalization(wakeWordId);
                        int count = profile == null ? 0 : (positive ? profile.positives.size() : profile.negatives.size());
                        result = "Saved " + (positive ? "positive" : "negative") + " example (" + count + " recorded).";
                    } else result = error;
                }
                pcm = null;
            } catch (Throwable e) {
                result = e.getMessage() == null ? "Recording failed" : e.getMessage();
            }
            synchronized (lock) { busy = false; recorder = null; message = result; }
        }, "wake-personalization-record").start();
    }

    void clear(String wakeWordId) {
        WakeControl.loadStore(app).clearPersonalization(wakeWordId);
        synchronized (lock) { if (!busy) message = "Cleared personalization examples."; }
    }
}
