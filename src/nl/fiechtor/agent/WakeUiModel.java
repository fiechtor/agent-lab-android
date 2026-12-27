package nl.fiechtor.agent;

import java.util.*;

// Pure formatting and decisions for the wake word settings UI. Android views in WakeUi
// only render these labels, permission explanations and evaluation summaries.
final class WakeUiModel {
    static final String[] SENSITIVITY_LABELS = {"Standard", "More sensitive", "Less sensitive"};
    static final int[] GRACE_SECONDS = {3, 5, 10, 15, 20, 30, 45, 60};
    static final int TOTAL_VOICE_PROMPTS = 3;
    static final String[] VOICE_PROMPTS = {
        "Speak normally: “Agent Lab, this is my voice.”",
        "Speak a little slower: “Agent Lab, remember my voice.”",
        "Hold the phone farther away: “Agent Lab, verify my voice.”"
    };
    static final String LOCKED_PHONE_NOTE =
        "On a locked phone, only routed home commands run. The profile needs “Route simple commands” on and Allow grants for every tool the command uses; Ask tools are refused while locked. Wake commands never reach the LLM while the phone is locked.";
    static final String MIGRATION_NOTE =
        "Setup from the old Wake Router app cannot be imported. Uninstall or stop the old app so both do not listen for wake words.";
    static final String TRAINING_ADVICE =
        "Voice training is advised because of the locked phone: Enrolled owner wake words are refused without a finished voice profile. For Anyone wake words, without a voice profile restricted wake commands can run for any voice; with a finished profile the voice must match the enrolled owner.";
    static final String OVERLAY_EXPLANATION =
        "Display over other apps helps open Agent Lab reliably from the background. If Android restricts this setting, open Settings → Apps → Agent Lab → ⋮ → Allow restricted settings (if present), then enable Display over other apps under Special app access.";
    static final String MIC_EXPLANATION =
        "Agent Lab uses the microphone locally to listen for your wake words. No audio is uploaded or stored; wake detections release the microphone before opening the profile.";
    static final String NOTIFICATION_EXPLANATION =
        "Notifications show the ongoing wake-listening status with Stop, and tell you what a wake command did while the phone was locked.";
    static final String BLUETOOTH_EXPLANATION =
        "Android requires the Nearby devices permission to recognize the selected paired Bluetooth device. No Bluetooth scan is run.";
    static final String LOCATION_EXPLANATION =
        "Android treats Wi-Fi network names as location, so precise location permission is needed for the Wi-Fi condition. No coordinates, scans or network history are kept.";
    static final String LOCATION_SERVICES_EXPLANATION =
        "Enable Android location services so the app can recognize Wi-Fi network names.";
    static final String APPROXIMATE_LOCATION_EXPLANATION =
        "Android only granted approximate location. Precise location is needed for Wi-Fi listening; open Agent Lab's app settings and choose Precise under Location permissions.";
    static final String PRECISE_LOCATION_DENIED_EXPLANATION =
        "Precise location is denied. Open Agent Lab's app settings and allow Precise location for Wi-Fi listening.";
    static final String SELF_NOTE =
        "These wake words only open Agent Lab profiles, by voice or text, unlike the old Wake Router app. Other apps are not launched.";

    private WakeUiModel() {}

    static String sensitivityLabel(int value) {
        int i = Math.max(0, Math.min(SENSITIVITY_LABELS.length - 1, value));
        return SENSITIVITY_LABELS[i];
    }

    static String graceLabel(int value) {
        return value + " second" + (value == 1 ? "" : "s");
    }

    static String modeLabel(String mode) {
        String normalized = Voice.normalizeModeOrNull(mode);
        return Voice.MODE_VOICE.equals(normalized) ? "Voice" : "Text";
    }

    static String speakerLabel(String speaker) {
        return WakeStore.SPEAKER_OWNER.equals(speaker) ? "Enrolled owner only" : "Anyone";
    }

    static String speakerDescription(String speaker) {
        return WakeStore.SPEAKER_OWNER.equals(speaker)
            ? "Needs a finished voice profile and must match the enrolled voice; otherwise this wake word is refused while restricted."
            : "Any voice may use this wake word.";
    }

    static String wakePhraseLabel(WakeStore.WakeWord word) {
        return word == null || word.phrase == null || word.phrase.trim().isEmpty()
            ? "Unnamed wake word" : word.phrase;
    }

    static boolean canEdit(boolean running) { return !running; }

    static String profileLabel(Store store, WakeStore.WakeWord word) {
        if (WakeStore.profileMissing(store, word)) return WakeStore.PROFILE_MISSING;
        Store.Profile profile = store.findProfile(word.profileId);
        return profile == null ? WakeStore.PROFILE_MISSING : profile.name;
    }

    static String wordSubtitle(Store store, WakeStore.WakeWord word) {
        String profile = profileLabel(store, word);
        String mode = modeLabel(word.mode);
        String prompt = word.prompt == null || word.prompt.trim().isEmpty() ? "" : " · prompt";
        return "Agent Lab · " + profile + " · " + mode + prompt;
    }

    static String wordBadges(WakeStore.WakeWord word) {
        StringBuilder b = new StringBuilder();
        if (word.variants) b.append("Natural prefixes");
        else b.append("Exact phrase");
        if (word.personal) b.append(" · Personalized");
        if (word.ownerOnly()) b.append(" · Owner only");
        return b.toString();
    }

    static String personalizationSummary(WakeStore.Personalization profile) {
        if (profile == null) return "0 positive · 0 negative · no examples";
        int pos = profile.positives.size(), neg = profile.negatives.size();
        float threshold = profile.threshold;
        if (!Float.isFinite(threshold)) threshold = WakeVerifier.calibrateThreshold(profile.positives);
        return pos + " positive" + (pos == 3 ? " (3 recommended)" : "") + " · " + neg + " negative"
            + " · threshold " + String.format(Locale.US, "%.2f", threshold)
            + " · " + String.format(Locale.US, "%.1f", profile.bytes() / 1024f) + " KB stored"
            + (profile.eligible() ? "" : " · needs 2 positives");
    }

    static String averageLatencyNote(WakeEvalStats stats) {
        if (stats == null || (stats.verifyCount == 0 && stats.templateCount == 0))
            return "Average latency: not measured yet.";
        return "Average latency · verify " + averageMs(stats.verifyCount, stats.avgVerifyMs())
            + " · template " + averageMs(stats.templateCount, stats.avgTemplateMs());
    }

    private static String averageMs(int count, double average) {
        return count == 0 ? "not measured" : String.format(Locale.US, "%.1f ms", average);
    }

    static String voiceProfileLine(int samples, boolean ready) {
        if (ready) return "Ready · " + samples + " samples enrolled";
        if (samples > 0) return samples + " of " + TOTAL_VOICE_PROMPTS + " samples · continue below";
        return "Not enrolled";
    }

    static String voiceProfilePill(boolean ready) { return ready ? "Ready" : "None"; }

    static String voicePrompt(int samples) {
        int index = Math.max(0, Math.min(TOTAL_VOICE_PROMPTS - 1, samples));
        return VOICE_PROMPTS[index];
    }

    static String voiceSampleButton(int samples) {
        int n = Math.min(TOTAL_VOICE_PROMPTS, Math.max(0, samples) + 1);
        return "Record sample " + n + " of " + TOTAL_VOICE_PROMPTS;
    }

    static String voiceResultLine(boolean ownerLabel, boolean accepted, int speechMs, float similarity,
            float threshold, String reason) {
        String sim = Float.isNaN(similarity) ? "Similarity unavailable"
            : "Similarity " + String.format(Locale.US, "%.2f", similarity);
        return (ownerLabel ? "Owner speech" : "Other speaker") + " · " + (accepted ? "Accepted" : "Rejected")
            + " · " + sim + " / threshold " + String.format(Locale.US, "%.2f", threshold)
            + " · speech " + speechMs + " ms · " + (reason == null ? "" : reason);
    }

    static String voiceCounts(int ownerAccepted, int ownerRejected, int otherAccepted, int otherRejected) {
        return "Owner speech accepted " + ownerAccepted + " · rejected " + ownerRejected
            + "\nOther speaker accepted " + otherAccepted + " · rejected " + otherRejected;
    }

    static String permissionExplanation(String permission) {
        if ("android.permission.RECORD_AUDIO".equals(permission)) return MIC_EXPLANATION;
        if ("android.permission.POST_NOTIFICATIONS".equals(permission)) return NOTIFICATION_EXPLANATION;
        if ("android.permission.BLUETOOTH_CONNECT".equals(permission)) return BLUETOOTH_EXPLANATION;
        if ("android.permission.ACCESS_FINE_LOCATION".equals(permission)) return LOCATION_EXPLANATION;
        return "";
    }

    static String permissionLabel(String permission) {
        if ("android.permission.RECORD_AUDIO".equals(permission)) return "Microphone";
        if ("android.permission.POST_NOTIFICATIONS".equals(permission)) return "Notifications";
        if ("android.permission.BLUETOOTH_CONNECT".equals(permission)) return "Nearby devices";
        if ("android.permission.ACCESS_FINE_LOCATION".equals(permission)) return "Precise location";
        if ("android.permission.ACCESS_COARSE_LOCATION".equals(permission)) return "Approximate location";
        return permission == null ? "" : permission;
    }

    static String wifiConditionNote(boolean precise, boolean approximate, boolean locationServicesOn, boolean permanentlyDenied) {
        if (approximate) return APPROXIMATE_LOCATION_EXPLANATION;
        if (permanentlyDenied) return PRECISE_LOCATION_DENIED_EXPLANATION;
        if (precise && !locationServicesOn)
            return "Precise location is allowed, but Android location services are off. Enable them for Wi-Fi listening.";
        return "Android treats Wi-Fi network names as location, so precise location permission and location services are required. The current network name can be used without scanning.";
    }

    static String permanentDenialMessage(String[] permissions) {
        LinkedHashSet<String> labels = new LinkedHashSet<>();
        if (permissions != null) for (String permission : permissions) {
            if (permission == null || permission.isEmpty()) continue;
            labels.add(permissionLabel(permission));
        }
        StringBuilder names = new StringBuilder();
        for (String label : labels) {
            if (names.length() > 0) names.append(", ");
            names.append(label);
        }
        return "Android will not ask again for " + (names.length() == 0 ? "this permission" : names.toString())
            + ". Open Agent Lab's app settings to allow it.";
    }

    static String missingPermissionsSummary(String[] missing) {
        if (missing == null || missing.length == 0) return "All required permissions are granted.";
        StringBuilder b = new StringBuilder("Missing: ");
        for (String p : missing) {
            if (b.length() > "Missing: ".length()) b.append(", ");
            b.append(permissionLabel(p));
        }
        return b.toString();
    }

    static String armHeadline(boolean running, boolean enabled, String status) {
        if (running) {
            String s = status == null ? "" : status.trim();
            return s.isEmpty() ? "Armed" : s;
        }
        return enabled ? "Armed · waiting to start" : "Inactive";
    }

    static String armDetail(boolean running, boolean testMode, String contextState, int wakeWords) {
        if (running) {
            String c = contextState == null ? "" : contextState.trim();
            return c.isEmpty() ? "Checking listening conditions" : c;
        }
        return testMode ? "Test mode: detection only" : "Microphone is off";
    }

    static String armButton(boolean running) { return running ? "Stop listening" : "Start listening"; }

    static String armPill(boolean running, String status) {
        return running && status != null && status.startsWith("Paused") ? "Armed · paused" : running ? "Armed" : "Inactive";
    }

    static String startBlocker(boolean hasWords, String settingsProblem, String[] missingPermissions,
            boolean wifiCondition, boolean locationServicesOn) {
        if (!hasWords) return "Add a wake word first.";
        if (settingsProblem != null && !settingsProblem.isEmpty()) return settingsProblem;
        if (missingPermissions != null && missingPermissions.length > 0) {
            return "Permission needed: " + permissionLabel(missingPermissions[0]) + ".";
        }
        if (wifiCondition && !locationServicesOn) return LOCATION_SERVICES_EXPLANATION;
        return null;
    }

    static String observationText(String observation) {
        if ("correct".equals(observation)) return "Marked: Correct";
        if ("false_trigger".equals(observation)) return "Marked: False trigger";
        return "";
    }

    static String observationAction(String result) {
        return "correct".equals(result) ? "Correct" : "False trigger";
    }

    static String diagnosticsSummary(TestObservations.Summary summary) {
        if (summary == null) return "Correct 0 · False triggers 0 · Missed 0";
        return "Correct " + summary.correct + " · False triggers " + summary.falseTriggers
            + " · Missed " + summary.missed;
    }

    static String diagnosticDetail(WakeStore.Event e) {
        if (e == null) return "";
        StringBuilder b = new StringBuilder(e.detail == null ? "" : e.detail);
        if (e.route != null && !e.route.isEmpty()) b.append("\nRoute: ").append(e.route);
        if (e.alias != null && !e.alias.isEmpty()) b.append("\nConfigured alias: ").append(e.alias);
        if (e.inferenceMs != null) b.append("\nDecode: ").append(String.format(Locale.US, "%.1f", e.inferenceMs)).append(" ms");
        appendPerformance(b, e);
        return b.toString();
    }

    private static void appendPerformance(StringBuilder b, WakeStore.Event e) {
        if (e.captureId == null || e.captureId.isEmpty()) return;
        b.append("\nPerformance · ").append(e.durationMs / 1000.0).append(" s");
        b.append(" · audio frames ").append(e.audioFrames);
        b.append(" · keyword frames ").append(e.keywordFrames);
        b.append(" · thread CPU ").append(e.threadCpuMs).append(" ms");
        b.append(" · process CPU ").append(e.processCpuMs).append(" ms");
        b.append(" · VAD ").append(e.vadRequested ? (e.vadActive ? "on" : "fallback") : "off");
        b.append(e.finished ? " · final" : " · checkpoint");
        if (e.batteryPercent != null) b.append(" · battery ").append(e.batteryPercent).append("%");
    }

    static boolean showObservationActions(WakeStore.Event e) {
        return e != null && TestObservations.isTestMatch(
            new TestObservations.Event(e.id, e.kind, e.testMatch, e.observation));
    }

    enum EvalStageState { MATCHED, MISSED, TRIGGERED, NONE, ACCEPTED, REJECTED, NOT_RUN }

    static final class EvalResult {
        final boolean actualPositive;
        final String speaker;
        final boolean baselineHit, candidateHit, verifierRan, verifierAccepted, templateOnlyHit, personalizedHit;
        final int speechMs;
        final double verifyMs, templateMs;
        final String baselineDetail, candidateDetail, verifierDetail, templateDetail;
        EvalResult(boolean actualPositive, String speaker, boolean baselineHit, boolean candidateHit,
                boolean verifierRan, boolean verifierAccepted, boolean templateOnlyHit, boolean personalizedHit,
                int speechMs, double verifyMs, double templateMs, String baselineDetail, String candidateDetail,
                String verifierDetail, String templateDetail) {
            this.actualPositive = actualPositive;
            this.speaker = "other".equals(speaker) ? "other" : "self";
            this.baselineHit = baselineHit; this.candidateHit = candidateHit;
            this.verifierRan = verifierRan; this.verifierAccepted = verifierAccepted;
            this.templateOnlyHit = templateOnlyHit; this.personalizedHit = personalizedHit;
            this.speechMs = speechMs; this.verifyMs = verifyMs; this.templateMs = templateMs;
            this.baselineDetail = baselineDetail == null ? "" : baselineDetail;
            this.candidateDetail = candidateDetail == null ? "" : candidateDetail;
            this.verifierDetail = verifierDetail == null ? "" : verifierDetail;
            this.templateDetail = templateDetail == null ? "" : templateDetail;
        }
        boolean correct() { return actualPositive ? personalizedHit : !personalizedHit; }
        boolean hit() { return personalizedHit; }
        EvalStageState baselineState() { return baselineHit ? EvalStageState.MATCHED : EvalStageState.MISSED; }
        EvalStageState candidateState() { return candidateHit ? EvalStageState.TRIGGERED : EvalStageState.NONE; }
        EvalStageState verifierState() {
            return !verifierRan ? EvalStageState.NOT_RUN : verifierAccepted ? EvalStageState.ACCEPTED : EvalStageState.REJECTED;
        }
        EvalStageState templateState() { return templateOnlyHit ? EvalStageState.ACCEPTED : EvalStageState.REJECTED; }
        String headline() {
            if (actualPositive) return personalizedHit ? "Wake phrase detected" : "Wake phrase missed";
            return personalizedHit ? "False accept on not-wake phrase" : "Correctly rejected not-wake phrase";
        }
    }

    // Reads the structured last-result JSON from WakePersonalization.lastResultJson(). Bad or
    // missing fields return null so the card can never overstate a hit.
    static EvalResult parseResult(String json) {
        Map<String,Object> map = Json.object(json);
        if (map == null) return null;
        Object positive = map.get("positive");
        Object baseline = map.get("baselineHit");
        Object candidate = map.get("candidateHit");
        Object verifierRan = map.get("verifierRan");
        Object verifierAccepted = map.get("verifierAccepted");
        Object templateOnly = map.get("templateOnlyHit");
        Object personalized = map.get("personalizedHit");
        if (!(positive instanceof Boolean) || !(baseline instanceof Boolean)
                || !(candidate instanceof Boolean) || !(verifierRan instanceof Boolean)
                || !(verifierAccepted instanceof Boolean) || !(templateOnly instanceof Boolean)
                || !(personalized instanceof Boolean)) return null;
        String speaker = map.get("speaker") instanceof String ? (String) map.get("speaker") : "self";
        return new EvalResult(Boolean.TRUE.equals(positive), speaker,
            Boolean.TRUE.equals(baseline), Boolean.TRUE.equals(candidate),
            Boolean.TRUE.equals(verifierRan), Boolean.TRUE.equals(verifierAccepted),
            Boolean.TRUE.equals(templateOnly), Boolean.TRUE.equals(personalized),
            intValue(map.get("speechMs")), doubleValue(map.get("verifyMs"), -1.0),
            doubleValue(map.get("templateMs"), -1.0), stringValue(map.get("baselineDetail")),
            stringValue(map.get("candidateDetail")), stringValue(map.get("verifierDetail")),
            stringValue(map.get("templateDetail")));
    }

    private static String stringValue(Object value) {
        return value instanceof String ? (String) value : "";
    }

    private static int intValue(Object value) {
        return value instanceof Number ? ((Number) value).intValue() : 0;
    }

    private static double doubleValue(Object value, double fallback) {
        return value instanceof Number ? ((Number) value).doubleValue() : fallback;
    }

    static String evalResultCard(String json) {
        EvalResult result = parseResult(json);
        return result == null ? null : resultCard(result);
    }

    static String resultCard(EvalResult o) {
        if (o == null) return "";
        StringBuilder b = new StringBuilder(o.headline());
        b.append(" · ").append(o.actualPositive ? "Wake phrase" : "Not wake phrase")
            .append(" · ").append("other".equals(o.speaker) ? "Different speaker" : "Same speaker")
            .append(" · speech ").append(o.speechMs).append(" ms");
        if (o.verifyMs >= 0 || o.templateMs >= 0) {
            b.append(" · verify ").append(latencyValue(o.verifyMs))
                .append(" · template ").append(latencyValue(o.templateMs));
        }
        b.append("\n");
        b.append(WakeUiModel.evalStageLabel("Baseline keyword", o.baselineState()))
            .append(o.baselineDetail.isEmpty() ? "" : " — " + o.baselineDetail).append("\n");
        b.append(WakeUiModel.evalStageLabel("Keyword candidate", o.candidateState()))
            .append(o.candidateDetail.isEmpty() ? "" : " — " + o.candidateDetail).append("\n");
        b.append(WakeUiModel.evalStageLabel("Template verifier", o.verifierState()))
            .append(o.verifierDetail.isEmpty() ? "" : " — " + o.verifierDetail).append("\n");
        b.append(WakeUiModel.evalStageLabel("Template fallback", o.templateState()))
            .append(o.templateDetail.isEmpty() ? "" : " — " + o.templateDetail);
        return b.toString();
    }

    private static String latencyValue(double ms) {
        return ms < 0 ? "not run" : String.format(Locale.US, "%.1f ms", ms);
    }

    // Aggregate table from WakePersonalization.evalStats().
    static String evalTable(WakeEvalStats stats) {
        if (stats == null || stats.samplesSelf + stats.samplesOther == 0)
            return "No held-out evaluations yet.";
        StringBuilder b = new StringBuilder();
        appendEvalPath(b, "Same speaker", stats.samplesSelf, stats.baseSelf, stats.persSelf, stats.tplSelf);
        if (stats.samplesOther > 0) {
            b.append("\n");
            appendEvalPath(b, "Different speaker", stats.samplesOther, stats.baseOther, stats.persOther, stats.tplOther);
        }
        return b.toString();
    }

    private static void appendEvalPath(StringBuilder b, String label, int samples,
            WakeEvalStats.Counts baseline, WakeEvalStats.Counts personalized, WakeEvalStats.Counts template) {
        b.append(label).append(" (").append(samples).append(" clips)\n");
        b.append(" Baseline: ").append(countsText(baseline)).append("\n");
        b.append(" Personalized: ").append(countsText(personalized)).append("\n");
        b.append(" Template-only: ").append(countsText(template));
    }

    static String countsText(WakeEvalStats.Counts c) {
        return "TP " + c.tp + " · FP " + c.fp + " · FN " + c.fn + " · TN " + c.tn;
    }

    static String evalStageLabel(String label, EvalStageState state) {
        switch (state) {
            case MATCHED: return label + ": Matched";
            case MISSED: return label + ": Missed";
            case TRIGGERED: return label + ": Triggered";
            case NONE: return label + ": None";
            case ACCEPTED: return label + ": Accepted";
            case REJECTED: return label + ": Rejected";
            default: return label + ": Not run";
        }
    }
}
