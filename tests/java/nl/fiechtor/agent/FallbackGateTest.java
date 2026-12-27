package nl.fiechtor.agent;

public class FallbackGateTest {
    static int checks = 0;
    static void check(boolean ok, String message) {
        checks++;
        if (!ok) throw new AssertionError(message);
    }

    private static final float[] SPEECH = {0.05f}, SILENCE = {0.002f};
    private static void speech(FallbackGate gate) {
        for (int i = 0; i < 12; i++) check(!gate.accept(SPEECH), "matched before utterance ended");
    }
    private static boolean silence(FallbackGate gate) {
        for (int i = 0; i < 40; i++) if (gate.accept(SILENCE)) return true;
        return false;
    }

    public static void main(String[] args) {
        FallbackGate normal = new FallbackGate();
        speech(normal);
        check(silence(normal), "normal utterance blocked");
        speech(normal);
        check(silence(normal), "fallback did not reset between utterances");
        FallbackGate rejected = new FallbackGate();
        speech(rejected);
        rejected.speakerRejected();
        check(!silence(rejected), "rejected utterance launched fallback");
        speech(rejected);
        check(silence(rejected), "next utterance blocked after speaker rejection");
        speech(rejected);
        rejected.speakerRejected();
        rejected.speakerRejected();
        check(!silence(rejected), "repeated rejection did not stay blocked");
        speech(rejected);
        check(silence(rejected), "repeat rejection carried into next utterance");
        FallbackGate idle = new FallbackGate();
        idle.speakerRejected();
        speech(idle);
        check(silence(idle), "idle rejection blocked a later utterance");
        FallbackGate reset = new FallbackGate();
        speech(reset);
        reset.speakerRejected();
        reset.reset();
        speech(reset);
        check(silence(reset), "reset did not clear rejection");
        FallbackGate vad = new FallbackGate();
        for (int i = 0; i < 30; i++) vad.accept(SILENCE);
        speech(vad);
        vad.speakerRejected();
        check(!silence(vad), "pre-roll changed rejection outcome");
        speech(vad);
        check(silence(vad), "pre-roll utterance did not recover");
        FallbackGate testMode = new FallbackGate();
        speech(testMode);
        testMode.speakerRejected();
        testMode.reset();
        speech(testMode);
        check(silence(testMode), "test-mode reset still blocked");
        FallbackGate shortSegment = new FallbackGate();
        for (int i = 0; i < 4; i++) shortSegment.accept(SPEECH);
        shortSegment.speakerRejected();
        check(!silence(shortSegment), "short rejected segment launched fallback");
        speech(shortSegment);
        check(silence(shortSegment), "short rejected segment blocked next utterance");
        FallbackGate late = new FallbackGate();
        speech(late);
        check(silence(late), "initial utterance blocked");
        late.speakerRejected();
        speech(late);
        check(silence(late), "late rejection blocked next utterance");
        System.out.println("FallbackGateTest: " + checks + " checks passed.");
    }
}
