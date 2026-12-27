package nl.fiechtor.agent;

// Fallback policy for microphone read failures during one-breath hand-over.
final class WakeFallbackPolicy {
    enum HandoverFailure { FALLBACK, ERROR, CANCELLED }

    private WakeFallbackPolicy() {}

    static HandoverFailure onHandoverReadError(boolean matched, boolean cancelled) {
        if (cancelled) return HandoverFailure.CANCELLED;
        return matched ? HandoverFailure.FALLBACK : HandoverFailure.ERROR;
    }

    static boolean deliversFallback(boolean matched, boolean cancelled) {
        return onHandoverReadError(matched, cancelled) == HandoverFailure.FALLBACK;
    }
}
