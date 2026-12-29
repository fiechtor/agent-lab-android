package nl.fiechtor.agent;

public class SpeechTakeTest {
    static int checks;
    static void check(boolean ok, String what) {
        checks++;
        if (!ok) throw new AssertionError(what);
    }

    static boolean feed(SpeechTake take, boolean speech, int frames) {
        boolean ended = false;
        for (int i = 0; i < frames; i++) ended |= take.accept(speech);
        return ended;
    }

    public static void main(String[] args) {
        int f = SpeechTake.FRAME;
        SpeechTake silent = new SpeechTake();
        check(!feed(silent, false, 150), "silence never ends a take");
        check(!silent.heard() && silent.voicedMs() == 0 && silent.bounds(150 * f) == null, "silence is not speech");

        SpeechTake clicks = new SpeechTake();
        for (int i = 0; i < 20; i++) { feed(clicks, true, 2); feed(clicks, false, 5); }
        check(!clicks.heard() && clicks.bounds(140 * f) == null, "clicks are not speech");

        SpeechTake take = new SpeechTake();
        feed(take, false, 30);
        check(!feed(take, true, 20), "speaking does not end the take");
        check(!feed(take, false, SpeechTake.END_SILENCE_FRAMES - 1), "a short pause does not end it");
        check(feed(take, false, 1), "silence after speech ends it");
        check(take.voicedMs() == 640, "voiced time counts speech only: " + take.voicedMs());
        int[] b = take.bounds(200 * f);
        check(b[0] == (30 - SpeechTake.LEAD_FRAMES) * f, "leading silence is trimmed");
        check(b[1] == (50 + SpeechTake.TAIL_FRAMES) * f, "trailing silence is trimmed");

        SpeechTake pause = new SpeechTake();
        feed(pause, true, 10); feed(pause, false, 10); feed(pause, true, 10);
        check(pause.voicedMs() == 640 && pause.bounds(100 * f)[1] == 40 * f, "a pause stays inside the speech");

        boolean[] frames = new boolean[40];
        check(SpeechTake.trim(new short[40 * f], frames) == null, "a silent clip trims to nothing");
        check(SpeechTake.trim(new short[40 * f], null) == null, "failed detection trims to nothing");
        for (int i = 10; i < 20; i++) frames[i] = true;
        check(SpeechTake.trim(new short[40 * f], frames).length == (30 - 4) * f, "a clip is cut to its speech");
        System.out.println("SpeechTakeTest: " + checks + " checks passed.");
    }
}
