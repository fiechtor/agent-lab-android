package nl.fiechtor.agent;

// Speaker fact attached to a delivered command. NOT_TRAINED means no speaker profile exists
// at all; every incomplete, short, unavailable or failed check is MISMATCH.
final class SpeakerFacts {
    static final int MIN_SPEECH_MS = 600;

    enum Fact { NOT_TRAINED, MATCH, MISMATCH }

    private SpeakerFacts() {}

    static Fact classify(boolean hasProfile, boolean ready, boolean modelAvailable,
            int speechMs, boolean accepted, boolean error) {
        if (!hasProfile) return Fact.NOT_TRAINED;
        if (!ready || !modelAvailable || error) return Fact.MISMATCH;
        if (speechMs < MIN_SPEECH_MS) return Fact.MISMATCH;
        return accepted ? Fact.MATCH : Fact.MISMATCH;
    }

    static Fact classify(SpeakerProfile profile, boolean modelAvailable, int speechMs,
            boolean accepted, boolean error) {
        return classify(profile != null, profile != null && profile.ready(),
            modelAvailable, speechMs, accepted, error);
    }

    // An Enrolled owner wake word fails closed unless the wake audio itself verifies.
    static boolean ownerAllowed(boolean hasProfile, boolean ready, boolean modelAvailable,
            boolean accepted, boolean error) {
        return hasProfile && ready && modelAvailable && !error && accepted;
    }

    static boolean ownerAllowed(SpeakerProfile profile, boolean modelAvailable,
            boolean accepted, boolean error) {
        return ownerAllowed(profile != null, profile != null && profile.ready(),
            modelAvailable, accepted, error);
    }

    // Without usable KWS timestamps the command span starts at 0 and includes the wake phrase,
    // so its speech-length gate cannot be trusted. A locked trained command fails closed;
    // unlocked sessions keep their existing speaker handling.
    static boolean unknownBoundaryRejectsLocked(boolean hasProfile, boolean locked, long boundaryAbs) {
        return hasProfile && locked && boundaryAbs < 0;
    }
}
