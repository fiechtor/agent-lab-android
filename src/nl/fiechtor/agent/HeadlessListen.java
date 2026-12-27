package nl.fiechtor.agent;

// The one locked fallback listen that may run: when it may start or go on, which recognizer's
// callbacks still count, and what is delivered. Main thread only; Android sits behind Host.
final class HeadlessListen {
    interface Host {
        boolean conditionsMatch();
        // Agent Lab records or speaks, apart from this listener's own recording (null for none).
        boolean otherAudio(VoiceIO.Input own);
        boolean hasSpeakerProfile();
        boolean stopping();
        VoiceIO.Input recognizer();
        void note(String detail, WakeStore.WakeWord word);
        // Refusal feedback for a command nobody recorded, because its voice could not match.
        void refuse(WakeStore.WakeWord word);
        void deliver(WakeStore.WakeWord word, String command, SpeakerFacts.Fact speaker);
        void ended(String title, String text);
    }

    private final Host host;
    private VoiceIO.Input current;

    HeadlessListen(Host host) { this.host = host; }

    // The same rules as wake listening: the conditions hold and Agent Lab is not otherwise
    // recording or speaking.
    private boolean allowed(VoiceIO.Input own) { return host.conditionsMatch() && !host.otherAudio(own); }

    boolean active() { return current != null; }

    void start(WakeStore.WakeWord word) {
        cancel();
        if (!allowed(null)) {
            host.note("Fallback · headless listen not started: listening is paused", word);
            host.ended("Wake words stopped", "Listening is paused by its conditions.");
            return;
        }
        // This recognizer's audio cannot be checked, so with voice training the answer is known.
        if (host.hasSpeakerProfile()) {
            host.note("Fallback · headless listen not started: the voice cannot be checked", word);
            host.refuse(word);
            host.ended("Wake word detected", "Listening stopped.");
            return;
        }
        final VoiceIO.Input recognizer = host.recognizer();
        if (!recognizer.available()) {
            host.note("Fallback · headless recognizer unavailable", word);
            host.ended("Wake words stopped", "Headless recognizer unavailable.");
            return;
        }
        current = recognizer;
        recognizer.start(Voice.DEFAULT_LANGUAGE, new VoiceIO.Input.Listener() {
            public void onReady() {}
            public void onPartial(String text) {}
            public void onResult(String text) {
                if (!finish(recognizer)) return;
                if (!allowed(null)) {
                    host.note("Fallback · headless result dropped: listening is paused", word);
                    host.ended("Wake words stopped", "Listening is paused by its conditions.");
                    return;
                }
                String command = WakeHandover.stripWakePhrase(text, word);
                if (command == null) host.note("Fallback · headless listen had no command", word);
                // Read now: voice training may have been added during the listen.
                host.deliver(word, command, WakeDeliveryPolicy.headlessFallbackSpeaker(host.hasSpeakerProfile()));
                host.ended("Wake word detected", "Listening stopped.");
            }
            public void onError(int code, String message) {
                if (!finish(recognizer)) return;
                host.note("Fallback · headless listen failed: " + message, word);
                host.ended("Wake words stopped", "Headless listening failed: " + message);
            }
            public void onLevel(float rms) {}
        });
    }

    // Cancels a listen whose conditions no longer hold; true when it did.
    boolean recheck() {
        if (current == null || allowed(current)) return false;
        cancel();
        host.note("Fallback · headless listen cancelled: listening is paused", null);
        return true;
    }

    // True once, for the current recognizer only: a cancelled or replaced one changes nothing.
    private boolean finish(VoiceIO.Input recognizer) {
        if (current != recognizer) return false;
        current = null;
        if (host.stopping()) return false;
        recognizer.destroy();
        return true;
    }

    void cancel() {
        VoiceIO.Input old = current;
        current = null;
        if (old != null) try { old.destroy(); } catch (RuntimeException ignored) {}
    }
}
