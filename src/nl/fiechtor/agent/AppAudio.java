package nl.fiechtor.agent;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

// Tracks Agent Lab's own microphone and speech activity so the wake service pauses
// and releases the microphone instead of waking on its own voice mode.
final class AppAudio {
    private static int recordings, speakings;
    private static final CopyOnWriteArrayList<Runnable> listeners = new CopyOnWriteArrayList<>();

    private AppAudio() {}

    static synchronized void recording(boolean on) {
        int next = Math.max(0, recordings + (on ? 1 : -1));
        if (next == recordings) return;
        recordings = next;
        notifyListeners();
    }

    static synchronized void speaking(boolean on) {
        int next = Math.max(0, speakings + (on ? 1 : -1));
        if (next == speakings) return;
        speakings = next;
        notifyListeners();
    }

    static synchronized boolean busy() { return recordings > 0 || speakings > 0; }
    // Busy with anything but the caller's own recording.
    static synchronized boolean busyBesides(boolean ownRecording) {
        return recordings - (ownRecording ? 1 : 0) > 0 || speakings > 0;
    }
    static synchronized boolean recordingNow() { return recordings > 0; }
    static synchronized boolean speakingNow() { return speakings > 0; }

    static void addListener(Runnable listener) {
        if (listener != null) listeners.addIfAbsent(listener);
    }
    static void removeListener(Runnable listener) {
        if (listener != null) listeners.remove(listener);
    }

    private static void notifyListeners() {
        for (Runnable r : listeners) {
            try { r.run(); } catch (RuntimeException ignored) {}
        }
    }
}
