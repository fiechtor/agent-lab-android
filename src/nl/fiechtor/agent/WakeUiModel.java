package nl.fiechtor.agent;

import java.util.*;
import java.util.regex.*;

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
        "Voice training is advised because of the locked phone: without a voice profile, wake commands run for any voice while restricted; with a finished voice profile, they must match your enrolled voice.";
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
            ? "Must match the enrolled voice; otherwise this wake word is refused while restricted."
            : "Any voice may use this wake word.";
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

    static String averageLatencyNote(boolean anyLatency, double avgVerifyMs, double avgTemplateMs) {
        if (!anyLatency) return "Average latency: not reported by the evaluation controller.";
        return "Average latency · verifier " + String.format(Locale.US, "%.1f", avgVerifyMs)
            + " ms · template " + String.format(Locale.US, "%.1f", avgTemplateMs) + " ms";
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
        return permission == null ? "" : permission;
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

    static final class EvalOutcome {
        final boolean actualPositive;
        final String speaker;
        final boolean baselineHit, candidateHit, verifierRan, verifierAccepted, templateOnlyHit, personalizedHit;
        final int speechMs;
        final String message, baselineDetail, candidateDetail, verifierDetail, templateDetail;
        EvalOutcome(boolean actualPositive, String speaker, boolean baselineHit, boolean candidateHit,
                boolean verifierRan, boolean verifierAccepted, boolean templateOnlyHit, boolean personalizedHit,
                int speechMs, String message, String baselineDetail, String candidateDetail,
                String verifierDetail, String templateDetail) {
            this.actualPositive = actualPositive;
            this.speaker = "other".equals(speaker) ? "other" : "self";
            this.baselineHit = baselineHit; this.candidateHit = candidateHit;
            this.verifierRan = verifierRan; this.verifierAccepted = verifierAccepted;
            this.templateOnlyHit = templateOnlyHit; this.personalizedHit = personalizedHit;
            this.speechMs = speechMs; this.message = message == null ? "" : message;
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

    // Parses the summary produced by WakePersonalization.evaluate. Missing/malformed parts
    // fail closed to missed/rejected so the result card never overstates a hit.
    static EvalOutcome parseEval(String message, boolean actualPositive, String speaker) {
        String text = message == null ? "" : message;
        String head = text;
        int first = text.indexOf(" · ");
        if (first >= 0) head = text.substring(0, first);
        String headTrim = head.trim();
        boolean hit = actualPositive ? headTrim.startsWith("TP") : headTrim.startsWith("FP");
        int bIdx = text.indexOf(" · baseline ");
        int cIdx = text.indexOf(" · candidate ");
        int vIdx = text.indexOf(" · verifier ");
        int tIdx = text.indexOf(" · template ");
        int msIdx = -1;
        Matcher msMatcher = Pattern.compile(" · (\\d+) ms(?: · |$)").matcher(text);
        while (msMatcher.find()) msIdx = msMatcher.start();
        String baselineDetail = section(text, bIdx, " · baseline ", cIdx, vIdx, tIdx, msIdx);
        String candidateDetail = section(text, cIdx, " · candidate ", vIdx, tIdx, msIdx, -1);
        String verifierDetail = section(text, vIdx, " · verifier ", tIdx, msIdx, -1, -1);
        String templateDetail = section(text, tIdx, " · template ", msIdx, -1, -1, -1);
        boolean baselineHit = baselineDetail.equals("matched");
        boolean candidateHit = candidateDetail.equals("triggered");
        boolean verifierRan = !verifierDetail.isEmpty() && !verifierDetail.startsWith("Not run");
        boolean verifierAccepted = verifierDetail.startsWith("Accepted");
        boolean templateHit = templateDetail.startsWith("Accepted");
        int speechMs = 0;
        if (msIdx >= 0) {
            String tail = text.substring(msIdx + 3);
            int space = tail.indexOf(' ');
            if (space > 0) try { speechMs = Integer.parseInt(tail.substring(0, space)); }
            catch (NumberFormatException ignored) { speechMs = 0; }
        }
        return new EvalOutcome(actualPositive, speaker, baselineHit, candidateHit, verifierRan, verifierAccepted,
            templateHit, hit, speechMs, text, baselineDetail, candidateDetail, verifierDetail, templateDetail);
    }

    private static String section(String text, int start, String marker, int bound1, int bound2, int bound3, int bound4) {
        if (start < 0) return "";
        int from = start + marker.length();
        int to = text.length();
        for (int b : new int[]{bound1, bound2, bound3, bound4}) if (b > from && b < to) to = b;
        return text.substring(from, to).trim();
    }

    static final class Counts {
        int tp, fp, fn, tn;
        void add(boolean positive, boolean hit) {
            if (positive) { if (hit) tp++; else fn++; }
            else { if (hit) fp++; else tn++; }
        }
        int total() { return tp + fp + fn + tn; }
        String text() { return "TP " + tp + " · FP " + fp + " · FN " + fn + " · TN " + tn; }
    }

    static final class EvalTotals {
        final Counts baselineSelf = new Counts(), baselineOther = new Counts();
        final Counts personalizedSelf = new Counts(), personalizedOther = new Counts();
        final Counts templateSelf = new Counts(), templateOther = new Counts();
        int samplesSelf, samplesOther;
        double verifyMsTotal, templateMsTotal;
        int verifyCount, templateCount;

        void reset() {
            baselineSelf.tp = baselineSelf.fp = baselineSelf.fn = baselineSelf.tn = 0;
            baselineOther.tp = baselineOther.fp = baselineOther.fn = baselineOther.tn = 0;
            personalizedSelf.tp = personalizedSelf.fp = personalizedSelf.fn = personalizedSelf.tn = 0;
            personalizedOther.tp = personalizedOther.fp = personalizedOther.fn = personalizedOther.tn = 0;
            templateSelf.tp = templateSelf.fp = templateSelf.fn = templateSelf.tn = 0;
            templateOther.tp = templateOther.fp = templateOther.fn = templateOther.tn = 0;
            samplesSelf = samplesOther = verifyCount = templateCount = 0;
            verifyMsTotal = templateMsTotal = 0;
        }

        void add(EvalOutcome o) {
            if (o == null) return;
            boolean other = "other".equals(o.speaker);
            if (other) samplesOther++; else samplesSelf++;
            (other ? baselineOther : baselineSelf).add(o.actualPositive, o.baselineHit);
            (other ? personalizedOther : personalizedSelf).add(o.actualPositive, o.personalizedHit);
            (other ? templateOther : templateSelf).add(o.actualPositive, o.templateOnlyHit);
        }

        String line(String label, Counts c) { return label + " · " + c.text(); }
        String tableText() {
            StringBuilder b = new StringBuilder();
            b.append("Same speaker (").append(samplesSelf).append(" clips)\n");
            b.append(" Baseline: ").append(baselineSelf.text()).append("\n");
            b.append(" Personalized: ").append(personalizedSelf.text()).append("\n");
            b.append(" Template-only: ").append(templateSelf.text());
            if (samplesOther > 0) {
                b.append("\nDifferent speaker (").append(samplesOther).append(" clips)\n");
                b.append(" Baseline: ").append(baselineOther.text()).append("\n");
                b.append(" Personalized: ").append(personalizedOther.text()).append("\n");
                b.append(" Template-only: ").append(templateOther.text());
            }
            return b.toString();
        }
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
