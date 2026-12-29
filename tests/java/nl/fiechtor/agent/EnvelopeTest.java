package nl.fiechtor.agent;

public class EnvelopeTest {
    private static int checks;
    private static void check(boolean ok, String what) { checks++; if (!ok) throw new AssertionError(what); }

    public static void main(String[] args) {
        Envelope e = new Envelope();
        e.add(new byte[64]);
        check(!e.known() && e.at(0) == 0f, "audio before begin is ignored");
        // 1000 Hz mono 16-bit: 30 samples, 60 bytes, per step.
        e.begin(1000, Envelope.PCM_16, 1);
        e.add(new byte[60]);
        byte[] loud = new byte[60];
        for (int i = 1; i < loud.length; i += 2) loud[i] = 0x40;
        // Split across two chunks, at an even byte.
        e.add(java.util.Arrays.copyOfRange(loud, 0, 20));
        e.add(java.util.Arrays.copyOfRange(loud, 20, 60));
        check(e.known(), "steps are kept");
        check(e.at(0) == 0f, "silence is zero");
        check(e.at(30) == 1f, "loud audio is capped at one");
        check(e.at(60) == 0f && e.at(-1) == 0f, "outside the audio is zero");
        e.begin(1000, Envelope.PCM_8, 1);
        check(!e.known(), "begin starts over");
        byte[] quiet = new byte[30];
        java.util.Arrays.fill(quiet, (byte) 144);
        e.add(quiet);
        check(Math.abs(e.at(0) - 0.5f) < 0.001f, "8-bit level");
        e.begin(1000, Envelope.PCM_FLOAT, 1);
        int bits = Float.floatToIntBits(0.125f);
        byte[] f = new byte[120];
        for (int i = 0; i < f.length; i++) f[i] = (byte) (bits >>> (8 * (i % 4)));
        e.add(f);
        check(Math.abs(e.at(0) - 0.5f) < 0.001f, "float level");
        e.begin(1000, Envelope.PCM_FLOAT, 1);
        float[] direct = new float[30];
        java.util.Arrays.fill(direct, 0.125f);
        e.add(direct);
        check(Math.abs(e.at(0) - 0.5f) < 0.001f, "in-memory float samples");
        System.out.println("EnvelopeTest: " + checks + " checks passed.");
    }
}
