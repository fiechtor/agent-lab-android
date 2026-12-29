package nl.fiechtor.agent;

import java.io.File;
import java.util.*;

// Pure-Java catalog of downloadable on-device speech models. Adding a Piper voice is
// adding an entry here; the speaker, Settings and download UI work from the catalog.
final class SpeechModels {
    static final String FAMILY_SUPERTONIC = "supertonic", FAMILY_PIPER = "piper";
    static final String ENGINE_SUPERTONIC = "on-device:supertonic-3", ENGINE_PIPER = "on-device:piper";
    static final String ROOT_DIR = "speech-models";
    private static final String RELEASE = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/";

    static final class ModelVoice {
        final String id, label, language;
        final int sid;
        ModelVoice(String id, String label, String language, int sid) {
            this.id = id; this.label = label; this.language = language; this.sid = sid;
        }
        String name() { return label; }
    }

    static final class Entry {
        final String id, family, name, url, sha256, unpackedNote, espeakVoice, modelFile;
        final long bytes;
        final String[] languages;
        final ModelVoice[] voices;

        Entry(String id, String family, String name, long bytes, String sha256, String unpackedNote,
                String[] languages, ModelVoice[] voices, String espeakVoice, String modelFile) {
            this.id = id; this.family = family; this.name = name;
            this.url = RELEASE + id + ".tar.bz2";
            this.bytes = bytes; this.sha256 = sha256; this.unpackedNote = unpackedNote;
            this.languages = languages.clone(); this.voices = voices.clone();
            this.espeakVoice = espeakVoice == null ? "" : espeakVoice;
            this.modelFile = modelFile == null ? "" : modelFile;
        }
        boolean piper() { return FAMILY_PIPER.equals(family); }
    }

    private static final ModelVoice[] SUPERTONIC_VOICES = {
        new ModelVoice("Female 1", "Female 1", "", 0),
        new ModelVoice("Female 2", "Female 2", "", 1),
        new ModelVoice("Female 3", "Female 3", "", 2),
        new ModelVoice("Female 4", "Female 4", "", 3),
        new ModelVoice("Female 5", "Female 5", "", 4),
        new ModelVoice("Male 1", "Male 1", "", 5),
        new ModelVoice("Male 2", "Male 2", "", 6),
        new ModelVoice("Male 3", "Male 3", "", 7),
        new ModelVoice("Male 4", "Male 4", "", 8),
        new ModelVoice("Male 5", "Male 5", "", 9)
    };

    private static Entry piper(String name, String language, String espeakVoice, String archiveVoice,
            long bytes, String sha256) {
        String id = "vits-piper-" + archiveVoice;
        return new Entry(id, FAMILY_PIPER, name, bytes, sha256, "",
            new String[]{language}, new ModelVoice[]{new ModelVoice(name, name, language, 0)},
            espeakVoice, archiveVoice + ".onnx");
    }

    private static final Entry SUPERTONIC = new Entry(
        "sherpa-onnx-supertonic-3-tts-int8-2026-05-11", FAMILY_SUPERTONIC, "Supertonic 3",
        128774318L, "82fa96f91c4ef8abaae3a14a3f4153facf88bed821d1f7331cec2700f432c427",
        "about 145 MB unpacked", new String[]{"en", "nl"}, SUPERTONIC_VOICES, "", "");

    private static final List<Entry> CATALOG = Collections.unmodifiableList(Arrays.asList(
        SUPERTONIC,
        piper("Lessac", "en-US", "en-us", "en_US-lessac-medium", 67230653L,
            "9e3febfacf0abf4270172d2958bcec246032b7e88efc2720840cc80c93de334e"),
        piper("Ryan", "en-US", "en-us", "en_US-ryan-medium", 67213100L,
            "c546af78b6395b4e7c4ce1ed899438b64426a362f5d4ec5fecd090ded9ad7505"),
        piper("Amy", "en-US", "en-us", "en_US-amy-medium", 67223746L,
            "9a5d1fc497f85e8022b785bff5f8105203b1e33099ee6265203efc70b0cb0264"),
        piper("Alba", "en-GB", "en-gb-x-rp", "en_GB-alba-medium", 67212349L,
            "fcd45962906933eec4431d3688f7d74aaac8713c87c6717f91fd3b23463aa1a1"),
        piper("Cori", "en-GB", "en", "en_GB-cori-medium", 67257412L,
            "49c9a5361bbdd95d7ca9687c4de11e5908481f65e7c7c368960df79949fdac2b"),
        piper("Pim", "nl-NL", "nl", "nl_NL-pim-medium", 67240538L,
            "e78ed301bf6fc66561a04c110754cd6928d772630a3b80b09a83f89410130171"),
        piper("Ronnie", "nl-NL", "nl", "nl_NL-ronnie-medium", 67194164L,
            "d2cc688abf46054eba1d47b3b1406c742ccf66732cd47998a3ee727c1b96c09f"),
        piper("Nathalie", "nl-BE", "nl", "nl_BE-nathalie-medium", 67226472L,
            "c7484313abea395243e872196bc75181c07aad8120b8a61e0f6f4b3863b6a7c8")
    ));

    // A load failure is kept until a new download, delete or successful load clears it.
    private static final Map<String,String> FAILURES = new HashMap<>();

    private SpeechModels() {}

    static List<Entry> catalog() { return CATALOG; }
    static List<Entry> piperEntries() {
        ArrayList<Entry> out = new ArrayList<>();
        for (Entry e : CATALOG) if (e.piper()) out.add(e);
        return out;
    }
    static Entry entry(String id) {
        if (id == null) return null;
        for (Entry e : CATALOG) if (e.id.equals(id)) return e;
        return null;
    }
    static Entry supertonic() { return SUPERTONIC; }

    static boolean isModelEngine(String engine) {
        return ENGINE_SUPERTONIC.equals(engine) || ENGINE_PIPER.equals(engine);
    }
    static String[] modelEngines() {
        return new String[]{ENGINE_SUPERTONIC, ENGINE_PIPER};
    }
    static String engineLabel(String engine) {
        if (engine == null || engine.trim().isEmpty()) return "System default";
        String value = engine.trim();
        if (ENGINE_SUPERTONIC.equals(value)) return "Supertonic 3 (on-device)";
        if (ENGINE_PIPER.equals(value)) return "Piper (on-device)";
        return value;
    }
    static String engineForFamily(String family) {
        return FAMILY_PIPER.equals(family) ? ENGINE_PIPER : FAMILY_SUPERTONIC.equals(family) ? ENGINE_SUPERTONIC : "";
    }

    static String baseLanguage(String language) {
        String value = Voice.normalizeLanguage(language);
        int dash = value.indexOf('-');
        return (dash < 0 ? value : value.substring(0, dash)).toLowerCase(Locale.ROOT);
    }
    static boolean supportsLanguage(Entry entry, String language) {
        String base = baseLanguage(language);
        for (String supported : entry.languages) {
            String tag = supported == null ? "" : supported.trim().toLowerCase(Locale.ROOT);
            int dash = tag.indexOf('-');
            if ((dash < 0 ? tag : tag.substring(0, dash)).equals(base)) return true;
        }
        return false;
    }
    static boolean supportsLanguage(Entry entry, String language, boolean exact) {
        if (!exact) return supportsLanguage(entry, language);
        String tag = Voice.normalizeLanguage(language);
        for (String supported : entry.languages) if (tag.equalsIgnoreCase(supported)) return true;
        return false;
    }
    static String supertonicLanguage(String language) {
        return "nl".equals(baseLanguage(language)) ? "nl" : "en";
    }

    static List<String> voiceNames(String engine, String language) {
        ArrayList<String> out = new ArrayList<>();
        if (ENGINE_SUPERTONIC.equals(engine)) {
            if (!supportsLanguage(SUPERTONIC, language)) return out;
            for (ModelVoice v : SUPERTONIC.voices) out.add(v.label);
        } else if (ENGINE_PIPER.equals(engine)) {
            for (Entry e : CATALOG) if (e.piper() && supportsLanguage(e, language)) out.add(e.voices[0].label);
        }
        return out;
    }

    static Entry entryFor(String engine, String language, String voiceName) {
        if (ENGINE_SUPERTONIC.equals(engine)) return SUPERTONIC;
        if (!ENGINE_PIPER.equals(engine)) return null;
        if (voiceName != null && !voiceName.trim().isEmpty()) {
            for (Entry e : CATALOG) {
                if (!e.piper()) continue;
                for (ModelVoice v : e.voices) if (v.id.equalsIgnoreCase(voiceName.trim()) || v.label.equalsIgnoreCase(voiceName.trim()))
                    return e;
            }
        }
        for (Entry e : CATALOG) if (e.piper() && supportsLanguage(e, language, true)) return e;
        for (Entry e : CATALOG) if (e.piper() && supportsLanguage(e, language)) return e;
        for (Entry e : CATALOG) if (e.piper()) return e;
        return null;
    }

    static ModelVoice voiceFor(Entry entry, String voiceName) {
        if (entry == null || entry.voices.length == 0) return null;
        if (voiceName != null && !voiceName.trim().isEmpty()) {
            for (ModelVoice v : entry.voices)
                if (v.id.equalsIgnoreCase(voiceName.trim()) || v.label.equalsIgnoreCase(voiceName.trim())) return v;
        }
        return entry.voices[0];
    }

    static String voiceLabel(String voiceName, Entry entry) {
        ModelVoice v = voiceFor(entry, voiceName);
        return v == null ? (voiceName == null ? "" : voiceName) : v.label;
    }

    static File root(File filesDir) { return new File(filesDir, ROOT_DIR); }

    static List<String> requiredFiles(Entry entry) {
        if (entry.piper()) return Arrays.asList(entry.modelFile, "tokens.txt", "espeak-ng-data/phontab", "espeak-ng-data/phondata");
        return Arrays.asList("duration_predictor.int8.onnx", "text_encoder.int8.onnx", "vector_estimator.int8.onnx",
            "vocoder.int8.onnx", "tts.json", "unicode_indexer.bin", "voice.bin");
    }

    static boolean installed(File root, Entry entry) {
        if (entry == null || !ModelArchive.installed(root, entry.id, entry.sha256)) return false;
        File dir = new File(root, entry.id);
        for (String name : requiredFiles(entry)) if (!new File(dir, name).isFile()) return false;
        return true;
    }

    static int installedCount(File root) {
        int n = 0;
        for (Entry e : CATALOG) if (installed(root, e)) n++;
        return n;
    }

    static String languageLabel(String code) {
        if (code == null) return "";
        switch (code) {
            case "en": return "English";
            case "en-US": return "English (US)";
            case "en-GB": return "English (UK)";
            case "en-AU": return "English (Australia)";
            case "en-CA": return "English (Canada)";
            case "en-IN": return "English (India)";
            case "nl": return "Dutch";
            case "nl-NL": return "Dutch (Netherlands)";
            case "nl-BE": return "Dutch (Belgium)";
            default: return code;
        }
    }

    static String entryLabel(Entry entry) {
        if (entry == null) return "";
        if (!entry.piper()) return entry.name;
        return "Piper · " + entry.name;
    }

    static String entryLanguages(Entry entry) {
        StringBuilder b = new StringBuilder();
        for (String language : entry.languages) {
            if (b.length() > 0) b.append(" & ");
            b.append(languageLabel(language));
        }
        return b.toString();
    }

    static String entrySummary(Entry entry) {
        if (entry == null) return "";
        int voices = entry.voices.length;
        return entryLanguages(entry) + " · " + voices + (voices == 1 ? " voice" : " voices");
    }

    static String sizeLabel(long bytes) {
        if (bytes < 1_000_000L) return String.valueOf(bytes) + " bytes";
        double mb = bytes / 1_000_000.0;
        return String.format(Locale.US, "%.1f MB", mb);
    }

    static String sizeLine(Entry entry) {
        String line = sizeLabel(entry.bytes);
        if (entry.unpackedNote != null && !entry.unpackedNote.isEmpty()) line += ", " + entry.unpackedNote;
        return line;
    }

    static synchronized String loadFailure(String id) { return id == null ? null : FAILURES.get(id); }
    static synchronized void recordLoadFailure(String id, String message) {
        if (id == null) return;
        FAILURES.put(id, message == null || message.trim().isEmpty() ? "could not load" : message.trim());
    }
    static synchronized void clearLoadFailure(String id) { if (id != null) FAILURES.remove(id); }
    static synchronized void clearAllLoadFailures() { FAILURES.clear(); }

    // What Settings says when the chosen engine's model is missing or failed to load.
    static String fallbackNotice(String engine, String language, String voiceName, boolean installed, boolean failed) {
        if (!isModelEngine(engine)) return "";
        Entry entry = entryFor(engine, language, voiceName);
        if (entry == null) return "No speech model is available for this voice; Android's engine speaks instead.";
        String what = ENGINE_SUPERTONIC.equals(engine) ? entry.name : "Piper voice " + voiceLabel(voiceName, entry);
        if (!installed) return what + " is not downloaded; Android's engine speaks instead.";
        if (failed) return what + " could not be loaded; Android's engine speaks instead.";
        return "";
    }
}
