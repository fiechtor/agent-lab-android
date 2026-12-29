package nl.fiechtor.agent;

import java.util.Arrays;

// The loudness of synthesized speech over time. Text-to-speech hands over its audio faster
// than it plays, so the levels are kept and read back by how long playback has run.
final class Envelope {
    static final int PCM_8 = 8, PCM_16 = 16, PCM_FLOAT = 32;
    private static final int STEP_MS = 30;
    private float[] levels = new float[256];
    private int count, samplesPerStep, bits, filled;
    private double sum;

    synchronized void begin(int sampleRate, int bitsPerSample, int channels) {
        samplesPerStep = Math.max(1, sampleRate * Math.max(1, channels) * STEP_MS / 1000);
        bits = bitsPerSample;
        count = filled = 0;
        sum = 0;
    }

    synchronized void add(byte[] audio) {
        if (audio == null || samplesPerStep == 0) return;
        int width = bits / 8;
        if (width != 1 && width != 2 && width != 4) return;
        for (int i = 0; i + width <= audio.length; i += width) {
            double v;
            if (width == 1) v = ((audio[i] & 0xff) - 128) / 128.0;
            else if (width == 2) v = (short) ((audio[i] & 0xff) | (audio[i + 1] << 8)) / 32768.0;
            else v = Float.intBitsToFloat((audio[i] & 0xff) | (audio[i + 1] & 0xff) << 8
                | (audio[i + 2] & 0xff) << 16 | (audio[i + 3] & 0xff) << 24);
            sum += v * v;
            if (++filled == samplesPerStep) {
                if (count == levels.length) levels = Arrays.copyOf(levels, count * 2);
                // Speech sits well below full scale, so the root mean square is raised to fill 0..1.
                levels[count++] = (float) Math.min(1.0, Math.sqrt(sum / filled) * 4);
                filled = 0;
                sum = 0;
            }
        }
    }

    // Float samples already in memory, such as those from an on-device speech model.
    synchronized void add(float[] samples) {
        if (samples == null || samplesPerStep == 0) return;
        for (float v : samples) {
            sum += (double) v * v;
            if (++filled == samplesPerStep) {
                if (count == levels.length) levels = Arrays.copyOf(levels, count * 2);
                levels[count++] = (float) Math.min(1.0, Math.sqrt(sum / filled) * 4);
                filled = 0;
                sum = 0;
            }
        }
    }

    // Whether any audio arrived; some engines hand over none.
    synchronized boolean known() { return count > 0; }

    synchronized float at(long elapsedMs) {
        long i = elapsedMs / STEP_MS;
        return i < 0 || i >= count ? 0f : levels[(int) i];
    }
}
