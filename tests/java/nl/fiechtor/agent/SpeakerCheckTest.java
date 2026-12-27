package nl.fiechtor.agent;

import java.util.*;

public class SpeakerCheckTest {
    static int checks = 0;
    static void check(boolean ok, String message) { checks++; if (!ok) throw new AssertionError(message); }
    static void equal(Object expected, Object actual, String message) {
        check(Objects.equals(expected, actual), message + " (expected " + expected + ", got " + actual + ")");
    }

    // Speaker 1 is the owner, 2 a stranger, 0 silence. Pairs of {speaker, frames}.
    static final int F = SpeakerCheck.FRAME;
    static short[] audio(int... parts) {
        int n = 0;
        for (int i = 1; i < parts.length; i += 2) n += parts[i];
        short[] out = new short[n * F];
        int at = 0;
        for (int i = 0; i < parts.length; i += 2) {
            Arrays.fill(out, at, at + parts[i + 1] * F, (short) parts[i]);
            at += parts[i + 1] * F;
        }
        return out;
    }
    static final SpeakerCheck.Speech VAD = pcm -> {
        boolean[] out = new boolean[(pcm.length + F - 1) / F];
        for (int f = 0; f < out.length; f++) out[f] = pcm[f * F] != 0;
        return out;
    };
    // Like the real model: a clip passes when most of its speech is the owner's.
    static final SpeakerCheck.Matcher OWNER = (pcm, start, end) -> {
        int owner = 0, other = 0;
        for (int i = start; i < end; i++) { if (pcm[i] == 1) owner++; else if (pcm[i] == 2) other++; }
        return owner > other * 2;
    };
    static SpeakerFacts.Fact fact(short[] heard, int commandFrame) {
        return SpeakerCheck.check(true, true, 1000, heard, commandFrame * F, VAD, OWNER).fact;
    }

    public static void main(String[] args) {
        boolean[] sparse = new boolean[60];
        for (int f = 0; f < 60; f += 3) sparse[f] = true;
        java.util.List<SpeakerCheck.Run> sparseRuns = SpeakerCheck.runs(sparse, 60 * SpeakerCheck.FRAME);
        check(sparseRuns.size() == 1 && sparseRuns.get(0).speechMs == 640, "a run counts its active speech, not its span");
        equal(SpeakerFacts.Fact.MATCH, fact(audio(0, 10, 1, 60, 0, 30), 30), "one breath from the owner matches");
        equal(SpeakerFacts.Fact.MATCH, fact(audio(0, 10, 1, 25, 0, 20, 1, 40, 0, 30), 36), "two long owner runs match");
        equal(SpeakerFacts.Fact.MATCH, fact(audio(1, 40, 0, 5, 1, 40), 25), "a closure inside a word does not split a run");

        // Never merged: a short run refuses whoever spoke it, and wherever it is.
        equal(SpeakerFacts.Fact.MISMATCH, fact(audio(0, 10, 1, 60, 0, 10, 2, 8, 0, 30), 30), "short stranger words after a pause refuse");
        equal(SpeakerFacts.Fact.MISMATCH, fact(audio(0, 10, 1, 60, 0, 10, 1, 8, 0, 30), 30), "a short owner word after a pause refuses too");
        equal(SpeakerFacts.Fact.MISMATCH, fact(audio(2, 8, 0, 10, 1, 60, 0, 30), 40), "short speech before the wake phrase refuses");
        equal(SpeakerFacts.Fact.MISMATCH, fact(audio(1, 30, 0, 10, 2, 8, 0, 10, 1, 30), 15), "short speech between long runs refuses");
        equal(SpeakerFacts.Fact.MISMATCH, fact(audio(1, 60, 0, 10, 2, 30), 25), "a long stranger run refuses");
        // Without a pause the run is long and mostly the owner's; only the windows show it.
        short[] joined = audio(0, 10, 1, 90, 2, 22, 0, 30);
        check(OWNER.matches(joined, 0, joined.length), "the whole joined run passes as the owner");
        equal(SpeakerFacts.Fact.MISMATCH, fact(joined, 30), "a stranger joined on without a pause refuses");

        // Active speech counts, not the span from first to last sound.
        equal(SpeakerFacts.Fact.MISMATCH, fact(audio(1, 6, 0, 5, 1, 6, 0, 5, 1, 6), 0), "576 ms of speech in a 896 ms span is too short");
        equal(SpeakerFacts.Fact.MISMATCH, fact(audio(1, 60, 0, 30), 55), "too little speech after the wake phrase refuses");
        List<SpeakerCheck.Run> runs = SpeakerCheck.runs(VAD.frames(audio(0, 3, 1, 20, 0, 6, 1, 25, 0, 2)), 56 * F);
        equal(2, runs.size(), "a pause splits");
        equal(3 * F, runs.get(0).start, "first run start");
        equal(23 * F, runs.get(0).end, "first run end");
        equal(640, runs.get(0).speechMs, "first run speech");
        equal(54 * F, runs.get(1).end, "second run end");
        equal(1, SpeakerCheck.runs(VAD.frames(audio(1, 20, 0, 5, 1, 25)), 50 * F).size(), "a bridged gap does not split");

        SpeakerCheck.Run longRun = new SpeakerCheck.Run(1000, 1000 + 16000 * 5 / 2, 2500);
        List<int[]> windows = SpeakerCheck.windows(longRun);
        equal(longRun.start, windows.get(0)[0], "windows start at the run");
        equal(longRun.end, windows.get(windows.size() - 1)[1], "windows end at the run");
        for (int i = 1; i < windows.size(); i++)
            check(windows.get(i)[0] <= windows.get(i - 1)[0] + SpeakerCheck.HOP, "windows leave no gap");
        equal(1, SpeakerCheck.windows(new SpeakerCheck.Run(0, 12000, 750)).size(), "a short run is one window");

        // Everything uncertain refuses once a profile exists.
        short[] good = audio(0, 10, 1, 60, 0, 30);
        SpeakerCheck.Matcher yes = (pcm, start, end) -> true;
        equal(SpeakerFacts.Fact.MATCH, SpeakerCheck.check(true, true, 0, good, 30 * F, VAD, yes).fact, "known boundary matches");
        equal(SpeakerFacts.Fact.MISMATCH, SpeakerCheck.check(true, true, -1, good, 0, VAD, yes).fact, "an unknown wake boundary refuses even matching speech");
        equal(SpeakerFacts.Fact.NOT_TRAINED, SpeakerCheck.check(false, false, -1, null, 0, null, null).fact, "without voice training there is nothing to match");
        equal(SpeakerFacts.Fact.MISMATCH, SpeakerCheck.check(true, false, 0, good, 30 * F, VAD, yes).fact, "unusable profile or model refuses");
        equal(SpeakerFacts.Fact.MISMATCH, SpeakerCheck.check(true, true, 0, good, 30 * F, null, yes).fact, "missing speech detector refuses");
        equal(SpeakerFacts.Fact.MISMATCH, SpeakerCheck.check(true, true, 0, good, 30 * F, p -> null, yes).fact, "failed speech detector refuses");
        equal(SpeakerFacts.Fact.MISMATCH, SpeakerCheck.check(true, true, 0, good, 30 * F, p -> new boolean[5], yes).fact, "partial speech detection refuses");
        equal(SpeakerFacts.Fact.MISMATCH, SpeakerCheck.check(true, true, 0, good, 30 * F, p -> { throw new IllegalStateException(); }, yes).fact, "speech detector error refuses");
        equal(SpeakerFacts.Fact.MISMATCH, SpeakerCheck.check(true, true, 0, good, 30 * F, VAD, null).fact, "missing matcher refuses");
        equal(SpeakerFacts.Fact.MISMATCH, SpeakerCheck.check(true, true, 0, new short[0], 0, VAD, yes).fact, "no audio refuses");
        equal(SpeakerFacts.Fact.MISMATCH, SpeakerCheck.check(true, true, 0, good, good.length, VAD, yes).fact, "nothing after the wake phrase refuses");
        System.out.println("SpeakerCheckTest: " + checks + " checks passed.");
    }
}
