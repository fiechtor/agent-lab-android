package nl.fiechtor.agent;

public class AppAudioTest {
    static int checks = 0;
    static void check(boolean ok, String message) {
        checks++;
        if (!ok) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        check(!AppAudio.busy(), "idle at start");
        final int[] changes = {0};
        Runnable listener = () -> changes[0]++;
        AppAudio.addListener(listener);
        AppAudio.recording(true);
        check(AppAudio.busy() && AppAudio.recordingNow() && !AppAudio.speakingNow(), "recording marks busy");
        check(changes[0] == 1, "recording notified once");
        AppAudio.speaking(true);
        check(AppAudio.busy() && AppAudio.speakingNow(), "speaking marks busy");
        check(changes[0] == 2, "speaking notified");
        AppAudio.recording(true);
        check(changes[0] == 3, "nested recording notified");
        AppAudio.recording(false);
        check(AppAudio.busy() && AppAudio.recordingNow(), "one recording still active");
        AppAudio.recording(false);
        check(AppAudio.busy() && !AppAudio.recordingNow(), "speaking still active");
        AppAudio.speaking(false);
        check(!AppAudio.busy() && !AppAudio.speakingNow(), "idle after both stop");
        check(changes[0] == 6, "all transitions notified");
        AppAudio.recording(false);
        AppAudio.speaking(false);
        check(changes[0] == 6, "extra stops do not underflow or notify");
        AppAudio.removeListener(listener);
        AppAudio.recording(true);
        check(changes[0] == 6, "removed listener not called");
        AppAudio.recording(false);
        System.out.println("AppAudioTest: " + checks + " checks passed.");
    }
}
