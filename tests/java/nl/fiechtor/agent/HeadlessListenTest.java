package nl.fiechtor.agent;

public class HeadlessListenTest {
    static int checks = 0;
    static void check(boolean ok, String message) { checks++; if (!ok) throw new AssertionError(message); }
    public static void main(String[] args) {
        check(HeadlessListen.allowed(true, false), "starts when conditions hold");
        check(!HeadlessListen.allowed(false, false), "does not start outside the listening conditions");
        check(!HeadlessListen.allowed(true, true), "does not start over Agent Lab's own audio");
        HeadlessListen<String> h = new HeadlessListen<>();
        check(!h.mustCancel(false, true), "nothing to cancel");
        String first = new String("r"), second = new String("r");
        h.begin(first);
        check(!h.mustCancel(true, false), "goes on while conditions hold");
        check(h.mustCancel(false, false), "conditions lost cancels");
        check(h.mustCancel(true, true), "own audio cancels");
        check(h.cancel() == first && h.current() == null, "cancel hands back the recognizer");
        check(!h.finish(first), "a late callback after cancel is ignored");
        h.begin(first); h.begin(second);
        check(!h.finish(first), "a stale callback does not act");
        check(h.current() == second, "a stale callback does not clear the newer recognizer");
        check(h.finish(second), "the current recognizer finishes");
        check(!h.finish(second), "only once");
        check(!h.finish(null), "null never finishes");
        while (AppAudio.recordingNow()) AppAudio.recording(false);
        AppAudio.recording(true);
        check(!AppAudio.busyBesides(true), "a listener's own recording is not other audio");
        check(AppAudio.busyBesides(false), "someone else's recording is");
        AppAudio.recording(true);
        check(AppAudio.busyBesides(true), "a second recording is other audio");
        AppAudio.recording(false); AppAudio.recording(false);
        AppAudio.speaking(true);
        check(AppAudio.busyBesides(true), "speech is other audio");
        AppAudio.speaking(false);
        System.out.println("HeadlessListenTest: " + checks + " checks passed.");
    }
}
