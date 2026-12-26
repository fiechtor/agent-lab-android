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
        WakeStore.WakeWord blank = new WakeStore.WakeWord("blank");
        blank.phrase = null;
        equal("Unnamed wake word", WakeUiModel.wakePhraseLabel(blank), "null phrase label");
        blank.phrase = "   ";
        equal("Unnamed wake word", WakeUiModel.wakePhraseLabel(blank), "blank phrase label");
        equal("hey computer", WakeUiModel.wakePhraseLabel(word()), "normal phrase label");
        equal("Unnamed wake word", WakeUiModel.wakePhraseLabel(null), "null word label");
        check(WakeUiModel.speakerDescription(WakeStore.SPEAKER_OWNER).contains("finished voice profile"), "owner description needs voice profile");

        check(WakeUiModel.personalizationSummary(null).contains("no examples"), "empty personalization summary");
        check(WakeUiModel.averageLatencyNote(null).contains("not measured yet"), "missing latency explained");
        equal("Ready · 3 samples enrolled", WakeUiModel.voiceProfileLine(3, true), "voice ready line");
        equal("2 of 3 samples · continue below", WakeUiModel.voiceProfileLine(2, false), "voice partial line");
        equal("Not enrolled", WakeUiModel.voiceProfileLine(0, false), "voice empty line");
        equal(WakeUiModel.VOICE_PROMPTS[0], WakeUiModel.voicePrompt(0), "first voice prompt");
        equal(WakeUiModel.VOICE_PROMPTS[2], WakeUiModel.voicePrompt(7), "last voice prompt clamped");
        equal("Record sample 2 of 3", WakeUiModel.voiceSampleButton(1), "voice sample button");
        equal("Record sample 3 of 3", WakeUiModel.voiceSampleButton(3), "voice sample button capped");
        check(WakeUiModel.TRAINING_ADVICE.contains("advised") && WakeUiModel.TRAINING_ADVICE.contains("locked phone")
            && WakeUiModel.TRAINING_ADVICE.contains("Enrolled owner wake words are refused without a finished voice profile")
            && WakeUiModel.TRAINING_ADVICE.contains("Anyone wake words") && WakeUiModel.TRAINING_ADVICE.contains("must match"), "voice training advice explains owner-only refusal and Anyone risk");
        check(WakeUiModel.LOCKED_PHONE_NOTE.contains("Route simple commands") && WakeUiModel.LOCKED_PHONE_NOTE.contains("Ask tools are refused"), "locked phone note");
        check(WakeUiModel.MIGRATION_NOTE.contains("cannot be imported") && WakeUiModel.MIGRATION_NOTE.contains("Uninstall or stop"), "migration note");
        check(WakeUiModel.APPROXIMATE_LOCATION_EXPLANATION.contains("approximate") && WakeUiModel.APPROXIMATE_LOCATION_EXPLANATION.contains("Precise") && WakeUiModel.APPROXIMATE_LOCATION_EXPLANATION.contains("settings"), "approximate location text links settings");
        equal(WakeUiModel.APPROXIMATE_LOCATION_EXPLANATION, WakeUiModel.wifiConditionNote(false, true, true, false), "wifi note approximate only");
        equal(WakeUiModel.PRECISE_LOCATION_DENIED_EXPLANATION, WakeUiModel.wifiConditionNote(false, false, true, true), "wifi note precise denied");
        check(WakeUiModel.wifiConditionNote(true, false, false, false).contains("location services are off"), "wifi note services off");
        check(WakeUiModel.wifiConditionNote(true, false, true, false).contains("precise location permission"), "wifi note precise granted");
        check(WakeUiModel.permanentDenialMessage(new String[]{"android.permission.RECORD_AUDIO", "android.permission.POST_NOTIFICATIONS"})
            .contains("Microphone, Notifications") && WakeUiModel.permanentDenialMessage(new String[]{"android.permission.RECORD_AUDIO"}).contains("app settings"), "permanent denial message");
        check(WakeUiModel.permanentDenialMessage(new String[]{"android.permission.ACCESS_FINE_LOCATION",
            "android.permission.ACCESS_COARSE_LOCATION", "android.permission.ACCESS_FINE_LOCATION"})
            .contains("Precise location, Approximate location"), "permanent denial location labels deduplicated");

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

        WakeEvalStats stats = new WakeEvalStats();
        equal("No held-out evaluations yet.", WakeUiModel.evalTable(stats), "empty eval table");
        check(WakeUiModel.averageLatencyNote(stats).contains("not measured yet"), "empty latency note");
        stats.record(true, true, true, true, "self", 4.0, 6.0);
        stats.record(true, false, true, false, "self", 2.0, 4.0);
        stats.record(false, false, true, false, "other", 6.0, 8.0);
        stats.record(false, false, false, false, "other", -1, -1);
        String table = WakeUiModel.evalTable(stats);
        check(table.contains("Same speaker (2 clips)"), "table same speaker count");
        check(table.contains("Baseline: TP 1 · FP 0 · FN 1 · TN 0"), "table baseline self");
        check(table.contains("Personalized: TP 2 · FP 0 · FN 0 · TN 0"), "table personalized self");
        check(table.contains("Template-only: TP 1 · FP 0 · FN 1 · TN 0"), "table template self");
        check(table.contains("Different speaker (2 clips)"), "table other speaker count");
        check(table.contains("Baseline: TP 0 · FP 0 · FN 0 · TN 2"), "table baseline other");
        check(table.contains("Personalized: TP 0 · FP 1 · FN 0 · TN 1"), "table personalized other");
        check(table.contains("Template-only: TP 0 · FP 0 · FN 0 · TN 2"), "table template other");
        String latency = WakeUiModel.averageLatencyNote(stats);
        check(latency.contains("verify 4.0 ms") && latency.contains("template 6.0 ms"), "average verify/template latencies: " + latency);
        WakeEvalStats partial = new WakeEvalStats();
        partial.record(true, true, true, false, "self", -1, 2.5);
        String partialLatency = WakeUiModel.averageLatencyNote(partial);
        check(partialLatency.contains("verify not measured") && partialLatency.contains("template 2.5 ms"), "partial latency note: " + partialLatency);

        String positiveJson = "{\"positive\":true,\"speaker\":\"self\",\"speechMs\":1400,"
            + "\"baselineHit\":true,\"baselineDetail\":\"Keyword match\","
            + "\"candidateHit\":true,\"candidateDetail\":\"Keyword candidate triggered\","
            + "\"verifierRan\":true,\"verifierAccepted\":true,\"verifierDetail\":\"Accepted distance 0.35 <= threshold 0.50\","
            + "\"templateOnlyHit\":false,\"templateDetail\":\"Rejected distance 0.85 > threshold 0.50\","
            + "\"personalizedHit\":true,\"message\":\"ignored summary\",\"verifyMs\":2.5,\"templateMs\":3.0}";
        WakeUiModel.EvalResult o1 = WakeUiModel.parseResult(positiveJson);
        check(o1 != null && o1.correct() && o1.personalizedHit && o1.baselineHit && o1.candidateHit && o1.verifierRan
            && o1.verifierAccepted && !o1.templateOnlyHit && o1.speechMs == 1400
            && o1.verifyMs == 2.5 && o1.templateMs == 3.0, "parse structured positive hit");
        equal(WakeUiModel.EvalStageState.MATCHED, o1.baselineState(), "baseline state");
        equal(WakeUiModel.EvalStageState.TRIGGERED, o1.candidateState(), "candidate state");
        equal(WakeUiModel.EvalStageState.ACCEPTED, o1.verifierState(), "verifier state");
        equal(WakeUiModel.EvalStageState.REJECTED, o1.templateState(), "template state");
        String positiveCard = WakeUiModel.evalResultCard(positiveJson);
        check(positiveCard != null && positiveCard.contains("Wake phrase detected")
            && positiveCard.contains("Same speaker") && positiveCard.contains("speech 1400 ms")
            && positiveCard.contains("verify 2.5 ms") && positiveCard.contains("template 3.0 ms")
            && positiveCard.contains("Baseline keyword: Matched")
            && positiveCard.contains("Accepted distance 0.35 <= threshold 0.50"), "formatted result card: " + positiveCard);

        String negativeJson = "{\"positive\":false,\"speaker\":\"other\",\"speechMs\":700,"
            + "\"baselineHit\":false,\"baselineDetail\":\"No keyword match\","
            + "\"candidateHit\":false,\"candidateDetail\":\"No keyword candidate\","
            + "\"verifierRan\":false,\"verifierAccepted\":false,\"verifierDetail\":\"Not run\","
            + "\"templateOnlyHit\":false,\"templateDetail\":\"Rejected\","
            + "\"personalizedHit\":false,\"verifyMs\":-1,\"templateMs\":1.2}";
        WakeUiModel.EvalResult o2 = WakeUiModel.parseResult(negativeJson);
        check(o2 != null && o2.correct() && !o2.personalizedHit && !o2.baselineHit && !o2.candidateHit
            && !o2.verifierRan && !o2.verifierAccepted && !o2.templateOnlyHit, "parse structured negative rejection");
        equal(WakeUiModel.EvalStageState.NOT_RUN, o2.verifierState(), "not run state");
        String negativeCard = WakeUiModel.evalResultCard(negativeJson);
        check(negativeCard != null && negativeCard.contains("Correctly rejected not-wake phrase")
            && negativeCard.contains("Different speaker") && negativeCard.contains("verify not run")
            && negativeCard.contains("template 1.2 ms"), "negative result card: " + negativeCard);

        check(WakeUiModel.parseResult("garbage") == null, "malformed result JSON fails closed");
        check(WakeUiModel.parseResult("null") == null, "null result JSON fails closed");
        check(WakeUiModel.parseResult("{\"positive\":true}") == null, "incomplete result JSON fails closed");
        check(WakeUiModel.evalResultCard("garbage") == null && WakeUiModel.evalResultCard("null") == null, "malformed result card absent");
        equal("", WakeUiModel.resultCard(null), "null result card empty");
        check(WakeUiModel.evalStageLabel("Verifier", WakeUiModel.EvalStageState.ACCEPTED).equals("Verifier: Accepted"), "stage label");
        equal("Correct", WakeUiModel.observationAction("correct"), "correct action");
        equal("False trigger", WakeUiModel.observationAction("false_trigger"), "false action");
        equal("Marked: Correct", WakeUiModel.observationText("correct"), "observation text");
        equal("", WakeUiModel.observationText(""), "empty observation text");
        TestObservations.Summary summary = new TestObservations.Summary(2, 1, 3);
        equal("Correct 2 · False triggers 1 · Missed 3", WakeUiModel.diagnosticsSummary(summary), "diagnostics summary");

        WakeStore.Event event = new WakeStore.Event();
        event.id = "e1"; event.kind = "match"; event.detail = "Test match"; event.route = "hey computer";
        event.alias = "hey uh computer"; event.inferenceMs = 12.34; event.testMatch = true; event.observation = "correct";
        check(WakeUiModel.showObservationActions(event), "test match shows observation actions");
        event.testMatch = false;
        check(!WakeUiModel.showObservationActions(event), "non-test match hides actions");
        String detail = WakeUiModel.diagnosticDetail(event);
        check(detail.contains("Route: hey computer") && detail.contains("Configured alias") && detail.contains("Decode: 12.3 ms"), "diagnostic detail");

        // marginLeft() already adds the child; a following addView() on the same line crashes Android.
        int duplicateAdds = 0;
        for (String line : java.nio.file.Files.readAllLines(java.nio.file.Paths.get("src/nl/fiechtor/agent/WakeUi.java"))) {
            int m = line.indexOf("marginLeft(");
            if (m >= 0 && line.indexOf("addView(", m) >= 0) duplicateAdds++;
        }
        equal(0, duplicateAdds, "WakeUi never adds a child again after marginLeft");

        System.out.println("WakeUiModelTest: " + checks + " checks passed.");
    }
}
