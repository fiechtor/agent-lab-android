package nl.fiechtor.agent;

import java.util.*;

// Whether everything the recognizer could hear for one wake command was the enrolled voice.
// It fails closed: speech is cut into runs at every real pause, no run is ever joined to a
// neighbour, and a run too short to verify refuses the command. Inside a run every window must
// match, so another voice that follows without a pause is not averaged away by the owner's.
// Voices that overlap, sound alike or are much quieter than the owner cannot be told apart here.
final class SpeakerCheck {
    static final int FRAME = SpeechGate.FRAME;
    // Below the usual 0.5: noticing too much speech only refuses, missing some lets it through.
    static final float SPEECH_PROBABILITY = 0.3f;
    // Bridges the closures inside words (about 160 ms); a longer gap starts a new run.
    static final int BRIDGE_FRAMES = 5;
    static final int MIN_SPEECH_MS = SpeakerFacts.MIN_SPEECH_MS;
    static final int WINDOW = AudioFeatures.SAMPLE_RATE, HOP = AudioFeatures.SAMPLE_RATE / 4;

    // One speech decision per FRAME samples, the last frame zero-padded; null when it failed.
    interface Speech { boolean[] frames(short[] pcm); }
    interface Matcher { boolean matches(short[] pcm, int start, int end); }

    static final class Run {
        final int start, end, speechMs;
        Run(int start, int end, int speechMs) { this.start = start; this.end = end; this.speechMs = speechMs; }
    }

    static final class Verdict {
        final SpeakerFacts.Fact fact;
        final String reason;
        Verdict(SpeakerFacts.Fact fact, String reason) { this.fact = fact; this.reason = reason; }
    }

    private SpeakerCheck() {}

    private static int ms(int frames) { return (int) (frames * (long) FRAME * 1000L / AudioFeatures.SAMPLE_RATE); }

    static List<Run> runs(boolean[] speech, int samples) {
        ArrayList<Run> out = new ArrayList<>();
        int first = -1, last = -1, active = 0;
        for (int f = 0; speech != null && f < speech.length; f++) {
            if (!speech[f]) continue;
            if (first >= 0 && f - last - 1 > BRIDGE_FRAMES) {
                out.add(run(first, last, active, samples));
                first = -1; active = 0;
            }
            if (first < 0) first = f;
            last = f; active++;
        }
        if (first >= 0) out.add(run(first, last, active, samples));
        return out;
    }

    private static Run run(int first, int last, int active, int samples) {
        return new Run(Math.min(samples, first * FRAME), Math.min(samples, (last + 1) * FRAME), ms(active));
    }

    // Overlapping windows covering all of one run; the last one ends at the run's end.
    static List<int[]> windows(Run run) {
        ArrayList<int[]> out = new ArrayList<>();
        int start = run.start;
        for (; start + WINDOW < run.end; start += HOP) out.add(new int[]{start, start + WINDOW});
        out.add(new int[]{Math.max(run.start, run.end - WINDOW), run.end});
        return out;
    }

    // heard: the audio before detection plus everything fed to the recognizer, contiguous.
    // commandStart: where the wake phrase ends in it. boundaryAbs < 0: that is unknown.
    static Verdict check(boolean hasProfile, boolean usable, long boundaryAbs, short[] heard, int commandStart,
            Speech speech, Matcher matcher) {
        if (!hasProfile) return new Verdict(SpeakerFacts.Fact.NOT_TRAINED, "no voice training");
        if (!usable || speech == null || matcher == null) return refuse("voice profile or speaker model unavailable");
        if (SpeakerFacts.unknownBoundaryRejects(true, boundaryAbs)) return refuse("end of the wake phrase unknown");
        if (heard == null || heard.length == 0 || commandStart < 0 || commandStart >= heard.length)
            return refuse("no command audio");
        try {
            boolean[] frames = speech.frames(heard);
            if (frames == null || (long) frames.length * FRAME < heard.length) return refuse("speech detection failed");
            int command = 0;
            for (int f = (commandStart + FRAME - 1) / FRAME; f < frames.length; f++) if (frames[f]) command++;
            if (ms(command) < MIN_SPEECH_MS) return refuse("insufficient command speech (" + ms(command) + " ms)");
            List<Run> runs = runs(frames, heard.length);
            for (Run r : runs) if (r.speechMs < MIN_SPEECH_MS)
                return refuse("separate speech too short to verify (" + r.speechMs + " ms)");
            for (Run r : runs) for (int[] w : windows(r))
                if (!matcher.matches(heard, w[0], w[1])) return refuse("a part of the speech does not match");
            return new Verdict(SpeakerFacts.Fact.MATCH, "matched");
        } catch (Exception | LinkageError e) {
            return refuse("speaker check failed");
        }
    }

    private static Verdict refuse(String reason) { return new Verdict(SpeakerFacts.Fact.MISMATCH, reason); }
}
