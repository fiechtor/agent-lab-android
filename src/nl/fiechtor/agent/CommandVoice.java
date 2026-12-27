package nl.fiechtor.agent;

import com.k2fsa.sherpa.onnx.*;
import java.io.File;

// Audio helpers of the voice check, shared by wake commands and the locked assistant.
final class CommandVoice {
    private CommandVoice() {}

    // The voice check uses its own detector whether or not the VAD setting is on: a level
    // threshold would turn constant room noise into one long run of "speech".
    static boolean[] speechFrames(File modelDir, short[] pcm) {
        Vad vad = null;
        try {
            vad = KwsFactory.createVad(modelDir);
            boolean[] out = new boolean[(pcm.length + SpeakerCheck.FRAME - 1) / SpeakerCheck.FRAME];
            for (int f = 0; f < out.length; f++) {
                float[] frame = new float[SpeakerCheck.FRAME];
                int off = f * SpeakerCheck.FRAME, n = Math.min(frame.length, pcm.length - off);
                for (int i = 0; i < n; i++) frame[i] = pcm[off + i] / 32768f;
                out[f] = vad.compute(frame) >= SpeakerCheck.SPEECH_PROBABILITY;
            }
            return out;
        } catch (Exception | LinkageError e) {
            return null;
        } finally {
            if (vad != null) try { vad.release(); } catch (Throwable ignored) {}
        }
    }

    static short[] paddedSegment(short[] pcm, int start, int end) {
        int len = Math.max(0, end - start), pad = 1280;
        short[] segment = new short[len + pad * 2];
        if (len > 0) System.arraycopy(pcm, start, segment, pad, len);
        return segment;
    }
}
