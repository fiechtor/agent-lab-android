package nl.fiechtor.agent;

// Delivery of a detected wake word. The default Android sink launches MainActivity only
// while unlocked; locked detections go to the clearly marked locked entry-point call site.
interface WakeSink {
    void deliver(WakeStore.WakeWord word, String command, SpeakerFacts.Fact speaker, boolean lockedAtDetection);
}
