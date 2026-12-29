package nl.fiechtor.agent;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.provider.Settings;
import android.system.Os;
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor;
import java.io.*;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

// Probe-only harness. It is compiled into probe builds only via tools/probe.sh --wake-bench.
// Pipeline mode runs WakePipeline over pushed WAV files with the real KWS/VAD/speaker models.
// Personalization mode seeds real WakeStore templates and invokes WakePersonalization.evaluate.
public final class WakeBenchReceiver extends BroadcastReceiver {
    static final String ACTION = "nl.fiechtor.agent.WAKE_BENCH";

    private static volatile ScreenLatchPending screenLatchPending;

    @Override public void onReceive(Context context, Intent intent) {
        if (intent == null || !ACTION.equals(intent.getAction())) return;
        final Context app = context.getApplicationContext();
        final String mode = intent.getStringExtra("mode");
        final String jobName = intent.getStringExtra("job");
        final String outName = intent.hasExtra("out") ? intent.getStringExtra("out") : "bench-result.json";
        if ("screenlatch".equals(mode)) {
            // Return immediately so the ordered broadcast queue can deliver ACTION_SCREEN_OFF
            // to the pending guard while this setup runs.
            new Thread(() -> {
                JSONObject result = new JSONObject();
                try {
                    JSONObject job = new JSONObject(readText(jobFile(app, jobName)));
                    ModelFiles.ensure(app);
                    result = prepareScreenLatch(app, job);
                } catch (Throwable e) {
                    try {
                        result.put("error", e.getClass().getSimpleName() + ": " + (e.getMessage() == null ? "" : e.getMessage()));
                        result.put("mode", mode);
                    } catch (JSONException ignored) {}
                }
                writeResult(app, outName, result);
            }, "wake-bench-screenlatch").start();
            return;
        }
        final PendingResult pending = goAsync();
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
        if ("unlocked".equals(mode)) return runUnlocked(app, job);
        if ("overlap".equals(mode)) return runOverlap(app, job);
        if ("deadline".equals(mode)) return runDeadline(app, job);
        if ("screenlatch-check".equals(mode)) return runScreenLatchCheck(app);
        if ("timed".equals(mode)) return runTimed(app, job);
        if ("fillslots".equals(mode)) return runFillSlots(app, job);
        if ("freeslots".equals(mode)) return runFreeSlots();
        if ("queuestate".equals(mode)) return runQueueState(app, job);
        if ("followup".equals(mode)) return runFollowup(app, job);
        if ("voicelock".equals(mode)) return runVoiceLock(app);
        if ("sherpaspeech".equals(mode)) return runSherpaSpeech(app, job);
        if ("handovercycle".equals(mode)) return runHandoverCycle(app, job);
        if ("wakecycle".equals(mode)) return runWakeCycle(app, job);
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
                    // trainAfterArming: the profile is stored only once the pipeline reads audio.
                    final boolean late = c.optBoolean("trainAfterArming", false);
                    final MapBytes bytes = c.optBoolean("useProfile", false) && !late ? baseProfile.copy() : new MapBytes();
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
                    final WakeAudioSource wav = new WavAudioSource(wavFile);
                    WakeAudioSource source = !late ? wav : new WakeAudioSource() {
                        @Override public int read(short[] out, int offset, int count) throws IOException {
                            bytes.map.putAll(baseProfile.map);
                            return wav.read(out, offset, count);
                        }
                        @Override public void close() { wav.close(); }
                    };
                    WakePipeline pipeline = new WakePipeline(modelDir, source, store, Collections.singletonList(word),
                        settings, dict, speech, () -> c.optBoolean("locked", false), false, Voice.DEFAULT_LANGUAGE);
                    long started = android.os.SystemClock.elapsedRealtime();
                    WakePipeline.Result r = pipeline.run();
                    result.put("runMs", android.os.SystemClock.elapsedRealtime() - started);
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

    // Runs the real pipeline and real sink while the phone is unlocked, so the command must take
    // the normal MainActivity launch/route/LLM path rather than the restricted headless path.
    private static JSONObject runUnlocked(Context app, JSONObject job) throws Exception {
        File modelDir = ModelFiles.dir(app);
        Map<String,String> dict = ModelFiles.dictionary(app);
        Setup setup = setup(app, job.optString("profileName", "WakeUnlocked"),
            job.optString("grant", Store.GRANT_ALLOW));
        Store.Profile profile = setup.profile;
        setup.store.setRouteSimpleCommands(profile.id, job.optBoolean("routing", true));
        MapBytes base = new MapBytes();
        SpeakerProfile speakerProfile = enrollSpeaker(app, job.optJSONArray("enroll"), base);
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
        boolean lockedNow = keyguardLocked(app);
        WakeDeliveryPolicy.Action action = WakeDeliveryPolicy.action(r.lockedAtDetection, lockedNow, r.command);
        JSONObject result = new JSONObject();
        result.put("profileId", profile.id);
        result.put("profileName", profile.name);
        result.put("matched", r.matched());
        result.put("command", nullable(r.command));
        result.put("speaker", r.speaker == null ? "NOT_TRAINED" : r.speaker.name());
        result.put("speakerProfileReady", speakerProfile != null && speakerProfile.ready());
        result.put("lockedAtDetection", r.lockedAtDetection);
        result.put("lockedNow", lockedNow);
        result.put("action", action == null ? null : action.name());
        result.put("overlay", Settings.canDrawOverlays(app));
        result.put("error", nullable(r.error));
        if (r.matched() && action == WakeDeliveryPolicy.Action.LAUNCH) {
            new AndroidWakeSink(app, wakeStore).deliver(r.word, r.command, r.speaker, r.lockedAtDetection);
            result.put("deliveredToSink", true);
        } else {
            result.put("deliveredToSink", false);
        }
        return result;
    }

    // Starts two restricted commands back to back. The first owns a restricted runtime; the
    // second must be refused busy before it opens another runtime or reaches decisions/MCP.
    private static JSONObject runOverlap(Context app, JSONObject job) throws Exception {
        Setup first = setup(app, job.optString("profileA", "WakeOverlapOn"), Store.GRANT_ALLOW);
        Setup second = setup(app, job.optString("profileB", "WakeOverlapOff"), Store.GRANT_ALLOW);
        final SessionManager manager = first.manager;
        final WakeGuard.Facts facts = new WakeGuard.Facts(true, WakeGuard.Speaker.MATCH,
            manager::phoneLockedNow);
        final WakeGuard.Start[] starts = new WakeGuard.Start[2];
        onMain(() -> {
            starts[0] = manager.wakeCommand(app, first.profile.id, job.optString("first", "turn on the kitchen light"), facts);
            starts[1] = manager.wakeCommand(app, second.profile.id, job.optString("second", "turn off the kitchen light"), facts);
            return null;
        });
        JSONObject out = new JSONObject();
        out.put("lockedNow", keyguardLocked(app));
        out.put("profileA", first.profile.id);
        out.put("profileB", second.profile.id);
        out.put("firstName", first.profile.name);
        out.put("secondName", second.profile.name);
        out.put("firstRestricted", starts[0] != null && starts[0].restricted());
        out.put("secondRestricted", starts[1] != null && starts[1].restricted());
        out.put("firstUtterance", job.optString("first", "turn on the kitchen light"));
        out.put("secondUtterance", job.optString("second", "turn off the kitchen light"));
        return out;
    }

    // Opens a restricted runtime and suspends its engine child before the gate can report ready.
    // The restricted deadline must refuse the queued command as engine_not_ready.
    private static JSONObject runDeadline(Context app, JSONObject job) throws Exception {
        Setup setup = setup(app, job.optString("profileName", "WakeDeadline"), Store.GRANT_ALLOW);
        final SessionManager manager = setup.manager;
        final Store.Profile profile = setup.profile;
        final WakeGuard.Session guard = WakeGuard.begin(new WakeGuard.Facts(true,
            WakeGuard.Speaker.MATCH, manager::phoneLockedNow)).session();
        final SessionRuntime[] holder = new SessionRuntime[1];
        final ArrayList<Integer> stopped = new ArrayList<>();
        final long started = System.currentTimeMillis();
        onMain(() -> {
            SessionRuntime runtime = manager.openRestricted(profile.id);
            holder[0] = runtime;
            if (runtime != null) {
                stopped.addAll(suspendEngine(runtime));
                runtime.routeSpokenRestricted(job.optString("utterance", "turn on the kitchen light"), guard);
            }
            return null;
        });
        SessionRuntime runtime = holder[0];
        if (runtime == null) throw new IllegalStateException("Could not open restricted runtime");
        long waitMs = WakeGuard.RESTRICTED_START_DEADLINE_MS + 3500L;
        Thread.sleep(waitMs);
        resumeStopped(stopped);
        JSONObject out = new JSONObject();
        out.put("profileId", profile.id);
        out.put("profileName", profile.name);
        out.put("deadlineMs", WakeGuard.RESTRICTED_START_DEADLINE_MS);
        out.put("waitedMs", System.currentTimeMillis() - started);
        out.put("stoppedPids", stopped.size());
        out.put("ready", runtime.ready);
        out.put("closed", runtime.closed);
        out.put("status", runtime.status);
        return out;
    }

    private static List<Integer> readChildren(int pid) {
        ArrayList<Integer> out = new ArrayList<>();
        try {
            String text = readText(new File("/proc/" + pid + "/task/" + pid + "/children")).trim();
            if (text.isEmpty()) return out;
            for (String token : text.split("\\s+")) {
                try {
                    int child = Integer.parseInt(token);
                    if (child > 0) out.add(child);
                } catch (NumberFormatException ignored) {}
            }
        } catch (Exception ignored) {}
        return out;
    }

    private static int processPid(Process process) {
        if (process == null) return -1;
        try {
            java.lang.reflect.Field field = process.getClass().getDeclaredField("pid");
            field.setAccessible(true);
            return field.getInt(process);
        } catch (Throwable ignored) {
            try {
                Method method = process.getClass().getMethod("pid");
                Object value = method.invoke(process);
                return value instanceof Number ? ((Number) value).intValue() : -1;
            } catch (Throwable ignoredAgain) { return -1; }
        }
    }

    private static List<Integer> suspendEngine(SessionRuntime runtime) {
        ArrayList<Integer> stopped = new ArrayList<>();
        long deadline = System.currentTimeMillis() + 3000L;
        while (System.currentTimeMillis() < deadline) {
            LinkedHashSet<Integer> pids = new LinkedHashSet<>();
            try {
                java.lang.reflect.Field ef = SessionRuntime.class.getDeclaredField("engine");
                ef.setAccessible(true);
                Object engine = ef.get(runtime);
                if (engine != null) {
                    java.lang.reflect.Field pf = engine.getClass().getDeclaredField("process");
                    pf.setAccessible(true);
                    Object process = pf.get(engine);
                    if (process instanceof Process) {
                        int pid = processPid((Process) process);
                        if (pid > 0) pids.add(pid);
                    }
                }
            } catch (Throwable ignored) {}
            if (pids.isEmpty()) {
                ArrayDeque<Integer> queue = new ArrayDeque<>();
                queue.add(android.os.Process.myPid());
                while (!queue.isEmpty()) {
                    int parent = queue.poll();
                    for (int child : readChildren(parent)) {
                        if (pids.add(child)) queue.add(child);
                    }
                }
            }
            if (!pids.isEmpty()) {
                for (int pid : pids) {
                    try { Os.kill(pid, 19); stopped.add(pid); } catch (Throwable ignored) {}
                }
                if (!stopped.isEmpty()) return stopped;
            }
            try { Thread.sleep(2); } catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
        }
        return stopped;
    }

    private static void resumeStopped(List<Integer> pids) {
        for (int pid : pids) {
            try { Os.kill(pid, 18); } catch (Throwable ignored) {}
        }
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

    private static final class Setup {
        final SessionManager manager;
        final Store store;
        final Store.Provider provider;
        final McpServers.Server server;
        final Store.Profile profile;
        final Map<String,String> names;
        Setup(SessionManager manager, Store store, Store.Provider provider, McpServers.Server server,
                Store.Profile profile, Map<String,String> names) {
            this.manager = manager; this.store = store; this.provider = provider;
            this.server = server; this.profile = profile; this.names = names;
        }
    }

    private static Setup setup(Context app, String profileName, String grant) throws Exception {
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
        store.setExtractionModel(provider.id, "dummy-model");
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

        Store.Profile profile = store.findProfileByName(profileName);
        if (profile == null)
            profile = store.addProfile(profileName, Store.DEFAULT_PROMPT, provider.id, "dummy-model", "off");
        store.setRouteSimpleCommands(profile.id, true);
        store.setRouteVoice(profile.id, Store.ROUTE_SILENCE);
        store.setProfileServers(profile.id, Collections.singletonList(server.id));
        for (Map.Entry<String,String> e : names.entrySet()) {
            String raw = e.getKey();
            boolean action = raw.contains("HassTurnOn") || raw.contains("HassTurnOff")
                || raw.contains("HassLightSet") || raw.contains("HassClimateSetTemperature");
            store.setGrant(profile.id, e.getValue(),
                raw.contains("GetLiveContext") ? Store.GRANT_ALLOW : (action ? grant : Store.GRANT_ASK));
        }
        return new Setup(manager, store, provider, server, profile, names);
    }

    private static SpeakerProfile enrollSpeaker(Context app, JSONArray enroll, MapBytes base) throws Exception {
        if (enroll == null || enroll.length() == 0) return null;
        WakeStore enrolled = new WakeStore(base);
        SpeakerEmbeddingExtractor ex = SpeakerModel.create(ModelFiles.dir(app));
        try {
            for (int i = 0; i < enroll.length(); i++) {
                short[] pcm = readWav(new File(benchDir(app), enroll.getString(i)));
                float[] embedding = SpeakerModel.embed(ex, pcm);
                String error = enrolled.addSpeakerSample(embedding);
                if (error != null) throw new IllegalStateException(error);
            }
        } finally { try { ex.release(); } catch (Throwable ignored) {} }
        return enrolled.speakerProfile();
    }

    private static WakeStore.Settings wakeSettings(WakeStore store, WakeStore.WakeWord word, JSONObject job,
            String speakerPolicy) throws Exception {
        word.phrase = job.optString("phrase", "hey house");
        word.variants = true;
        word.profileId = "profile-bench";
        word.mode = Voice.MODE_VOICE;
        word.speaker = speakerPolicy;
        WakeStore.Settings settings = store.settings();
        settings.enabled = true;
        settings.vad = job.optBoolean("vad", false);
        store.saveSettings(settings);
        return settings;
    }

    private static void writeText(File file, String text) throws IOException {
        try (OutputStream out = new FileOutputStream(file)) { out.write(text.getBytes(StandardCharsets.UTF_8)); }
    }

    private static String dataRelative(Context app, File file) {
        String root = app.getDataDir().getAbsolutePath();
        String path = file.getAbsolutePath();
        return path.startsWith(root + File.separator) ? path.substring(root.length() + 1) : path;
    }

    // A saved Pi session with history and a todo result, used to prove restricted wake commands
    // start no session, restore no todos and leave every session file byte-identical.
    private static String ensureSavedSessionFixture(Context app, String profileId) throws Exception {
        File profile = new File(new File(app.getFilesDir(), "profiles"), Engine.safeId(profileId));
        File sessions = new File(profile, "sessions");
        String name = "2026-12-26T15-00-00-000Z_saved-wake-fixture.jsonl";
        File file = new File(sessions, name);
        if (!file.isFile()) {
            String cwd = new File(profile, "workspace").getAbsolutePath();
            String ts = "2026-12-26T15:00:00.000Z";
            long t = 1798297200000L;
            String text = "{\"type\":\"session\",\"version\":3,\"id\":\"saved-wake-fixture\",\"timestamp\":\"" + ts
                + "\",\"cwd\":\"" + cwd.replace("\\", "\\\\").replace("\"", "\\\"") + "\"}\n"
                + "{\"type\":\"message\",\"id\":\"m1\",\"parentId\":null,\"timestamp\":\"" + ts
                + "\",\"message\":{\"role\":\"user\",\"content\":[{\"type\":\"text\",\"text\":\"Remember the saved fixture task.\"}],\"timestamp\":"
                + t + "}}\n"
                + "{\"type\":\"message\",\"id\":\"m2\",\"parentId\":\"m1\",\"timestamp\":\"" + ts
                + "\",\"message\":{\"role\":\"assistant\",\"content\":[{\"type\":\"text\",\"text\":\"I saved the fixture task.\"}],\"timestamp\":"
                + t + "}}\n"
                + "{\"type\":\"message\",\"id\":\"m3\",\"parentId\":\"m2\",\"timestamp\":\"" + ts
                + "\",\"message\":{\"role\":\"toolResult\",\"toolCallId\":\"call_todo_1\",\"toolName\":\"todo\","
                + "\"content\":[{\"type\":\"text\",\"text\":\"Added #1: Existing saved task\"}],"
                + "\"details\":{\"action\":\"create\",\"tasks\":[{\"id\":1,\"subject\":\"Existing saved task\",\"status\":\"pending\"}],\"nextId\":2},\"timestamp\":"
                + t + "}}\n";
            AtomicFiles.write(file, text);
        }
        File indexFile = new File(sessions, ".index");
        if (!indexFile.isFile()) {
            SessionIndex index = new SessionIndex();
            index.touch(name, "Saved wake fixture", 1798297200000L);
            index.save(indexFile);
        }
        return dataRelative(app, file);
    }

    private static JSONObject runLocked(Context app, JSONObject job) throws Exception {
        File modelDir = ModelFiles.dir(app);
        Map<String,String> dict = ModelFiles.dictionary(app);
        String profileName = job.getString("profileName");
        String grant = job.optString("grant", Store.GRANT_ALLOW);
        Setup setup = setup(app, profileName, grant);
        SessionManager manager = setup.manager;
        Store.Profile profile = setup.profile;

        String savedSessionRel = null;
        int savedTodoCount = 0;
        String savedTodoFirst = "";
        if (job.optBoolean("savedSession", false)) {
            savedSessionRel = ensureSavedSessionFixture(app, profile.id);
            List<Todos.Task> tasks = SessionReader.lastTodoTasks(new File(app.getDataDir(), savedSessionRel));
            savedTodoCount = tasks.size();
            if (!tasks.isEmpty()) savedTodoFirst = tasks.get(0).subject == null ? "" : tasks.get(0).subject;
        }
        if (job.optBoolean("setupOnly", false)) {
            JSONObject result = new JSONObject();
            result.put("profileId", profile.id);
            result.put("profileName", profileName);
            result.put("grant", grant);
            result.put("savedSessionPath", nullable(savedSessionRel));
            result.put("savedTodoCount", savedTodoCount);
            result.put("savedTodoFirst", savedTodoFirst);
            return result;
        }

        MapBytes base = new MapBytes();
        SpeakerProfile speakerProfile = enrollSpeaker(app, job.optJSONArray("enroll"), base);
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
        result.put("savedSessionPath", nullable(savedSessionRel));
        result.put("savedTodoCount", savedTodoCount);
        result.put("savedTodoFirst", savedTodoFirst);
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

    private static <T> T onMain(Callable<T> task) throws Exception {
        if (Looper.myLooper() == Looper.getMainLooper()) return task.call();
        final AtomicReference<T> value = new AtomicReference<>();
        final AtomicReference<Throwable> error = new AtomicReference<>();
        final CountDownLatch latch = new CountDownLatch(1);
        new android.os.Handler(Looper.getMainLooper()).post(() -> {
            try { value.set(task.call()); }
            catch (Throwable e) { error.set(e); }
            finally { latch.countDown(); }
        });
        if (!latch.await(15, TimeUnit.SECONDS)) throw new IllegalStateException("Main thread task timed out");
        if (error.get() != null) throw new RuntimeException(error.get());
        return value.get();
    }

    // A wake command detected while unlocked is held as a pending guard while the engine starts.
    // The script turns the screen off and unlocks again before sending screenlatch-check; the
    // screen-off broadcast must have latched that existing guard even though the phone is unlocked
    // at delivery. Setup returns immediately so the broadcast queue is not held across screen-off.
    private static final class ScreenLatchPending {
        final Store.Profile profile;
        final String command;
        final WakeGuard.Session pending;
        final String speaker;
        final boolean matched;
        final boolean speakerProfileReady;
        final boolean lockedAtDetection;
        final boolean restrictedBefore;
        final String error;
        ScreenLatchPending(Store.Profile profile, String command, WakeGuard.Session pending,
                String speaker, boolean matched, boolean speakerProfileReady,
                boolean lockedAtDetection, boolean restrictedBefore, String error) {
            this.profile = profile; this.command = command; this.pending = pending;
            this.speaker = speaker; this.matched = matched;
            this.speakerProfileReady = speakerProfileReady;
            this.lockedAtDetection = lockedAtDetection;
            this.restrictedBefore = restrictedBefore; this.error = error;
        }
    }

    private static JSONObject prepareScreenLatch(Context app, JSONObject job) throws Exception {
        File modelDir = ModelFiles.dir(app);
        Map<String,String> dict = ModelFiles.dictionary(app);
        Setup setup = setup(app, job.optString("profileName", "WakeScreenPending"),
            job.optString("grant", Store.GRANT_ASK));
        SessionManager manager = setup.manager;
        Store.Profile profile = setup.profile;
        MapBytes base = new MapBytes();
        SpeakerProfile speakerProfile = enrollSpeaker(app, job.optJSONArray("enroll"), base);
        WakeStore wakeStore = new WakeStore(base);
        WakeStore.WakeWord word = new WakeStore.WakeWord("w1");
        WakeStore.Settings settings = wakeSettings(wakeStore, word, job, WakeStore.SPEAKER_ANYONE);
        wakeStore.addWakeWord(word);
        File wavFile = new File(benchDir(app), job.getString("wav"));
        String transcript = job.optString("transcript", "hey house turn on the kitchen light");
        WakeBenchCaptureSpeech speech = new WakeBenchCaptureSpeech(transcript);
        WakePipeline pipeline = new WakePipeline(modelDir, new WavAudioSource(wavFile), wakeStore,
            Collections.singletonList(word), settings, dict, speech, () -> keyguardLocked(app), false,
            Voice.DEFAULT_LANGUAGE);
        WakePipeline.Result r = pipeline.run();
        String command = r.command != null ? r.command : job.optString("utterance", "turn on the kitchen light");
        WakeGuard.Speaker guardSpeaker = WakeDeliveryPolicy.guardSpeaker(r.speaker);
        WakeGuard.Start start = WakeGuard.begin(new WakeGuard.Facts(r.lockedAtDetection, guardSpeaker,
            SessionManager.INSTANCE::phoneLockedNow));
        WakeGuard.Session pending = start.session();
        boolean restrictedBefore = pending.restricted();
        String speaker = r.speaker == null ? "NOT_TRAINED" : r.speaker.name();
        boolean ready = speakerProfile != null && speakerProfile.ready();
        screenLatchPending = new ScreenLatchPending(profile, command, pending, speaker, r.matched(), ready,
            r.lockedAtDetection, restrictedBefore, r.error);
        JSONObject out = new JSONObject();
        out.put("profileId", profile.id);
        out.put("profileName", profile.name);
        out.put("matched", r.matched());
        out.put("command", command);
        out.put("speaker", speaker);
        out.put("speakerProfileReady", ready);
        out.put("lockedAtDetection", r.lockedAtDetection);
        out.put("restrictedBefore", restrictedBefore);
        out.put("error", nullable(r.error));
        return out;
    }

    private static JSONObject runScreenLatchCheck(Context app) throws Exception {
        ScreenLatchPending p = screenLatchPending;
        if (p == null) throw new IllegalStateException("No pending screen-latch command");
        boolean released = true;
        boolean lockedAtDelivery = keyguardLocked(app);
        boolean restrictedAtDelivery = p.pending.restricted();
        JSONObject out = new JSONObject();
        out.put("profileId", p.profile.id);
        out.put("profileName", p.profile.name);
        out.put("matched", p.matched);
        out.put("command", p.command);
        out.put("speaker", p.speaker);
        out.put("speakerProfileReady", p.speakerProfileReady);
        out.put("lockedAtDetection", p.lockedAtDetection);
        out.put("restrictedBefore", p.restrictedBefore);
        out.put("error", nullable(p.error));
        out.put("released", released);
        out.put("keyguardLockedAtDelivery", lockedAtDelivery);
        out.put("restrictedAfterScreenOff", restrictedAtDelivery);
        out.put("delivered", false);
        if (released && restrictedAtDelivery) {
            final SessionRuntime[] holder = new SessionRuntime[1];
            onMain(() -> { holder[0] = SessionManager.INSTANCE.openRestricted(p.profile.id); return null; });
            SessionRuntime runtime = holder[0];
            out.put("openedRestrictedRuntime", runtime != null);
            if (runtime != null) {
                final WakeGuard.Session pending = p.pending;
                onMain(() -> { runtime.routeSpokenRestricted(p.command, pending); return null; });
                out.put("delivered", true);
            }
        }
        screenLatchPending = null;
        return out;
    }

    // Schedules a real one-off timed command through the routed spoken path, answers its
    // confirmation while unlocked, and returns the armed entry so the script can lock the phone
    // before the alarm fires through TimedCommandService.
    private static JSONObject runTimed(Context app, JSONObject job) throws Exception {
        Setup setup = setup(app, job.optString("profileName", "WakeTimed"), Store.GRANT_ASK);
        SessionManager manager = setup.manager;
        Store.Profile profile = setup.profile;
        if (!manager.canScheduleExactAlarms()) throw new IllegalStateException("Exact alarm access is missing");
        final String utterance = job.optString("utterance", "turn on the kitchen light in 20 seconds");
        SessionRuntime runtime = onMain(() -> manager.openForProfile(profile.id));
        if (runtime == null) throw new IllegalStateException("Could not open the timed profile runtime");
        long readyDeadline = System.currentTimeMillis() + 30000L;
        while (System.currentTimeMillis() < readyDeadline) {
            if (onMain(() -> runtime.closed || (runtime.ready && runtime.historyLoaded))) break;
            Thread.sleep(100);
        }
        if (onMain(() -> runtime.closed)) throw new IllegalStateException("Timed runtime closed while starting");
        if (!onMain(() -> runtime.ready && runtime.historyLoaded)) throw new IllegalStateException("Timed runtime did not become ready");
        onMain(() -> { runtime.routeSpoken(utterance, false, null); return null; });

        long confirmDeadline = System.currentTimeMillis() + 15000L;
        while (System.currentTimeMillis() < confirmDeadline) {
            if (onMain(runtime.confirmations::hasPending)) break;
            Thread.sleep(100);
        }
        JSONObject pending = onMain(() -> {
            Confirmations.Request request = runtime.confirmations.pending();
            if (request == null) return null;
            JSONObject p = new JSONObject();
            p.put("tool", request.tool);
            p.put("note", request.note);
            p.put("routed", request.routed);
            runtime.confirmations.allowOnce();
            return p;
        });
        if (pending == null) throw new IllegalStateException("Timed route did not ask for confirmation");

        TimedCommands.Entry entry = null;
        long scheduleDeadline = System.currentTimeMillis() + 10000L;
        while (System.currentTimeMillis() < scheduleDeadline) {
            for (TimedCommands.Entry e : manager.timed.entries()) {
                if (utterance.equals(e.utterance) && e.askConfirmed && !e.restricted) { entry = e; break; }
            }
            if (entry != null) break;
            Thread.sleep(100);
        }
        if (entry == null) throw new IllegalStateException("Timed entry was not scheduled");
        JSONObject out = new JSONObject();
        out.put("profileId", profile.id);
        out.put("profileName", profile.name);
        out.put("utterance", utterance);
        out.put("pending", pending);
        out.put("entryId", entry.id);
        out.put("dueAt", entry.dueAt);
        out.put("serverNow", System.currentTimeMillis());
        out.put("askConfirmed", entry.askConfirmed);
        out.put("restricted", entry.restricted);
        out.put("tool", entry.tool);
        out.put("engineTool", entry.engineTool);
        out.put("canScheduleExact", manager.canScheduleExactAlarms());
        return out;
    }

    private static SessionRuntime openReady(SessionManager manager, String profileId) throws Exception {
        final SessionRuntime runtime = onMain(() -> manager.openNew(profileId));
        if (runtime == null) throw new IllegalStateException("Could not open a session");
        long deadline = System.currentTimeMillis() + 40000L;
        while (System.currentTimeMillis() < deadline) {
            if (onMain(() -> runtime.closed || (runtime.ready && runtime.historyLoaded))) break;
            Thread.sleep(100);
        }
        if (!onMain(() -> !runtime.closed && runtime.ready && runtime.historyLoaded))
            throw new IllegalStateException("Session did not become ready");
        return runtime;
    }

    private static final ArrayList<SessionRuntime> slots = new ArrayList<>();

    // Three sessions with a long reply, so the next prompt has to wait for a free slot.
    private static JSONObject runFillSlots(Context app, JSONObject job) throws Exception {
        slots.clear();
        int running = 0;
        for (int i = 0; i < RunQueue.MAX_RUNNING; i++) {
            Setup setup = setup(app, "WakeSlot" + i, Store.GRANT_ALLOW);
            final SessionRuntime runtime = openReady(setup.manager, setup.profile.id);
            slots.add(runtime);
            if (!onMain(() -> setup.manager.submitPrompt(runtime, "slow 300")) && onMain(() -> runtime.running)) running++;
        }
        JSONObject out = new JSONObject();
        out.put("running", running);
        return out;
    }

    private static JSONObject runFreeSlots() throws Exception {
        for (SessionRuntime runtime : slots) onMain(() -> { SessionManager.INSTANCE.stop(runtime); return null; });
        slots.clear();
        JSONObject out = new JSONObject();
        out.put("freed", true);
        return out;
    }

    private static JSONObject runQueueState(Context app, JSONObject job) throws Exception {
        final MainActivity activity = SessionManager.INSTANCE.activity;
        long deadline = System.currentTimeMillis() + job.optLong("waitMs", 0);
        boolean queued;
        do {
            queued = onMain(() -> {
                SessionRuntime r = activity == null ? null : currentRuntime(activity);
                return r != null && r.queued && job.getString("profileName").equals(r.profileName);
            });
            if (!queued) Thread.sleep(200);
        } while (!queued && System.currentTimeMillis() < deadline);
        JSONObject out = new JSONObject();
        out.put("queued", queued);
        out.put("lockedNow", keyguardLocked(app));
        return out;
    }

    private static Object field(Object target, String name) throws Exception {
        java.lang.reflect.Field f = target.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(target);
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        java.lang.reflect.Field f = target.getClass().getDeclaredField(name);
        f.setAccessible(true);
        f.set(target, value);
    }

    private static SessionRuntime currentRuntime(MainActivity activity) throws Exception {
        return ((VoiceController.Host) field(field(activity, "voice"), "host")).currentRuntime();
    }

    // Commands in the open session (another one closes when idle): a follow-up gets the command before it, a restricted one does not.
    private static JSONObject runFollowup(Context app, JSONObject job) throws Exception {
        final SessionManager manager = SessionManager.INSTANCE;
        final SessionRuntime runtime = manager.activity == null ? null : onMain(() -> currentRuntime(manager.activity));
        if (runtime == null || runtime.closed || !runtime.ready) throw new IllegalStateException("No open session");
        manager.store.setRouteSimpleCommands(runtime.profileId, true);
        JSONArray said = job.getJSONArray("utterances");
        for (int i = 0; i < said.length(); i++) {
            final String utterance = said.getString(i);
            final WakeGuard.Session guard = WakeGuard.begin(new WakeGuard.Facts(false, WakeGuard.Speaker.MATCH,
                manager::phoneLockedNow)).session();
            if (guard.restricted()) throw new IllegalStateException("The phone is locked");
            if (i == said.length() - 1) guard.latch();
            onMain(() -> { runtime.routeSpoken(utterance, false, guard); return null; });
            long deadline = System.currentTimeMillis() + 20000L;
            while (System.currentTimeMillis() < deadline && onMain(runtime::hasRoutedWork)) Thread.sleep(100);
        }
        JSONObject out = new JSONObject();
        out.put("finished", onMain(() -> !runtime.hasRoutedWork()));
        // Leaves the session with a reply for the voice check to read.
        onMain(() -> manager.submitPrompt(runtime, "hello"));
        long replyDeadline = System.currentTimeMillis() + 20000L;
        while (System.currentTimeMillis() < replyDeadline && onMain(() -> runtime.running)) Thread.sleep(100);
        return out;
    }

    private static final class FakeInput implements VoiceIO.Input {
        boolean available = true;
        int starts;
        public boolean available() { return available; }
        public void start(String language, Listener listener) { starts++; }
        public void stop() {}
        public void destroy() {}
        public void checkModel(String language, ModelCallback callback) { callback.status(MODEL_READY, ""); }
        public void requestModel(String language, ModelCallback callback) {}
    }

    private static final class FakeOutput implements VoiceIO.Output {
        final JSONArray spoken = new JSONArray();
        public void init() {}
        public boolean ready() { return true; }
        public void setEngine(String engine) {}
        public void setLanguageVoice(String language, String voiceName) {}
        public void speak(String text, VoiceIO.Input.SpeakDone done) { spoken.put(text); }
        public void chime(VoiceIO.Input.SpeakDone done) { spoken.put("(chime)"); }
        public void stop() {}
        public void shutdown() {}
        public float level() { return -1f; }
        public List<String> voices(String language) { return Collections.emptyList(); }
        public List<String[]> engines() { return Collections.emptyList(); }
    }

    // The real VoiceController with the open activity's own host and the real lock state; only the
    // recognizer and speaker are fakes that count what would be heard. It is never told that the
    // activity left, so silence can come only from the lock.
    private static JSONObject runVoiceLock(Context app) throws Exception {
        final MainActivity activity = SessionManager.INSTANCE.activity;
        if (activity == null) throw new IllegalStateException("No open activity");
        return onMain(() -> {
            VoiceController.Host host = (VoiceController.Host) field(field(activity, "voice"), "host");
            SessionRuntime runtime = host.currentRuntime();
            if (runtime == null) throw new IllegalStateException("No open session");
            SessionManager.INSTANCE.store.setRouteVoice(host.currentProfile().id, Store.ROUTE_SPEAK);
            FakeInput input = new FakeInput();
            FakeOutput output = new FakeOutput();
            VoiceController voice = new VoiceController(activity, host);
            ((VoiceIO.Output) field(voice, "output")).shutdown();
            setField(voice, "input", input);
            setField(voice, "output", output);
            JSONObject out = new JSONObject();
            out.put("lockedNow", keyguardLocked(app));
            out.put("reply", runtime.chat.lastReplyText());
            boolean spokenRun = runtime.lastRunSpoken;
            try {
                voice.openBar();
                out.put("listens", input.starts);
                voice.close();
                input.available = false;
                voice.openBar();
                runtime.lastRunSpoken = true;
                voice.onRunFinished(runtime);
                out.put("replySpoken", output.spoken.length());
                voice.close();
                voice.openBar();
                voice.onRoutedFinished(runtime, "Bench routed result", true);
                out.put("allSpoken", output.spoken.length());
                out.put("spoken", output.spoken);
            } finally {
                runtime.lastRunSpoken = spokenRun;
                voice.close();
                voice.destroy();
                SessionManager.INSTANCE.store.setRouteVoice(host.currentProfile().id, Store.ROUTE_SILENCE);
            }
            return out;
        });
    }

    // Probe-only check of the fed-audio sherpa-onnx recognizer (the same stream used for wake hand-over
    // and the locked path), so the emulator can be checked with a pushed WAV instead of a microphone.
    private static JSONObject runSherpaSpeech(Context app, JSONObject job) throws Exception {
        JSONObject out = new JSONObject();
        String wavName = job.getString("wav");
        File wavFile = new File(benchDir(app), wavName);
        short[] pcm = readWav(wavFile);
        long factoryStarted = android.os.SystemClock.elapsedRealtime();
        WakeSpeech.Factory speech = SpeechInputs.handover(app, Store.RECOGNITION_SHERPA);
        try {
            out.put("factoryMs", android.os.SystemClock.elapsedRealtime() - factoryStarted);
            out.put("available", speech.available());
            out.put("reason", speech.unavailableReason());
            out.put("modelInstalled", SherpaModelManager.installed(app));
            out.put("summary", SherpaModelManager.summary(app));
            out.put("samples", pcm.length);
            long waitMs = job.optLong("waitMs", 0);
            if (waitMs > 0) Thread.sleep(waitMs);
            if (!speech.available()) {
                out.put("loadMs", speech instanceof SherpaHandoverSpeech ? ((SherpaHandoverSpeech) speech).loadMs() : -1);
                return out;
            }
            final CountDownLatch done = new CountDownLatch(1);
            final JSONArray partials = new JSONArray();
            final AtomicReference<String> result = new AtomicReference<>();
            final AtomicReference<String> error = new AtomicReference<>();
            final boolean[] ended = {false};
            long startAt = android.os.SystemClock.elapsedRealtime();
            WakeSpeech.Session session = speech.start(Voice.DEFAULT_LANGUAGE, new WakeSpeech.Listener() {
                public void onPartial(String text) { partials.put(text); }
                public void onResult(String text) { result.set(text); done.countDown(); }
                public void onError(int code, String message) { error.set(message); done.countDown(); }
                public void onEndOfSpeech() { ended[0] = true; }
            });
            out.put("started", session != null);
            out.put("startMs", android.os.SystemClock.elapsedRealtime() - startAt);
            if (session == null) return out;
            long started = android.os.SystemClock.elapsedRealtime();
            int chunk = Math.max(1, job.optInt("chunk", 512));
            for (int off = 0; off < pcm.length; off += chunk) {
                int count = Math.min(chunk, pcm.length - off);
                session.feed(pcm, off, count);
            }
            session.finish();
            out.put("waited", done.await(30, TimeUnit.SECONDS));
            out.put("runMs", android.os.SystemClock.elapsedRealtime() - started);
            out.put("loadMs", speech instanceof SherpaHandoverSpeech ? ((SherpaHandoverSpeech) speech).loadMs() : -1);
            session.cancel();
            out.put("result", nullable(result.get()));
            out.put("error", nullable(error.get()));
            out.put("ended", ended[0]);
            out.put("partials", partials);
            return out;
        } finally {
            try { speech.close(); } catch (Throwable ignored) {}
        }
    }

    // Probe-only check that a sherpa hand-over factory releases its preloaded recognizer when a
    // capture/listen ends without a session, including while the model is still loading.
    private static JSONObject runHandoverCycle(Context app, JSONObject job) throws Exception {
        JSONObject out = new JSONObject();
        int cycles = Math.max(1, job.optInt("cycles", 5));
        long waitMs = job.optLong("waitMs", 1200);
        long started = android.os.SystemClock.elapsedRealtime();
        for (int i = 0; i < cycles; i++) {
            WakeSpeech.Factory speech = SpeechInputs.handover(app, Store.RECOGNITION_SHERPA);
            try {
                if (waitMs > 0) Thread.sleep(waitMs);
            } finally {
                speech.close();
            }
        }
        out.put("cycles", cycles);
        out.put("waitMs", waitMs);
        out.put("elapsedMs", android.os.SystemClock.elapsedRealtime() - started);
        return out;
    }

    // Probe-only start/stop of the real wake service so the emulator can measure repeated
    // listening cycles and the memory held while sherpa-onnx wake listening stays on.
    private static JSONObject runWakeCycle(Context app, JSONObject job) throws Exception {
        JSONObject out = new JSONObject();
        String action = job.optString("action", "status");
        if ("setup".equals(action)) {
            Setup s = setup(app, "WakeCycle", "allow");
            s.store.setRecognitionEngine(Store.RECOGNITION_SHERPA);
            WakeStore wake = WakeControl.loadStore(app);
            String id = "bench-cycle";
            wake.removeWakeWord(id);
            WakeStore.WakeWord word = new WakeStore.WakeWord(id);
            word.phrase = "hey house";
            word.variants = true;
            word.profileId = s.profile.id;
            word.mode = Voice.MODE_VOICE;
            word.speaker = WakeStore.SPEAKER_ANYONE;
            wake.addWakeWord(word);
            WakeStore.Settings settings = wake.settings();
            settings.enabled = true;
            settings.vad = false;
            settings.testMode = false;
            settings.autoRearm = true;
            wake.saveSettings(settings);
            out.put("profileId", s.profile.id);
            out.put("wakeWord", id);
            out.put("problem", nullable(WakeControl.startProblem(app)));
        } else if ("start".equals(action)) {
            String problem = WakeControl.startProblem(app);
            boolean started = problem == null && WakeControl.start(app);
            out.put("started", started);
            out.put("problem", nullable(problem));
            long until = android.os.SystemClock.elapsedRealtime() + job.optLong("waitMs", 10000);
            while (WakeControl.isRunning()
                    && !WakeControl.status().startsWith("Listening")
                    && !WakeControl.status().startsWith("Error")
                    && android.os.SystemClock.elapsedRealtime() < until) Thread.sleep(50);
            out.put("running", WakeControl.isRunning());
            out.put("status", WakeControl.status());
        } else if ("stop".equals(action)) {
            WakeControl.stop(app);
            long until = android.os.SystemClock.elapsedRealtime() + job.optLong("waitMs", 10000);
            while (WakeControl.isRunning() && android.os.SystemClock.elapsedRealtime() < until) Thread.sleep(50);
            out.put("running", WakeControl.isRunning());
            out.put("status", WakeControl.status());
        } else {
            out.put("running", WakeControl.isRunning());
            out.put("status", WakeControl.status());
        }
        return out;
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
