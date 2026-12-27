package nl.fiechtor.agent;

public class SpeechGateTest {
    static int checks = 0;
    static void check(boolean ok, String message) {
        checks++;
        if (!ok) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        SpeechGate g = new SpeechGate();
        float[] f = new float[SpeechGate.FRAME];
        for (int i = 0; i < 100; i++) {
            f[0] = i;
            check(g.accept(f, false).frames.isEmpty(), "silence frame emitted");
        }
        f[0] = 100;
        SpeechGate.Result a = g.accept(f, true);
        check(a.frames.size() == 31 && a.frames.get(0)[0] == 70 && a.frames.get(29)[0] == 99 && !a.reset, "pre-roll frames");
        for (int i = 0; i < SpeechGate.HANGOVER - 1; i++) {
            SpeechGate.Result r = g.accept(f, false);
            check(r.frames.size() == 1 && !r.reset, "hangover before reset");
        }
        check(g.accept(f, true).frames.size() == 1, "speech continues");
        for (int i = 0; i < SpeechGate.HANGOVER - 1; i++) check(!g.accept(f, false).reset, "reset too early");
        check(g.accept(f, false).reset, "hangover reset");
        check(g.accept(f, false).frames.isEmpty(), "post-reset silence");
        check(g.accept(f, true).frames.size() == 2, "new speech after reset");
        System.out.println("SpeechGateTest: " + checks + " checks passed.");
    }
}
