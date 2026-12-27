package nl.fiechtor.agent;

// Bounded ring of recent PCM samples for pre-roll and speaker checks.
final class AudioHistory {
    private final short[] ring;
    private int pos;
    private long total;

    AudioHistory(int capacity) {
        if (capacity <= 0) throw new IllegalArgumentException("capacity must be positive");
        ring = new short[capacity];
    }

    void append(short sample) {
        ring[pos] = sample;
        pos = (pos + 1) % ring.length;
        total++;
    }

    void append(short[] pcm, int offset, int count) {
        if (pcm == null || count <= 0) return;
        int end = Math.min(pcm.length, offset + count);
        for (int i = Math.max(0, offset); i < end; i++) append(pcm[i]);
    }

    short[] snapshot() {
        int size = (int) Math.min(total, ring.length);
        short[] out = new short[size];
        int start = (pos - size + ring.length) % ring.length;
        for (int i = 0; i < size; i++) out[i] = ring[(start + i) % ring.length];
        return out;
    }

    int size() { return (int) Math.min(total, ring.length); }
    void clear() { pos = 0; total = 0; }
}
