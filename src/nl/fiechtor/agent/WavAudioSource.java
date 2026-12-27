package nl.fiechtor.agent;

import java.io.*;
import java.nio.charset.StandardCharsets;

// Pure-Java streaming reader for 16 kHz mono 16-bit PCM WAV files.
final class WavAudioSource implements WakeAudioSource {
    static final int SAMPLE_RATE = 16000, CHANNELS = 1, BITS = 16;

    private final InputStream in;
    private long remaining;
    private boolean closed;

    WavAudioSource(File file) throws IOException {
        this(new FileInputStream(file));
    }

    WavAudioSource(InputStream input) throws IOException {
        if (input == null) throw new IOException("Missing WAV input");
        in = new BufferedInputStream(input);
        readHeader();
    }

    private static int int32(byte[] b, int off) {
        return (b[off] & 0xff) | ((b[off + 1] & 0xff) << 8)
            | ((b[off + 2] & 0xff) << 16) | ((b[off + 3] & 0xff) << 24);
    }
    private static int int16(byte[] b, int off) {
        return (b[off] & 0xff) | ((b[off + 1] & 0xff) << 8);
    }
    private static void readFully(InputStream in, byte[] b, int off, int len) throws IOException {
        int done = 0;
        while (done < len) {
            int n = in.read(b, off + done, len - done);
            if (n < 0) throw new IOException("Truncated WAV file");
            done += n;
        }
    }
    private static void skipFully(InputStream in, long count) throws IOException {
        long left = count;
        while (left > 0) {
            long n = in.skip(left);
            if (n <= 0) {
                if (in.read() < 0) throw new IOException("Truncated WAV file");
                n = 1;
            }
            left -= n;
        }
    }
    private static String tag(byte[] b) {
        return new String(b, StandardCharsets.US_ASCII);
    }

    private void readHeader() throws IOException {
        byte[] head = new byte[12];
        readFully(in, head, 0, 12);
        if (!"RIFF".equals(tag(java.util.Arrays.copyOfRange(head, 0, 4)))
            || !"WAVE".equals(tag(java.util.Arrays.copyOfRange(head, 8, 12))))
            throw new IOException("Not a RIFF WAVE file");
        boolean fmt = false;
        while (true) {
            byte[] chunk = new byte[8];
            readFully(in, chunk, 0, 8);
            String id = tag(java.util.Arrays.copyOfRange(chunk, 0, 4));
            long size = int32(chunk, 4) & 0xffffffffL;
            if ("fmt ".equals(id)) {
                if (size < 16) throw new IOException("Invalid WAV format chunk");
                byte[] fmtBytes = new byte[16];
                readFully(in, fmtBytes, 0, 16);
                int format = int16(fmtBytes, 0);
                int channels = int16(fmtBytes, 2);
                int rate = int32(fmtBytes, 4);
                int bits = int16(fmtBytes, 14);
                if (format != 1) throw new IOException("Unsupported WAV encoding");
                if (channels != CHANNELS) throw new IOException("WAV must be mono");
                if (rate != SAMPLE_RATE) throw new IOException("WAV must be 16 kHz");
                if (bits != BITS) throw new IOException("WAV must be 16-bit");
                if (size > 16) skipFully(in, size - 16);
                if ((size & 1) != 0) skipFully(in, 1);
                fmt = true;
            } else if ("data".equals(id)) {
                if (!fmt) throw new IOException("WAV data before format");
                remaining = size;
                if ((remaining & 1) != 0) remaining -= 1;
                return;
            } else {
                skipFully(in, size + (size & 1));
            }
        }
    }

    @Override public int read(short[] pcm, int offset, int count) throws IOException {
        if (closed) return -1;
        if (offset < 0 || count < 0 || offset + count > pcm.length)
            throw new IndexOutOfBoundsException();
        if (count == 0) return 0;
        int done = 0;
        while (done < count && remaining >= 2) {
            int hi = in.read(), lo = in.read();
            if (hi < 0 || lo < 0) throw new IOException("Truncated WAV data");
            pcm[offset + done] = (short) ((lo << 8) | (hi & 0xff));
            remaining -= 2;
            done++;
        }
        return done > 0 ? done : -1;
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        try { in.close(); } catch (IOException ignored) {}
    }
}
