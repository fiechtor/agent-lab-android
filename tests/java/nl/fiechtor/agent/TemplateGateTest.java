package nl.fiechtor.agent;

public class TemplateGateTest {
    static int checks = 0;
    static void check(boolean ok, String message) {
        checks++;
        if (!ok) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        TemplateGate gate = new TemplateGate();
        for (int i = 0; i < 40; i++) check(!gate.acceptRms(0.002f), "silence triggered");
        check(!gate.active(), "active after silence");
        for (int i = 0; i < 2; i++) gate.acceptRms(0.04f);
        for (int i = 0; i < 30; i++) check(!gate.acceptRms(0.002f), "short blip triggered");
        for (int i = 0; i < 25; i++) gate.acceptRms(0.05f);
        check(gate.active(), "speech did not activate gate");
        boolean ended = false;
        int silentFrames = 0;
        for (int i = 0; i < 30; i++) {
            boolean e = gate.acceptRms(0.002f);
            if (e) {
                ended = true;
                silentFrames = i + 1;
                break;
            }
        }
        check(ended && silentFrames >= TemplateGate.HANGOVER_FRAMES && silentFrames <= TemplateGate.HANGOVER_FRAMES + 2, "silence end=" + ended + " frames=" + silentFrames);
        for (int i = 0; i < 40; i++) check(!gate.acceptRms(0.002f), "repeated trigger");
        for (int i = 0; i < 150; i++) gate.acceptRms(0.012f);
        TemplateGate noisy = new TemplateGate();
        for (int i = 0; i < 100; i++) noisy.acceptRms(0.012f);
        for (int i = 0; i < 20; i++) noisy.acceptRms(0.08f);
        boolean noisyEnd = false;
        for (int i = 0; i < 30; i++) if (noisy.acceptRms(0.012f)) {
            noisyEnd = true;
            break;
        }
        check(noisyEnd, "noisy gate did not adapt");
        System.out.println("TemplateGateTest: " + checks + " checks passed.");
    }
}
