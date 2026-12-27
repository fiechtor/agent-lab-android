package nl.fiechtor.agent;

import java.nio.charset.StandardCharsets;
import java.util.*;

public class WakeStoreTest {
    static int checks = 0;
    static void check(boolean ok, String message) {
        checks++;
        if (!ok) throw new AssertionError(message);
    }
    static void equal(Object expected, Object actual, String message) {
        check(expected == null ? actual == null : expected.equals(actual),
            message + " (expected " + expected + ", got " + actual + ")");
    }

    static final class MapBytes implements Store.Bytes {
        final LinkedHashMap<String,String> map = new LinkedHashMap<>();
        int commits = 0;
        public String get(String key, String def) { return map.containsKey(key) ? map.get(key) : def; }
        public void commit(Map<String,String> puts, Set<String> removals) {
            commits++;
            for (Map.Entry<String,String> e : puts.entrySet()) map.put(e.getKey(), e.getValue());
            for (String key : removals) map.remove(key);
        }
    }
    static final class Secrets implements Store.Secrets {
        public String[] encrypt(String value) {
            return new String[]{"iv", Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8))};
        }
        public String decrypt(String iv, String data) {
            return new String(Base64.getDecoder().decode(data), StandardCharsets.UTF_8);
        }
    }

    static WakeStore.WakeWord word(String id, String phrase, String profileId) {
        WakeStore.WakeWord w = new WakeStore.WakeWord(id);
        w.phrase = phrase;
        w.variants = false;
        w.profileId = profileId;
        return w;
    }
    static String addProblem(WakeStore wake, WakeStore.WakeWord w) {
        try { wake.addWakeWord(w); return null; }
        catch (IllegalArgumentException e) { return e.getMessage(); }
    }
    static String updateProblem(WakeStore wake, WakeStore.WakeWord w) {
        try { wake.updateWakeWord(w); return null; }
        catch (IllegalArgumentException e) { return e.getMessage(); }
    }
    static String saveProblem(WakeStore wake, WakeStore.Settings s) {
        try { wake.saveSettings(s); return null; }
        catch (IllegalArgumentException e) { return e.getMessage(); }
    }
    static String fill(char c, int n) {
        char[] a = new char[n];
        Arrays.fill(a, c);
        return new String(a);
    }
    static short[] phrase(int[] freqs, int ms, int silenceMs, double amp) {
        int rate = 16000, total = (silenceMs * 2 + ms * freqs.length) * rate / 1000;
        short[] pcm = new short[total];
        int pos = silenceMs * rate / 1000;
        for (int freq : freqs) {
            int n = ms * rate / 1000;
            for (int i = 0; i < n; i++) {
                double env = Math.min(1.0, Math.min(i / (0.01 * rate), (n - 1 - i) / (0.01 * rate)));
                pcm[pos + i] = (short) Math.round(amp * env * Math.sin(2 * Math.PI * freq * i / rate) * 22000);
            }
            pos += n;
        }
        return pcm;
    }
    static List<Object> array(String raw) {
        Map<String,Object> wrap = Json.object("{\"v\":" + raw + "}");
        check(wrap != null, "JSON array did not parse: " + raw);
        Object value = wrap.get("v");
        check(value instanceof List, "JSON value is not an array: " + raw);
        @SuppressWarnings("unchecked") List<Object> list = (List<Object>) value;
        return list;
    }
    static Map<String,Object> objectAt(List<Object> list, int index) {
        @SuppressWarnings("unchecked") Map<String,Object> map = (Map<String,Object>) list.get(index);
        return map;
    }

    public static void main(String[] args) throws Exception {
        defaultsAndUpgrade();
        wordCrudAndValidation();
        wordCapsAndConflicts();
        settingsAndConditions();
        personalization();
        speakerProfile();
        diagnostics();
        biometricExclusion();
        profileRenameAndDelete();
        System.out.println("WakeStoreTest: " + checks + " checks passed.");
    }

    static void defaultsAndUpgrade() throws Exception {
        MapBytes fresh = new MapBytes();
        WakeStore wake = new WakeStore(fresh);
        equal(0, fresh.commits, "fresh wake store loads without writing");
        check(wake.wakeWords().isEmpty(), "no default wake word on a fresh install");
        WakeStore.Settings s = wake.settings();
        check(!s.enabled && s.sensitivity == 0 && !s.vad && !s.testMode && s.autoRearm && s.rearmGrace == 10, "settings defaults");
        check(!s.bluetooth && !s.wifi && !s.charging && !s.any && s.address.isEmpty() && s.device.isEmpty() && s.ssid.isEmpty(), "condition defaults");
        check(wake.speakerProfile() == null && !wake.speakerReady(), "no speaker profile");
        check(wake.personalization("missing") == null, "no personalization");
        check(wake.diagnostics().isEmpty() && "[]".equals(wake.diagnosticsJson()), "no diagnostics");
        equal(0, wake.observations().correct, "zero correct observations");
        equal(0, wake.observations().falseTriggers, "zero false trigger observations");
        equal(0, wake.observations().missed, "zero missed observations");

        // A 0.11.0 schema 6 store has provider/profile records and no wake.* keys.
        MapBytes master = new MapBytes();
        Secrets secrets = new Secrets();
        Store store = Store.load(master, secrets, null);
        Store.Provider provider = store.addProvider("OpenRouter", "https://openrouter.ai/api/v1", "sk-secret");
        Store.Profile work = store.addProfile("Work", "Be brief.", provider.id, "m1", "medium");
        store.addProfile("Other", "", provider.id, "m2", "low");
        LinkedHashMap<String,String> before = new LinkedHashMap<>(master.map);
        int commits = master.commits;
        WakeStore upgraded = new WakeStore(master);
        equal(commits, master.commits, "loading wake store writes nothing on an upgraded install");
        equal(Store.SCHEMA, master.map.get("schema"), "fixture is a 0.11.0 schema 6 store");
        check(before.equals(master.map), "loading wake store does not alter existing records");
        check(upgraded.wakeWords().isEmpty(), "upgraded install has no wake words");
        for (String key : master.map.keySet()) check(!key.startsWith("wake."), "fresh load writes no wake key: " + key);

        WakeStore.WakeWord w = word("w1", "Computer", work.id);
        upgraded.addWakeWord(w);
        WakeStore.Settings settings = upgraded.settings();
        settings.enabled = true;
        upgraded.saveSettings(settings);
        for (Map.Entry<String,String> e : before.entrySet())
            equal(e.getValue(), master.map.get(e.getKey()), "existing key unchanged: " + e.getKey());
        equal("6", master.map.get("schema"), "schema 6 is not bumped by wake records");
        Store reloaded = Store.load(master, secrets, null);
        equal(1, reloaded.providers.size(), "provider survives");
        equal("sk-secret", reloaded.findProvider(provider.id).key, "provider key survives");
        equal(3, reloaded.profiles.size(), "profiles survive");
        equal("Work", reloaded.findProfile(work.id).name, "profile survives");
        equal("Be brief.", reloaded.findProfile(work.id).systemPrompt, "profile prompt survives");
        equal(1, new WakeStore(master).wakeWords().size(), "wake word persists beside store records");
    }

    static void wordCrudAndValidation() {
        MapBytes bytes = new MapBytes();
        WakeStore wake = new WakeStore(bytes);
        WakeStore.WakeWord input = new WakeStore.WakeWord("w1");
        input.phrase = "Hey Computer";
        input.variants = true;
        input.aliases = "Computer please";
        input.profileId = " p1 ";
        input.mode = " VOICE ";
        input.prompt = "  do it\nnow  ";
        input.personal = true;
        input.speaker = " Owner ";
        int commits = bytes.commits;
        WakeStore.WakeWord added = wake.addWakeWord(input);
        equal(commits + 1, bytes.commits, "adding a wake word is one commit");
        equal("w1", added.id, "id kept");
        equal("p1", added.profileId, "profile id trimmed");
        equal("voice", added.mode, "mode normalized");
        equal("owner", added.speaker, "speaker policy normalized");
        check(added.ownerOnly(), "owner policy reported");
        equal("  do it\nnow  ", added.prompt, "prompt preserved");
        check(added.personal && added.variants, "personal and variants flags kept");
        equal(1, wake.wakeWords().size(), "one wake word listed");
        check(bytes.map.containsKey("wake.word_ids") && bytes.map.containsKey("wake.word.w1.phrase"), "flat wake keys written");

        int afterLoad = bytes.commits;
        WakeStore reloaded = new WakeStore(bytes);
        equal(afterLoad, bytes.commits, "reload writes nothing");
        WakeStore.WakeWord saved = reloaded.findWakeWord("w1");
        equal("Hey Computer", saved.phrase, "phrase reloads");
        equal("Computer please", saved.aliases, "aliases reload");
        equal("p1", saved.profileId, "profile id reloads");
        equal("voice", saved.mode, "mode reloads");
        equal("  do it\nnow  ", saved.prompt, "prompt reloads");
        check(saved.variants && saved.personal && saved.ownerOnly(), "flags reload");

        WakeStore.WakeWord edit = reloaded.findWakeWord("w1");
        edit.phrase = "Computer";
        edit.variants = false;
        edit.aliases = "";
        edit.mode = "text";
        edit.prompt = "   ";
        edit.personal = false;
        edit.speaker = "anyone";
        int beforeUpdate = bytes.commits;
        reloaded.updateWakeWord(edit);
        equal(beforeUpdate + 1, bytes.commits, "updating a wake word is one commit");
        WakeStore.WakeWord updated = new WakeStore(bytes).findWakeWord("w1");
        equal("Computer", updated.phrase, "updated phrase persists");
        check(!updated.variants && !updated.personal && !updated.ownerOnly(), "updated flags persist");
        equal("text", updated.mode, "updated mode persists");
        equal("", updated.prompt, "blank prompt stored absent");
        equal("anyone", updated.speaker, "updated speaker persists");

        WakeStore.WakeWord missingProfile = word("v1", "Alpha", "");
        equal("Choose an Agent Lab profile.", addProblem(reloaded, missingProfile), "blank profile rejected");
        WakeStore.WakeWord blankPhrase = word("v2", "   ", "p1");
        equal("Enter a wake name or phrase.", addProblem(reloaded, blankPhrase), "blank phrase rejected");
        WakeStore.WakeWord badMode = word("v4", "Beta", "p1");
        badMode.mode = "loud";
        equal("Choose voice or text for Agent Lab.", addProblem(reloaded, badMode), "invalid mode rejected");
        WakeStore.WakeWord longPrompt = word("v5", "Gamma", "p1");
        longPrompt.prompt = fill('x', WakeStore.MAX_PROMPT + 1);
        equal("Agent Lab prompt is too long.", addProblem(reloaded, longPrompt), "long prompt rejected");
        WakeStore.WakeWord longPhrase = word("v6", fill('x', WakeStore.MAX_PHRASE + 1), "p1");
        equal("Wake word text is too long.", addProblem(reloaded, longPhrase), "long phrase rejected");
        WakeStore.WakeWord longAliases = word("v7", "Delta", "p1");
        longAliases.aliases = fill('x', WakeStore.MAX_ALIASES + 1);
        equal("Wake word text is too long.", addProblem(reloaded, longAliases), "long aliases rejected");
        WakeStore.WakeWord longProfile = word("v8", "Epsilon", fill('p', WakeStore.MAX_PROFILE_ID + 1));
        equal("Agent Lab profile is too long.", addProblem(reloaded, longProfile), "long profile id rejected");
        WakeStore.WakeWord badSpeaker = word("v9", "Zeta", "p1");
        badSpeaker.speaker = "strangers";
        equal("Choose who may use this wake word.", addProblem(reloaded, badSpeaker), "invalid speaker policy rejected");

        check(reloaded.addWakeWord(word("a1", "Alpha", "p1")) != null, "valid distinct word added");
        WakeStore.WakeWord duplicatePhrase = word("a2", " alpha ", "p2");
        equal("Two wake words sound identical: alpha", addProblem(reloaded, duplicatePhrase), "duplicate expanded phrase rejected");
        WakeStore.WakeWord duplicateId = word("w1", "Gamma", "p1");
        equal("That wake word already exists.", addProblem(reloaded, duplicateId), "duplicate id rejected");
        WakeStore.WakeWord updateMissing = word("unknown", "Gamma", "p1");
        equal("Wake word not found.", updateProblem(reloaded, updateMissing), "updating missing word rejected");
        check(!reloaded.removeWakeWord("unknown"), "removing missing word is false");
    }

    static void wordCapsAndConflicts() {
        MapBytes maxBytes = new MapBytes();
        WakeStore maxWake = new WakeStore(maxBytes);
        WakeStore.WakeWord max = word("max", fill('a', WakeStore.MAX_PHRASE), fill('p', WakeStore.MAX_PROFILE_ID));
        max.aliases = fill('b', WakeStore.MAX_ALIASES);
        max.prompt = fill('c', WakeStore.MAX_PROMPT);
        equal(null, addProblem(maxWake, max), "all router-maximum fields accepted");
        equal(WakeStore.MAX_PHRASE, maxWake.findWakeWord("max").phrase.length(), "max phrase stored");
        equal(WakeStore.MAX_ALIASES, maxWake.findWakeWord("max").aliases.length(), "max aliases stored");
        equal(WakeStore.MAX_PROFILE_ID, maxWake.findWakeWord("max").profileId.length(), "max profile id stored");
        equal(WakeStore.MAX_PROMPT, maxWake.findWakeWord("max").prompt.length(), "max prompt stored");

        MapBytes capBytes = new MapBytes();
        WakeStore cap = new WakeStore(capBytes);
        for (int i = 0; i < WakeStore.MAX_WAKE_WORDS; i++)
            equal(null, addProblem(cap, word("w" + i, "Word " + i, "p1")), "add word " + i);
        equal(WakeStore.MAX_WAKE_WORDS, cap.wakeWords().size(), "max wake words stored");
        equal("Too many wake words (max 40).", addProblem(cap, word("over", "Overflow", "p1")), "over max wake words rejected");
        WakeStore.WakeWord atCap = cap.findWakeWord("w0");
        atCap.aliases = "alias";
        equal(null, updateProblem(cap, atCap), "updating at max count is allowed");
        check(cap.removeWakeWord("w1"), "remove one word");
        equal(null, addProblem(cap, word("new", "New phrase", "p1")), "adding after remove is allowed");
        equal(WakeStore.MAX_WAKE_WORDS, cap.wakeWords().size(), "count returns to max");

        MapBytes conflictBytes = new MapBytes();
        WakeStore conflict = new WakeStore(conflictBytes);
        WakeStore.WakeWord withVariants = new WakeStore.WakeWord("c1");
        withVariants.phrase = "Hey Computer";
        withVariants.variants = true;
        withVariants.profileId = "p1";
        equal(null, addProblem(conflict, withVariants), "variants word added");
        equal("Two wake words sound identical: hey computer",
            addProblem(conflict, word("c2", "hey computer", "p1")), "overlapping expanded phrase rejected");

        MapBytes phoneticBytes = new MapBytes();
        WakeStore phonetic = new WakeStore(phoneticBytes);
        equal(null, addProblem(phonetic, word("p1", "ok computer", "p1")), "first homophone added");
        equal(null, addProblem(phonetic, word("p2", "okay computer", "p1")), "second homophone added as distinct text");
        Map<String,String> dict = new HashMap<>();
        dict.put("OK", "OW2 K EY1");
        dict.put("OKAY", "OW2 K EY1");
        dict.put("COMPUTER", "K AH0 M P Y UW1 T ER0");
        String conflictMessage = phonetic.keywordProblem(phonetic.wakeWords(), dict);
        check(conflictMessage != null && conflictMessage.contains("Two routes sound identical"), "phonetic conflict detected: " + conflictMessage);
        boolean threw = false;
        try { phonetic.keywords(phonetic.wakeWords(), dict); }
        catch (IllegalArgumentException expected) { threw = true; }
        check(threw, "keyword encoding rejects phonetic conflict");
        boolean emptyThrew = false;
        try { new WakeStore(new MapBytes()).keywords(Collections.<WakeStore.WakeWord>emptyList(), dict); }
        catch (IllegalArgumentException expected) { emptyThrew = "Add at least one wake word.".equals(expected.getMessage()); }
        check(emptyThrew, "no wake words is rejected");
    }

    static void settingsAndConditions() {
        MapBytes bytes = new MapBytes();
        WakeStore wake = new WakeStore(bytes);
        WakeStore.Settings s = wake.settings();
        s.enabled = true;
        s.sensitivity = 9;
        s.vad = true;
        s.testMode = true;
        s.autoRearm = false;
        s.rearmGrace = 90;
        s.bluetooth = true;
        s.address = "AA:BB:CC:DD:EE:FF";
        s.device = "Phone";
        s.wifi = true;
        s.ssid = "  Home Net  ";
        s.charging = true;
        s.any = true;
        equal(null, WakeStore.settingsProblem(s), "valid conditions accepted");
        int before = bytes.commits;
        wake.saveSettings(s);
        equal(before + 1, bytes.commits, "saving settings is one commit");
        WakeStore.Settings saved = wake.settings();
        check(saved.enabled && saved.vad && saved.testMode && !saved.autoRearm, "setting flags persist");
        equal(2, saved.sensitivity, "sensitivity clamped high");
        equal(60, saved.rearmGrace, "grace clamped high");
        equal("Home Net", saved.ssid, "ssid trimmed");
        equal("AA:BB:CC:DD:EE:FF", saved.address, "address kept");
        equal("Phone", saved.device, "device kept");
        check(saved.bluetooth && saved.wifi && saved.charging && saved.any, "condition flags persist");
        int afterSave = bytes.commits;
        WakeStore reloaded = new WakeStore(bytes);
        equal(afterSave, bytes.commits, "settings reload writes nothing");
        equal("Home Net", reloaded.settings().ssid, "settings reload");
        reloaded.saveSettings(reloaded.settings());
        equal(afterSave, bytes.commits, "unchanged settings do not write");
        WakeStore.Settings low = reloaded.settings();
        low.sensitivity = -4;
        low.rearmGrace = 1;
        reloaded.saveSettings(low);
        equal(0, reloaded.settings().sensitivity, "sensitivity clamped low");
        equal(3, reloaded.settings().rearmGrace, "grace clamped low");

        WakeStore.Settings badBluetooth = new WakeStore.Settings();
        badBluetooth.bluetooth = true;
        equal("Choose a paired Bluetooth device.", WakeStore.settingsProblem(badBluetooth), "missing bluetooth address rejected");
        badBluetooth.address = "not-a-mac";
        equal("Choose a paired Bluetooth device.", saveProblem(wake, badBluetooth), "malformed bluetooth address rejected");
        WakeStore.Settings badWifi = new WakeStore.Settings();
        badWifi.wifi = true;
        badWifi.ssid = "   ";
        equal("Enter your Wi-Fi network name.", saveProblem(wake, badWifi), "blank ssid rejected");
        badWifi.ssid = fill('s', 129);
        equal("Enter your Wi-Fi network name.", saveProblem(wake, badWifi), "long ssid rejected");
        badWifi.ssid = "Network";
        equal(null, WakeStore.settingsProblem(badWifi), "valid ssid accepted");

        MapBytes corrupted = new MapBytes();
        corrupted.map.put("wake.enabled", "yes");
        corrupted.map.put("wake.sensitivity", "9");
        corrupted.map.put("wake.vad", "garbage");
        corrupted.map.put("wake.test_mode", "1");
        corrupted.map.put("wake.auto_rearm", "0");
        corrupted.map.put("wake.rearm_grace", "999");
        corrupted.map.put("wake.contexts.bluetooth", "1");
        corrupted.map.put("wake.contexts.wifi", "0");
        corrupted.map.put("wake.contexts.charging", "1");
        corrupted.map.put("wake.contexts.any", "1");
        corrupted.map.put("wake.contexts.address", "");
        corrupted.map.put("wake.contexts.ssid", "  Home  ");
        corrupted.map.put("wake.rearm_grace", "999");
        int beforeCorrupt = corrupted.commits;
        WakeStore cw = new WakeStore(corrupted);
        equal(beforeCorrupt, corrupted.commits, "corrupted settings load writes nothing");
        WakeStore.Settings cs = cw.settings();
        check(!cs.enabled, "corrupt enabled defaults false");
        equal(2, cs.sensitivity, "out-of-range sensitivity clamped");
        check(!cs.vad, "corrupt bool defaults false");
        check(cs.testMode && !cs.autoRearm, "valid flags among corrupt remain");
        equal(60, cs.rearmGrace, "corrupt grace clamped");
        check(cs.bluetooth && !cs.wifi && cs.charging && cs.any, "condition booleans loaded");
        equal("Home", cs.ssid, "stored ssid trimmed");
        check(WakeStore.settingsProblem(cs) != null, "loaded invalid conditions still report problem");
        check(WakeStore.settingsProblem(cs).equals("Choose a paired Bluetooth device."), "the loaded bluetooth condition needs an address");

        corrupted.map.put("wake.sensitivity", "nope");
        corrupted.map.put("wake.rearm_grace", "nope");
        corrupted.map.put("wake.auto_rearm", "junk");
        WakeStore.Settings fallback = new WakeStore(corrupted).settings();
        equal(0, fallback.sensitivity, "non-numeric sensitivity defaults");
        equal(10, fallback.rearmGrace, "non-numeric grace defaults");
        check(fallback.autoRearm, "non-zero corrupt auto-rearm defaults true");

        WakeStore.Settings all = new WakeStore.Settings();
        all.bluetooth = true;
        all.wifi = true;
        check(WakeStore.conditionsMatch(all, true, true, false), "ALL matches both enabled conditions");
        check(!WakeStore.conditionsMatch(all, true, false, false), "ALL requires every enabled condition");
        all.any = true;
        check(WakeStore.conditionsMatch(all, false, true, false), "ANY matches one enabled condition");
        check(!WakeStore.conditionsMatch(all, false, false, false), "ANY needs one match");
        check(WakeStore.conditionsMatch(new WakeStore.Settings(), false, false, false), "no conditions is unrestricted");
    }

    static void personalization() {
        MapBytes bytes = new MapBytes();
        WakeStore wake = new WakeStore(bytes);
        wake.addWakeWord(word("w1", "Computer", "p1"));
        short[] pcm = phrase(new int[]{350, 900, 500, 1300}, 120, 500, 1.0);
        equal("Choose a wake word first.", wake.addPersonalization("missing", true, pcm), "missing wake word rejected");
        equal("No speech detected. Speak clearly and try again.",
            wake.addPersonalization("w1", true, new short[16000]), "silent clip rejected");
        int before = bytes.commits;
        equal(null, wake.addPersonalization("w1", false, pcm), "negative first accepted");
        equal(before + 1, bytes.commits, "adding a template is one commit");
        check(wake.personalization("w1") == null, "negative-only profile has no loadable positives");
        equal(null, wake.addPersonalization("w1", true, pcm), "first positive accepted");
        check(!wake.personalization("w1").eligible(), "one positive not eligible");
        equal(null, wake.addPersonalization("w1", true, pcm), "second positive accepted");
        WakeStore.Personalization p = wake.personalization("w1");
        check(p.eligible(), "two positives are eligible");
        equal(2, p.positives.size(), "positive count");
        equal(1, p.negatives.size(), "negative count preserved from before positives");
        check(p.threshold >= 0.8f && p.threshold <= 4f, "threshold calibrated");
        check(p.bytes() > 0, "template payload has size");
        equal(p.bytes(), wake.personalizationBytes("w1"), "personalization bytes reported");
        check(wake.personalizationEligible("w1"), "eligibility helper");
        int afterAdd = bytes.commits;
        WakeStore reloaded = new WakeStore(bytes);
        equal(afterAdd, bytes.commits, "personalization reload writes nothing");
        equal(2, reloaded.personalization("w1").positives.size(), "positives reload");
        equal(1, reloaded.personalization("w1").negatives.size(), "negatives reload");
        WakeStore.WakeWord edit = reloaded.findWakeWord("w1");
        edit.phrase = "Computer please";
        reloaded.updateWakeWord(edit);
        check(reloaded.personalization("w1") != null, "phrase edit keeps templates by id");
        for (int i = 2; i < WakeStore.MAX_POSITIVES; i++)
            equal(null, reloaded.addPersonalization("w1", true, pcm), "positive " + (i + 1));
        equal("Already have 5 positive examples. Clear examples to start over.",
            reloaded.addPersonalization("w1", true, pcm), "positive cap");
        for (int i = 1; i < WakeStore.MAX_NEGATIVES; i++)
            equal(null, reloaded.addPersonalization("w1", false, pcm), "negative " + (i + 1));
        equal("Already have 5 negative examples. Clear examples to start over.",
            reloaded.addPersonalization("w1", false, pcm), "negative cap");
        int beforeClear = bytes.commits;
        reloaded.clearPersonalization("w1");
        equal(beforeClear + 1, bytes.commits, "clearing templates is one commit");
        check(reloaded.personalization("w1") == null && bytes.map.get("wake.personal.w1") == null, "clear removes templates");
        int afterClear = bytes.commits;
        reloaded.clearPersonalization("w1");
        equal(afterClear, bytes.commits, "clearing missing templates writes nothing");
        equal(null, reloaded.addPersonalization("w1", true, pcm), "template re-added before word deletion");
        check(bytes.map.containsKey("wake.personal.w1"), "template key exists");
        check(reloaded.removeWakeWord("w1"), "remove wake word");
        check(!bytes.map.containsKey("wake.personal.w1"), "removing wake word deletes its templates");
        check(new WakeStore(bytes).personalization("w1") == null, "deleted word templates stay gone");

        MapBytes corrupt = new MapBytes();
        corrupt.map.put("wake.personal.w1", "not json");
        check(new WakeStore(corrupt).personalization("w1") == null, "corrupt template JSON ignored");
        WakeTemplate template = WakeTemplate.fromPcm(pcm);
        LinkedHashMap<String,Object> map = new LinkedHashMap<>();
        map.put("positives", Arrays.asList(template.encode(), "not-a-template", 5));
        map.put("negatives", "not-a-list");
        map.put("threshold", "bad");
        corrupt.map.put("wake.personal.w1", Grants.canonical(map));
        WakeStore.Personalization loaded = new WakeStore(corrupt).personalization("w1");
        check(loaded != null, "valid template survives corrupt siblings");
        equal(1, loaded.positives.size(), "bad templates skipped");
        equal(0, loaded.negatives.size(), "bad negatives list defaults empty");
        check(loaded.threshold > 0f && Float.isFinite(loaded.threshold), "bad threshold recalibrated");
    }

    static void speakerProfile() {
        MapBytes bytes = new MapBytes();
        WakeStore wake = new WakeStore(bytes);
        equal("No speaker embedding to save.", wake.addSpeakerSample(null), "null speaker sample rejected");
        equal("No speaker embedding to save.", wake.addSpeakerSample(new float[0]), "empty speaker sample rejected");
        check(wake.speakerProfile() == null && !wake.speakerReady(), "starts unenrolled");
        float[] e1 = new float[]{1f, 0.1f}, e2 = new float[]{0.9f, 0.2f}, e3 = new float[]{1.1f, 0.05f};
        int before = bytes.commits;
        equal(null, wake.addSpeakerSample(e1), "first sample accepted");
        equal(before + 1, bytes.commits, "adding speaker sample is one commit");
        check(wake.speakerProfile() != null && !wake.speakerReady(), "one sample not ready");
        equal(null, wake.addSpeakerSample(e2), "second sample accepted");
        check(!wake.speakerReady(), "two samples not ready");
        equal(null, wake.addSpeakerSample(e3), "third sample accepted");
        check(wake.speakerReady(), "three samples ready");
        SpeakerProfile profile = wake.speakerProfile();
        equal(2, profile.dim, "speaker dimension");
        check(profile.verify(e1), "owner accepted");
        check(!profile.verify(new float[]{-1f, -0.1f}), "other rejected");
        equal(SpeakerProfile.DEFAULT_THRESHOLD, profile.threshold, "default speaker threshold");
        check(Math.abs(profile.samples.get(0)[0] - (1f / (float) Math.sqrt(1.01))) < 1e-5f, "sample stored normalized");
        int afterAdd = bytes.commits;
        WakeStore reloaded = new WakeStore(bytes);
        equal(afterAdd, bytes.commits, "speaker profile reload writes nothing");
        equal(3, reloaded.speakerProfile().count(), "samples reload");
        equal(null, reloaded.addSpeakerSample(e1), "fourth sample accepted");
        equal(null, reloaded.addSpeakerSample(e1), "fifth sample accepted");
        equal("Already have 5 voice samples. Reset the profile to re-enroll.",
            reloaded.addSpeakerSample(e1), "speaker cap");
        equal("Stored voice profile uses a different embedding size. Reset the profile first.",
            reloaded.addSpeakerSample(new float[]{1f, 2f, 3f}), "speaker dimension mismatch");
        int beforeReset = bytes.commits;
        reloaded.resetSpeaker();
        equal(beforeReset + 1, bytes.commits, "speaker reset is one commit");
        check(reloaded.speakerProfile() == null && !bytes.map.containsKey("wake.speaker"), "speaker reset removes profile");
        int afterReset = bytes.commits;
        reloaded.resetSpeaker();
        equal(afterReset, bytes.commits, "resetting missing speaker writes nothing");

        MapBytes corrupt = new MapBytes();
        corrupt.map.put("wake.speaker", "not json");
        check(new WakeStore(corrupt).speakerProfile() == null, "corrupt speaker JSON ignored");
        check(new WakeStore(corrupt).hasSpeakerProfile(), "corrupt speaker record still counts as existing");
        LinkedHashMap<String,Object> bad = new LinkedHashMap<>();
        bad.put("version", 2);
        bad.put("model", SpeakerProfile.MODEL);
        bad.put("dim", 2);
        bad.put("samples", Arrays.asList(SpeakerProfile.encode(e1)));
        corrupt.map.put("wake.speaker", Grants.canonical(bad));
        check(new WakeStore(corrupt).speakerProfile() == null, "wrong speaker version ignored");
        bad.put("version", 1);
        bad.put("model", "other");
        corrupt.map.put("wake.speaker", Grants.canonical(bad));
        check(new WakeStore(corrupt).speakerProfile() == null, "wrong speaker model ignored");
        bad.put("model", SpeakerProfile.MODEL);
        bad.put("samples", Arrays.asList("not-base64"));
        corrupt.map.put("wake.speaker", Grants.canonical(bad));
        check(new WakeStore(corrupt).speakerProfile() == null, "corrupt speaker sample ignored");
        bad.put("samples", Arrays.asList(SpeakerProfile.encode(new float[]{1f, 2f, 3f})));
        corrupt.map.put("wake.speaker", Grants.canonical(bad));
        check(new WakeStore(corrupt).speakerProfile() == null, "speaker sample dimension mismatch ignored");
        List<Object> tooMany = new ArrayList<>();
        for (int i = 0; i < SpeakerProfile.MAX_SAMPLES + 1; i++) tooMany.add(SpeakerProfile.encode(e1));
        bad.put("samples", tooMany);
        corrupt.map.put("wake.speaker", Grants.canonical(bad));
        check(new WakeStore(corrupt).speakerProfile() == null, "over-cap speaker samples ignored");
    }

    static void diagnostics() {
        MapBytes bytes = new MapBytes();
        WakeStore wake = new WakeStore(bytes);
        WakeStore.Event match = wake.addDiagnostic("match", "Wake phrase detected", "Computer", "hey computer", 12.5, true);
        check(!match.id.isEmpty(), "event id assigned");
        check(match.timestamp > 0, "event timestamp set");
        equal("match", match.kind, "event kind");
        equal("Wake phrase detected", match.detail, "event detail");
        equal("Computer", match.route, "event route");
        equal("hey computer", match.alias, "event alias");
        equal(12.5, match.inferenceMs, "event inference timing");
        check(match.testMatch, "test match flag");
        equal("", wake.observe(match.id, "correct"), "observe correct accepted");
        int afterAdd = bytes.commits;
        WakeStore reloaded = new WakeStore(bytes);
        equal(afterAdd, bytes.commits, "diagnostics reload writes nothing");
        equal(1, reloaded.diagnostics().size(), "diagnostic event reloads");
        equal("correct", reloaded.diagnostics().get(0).observation, "observation reloads");
        equal(TestObservations.ERROR_INVALID, reloaded.observe(match.id, "something"), "invalid observation result");
        equal(TestObservations.ERROR_MISSING, reloaded.observe("no-such", "correct"), "unknown event id");
        equal(TestObservations.ERROR_MISSING, reloaded.observe("", "correct"), "blank event id");
        WakeStore.Event plain = reloaded.addDiagnostic("match", "Untested match", "Computer", null, 1.0, false);
        equal(TestObservations.ERROR_NOT_TEST_MATCH, reloaded.observe(plain.id, "correct"), "non-test event cannot be observed");
        WakeStore.Event falseTrigger = reloaded.addDiagnostic("match", "Wake phrase detected", "Computer", null, 2.0, true);
        equal("", reloaded.observe(falseTrigger.id, "false-trigger"), "false trigger mark accepted");
        WakeStore.Event missed = reloaded.missed("Computer");
        equal(TestObservations.KIND_MISSED, missed.kind, "missed event kind");
        equal(TestObservations.MISSED_DETAIL, missed.detail, "missed event detail");
        equal("Computer", missed.route, "missed event route");
        TestObservations.Summary summary = reloaded.observations();
        equal(1, summary.correct, "summary correct");
        equal(1, summary.falseTriggers, "summary false triggers");
        equal(1, summary.missed, "summary missed");
        WakeStore.Event perf = reloaded.addPerformance("cap1", 2500, 1000, 100, 30, 45, 80, 75, true, true, false, true);
        equal("Capture ended · 10% frames to KWS · 2 s · VAD on", perf.detail, "performance detail");
        equal("cap1", perf.captureId, "performance capture id");
        equal(2500L, perf.durationMs, "performance duration");
        equal(1000L, perf.audioFrames, "performance audio frames");
        equal(100L, perf.keywordFrames, "performance keyword frames");
        equal(30L, perf.threadCpuMs, "performance thread cpu");
        equal(45L, perf.processCpuMs, "performance process cpu");
        check(perf.vadRequested && perf.vadActive && !perf.testMode && perf.finished, "performance flags");
        equal(80, perf.batteryStartPercent.intValue(), "start battery");
        equal(75, perf.batteryPercent.intValue(), "battery");
        WakeStore.Event perf2 = reloaded.addPerformance("cap2", 1000, 1000, 0, 0, 0, -1, 101, true, false, true, false);
        equal("Capture checkpoint · 0% frames to KWS · 1 s · VAD fallback", perf2.detail, "unfinished performance detail");
        check(perf2.batteryStartPercent == null && perf2.batteryPercent == null, "out-of-range battery omitted");
        WakeStore reopened = new WakeStore(bytes);
        WakeStore.Event loadedPerf = null;
        for (WakeStore.Event e : reopened.diagnostics()) if ("cap2".equals(e.captureId)) loadedPerf = e;
        check(loadedPerf != null, "performance event reloads");
        equal(perf2.detail, loadedPerf.detail, "performance detail reloads");
        check(loadedPerf.batteryStartPercent == null && loadedPerf.batteryPercent == null, "omitted battery reloads absent");
        check(loadedPerf.captureId != null && loadedPerf.vadRequested && !loadedPerf.vadActive && loadedPerf.testMode && !loadedPerf.finished, "performance flags reload");
        List<Object> exported = array(reopened.diagnosticsJson());
        equal(reopened.diagnostics().size(), exported.size(), "diagnostics JSON export has all events");
        equal("cap2", objectAt(exported, 0).get("captureId"), "export is newest first");
        equal(32L, ((Number) objectAt(exported, 0).get("frameMs")).longValue(), "export includes frameMs 32");
        int beforeClear = bytes.commits;
        reopened.clearDiagnostics();
        equal(beforeClear + 1, bytes.commits, "clearing diagnostics is one commit");
        check(reopened.diagnostics().isEmpty() && reopened.diagnosticsJson().equals("[]") && bytes.map.get("wake.diagnostics") == null, "diagnostics cleared");
        int afterClear = bytes.commits;
        reopened.clearDiagnostics();
        equal(afterClear, bytes.commits, "clearing empty diagnostics writes nothing");

        MapBytes capBytes = new MapBytes();
        WakeStore capped = new WakeStore(capBytes);
        for (int i = 1; i <= 105; i++) capped.addDiagnostic("match", "e" + i, null, null, null);
        equal(100, capped.diagnostics().size(), "diagnostics bounded to 100");
        equal("e105", capped.diagnostics().get(0).detail, "newest event first");
        equal("e6", capped.diagnostics().get(99).detail, "oldest kept event");
        WakeStore cappedReload = new WakeStore(capBytes);
        equal(100, cappedReload.diagnostics().size(), "bounded diagnostics reload");
        equal("e105", cappedReload.diagnostics().get(0).detail, "reloaded order newest first");

        MapBytes corrupt = new MapBytes();
        corrupt.map.put("wake.diagnostics", "{bad");
        check(new WakeStore(corrupt).diagnostics().isEmpty(), "corrupt diagnostics JSON ignored");
        corrupt.map.put("wake.diagnostics", "[null,5,{\"id\":\"ok\",\"kind\":\"match\",\"detail\":\"kept\",\"testMatch\":true}]");
        WakeStore loaded = new WakeStore(corrupt);
        equal(1, loaded.diagnostics().size(), "valid event among corrupt entries survives");
        equal("ok", loaded.diagnostics().get(0).id, "valid event id");
        equal("kept", loaded.diagnostics().get(0).detail, "valid event detail");
        check(loaded.diagnostics().get(0).testMatch, "valid event test flag");
        StringBuilder many = new StringBuilder("[");
        for (int i = 0; i < 120; i++) {
            if (i > 0) many.append(',');
            many.append("{\"id\":\"id").append(i).append("\",\"kind\":\"match\",\"detail\":\"d").append(i).append("\"}");
        }
        many.append(']');
        corrupt.map.put("wake.diagnostics", many.toString());
        equal(100, new WakeStore(corrupt).diagnostics().size(), "over-size stored diagnostics capped in memory");
    }

    static void biometricExclusion() {
        MapBytes bytes = new MapBytes();
        WakeStore wake = new WakeStore(bytes);
        wake.addWakeWord(word("w1", "Computer", "p1"));
        short[] pcm = phrase(new int[]{350, 900, 500, 1300}, 120, 500, 1.0);
        wake.addPersonalization("w1", true, pcm);
        wake.addPersonalization("w1", true, pcm);
        float[] embedding = new float[]{1f, 0.1f};
        wake.addSpeakerSample(embedding);
        WakeStore.Event e = wake.addDiagnostic("match", "Wake phrase detected", "Computer", null, 1.0, true);
        wake.observe(e.id, "false_trigger");
        check(bytes.map.containsKey("wake.personal.w1") && bytes.map.containsKey("wake.speaker"), "biometric records are stored in app-private store keys");
        String template = WakeTemplate.fromPcm(pcm).encode();
        String speaker = SpeakerProfile.encode(SpeakerProfile.normalize(embedding));
        String export = wake.diagnosticsJson();
        check(!export.contains(template), "diagnostics export omits personalisation templates");
        check(!export.contains(speaker), "diagnostics export omits speaker embeddings");
        check(!export.contains("positives") && !export.contains("samples") && !export.contains("threshold"), "diagnostics export omits biometric structure");
        equal(1, array(export).size(), "diagnostics export has only the log event");
    }

    static void profileRenameAndDelete() throws Exception {
        MapBytes bytes = new MapBytes();
        Secrets secrets = new Secrets();
        Store store = Store.load(bytes, secrets, null);
        Store.Provider provider = store.addProvider("OpenRouter", "https://openrouter.ai/api/v1", "sk");
        Store.Profile work = store.addProfile("Work", "Be brief.", provider.id, "m1", "medium");
        store.addProfile("Other", "", provider.id, "m2", "low");
        WakeStore wake = new WakeStore(bytes);
        wake.addWakeWord(word("w1", "Computer", work.id));

        store.updateProfile(work.id, "Renamed", "Be brief.", provider.id, "m1", "medium");
        Store renamedStore = Store.load(bytes, secrets, null);
        WakeStore renamedWake = new WakeStore(bytes);
        WakeStore.WakeWord saved = renamedWake.findWakeWord("w1");
        equal(work.id, saved.profileId, "wake word stores the profile id, not the name");
        equal("Renamed", renamedStore.findProfile(saved.profileId).name, "profile renamed");
        check(!WakeStore.profileMissing(renamedStore, saved), "renamed profile still found through its id");
        equal(null, WakeStore.launchProblem(renamedStore, saved), "renamed profile launchable");
        equal(1, renamedWake.launchable(renamedStore).size(), "launchable includes renamed profile's word");

        renamedStore.removeProfile(work.id);
        Store deletedStore = Store.load(bytes, secrets, null);
        WakeStore deletedWake = new WakeStore(bytes);
        WakeStore.WakeWord orphan = deletedWake.findWakeWord("w1");
        check(orphan != null, "wake word stays after its profile is deleted");
        check(WakeStore.profileMissing(deletedStore, orphan), "deleted profile is reported missing");
        equal("profile missing", WakeStore.launchProblem(deletedStore, orphan), "launch problem wording");
        check(deletedWake.launchable(deletedStore).isEmpty(), "a word with a missing profile is never launchable");
        equal(1, new WakeStore(bytes).wakeWords().size(), "orphan wake word persists across reload");
        Map<String,String> dict = new HashMap<>();
        dict.put("COMPUTER", "K AH0 M P Y UW1 T ER0");
        boolean noLaunchable = false;
        try { deletedWake.keywords(deletedStore, dict); }
        catch (IllegalArgumentException expected) {
            noLaunchable = "Add at least one wake word.".equals(expected.getMessage());
        }
        check(noLaunchable, "keywords for a store with only missing-profile words is rejected");
        WakeStore.WakeWord editable = deletedWake.findWakeWord("w1");
        editable.phrase = "Computer next";
        deletedWake.updateWakeWord(editable);
        equal("Computer next", new WakeStore(bytes).findWakeWord("w1").phrase, "orphan wake word remains editable");
    }
}
