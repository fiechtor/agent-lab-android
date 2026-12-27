package nl.fiechtor.agent;

// Pure wake detection delivery decisions shared by AndroidWakeSink and the wake service.
final class WakeDeliveryPolicy {
    enum Action { CHIME, WAKE_COMMAND, LAUNCH }

    private WakeDeliveryPolicy() {}

    static boolean hasCommand(String command) {
        return command != null && !command.trim().isEmpty();
    }

    static boolean locked(boolean lockedAtDetection, boolean keyguardLockedNow) {
        return lockedAtDetection || keyguardLockedNow;
    }

    static Action action(boolean lockedAtDetection, boolean keyguardLockedNow, String command) {
        if (!locked(lockedAtDetection, keyguardLockedNow)) return Action.LAUNCH;
        return hasCommand(command) ? Action.WAKE_COMMAND : Action.CHIME;
    }

    static WakeGuard.Speaker guardSpeaker(SpeakerFacts.Fact fact) {
        if (fact == SpeakerFacts.Fact.MATCH) return WakeGuard.Speaker.MATCH;
        if (fact == SpeakerFacts.Fact.NOT_TRAINED) return WakeGuard.Speaker.NOT_TRAINED;
        return WakeGuard.Speaker.MISMATCH;
    }

    // A headless fallback listens without verifying the recognizer's audio against the speaker profile.
    static SpeakerFacts.Fact headlessFallbackSpeaker(boolean hasSpeakerProfile) {
        return hasSpeakerProfile ? SpeakerFacts.Fact.MISMATCH : SpeakerFacts.Fact.NOT_TRAINED;
    }

    static String speakerExtra(SpeakerFacts.Fact fact) {
        if (fact == SpeakerFacts.Fact.MATCH) return Launch.WAKE_SPEAKER_MATCH;
        if (fact == SpeakerFacts.Fact.NOT_TRAINED) return Launch.WAKE_SPEAKER_NOT_TRAINED;
        return Launch.WAKE_SPEAKER_MISMATCH;
    }
}
