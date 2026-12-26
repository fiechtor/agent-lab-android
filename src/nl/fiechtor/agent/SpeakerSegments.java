package nl.fiechtor.agent;

import java.util.*;

// Energy-based speech segments for speaker verification. Every segment must verify; segments
// with under 600 ms of speech merge with the nearest neighbour first.
final class SpeakerSegments {
    static final int FRAME = AudioFeatures.SAMPLE_RATE / 50; // 20 ms
    static final int MIN_SPEECH_MS = SpeakerFacts.MIN_SPEECH_MS;
    static final int MIN_SPEECH_FRAMES = MIN_SPEECH_MS / 20;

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
        if (peak < 0.008f) return out;
        float threshold = Math.max(0.008f, peak * 0.08f);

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
