package nl.fiechtor.agent;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import com.k2fsa.sherpa.onnx.Vad;
import java.io.File;
import java.util.Arrays;

// One command heard on a locked phone: the app records it itself, checks the whole clip against
// the trained voice, and only then hands that same clip to the on-device recognizer.
final class LockedListen {
    interface Done {
        // command is null when nothing may run; heardSpeech tells silence from a refused voice.
        // notice is set when the selected recognizer could not run at all.
        void done(SpeakerFacts.Fact speaker, String command, boolean heardSpeech, String notice);
    }

    private static final long RESULT_WAIT_MS = 8000L;
    private final Context app;
    private final String engine;
    private final Done done;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean cancelled;
    private volatile MicAudioSource mic;
    private volatile WakeSpeech.Session session;
    private volatile WakeSpeech.Factory speech;
    private volatile boolean finished;

    LockedListen(Context context, String engine, Done done) {
        app = context.getApplicationContext();
        this.engine = engine;
        this.done = done;
    }

    void start() { new Thread(this::run, "assistant-locked").start(); }

    // Main thread. Nothing is delivered afterwards.
    void cancel() {
        cancelled = true;
        finished = true;
        MicAudioSource m = mic;
        if (m != null) m.cancel();
        if (session != null) session.cancel();
        session = null;
        closeSpeech();
    }

    private void run() {
        SpeakerVerifier verifier = null;
        try {
            ModelFiles.ensure(app);
            File models = ModelFiles.dir(app);
            SpeakerProfile profile = WakeService.loadStore(app).speakerProfile();
            if (profile == null || !profile.ready()) { deliver(SpeakerFacts.Fact.MISMATCH, null, false, null); return; }
            verifier = SpeakerVerifier.create(models, profile);
            short[] heard = record(models);
            if (cancelled) return;
            if (heard == null) { deliver(SpeakerFacts.Fact.MISMATCH, null, false, null); return; }
            final SpeakerVerifier v = verifier;
            SpeakerCheck.Verdict verdict = SpeakerCheck.check(true, true, 0, heard, 0,
                p -> CommandVoice.speechFrames(models, p),
                (pcm, start, end) -> v.verify(CommandVoice.paddedSegment(pcm, start, end)).accepted);
            if (verdict.fact != SpeakerFacts.Fact.MATCH) { deliver(verdict.fact, null, true, null); return; }
            transcribe(heard);
        } catch (Exception | LinkageError e) {
            deliver(SpeakerFacts.Fact.MISMATCH, null, false, null);
        } finally {
            if (verifier != null) try { verifier.release(); } catch (Throwable ignored) {}
        }
    }

    // The command's audio up to the pause that ends it; null when nobody spoke.
    private short[] record(File models) throws Exception {
        short[] heard = new short[AudioFeatures.SAMPLE_RATE * (WakeHandover.HARD_CAP_MS + 500) / 1000];
        int length = 0;
        Vad vad = KwsFactory.createVad(models);
        AppAudio.recording(true);
        try (MicAudioSource source = new MicAudioSource()) {
            mic = source;
            short[] chunk = new short[SpeechGate.FRAME];
            float[] frame = new float[SpeechGate.FRAME];
            int fill = 0;
            WakeHandover.Endpoint endpoint = new WakeHandover.Endpoint(System.nanoTime() / 1000000L);
            while (!cancelled && length < heard.length) {
                int n = source.read(chunk, 0, Math.min(chunk.length, heard.length - length));
                if (n < 0) break;
                System.arraycopy(chunk, 0, heard, length, n);
                length += n;
                int state = 0;
                for (int i = 0; i < n && state == 0; i++) {
                    frame[fill++] = chunk[i] / 32768f;
                    if (fill < frame.length) continue;
                    fill = 0;
                    state = endpoint.update(vad.compute(frame) >= 0.5f, System.nanoTime() / 1000000L);
                }
                if (state != 0) break;
            }
            return endpoint.speechHeard() ? Arrays.copyOf(heard, length) : null;
        } finally {
            mic = null;
            AppAudio.recording(false);
            vad.release();
        }
    }

    private void transcribe(short[] heard) {
        if (finished) return;
        WakeSpeech.Factory factory = SpeechInputs.handover(app, engine);
        speech = factory;
        if (finished) { closeSpeech(); return; }
        if (!factory.available()) {
            finish(SpeakerFacts.Fact.MATCH, null, true, SpeechInputs.unavailableNotice(factory));
            return;
        }
        WakeSpeech.Session started = factory.start(Voice.DEFAULT_LANGUAGE, new WakeSpeech.Listener() {
            public void onPartial(String text) {}
            public void onResult(String text) { main.post(() -> finish(SpeakerFacts.Fact.MATCH, text, true)); }
            public void onError(int code, String message) {
                main.post(() -> finish(SpeakerFacts.Fact.MATCH, null, true,
                    message == null || message.isEmpty() ? "Speech recognition failed." : message));
            }
            public void onEndOfSpeech() {}
        });
        if (started == null) { finish(SpeakerFacts.Fact.MATCH, null, true, "Speech recognition could not start."); return; }
        session = started;
        if (finished) { started.cancel(); session = null; closeSpeech(); return; }
        started.feed(heard, 0, heard.length);
        started.finish();
        main.postDelayed(() -> finish(SpeakerFacts.Fact.MATCH, null, true), RESULT_WAIT_MS);
    }

    private void deliver(SpeakerFacts.Fact fact, String command, boolean heardSpeech, String notice) {
        main.post(() -> finish(fact, command, heardSpeech, notice));
    }

    private void finish(SpeakerFacts.Fact fact, String command, boolean heardSpeech) {
        finish(fact, command, heardSpeech, null);
    }

    private void finish(SpeakerFacts.Fact fact, String command, boolean heardSpeech, String notice) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post(() -> finish(fact, command, heardSpeech, notice));
            return;
        }
        closeSpeech();
        if (finished) return;
        finished = true;
        WakeSpeech.Session active = session;
        session = null;
        if (active != null) active.cancel();
        done.done(fact, command, heardSpeech, notice);
    }

    private synchronized void closeSpeech() {
        WakeSpeech.Factory active = speech;
        speech = null;
        if (active != null) try { active.close(); } catch (Throwable ignored) {}
    }
}
