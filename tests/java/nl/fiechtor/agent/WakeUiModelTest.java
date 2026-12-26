package nl.fiechtor.agent;

import java.util.*;

public class WakeUiModelTest {
    static int checks = 0;
    static void check(boolean ok, String message) {
        checks++;
        if (!ok) throw new AssertionError(message);
    }
    static void equal(Object expected, Object actual, String message) {
        check(expected == null ? actual == null : expected.equals(actual),
            message + " (expected " + expected + ", got " + actual + ")");
    }

    static final class Bytes implements Store.Bytes {
        final LinkedHashMap<String,String> map = new LinkedHashMap<>();
        public String get(String key, String def) { return map.containsKey(key) ? map.get(key) : def; }
        public void commit(Map<String,String> puts, Set<String> removals) {
            for (String k : removals) map.remove(k);
            map.putAll(puts);
        }
    }

    static final class Secrets implements Store.Secrets {
        public String[] encrypt(String value) {
            return new String[]{"iv", Base64.getEncoder().encodeToString(value.getBytes(java.nio.charset.StandardCharsets.UTF_8))};
        }
        public String decrypt(String iv, String data) {
            return new String(Base64.getDecoder().decode(data), java.nio.charset.StandardCharsets.UTF_8);
        }
    }

    static WakeStore.WakeWord word() {
        WakeStore.WakeWord w = new WakeStore.WakeWord("w1");
        w.phrase = "hey computer";
        w.variants = true;
        w.aliases = "ok computer";
        w.profileId = "p1";
        w.mode = Voice.MODE_TEXT;
        w.prompt = "do it";
        w.personal = true;
        w.speaker = WakeStore.SPEAKER_OWNER;
        return w;
    }

    public static void main(String[] args) throws Exception {
        equal("Standard", WakeUiModel.sensitivityLabel(0), "sensitivity 0");
        equal("More sensitive", WakeUiModel.sensitivityLabel(1), "sensitivity 1");
        equal("Less sensitive", WakeUiModel.sensitivityLabel(2), "sensitivity 2");
        equal("Less sensitive", WakeUiModel.sensitivityLabel(9), "sensitivity clamped");
        equal("10 seconds", WakeUiModel.graceLabel(10), "grace label");
        equal("Text", WakeUiModel.modeLabel(Voice.MODE_TEXT), "text mode");
        equal("Voice", WakeUiModel.modeLabel(Voice.MODE_VOICE), "voice mode");
        equal("Anyone", WakeUiModel.speakerLabel(WakeStore.SPEAKER_ANYONE), "anyone speaker");
        equal("Enrolled owner only", WakeUiModel.speakerLabel(WakeStore.SPEAKER_OWNER), "owner speaker");
        check(WakeUiModel.speakerDescription(WakeStore.SPEAKER_OWNER).contains("refused while restricted"), "owner description explains restriction");
        check(!WakeUiModel.canEdit(true), "cannot edit while listening");
        check(WakeUiModel.canEdit(false), "can edit while stopped");

        Bytes bytes = new Bytes();
        Store store = Store.load(bytes, new Secrets(), null);
        Store.Provider provider = store.addProvider("OpenRouter", "https://openrouter.ai/api/v1", "sk");
        Store.Profile p = store.addProfile("Work", "", provider.id, "m1", "medium");
        WakeStore.WakeWord w = word();
        w.profileId = p.id;
        equal("Work", WakeUiModel.profileLabel(store, w), "profile label");
        check(WakeUiModel.wordSubtitle(store, w).contains("Work") && WakeUiModel.wordSubtitle(store, w).contains("Text") && WakeUiModel.wordSubtitle(store, w).contains("prompt"), "word subtitle");
        check(WakeUiModel.wordBadges(w).contains("Natural prefixes") && WakeUiModel.wordBadges(w).contains("Personalized") && WakeUiModel.wordBadges(w).contains("Owner only"), "word badges");
        w.profileId = "gone";
        equal(WakeStore.PROFILE_MISSING, WakeUiModel.profileLabel(store, w), "missing profile label");
        check(WakeUiModel.wordSubtitle(store, w).contains(WakeStore.PROFILE_MISSING), "missing profile subtitle");

        check(WakeUiModel.personalizationSummary(null).contains("no examples"), "empty personalization summary");
        check(WakeUiModel.averageLatencyNote(false, 0, 0).contains("not reported"), "missing latency explained");
        equal("Ready · 3 samples enrolled", WakeUiModel.voiceProfileLine(3, true), "voice ready line");
        equal("2 of 3 samples · continue below", WakeUiModel.voiceProfileLine(2, false), "voice partial line");
        equal("Not enrolled", WakeUiModel.voiceProfileLine(0, false), "voice empty line");
        equal(WakeUiModel.VOICE_PROMPTS[0], WakeUiModel.voicePrompt(0), "first voice prompt");
        equal(WakeUiModel.VOICE_PROMPTS[2], WakeUiModel.voicePrompt(7), "last voice prompt clamped");
        equal("Record sample 2 of 3", WakeUiModel.voiceSampleButton(1), "voice sample button");
        equal("Record sample 3 of 3", WakeUiModel.voiceSampleButton(3), "voice sample button capped");
        check(WakeUiModel.TRAINING_ADVICE.contains("advised") && WakeUiModel.TRAINING_ADVICE.contains("locked phone") && WakeUiModel.TRAINING_ADVICE.contains("must match"), "voice training advice explains locked phone risk");
        check(WakeUiModel.LOCKED_PHONE_NOTE.contains("Route simple commands") && WakeUiModel.LOCKED_PHONE_NOTE.contains("Ask tools are refused"), "locked phone note");
        check(WakeUiModel.MIGRATION_NOTE.contains("cannot be imported") && WakeUiModel.MIGRATION_NOTE.contains("Uninstall or stop"), "migration note");

        String[] perms = {"android.permission.RECORD_AUDIO", "android.permission.POST_NOTIFICATIONS",
            "android.permission.BLUETOOTH_CONNECT", "android.permission.ACCESS_FINE_LOCATION"};
        for (String perm : perms) check(!WakeUiModel.permissionExplanation(perm).isEmpty(), "permission explanation for " + perm);
        check(WakeUiModel.permissionExplanation("android.permission.POST_NOTIFICATIONS").contains("Notifications"), "notification explanation");
        check(WakeUiModel.OVERLAY_EXPLANATION.contains("Allow restricted settings"), "overlay restricted hint");
        equal("Missing: Microphone, Nearby devices", WakeUiModel.missingPermissionsSummary(
            new String[]{"android.permission.RECORD_AUDIO", "android.permission.BLUETOOTH_CONNECT"}), "missing summary");
        equal("All required permissions are granted.", WakeUiModel.missingPermissionsSummary(new String[0]), "no missing summary");

        equal("Inactive", WakeUiModel.armHeadline(false, false, ""), "stopped headline");
        equal("Armed · waiting to start", WakeUiModel.armHeadline(false, true, ""), "enabled not running");
        equal("Listening · test mode", WakeUiModel.armHeadline(true, true, "Listening · test mode"), "running headline");
        equal("Microphone is off", WakeUiModel.armDetail(false, false, "", 0), "stopped detail");
        equal("Test mode: detection only", WakeUiModel.armDetail(false, true, "", 0), "stopped test detail");
        equal("Paused · waiting for context", WakeUiModel.armDetail(true, false, "Paused · waiting for context", 2), "running context detail");
        equal("Armed · paused", WakeUiModel.armPill(true, "Paused · waiting for context"), "paused pill");
        equal("Start listening", WakeUiModel.armButton(false), "start button");
        equal("Stop listening", WakeUiModel.armButton(true), "stop button");
        check(WakeUiModel.startBlocker(false, null, null, false, true).contains("Add a wake word"), "empty words blocker");
        check(WakeUiModel.startBlocker(true, "Choose a paired Bluetooth device.", null, false, true).contains("paired Bluetooth"), "settings blocker");
        check(WakeUiModel.startBlocker(true, null, new String[]{"android.permission.RECORD_AUDIO"}, false, true).contains("Microphone"), "permission blocker");
        check(WakeUiModel.startBlocker(true, null, null, true, false).contains("location services"), "location services blocker");
        equal(null, WakeUiModel.startBlocker(true, null, new String[0], true, true), "no start blocker");

        String selfPositive = "TP · hit via keyword verifier · baseline matched · candidate triggered · verifier Accepted · distance 0.35 ≤ threshold 0.50 (lower distance is better) · template Rejected · distance 0.85 > threshold 0.50 (lower distance is better) · 1400 ms · self";
        WakeUiModel.EvalOutcome o1 = WakeUiModel.parseEval(selfPositive, true, "self");
        check(o1.correct() && o1.personalizedHit && o1.baselineHit && o1.candidateHit && o1.verifierRan
            && o1.verifierAccepted && !o1.templateOnlyHit && o1.speechMs == 1400, "parse positive hit");
        check(o1.verifierDetail.contains("distance 0.35") && o1.verifierDetail.contains("threshold 0.50"), "verifier detail keeps distances: " + o1.verifierDetail);
        check(o1.templateDetail.contains("distance 0.85") && o1.templateDetail.contains("threshold 0.50"), "template detail keeps distances: " + o1.templateDetail);
        equal(WakeUiModel.EvalStageState.MATCHED, o1.baselineState(), "baseline state");
        equal(WakeUiModel.EvalStageState.TRIGGERED, o1.candidateState(), "candidate state");
        equal(WakeUiModel.EvalStageState.ACCEPTED, o1.verifierState(), "verifier state");
        equal(WakeUiModel.EvalStageState.REJECTED, o1.templateState(), "template state");

        String otherNegative = "TN · correctly rejected · baseline missed · no candidate · verifier Not run — no keyword candidate · template Rejected · distance 0.9 > threshold 0.5 · 700 ms · other";
        WakeUiModel.EvalOutcome o2 = WakeUiModel.parseEval(otherNegative, false, "other");
        check(o2.correct() && !o2.personalizedHit && !o2.baselineHit && !o2.candidateHit && !o2.verifierRan
            && !o2.verifierAccepted && !o2.templateOnlyHit, "parse negative correct rejection");
        equal(WakeUiModel.EvalStageState.NOT_RUN, o2.verifierState(), "not run state");

        String fp = "FP · false accept via template fallback · baseline missed · no candidate · verifier Not run — no keyword candidate · template Accepted · distance 0.2 ≤ threshold 0.5 · 900 ms · self";
        WakeUiModel.EvalOutcome o3 = WakeUiModel.parseEval(fp, false, "self");
        check(!o3.correct() && o3.personalizedHit && o3.templateOnlyHit, "parse false positive");
        WakeUiModel.EvalOutcome o4 = WakeUiModel.parseEval("garbage", true, "self");
        check(!o4.correct() && !o4.personalizedHit && !o4.verifierRan, "malformed eval fails closed");
        check(WakeUiModel.evalStageLabel("Verifier", WakeUiModel.EvalStageState.ACCEPTED).equals("Verifier: Accepted"), "stage label");
        equal("Correct", WakeUiModel.observationAction("correct"), "correct action");
        equal("False trigger", WakeUiModel.observationAction("false_trigger"), "false action");
        equal("Marked: Correct", WakeUiModel.observationText("correct"), "observation text");
        equal("", WakeUiModel.observationText(""), "empty observation text");
        TestObservations.Summary summary = new TestObservations.Summary(2, 1, 3);
        equal("Correct 2 · False triggers 1 · Missed 3", WakeUiModel.diagnosticsSummary(summary), "diagnostics summary");

        WakeUiModel.EvalTotals totals = new WakeUiModel.EvalTotals();
        totals.add(o1); totals.add(o2); totals.add(o3);
        equal(2, totals.samplesSelf, "self sample count");
        equal(1, totals.samplesOther, "other sample count");
        equal("TP 1 · FP 1 · FN 0 · TN 0", totals.personalizedSelf.text(), "personalized self counts");
        equal("TP 0 · FP 0 · FN 0 · TN 1", totals.personalizedOther.text(), "personalized other counts");
        equal("TP 1 · FP 0 · FN 0 · TN 1", totals.baselineSelf.text(), "baseline self counts");
        equal("TP 0 · FP 1 · FN 1 · TN 0", totals.templateSelf.text(), "template self counts");
        equal("TP 0 · FP 0 · FN 0 · TN 1", totals.templateOther.text(), "template other counts");
        check(totals.tableText().contains("Different speaker (1 clips)") && totals.tableText().contains("Template-only"), "table text");
        totals.reset();
        equal(0, totals.samplesSelf + totals.samplesOther, "reset clears samples");
        check(totals.personalizedSelf.total() == 0, "reset clears counts");

        WakeStore.Event event = new WakeStore.Event();
        event.id = "e1"; event.kind = "match"; event.detail = "Test match"; event.route = "hey computer";
        event.alias = "hey uh computer"; event.inferenceMs = 12.34; event.testMatch = true; event.observation = "correct";
        check(WakeUiModel.showObservationActions(event), "test match shows observation actions");
        event.testMatch = false;
        check(!WakeUiModel.showObservationActions(event), "non-test match hides actions");
        String detail = WakeUiModel.diagnosticDetail(event);
        check(detail.contains("Route: hey computer") && detail.contains("Configured alias") && detail.contains("Decode: 12.3 ms"), "diagnostic detail");

        System.out.println("WakeUiModelTest: " + checks + " checks passed.");
    }
}
