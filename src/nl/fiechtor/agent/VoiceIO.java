package nl.fiechtor.agent;

import java.util.*;

// Small interfaces over Android's on-device speech recognition and text-to-speech.
// Audio never leaves the phone: recognizer implementation uses the on-device service only.
interface VoiceIO {
    interface Input {
        int MODEL_READY = 1, MODEL_NEEDS_DOWNLOAD = 2, MODEL_DOWNLOADING = 3, MODEL_UNSUPPORTED = 4, MODEL_ERROR = 5;
        interface Listener {
            void onReady();
            void onPartial(String text);
            void onResult(String text);
            void onError(int code, String message);
            void onLevel(float rms);
        }
        interface ModelCallback { void status(int state, String message); }
        interface SpeakDone { void done(boolean spoken); }
        boolean available();
        void start(String language, Listener listener);
        void stop();
        void destroy();
        void checkModel(String language, ModelCallback callback);
        void requestModel(String language, ModelCallback callback);
    }
    interface Output {
        void init();
        boolean ready();
        void setEngine(String engine);
        void setLanguageVoice(String language, String voiceName);
        void speak(String text, Input.SpeakDone done);
        void chime(Input.SpeakDone done);
        void stop();
        void shutdown();
        // How loud the speech being played is now (0..1), 0 when silent, -1 when the engine does not say.
        float level();
        List<String> voices(String language);
        List<String[]> engines();
    }
}
