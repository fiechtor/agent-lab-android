package nl.fiechtor.agent;

import java.util.*;

// Pure-Java wake word records, settings, personalisation templates, speaker profile and
// diagnostics. Stored through Store.Bytes under its own wake.* keys; Android supplies the
// backing store. Wake word records point at Agent Lab profile ids, never names.
final class WakeStore {
    static final int MAX_WAKE_WORDS = 40, MAX_PHRASE = 160, MAX_ALIASES = 2000,
        MAX_PROFILE_ID = 512, MAX_PROMPT = 4000;
    static final int MAX_DIAGNOSTICS = 100;
    static final int MAX_POSITIVES = 5, MAX_NEGATIVES = 5, MIN_POSITIVES = 2;
    static final float PERSONAL_CANDIDATE_THRESHOLD = 0.12f;
    static final String SPEAKER_ANYONE = "anyone", SPEAKER_OWNER = "owner";
    static final String PROFILE_MISSING = "profile missing";
    static final String DEFAULT_MODE = Voice.MODE_VOICE;

    private static final String WORD_IDS = "wake.word_ids";
    private static final String ENABLED = "wake.enabled";
    private static final String SENSITIVITY = "wake.sensitivity";
    private static final String VAD = "wake.vad";
    private static final String TEST_MODE = "wake.test_mode";
    private static final String AUTO_REARM = "wake.auto_rearm";
    private static final String REARM_GRACE = "wake.rearm_grace";
    private static final String CTX_BLUETOOTH = "wake.contexts.bluetooth";
    private static final String CTX_WIFI = "wake.contexts.wifi";
    private static final String CTX_CHARGING = "wake.contexts.charging";
    private static final String CTX_ANY = "wake.contexts.any";
    private static final String CTX_ADDRESS = "wake.contexts.address";
    private static final String CTX_DEVICE = "wake.contexts.device";
    private static final String CTX_SSID = "wake.contexts.ssid";
    private static final String DIAGNOSTICS = "wake.diagnostics";
    private static final String SPEAKER = "wake.speaker";
    private static final String[] WORD_FIELDS = {"phrase", "variants", "aliases", "profile_id", "mode", "prompt", "personal", "speaker"};

    static final class WakeWord {
        String id;
        String phrase = "";
        boolean variants = true;
        String aliases = "";
        String profileId = "";
        String mode = DEFAULT_MODE;
        String prompt = "";
        boolean personal;
        String speaker = SPEAKER_ANYONE;

        WakeWord() { this(UUID.randomUUID().toString()); }
        WakeWord(String id) { this.id = id == null ? "" : id.trim(); }

        boolean ownerOnly() { return SPEAKER_OWNER.equals(speaker); }

        WakeWord copy() {
            WakeWord w = new WakeWord(id);
            w.phrase = phrase; w.variants = variants; w.aliases = aliases;
            w.profileId = profileId; w.mode = mode; w.prompt = prompt;
            w.personal = personal; w.speaker = speaker;
            return w;
        }
    }

    static final class Settings {
        boolean enabled;
        int sensitivity;
        boolean vad;
        boolean testMode;
        boolean autoRearm = true;
        int rearmGrace = 10;
        boolean bluetooth, wifi, charging, any;
        String address = "", device = "", ssid = "";

        Settings copy() {
            Settings s = new Settings();
            s.enabled = enabled; s.sensitivity = sensitivity; s.vad = vad; s.testMode = testMode;
            s.autoRearm = autoRearm; s.rearmGrace = rearmGrace;
            s.bluetooth = bluetooth; s.wifi = wifi; s.charging = charging; s.any = any;
            s.address = address; s.device = device; s.ssid = ssid;
            return s;
        }
    }

    static final class Personalization {
        final List<WakeTemplate> positives, negatives;
        final float threshold;

        Personalization(List<WakeTemplate> positives, List<WakeTemplate> negatives, float threshold) {
            this.positives = new ArrayList<>(positives);
            this.negatives = new ArrayList<>(negatives);
            this.threshold = threshold;
        }

        boolean eligible() { return positives.size() >= MIN_POSITIVES; }

        int bytes() {
            int total = 0;
            for (WakeTemplate t : positives) total += t.encode().length();
            for (WakeTemplate t : negatives) total += t.encode().length();
            return total;
        }
    }

    static final class Event {
        String id = "";
        long timestamp;
        String kind = "", detail = "";
        String route, alias;
        Double inferenceMs;
        boolean testMatch;
        String observation = "";
        String captureId;
        long durationMs, audioFrames, keywordFrames, threadCpuMs, processCpuMs;
        boolean vadRequested, vadActive, testMode, finished;
        Integer batteryStartPercent, batteryPercent;

        Event() { id = UUID.randomUUID().toString(); }
        Event(boolean assignId) { if (assignId) id = UUID.randomUUID().toString(); }

        Event copy() {
            Event e = new Event(false);
            e.id = id; e.timestamp = timestamp; e.kind = kind; e.detail = detail;
            e.route = route; e.alias = alias; e.inferenceMs = inferenceMs;
            e.testMatch = testMatch; e.observation = observation;
            e.captureId = captureId; e.durationMs = durationMs; e.audioFrames = audioFrames;
            e.keywordFrames = keywordFrames; e.threadCpuMs = threadCpuMs; e.processCpuMs = processCpuMs;
            e.vadRequested = vadRequested; e.vadActive = vadActive; e.testMode = testMode;
            e.finished = finished;
            e.batteryStartPercent = batteryStartPercent; e.batteryPercent = batteryPercent;
            return e;
        }
    }

    private static final class Write {
        final LinkedHashMap<String,String> puts = new LinkedHashMap<>();
        final LinkedHashSet<String> removals = new LinkedHashSet<>();
        void put(String key, String value) { puts.put(key, value); removals.remove(key); }
        void remove(String key) { puts.remove(key); removals.add(key); }
        void commit(Store.Bytes bytes) {
            if (!puts.isEmpty() || !removals.isEmpty()) bytes.commit(puts, removals);
        }
    }

    final Store.Bytes bytes;
    private final ArrayList<WakeWord> words = new ArrayList<>();
    private final ArrayList<Event> diagnostics = new ArrayList<>();
    private Settings settings = new Settings();

    WakeStore(Store.Bytes bytes) {
        if (bytes == null) throw new IllegalArgumentException("Missing record storage.");
        this.bytes = bytes;
        loadWords();
        loadSettings();
        loadDiagnostics();
    }

    static WakeStore load(Store.Bytes bytes) { return new WakeStore(bytes); }

    private static String wordKey(String id, String field) { return "wake.word." + id + "." + field; }
    private static String personalKey(String id) { return "wake.personal." + id; }
    private static String joinIds(List<WakeWord> list) {
        StringBuilder b = new StringBuilder();
        for (WakeWord w : list) {
            if (w.id == null || w.id.isEmpty()) continue;
            if (b.length() > 0) b.append(',');
            b.append(w.id);
        }
        return b.toString();
    }
    private static int parseInt(String value, int def) {
        if (value == null || value.trim().isEmpty()) return def;
        try { return Integer.parseInt(value.trim()); } catch (NumberFormatException e) { return def; }
    }

    private void loadWords() {
        String ids = bytes.get(WORD_IDS, "");
        if (ids == null || ids.isEmpty()) return;
        for (String rawId : ids.split(",")) {
            String id = rawId.trim();
            if (id.isEmpty() || internalWord(id) != null) continue;
            WakeWord w = new WakeWord(id);
            w.phrase = bytes.get(wordKey(id, "phrase"), "");
            w.variants = !"0".equals(bytes.get(wordKey(id, "variants"), "1"));
            w.aliases = bytes.get(wordKey(id, "aliases"), "");
            if (w.aliases == null) w.aliases = "";
            w.profileId = bytes.get(wordKey(id, "profile_id"), "");
            if (w.profileId == null) w.profileId = "";
            String mode = Voice.normalizeModeOrNull(bytes.get(wordKey(id, "mode"), DEFAULT_MODE));
            w.mode = mode == null ? DEFAULT_MODE : mode;
            w.prompt = bytes.get(wordKey(id, "prompt"), "");
            if (w.prompt == null) w.prompt = "";
            w.personal = "1".equals(bytes.get(wordKey(id, "personal"), "0"));
            w.speaker = normalizeSpeaker(bytes.get(wordKey(id, "speaker"), SPEAKER_ANYONE));
            words.add(w);
        }
    }

    private void loadSettings() {
        Settings s = new Settings();
        s.enabled = "1".equals(bytes.get(ENABLED, "0"));
        int sensitivity = parseInt(bytes.get(SENSITIVITY, "0"), 0);
        s.sensitivity = Math.max(0, Math.min(2, sensitivity));
        s.vad = "1".equals(bytes.get(VAD, "0"));
        s.testMode = "1".equals(bytes.get(TEST_MODE, "0"));
        s.autoRearm = !"0".equals(bytes.get(AUTO_REARM, "1"));
        s.rearmGrace = RearmPolicy.clamp(parseInt(bytes.get(REARM_GRACE, "10"), 10));
        s.bluetooth = "1".equals(bytes.get(CTX_BLUETOOTH, "0"));
        s.wifi = "1".equals(bytes.get(CTX_WIFI, "0"));
        s.charging = "1".equals(bytes.get(CTX_CHARGING, "0"));
        s.any = "1".equals(bytes.get(CTX_ANY, "0"));
        s.address = bytes.get(CTX_ADDRESS, "");
        if (s.address == null) s.address = "";
        s.device = bytes.get(CTX_DEVICE, "");
        if (s.device == null) s.device = "";
        s.ssid = bytes.get(CTX_SSID, "");
        s.ssid = s.ssid == null ? "" : s.ssid.trim();
        settings = s;
    }

    @SuppressWarnings("unchecked")
    private void loadDiagnostics() {
        String raw = bytes.get(DIAGNOSTICS, null);
        if (raw == null || raw.trim().isEmpty()) return;
        List<Object> list = parseArray(raw);
        if (list == null) return;
        for (Object item : list) {
            Event e = decodeEvent(item);
            if (e != null && diagnostics.size() < MAX_DIAGNOSTICS) diagnostics.add(e);
        }
    }

    // ---- wake words

    List<WakeWord> wakeWords() {
        ArrayList<WakeWord> out = new ArrayList<>();
        for (WakeWord w : words) out.add(w.copy());
        return out;
    }

    WakeWord findWakeWord(String id) {
        WakeWord w = internalWord(id);
        return w == null ? null : w.copy();
    }

    private WakeWord internalWord(String id) {
        if (id == null) return null;
        for (WakeWord w : words) if (id.equals(w.id)) return w;
        return null;
    }

    String wakeWordProblem(WakeWord word) {
        if (word == null) return "Choose a wake word.";
        String phrase = word.phrase == null ? "" : word.phrase;
        String aliases = word.aliases == null ? "" : word.aliases;
        String profile = word.profileId == null ? "" : word.profileId.trim();
        if (phrase.length() > MAX_PHRASE || aliases.length() > MAX_ALIASES) return "Wake word text is too long.";
        if (profile.length() > MAX_PROFILE_ID) return "Agent Lab profile is too long.";
        if (profile.isEmpty()) return "Choose an Agent Lab profile.";
        if (Voice.normalizeModeOrNull(word.mode) == null) return "Choose voice or text for Agent Lab.";
        if (word.prompt != null && word.prompt.length() > MAX_PROMPT) return "Agent Lab prompt is too long.";
        if (word.speaker != null) {
            String sp = word.speaker.trim().toLowerCase(Locale.ROOT);
            if (!sp.isEmpty() && !SPEAKER_ANYONE.equals(sp) && !SPEAKER_OWNER.equals(sp))
                return "Choose who may use this wake word.";
        }
        List<String> expanded;
        try { expanded = KeywordPhrases.expand(phrase, word.variants, aliases); }
        catch (IllegalArgumentException e) { return e.getMessage(); }
        for (WakeWord other : words) {
            if (word.id != null && !word.id.isEmpty() && word.id.equals(other.id)) continue;
            List<String> otherPhrases;
            try { otherPhrases = KeywordPhrases.expand(other.phrase, other.variants, other.aliases); }
            catch (IllegalArgumentException ignored) { continue; }
            for (String p : expanded) if (otherPhrases.contains(p)) return "Two wake words sound identical: " + p;
        }
        return null;
    }

    private static void normalizeWord(WakeWord w) {
        w.phrase = w.phrase == null ? "" : w.phrase;
        w.aliases = w.aliases == null ? "" : w.aliases;
        w.profileId = w.profileId == null ? "" : w.profileId.trim();
        String mode = Voice.normalizeModeOrNull(w.mode);
        w.mode = mode == null ? DEFAULT_MODE : mode;
        String prompt = w.prompt == null ? "" : w.prompt;
        w.prompt = prompt.trim().isEmpty() ? "" : prompt;
        w.speaker = normalizeSpeaker(w.speaker);
    }

    private static String normalizeSpeaker(String value) {
        if (value == null) return SPEAKER_ANYONE;
        return SPEAKER_OWNER.equals(value.trim().toLowerCase(Locale.ROOT)) ? SPEAKER_OWNER : SPEAKER_ANYONE;
    }

    private static void putWord(Write w, WakeWord word) {
        String id = word.id;
        w.put(wordKey(id, "phrase"), word.phrase);
        w.put(wordKey(id, "variants"), word.variants ? "1" : "0");
        w.put(wordKey(id, "aliases"), word.aliases);
        w.put(wordKey(id, "profile_id"), word.profileId);
        w.put(wordKey(id, "mode"), word.mode);
        w.put(wordKey(id, "prompt"), word.prompt);
        w.put(wordKey(id, "personal"), word.personal ? "1" : "0");
        w.put(wordKey(id, "speaker"), word.speaker);
    }

    private static void removeWordKeys(Write w, String id) {
        for (String field : WORD_FIELDS) w.remove(wordKey(id, field));
        w.remove(personalKey(id));
    }

    WakeWord addWakeWord(WakeWord candidate) {
        if (candidate == null) throw new IllegalArgumentException("Choose a wake word.");
        if (words.size() >= MAX_WAKE_WORDS) throw new IllegalArgumentException("Too many wake words (max " + MAX_WAKE_WORDS + ").");
        WakeWord word = candidate.copy();
        if (word.id == null || word.id.isEmpty()) word.id = UUID.randomUUID().toString();
        if (internalWord(word.id) != null) throw new IllegalArgumentException("That wake word already exists.");
        String problem = wakeWordProblem(word);
        if (problem != null) throw new IllegalArgumentException(problem);
        normalizeWord(word);
        Write w = new Write();
        putWord(w, word);
        String existing = joinIds(words);
        w.put(WORD_IDS, existing.isEmpty() ? word.id : existing + "," + word.id);
        w.commit(bytes);
        words.add(word.copy());
        return word.copy();
    }

    void updateWakeWord(WakeWord candidate) {
        if (candidate == null) throw new IllegalArgumentException("Choose a wake word.");
        WakeWord existing = internalWord(candidate.id);
        if (existing == null) throw new IllegalArgumentException("Wake word not found.");
        WakeWord word = candidate.copy();
        word.id = existing.id;
        String problem = wakeWordProblem(word);
        if (problem != null) throw new IllegalArgumentException(problem);
        normalizeWord(word);
        Write w = new Write();
        putWord(w, word);
        w.commit(bytes);
        existing.phrase = word.phrase; existing.variants = word.variants; existing.aliases = word.aliases;
        existing.profileId = word.profileId; existing.mode = word.mode; existing.prompt = word.prompt;
        existing.personal = word.personal; existing.speaker = word.speaker;
    }

    boolean removeWakeWord(String id) {
        WakeWord existing = internalWord(id);
        if (existing == null) return false;
        Write w = new Write();
        removeWordKeys(w, id);
        ArrayList<WakeWord> remaining = new ArrayList<>();
        for (WakeWord word : words) if (!word.id.equals(id)) remaining.add(word);
        w.put(WORD_IDS, joinIds(remaining));
        w.commit(bytes);
        words.remove(existing);
        return true;
    }

    // ---- profile checks

    static boolean profileMissing(Store store, WakeWord word) {
        if (store == null || word == null) return true;
        String id = word.profileId;
        return id == null || id.trim().isEmpty() || store.findProfile(id) == null;
    }

    static String launchProblem(Store store, WakeWord word) {
        return profileMissing(store, word) ? PROFILE_MISSING : null;
    }

    List<WakeWord> launchable(Store store) {
        ArrayList<WakeWord> out = new ArrayList<>();
        for (WakeWord word : words) if (!profileMissing(store, word)) out.add(word.copy());
        return out;
    }

    // ---- settings and conditions

    Settings settings() { return settings.copy(); }

    private static Settings normalizeSettings(Settings value) {
        Settings s = value == null ? new Settings() : value.copy();
        s.sensitivity = Math.max(0, Math.min(2, s.sensitivity));
        s.rearmGrace = RearmPolicy.clamp(s.rearmGrace);
        s.address = s.address == null ? "" : s.address;
        s.device = s.device == null ? "" : s.device;
        s.ssid = s.ssid == null ? "" : s.ssid.trim();
        return s;
    }

    static String settingsProblem(Settings value) {
        Settings s = normalizeSettings(value);
        if (s.bluetooth && !s.address.matches("(?i)([0-9A-F]{2}:){5}[0-9A-F]{2}"))
            return "Choose a paired Bluetooth device.";
        if (s.wifi && (s.ssid.isEmpty() || s.ssid.length() > 128))
            return "Enter your Wi-Fi network name.";
        return null;
    }

    private static boolean sameSettings(Settings a, Settings b) {
        return a.enabled == b.enabled && a.sensitivity == b.sensitivity && a.vad == b.vad
            && a.testMode == b.testMode && a.autoRearm == b.autoRearm && a.rearmGrace == b.rearmGrace
            && a.bluetooth == b.bluetooth && a.wifi == b.wifi && a.charging == b.charging && a.any == b.any
            && a.address.equals(b.address) && a.device.equals(b.device) && a.ssid.equals(b.ssid);
    }

    void saveSettings(Settings next) {
        Settings s = normalizeSettings(next);
        String problem = settingsProblem(s);
        if (problem != null) throw new IllegalArgumentException(problem);
        if (sameSettings(settings, s)) return;
        Write w = new Write();
        w.put(ENABLED, s.enabled ? "1" : "0");
        w.put(SENSITIVITY, String.valueOf(s.sensitivity));
        w.put(VAD, s.vad ? "1" : "0");
        w.put(TEST_MODE, s.testMode ? "1" : "0");
        w.put(AUTO_REARM, s.autoRearm ? "1" : "0");
        w.put(REARM_GRACE, String.valueOf(s.rearmGrace));
        w.put(CTX_BLUETOOTH, s.bluetooth ? "1" : "0");
        w.put(CTX_WIFI, s.wifi ? "1" : "0");
        w.put(CTX_CHARGING, s.charging ? "1" : "0");
        w.put(CTX_ANY, s.any ? "1" : "0");
        w.put(CTX_ADDRESS, s.address);
        w.put(CTX_DEVICE, s.device);
        w.put(CTX_SSID, s.ssid);
        w.commit(bytes);
        settings = s;
    }

    static boolean conditionsMatch(Settings s, boolean bluetoothMatched, boolean wifiMatched, boolean chargingMatched) {
        if (s == null) return false;
        return ContextRules.matches(s.any, s.bluetooth, bluetoothMatched, s.wifi, wifiMatched, s.charging, chargingMatched);
    }

    boolean conditionsMatch(boolean bluetoothMatched, boolean wifiMatched, boolean chargingMatched) {
        return conditionsMatch(settings, bluetoothMatched, wifiMatched, chargingMatched);
    }

    // ---- personalisation templates

    Personalization personalization(String wakeWordId) {
        if (wakeWordId == null || wakeWordId.isEmpty()) return null;
        String raw = bytes.get(personalKey(wakeWordId), null);
        if (raw == null) return null;
        Map<String,Object> root = Json.object(raw);
        if (root == null) return null;
        List<WakeTemplate> positives = decodeTemplates(root.get("positives"));
        if (positives.isEmpty()) return null;
        List<WakeTemplate> negatives = decodeTemplates(root.get("negatives"));
        float threshold = (float) doubleValue(root.get("threshold"), WakeVerifier.calibrateThreshold(positives));
        if (!Float.isFinite(threshold) || threshold <= 0f) threshold = WakeVerifier.calibrateThreshold(positives);
        return new Personalization(positives, negatives, threshold);
    }

    boolean personalizationEligible(String wakeWordId) {
        Personalization p = personalization(wakeWordId);
        return p != null && p.eligible();
    }

    int personalizationBytes(String wakeWordId) {
        Personalization p = personalization(wakeWordId);
        return p == null ? 0 : p.bytes();
    }

    private static List<WakeTemplate> decodeTemplates(Object raw) {
        ArrayList<WakeTemplate> out = new ArrayList<>();
        if (!(raw instanceof List)) return out;
        for (Object item : (List<?>) raw) {
            if (!(item instanceof String)) continue;
            try { out.add(WakeTemplate.decode((String) item)); }
            catch (IllegalArgumentException ignored) {}
        }
        return out;
    }

    private static String encodePersonalization(List<WakeTemplate> positives, List<WakeTemplate> negatives, float threshold) {
        LinkedHashMap<String,Object> root = new LinkedHashMap<>();
        ArrayList<Object> pos = new ArrayList<>();
        for (WakeTemplate t : positives) pos.add(t.encode());
        ArrayList<Object> neg = new ArrayList<>();
        for (WakeTemplate t : negatives) neg.add(t.encode());
        root.put("positives", pos);
        root.put("negatives", neg);
        root.put("threshold", (double) threshold);
        return Grants.canonical(root);
    }

    String addPersonalization(String wakeWordId, boolean positive, short[] pcm) {
        if (wakeWordId == null || wakeWordId.isEmpty() || internalWord(wakeWordId) == null)
            return "Choose a wake word first.";
        WakeTemplate template;
        try { template = WakeTemplate.fromPcm(pcm); }
        catch (IllegalArgumentException e) { return e.getMessage(); }
        ArrayList<WakeTemplate> positives = new ArrayList<>();
        ArrayList<WakeTemplate> negatives = new ArrayList<>();
        String raw = bytes.get(personalKey(wakeWordId), null);
        if (raw != null) {
            Map<String,Object> root = Json.object(raw);
            if (root != null) {
                positives.addAll(decodeTemplates(root.get("positives")));
                negatives.addAll(decodeTemplates(root.get("negatives")));
            }
        }
        List<WakeTemplate> target = positive ? positives : negatives;
        int max = positive ? MAX_POSITIVES : MAX_NEGATIVES;
        if (target.size() >= max)
            return "Already have " + max + (positive ? " positive" : " negative") + " examples. Clear examples to start over.";
        target.add(template);
        float threshold = WakeVerifier.calibrateThreshold(positives);
        Write w = new Write();
        w.put(personalKey(wakeWordId), encodePersonalization(positives, negatives, threshold));
        w.commit(bytes);
        return null;
    }

    void clearPersonalization(String wakeWordId) {
        if (wakeWordId == null || wakeWordId.isEmpty()) return;
        if (bytes.get(personalKey(wakeWordId), null) == null) return;
        Write w = new Write();
        w.remove(personalKey(wakeWordId));
        w.commit(bytes);
    }

    // ---- speaker profile

    boolean hasSpeakerProfile() { return bytes.get(SPEAKER, null) != null; }

    SpeakerProfile speakerProfile() {
        String raw = bytes.get(SPEAKER, null);
        if (raw == null) return null;
        Map<String,Object> map = Json.object(raw);
        if (map == null) return null;
        if (intValue(map.get("version"), 0) != 1) return null;
        if (!SpeakerProfile.MODEL.equals(stringValue(map.get("model"), ""))) return null;
        int dim = intValue(map.get("dim"), 0);
        if (dim <= 0) return null;
        float threshold = (float) doubleValue(map.get("threshold"), SpeakerProfile.DEFAULT_THRESHOLD);
        Object rawSamples = map.get("samples");
        if (!(rawSamples instanceof List)) return null;
        List<?> array = (List<?>) rawSamples;
        if (array.isEmpty() || array.size() > SpeakerProfile.MAX_SAMPLES) return null;
        ArrayList<float[]> samples = new ArrayList<>();
        for (Object item : array) {
            if (!(item instanceof String)) return null;
            try {
                float[] embedding = SpeakerProfile.decode((String) item);
                if (embedding.length != dim) return null;
                samples.add(embedding);
            } catch (IllegalArgumentException e) { return null; }
        }
        try { return new SpeakerProfile(dim, threshold, samples, longValue(map.get("updated"), 0L)); }
        catch (IllegalArgumentException e) { return null; }
    }

    boolean speakerReady() {
        SpeakerProfile p = speakerProfile();
        return p != null && p.ready();
    }

    private static String encodeSpeaker(int dim, float threshold, List<float[]> samples, long updated) {
        LinkedHashMap<String,Object> map = new LinkedHashMap<>();
        map.put("version", 1);
        map.put("model", SpeakerProfile.MODEL);
        map.put("dim", dim);
        map.put("threshold", (double) threshold);
        ArrayList<Object> array = new ArrayList<>();
        for (float[] sample : samples) array.add(SpeakerProfile.encode(sample));
        map.put("samples", array);
        map.put("updated", updated);
        return Grants.canonical(map);
    }

    String addSpeakerSample(float[] embedding) {
        if (embedding == null || embedding.length == 0) return "No speaker embedding to save.";
        SpeakerProfile existing = speakerProfile();
        ArrayList<float[]> samples = new ArrayList<>();
        int dim = embedding.length;
        float threshold = SpeakerProfile.DEFAULT_THRESHOLD;
        if (existing != null) {
            if (existing.dim != dim) return "Stored voice profile uses a different embedding size. Reset the profile first.";
            samples.addAll(existing.samples);
            threshold = existing.threshold;
        }
        if (samples.size() >= SpeakerProfile.MAX_SAMPLES)
            return "Already have " + SpeakerProfile.MAX_SAMPLES + " voice samples. Reset the profile to re-enroll.";
        samples.add(SpeakerProfile.normalize(embedding));
        Write w = new Write();
        w.put(SPEAKER, encodeSpeaker(dim, threshold, samples, System.currentTimeMillis()));
        w.commit(bytes);
        return null;
    }

    void resetSpeaker() {
        if (bytes.get(SPEAKER, null) == null) return;
        Write w = new Write();
        w.remove(SPEAKER);
        w.commit(bytes);
    }

    // ---- diagnostics

    synchronized List<Event> diagnostics() {
        ArrayList<Event> out = new ArrayList<>();
        for (Event e : diagnostics) out.add(e.copy());
        return out;
    }

    synchronized Event addDiagnostic(String kind, String detail, String route, String alias, Double inferenceMs) {
        return addDiagnostic(kind, detail, route, alias, inferenceMs, false);
    }

    synchronized Event addDiagnostic(String kind, String detail, String route, String alias, Double inferenceMs, boolean testMatch) {
        Event e = new Event();
        e.timestamp = System.currentTimeMillis();
        e.kind = kind == null ? "" : kind;
        e.detail = detail == null ? "" : detail;
        e.route = route;
        e.alias = alias;
        e.inferenceMs = inferenceMs;
        e.testMatch = testMatch;
        appendDiagnostic(e);
        return e.copy();
    }

    synchronized Event addPerformance(String captureId, long durationMs, long frames, long keywordFrames,
            long threadCpuMs, long processCpuMs, int startBattery, int battery,
            boolean vadRequested, boolean vadActive, boolean testMode, boolean finished) {
        int pct = frames == 0 ? 0 : (int) (100 * keywordFrames / frames);
        String detail = (finished ? "Capture ended" : "Capture checkpoint") + " · " + pct
            + "% frames to KWS · " + (durationMs / 1000) + " s · "
            + (vadRequested ? (vadActive ? "VAD on" : "VAD fallback") : "VAD off");
        Event e = new Event();
        e.timestamp = System.currentTimeMillis();
        e.kind = "performance";
        e.detail = detail;
        e.captureId = captureId;
        e.durationMs = durationMs;
        e.audioFrames = frames;
        e.keywordFrames = keywordFrames;
        e.threadCpuMs = threadCpuMs;
        e.processCpuMs = processCpuMs;
        e.vadRequested = vadRequested;
        e.vadActive = vadActive;
        e.testMode = testMode;
        e.finished = finished;
        if (startBattery >= 0 && startBattery <= 100) e.batteryStartPercent = startBattery;
        if (battery >= 0 && battery <= 100) e.batteryPercent = battery;
        appendDiagnostic(e);
        return e.copy();
    }

    private void appendDiagnostic(Event e) {
        diagnostics.add(0, e.copy());
        while (diagnostics.size() > MAX_DIAGNOSTICS) diagnostics.remove(diagnostics.size() - 1);
        saveDiagnostics();
    }

    synchronized String observe(String id, String result) {
        if (id == null || id.isEmpty()) return TestObservations.ERROR_MISSING;
        String normalized = TestObservations.normalizeResult(result);
        if (normalized == null) return TestObservations.ERROR_INVALID;
        for (Event e : diagnostics) {
            if (!id.equals(e.id)) continue;
            TestObservations.Event event = new TestObservations.Event(e.id, e.kind, e.testMatch, e.observation);
            String error = TestObservations.markError(event, result);
            if (error != null) return error;
            e.observation = normalized;
            saveDiagnostics();
            return "";
        }
        return TestObservations.ERROR_MISSING;
    }

    synchronized Event missed(String route) {
        Event e = new Event();
        e.timestamp = System.currentTimeMillis();
        e.kind = TestObservations.KIND_MISSED;
        e.detail = TestObservations.MISSED_DETAIL;
        e.route = route;
        appendDiagnostic(e);
        return e.copy();
    }

    synchronized TestObservations.Summary observations() {
        ArrayList<TestObservations.Event> list = new ArrayList<>();
        for (Event e : diagnostics)
            list.add(new TestObservations.Event(e.id, e.kind, e.testMatch, e.observation));
        return TestObservations.summarize(list);
    }

    synchronized String diagnosticsJson() {
        ArrayList<Object> out = new ArrayList<>();
        for (Event e : diagnostics) out.add(encodeEvent(e));
        return Grants.canonical(out);
    }

    synchronized void clearDiagnostics() {
        diagnostics.clear();
        if (bytes.get(DIAGNOSTICS, null) == null) return;
        Write w = new Write();
        w.remove(DIAGNOSTICS);
        w.commit(bytes);
    }

    private synchronized void saveDiagnostics() {
        ArrayList<Object> out = new ArrayList<>();
        for (Event e : diagnostics) out.add(encodeEvent(e));
        Write w = new Write();
        w.put(DIAGNOSTICS, Grants.canonical(out));
        w.commit(bytes);
    }

    private static Map<String,Object> encodeEvent(Event e) {
        LinkedHashMap<String,Object> m = new LinkedHashMap<>();
        m.put("id", e.id == null ? "" : e.id);
        m.put("timestamp", e.timestamp);
        m.put("kind", e.kind == null ? "" : e.kind);
        m.put("detail", e.detail == null ? "" : e.detail);
        if (e.route != null) m.put("route", e.route);
        if (e.alias != null) m.put("alias", e.alias);
        if (e.inferenceMs != null) m.put("inferenceMs", e.inferenceMs);
        if (e.testMatch) m.put("testMatch", true);
        if (e.observation != null && !e.observation.isEmpty()) m.put("observation", e.observation);
        if (e.captureId != null) {
            m.put("captureId", e.captureId);
            m.put("durationMs", e.durationMs);
            m.put("audioFrames", e.audioFrames);
            m.put("keywordFrames", e.keywordFrames);
            m.put("frameMs", 32);
            m.put("threadCpuMs", e.threadCpuMs);
            m.put("processCpuMs", e.processCpuMs);
            m.put("vadRequested", e.vadRequested);
            m.put("vadActive", e.vadActive);
            m.put("testMode", e.testMode);
            m.put("final", e.finished);
            if (e.batteryStartPercent != null) m.put("batteryStartPercent", e.batteryStartPercent);
            if (e.batteryPercent != null) m.put("batteryPercent", e.batteryPercent);
        }
        return m;
    }

    private static Event decodeEvent(Object raw) {
        if (!(raw instanceof Map)) return null;
        Map<?,?> map = (Map<?,?>) raw;
        Event e = new Event(false);
        e.id = stringValue(map.get("id"), "");
        e.timestamp = longValue(map.get("timestamp"), 0L);
        e.kind = stringValue(map.get("kind"), "");
        e.detail = stringValue(map.get("detail"), "");
        if (map.containsKey("route")) e.route = stringValue(map.get("route"), null);
        if (map.containsKey("alias")) e.alias = stringValue(map.get("alias"), null);
        if (map.containsKey("inferenceMs")) {
            Double d = nullableDouble(map.get("inferenceMs"));
            if (d != null) e.inferenceMs = d;
        }
        e.testMatch = boolValue(map.get("testMatch"), false);
        if (map.containsKey("observation")) e.observation = stringValue(map.get("observation"), "");
        if (map.containsKey("captureId")) {
            e.captureId = stringValue(map.get("captureId"), "");
            e.durationMs = longValue(map.get("durationMs"), 0L);
            e.audioFrames = longValue(map.get("audioFrames"), 0L);
            e.keywordFrames = longValue(map.get("keywordFrames"), 0L);
            e.threadCpuMs = longValue(map.get("threadCpuMs"), 0L);
            e.processCpuMs = longValue(map.get("processCpuMs"), 0L);
            e.vadRequested = boolValue(map.get("vadRequested"), false);
            e.vadActive = boolValue(map.get("vadActive"), false);
            e.testMode = boolValue(map.get("testMode"), false);
            e.finished = boolValue(map.get("final"), false);
            if (map.containsKey("batteryStartPercent")) e.batteryStartPercent = nullableInt(map.get("batteryStartPercent"));
            if (map.containsKey("batteryPercent")) e.batteryPercent = nullableInt(map.get("batteryPercent"));
        }
        return e;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> parseArray(String raw) {
        if (raw == null) return null;
        Map<String,Object> wrap = Json.object("{\"v\":" + raw + "}");
        if (wrap == null) return null;
        Object value = wrap.get("v");
        return value instanceof List ? (List<Object>) value : null;
    }

    private static String stringValue(Object value, String def) {
        if (value == null) return def;
        return value instanceof String ? (String) value : String.valueOf(value);
    }

    private static boolean boolValue(Object value, boolean def) {
        if (value instanceof Boolean) return (Boolean) value;
        if (value instanceof Number) return ((Number) value).doubleValue() != 0d;
        if (value instanceof String) {
            String s = ((String) value).trim().toLowerCase(Locale.ROOT);
            if ("true".equals(s) || "1".equals(s)) return true;
            if ("false".equals(s) || "0".equals(s)) return false;
        }
        return def;
    }

    private static int intValue(Object value, int def) {
        if (value instanceof Number) return ((Number) value).intValue();
        if (value instanceof String) return parseInt((String) value, def);
        return def;
    }

    private static long longValue(Object value, long def) {
        if (value instanceof Number) return ((Number) value).longValue();
        if (value instanceof String) {
            try { return Long.parseLong(((String) value).trim()); } catch (NumberFormatException e) { return def; }
        }
        return def;
    }

    private static double doubleValue(Object value, double def) {
        if (value instanceof Number) return ((Number) value).doubleValue();
        if (value instanceof String) {
            try { return Double.parseDouble(((String) value).trim()); } catch (NumberFormatException e) { return def; }
        }
        return def;
    }

    private static Double nullableDouble(Object value) {
        if (value instanceof Number) return ((Number) value).doubleValue();
        if (value instanceof String) {
            try { return Double.parseDouble(((String) value).trim()); } catch (NumberFormatException e) { return null; }
        }
        return null;
    }

    private static Integer nullableInt(Object value) {
        if (value instanceof Number) return ((Number) value).intValue();
        if (value instanceof String) {
            try { return Integer.parseInt(((String) value).trim()); } catch (NumberFormatException e) { return null; }
        }
        return null;
    }

    // ---- keyword output and conflicts

    String keywords(List<WakeWord> list, Map<String,String> dictionary) {
        if (list == null || list.isEmpty()) throw new IllegalArgumentException("Add at least one wake word.");
        List<List<String>> groups = new ArrayList<>();
        float[] thresholds = new float[list.size()];
        for (int i = 0; i < list.size(); i++) {
            WakeWord word = list.get(i);
            groups.add(KeywordPhrases.expand(word.phrase, word.variants, word.aliases));
            if (word.personal && personalizationEligible(word.id)) thresholds[i] = PERSONAL_CANDIDATE_THRESHOLD;
        }
        return KeywordPhrases.encode(groups, dictionary, thresholds);
    }

    String keywords(Store store, Map<String,String> dictionary) {
        return keywords(launchable(store), dictionary);
    }

    String keywordProblem(List<WakeWord> list, Map<String,String> dictionary) {
        try { keywords(list, dictionary); return null; }
        catch (IllegalArgumentException e) { return e.getMessage(); }
    }

    String keywordProblem(Store store, Map<String,String> dictionary) {
        try { keywords(store, dictionary); return null; }
        catch (IllegalArgumentException e) { return e.getMessage(); }
    }
}
