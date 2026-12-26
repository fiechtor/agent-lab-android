package nl.fiechtor.agent;

import java.util.*;

public class WakeHardeningTest {
    static int checks = 0;
    static void check(boolean ok, String message) {
        checks++;
        if (!ok) throw new AssertionError(message);
    }
    static void equal(Object expected, Object actual, String message) {
        check(expected == null ? actual == null : expected.equals(actual),
            message + " (expected " + expected + ", got " + actual + ")");
    }

    static WakeStore.WakeWord word(String phrase) {
        WakeStore.WakeWord w = new WakeStore.WakeWord("w1");
        w.phrase = phrase;
        w.variants = false;
        w.aliases = "";
        w.profileId = "p1";
        return w;
    }

    static short[] pcm(int activeMs, int silenceMs, int activeMs2, int silenceMs2, int activeMs3) {
        int total = (activeMs + silenceMs + activeMs2 + silenceMs2 + activeMs3) * AudioFeatures.SAMPLE_RATE / 1000;
        short[] out = new short[total];
        int at = 0;
        at = fill(out, at, activeMs, (short) 4000);
        at = fill(out, at, silenceMs, (short) 0);
        at = fill(out, at, activeMs2, (short) 4000);
        at = fill(out, at, silenceMs2, (short) 0);
        fill(out, at, activeMs3, (short) 4000);
        return out;
    }

    static short[] tones(int[] freqs, int ms) {
        int rate = AudioFeatures.SAMPLE_RATE;
        short[] out = new short[rate * ms * freqs.length / 1000];
        int pos = 0;
        for (int freq : freqs) {
            int n = rate * ms / 1000;
            for (int i = 0; i < n; i++) {
                double env = Math.min(1.0, Math.min(i / (0.01 * rate), (n - 1 - i) / (0.01 * rate)));
                out[pos + i] = (short) Math.round(env * Math.sin(2 * Math.PI * freq * i / rate) * 18000);
            }
            pos += n;
        }
        return out;
    }

    static short[] concat(short[] a, short[] b) {
        short[] out = Arrays.copyOf(a, a.length + b.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        return out;
    }

    static int fill(short[] out, int at, int ms, short value) {
        int n = ms * AudioFeatures.SAMPLE_RATE / 1000;
        for (int i = 0; i < n && at < out.length; i++) out[at++] = value;
        return at;
    }

    public static void main(String[] args) {
        stripping();
        speakerSegments();
        personalizedOneBreath();
        historyRemainder();
        lifecycle();
        handoverFallback();
        deliveryDecisions();
        evalStats();
        restrictedEngineProfileAssets();
        System.out.println("WakeHardeningTest: " + checks + " checks passed.");
    }

    static void stripping() {
        WakeStore.WakeWord house = word("Hey House");
        equal("turn off the lights", WakeHandover.stripWakePhrase("please hey house turn off the lights", house),
            "leading words before exact wake phrase are dropped");
        equal(null, WakeHandover.stripWakePhrase("please hey house", house),
            "leading words plus phrase-only leaves no command");
        equal(null, WakeHandover.stripWakePhrase("hey house hey hows", house),
            "fuzzy repeat of a phrase-only transcript is stripped");
        equal("turn it off", WakeHandover.stripWakePhrase("hey hows hey house turn it off", house),
            "fuzzy leading phrase followed by exact phrase is stripped");
        equal("open the door", WakeHandover.stripWakePhrase("uh hey hows open the door", house),
            "leading words plus misheard phrase are dropped");
        equal(null, WakeHandover.stripWakePhrase("uh hey hows", house),
            "leading words plus misheard phrase-only is not delivered");
    }

    static void speakerSegments() {
        short[] one = new short[AudioFeatures.SAMPLE_RATE];
        for (int i = 0; i < one.length; i++) one[i] = 4000;
        List<SpeakerSegments.Segment> single = SpeakerSegments.segments(one);
        equal(1, single.size(), "one continuous speech segment");
        equal(1000, single.get(0).speechMs, "segment speech duration");
        check(SpeakerSegments.allMatch(one, (pcm, start, end) -> true), "single matching segment");
        check(!SpeakerSegments.allMatch(one, (pcm, start, end) -> false), "rejected segment fails");

        short[] two = pcm(1000, 300, 1000, 0, 0);
        List<SpeakerSegments.Segment> split = SpeakerSegments.segments(two);
        equal(2, split.size(), "two long segments stay separate");
        final int[] calls = {0};
        check(SpeakerSegments.allMatch(two, (pcm, start, end) -> { calls[0]++; return true; }),
            "both long segments match when each verifies");
        equal(2, calls[0], "verifies every segment, not just the live part");
        check(!SpeakerSegments.allMatch(two, (pcm, start, end) -> start == 0),
            "one mismatching segment makes the whole command mismatch");

        short[] shortFirst = pcm(400, 100, 800, 0, 0);
        List<SpeakerSegments.Segment> merged = SpeakerSegments.segments(shortFirst);
        equal(1, merged.size(), "short segment merges with its neighbour");
        equal(1200, merged.get(0).speechMs, "merged speech duration includes both runs");

        short[] shortMiddle = pcm(700, 300, 300, 300, 700);
        List<SpeakerSegments.Segment> middle = SpeakerSegments.segments(shortMiddle);
        equal(2, middle.size(), "short middle segment merges with nearest neighbour");
        check(SpeakerSegments.allMatch(shortMiddle, (pcm, start, end) -> true), "merged segments all match");

        short[] oneBreath = pcm(700, 80, 1000, 0, 0);
        List<SpeakerSegments.Segment> breath = SpeakerSegments.segments(oneBreath);
        equal(2, breath.size(), "short 80 ms gap still separates wake phrase and command segments");
        check(SpeakerSegments.allMatch(oneBreath, (pcm, start, end) -> start == 0 || start > 8000),
            "both one-breath segments are checked independently");

        short[] preRoll = pcm(700, 200, 700, 80, 1000);
        List<SpeakerSegments.Segment> preRollSegments = SpeakerSegments.segments(preRoll);
        equal(3, preRollSegments.size(), "pre-roll speaker plus wake phrase and command are separate segments");
        final int[] preRollCalls = {0};
        check(!SpeakerSegments.allMatch(preRoll, (pcm, start, end) -> {
            preRollCalls[0]++;
            return start > 8000;
        }), "a mismatching pre-roll segment rejects all fed audio");
        equal(1, preRollCalls[0], "pre-roll segment is verified first and fails closed");

        short[] silence = new short[AudioFeatures.SAMPLE_RATE];
        equal(0, SpeakerSegments.segments(silence).size(), "silence has no segments");
        check(!SpeakerSegments.allMatch(silence, (pcm, start, end) -> true), "silence never verifies");
        check(!SpeakerSegments.allMatch(two, null), "null matcher fails closed");

        short[] quiet = new short[AudioFeatures.SAMPLE_RATE];
        for (int i = 0; i < quiet.length; i++) quiet[i] = 100;
        List<SpeakerSegments.Segment> quietSegments = SpeakerSegments.segments(quiet);
        equal(1, quietSegments.size(), "quiet speech above the absolute floor is segmented");
        equal(1000, quietSegments.get(0).speechMs, "quiet segment speech duration");
        check(SpeakerSegments.enoughCommandSpeech(quiet), "1000 ms quiet command has enough speech");
        short[] tooShort = Arrays.copyOf(quiet, AudioFeatures.SAMPLE_RATE * 400 / 1000);
        check(!SpeakerSegments.enoughCommandSpeech(tooShort), "400 ms command is too little speech");

        short[] loudThenQuiet = new short[AudioFeatures.SAMPLE_RATE];
        for (int i = 0; i < 1600; i++) loudThenQuiet[i] = 16000;
        for (int i = 1600; i < loudThenQuiet.length; i++) loudThenQuiet[i] = 100;
        List<SpeakerSegments.Segment> both = SpeakerSegments.segments(loudThenQuiet);
        equal(1, both.size(), "the quiet run is still included after a loud peak");
        equal(1000, both.get(0).speechMs, "loud peak does not hide the quiet run");

        check(Float.isNaN(SpeakerSegments.lastTimestamp(null)), "missing timestamps are invalid");
        check(Float.isNaN(SpeakerSegments.lastTimestamp(new float[0])), "empty timestamps are invalid");
        equal(1.25f, SpeakerSegments.lastTimestamp(new float[]{0.5f, 1.25f}), "last token timestamp");
        long sr = AudioFeatures.SAMPLE_RATE;
        long fed = 5 * sr, historyEnd = 8 * sr;
        equal(3 * sr + Math.round((1.0f + SpeakerSegments.KEYWORD_FRAME_SECONDS) * sr),
            SpeakerSegments.keywordEndSample(historyEnd, fed, 0, 1.0f),
            "keyword end maps through the stream start offset");
        equal(3 * sr + Math.round((1.0f + SpeakerSegments.KEYWORD_FRAME_SECONDS) * sr),
            SpeakerSegments.keywordEndSample(fed, fed, 3 * sr, 1.0f),
            "keyword end maps after a decoder reset");
        check(SpeakerSegments.keywordEndSample(historyEnd, fed, 0, Float.NaN) < 0, "NaN timestamp fails closed");
        check(SpeakerSegments.keywordEndSample(historyEnd, fed, 0, 7.0f) < 0, "timestamp past fed audio fails closed");
        short[] buffered = new short[10];
        equal(5, SpeakerSegments.commandStart(buffered, 100L, 95L), "command starts at the computed boundary");
        equal(0, SpeakerSegments.commandStart(buffered, 100L, 90L), "boundary at buffer start");
        equal(10, SpeakerSegments.commandStart(buffered, 100L, 100L), "boundary at buffer end");
        equal(0, SpeakerSegments.commandStart(buffered, 100L, -1L),
            "unknown boundary starts the command span at 0 to verify everything");
        check(Float.isNaN(SpeakerSegments.firstTimestamp(null)), "missing first timestamp is invalid");
        check(Float.isNaN(SpeakerSegments.firstTimestamp(new float[0])), "empty first timestamp is invalid");
        check(Float.isNaN(SpeakerSegments.firstTimestamp(new float[]{Float.NaN, 1.0f})), "NaN first timestamp is invalid");
        equal(0.5f, SpeakerSegments.firstTimestamp(new float[]{0.5f, 1.25f}), "first token timestamp");
        long startMargin = sr * SpeakerSegments.WAKE_START_MARGIN_MS / 1000L;
        check(startMargin > 0 && startMargin <= sr / 10, "wake start trim keeps a small safety margin");
        equal(3 * sr + Math.round(0.5f * sr) - startMargin,
            SpeakerSegments.keywordStartSample(historyEnd, fed, 0, 0.5f),
            "keyword start maps through the stream start offset with safety margin");
        equal(3 * sr + Math.round(0.5f * sr) - startMargin,
            SpeakerSegments.keywordStartSample(fed, fed, 3 * sr, 0.5f),
            "keyword start maps after a decoder reset with safety margin");
        equal(3 * sr, SpeakerSegments.keywordStartSample(historyEnd, fed, 0, 0f),
            "keyword start at zero clamps the safety margin to the stream start");
        check(SpeakerSegments.keywordStartSample(historyEnd, fed, 0, Float.NaN) < 0,
            "NaN keyword start fails closed");
        check(SpeakerSegments.keywordStartSample(historyEnd, fed, 0, 7.0f) < 0,
            "keyword start past fed audio fails closed");
        equal(8, SpeakerSegments.captureFeed(10, 10, 2), "capture feed is capped to buffer room");
        equal(0, SpeakerSegments.captureFeed(10, 10, 10), "full capture buffer feeds nothing more");
        equal(10, SpeakerSegments.captureFeed(10, 10, 0), "empty capture buffer accepts the whole read");
        equal(0, SpeakerSegments.captureFeed(10, 0, 0), "invalid capture capacity feeds nothing");
    }

    static void personalizedOneBreath() {
        short[] wake = tones(new int[]{350, 900, 500, 1300}, 180);
        short[] command = tones(new int[]{1400, 700, 300, 1600}, 220);
        short[] gap = new short[AudioFeatures.SAMPLE_RATE * 120 / 1000];
        short[] oneBreath = concat(concat(wake, gap), command);
        WakeTemplate enrolled = WakeTemplate.fromPcm(wake);
        WakeTemplate whole = WakeTemplate.fromPcm(oneBreath);
        List<WakeTemplate> positives = Collections.singletonList(enrolled);
        check(!WakeVerifier.verify(whole, positives, null, 0.80f).accepted,
            "one-breath command makes the whole-snapshot template fail");
        long earlyBoundary = wake.length - AudioFeatures.SAMPLE_RATE * 80 / 1000;
        short[] wakeOnly = SpeakerSegments.wakeAudio(oneBreath, oneBreath.length, earlyBoundary);
        equal(wake.length, wakeOnly.length, "an early token timestamp snaps to the wake segment end");
        check(WakeVerifier.verify(WakeTemplate.fromPcm(wakeOnly), positives, null, 0.80f).accepted,
            "wake-phrase-only audio passes the personalized template verifier");
        equal((long) wake.length, SpeakerSegments.wakeEndSample(oneBreath, oneBreath.length, earlyBoundary),
            "snapped wake boundary excludes the same-breath command");
        equal(oneBreath.length, SpeakerSegments.wakeAudio(oneBreath, oneBreath.length, -1).length,
            "unknown boundary does not slice wake audio");

        short[] preRoll = pcm(700, 200, 700, 80, 1000);
        int wakeEnd = (700 + 200 + 700) * AudioFeatures.SAMPLE_RATE / 1000;
        short[] wakeSide = SpeakerSegments.wakeAudio(preRoll, preRoll.length, wakeEnd);
        equal(wakeEnd, wakeSide.length, "wake-side audio covers pre-roll plus wake phrase");
        equal(2, SpeakerSegments.segments(wakeSide).size(), "wake-side check includes pre-roll and wake phrase segments");
        equal(1, SpeakerSegments.segments(Arrays.copyOfRange(preRoll, wakeEnd, preRoll.length)).size(),
            "command-side check covers the command segment separately");
        check(!SpeakerSegments.allMatch(wakeSide, (pcm, start, end) -> start > 5000),
            "a mismatching pre-roll segment rejects the wake-side speaker fact");
    }

    static void historyRemainder() {
        AudioHistory h = new AudioHistory(4);
        h.append(new short[]{1, 2, 3, 4, 5}, 0, 5);
        short[] snap = h.snapshot();
        equal(4, snap.length, "bounded history size");
        equal((short) 2, snap[0], "oldest retained sample");
        equal((short) 5, snap[3], "newest retained sample");
        h.clear();
        equal(0, h.snapshot().length, "clear drops history");

        h.append(new short[]{10, 20, 30}, 0, 3);
        // Detection happened after sample 2; the rest of the same chunk must remain.
        h.append(new short[]{10, 20, 30}, 2, 1);
        equal(4, h.snapshot().length, "remainder appended after consumed samples");
        equal((short) 30, h.snapshot()[3], "post-detection sample is preserved");
    }

    static void lifecycle() {
        WakeLifecycle.Plan stop = WakeLifecycle.plan(true, false, true);
        check(stop.foregroundFirst && stop.action == WakeLifecycle.Action.STOP, "stop action still foreground first");
        WakeLifecycle.Plan running = WakeLifecycle.plan(false, true, true);
        check(running.foregroundFirst && running.action == WakeLifecycle.Action.ALREADY_RUNNING, "already running foreground first");
        WakeLifecycle.Plan disabled = WakeLifecycle.plan(false, false, false);
        check(disabled.foregroundFirst && disabled.action == WakeLifecycle.Action.DISABLED, "disabled foreground first");
        WakeLifecycle.Plan start = WakeLifecycle.plan(false, false, true);
        check(start.foregroundFirst && start.action == WakeLifecycle.Action.START, "normal start foreground first");
        check(WakeLifecycle.plan(true, true, false).action == WakeLifecycle.Action.STOP, "stop wins over running/disabled");
    }

    static void handoverFallback() {
        equal(WakeFallbackPolicy.HandoverFailure.FALLBACK,
            WakeFallbackPolicy.onHandoverReadError(true, false), "mic error after match falls back");
        check(WakeFallbackPolicy.deliversFallback(true, false), "matched handover failure still delivers");
        equal(WakeFallbackPolicy.HandoverFailure.ERROR,
            WakeFallbackPolicy.onHandoverReadError(false, false), "mic error before match is an error");
        equal(WakeFallbackPolicy.HandoverFailure.CANCELLED,
            WakeFallbackPolicy.onHandoverReadError(true, true), "cancelled handover failure is not delivered");
    }

    static void deliveryDecisions() {
        equal(WakeDeliveryPolicy.Action.LAUNCH,
            WakeDeliveryPolicy.action(false, false, "turn off the lights"), "unlocked launches");
        equal(WakeDeliveryPolicy.Action.LAUNCH,
            WakeDeliveryPolicy.action(false, false, null), "unlocked no-command still opens voice view");
        equal(WakeDeliveryPolicy.Action.LAUNCH,
            WakeDeliveryPolicy.action(false, false, ""), "settings test launch is unlocked even without a prompt");
        equal(WakeDeliveryPolicy.Action.WAKE_COMMAND,
            WakeDeliveryPolicy.action(true, false, "turn off the lights"), "locked-at-detection command goes to wakeCommand");
        equal(WakeDeliveryPolicy.Action.WAKE_COMMAND,
            WakeDeliveryPolicy.action(false, true, "turn off the lights"), "keyguard locked now command goes to wakeCommand");
        equal(WakeDeliveryPolicy.Action.CHIME,
            WakeDeliveryPolicy.action(true, false, null), "locked-at-detection no command chimes only");
        equal(WakeDeliveryPolicy.Action.CHIME,
            WakeDeliveryPolicy.action(false, true, "   "), "locked now blank command chimes only");
        check(WakeDeliveryPolicy.locked(false, true), "current keyguard lock restricts");
        check(WakeDeliveryPolicy.locked(true, false), "detection lock restricts");
        check(!WakeDeliveryPolicy.locked(false, false), "both unlocked is unrestricted");
        WakeGuard.Start unlockedMismatch = WakeGuard.begin(new WakeGuard.Facts(false, WakeGuard.Speaker.MISMATCH, () -> false));
        check(!unlockedMismatch.restricted() && WakeGuard.speakerPolicy(unlockedMismatch.session()) == WakeGuard.SpeakerPolicy.UNRESTRICTED,
            "unlocked wake words ignore a trained unknown-boundary speaker mismatch");

        equal(WakeGuard.Speaker.MATCH, WakeDeliveryPolicy.guardSpeaker(SpeakerFacts.Fact.MATCH), "match fact maps");
        equal(WakeGuard.Speaker.NOT_TRAINED, WakeDeliveryPolicy.guardSpeaker(SpeakerFacts.Fact.NOT_TRAINED), "not-trained fact maps");
        equal(WakeGuard.Speaker.MISMATCH, WakeDeliveryPolicy.guardSpeaker(SpeakerFacts.Fact.MISMATCH), "mismatch fact maps");
        equal(WakeGuard.Speaker.MISMATCH, WakeDeliveryPolicy.guardSpeaker(null), "missing speaker fact fails closed");
        equal(SpeakerFacts.Fact.MISMATCH, WakeDeliveryPolicy.headlessFallbackSpeaker(true), "headless fallback mismatch with profile");
        equal(SpeakerFacts.Fact.NOT_TRAINED, WakeDeliveryPolicy.headlessFallbackSpeaker(false), "headless fallback not trained without profile");
        equal(Launch.WAKE_SPEAKER_MATCH, WakeDeliveryPolicy.speakerExtra(SpeakerFacts.Fact.MATCH), "match extra value");
        equal(Launch.WAKE_SPEAKER_NOT_TRAINED, WakeDeliveryPolicy.speakerExtra(SpeakerFacts.Fact.NOT_TRAINED), "not-trained extra value");
        equal(Launch.WAKE_SPEAKER_MISMATCH, WakeDeliveryPolicy.speakerExtra(SpeakerFacts.Fact.MISMATCH), "mismatch extra value");
    }

    static void restrictedEngineProfileAssets() {
        check(!EngineFiles.profileAssetsAllowed(true), "noSession engine skips profile extensions and skills");
        check(EngineFiles.profileAssetsAllowed(false), "normal engine loads profile extensions and skills");
        check(!EngineFiles.todoAllowed(Arrays.asList("todo", "read"), true), "noSession engine skips the todo extension");
        check(EngineFiles.todoAllowed(Arrays.asList("todo", "read"), false), "normal engine loads granted todo");
        equal(Collections.emptyList(), EngineFiles.skillArgs(true, Arrays.asList("/a", "/b")),
            "noSession engine passes no profile --skill arguments");
        equal(Arrays.asList("--skill", "/a", "--skill", "/b"), EngineFiles.skillArgs(false, Arrays.asList("/a", "/b")),
            "normal engine passes picked profile skills");
    }

    static void evalStats() {
        WakeEvalStats stats = new WakeEvalStats();
        stats.record(true, true, true, true, "self", 4.0, 6.0);
        stats.record(true, false, true, false, "self", 2.0, 4.0);
        stats.record(false, false, true, false, "other", 6.0, 8.0);
        stats.record(false, false, false, false, "other", -1, -1);
        equal(2, stats.samplesSelf, "self samples");
        equal(2, stats.samplesOther, "other samples");
        equal(1, stats.baseSelf.tp, "baseline self TP");
        equal(2, stats.persSelf.tp, "personalized self TP");
        equal(1, stats.baseSelf.fn, "baseline self FN");
        equal(1, stats.tplSelf.tp, "template self TP");
        equal(1, stats.tplSelf.fn, "template self FN");
        equal(1, stats.persOther.fp, "personalized other FP");
        equal(1, stats.persOther.tn, "personalized other TN");
        equal(2, stats.baseOther.tn, "baseline other TN");
        check(Math.abs(stats.avgVerifyMs() - 4.0) < 0.001, "average verify latency ignores missing values");
        check(Math.abs(stats.avgTemplateMs() - 6.0) < 0.001, "average template latency");
        String json = stats.json();
        check(json.contains("\"avgVerifyMs\":4"), "eval JSON has average verify latency");
        check(json.contains("\"samplesSelf\":2"), "eval JSON has self sample count");
        check(json.contains("\"templateOnly\""), "eval JSON has template-only path");
        WakeEvalStats copy = stats.copy();
        stats.reset();
        equal(0, stats.samplesSelf + stats.samplesOther, "reset clears sample counts");
        equal(1, copy.baseSelf.tp, "copy is independent");
    }
}
