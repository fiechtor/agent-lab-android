package nl.fiechtor.agent;

import android.content.Context;
import com.k2fsa.sherpa.onnx.KeywordSpotter;
import com.k2fsa.sherpa.onnx.OnlineStream;
import java.io.File;
import java.util.*;

// Guided personalisation takes, clearing and held-out baseline-vs-personalized evaluation.
// PCM stays in memory only; templates stay in WakeStore.
final class WakePersonalization {
    private final Context app;
    private final Object lock = new Object();
    private boolean busy;
    private String message = "";
    private volatile PersonalizationRecorder recorder;
    private final WakeEvalStats eval = new WakeEvalStats();
    private LinkedHashMap<String,Object> lastResult;

    WakePersonalization(Context context) { app = context.getApplicationContext(); }

    boolean isBusy() { synchronized (lock) { return busy; } }
    String message() { synchronized (lock) { return message; } }
    boolean recordingActive() { PersonalizationRecorder r = recorder; return r != null && r.active; }
    int elapsedMs() { PersonalizationRecorder r = recorder; return r == null ? 0 : r.elapsedMs; }
    boolean speech() { PersonalizationRecorder r = recorder; return r != null && r.speech; }
    float level() { PersonalizationRecorder r = recorder; return r == null ? 0 : r.level; }

    void cancel() {
        PersonalizationRecorder active = recorder;
        if (active != null) active.cancel();
    }

    WakeEvalStats evalStats() { synchronized (lock) { return eval.copy(); } }
    String evalJson() { synchronized (lock) { return eval.json(); } }
    String lastResultJson() { synchronized (lock) { return lastResult == null ? "null" : Grants.canonical(lastResult); } }

    void resetEval() {
        synchronized (lock) {
            eval.reset();
            lastResult = null;
            if (!busy) message = "Evaluation results cleared.";
        }
    }

    void recordTake(final String wakeWordId, final boolean positive) {
        final PersonalizationRecorder activeRecorder = new PersonalizationRecorder(app);
        synchronized (lock) {
            if (busy) return;
            busy = true; recorder = activeRecorder; message = "Listening — speak now…";
        }
        new Thread(() -> {
            String result;
            try {
                short[] pcm = activeRecorder.record();
                if (activeRecorder.cancelled) result = "Recording cancelled.";
                else if (!activeRecorder.speech) result = "No speech detected — tap record and speak clearly.";
                else {
                    WakeStore store = WakeControl.loadStore(app);
                    String error = activeRecorder.cancelled ? null : store.addPersonalization(wakeWordId, positive, pcm);
                    if (activeRecorder.cancelled) result = "Recording cancelled.";
                    else if (error == null) {
                        WakeStore.Personalization profile = store.personalization(wakeWordId);
                        int count = profile == null ? 0 : (positive ? profile.positives.size() : profile.negatives.size());
                        synchronized (lock) { eval.reset(); lastResult = null; }
                        result = "Saved " + (positive ? "positive" : "negative") + " example (" + count
                            + " recorded). Evaluation results reset.";
                    } else result = error;
                }
                pcm = null;
            } catch (Throwable e) {
                result = activeRecorder.cancelled ? "Recording cancelled."
                    : e.getMessage() == null ? "Recording failed" : e.getMessage();
            }
            synchronized (lock) { busy = false; recorder = null; message = result; }
        }, "wake-personalization-record").start();
    }

    void recordEval(final String wakeWordId, final boolean actualPositive, final String speaker) {
        final PersonalizationRecorder activeRecorder = new PersonalizationRecorder(app);
        synchronized (lock) {
            if (busy) return;
            busy = true; recorder = activeRecorder; lastResult = null; message = "Listening — speak now…";
        }
        new Thread(() -> {
            String result;
            try {
                short[] pcm = activeRecorder.record();
                if (activeRecorder.cancelled) result = "Recording cancelled.";
                else if (!activeRecorder.speech) result = "No speech detected — try again.";
                else if (activeRecorder.cancelled) result = "Recording cancelled.";
                else result = evaluate(wakeWordId, actualPositive, speaker, pcm);
                pcm = null;
            } catch (Throwable e) {
                result = activeRecorder.cancelled ? "Recording cancelled."
                    : e.getMessage() == null ? "Evaluation failed" : e.getMessage();
            }
            synchronized (lock) { busy = false; recorder = null; message = result; }
        }, "wake-personalization-eval").start();
    }

    void clear(String wakeWordId) {
        WakeControl.loadStore(app).clearPersonalization(wakeWordId);
        synchronized (lock) {
            eval.reset();
            lastResult = null;
            if (!busy) message = "Cleared personalization examples.";
        }
    }

    private static final class Detection {
        final boolean triggered;
        final short[] audio;
        Detection(boolean triggered, short[] audio) { this.triggered = triggered; this.audio = audio; }
    }

    private static String baselineKeywords(List<WakeStore.WakeWord> words, Map<String,String> dict) {
        List<List<String>> groups = groups(words);
        return KeywordPhrases.encode(groups, dict);
    }

    private static String candidateKeywords(WakeStore store, List<WakeStore.WakeWord> words,
            Map<String,String> dict, int targetIndex) {
        List<List<String>> groups = groups(words);
        float[] thresholds = new float[words.size()];
        for (int i = 0; i < words.size(); i++) {
            WakeStore.WakeWord w = words.get(i);
            boolean personal = w.personal || i == targetIndex;
            if (personal && store.personalizationEligible(w.id)) thresholds[i] = WakeStore.PERSONAL_CANDIDATE_THRESHOLD;
        }
        return KeywordPhrases.encode(groups, dict, thresholds);
    }

    private static List<List<String>> groups(List<WakeStore.WakeWord> words) {
        List<List<String>> groups = new ArrayList<>();
        for (WakeStore.WakeWord w : words) groups.add(KeywordPhrases.expand(w.phrase, w.variants, w.aliases));
        return groups;
    }

    private static Object numberOrNull(float value) {
        return Float.isNaN(value) ? null : Double.valueOf(value);
    }

    private String evaluate(String wakeWordId, boolean actual, String speaker, short[] pcm) throws Exception {
        WakeStore store = WakeControl.loadStore(app);
        List<WakeStore.WakeWord> words = store.wakeWords();
        int index = -1;
        for (int i = 0; i < words.size(); i++) if (words.get(i).id.equals(wakeWordId)) { index = i; break; }
        if (index < 0) return "Save the wake word before evaluating.";
        WakeStore.Personalization profile = store.personalization(wakeWordId);
        if (profile == null || !profile.eligible()) return "Record at least 2 positive examples first.";
        int[] bounds = AudioFeatures.activeBounds(pcm);
        if (bounds == null) return "No speech detected — try again.";
        int speechMs = Math.round((bounds[1] - bounds[0]) * 1000f / AudioFeatures.SAMPLE_RATE);
        ModelFiles.ensure(app);
        File modelDir = ModelFiles.dir(app);
        Map<String,String> dict = ModelFiles.dictionary(app);
        int sensitivity = store.settings().sensitivity;
        float baselineThreshold = KwsFactory.threshold(sensitivity);
        boolean baselineHit = detect(modelDir, baselineKeywords(words, dict), sensitivity, pcm, index).triggered;
        Detection candidate = detect(modelDir, candidateKeywords(store, words, dict, index), sensitivity, pcm, index);
        boolean candidateHit = candidate.triggered, verifierRan = false, verifierAccepted = false;
        WakeVerifier.Decision verifierDecision = null;
        double verifyMs = -1;
        String verifierDetail = "Not run — no keyword candidate";
        if (candidateHit) {
            verifierRan = true;
            long start = System.nanoTime();
            try {
                WakeTemplate template = WakeTemplate.fromPcm(candidate.audio);
                verifierDecision = WakeVerifier.verify(template, profile.positives, profile.negatives, profile.threshold);
                verifierAccepted = verifierDecision.accepted;
                verifierDetail = ScoreText.decision(verifierDecision);
            } catch (IllegalArgumentException e) {
                verifierDetail = "Rejected — " + e.getMessage();
            }
            verifyMs = (System.nanoTime() - start) / 1000000.0;
        }
        boolean templateOnlyHit = false;
        WakeVerifier.Decision templateDecision = null;
        double templateMs = -1;
        String templateDetail;
        try {
            long start = System.nanoTime();
            WakeTemplate full = WakeTemplate.fromPcm(pcm);
            templateDecision = WakeVerifier.verify(full, profile.positives, profile.negatives, profile.threshold);
            templateOnlyHit = templateDecision.accepted;
            templateMs = (System.nanoTime() - start) / 1000000.0;
            templateDetail = ScoreText.decision(templateDecision);
        } catch (IllegalArgumentException e) {
            templateDetail = "No usable speech — " + e.getMessage();
        }
        boolean personalizedHit = verifierAccepted || templateOnlyHit;
        String baselineDetail = (baselineHit ? "Keyword match" : "No keyword match") + " · "
            + ScoreText.KEYWORD_UNAVAILABLE + " (threshold "
            + String.format(Locale.US, "%.2f", baselineThreshold) + ", sensitivity " + sensitivity + ")";
        String candidateDetail = (candidateHit ? "Keyword candidate triggered" : "No keyword candidate") + " · "
            + ScoreText.KEYWORD_UNAVAILABLE + " (permissive threshold "
            + String.format(Locale.US, "%.2f", WakeStore.PERSONAL_CANDIDATE_THRESHOLD) + ")";
        String path = personalizedHit ? (verifierAccepted && templateOnlyHit ? "verifier + template"
            : verifierAccepted ? "keyword verifier" : "template fallback") : "";
        String summary = (actual ? (personalizedHit ? "TP · hit via " + path : "FN · missed")
            : (personalizedHit ? "FP · false accept via " + path : "TN · correctly rejected"))
            + " · baseline " + (baselineHit ? "matched" : "missed")
            + " · " + (candidateHit ? "candidate triggered" : "no candidate")
            + " · verifier " + verifierDetail
            + " · template " + templateDetail
            + " · " + speechMs + " ms · " + (speaker == null ? "self" : speaker);
        LinkedHashMap<String,Object> result = new LinkedHashMap<>();
        result.put("positive", actual);
        result.put("speaker", speaker);
        result.put("speechMs", speechMs);
        result.put("baselineHit", baselineHit);
        result.put("baselineDetail", baselineDetail);
        result.put("candidateHit", candidateHit);
        result.put("candidateDetail", candidateDetail);
        result.put("verifierRan", verifierRan);
        result.put("verifierAccepted", verifierAccepted);
        result.put("verifierDetail", verifierDetail);
        result.put("templateOnlyHit", templateOnlyHit);
        result.put("templateDetail", templateDetail);
        result.put("personalizedHit", personalizedHit);
        result.put("message", summary);
        result.put("verifyMs", verifyMs);
        result.put("templateMs", templateMs);
        result.put("threshold", (double) profile.threshold);
        result.put("positiveDistance", verifierDecision == null ? null : numberOrNull(verifierDecision.positiveDistance));
        result.put("negativeDistance", verifierDecision == null ? null : numberOrNull(verifierDecision.negativeDistance));
        result.put("templateDistance", templateDecision == null ? null : numberOrNull(templateDecision.positiveDistance));
        result.put("templateNegativeDistance", templateDecision == null ? null : numberOrNull(templateDecision.negativeDistance));
        synchronized (lock) {
            eval.record(actual, baselineHit, personalizedHit, templateOnlyHit, speaker, verifyMs, templateMs);
            lastResult = result;
        }
        return summary;
    }

    private static Detection detect(File modelDir, String keywords, int sensitivity, short[] pcm, int targetRoute) throws Exception {
        KeywordSpotter kws = null;
        OnlineStream stream = null;
        try {
            kws = KwsFactory.create(modelDir, keywords, sensitivity);
            stream = kws.createStream("");
            int frame = SpeechGate.FRAME;
            float[] samples = new float[frame];
            int total = pcm.length, padded = total + 16 * frame;
            for (int off = 0; off < padded; off += frame) {
                Arrays.fill(samples, 0f);
                int n = Math.min(frame, Math.max(0, total - off));
                if (n > 0) for (int i = 0; i < n; i++) samples[i] = pcm[off + i] / 32768f;
                stream.acceptWaveform(samples, AudioFeatures.SAMPLE_RATE);
                while (kws.isReady(stream)) {
                    kws.decode(stream);
                    String key = kws.getResult(stream).getKeyword();
                    if (key != null && !key.isEmpty()) {
                        if (WakePipeline.routeIndex(key) == targetRoute) {
                            int end = Math.min(total, off + frame);
                            int start = Math.max(0, end - 40000);
                            return new Detection(true, Arrays.copyOfRange(pcm, start, Math.max(start + 1, end)));
                        }
                        kws.reset(stream);
                        break;
                    }
                }
            }
            return new Detection(false, null);
        } finally {
            if (stream != null) stream.release();
            if (kws != null) kws.release();
        }
    }
}
