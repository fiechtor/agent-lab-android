package nl.fiechtor.agent;

// Pure rules of the phone assistant: which chat an invocation uses and what a locked phone allows.
final class AssistantPolicy {
    static final long CONTINUE_MS = 2 * 60 * 1000L;

    enum Start { OPEN, LOCKED_LISTEN, LOCKED_NEEDS_UNLOCK }

    static final String NEEDS_UNLOCK = "Unlock your phone to use the assistant.";

    private AssistantPolicy() {}

    // A locked phone listens only when there is a trained voice to check the words against.
    static Start start(boolean locked, boolean hasSpeakerProfile) {
        if (!locked) return Start.OPEN;
        return hasSpeakerProfile ? Start.LOCKED_LISTEN : Start.LOCKED_NEEDS_UNLOCK;
    }

    // On a locked phone only the trained voice acts; anything else asks to unlock.
    static boolean lockedMayRun(SpeakerFacts.Fact speaker, String command) {
        return speaker == SpeakerFacts.Fact.MATCH && command != null && !command.trim().isEmpty();
    }

    // The same profile's chat, used at most two minutes ago. A clock that went backwards starts afresh.
    static boolean continues(String lastProfile, String lastPath, long lastAt, String profile, long now) {
        return lastPath != null && !lastPath.isEmpty() && profile != null && profile.equals(lastProfile)
            && now >= lastAt && now - lastAt <= CONTINUE_MS;
    }
}
