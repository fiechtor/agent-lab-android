package nl.fiechtor.agent;

import java.util.*;

public class SpeakerProfileTest {
    static int checks = 0;
    static void check(boolean ok, String message) {
        checks++;
        if (!ok) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        float[] a = SpeakerProfile.normalize(new float[]{3f, 4f});
        check(Math.abs(a[0] - 0.6f) <= 1e-5f && Math.abs(a[1] - 0.8f) <= 1e-5f, "normalize");
        check(Math.abs(SpeakerProfile.similarity(new float[]{1, 0}, new float[]{1, 0}) - 1f) <= 1e-5f, "same");
        check(Math.abs(SpeakerProfile.similarity(new float[]{1, 0}, new float[]{0, 1})) <= 1e-5f, "orthogonal");
        check(Math.abs(SpeakerProfile.similarity(new float[]{1, 0}, new float[]{-1, 0}) + 1f) <= 1e-5f, "opposite");
        check(Float.isNaN(SpeakerProfile.similarity(new float[]{0, 0}, new float[]{1, 0})), "zero should be NaN");
        List<float[]> samples = new ArrayList<>();
        samples.add(new float[]{1, 0.1f});
        samples.add(new float[]{0.9f, 0.2f});
        samples.add(new float[]{1.1f, 0.05f});
        SpeakerProfile profile = new SpeakerProfile(2, 0.5f, samples, 1234);
        check(profile.ready() && profile.count() == 3, "ready/count");
        check(profile.similarityTo(new float[]{1, 0.1f}) >= 0.99f, "centroid similarity");
        check(profile.verify(new float[]{1, 0.15f}), "owner accepted");
        check(!profile.verify(new float[]{-1, -0.1f}), "other accepted");
        check(!profile.verify(new float[]{0, 1}), "orthogonal accepted");
        float[] decoded = SpeakerProfile.decode(SpeakerProfile.encode(new float[]{0.25f, -0.5f, 1.5f}));
        check(decoded.length == 3 && decoded[1] == -0.5f, "encode/decode");
        boolean badDecode = false;
        try {
            SpeakerProfile.decode("not-base64");
        } catch (IllegalArgumentException expected) {
            badDecode = true;
        }
        check(badDecode, "bad decode accepted");
        SpeakerProfile partial = new SpeakerProfile(2, 0.5f, samples.subList(0, 2), 1);
        check(!partial.ready(), "2 samples should not be ready");
        boolean mismatch = false;
        try {
            new SpeakerProfile(2, 0.5f, Collections.singletonList(new float[]{1}), 1);
        } catch (IllegalArgumentException expected) {
            mismatch = true;
        }
        check(mismatch, "dimension mismatch accepted");
        List<float[]> two = samples.subList(0, 2);
        check(SpeakerProfile.same(null, null), "no training is unchanged");
        check(!SpeakerProfile.same(null, profile) && !SpeakerProfile.same(profile, null), "training added or reset is a change");
        check(SpeakerProfile.same(profile, new SpeakerProfile(2, profile.threshold, samples, 99)), "the same samples read twice are unchanged");
        check(!SpeakerProfile.same(new SpeakerProfile(2, profile.threshold, two, 1), profile), "one more sample is a change");
        List<float[]> retrained = new ArrayList<>(two); retrained.add(new float[]{0.1f, 1f});
        check(!SpeakerProfile.same(new SpeakerProfile(2, profile.threshold, retrained, 1), profile), "retraining with as many samples is a change");
        System.out.println("SpeakerProfileTest: " + checks + " checks passed.");
    }
}
