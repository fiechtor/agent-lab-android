package nl.fiechtor.agent;

import android.content.Context;
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor;
import java.io.File;
import java.util.Locale;

// Guided owner voice enrollment and held-out verification test controller.
final class WakeSpeaker {
    static final int MIN_ENROLL_SPEECH_MS = 800, TOTAL_PROMPTS = 3;
    static final String[] PROMPTS = {
        "Speak normally: “Agent Lab, this is my voice.”",
        "Speak a little slower: “Agent Lab, remember my voice.”",
        "Hold the phone farther away: “Agent Lab, verify my voice.”"
    };
    static final class Result {
        final boolean ownerLabel, accepted;
        final int speechMs;
        final float similarity, threshold;
        final String reason, message;
        Result(boolean ownerLabel, boolean accepted, int speechMs, float similarity, float threshold, String reason, String message) {
            this.ownerLabel = ownerLabel; this.accepted = accepted; this.speechMs = speechMs;
            this.similarity = similarity; this.threshold = threshold; this.reason = reason; this.message = message;
        }
    }

    private final Context app;
    private final Object lock = new Object();
    private boolean busy;
    private String message = "";
    private volatile PersonalizationRecorder recorder;
    private final Object extractorLock = new Object();
    private SpeakerEmbeddingExtractor extractor;
    private boolean closed;
    private Result lastResult;
    private int ownerAccepted, ownerRejected, otherAccepted, otherRejected;

    WakeSpeaker(Context context) { app = context.getApplicationContext(); }

    boolean isBusy() { synchronized (lock) { return busy; } }
    String message() { synchronized (lock) { return message; } }
    boolean recordingActive() { PersonalizationRecorder r = recorder; return r != null && r.active; }
    int elapsedMs() { PersonalizationRecorder r = recorder; return r == null ? 0 : r.elapsedMs; }
    boolean speech() { PersonalizationRecorder r = recorder; return r != null && r.speech; }
    float level() { PersonalizationRecorder r = recorder; return r == null ? 0 : r.level; }
    Result lastResult() { synchronized (lock) { return lastResult; } }
    void cancel() {
        PersonalizationRecorder active = recorder;
        if (active != null) active.cancel();
    }

    int ownerAccepted() { synchronized (lock) { return ownerAccepted; } }
    int ownerRejected() { synchronized (lock) { return ownerRejected; } }
    int otherAccepted() { synchronized (lock) { return otherAccepted; } }
    int otherRejected() { synchronized (lock) { return otherRejected; } }

    void recordEnrollSample() {
        final PersonalizationRecorder activeRecorder = new PersonalizationRecorder(app);
        synchronized (lock) {
            if (busy) return;
            WakeStore store = WakeControl.loadStore(app);
            SpeakerProfile existing = store.speakerProfile();
            if (existing != null && existing.ready()) {
                message = "Voice profile already enrolled. Reset the profile to re-enroll.";
                return;
            }
            busy = true; recorder = activeRecorder; lastResult = null;
            message = "Listening — speak the prompt…";
        }
        new Thread(() -> {
            String result;
            try {
                short[] pcm = activeRecorder.record();
                if (activeRecorder.cancelled) result = "Recording cancelled.";
                else if (!activeRecorder.speech) result = "No speech detected — tap Record and speak the prompt.";
                else {
                    int ms = activeRecorder.speechMs;
                    if (ms < MIN_ENROLL_SPEECH_MS) result = "Speech too short (" + ms + " ms). Say the whole prompt and try again.";
                    else if (clipped(pcm)) result = "Too loud or clipped. Hold the phone slightly farther away and try again.";
                    else {
                        float[] embedding = embed(pcm);
                        if (embedding == null) result = "Could not extract a voice embedding. Try again.";
                        else if (activeRecorder.cancelled) result = "Recording cancelled.";
                        else {
                            WakeStore store = WakeControl.loadStore(app);
                            SpeakerProfile before = store.speakerProfile();
                            float similarity = before == null || before.count() == 0 ? Float.NaN : before.similarityTo(embedding);
                            if (before != null && before.count() > 0 && Float.isFinite(similarity) && similarity < 0.2f)
                                result = "Voice sounds different from the earlier samples (similarity " + fmt(similarity) + "). Try again.";
                            else {
                                String error = store.addSpeakerSample(embedding);
                                if (error != null) result = error;
                                else {
                                    SpeakerProfile after = WakeControl.loadStore(app).speakerProfile();
                                    int count = after == null ? 0 : after.count();
                                    result = "Saved voice sample " + count + " of " + TOTAL_PROMPTS + " (" + ms + " ms)"
                                        + (Float.isFinite(similarity) ? " · similarity to earlier: " + fmt(similarity) : "") + "."
                                        + (after != null && after.ready() ? " Voice profile ready." : "");
                                }
                            }
                        }
                    }
                }
                pcm = null;
            } catch (Throwable e) {
                result = activeRecorder.cancelled ? "Recording cancelled."
                    : e.getMessage() == null ? "Recording failed" : e.getMessage();
            }
            synchronized (lock) { busy = false; recorder = null; message = result; }
        }, "wake-speaker-enroll").start();
    }

    // Adds a clip the owner marked as their own voice, with the same checks as a recording.
    void addClip(final java.io.File filesDir, final WakeClips.Clip clip, final java.util.function.Consumer<String> done) {
        synchronized (lock) {
            if (busy) { done.accept("Wait for the current recording to finish."); return; }
            busy = true; message = "Adding the clip…";
        }
        new Thread(() -> {
            String result;
            try {
                File modelDir = ModelFiles.dir(app);
                ModelFiles.copy(app, "silero_vad.onnx");
                short[] pcm = new WakeClips(filesDir).read(clip);
                boolean[] speech = CommandVoice.speechFrames(modelDir, pcm);
                SpeechTake take = new SpeechTake();
                if (speech != null) for (boolean s : speech) take.accept(s);
                short[] said = SpeechTake.trim(pcm, speech);
                if (said == null) result = "No speech found in this clip.";
                else if (take.voicedMs() < MIN_ENROLL_SPEECH_MS)
                    result = "Too little speech (" + take.voicedMs() + " ms). Pick a longer clip.";
                else if (clipped(said)) result = "This clip is too loud or clipped.";
                else {
                    float[] embedding = embed(said);
                    WakeStore store = WakeControl.loadStore(app);
                    SpeakerProfile before = store.speakerProfile();
                    float similarity = embedding == null || before == null || before.count() == 0
                        ? Float.NaN : before.similarityTo(embedding);
                    if (embedding == null) result = "Could not extract a voice embedding.";
                    else if (Float.isFinite(similarity) && similarity < 0.2f)
                        result = "This sounds different from the voice profile (similarity " + fmt(similarity) + "); not added.";
                    else {
                        String error = store.addSpeakerSample(embedding);
                        SpeakerProfile after = WakeControl.loadStore(app).speakerProfile();
                        result = error != null ? error : "Added to the voice profile (" + (after == null ? 0 : after.count())
                            + " of " + SpeakerProfile.MAX_SAMPLES + ").";
                    }
                }
            } catch (Throwable e) {
                result = e.getMessage() == null ? "Could not add the clip." : e.getMessage();
            }
            synchronized (lock) { busy = false; message = result; }
            done.accept(result);
        }, "wake-speaker-add-clip").start();
    }

    void recordTestSample(final boolean ownerLabel) {
        final PersonalizationRecorder activeRecorder = new PersonalizationRecorder(app);
        synchronized (lock) {
            if (busy) return;
            SpeakerProfile profile = WakeControl.loadStore(app).speakerProfile();
            if (profile == null || !profile.ready()) { message = "Enroll 3 voice samples first."; return; }
            busy = true; recorder = activeRecorder; lastResult = null;
            message = "Listening — speak now…";
        }
        new Thread(() -> {
            String result;
            try {
                short[] pcm = activeRecorder.record();
                if (activeRecorder.cancelled) result = "Recording cancelled.";
                else if (!activeRecorder.speech) result = "No speech detected — tap Record and speak.";
                else {
                    WakeStore store = WakeControl.loadStore(app);
                    SpeakerProfile profile = store.speakerProfile();
                    if (profile == null || !profile.ready()) result = "Voice profile unavailable.";
                    else {
                        int ms = activeRecorder.speechMs;
                        boolean accepted = false;
                        float similarity = Float.NaN;
                        String reason;
                        if (ms < SpeakerVerifier.MIN_SPEECH_MS)
                            reason = "insufficient speech (" + ms + " ms < " + SpeakerVerifier.MIN_SPEECH_MS + " ms)";
                        else {
                            float[] embedding = embed(pcm);
                            if (embedding == null || embedding.length != profile.dim) reason = "embedding unavailable";
                            else {
                                similarity = profile.similarityTo(embedding);
                                if (!Float.isFinite(similarity)) reason = "similarity unavailable";
                                else {
                                    accepted = similarity >= profile.threshold;
                                    reason = accepted ? "matched" : "similarity below threshold";
                                }
                            }
                        }
                        if (activeRecorder.cancelled) result = "Recording cancelled.";
                        else {
                            String text = (accepted ? "Accepted" : "Rejected") + " · "
                                + (Float.isNaN(similarity) ? "similarity —" : "similarity " + fmt(similarity) + " / threshold " + fmt(profile.threshold))
                                + " · speech " + ms + " ms";
                            Result outcome = new Result(ownerLabel, accepted, ms, similarity, profile.threshold, reason, text);
                            synchronized (lock) {
                                if (ownerLabel) { if (accepted) ownerAccepted++; else ownerRejected++; }
                                else { if (accepted) otherAccepted++; else otherRejected++; }
                                lastResult = outcome;
                            }
                            result = text;
                        }
                    }
                }
                pcm = null;
            } catch (Throwable e) {
                result = activeRecorder.cancelled ? "Recording cancelled."
                    : e.getMessage() == null ? "Verification failed" : e.getMessage();
            }
            synchronized (lock) { busy = false; recorder = null; message = result; }
        }, "wake-speaker-test").start();
    }

    void resetProfile() {
        synchronized (lock) {
            if (busy) { message = "Wait for the current recording to finish."; return; }
            WakeControl.loadStore(app).resetSpeaker();
            ownerAccepted = ownerRejected = otherAccepted = otherRejected = 0;
            lastResult = null;
            message = "Voice profile deleted.";
        }
    }

    void close() {
        synchronized (extractorLock) {
            closed = true;
            if (extractor != null) {
                try { extractor.release(); } catch (Throwable ignored) {}
                extractor = null;
            }
        }
    }

    private float[] embed(short[] pcm) throws Exception {
        synchronized (extractorLock) {
            if (closed) throw new IllegalStateException("Voice service closed");
            if (extractor == null) {
                File modelDir = ModelFiles.dir(app);
                ModelFiles.copy(app, "speaker_embedding.onnx");
                extractor = SpeakerModel.create(modelDir);
            }
            return SpeakerModel.embed(extractor, pcm);
        }
    }

    private static boolean clipped(short[] pcm) {
        int count = 0;
        for (short sample : pcm) if (sample >= 32000 || sample <= -32000) count++;
        return count > Math.max(20, pcm.length / 100);
    }
    private static String fmt(float value) { return String.format(Locale.US, "%.2f", value); }
}
