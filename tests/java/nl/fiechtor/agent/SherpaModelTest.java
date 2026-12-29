package nl.fiechtor.agent;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;

public class SherpaModelTest {
    static int checks = 0;
    static void check(boolean ok, String message) {
        checks++;
        if (!ok) throw new AssertionError(message);
    }
    static void equal(Object expected, Object actual, String message) {
        check(expected == null ? actual == null : expected.equals(actual), message + " (expected " + expected + ", got " + actual + ")");
    }

    public static void main(String[] args) throws Exception {
        specification();
        filesAndChecksums();
        wording();
        levels();
        System.out.println("SherpaModelTest: " + checks + " checks passed.");
    }

    static void specification() {
        equal(4, SherpaModel.FILES.length, "four model files are pinned");
        long total = 0;
        Set<String> names = new HashSet<>();
        for (SherpaModel.Entry e : SherpaModel.FILES) {
            names.add(e.name);
            total += e.size;
            check(e.url.startsWith("https://huggingface.co/csukuangfj/sherpa-onnx-streaming-zipformer-en-kroko-2025-08-06/resolve/"), "file URL is pinned: " + e.name);
            check(e.url.endsWith("/" + e.name), "file URL names the file: " + e.name);
            check(e.sha256.matches("[0-9a-f]{64}"), "checksum is a SHA-256: " + e.name);
            check(e.size > 0, "file has a real size: " + e.name);
        }
        equal(total, SherpaModel.TOTAL_BYTES, "total bytes");
        equal(4, names.size(), "each file is named once");
        check(names.contains("encoder.onnx") && names.contains("decoder.onnx") && names.contains("joiner.onnx") && names.contains("tokens.txt"), "expected model files");
        equal("71 MB", SherpaModel.sizeText(), "size label rounded to MB");
        equal("files/" + SherpaModel.DIR, SherpaModel.storedLocation(), "stored location is app private");
        check(SherpaModel.supportsLanguage("en-US") && SherpaModel.supportsLanguage("en-GB") && SherpaModel.supportsLanguage("EN-us"), "English languages supported");
        check(!SherpaModel.supportsLanguage("nl-NL") && !SherpaModel.supportsLanguage("") && !SherpaModel.supportsLanguage(null), "other languages are not supported");
    }

    static void filesAndChecksums() throws Exception {
        File dir = Files.createTempDirectory("sherpa-model-test").toFile();
        try {
            check(!SherpaModel.installed(dir), "an empty directory is not installed");
            check(!SherpaModel.installed(new File(dir, "missing")), "a missing directory is not installed");
            File sample = new File(dir, "sample.txt");
            try (Writer w = new OutputStreamWriter(new FileOutputStream(sample), StandardCharsets.UTF_8)) { w.write("abc"); }
            String hash = SherpaModel.sha256(sample);
            equal("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", hash, "SHA-256 of abc");
            SherpaModel.Entry good = new SherpaModel.Entry("sample.txt", 3, hash, "");
            equal(null, SherpaModel.validationError(sample, good), "matching size and checksum passes");
            SherpaModel.Entry wrongSize = new SherpaModel.Entry("sample.txt", 4, hash, "");
            check(SherpaModel.validationError(sample, wrongSize) != null, "wrong size fails");
            SherpaModel.Entry wrongHash = new SherpaModel.Entry("sample.txt", 3, new String(new char[64]).replace('\0', '0'), "");
            check(SherpaModel.validationError(sample, wrongHash) != null, "wrong checksum fails");
            check(SherpaModel.validationError(new File(dir, "gone.txt"), good) != null, "missing file fails");
            // A complete model directory by size alone still checksum-validates individual files.
            for (SherpaModel.Entry e : SherpaModel.FILES) {
                File f = new File(dir, e.name);
                try (RandomAccessFile raf = new RandomAccessFile(f, "rw")) { raf.setLength(e.size); }
            }
            check(SherpaModel.installed(dir), "all files at pinned sizes count as installed");
            check(SherpaModel.validationError(new File(dir, "tokens.txt"), SherpaModel.FILES[3]) != null, "zeros do not pass the checksum");
        } finally {
            delete(dir);
        }
    }

    static void wording() {
        equal("English speech is ready on this phone.", SherpaModel.readyMessage(), "ready wording");
        equal("English speech needs a download (71 MB).", SherpaModel.missingMessage(), "missing wording");
        check(SherpaModel.missingNotice().contains("Settings"), "missing notice says where to download");
        check(SherpaModel.downloadingMessage(0, SherpaModel.TOTAL_BYTES).contains("0%"), "progress starts at zero");
        check(SherpaModel.downloadingMessage(SherpaModel.TOTAL_BYTES, SherpaModel.TOTAL_BYTES).contains("100%"), "progress reaches one hundred");
        check(SherpaModel.downloadingMessage(SherpaModel.TOTAL_BYTES / 2, SherpaModel.TOTAL_BYTES).contains("50%"), "progress is a percentage");
        check(SherpaModel.unsupportedMessage("nl-NL").contains("nl-NL"), "unsupported language names the language");
        check(SherpaModel.failedMessage("HTTP 404").contains("HTTP 404"), "failure keeps the reason");
        check(SherpaModel.failedMessage("").contains("failed"), "failure without a reason still explains");
    }

    static void levels() {
        equal(-2f, AudioFeatures.recognitionLevel(0f), "silence is the quiet end");
        check(AudioFeatures.recognitionLevel(0.003f) < AudioFeatures.recognitionLevel(0.3f), "louder audio gives a higher level");
        check(AudioFeatures.recognitionLevel(1f) <= 10f && AudioFeatures.recognitionLevel(1f) >= 9f, "full scale is the loud end");
        check(AudioFeatures.recognitionLevel(0.003f) >= -2f && AudioFeatures.recognitionLevel(0.003f) <= 10f, "level stays in the recognizer range");
    }

    static void delete(File file) {
        File[] children = file.listFiles();
        if (children != null) for (File child : children) delete(child);
        file.delete();
    }
}
