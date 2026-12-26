package nl.fiechtor.agent;

import java.util.*;

// Energy-based speech segments for speaker verification. Every segment must verify; segments
// with under 600 ms of speech merge with the nearest neighbour inside one command span.
// Only a low absolute floor is used so quiet speech is not skipped after a louder phrase.
final class SpeakerSegments {
    static final int FRAME = AudioFeatures.SAMPLE_RATE / 50; // 20 ms
    static final int MIN_SPEECH_MS = SpeakerFacts.MIN_SPEECH_MS;
    static final int MIN_SPEECH_FRAMES = MIN_SPEECH_MS / 20;
    // Sherpa transducer keyword timestamps are 40 ms frames (10 ms feature shift * 4x subsampling).
    static final float KEYWORD_FRAME_SECONDS = 0.04f;
    // Feed a little before the first token frame so a clipped onset cannot lose the wake phrase.
    static final int WAKE_START_MARGIN_MS = 80;

    static final class Segment {
        final int start, end, speechMs;
        Segment(int start, int end, int speechFrames) {
            this.start = start; this.end = end;
            this.speechMs = speechFrames * 20;
        }
    }

    interface Matcher { boolean matches(short[] pcm, int start, int end); }

    private static final class Part {
        int start, end, frames;
        Part(int start, int end, int frames) { this.start = start; this.end = end; this.frames = frames; }
    }

    private SpeakerSegments() {}

    static List<Segment> segments(short[] pcm) {
        ArrayList<Segment> out = new ArrayList<>();
        if (pcm == null || pcm.length < FRAME) return out;
        int frameCount = (pcm.length + FRAME - 1) / FRAME;
        float[] rms = new float[frameCount];
        float peak = 0f;
        for (int f = 0; f < frameCount; f++) {
            int off = f * FRAME, n = Math.min(FRAME, pcm.length - off);
            double sum = 0;
            for (int i = 0; i < n; i++) {
                double x = pcm[off + i] / 32768.0;
                sum += x * x;
            }
            rms[f] = (float) Math.sqrt(sum / Math.max(1, n));
            if (rms[f] > peak) peak = rms[f];
        }
        if (peak < AudioFeatures.SPEECH_FLOOR) return out;
        float threshold = AudioFeatures.SPEECH_FLOOR;

        ArrayList<Part> parts = new ArrayList<>();
        int runStart = -1, runFrames = 0;
        for (int f = 0; f < frameCount; f++) {
            boolean active = rms[f] >= threshold;
            if (active) {
                if (runStart < 0) runStart = f;
                runFrames++;
            } else if (runStart >= 0) {
                parts.add(new Part(runStart * FRAME, Math.min(pcm.length, f * FRAME), runFrames));
                runStart = -1; runFrames = 0;
            }
        }
        if (runStart >= 0)
            parts.add(new Part(runStart * FRAME, Math.min(pcm.length, frameCount * FRAME), runFrames));
        if (parts.isEmpty()) return out;

        while (parts.size() > 1) {
            int shortIndex = -1;
            for (int i = 0; i < parts.size(); i++) {
                if (parts.get(i).frames < MIN_SPEECH_FRAMES) {
                    if (shortIndex < 0 || parts.get(i).frames < parts.get(shortIndex).frames) shortIndex = i;
                }
            }
            if (shortIndex < 0) break;
            int left = shortIndex - 1, right = shortIndex + 1;
            int neighbour;
            if (left < 0) neighbour = right;
            else if (right >= parts.size()) neighbour = left;
            else {
                int leftGap = parts.get(shortIndex).start - parts.get(left).end;
                int rightGap = parts.get(right).start - parts.get(shortIndex).end;
                neighbour = leftGap <= rightGap ? left : right;
            }
            Part a = parts.get(shortIndex), b = parts.get(neighbour);
            int start = Math.min(a.start, b.start), end = Math.max(a.end, b.end);
            int frames = a.frames + b.frames;
            int lo = Math.min(shortIndex, neighbour), hi = Math.max(shortIndex, neighbour);
            parts.remove(hi);
            parts.set(lo, new Part(start, end, frames));
        }
        for (Part p : parts) out.add(new Segment(p.start, p.end, p.frames));
        return out;
    }


    static float firstTimestamp(float[] timestamps) {
        if (timestamps == null || timestamps.length == 0) return Float.NaN;
        float first = timestamps[0];
        return Float.isFinite(first) && first >= 0 ? first : Float.NaN;
    }

    static long keywordStartSample(long historyEndSample, long streamFedSamples, long resetFedSamples,
            float firstTimestampSeconds) {
        if (streamFedSamples <= 0 || resetFedSamples < 0 || resetFedSamples > streamFedSamples) return -1;
        if (!Float.isFinite(firstTimestampSeconds) || firstTimestampSeconds < 0) return -1;
        long sinceReset = streamFedSamples - resetFedSamples;
        long tokenSamples = Math.round(firstTimestampSeconds * AudioFeatures.SAMPLE_RATE);
        if (tokenSamples < 0 || tokenSamples > sinceReset) return -1;
        long margin = AudioFeatures.SAMPLE_RATE * (long) WAKE_START_MARGIN_MS / 1000L;
        long startSamples = Math.max(0L, tokenSamples - margin);
        long streamStart = historyEndSample - streamFedSamples;
        return streamStart + resetFedSamples + startSamples;
    }

    static int captureFeed(int requested, int capacity, int used) {
        if (requested <= 0 || capacity <= 0 || used >= capacity) return 0;
        int room = capacity - Math.max(0, used);
        return Math.min(requested, room);
    }

    static float lastTimestamp(float[] timestamps) {
        if (timestamps == null || timestamps.length == 0) return Float.NaN;
        float last = timestamps[timestamps.length - 1];
        return Float.isFinite(last) && last >= 0 ? last : Float.NaN;
    }

    // Maps the last keyword-token timestamp (seconds since the KWS decoder reset) to a raw
    // sample position after the wake phrase. Stream audio is the contiguous suffix of the raw
    // history that was fed to the spotter. Returns -1 when the timestamp cannot be trusted;
    // callers treat the boundary as unknown and verify the whole buffer from 0.
    static long keywordEndSample(long historyEndSample, long streamFedSamples, long resetFedSamples,
            float lastTimestampSeconds) {
        if (streamFedSamples <= 0 || resetFedSamples < 0 || resetFedSamples > streamFedSamples) return -1;
        if (!Float.isFinite(lastTimestampSeconds) || lastTimestampSeconds < 0) return -1;
        long sinceReset = streamFedSamples - resetFedSamples;
        long tokenSamples = Math.round((lastTimestampSeconds + KEYWORD_FRAME_SECONDS) * AudioFeatures.SAMPLE_RATE);
        if (tokenSamples < 0 || tokenSamples > sinceReset) return -1;
        long streamStart = historyEndSample - streamFedSamples;
        return streamStart + resetFedSamples + tokenSamples;
    }

    static int commandStart(short[] buffered, long historyEndSample, long boundaryAbs) {
        if (buffered == null || buffered.length == 0) return 0;
        if (boundaryAbs < 0) return 0;
        long start = historyEndSample - buffered.length;
        long offset = boundaryAbs - start;
        if (offset <= 0) return 0;
        if (offset >= buffered.length) return buffered.length;
        return (int) offset;
    }

    // Wake-phrase audio is only the prefix before the KWS keyword end boundary, so a
    // command spoken in the same breath cannot enter personalization templates. An unknown
    // boundary leaves the snapshot intact; the command side then verifies everything from 0.
    static short[] wakeAudio(short[] recent, long historyEndSample, long boundaryAbs) {
        if (recent == null) return null;
        if (boundaryAbs < 0) return Arrays.copyOf(recent, recent.length);
        return Arrays.copyOf(recent, commandStart(recent, historyEndSample, boundaryAbs));
    }

    static boolean enoughCommandSpeech(short[] pcm) {
        return pcm != null && pcm.length > 0
            && AudioFeatures.activeDurationMs(pcm) >= SpeakerFacts.MIN_SPEECH_MS;
    }

    static boolean allMatch(short[] pcm, Matcher matcher) {
        if (matcher == null) return false;
        List<Segment> segments = segments(pcm);
        if (segments.isEmpty()) return false;
        for (Segment s : segments) {
            if (!matcher.matches(pcm, s.start, s.end)) return false;
        }
        return true;
    }
}
