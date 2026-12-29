package nl.fiechtor.agent;

import java.util.Arrays;

// Which part of a clip is speech, from the voice detector's per-frame decisions. Room noise
// and clicks are not speech: only runs of a few frames count. Pure Java.
final class SpeechTake {
    static final int FRAME = SpeakerCheck.FRAME; // 32 ms
    static final int ONSET_FRAMES = 3, MIN_VOICED_FRAMES = 6, END_SILENCE_FRAMES = 22;
    static final int LEAD_FRAMES = 6, TAIL_FRAMES = 10;
    private int frames, run, silence, voiced, first = -1, last = -1;

    // True once speech has been followed by enough silence to end the take.
    boolean accept(boolean speech) {
        int at = frames++;
        if (speech) {
            run++;
            if (run >= ONSET_FRAMES) {
                if (first < 0) first = at - run + 1;
                voiced += run == ONSET_FRAMES ? ONSET_FRAMES : 1;
                last = at;
                silence = 0;
            } else if (first >= 0) silence++;
        } else {
            run = 0;
            if (first >= 0) silence++;
        }
        return heard() && silence >= END_SILENCE_FRAMES;
    }

    boolean heard() { return voiced >= MIN_VOICED_FRAMES; }
    int voicedMs() { return heard() ? voiced * FRAME * 1000 / AudioFeatures.SAMPLE_RATE : 0; }

    // Start and end sample of the speech with a little room around it, or null without speech.
    int[] bounds(int samples) {
        if (!heard()) return null;
        int start = Math.max(0, (first - LEAD_FRAMES) * FRAME);
        int end = Math.min(samples, (last + 1 + TAIL_FRAMES) * FRAME);
        return end > start ? new int[]{start, end} : null;
    }

    // The speech of a finished clip, or null when there is none or detection failed.
    static short[] trim(short[] pcm, boolean[] speech) {
        if (pcm == null || speech == null) return null;
        SpeechTake take = new SpeechTake();
        for (boolean s : speech) take.accept(s);
        int[] b = take.bounds(pcm.length);
        return b == null ? null : Arrays.copyOfRange(pcm, b[0], b[1]);
    }
}
