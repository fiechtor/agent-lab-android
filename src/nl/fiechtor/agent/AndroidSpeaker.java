package nl.fiechtor.agent;

import android.content.Context;
import android.content.Intent;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.ToneGenerator;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import java.util.*;

// Android's TextToSpeech with offline voices behind VoiceIO.Output. The engine package is
// app-wide; the voice and language are applied for the current profile before each reply.
final class AndroidSpeaker implements VoiceIO.Output {
    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private TextToSpeech tts;
    private boolean ready;
    private boolean initStarted, initFailed, offlineVoice;
    private int ttsGeneration;
    private String engine = "", language = Voice.DEFAULT_LANGUAGE, voiceName = "";
    private String pendingText;
    private VoiceIO.Input.SpeakDone pendingDone;
    private long utteranceSeq;
    private String currentUtterance;
    private VoiceIO.Input.SpeakDone currentDone;
    private ToneGenerator chimeTone;
    private VoiceIO.Input.SpeakDone chimeDone;
    private Runnable chimeFinish;
    private boolean speechMarked, chimeMarked;
    // The audio of the utterance being spoken, filled and timed on the engine's threads.
    private final Envelope envelope = new Envelope();
    private volatile String heardUtterance;
    private volatile long playingSince;

    AndroidSpeaker(Context context) { app = context.getApplicationContext(); }

    @Override public void init() {
        if (initStarted) return;
        initStarted = true;
        create(engine);
    }

    private void create(final String wantedEngine) {
        final int gen = ++ttsGeneration;
        markSpeech(false);
        markChime(false);
        if (tts != null) { try { tts.shutdown(); } catch (RuntimeException ignored) {} tts = null; }
        ready = false;
        TextToSpeech.OnInitListener listener = status -> main.post(() -> onInit(gen, status, wantedEngine));
        try {
            if (wantedEngine == null || wantedEngine.isEmpty()) tts = new TextToSpeech(app, listener);
            else tts = new TextToSpeech(app, listener, wantedEngine);
        } catch (RuntimeException e) {
            ready = false;
            if (wantedEngine != null && !wantedEngine.isEmpty() && engine.equals(wantedEngine)) {
                engine = "";
                initFailed = false;
                create("");
            } else {
                initFailed = true;
                failPending();
            }
            return;
        }
    }

    private void markSpeech(boolean on) {
        if (speechMarked == on) return;
        speechMarked = on;
        AppAudio.speaking(on);
    }
    private void markChime(boolean on) {
        if (chimeMarked == on) return;
        chimeMarked = on;
        AppAudio.speaking(on);
    }

    private void failPending() {
        markSpeech(false);
        String text = pendingText;
        VoiceIO.Input.SpeakDone done = pendingDone;
        pendingText = null; pendingDone = null;
        // Without a usable engine, let the caller leave the speaking state.
        if (text != null && done != null) done.done(false);
    }

    private void onInit(int gen, int status, String wantedEngine) {
        if (gen != ttsGeneration) return;
        if (status != TextToSpeech.SUCCESS) {
            ready = false;
            if (wantedEngine != null && !wantedEngine.isEmpty() && engine.equals(wantedEngine)) {
                engine = "";
                initFailed = false;
                create("");
            } else {
                initFailed = true;
                failPending();
            }
            return;
        }
        initFailed = false;
        ready = true;
        try {
            tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                public void onStart(String utteranceId) {
                    if (utteranceId != null && utteranceId.equals(heardUtterance)) playingSince = SystemClock.elapsedRealtime();
                }
                @Override public void onBeginSynthesis(String utteranceId, int sampleRate, int format, int channels) {
                    if (utteranceId == null || !utteranceId.equals(heardUtterance)) return;
                    envelope.begin(sampleRate, format == AudioFormat.ENCODING_PCM_8BIT ? Envelope.PCM_8
                        : format == AudioFormat.ENCODING_PCM_FLOAT ? Envelope.PCM_FLOAT : Envelope.PCM_16, channels);
                }
                @Override public void onAudioAvailable(String utteranceId, byte[] audio) {
                    if (utteranceId != null && utteranceId.equals(heardUtterance)) envelope.add(audio);
                }
                public void onDone(String utteranceId) { main.post(() -> finishUtterance(utteranceId, true)); }
                public void onError(String utteranceId) { main.post(() -> finishUtterance(utteranceId, false)); }
                public void onStop(String utteranceId, boolean interrupted) { main.post(() -> finishUtterance(utteranceId, false)); }
            });
        } catch (RuntimeException ignored) {}
        applyLanguageVoice();
        if (pendingText != null && !pendingText.isEmpty()) {
            String text = pendingText;
            VoiceIO.Input.SpeakDone done = pendingDone;
            pendingText = null;
            pendingDone = null;
            speak(text, done);
        }
    }

    private void finishUtterance(String id, boolean ok) {
        if (id == null || !id.equals(currentUtterance)) return;
        markSpeech(false);
        VoiceIO.Input.SpeakDone done = currentDone;
        currentUtterance = null;
        currentDone = null;
        if (done != null) done.done(ok);
    }

    @Override public boolean ready() { return ready; }

    @Override public void setEngine(String next) {
        String value = next == null ? "" : next.trim();
        if (value.equals(engine) && (initStarted || value.isEmpty())) return;
        engine = value;
        if (!initStarted) { initStarted = true; }
        create(engine);
    }

    @Override public void setLanguageVoice(String lang, String voice) {
        language = Voice.normalizeLanguage(lang);
        voiceName = Voice.normalizeVoiceName(voice);
        if (ready) applyLanguageVoice();
    }

    private void applyLanguageVoice() {
        offlineVoice = false;
        if (!ready || tts == null) return;
        try {
            Locale locale = Locale.forLanguageTag(language);
            tts.setLanguage(locale);
            android.speech.tts.Voice chosen = pickVoice(locale, voiceName);
            if (chosen == null) return;
            tts.setVoice(chosen);
            tts.setSpeechRate(1.0f);
            tts.setPitch(1.0f);
            offlineVoice = true;
        } catch (RuntimeException ignored) {}
    }

    private android.speech.tts.Voice pickVoice(Locale locale, String wanted) {
        Set<android.speech.tts.Voice> all;
        try { all = tts.getVoices(); } catch (RuntimeException e) { return null; }
        if (all == null) return null;
        android.speech.tts.Voice match = null, named = null, fallback = null;
        for (android.speech.tts.Voice v : all) {
            if (v == null || !offline(v)) continue;
            Locale vl = v.getLocale();
            if (vl == null || !vl.getLanguage().equals(locale.getLanguage())) continue;
            if (fallback == null) fallback = v;
            if (wanted != null && !wanted.isEmpty() && wanted.equals(v.getName())) named = v;
            if (vl.equals(locale) && (match == null || (named == null && match != null))) {
                if (match == null) match = v;
            }
        }
        if (wanted != null && !wanted.isEmpty()) return named != null ? named : (match != null ? match : fallback);
        return match != null ? match : fallback;
    }

    private static boolean offline(android.speech.tts.Voice voice) {
        try {
            if (voice.isNetworkConnectionRequired()) return false;
            Set<String> features = voice.getFeatures();
            if (features != null && features.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)) return false;
            return true;
        } catch (RuntimeException e) { return false; }
    }

    @Override public void speak(String text, VoiceIO.Input.SpeakDone done) {
        if (text == null || text.trim().isEmpty()) { if (done != null) done.done(true); return; }
        if (!initStarted || initFailed) {
            initFailed = false; initStarted = false;
            init();
        }
        if (initFailed && !ready) { if (done != null) done.done(false); return; }
        if (!ready || tts == null) {
            pendingText = text;
            pendingDone = done;
            return;
        }
        if (!offlineVoice) { if (done != null) done.done(false); return; }
        if (currentDone != null && currentUtterance != null) {
            markSpeech(false);
            VoiceIO.Input.SpeakDone old = currentDone;
            currentDone = null;
            currentUtterance = null;
            old.done(false);
        }
        currentUtterance = "voice-" + (++utteranceSeq);
        currentDone = done;
        envelope.begin(0, Envelope.PCM_16, 1);
        playingSince = 0;
        heardUtterance = currentUtterance;
        int result;
        try { result = tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, currentUtterance); }
        catch (RuntimeException e) { result = TextToSpeech.ERROR; }
        if (result == TextToSpeech.ERROR) { markSpeech(false); finishUtterance(currentUtterance, false); }
        else markSpeech(true);
    }

    @Override public float level() {
        long since = playingSince;
        if (currentUtterance == null || since == 0) return 0f;
        return envelope.known() ? envelope.at(SystemClock.elapsedRealtime() - since) : -1f;
    }

    @Override public void chime(VoiceIO.Input.SpeakDone done) {
        stopChime(false);
        try {
            chimeTone = new ToneGenerator(AudioManager.STREAM_MUSIC, 80);
            chimeDone = done;
            if (!chimeTone.startTone(ToneGenerator.TONE_PROP_BEEP, 160)) { finishChime(false); return; }
            markChime(true);
            chimeFinish = () -> finishChime(true);
            main.postDelayed(chimeFinish, 220);
        } catch (RuntimeException e) { finishChime(false); }
    }

    private void finishChime(boolean ok) {
        markChime(false);
        VoiceIO.Input.SpeakDone done = chimeDone;
        chimeDone = null;
        chimeFinish = null;
        ToneGenerator tone = chimeTone;
        chimeTone = null;
        if (tone != null) {
            try { tone.stopTone(); } catch (RuntimeException ignored) {}
            try { tone.release(); } catch (RuntimeException ignored) {}
        }
        if (done != null) done.done(ok);
    }

    private void stopChime(boolean notify) {
        markChime(false);
        VoiceIO.Input.SpeakDone done = chimeDone;
        chimeDone = null;
        if (chimeFinish != null) { main.removeCallbacks(chimeFinish); chimeFinish = null; }
        ToneGenerator tone = chimeTone;
        chimeTone = null;
        if (tone != null) {
            try { tone.stopTone(); } catch (RuntimeException ignored) {}
            try { tone.release(); } catch (RuntimeException ignored) {}
        }
        if (notify && done != null) done.done(false);
    }

    @Override public void stop() {
        markSpeech(false);
        pendingText = null;
        pendingDone = null;
        String id = currentUtterance;
        currentUtterance = null;
        currentDone = null;
        stopChime(false);
        if (ready && tts != null) {
            try { tts.stop(); } catch (RuntimeException ignored) {}
        }
        // The caller handles interruption; stale callbacks are ignored by id.
        if (id == null) return;
    }

    @Override public void shutdown() {
        stop();
        markSpeech(false);
        markChime(false);
        if (tts != null) {
            try { tts.shutdown(); } catch (RuntimeException ignored) {}
            tts = null;
        }
        ready = false;
        initStarted = false;
    }

    @Override public List<String> voices(String language) {
        ArrayList<String> out = new ArrayList<>();
        if (!ready || tts == null) return out;
        Locale locale = Locale.forLanguageTag(Voice.normalizeLanguage(language));
        Set<android.speech.tts.Voice> all;
        try { all = tts.getVoices(); } catch (RuntimeException e) { return out; }
        if (all == null) return out;
        for (android.speech.tts.Voice v : all) {
            if (v == null || v.getLocale() == null || !offline(v)) continue;
            if (!v.getLocale().getLanguage().equals(locale.getLanguage())) continue;
            if (!out.contains(v.getName())) out.add(v.getName());
        }
        Collections.sort(out);
        return out;
    }

    @Override public List<String[]> engines() {
        ArrayList<String[]> out = new ArrayList<>();
        LinkedHashSet<String> seen = new LinkedHashSet<>();
        try {
            List<ResolveInfo> services = app.getPackageManager()
                .queryIntentServices(new Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE), 0);
            if (services != null) for (ResolveInfo info : services) {
                if (info.serviceInfo == null) continue;
                String pkg = info.serviceInfo.packageName;
                if (pkg == null || !seen.add(pkg)) continue;
                CharSequence label = info.loadLabel(app.getPackageManager());
                out.add(new String[]{pkg, label == null ? pkg : label.toString()});
            }
        } catch (RuntimeException ignored) {}
        return out;
    }
}
