package nl.fiechtor.agent;

// Picks the on-device speech recognizer and wake hand-over speech from the app-wide setting.
final class SpeechInputs {
    private SpeechInputs() {}

    static VoiceIO.Input recognizer(android.content.Context context, String engine) {
        return Store.RECOGNITION_SHERPA.equals(Store.normalizeRecognitionEngine(engine))
            ? new SherpaRecognizer(context) : new AndroidRecognizer(context);
    }

    static WakeSpeech.Factory handover(android.content.Context context, String engine) {
        return Store.RECOGNITION_SHERPA.equals(Store.normalizeRecognitionEngine(engine))
            ? new SherpaHandoverSpeech(context) : new AndroidHandoverSpeech(context);
    }

    // Whether the recognizer itself is recording, so AppAudio can leave out its own capture.
    static boolean recording(VoiceIO.Input own) {
        if (own instanceof AndroidRecognizer) return ((AndroidRecognizer) own).recording();
        if (own instanceof SherpaRecognizer) return ((SherpaRecognizer) own).recording();
        return false;
    }

    static String unavailableNotice(WakeSpeech.Factory speech) {
        String reason = speech == null ? "" : speech.unavailableReason();
        if (reason == null || reason.isEmpty()) return "Speech recognition is unavailable.";
        return "Speech recognition is unavailable: " + reason + ".";
    }
}
