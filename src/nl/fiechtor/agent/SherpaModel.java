package nl.fiechtor.agent;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;

// The pinned English streaming sherpa-onnx speech model: its files, checksums, size and
// wording. The model is downloaded into app-private storage on request, never bundled.
final class SherpaModel {
    static final String NAME = "English streaming";
    static final String DIR = "speech-en-kroko";
    // File URLs are pinned to one Hugging Face revision so the files cannot change underneath.
    private static final String REVISION = "572aaf4e2e0c603c3fc2a574d096e755a178faa1";
    private static final String BASE = "https://huggingface.co/csukuangfj/sherpa-onnx-streaming-zipformer-en-kroko-2025-08-06/resolve/" + REVISION + "/";

    static final class Entry {
        final String name;
        final long size;
        final String sha256;
        final String url;
        Entry(String name, long size, String sha256, String url) {
            this.name = name;
            this.size = size;
            this.sha256 = sha256;
            this.url = url;
        }
    }

    static final Entry[] FILES = {
        new Entry("encoder.onnx", 70092599L, "d4881c57449d581e0770fd53fa66c2fdc6cd167d92ece7c715e603defc96d9d4", BASE + "encoder.onnx"),
        new Entry("decoder.onnx", 617488L, "455ba38466fce8d5a57e7db68a323b684079ca4d9e1dd93a740d9b2429aae3b1", BASE + "decoder.onnx"),
        new Entry("joiner.onnx", 336817L, "d406f616736350e2a7df3e39398b78eb2fc1a2ca6973a19d3853fa3227e25b52", BASE + "joiner.onnx"),
        new Entry("tokens.txt", 6310L, "396dbeb5f4858875690716084f54e90d339679d0ba3e6b5b584f3d7589254d2d", BASE + "tokens.txt")
    };

    static final long TOTAL_BYTES;
    static {
        long total = 0;
        for (Entry e : FILES) total += e.size;
        TOTAL_BYTES = total;
    }

    private SherpaModel() {}

    // The model is English only, matching every language Voice currently accepts.
    static boolean supportsLanguage(String language) {
        return language != null && language.trim().toLowerCase(Locale.ROOT).startsWith("en");
    }

    static String sizeText() {
        return Math.round(TOTAL_BYTES / 1000000.0) + " MB";
    }

    // Where the files live, relative to the app's private files directory.
    static String storedLocation() {
        return "files/" + DIR;
    }

    static boolean installed(File dir) {
        if (dir == null || !dir.isDirectory()) return false;
        for (Entry e : FILES) {
            File f = new File(dir, e.name);
            if (!f.isFile() || f.length() != e.size) return false;
        }
        return true;
    }

    // Null when the file has the pinned size and checksum; otherwise the reason it fails.
    static String validationError(File file, Entry entry) {
        if (file == null || !file.isFile()) return entry.name + " is missing";
        if (file.length() != entry.size) return entry.name + " has the wrong size";
        try {
            if (!entry.sha256.equals(sha256(file))) return entry.name + " failed its checksum";
        } catch (IOException e) {
            return entry.name + " could not be read";
        }
        return null;
    }

    static String sha256(File file) throws IOException {
        MessageDigest digest;
        try { digest = MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException e) { throw new IOException("SHA-256 is unavailable"); }
        byte[] buffer = new byte[65536];
        try (InputStream in = new FileInputStream(file)) {
            int n;
            while ((n = in.read(buffer)) > 0) digest.update(buffer, 0, n);
        }
        byte[] hash = digest.digest();
        StringBuilder out = new StringBuilder(hash.length * 2);
        for (byte b : hash) {
            out.append(Character.forDigit((b >>> 4) & 0xf, 16));
            out.append(Character.forDigit(b & 0xf, 16));
        }
        return out.toString();
    }

    static String readyMessage() {
        return "English speech is ready on this phone.";
    }

    static String missingMessage() {
        return "English speech needs a download (" + sizeText() + ").";
    }

    static String missingNotice() {
        return "English speech is not downloaded. Download it in Settings → Voice & wake words.";
    }

    static String downloadingMessage(long done, long total) {
        if (total <= 0) total = TOTAL_BYTES;
        long capped = Math.max(0, Math.min(done, total));
        int percent = (int) (capped * 100 / total);
        long mb = Math.round(capped / 1000000.0);
        long totalMb = Math.round(total / 1000000.0);
        return "Downloading English speech… " + percent + "% (" + mb + " of " + totalMb + " MB)";
    }

    static String unsupportedMessage(String language) {
        String lang = language == null || language.trim().isEmpty() ? "That language" : language.trim();
        return "sherpa-onnx speech recognition supports English only; " + lang + " is not supported.";
    }

    static String failedMessage(String reason) {
        return reason == null || reason.trim().isEmpty()
            ? "English speech download failed." : "English speech download failed: " + reason.trim();
    }
}
