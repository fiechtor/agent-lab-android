package nl.fiechtor.agent;

// The one locked fallback listen that may run: when it may start or go on, and which
// recognizer's callbacks still count. Main thread only.
final class HeadlessListen<T> {
    private T current;

    // The same rules as wake listening: the conditions hold and Agent Lab is not otherwise
    // recording or speaking. otherAudio leaves out this listener's own recording.
    static boolean allowed(boolean contextMatches, boolean otherAudio) { return contextMatches && !otherAudio; }

    T current() { return current; }
    void begin(T recognizer) { current = recognizer; }
    boolean mustCancel(boolean contextMatches, boolean otherAudio) {
        return current != null && !allowed(contextMatches, otherAudio);
    }
    // True once, for the current recognizer only: a cancelled or replaced one changes nothing.
    boolean finish(T recognizer) {
        if (recognizer == null || current != recognizer) return false;
        current = null;
        return true;
    }
    T cancel() { T old = current; current = null; return old; }
}
