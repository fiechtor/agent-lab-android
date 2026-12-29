package nl.fiechtor.agent;

import android.content.Context;
import java.util.*;

// The app's speech output: Android's TextToSpeech, or a downloaded on-device model
// (Supertonic 3 or Piper) when one is chosen. The model falls back to Android's engine
// while it is not downloaded or cannot load or run.
final class SpeechOutput implements VoiceIO.Output {
    private final AndroidSpeaker android;
    private final OnDeviceSpeaker model;
    private String engine = "", language = Voice.DEFAULT_LANGUAGE, voiceName = "";

    SpeechOutput(Context context) {
        Context app = context.getApplicationContext();
        android = new AndroidSpeaker(app);
        model = new OnDeviceSpeaker(app, android);
    }

    @Override public void init() {
        android.init();
    }

    @Override public boolean ready() {
        return SpeechModels.isModelEngine(engine) ? model.ready() : android.ready();
    }

    @Override public void setEngine(String next) {
        String value = next == null ? "" : next.trim();
        if (value.equals(engine)) return;
        engine = value;
        if (SpeechModels.isModelEngine(value)) {
            android.setEngine("");
            model.setEngine(value);
        } else {
            model.setEngine("");
            android.setEngine(value);
        }
    }

    @Override public void setLanguageVoice(String lang, String voice) {
        language = Voice.normalizeLanguage(lang);
        voiceName = Voice.normalizeVoiceName(voice);
        android.setLanguageVoice(language, voiceName);
        model.setLanguageVoice(language, voiceName);
    }

    @Override public void speak(String text, VoiceIO.Input.SpeakDone done) {
        if (SpeechModels.isModelEngine(engine)) model.speak(text, done);
        else android.speak(text, done);
    }

    @Override public void chime(VoiceIO.Input.SpeakDone done) {
        android.chime(done);
    }

    @Override public void stop() {
        model.stop();
        android.stop();
    }

    @Override public void shutdown() {
        model.shutdown();
        android.shutdown();
    }

    @Override public float level() {
        return model.isPlaying() ? model.level() : android.level();
    }

    @Override public List<String> voices(String lang) {
        if (SpeechModels.isModelEngine(engine)) return model.voices(lang);
        return android.voices(lang);
    }

    @Override public List<String[]> engines() {
        ArrayList<String[]> out = new ArrayList<>(android.engines());
        for (String id : SpeechModels.modelEngines())
            out.add(new String[]{id, SpeechModels.engineLabel(id)});
        return out;
    }
}
