package nl.fiechtor.agent;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.ParcelFileDescriptor;
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor;
import java.io.*;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

// Probe-only harness. It is compiled into probe builds only via tools/probe.sh --wake-bench.
// Pipeline mode runs WakePipeline over pushed WAV files with the real KWS/VAD/speaker models.
// Personalization mode seeds real WakeStore templates and invokes WakePersonalization.evaluate.
public final class WakeBenchReceiver extends BroadcastReceiver {
    static final String ACTION = "nl.fiechtor.agent.WAKE_BENCH";

    @Override public void onReceive(Context context, Intent intent) {
        if (intent == null || !ACTION.equals(intent.getAction())) return;
        final PendingResult pending = goAsync();
        final Context app = context.getApplicationContext();
        final String mode = intent.getStringExtra("mode");
        final String jobName = intent.getStringExtra("job");
        final String outName = intent.hasExtra("out") ? intent.getStringExtra("out") : "bench-result.json";
        new Thread(() -> {
            JSONObject result = new JSONObject();
            try {
                result = run(app, mode, jobName);
            } catch (Throwable e) {
                try {
                    result.put("error", e.getClass().getSimpleName() + ": " + (e.getMessage() == null ? "" : e.getMessage()));
                    result.put("mode", mode);
                } catch (JSONException ignored) {}
            }
            writeResult(app, outName, result);
            pending.finish();
        }, "wake-bench-" + mode).start();
    }

    private static JSONObject run(Context app, String mode, String jobName) throws Exception {
        JSONObject job = new JSONObject(readText(jobFile(app, jobName)));
        ModelFiles.ensure(app);
        if ("pipeline".equals(mode)) return runPipeline(app, job);
        if ("personalization".equals(mode)) return runPersonalization(app, job);
        if ("locked".equals(mode)) return runLocked(app, job);
        throw new IllegalArgumentException("Unknown mode: " + mode);
    }

    private static File benchDir(Context app) {
        File dir = app.getExternalFilesDir("wake-bench");
        if (dir == null) dir = new File(app.getFilesDir(), "wake-bench");
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IllegalStateException("Cannot create bench dir");
        return dir;
    }

    private static File jobFile(Context app, String name) {
        File external = new File(benchDir(app), name);
        if (external.isFile()) return external;
        return new File(app.getFilesDir(), name);
    }

    private static void writeResult(Context app, String name, JSONObject result) {
        try {
            byte[] bytes = result.toString(2).getBytes(StandardCharsets.UTF_8);
            File internal = new File(app.getFilesDir(), name);
            File tmp = new File(app.getFilesDir(), name + ".tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) { out.write(bytes); }
            if (!tmp.renameTo(internal)) { internal.delete(); tmp.renameTo(internal); }
            File external = new File(benchDir(app), name);
            File extTmp = new File(benchDir(app), name + ".tmp");
            try (FileOutputStream out = new FileOutputStream(extTmp)) { out.write(bytes); }
            if (!extTmp.renameTo(external)) { external.delete(); extTmp.renameTo(external); }
        } catch (IOException | JSONException ignored) {}
    }

    private static String readText(File file) throws IOException {
        try (InputStream in = new FileInputStream(file)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) >= 0) if (n > 0) out.write(buf, 0, n);
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static short[] readWav(File file) throws IOException {
        try (WavAudioSource src = new WavAudioSource(file)) {
            ArrayList<short[]> chunks = new ArrayList<>();
            int total = 0;
            short[] buf = new short[4096];
            while (true) {
                int n = src.read(buf, 0, buf.length);
                if (n < 0) break;
                if (n == 0) continue;
                short[] copy = new short[n];
                System.arraycopy(buf, 0, copy, 0, n);
                chunks.add(copy);
                total += n;
            }
            short[] out = new short[total];
            int at = 0;
            for (short[] c : chunks) { System.arraycopy(c, 0, out, at, c.length); at += c.length; }
            return out;
        }
    }

    private static void writeWav(File file, short[] pcm) throws IOException {
        byte[] data = new byte[pcm.length * 2];
        for (int i = 0; i < pcm.length; i++) {
            data[i * 2] = (byte) (pcm[i] & 0xff);
            data[i * 2 + 1] = (byte) ((pcm[i] >> 8) & 0xff);
        }
        try (OutputStream out = new FileOutputStream(file)) {
            writeAscii(out, "RIFF"); writeLe32(out, 36 + data.length); writeAscii(out, "WAVE");
            writeAscii(out, "fmt "); writeLe32(out, 16); writeLe16(out, 1); writeLe16(out, 1);
            writeLe32(out, AudioFeatures.SAMPLE_RATE); writeLe32(out, AudioFeatures.SAMPLE_RATE * 2);
            writeLe16(out, 2); writeLe16(out, 16);
            writeAscii(out, "data"); writeLe32(out, data.length);
            out.write(data);
        }
    }

    private static void writeAscii(OutputStream out, String s) throws IOException { out.write(s.getBytes(StandardCharsets.US_ASCII)); }
    private static void writeLe16(OutputStream out, int v) throws IOException { out.write(v & 0xff); out.write((v >>> 8) & 0xff); }
    private static void writeLe32(OutputStream out, int v) throws IOException {
        out.write(v & 0xff); out.write((v >>> 8) & 0xff); out.write((v >>> 16) & 0xff); out.write((v >>> 24) & 0xff);
    }

    private static final class MapBytes implements Store.Bytes {
        final LinkedHashMap<String,String> map = new LinkedHashMap<>();
        MapBytes() {}
        MapBytes(LinkedHashMap<String,String> map) { this.map.putAll(map); }
        MapBytes copy() { return new MapBytes(map); }
        @Override public String get(String key, String def) { return map.containsKey(key) ? map.get(key) : def; }
        @Override public void commit(Map<String,String> puts, Set<String> removals) {
            for (String key : removals) map.remove(key);
            for (Map.Entry<String,String> e : puts.entrySet()) map.put(e.getKey(), e.getValue());
        }
    }

    private static Object nullable(Object value) { return value == null ? JSONObject.NULL : value; }

    private static JSONObject runPipeline(Context app, JSONObject job) throws Exception {
        File modelDir = ModelFiles.dir(app);
        Map<String,String> dict = ModelFiles.dictionary(app);
        JSONObject out = new JSONObject();
        out.put("recognizerAvailable", new AndroidHandoverSpeech(app).available());
        out.put("recognizerReason", new AndroidHandoverSpeech(app).unavailableReason());

        MapBytes baseProfile = new MapBytes();
        SpeakerProfile profile = null;
        SpeakerEmbeddingExtractor profileExtractor = null;
        JSONArray enroll = job.optJSONArray("enroll");
        if (enroll != null && enroll.length() > 0) {
            WakeStore enrolled = new WakeStore(baseProfile);
            SpeakerEmbeddingExtractor ex = SpeakerModel.create(modelDir);
            ArrayList<float[]> embeddings = new ArrayList<>();
            JSONArray sampleErrors = new JSONArray();
            try {
                for (int i = 0; i < enroll.length(); i++) {
                    String wav = enroll.getString(i);
                    short[] pcm = readWav(new File(benchDir(app), wav));
                    float[] embedding = SpeakerModel.embed(ex, pcm);
                    embeddings.add(embedding);
                    String error = enrolled.addSpeakerSample(embedding);
                    if (error != null) sampleErrors.put(error);
                }
            } finally { try { ex.release(); } catch (Throwable ignored) {} }
            profile = enrolled.speakerProfile();
            JSONObject info = new JSONObject();
            info.put("count", profile == null ? 0 : profile.count());
            info.put("ready", profile != null && profile.ready());
            info.put("dim", profile == null ? 0 : profile.dim);
            info.put("threshold", profile == null ? 0.0 : (double) profile.threshold);
            JSONArray centroidSims = new JSONArray();
            if (profile != null) for (float[] emb : embeddings) centroidSims.put((double) profile.similarityTo(emb));
            info.put("sampleSimilarityToCentroid", centroidSims);
            JSONArray pairs = new JSONArray();
            for (int i = 0; i < embeddings.size(); i++)
                for (int j = i + 1; j < embeddings.size(); j++)
                    pairs.put((double) SpeakerProfile.similarity(embeddings.get(i), embeddings.get(j)));
            info.put("pairwiseSimilarity", pairs);
            info.put("errors", sampleErrors);
            out.put("enrollment", info);
            if (profile != null) profileExtractor = SpeakerModel.create(modelDir);
        }

        JSONArray personalTakes = job.optJSONArray("personalTakes");
        JSONArray cases = job.getJSONArray("cases");
        JSONArray results = new JSONArray();
        try {
            for (int ci = 0; ci < cases.length(); ci++) {
                JSONObject c = cases.getJSONObject(ci);
                String name = c.getString("name");
                JSONObject result = new JSONObject();
                result.put("name", name);
                try {
                    String wavName = c.getString("wav");
                    File wavFile = new File(benchDir(app), wavName);
                    short[] pcm = readWav(wavFile);
                    MapBytes bytes = c.optBoolean("useProfile", false) ? baseProfile.copy() : new MapBytes();
                    WakeStore store = new WakeStore(bytes);
                    WakeStore.WakeWord word = new WakeStore.WakeWord("w1");
                    word.phrase = c.optString("phrase", "hey house");
                    word.variants = c.optBoolean("variants", true);
                    word.profileId = "profile-bench";
                    word.mode = Voice.MODE_VOICE;
                    word.speaker = c.optString("speakerPolicy", WakeStore.SPEAKER_ANYONE);
                    word.personal = c.optBoolean("personal", false);
                    store.addWakeWord(word);
                    if (word.personal && personalTakes != null) {
                        for (int i = 0; i < personalTakes.length(); i++)
                            store.addPersonalization("w1", true, readWav(new File(benchDir(app), personalTakes.getString(i))));
                    }
                    WakeStore.Settings settings = store.settings();
                    settings.vad = c.optBoolean("vad", false);
                    settings.sensitivity = c.optInt("sensitivity", 0);
                    settings.testMode = c.optBoolean("testMode", false);
                    store.saveSettings(settings);
                    String transcript = c.has("transcript") ? c.optString("transcript", "") : null;
                    WakeBenchCaptureSpeech speech = new WakeBenchCaptureSpeech(transcript);
                    WakeAudioSource source = new WavAudioSource(wavFile);
                    WakePipeline pipeline = new WakePipeline(modelDir, source, store, Collections.singletonList(word),
                        settings, dict, speech, () -> c.optBoolean("locked", false), false, Voice.DEFAULT_LANGUAGE);
                    WakePipeline.Result r = pipeline.run();
                    result.put("matched", r.matched());
                    result.put("word", nullable(r.word == null ? null : r.word.phrase));
                    result.put("command", nullable(r.command));
                    result.put("speaker", r.speaker == null ? "NOT_TRAINED" : r.speaker.name());
                    result.put("templateFallback", r.templateFallback);
                    result.put("fallback", r.fallback);
                    result.put("handoverPath", nullable(r.handoverPath));
                    result.put("lockedAtDetection", r.lockedAtDetection);
                    result.put("inferenceMs", nullable(r.inferenceMs));
                    result.put("error", nullable(r.error));
                    result.put("speechStarted", speech.last != null);
                    WakeBenchCaptureSpeech.SessionImpl session = speech.last;
                    result.put("captureSamples", session == null ? 0 : session.samples());
                    if (session != null) {
                        short[] captured = session.pcm();
                        String captureName = c.optString("capture", "capture-" + name + ".wav");
                        writeWav(new File(benchDir(app), captureName), captured);
                        result.put("captureFile", captureName);
                    }
                    if (profile != null && profileExtractor != null) {
                        float[] emb = SpeakerModel.embed(profileExtractor, pcm);
                        result.put("wholeSimilarity", emb == null ? JSONObject.NULL : (double) profile.similarityTo(emb));
                    }
                    JSONArray diags = new JSONArray();
                    List<WakeStore.Event> events = store.diagnostics();
                    for (int i = 0; i < events.size() && i < 12; i++) {
                        WakeStore.Event e = events.get(i);
                        diags.put(e.kind + ": " + e.detail);
                    }
                    result.put("diagnostics", diags);
                } catch (Throwable e) {
                    result.put("error", e.getClass().getSimpleName() + ": " + (e.getMessage() == null ? "" : e.getMessage()));
                }
                results.put(result);
            }
        } finally {
            if (profileExtractor != null) try { profileExtractor.release(); } catch (Throwable ignored) {}
        }
        out.put("cases", results);
        return out;
    }

    private static boolean keyguardLocked(Context app) {
        try {
            android.app.KeyguardManager km = (android.app.KeyguardManager) app.getSystemService(Context.KEYGUARD_SERVICE);
            if (km == null) return true;
            return km.isKeyguardLocked() || km.isDeviceLocked();
        } catch (RuntimeException e) {
            return true;
        }
    }

    private static JSONObject runLocked(Context app, JSONObject job) throws Exception {
        File modelDir = ModelFiles.dir(app);
        Map<String,String> dict = ModelFiles.dictionary(app);
        SessionManager manager = SessionManager.INSTANCE;
        if (!manager.ensureStore(app)) throw new IllegalStateException("App store could not be loaded");
        Store store = manager.store;
        manager.init(app, store, true);
        Store.Provider provider = null;
        for (Store.Provider p : store.providers) {
            if ("https://10.0.2.2:8787/v1".equals(p.base)) { provider = p; break; }
        }
        if (provider == null) provider = store.addProvider("Custom", "https://10.0.2.2:8787/v1", "dummy-secret");
        store.setDecisionModel(provider.id, "dummy-model");
        McpServers.Server server = null;
        for (McpServers.Server s : store.mcpServers) if ("homeassistant".equals(s.name)) { server = s; break; }
        if (server == null) server = store.addServer("homeassistant", "https://10.0.2.2:8787/mcp", Collections.<String,String>emptyMap());
        ArrayList<McpServers.Tool> tools = new ArrayList<>();
        tools.add(new McpServers.Tool("homeassistant__GetLiveContext", "Live context"));
        tools.add(new McpServers.Tool("intent__HassTurnOn", "Turn on"));
        tools.add(new McpServers.Tool("intent__HassTurnOff", "Turn off"));
        tools.add(new McpServers.Tool("light__HassLightSet", "Set light"));
        tools.add(new McpServers.Tool("climate__HassClimateSetTemperature", "Set climate"));
        store.setServerTools(server.id, tools);
        store.setHomeAssistantServer(server.id);
        Map<String,String> names = McpServers.engineNames(server);

        String profileName = job.getString("profileName");
        Store.Profile profile = store.findProfileByName(profileName);
        if (profile == null)
            profile = store.addProfile(profileName, Store.DEFAULT_PROMPT, provider.id, "dummy-model", "off");
        store.setRouteSimpleCommands(profile.id, true);
        store.setRouteVoice(profile.id, Store.ROUTE_SILENCE);
        store.setProfileServers(profile.id, Collections.singletonList(server.id));
        String grant = job.optString("grant", Store.GRANT_ALLOW);
        for (Map.Entry<String,String> e : names.entrySet()) {
            String raw = e.getKey();
            boolean action = raw.contains("HassTurnOn") || raw.contains("HassTurnOff")
                || raw.contains("HassLightSet") || raw.contains("HassClimateSetTemperature");
            store.setGrant(profile.id, e.getValue(),
                raw.contains("GetLiveContext") ? Store.GRANT_ALLOW : (action ? grant : Store.GRANT_ASK));
        }

        MapBytes base = new MapBytes();
        SpeakerProfile speakerProfile = null;
        JSONArray enroll = job.optJSONArray("enroll");
        if (enroll != null && enroll.length() > 0) {
            WakeStore enrolled = new WakeStore(base);
            SpeakerEmbeddingExtractor ex = SpeakerModel.create(modelDir);
            try {
                for (int i = 0; i < enroll.length(); i++) {
                    short[] pcm = readWav(new File(benchDir(app), enroll.getString(i)));
                    float[] emb = SpeakerModel.embed(ex, pcm);
                    String error = enrolled.addSpeakerSample(emb);
                    if (error != null) throw new IllegalStateException(error);
                }
            } finally { try { ex.release(); } catch (Throwable ignored) {} }
            speakerProfile = enrolled.speakerProfile();
        }
        WakeStore wakeStore = new WakeStore(base);
        WakeStore.WakeWord word = new WakeStore.WakeWord("w1");
        word.phrase = job.optString("phrase", "hey house");
        word.variants = true;
        word.profileId = profile.id;
        word.mode = Voice.MODE_VOICE;
        word.speaker = job.optString("speakerPolicy", WakeStore.SPEAKER_ANYONE);
        wakeStore.addWakeWord(word);
        WakeStore.Settings settings = wakeStore.settings();
        settings.enabled = true;
        settings.vad = job.optBoolean("vad", false);
        wakeStore.saveSettings(settings);

        File wavFile = new File(benchDir(app), job.getString("wav"));
        WakeBenchCaptureSpeech speech = new WakeBenchCaptureSpeech(job.optString("transcript", ""));
        WakePipeline pipeline = new WakePipeline(modelDir, new WavAudioSource(wavFile), wakeStore,
            Collections.singletonList(word), settings, dict, speech, () -> keyguardLocked(app), false,
            Voice.DEFAULT_LANGUAGE);
        WakePipeline.Result r = pipeline.run();
        boolean keyguard = keyguardLocked(app);
        JSONObject result = new JSONObject();
        result.put("profileId", profile.id);
        result.put("profileName", profileName);
        result.put("grant", grant);
        result.put("keyguardLocked", keyguard);
        result.put("matched", r.matched());
        result.put("command", nullable(r.command));
        result.put("speaker", r.speaker == null ? "NOT_TRAINED" : r.speaker.name());
        result.put("lockedAtDetection", r.lockedAtDetection);
        result.put("error", nullable(r.error));
        result.put("speakerProfileReady", speakerProfile != null && speakerProfile.ready());
        if (r.matched()) {
            // Real delivery: AndroidWakeSink sees the keyguard and calls SessionManager.wakeCommand.
            new AndroidWakeSink(app, wakeStore).deliver(r.word, r.command, r.speaker, r.lockedAtDetection);
            result.put("deliveredToSink", true);
        } else {
            result.put("deliveredToSink", false);
        }
        return result;
    }

    private static JSONObject runPersonalization(Context app, JSONObject job) throws Exception {
        File modelDir = ModelFiles.dir(app);
        JSONObject out = new JSONObject();
        String phrase = job.optString("phrase", "hey house");
        String id = "bench-eval-" + System.nanoTime();
        WakeStore store = WakeControl.loadStore(app);
        WakeStore.WakeWord word = new WakeStore.WakeWord(id);
        word.phrase = phrase;
        word.variants = true;
        word.profileId = "profile-bench";
        word.personal = true;
        store.addWakeWord(word);
        try {
            JSONArray positives = job.optJSONArray("positives");
            JSONArray negatives = job.optJSONArray("negatives");
            JSONArray errors = new JSONArray();
            if (positives != null) for (int i = 0; i < positives.length(); i++) {
                String error = store.addPersonalization(id, true,
                    readWav(new File(benchDir(app), positives.getString(i))));
                if (error != null) errors.put(error);
            }
            if (negatives != null) for (int i = 0; i < negatives.length(); i++) {
                String error = store.addPersonalization(id, false,
                    readWav(new File(benchDir(app), negatives.getString(i))));
                if (error != null) errors.put(error);
            }
            WakeStore.Personalization profile = store.personalization(id);
            out.put("eligible", store.personalizationEligible(id));
            out.put("positives", profile == null ? 0 : profile.positives.size());
            out.put("negatives", profile == null ? 0 : profile.negatives.size());
            out.put("bytes", profile == null ? 0 : profile.bytes());
            out.put("takeErrors", errors);

            WakePersonalization personalization = new WakePersonalization(app);
            Method evaluate = WakePersonalization.class.getDeclaredMethod("evaluate",
                String.class, boolean.class, String.class, short[].class);
            evaluate.setAccessible(true);
            JSONArray evals = new JSONArray();
            JSONArray cases = job.optJSONArray("evals");
            if (cases != null) for (int i = 0; i < cases.length(); i++) {
                JSONObject c = cases.getJSONObject(i);
                JSONObject item = new JSONObject();
                item.put("name", c.optString("name", "eval-" + i));
                try {
                    short[] pcm = readWav(new File(benchDir(app), c.getString("wav")));
                    String summary = (String) evaluate.invoke(personalization, id,
                        c.optBoolean("actualPositive", true), c.optString("speaker", "self"), pcm);
                    item.put("summary", nullable(summary));
                    item.put("lastResult", personalization.lastResultJson());
                    item.put("eval", personalization.evalJson());
                } catch (Throwable e) {
                    Throwable cause = e.getCause() == null ? e : e.getCause();
                    item.put("error", cause.getClass().getSimpleName() + ": " + (cause.getMessage() == null ? "" : cause.getMessage()));
                }
                evals.put(item);
            }
            out.put("evals", evals);
        } finally {
            store.removeWakeWord(id);
            store.clearPersonalization(id);
        }
        return out;
    }
}
