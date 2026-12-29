package nl.fiechtor.agent;

// Speech recognition over the same audio stream as the wake word. Android's injected
// on-device recognizer implements this; a test harness can supply another factory.
interface WakeSpeech {
    interface Listener {
        void onPartial(String text);
        void onResult(String text);
        void onError(int code, String message);
        void onEndOfSpeech();
    }
    interface Session {
        void feed(short[] pcm, int offset, int count);
        void finish();
        void cancel();
    }
    interface Factory {
        boolean available();
        String unavailableReason();
        Session start(String language, Listener listener);
        // Releases any native recognizer the factory was preloading or still holds. Safe to call
        // more than once, and safe while the model is still loading or a session is running.
        default void close() {}
    }
}
