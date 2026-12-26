package nl.fiechtor.agent;

import java.util.*;

public class PersonalizationTest {
    static int checks = 0;
    static void check(boolean ok, String message) {
        checks++;
        if (!ok) throw new AssertionError(message);
    }

    static short[] phrase(int[] freqs, int ms, int silenceMs, double amp) {
        int rate = 16000, total = (silenceMs * 2 + ms * freqs.length) * rate / 1000;
        short[] pcm = new short[total];
        int pos = silenceMs * rate / 1000;
        for (int freq : freqs) {
            int n = ms * rate / 1000;
            for (int i = 0; i < n; i++) {
                double env = Math.min(1.0, Math.min(i / (0.01 * rate), (n - 1 - i) / (0.01 * rate)));
                pcm[pos + i] = (short) Math.round(amp * env * Math.sin(2 * Math.PI * freq * i / rate) * 22000);
            }
            pos += n;
        }
        return pcm;
    }

    public static void main(String[] args) {
        check(AudioFeatures.activeBounds(phrase(new int[]{0}, 10, 400, 0.0)) == null, "silence trimmed");
        short[] a = phrase(new int[]{350, 900, 500, 1300}, 120, 500, 1.0);
        short[] b = phrase(new int[]{350, 900, 500, 1300}, 130, 450, 0.75);
        short[] c = phrase(new int[]{1400, 700, 300, 1600}, 120, 500, 1.0);
        int[] bounds = AudioFeatures.activeBounds(a);
        check(bounds != null && bounds[0] >= 6000 && bounds[0] <= 8000 && bounds[1] >= 15500 && bounds[1] <= 18000, Arrays.toString(bounds == null ? new int[0] : bounds));
        float[][] fa = AudioFeatures.mfcc(a);
        check(fa.length >= 30 && fa.length <= 110, "frames=" + fa.length);
        boolean finite = true;
        for (float[] frame : fa) for (float v : frame) if (!Float.isFinite(v)) finite = false;
        check(finite, "non-finite feature");
        WakeTemplate ta = WakeTemplate.fromPcm(a), tb = WakeTemplate.fromPcm(b), tc = WakeTemplate.fromPcm(c);
        WakeTemplate decoded = WakeTemplate.decode(ta.encode());
        check(WakeVerifier.distance(ta, decoded) <= 0.1f, "roundtrip distance=" + WakeVerifier.distance(ta, decoded));
        float same = WakeVerifier.distance(ta, tb), different = WakeVerifier.distance(ta, tc);
        check(same < different, "same=" + same + " different=" + different);
        float threshold = WakeVerifier.calibrateThreshold(Arrays.asList(ta, tb));
        check(threshold >= 0.8f && threshold <= 4f, "threshold=" + threshold);
        check(WakeVerifier.verify(tb, Arrays.asList(ta, ta), null, threshold).accepted, "positive rejected");
        check(!WakeVerifier.verify(tc, Arrays.asList(ta, ta), null, 0.8f).accepted, "far template accepted");
        check(!WakeVerifier.verify(tb, Arrays.asList(ta), Arrays.asList(tb), threshold).accepted, "negative closer than positive should reject");
        Map<String, String> dict = new HashMap<>();
        dict.put("HEY", "HH EY1");
        dict.put("COMPUTER", "K AH0 M P Y UW1 T ER0");
        String encoded = KeywordPhrases.encode(Arrays.asList(Arrays.asList("hey computer"), Arrays.asList("computer")), dict, new float[]{0.12f, 0f});
        check(encoded.contains("HH EY1 K AH0 M P Y UW1 T ER0 #0.12 @ROUTE_0_A0") && !encoded.contains("K AH0 M P Y UW1 T ER0 #0.00 @ROUTE_1_A0"), encoded);
        boolean duplicate = false;
        try {
            KeywordPhrases.encode(Arrays.asList(Arrays.asList("hey computer"), Arrays.asList("hey computer")), dict, new float[]{0.12f, 0f});
        } catch (IllegalArgumentException expected) {
            duplicate = true;
        }
        check(duplicate, "duplicate should fail");
        System.out.println("PersonalizationTest: " + checks + " checks passed.");
    }
}
