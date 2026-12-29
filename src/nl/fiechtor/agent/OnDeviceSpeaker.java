package nl.fiechtor.agent;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import com.k2fsa.sherpa.onnx.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import kotlin.jvm.functions.Function1;

// Runs downloaded Supertonic 3 and Piper speech models with sherpa-onnx, behind
// VoiceIO.Output. Speech is generated sentence by sentence into a short streaming
// AudioTrack; Piper text is phonemized by the bundled espeak-ng program. When the model
// is missing or cannot load or run, speech falls back to Android's engine.
final class OnDeviceSpeaker implements VoiceIO.Output {
    private static final int STEPS = 5, THREADS = 4;
    private static final int AUDIO_BUFFER_SECONDS_NUMERATOR = 4;

    private final Context app;
    private final VoiceIO.Output fallback;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "agentlab-speech-model");
        t.setDaemon(true);
        return t;
    });

    private volatile String engine = "", language = Voice.DEFAULT_LANGUAGE, voiceName = "";
    private volatile int generation;
    private volatile OfflineTts tts;
    private String loadedKey = "";
    private volatile AudioTrack track;
    private volatile int trackRate;
    private final Envelope envelope = new Envelope();
    private volatile boolean active;
    private boolean speechMarked;
    private volatile Process phonemizer;

    // Main-thread state of the utterance being spoken.
    private int currentToken;
    private VoiceIO.Input.SpeakDone currentDone;

    OnDeviceSpeaker(Context context, VoiceIO.Output fallback) {
        app = context.getApplicationContext();
        this.fallback = fallback;
    }

    @Override public void init() {}

    @Override public boolean ready() { return SpeechModels.isModelEngine(engine); }

    @Override public void setEngine(String next) {
        String value = next == null ? "" : next.trim();
        if (value.equals(engine)) return;
        engine = value;
        interrupt(false);
        try { worker.execute(this::releaseModel); } catch (RejectedExecutionException ignored) {}
    }

    @Override public void setLanguageVoice(String lang, String voice) {
        language = Voice.normalizeLanguage(lang);
        voiceName = Voice.normalizeVoiceName(voice);
    }

    @Override public void speak(final String text, final VoiceIO.Input.SpeakDone done) {
        if (text == null || text.trim().isEmpty()) { if (done != null) done.done(true); return; }
        final String eng = engine, lang = language, voice = voiceName;
        if (!SpeechModels.isModelEngine(eng)) { interrupt(true); fallback.speak(text, done); return; }
        SpeechModels.Entry entry = SpeechModels.entryFor(eng, lang, voice);
        File root = SpeechModels.root(app.getFilesDir());
        if (entry == null || !SpeechModels.installed(root, entry) || SpeechModels.loadFailure(entry.id) != null) {
            interrupt(true);
            try { worker.execute(this::releaseModel); } catch (RejectedExecutionException ignored) {}
            fallback.speak(text, done);
            return;
        }
        interrupt(true);
        final int gen = generation;
        final SpeechModels.ModelVoice picked = SpeechModels.voiceFor(entry, voice);
        synchronized (this) { currentToken = gen; currentDone = done; }
        active = true;
        markSpeech(true);
        final SpeechModels.Entry selected = entry;
        try {
            worker.execute(() -> runSpeak(gen, text, selected, picked, lang));
        } catch (RejectedExecutionException e) {
            synchronized (this) { if (currentToken == gen) { currentToken = 0; currentDone = null; } }
            active = false;
            markSpeech(false);
            fallback.speak(text, done);
        }
    }

    private void runSpeak(int gen, String text, SpeechModels.Entry entry, SpeechModels.ModelVoice voice, String lang) {
        AudioTrack out = null;
        ExecutorService player = null;
        boolean started = false;
        try {
            OfflineTts model = ensureModel(entry);
            if (gen != generation) return;
            List<String> sentences = entry.piper() ? phonemize(entry, gen, text) : SpeechText.sentences(text);
            if (sentences.isEmpty()) throw new IOException("No speech to synthesize.");
            if (gen != generation) return;
            int sampleRate = model.sampleRate();
            out = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(new AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                // Playback starts when the buffer fills, so keep it shorter than any sentence.
                .setBufferSizeInBytes((int) Math.max((long) sampleRate * 4 / 5,
                    AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)))
                .build();
            synchronized (this) {
                if (gen != generation) return;
                trackRate = sampleRate;
                track = out;
            }
            envelope.begin(sampleRate, Envelope.PCM_FLOAT, 1);
            out.play();
            started = true;
            final AudioTrack audio = out;
            final ExecutorService players = Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "agentlab-speech-play");
                t.setDaemon(true);
                return t;
            });
            player = players;
            final long[] written = {0};
            Function1<float[], Integer> play = new Function1<float[], Integer>() {
                @Override public Integer invoke(float[] samples) {
                    if (gen != generation) return 0;
                    if (samples != null && samples.length > 0) {
                        float[] copy = samples.clone();
                        envelope.add(copy);
                        written[0] += copy.length;
                        players.execute(() -> writeBlocking(audio, copy, gen));
                    }
                    return 1;
                }
            };
            for (String sentence : sentences) {
                if (gen != generation) return;
                GenerationConfig config = new GenerationConfig();
                config.setSid(voice == null ? 0 : voice.sid);
                config.setSpeed(1f);
                if (entry.piper()) {
                    int[] cps = SpeechText.phonemeCodepoints(sentence);
                    if (cps.length == 0) continue;
                    config.setPhonemeCodepoints(new int[][]{cps});
                    model.generateWithConfigAndCallback("", config, play);
                } else {
                    config.setNumSteps(STEPS);
                    config.setExtra(Collections.singletonMap("lang", SpeechModels.supertonicLanguage(lang)));
                    model.generateWithConfigAndCallback(sentence, config, play);
                }
            }
            if (gen != generation) return;
            if (written[0] <= 0) throw new IOException("No audio was made.");
            final long totalFrames = written[0];
            players.execute(() -> {
                try {
                    while (gen == generation) {
                        int head;
                        try { head = audio.getPlaybackHeadPosition(); } catch (RuntimeException e) { break; }
                        if (head >= totalFrames) break;
                        Thread.sleep(40);
                    }
                } catch (InterruptedException ignored) {}
            });
            players.shutdown();
            long deadline = SystemClock.elapsedRealtime()
                + Math.max(30000L, totalFrames * 3000L / sampleRate + 10000L);
            while (gen == generation && !players.awaitTermination(100, TimeUnit.MILLISECONDS)) {
                if (Thread.currentThread().isInterrupted() || SystemClock.elapsedRealtime() > deadline) break;
            }
            if (gen != generation) return;
            main.post(() -> finishUtterance(gen, true));
        } catch (Throwable t) {
            if (gen != generation) return;
            boolean beforeAudio = !started;
            String message = t.getMessage();
            SpeechModels.recordLoadFailure(entry.id, message == null || message.trim().isEmpty()
                ? t.getClass().getSimpleName() : message);
            if (beforeAudio) main.post(() -> failToFallback(gen, text));
            else main.post(() -> finishUtterance(gen, false));
        } finally {
            if (out != null) releaseTrack(out);
            if (player != null) player.shutdownNow();
        }
    }

    private void writeBlocking(AudioTrack out, float[] samples, int gen) {
        try {
            int offset = 0;
            while (offset < samples.length && gen == generation) {
                int n = out.write(samples, offset, samples.length - offset, AudioTrack.WRITE_BLOCKING);
                if (n <= 0) break;
                offset += n;
            }
        } catch (RuntimeException ignored) {}
    }

    private OfflineTts ensureModel(SpeechModels.Entry entry) throws IOException {
        if (tts != null && entry.id.equals(loadedKey)) return tts;
        releaseModel();
        File dir = new File(SpeechModels.root(app.getFilesDir()), entry.id);
        OfflineTtsModelConfig modelConfig = new OfflineTtsModelConfig();
        modelConfig.setNumThreads(THREADS);
        if (entry.piper()) {
            OfflineTtsVitsModelConfig vits = new OfflineTtsVitsModelConfig();
            vits.setModel(new File(dir, entry.modelFile).getPath());
            vits.setTokens(new File(dir, "tokens.txt").getPath());
            modelConfig.setVits(vits);
        } else {
            OfflineTtsSupertonicModelConfig supertonic = new OfflineTtsSupertonicModelConfig();
            supertonic.setDurationPredictor(new File(dir, "duration_predictor.int8.onnx").getPath());
            supertonic.setTextEncoder(new File(dir, "text_encoder.int8.onnx").getPath());
            supertonic.setVectorEstimator(new File(dir, "vector_estimator.int8.onnx").getPath());
            supertonic.setVocoder(new File(dir, "vocoder.int8.onnx").getPath());
            supertonic.setTtsJson(new File(dir, "tts.json").getPath());
            supertonic.setUnicodeIndexer(new File(dir, "unicode_indexer.bin").getPath());
            supertonic.setVoiceStyle(new File(dir, "voice.bin").getPath());
            modelConfig.setSupertonic(supertonic);
        }
        OfflineTtsConfig config = new OfflineTtsConfig();
        config.setModel(modelConfig);
        config.setMaxNumSentences(1);
        OfflineTts loaded = new OfflineTts(null, config);
        tts = loaded;
        loadedKey = entry.id;
        SpeechModels.clearLoadFailure(entry.id);
        return loaded;
    }

    private void releaseModel() {
        OfflineTts old = tts;
        tts = null;
        loadedKey = "";
        if (old != null) {
            try { old.release(); } catch (RuntimeException ignored) {}
        }
    }

    private List<String> phonemize(SpeechModels.Entry entry, int gen, String text) throws IOException, InterruptedException {
        File dir = new File(SpeechModels.root(app.getFilesDir()), entry.id);
        File binary = new File(app.getApplicationInfo().nativeLibraryDir, "libespeakng_phonemize.so");
        if (!binary.isFile()) throw new IOException("The phonemizer is missing.");
        ProcessBuilder builder = new ProcessBuilder(binary.getPath(),
            "--data-dir", new File(dir, "espeak-ng-data").getPath(),
            "--voice", entry.espeakVoice);
        builder.directory(dir);
        final Process process = builder.start();
        phonemizer = process;
        try {
            Thread errors = new Thread(() -> {
                byte[] buf = new byte[2048];
                try (InputStream in = process.getErrorStream()) { while (in.read(buf) >= 0) {} }
                catch (IOException ignored) {}
            }, "agentlab-phonemizer-err");
            errors.setDaemon(true);
            errors.start();
            try (OutputStream in = process.getOutputStream()) {
                in.write(text.getBytes(StandardCharsets.UTF_8));
            } catch (IOException e) {
                if (gen != generation) return new ArrayList<>();
                throw e;
            }
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (InputStream in = process.getInputStream()) {
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) >= 0) {
                    if (gen != generation) { process.destroy(); return new ArrayList<>(); }
                    bytes.write(buf, 0, n);
                }
            }
            int code = process.waitFor();
            errors.join(500);
            if (gen != generation) return new ArrayList<>();
            if (code != 0) throw new IOException("The phonemizer failed.");
            return SpeechText.phonemeLines(new String(bytes.toByteArray(), StandardCharsets.UTF_8));
        } finally {
            if (phonemizer == process) phonemizer = null;
            try { process.destroy(); } catch (RuntimeException ignored) {}
        }
    }

    private void failToFallback(int gen, String text) {
        VoiceIO.Input.SpeakDone done;
        synchronized (this) {
            if (gen != generation || currentToken != gen) return;
            currentToken = 0;
            done = currentDone;
            currentDone = null;
        }
        active = false;
        markSpeech(false);
        fallback.speak(text, done);
    }

    private void finishUtterance(int gen, boolean ok) {
        VoiceIO.Input.SpeakDone done;
        synchronized (this) {
            if (gen != generation || currentToken != gen) return;
            currentToken = 0;
            done = currentDone;
            currentDone = null;
        }
        active = false;
        markSpeech(false);
        if (done != null) done.done(ok);
    }

    private void interrupt(boolean notifyOld) {
        VoiceIO.Input.SpeakDone old;
        synchronized (this) {
            old = currentDone;
            currentDone = null;
            currentToken = 0;
            generation++;
        }
        active = false;
        markSpeech(false);
        Process process = phonemizer;
        phonemizer = null;
        if (process != null) { try { process.destroy(); } catch (RuntimeException ignored) {} }
        stopTrack();
        if (notifyOld && old != null) old.done(false);
    }

    private void stopTrack() {
        AudioTrack old;
        synchronized (this) { old = track; track = null; }
        if (old != null) releaseTrack(old);
    }

    private void releaseTrack(AudioTrack audio) {
        synchronized (this) { if (track == audio) track = null; }
        try { audio.pause(); } catch (RuntimeException ignored) {}
        try { audio.flush(); } catch (RuntimeException ignored) {}
        try { audio.release(); } catch (RuntimeException ignored) {}
    }

    private synchronized void markSpeech(boolean on) {
        if (speechMarked == on) return;
        speechMarked = on;
        AppAudio.speaking(on);
    }

    @Override public void chime(VoiceIO.Input.SpeakDone done) { fallback.chime(done); }

    @Override public void stop() { interrupt(false); }

    @Override public void shutdown() {
        interrupt(false);
        try { worker.execute(this::releaseModel); } catch (RejectedExecutionException ignored) {}
        worker.shutdown();
    }

    @Override public float level() {
        AudioTrack current = track;
        if (!active || current == null) return 0f;
        if (!envelope.known()) return -1f;
        long frames;
        try { frames = current.getPlaybackHeadPosition(); } catch (RuntimeException e) { return 0f; }
        int rate = trackRate;
        return rate <= 0 ? 0f : envelope.at(frames * 1000L / rate);
    }

    boolean isPlaying() { return active && track != null; }

    @Override public List<String> voices(String lang) {
        return SpeechModels.voiceNames(engine, Voice.normalizeLanguage(lang));
    }

    @Override public List<String[]> engines() {
        ArrayList<String[]> out = new ArrayList<>();
        for (String id : SpeechModels.modelEngines()) out.add(new String[]{id, SpeechModels.engineLabel(id)});
        return out;
    }
}
