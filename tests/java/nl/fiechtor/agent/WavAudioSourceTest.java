package nl.fiechtor.agent;

import java.io.*;
import java.nio.file.Files;
import java.util.*;

public class WavAudioSourceTest {
    static int checks = 0;
    static void check(boolean ok, String message) {
        checks++;
        if (!ok) throw new AssertionError(message);
    }
    static void equal(Object expected, Object actual, String message) {
        check(expected == null ? actual == null : expected.equals(actual),
            message + " (expected " + expected + ", got " + actual + ")");
    }

    static byte[] wav(short[] pcm, int format, int channels, int rate, int bits) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        int data = pcm.length * 2;
        writeTag(out, "RIFF"); le32(out, 36 + data); writeTag(out, "WAVE");
        writeTag(out, "fmt "); le32(out, 16);
        le16(out, format); le16(out, channels); le32(out, rate);
        le32(out, rate * channels * bits / 8); le16(out, channels * bits / 8); le16(out, bits);
        writeTag(out, "data"); le32(out, data);
        for (short s : pcm) le16(out, s & 0xffff);
        out.flush();
        return bytes.toByteArray();
    }
    static void writeTag(DataOutputStream out, String tag) throws IOException {
        out.write(tag.getBytes("US-ASCII"));
    }
    static void le16(DataOutputStream out, int value) throws IOException {
        out.write(value & 0xff); out.write((value >>> 8) & 0xff);
    }
    static void le32(DataOutputStream out, int value) throws IOException {
        le16(out, value & 0xffff); le16(out, (value >>> 16) & 0xffff);
    }
    static void expectBad(byte[] data, String message) {
        boolean failed = false;
        try {
            WavAudioSource source = new WavAudioSource(new ByteArrayInputStream(data));
            short[] buf = new short[4];
            while (source.read(buf, 0, buf.length) >= 0) {}
            source.close();
        } catch (IOException expected) { failed = true; }
        check(failed, message);
    }

    public static void main(String[] args) throws Exception {
        short[] pcm = new short[100];
        for (int i = 0; i < pcm.length; i++) pcm[i] = (short) (i * 137 - 4000);
        File file = Files.createTempFile("wake-test", ".wav").toFile();
        Files.write(file.toPath(), wav(pcm, 1, 1, 16000, 16));
        WavAudioSource source = new WavAudioSource(file);
        short[] out = new short[64];
        int first = source.read(out, 0, out.length);
        equal(64, first, "first read count");
        for (int i = 0; i < first; i++) equal(pcm[i], out[i], "sample " + i);
        int second = source.read(out, 5, 32);
        equal(32, second, "second read count");
        for (int i = 0; i < second; i++) equal(pcm[64 + i], out[5 + i], "late sample " + i);
        int third = source.read(out, 0, out.length);
        equal(4, third, "last read count");
        equal(-1, source.read(out, 0, out.length), "EOF after data");
        source.close();
        equal(-1, source.read(out, 0, out.length), "closed source returns EOF");
        source.close();

        // A non-fmt chunk before fmt is skipped.
        ByteArrayOutputStream extra = new ByteArrayOutputStream();
        DataOutputStream outStream = new DataOutputStream(extra);
        writeTag(outStream, "RIFF"); le32(outStream, 60); writeTag(outStream, "WAVE");
        writeTag(outStream, "LIST"); le32(outStream, 4); le32(outStream, 0);
        writeTag(outStream, "fmt "); le32(outStream, 16);
        le16(outStream, 1); le16(outStream, 1); le32(outStream, 16000); le32(outStream, 32000); le16(outStream, 2); le16(outStream, 16);
        writeTag(outStream, "data"); le32(outStream, 4); le16(outStream, 100); le16(outStream, 200);
        outStream.flush();
        WavAudioSource skipped = new WavAudioSource(new ByteArrayInputStream(extra.toByteArray()));
        short[] two = new short[2];
        equal(2, skipped.read(two, 0, 2), "reads after skipped chunk");
        equal((short) 100, two[0], "skipped chunk sample 0");
        equal((short) 200, two[1], "skipped chunk sample 1");
        skipped.close();

        expectBad(wav(pcm, 3, 1, 16000, 16), "float encoding rejected");
        expectBad(wav(pcm, 1, 2, 16000, 16), "stereo rejected");
        expectBad(wav(pcm, 1, 1, 8000, 16), "wrong sample rate rejected");
        expectBad(wav(pcm, 1, 1, 16000, 8), "8-bit rejected");
        expectBad("not a wav".getBytes("US-ASCII"), "bad header rejected");
        filesDelete(file);
        System.out.println("WavAudioSourceTest: " + checks + " checks passed.");
    }
    static void filesDelete(File file) {
        if (file != null) file.delete();
    }
}
