package nl.fiechtor.agent;

import java.util.*;

// Drives the listen exactly as WakeService does, with a fake recognizer and host.
public class HeadlessListenTest {
    static int checks = 0;
    static void check(boolean ok, String message) { checks++; if (!ok) throw new AssertionError(message); }

    static final class Recognizer implements VoiceIO.Input {
        Listener listener;
        boolean available = true, destroyed;
        public boolean available() { return available; }
        public void start(String language, Listener listener) { this.listener = listener; }
        public void stop() {}
        public void destroy() { destroyed = true; }
        public void checkModel(String language, ModelCallback callback) {}
        public void requestModel(String language, ModelCallback callback) {}
    }

    static final class Host implements HeadlessListen.Host {
        boolean conditions = true, trained, stopping, available = true;
        VoiceIO.Input askedOwn;
        boolean otherAudio;
        final List<Recognizer> made = new ArrayList<>();
        final List<String> delivered = new ArrayList<>(), ended = new ArrayList<>();
        int refused;
        public boolean conditionsMatch() { return conditions; }
        public boolean otherAudio(VoiceIO.Input own) { askedOwn = own; return otherAudio; }
        public boolean hasSpeakerProfile() { return trained; }
        public boolean stopping() { return stopping; }
        public VoiceIO.Input recognizer() {
            Recognizer r = new Recognizer(); r.available = available; made.add(r); return r;
        }
        public void note(String detail, WakeStore.WakeWord word) {}
        public void refuse(WakeStore.WakeWord word) { refused++; }
        public void deliver(WakeStore.WakeWord word, String command, SpeakerFacts.Fact speaker) {
            delivered.add(command + "/" + speaker);
        }
        public void ended(String title, String text) { ended.add(title); }
    }

    public static void main(String[] args) {
        WakeStore.WakeWord word = new WakeStore.WakeWord("w1");
        word.phrase = "hey house";

        Host h = new Host();
        HeadlessListen listen = new HeadlessListen(h);
        listen.start(word);
        check(h.made.size() == 1 && listen.active(), "starts when conditions hold");
        check(!listen.recheck() && listen.active(), "goes on while conditions hold");
        check(h.askedOwn == h.made.get(0), "its own recording is left out of other audio");
        h.made.get(0).listener.onResult("hey house turn on the light");
        check(h.delivered.equals(Arrays.asList("turn on the light/NOT_TRAINED")), "delivers the command: " + h.delivered);
        check(h.made.get(0).destroyed && !listen.active() && h.ended.size() == 1, "the listen is over");
        h.made.get(0).listener.onResult("hey house turn on the light");
        check(h.delivered.size() == 1, "only once");

        for (int i = 0; i < 2; i++) {
            h = new Host(); listen = new HeadlessListen(h);
            if (i == 0) h.conditions = false; else h.otherAudio = true;
            listen.start(word);
            check(h.made.isEmpty() && h.ended.size() == 1, "does not start while listening is paused " + i);

            h = new Host(); listen = new HeadlessListen(h);
            listen.start(word);
            if (i == 0) h.conditions = false; else h.otherAudio = true;
            check(listen.recheck() && !listen.active() && h.made.get(0).destroyed, "a pause cancels it " + i);
            h.conditions = true; h.otherAudio = false;
            h.made.get(0).listener.onResult("hey house turn on the light");
            check(h.delivered.isEmpty() && h.ended.isEmpty(), "a late callback after cancel is ignored " + i);

            h = new Host(); listen = new HeadlessListen(h);
            listen.start(word);
            if (i == 0) h.conditions = false; else h.otherAudio = true;
            h.made.get(0).listener.onResult("hey house turn on the light");
            check(h.delivered.isEmpty() && h.ended.size() == 1, "a result during a pause is dropped " + i);
        }

        h = new Host(); listen = new HeadlessListen(h);
        listen.start(word); listen.start(word);
        check(h.made.get(0).destroyed, "a new listen replaces the earlier one");
        h.made.get(0).listener.onError(7, "old");
        h.made.get(0).listener.onResult("hey house turn off the light");
        check(listen.active() && h.delivered.isEmpty() && h.ended.isEmpty() && !h.made.get(1).destroyed,
            "a stale callback neither acts nor clears the newer recognizer");
        h.made.get(1).listener.onResult("hey house turn on the light");
        check(h.delivered.size() == 1, "the newer recognizer still counts");

        h = new Host(); listen = new HeadlessListen(h);
        h.trained = true;
        listen.start(word);
        check(h.made.isEmpty() && !listen.active(), "with voice training the microphone is not opened");
        check(h.refused == 1 && h.delivered.isEmpty() && h.ended.size() == 1, "it is refused at once");

        h = new Host(); listen = new HeadlessListen(h);
        listen.start(word);
        h.trained = true;
        h.made.get(0).listener.onResult("hey house turn on the light");
        check(h.delivered.equals(Arrays.asList("turn on the light/MISMATCH")), "training added during the listen counts");

        h = new Host(); listen = new HeadlessListen(h);
        h.available = false;
        listen.start(word);
        check(!listen.active() && h.ended.size() == 1, "no recognizer ends it");

        h = new Host(); listen = new HeadlessListen(h);
        listen.start(word);
        h.stopping = true;
        h.made.get(0).listener.onResult("hey house turn on the light");
        check(h.delivered.isEmpty() && h.ended.isEmpty(), "nothing is delivered while the service stops");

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
