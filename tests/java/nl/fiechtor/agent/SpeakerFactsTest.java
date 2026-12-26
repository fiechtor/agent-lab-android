package nl.fiechtor.agent;

import java.util.*;

public class SpeakerFactsTest {
    static int checks = 0;
    static void check(boolean ok, String message) {
        checks++;
        if (!ok) throw new AssertionError(message);
    }
    static void equal(Object expected, Object actual, String message) {
        check(expected == null ? actual == null : expected.equals(actual),
            message + " (expected " + expected + ", got " + actual + ")");
    }

    static SpeakerProfile profile(int samples) {
        ArrayList<float[]> list = new ArrayList<>();
        for (int i = 0; i < samples; i++) list.add(new float[]{1f, 0.1f * i});
        if (list.isEmpty()) return null;
        return new SpeakerProfile(2, 0.5f, list, 1);
    }

    public static void main(String[] args) {
        equal(SpeakerFacts.Fact.NOT_TRAINED, SpeakerFacts.classify(false, false, false, 0, false, false), "no profile at all");
        equal(SpeakerFacts.Fact.NOT_TRAINED, SpeakerFacts.classify((SpeakerProfile) null, false, 0, false, true), "null profile");
        equal(SpeakerFacts.Fact.MISMATCH, SpeakerFacts.classify(true, false, true, 1000, true, false), "incomplete profile");
        equal(SpeakerFacts.Fact.MISMATCH, SpeakerFacts.classify(true, true, false, 1000, true, false), "model unavailable");
        equal(SpeakerFacts.Fact.MISMATCH, SpeakerFacts.classify(true, true, true, SpeakerFacts.MIN_SPEECH_MS - 1, true, false), "too little speech");
        equal(SpeakerFacts.Fact.MISMATCH, SpeakerFacts.classify(true, true, true, 1000, true, true), "error while verifying");
        equal(SpeakerFacts.Fact.MISMATCH, SpeakerFacts.classify(true, true, true, 1000, false, false), "rejected similarity");
        equal(SpeakerFacts.Fact.MATCH, SpeakerFacts.classify(true, true, true, SpeakerFacts.MIN_SPEECH_MS, true, false), "verified command");
        equal(SpeakerFacts.Fact.MATCH, SpeakerFacts.classify(profile(3), true, 1200, true, false), "verified with ready profile");
        equal(SpeakerFacts.Fact.MISMATCH, SpeakerFacts.classify(profile(2), true, 1200, true, false), "profile with 2 samples is incomplete");
        equal(SpeakerFacts.Fact.NOT_TRAINED, SpeakerFacts.classify((SpeakerProfile) null, true, 1200, true, false), "null profile short");

        check(SpeakerFacts.ownerAllowed(true, true, true, true, false), "owner awake allowed when all pass");
        check(!SpeakerFacts.ownerAllowed(false, true, true, true, false), "owner awake fails without profile");
        check(!SpeakerFacts.ownerAllowed(true, false, true, true, false), "owner awake fails incomplete");
        check(!SpeakerFacts.ownerAllowed(true, true, false, true, false), "owner awake fails model");
        check(!SpeakerFacts.ownerAllowed(true, true, true, false, false), "owner awake fails similarity");
        check(!SpeakerFacts.ownerAllowed(true, true, true, true, true), "owner awake fails closed on error");
        check(!SpeakerFacts.unknownBoundaryRejectsLocked(false, true, -1), "no profile at unknown boundary is not a mismatch");
        check(!SpeakerFacts.unknownBoundaryRejectsLocked(true, false, -1), "unlocked unknown boundary keeps existing speaker behavior");
        check(!SpeakerFacts.unknownBoundaryRejectsLocked(true, true, 0), "locked known boundary is not rejected by boundary alone");
        check(SpeakerFacts.unknownBoundaryRejectsLocked(true, true, -1), "locked trained unknown boundary is a mismatch");
        long sr = AudioFeatures.SAMPLE_RATE;
        long knownBoundary = SpeakerSegments.keywordEndSample(8 * sr, 5 * sr, 0, 0.5f);
        check(knownBoundary > 0 && !SpeakerFacts.unknownBoundaryRejectsLocked(true, true, knownBoundary),
            "a normal sherpa timestamp maps to a known locked boundary");
        System.out.println("SpeakerFactsTest: " + checks + " checks passed.");
    }
}
