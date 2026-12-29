package nl.fiechtor.agent;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;

public class SpeechModelsTest {
    static int checks = 0;
    static void check(boolean ok, String message) {
        checks++;
        if (!ok) throw new AssertionError(message);
    }
    static void equal(Object expected, Object actual, String message) {
        check(expected == null ? actual == null : expected.equals(actual), message + " (expected " + expected + ", got " + actual + ")");
    }

    public static void main(String[] args) throws Exception {
        catalog();
        enginesAndVoices();
        installedAndFallback();
        System.out.println("SpeechModelsTest: " + checks + " checks passed.");
    }

    static void catalog() {
        List<SpeechModels.Entry> all = SpeechModels.catalog();
        equal(9, all.size(), "one Supertonic model and eight Piper voices");
        Set<String> ids = new HashSet<>();
        for (SpeechModels.Entry e : all) {
            check(ids.add(e.id), "unique id " + e.id);
            check(e.url.equals("https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/" + e.id + ".tar.bz2"),
                "pinned release URL for " + e.id);
            check(e.bytes > 0, "size for " + e.id);
            check(e.sha256.matches("[0-9a-f]{64}"), "sha256 for " + e.id);
            check(e.languages.length > 0, "languages for " + e.id);
            check(e.voices.length > 0, "voices for " + e.id);
            check(ModelArchive.validId(e.id), "model id is a safe folder name: " + e.id);
            check(!SpeechModels.installed(new File("/nonexistent-model-root"), e), "not installed from nowhere");
        }
        SpeechModels.Entry superb = SpeechModels.supertonic();
        equal("sherpa-onnx-supertonic-3-tts-int8-2026-05-11", superb.id, "Supertonic archive");
        equal(SpeechModels.FAMILY_SUPERTONIC, superb.family, "Supertonic family");
        equal(128774318L, superb.bytes, "Supertonic exact byte size");
        equal("82fa96f91c4ef8abaae3a14a3f4153facf88bed821d1f7331cec2700f432c427", superb.sha256, "Supertonic pinned sha");
        equal("about 145 MB unpacked", superb.unpackedNote, "unpacked size note");
        equal(10, superb.voices.length, "ten Supertonic voices");
        equal("Female 1", superb.voices[0].label, "F1 first");
        equal(0, superb.voices[0].sid, "F1 sid");
        equal("Female 5", superb.voices[4].label, "F5");
        equal("Male 1", superb.voices[5].label, "M1");
        equal("Male 5", superb.voices[9].label, "M5");
        equal(9, superb.voices[9].sid, "M5 sid");

        Set<String> piperNames = new LinkedHashSet<>();
        for (SpeechModels.Entry e : SpeechModels.piperEntries()) {
            equal(SpeechModels.FAMILY_PIPER, e.family, "Piper family");
            equal(1, e.voices.length, "one voice per Piper model");
            equal(e.voices[0].language, e.languages[0], "voice language stored on the entry");
            check(e.espeakVoice != null && !e.espeakVoice.isEmpty(), "espeak voice for " + e.id);
            check(e.modelFile.endsWith(".onnx"), "model file for " + e.id);
            piperNames.add(e.voices[0].label);
        }
        check(piperNames.containsAll(Arrays.asList("Lessac", "Ryan", "Amy", "Alba", "Cori", "Pim", "Ronnie", "Nathalie")),
            "all requested Piper voices are entries: " + piperNames);
        SpeechModels.Entry pim = SpeechModels.entry("vits-piper-nl_NL-pim-medium");
        equal("nl", pim.espeakVoice, "Pim's espeak voice from its model json");
        equal("nl-NL", pim.languages[0], "Pim is Dutch (NL)");
        equal("Pim", pim.voices[0].label, "Pim voice name");
        equal(67240538L, pim.bytes, "Pim archive size");
        equal("en-gb-x-rp", SpeechModels.entry("vits-piper-en_GB-alba-medium").espeakVoice, "Alba's espeak voice");
        equal("128.8 MB", SpeechModels.sizeLabel(128774318L), "size shown in MB");
        equal("67.2 MB", SpeechModels.sizeLabel(67230653L), "Piper size shown in MB");
    }

    static void enginesAndVoices() {
        check(SpeechModels.isModelEngine(SpeechModels.ENGINE_SUPERTONIC), "Supertonic is a model engine");
        check(SpeechModels.isModelEngine(SpeechModels.ENGINE_PIPER), "Piper is a model engine");
        check(!SpeechModels.isModelEngine(""), "system default is not a model");
        check(!SpeechModels.isModelEngine("com.google.android.tts"), "Android engine is not a model");
        equal("Supertonic 3 (on-device)", SpeechModels.engineLabel(SpeechModels.ENGINE_SUPERTONIC), "engine label");
        equal("Piper (on-device)", SpeechModels.engineLabel(SpeechModels.ENGINE_PIPER), "Piper label");
        equal("System default", SpeechModels.engineLabel(""), "system default label");
        equal("com.google.android.tts", SpeechModels.engineLabel("com.google.android.tts"), "Android package stays");
        equal(2, SpeechModels.modelEngines().length, "two on-device engines");

        List<String> superEn = SpeechModels.voiceNames(SpeechModels.ENGINE_SUPERTONIC, "en-US");
        equal(10, superEn.size(), "all ten Supertonic voices for English");
        equal("Female 1", superEn.get(0), "first Supertonic voice");
        equal(10, SpeechModels.voiceNames(SpeechModels.ENGINE_SUPERTONIC, "nl-NL").size(), "all ten for Dutch");
        equal(Arrays.asList("Lessac", "Ryan", "Amy", "Alba", "Cori"),
            SpeechModels.voiceNames(SpeechModels.ENGINE_PIPER, "en-US"), "English Piper voices");
        equal(Arrays.asList("Pim", "Ronnie", "Nathalie"),
            SpeechModels.voiceNames(SpeechModels.ENGINE_PIPER, "nl-NL"), "Dutch Piper voices");
        check(SpeechModels.voiceNames("", "en-US").isEmpty(), "Android engine has no model voices");

        equal("Female 1", SpeechModels.voiceFor(SpeechModels.supertonic(), "").label, "Supertonic default voice");
        equal(7, SpeechModels.voiceFor(SpeechModels.supertonic(), "Male 3").sid, "chosen Supertonic sid");
        equal(0, SpeechModels.voiceFor(SpeechModels.supertonic(), "old Android voice").sid, "unknown voice falls back");
        SpeechModels.Entry lessac = SpeechModels.entry("vits-piper-en_US-lessac-medium");
        equal("Lessac", SpeechModels.voiceFor(lessac, "nonsense").label, "Piper model has one voice");

        equal(SpeechModels.supertonic(), SpeechModels.entryFor(SpeechModels.ENGINE_SUPERTONIC, "nl-BE", "Male 2"), "Supertonic entry");
        equal("vits-piper-nl_NL-pim-medium", SpeechModels.entryFor(SpeechModels.ENGINE_PIPER, "en-US", "Pim").id, "Piper voice by name");
        equal("vits-piper-en_US-lessac-medium", SpeechModels.entryFor(SpeechModels.ENGINE_PIPER, "en-US", "").id, "English default");
        equal("vits-piper-en_GB-alba-medium", SpeechModels.entryFor(SpeechModels.ENGINE_PIPER, "en-GB", "").id, "British default");
        equal("vits-piper-nl_NL-pim-medium", SpeechModels.entryFor(SpeechModels.ENGINE_PIPER, "nl-NL", "").id, "Dutch default");
        equal("vits-piper-nl_BE-nathalie-medium", SpeechModels.entryFor(SpeechModels.ENGINE_PIPER, "nl-BE", "").id, "Flemish default");
        check(SpeechModels.entryFor("", "en-US", "") == null, "no model for Android engine");
        equal("nl", SpeechModels.supertonicLanguage("nl-BE"), "Supertonic Dutch language");
        equal("en", SpeechModels.supertonicLanguage("en-GB"), "Supertonic English language");
        equal("nl", SpeechModels.baseLanguage("nl-NL"), "base language normalizes");
        equal("en", SpeechModels.baseLanguage("en-US"), "English base language");
    }

    static void installedAndFallback() throws Exception {
        File root = Files.createTempDirectory("agentlab-speech-models").toFile();
        try {
            SpeechModels.Entry lessac = SpeechModels.entry("vits-piper-en_US-lessac-medium");
            File dir = new File(root, lessac.id);
            check(dir.mkdirs() && new File(dir, "espeak-ng-data").mkdirs(), "make fake model");
            for (String name : Arrays.asList("en_US-lessac-medium.onnx", "tokens.txt", "espeak-ng-data/phontab", "espeak-ng-data/phondata"))
                Files.write(new File(dir, name).toPath(), new byte[]{1});
            Files.write(new File(dir, ModelArchive.MARKER).toPath(), lessac.sha256.getBytes(StandardCharsets.UTF_8));
            check(SpeechModels.installed(root, lessac), "required files and marker mean installed");
            check(!SpeechModels.installed(root, SpeechModels.entry("vits-piper-en_US-ryan-medium")), "other voices stay missing");
            equal(1, SpeechModels.installedCount(root), "counts installed entries");
            Files.delete(new File(dir, "espeak-ng-data/phontab").toPath());
            check(!SpeechModels.installed(root, lessac), "missing a required file is not installed");

            equal("", SpeechModels.fallbackNotice("", "en-US", "", false, false), "Android engine needs no fallback notice");
            String missing = SpeechModels.fallbackNotice(SpeechModels.ENGINE_SUPERTONIC, "en-US", "Female 1", false, false);
            check(missing.contains("Supertonic 3") && missing.contains("not downloaded") && missing.contains("Android's engine speaks instead"), missing);
            String failed = SpeechModels.fallbackNotice(SpeechModels.ENGINE_SUPERTONIC, "en-US", "Female 1", true, true);
            check(failed.contains("could not be loaded") && failed.contains("Android's engine speaks instead"), failed);
            String piper = SpeechModels.fallbackNotice(SpeechModels.ENGINE_PIPER, "nl-NL", "Pim", false, false);
            check(piper.contains("Piper voice Pim") && piper.contains("not downloaded"), piper);
            equal("", SpeechModels.fallbackNotice(SpeechModels.ENGINE_PIPER, "nl-NL", "Pim", true, false), "ready model needs no notice");

            check(SpeechModels.loadFailure(lessac.id) == null, "no failure at first");
            SpeechModels.recordLoadFailure(lessac.id, "boom");
            equal("boom", SpeechModels.loadFailure(lessac.id), "failure recorded");
            SpeechModels.clearLoadFailure(lessac.id);
            check(SpeechModels.loadFailure(lessac.id) == null, "failure cleared");
            SpeechModels.recordLoadFailure("a", "x");
            SpeechModels.clearAllLoadFailures();
            check(SpeechModels.loadFailure("a") == null, "all failures cleared");
        } finally {
            ModelArchive.deleteTree(root);
        }
    }
}
