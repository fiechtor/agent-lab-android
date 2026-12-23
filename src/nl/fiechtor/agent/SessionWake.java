package nl.fiechtor.agent;

// Policy for the one non-reference-counted partial wake lock: held while any session needs
// work done, renewed before its safety timeout while work continues, and released when idle.
final class SessionWake {
    static final long TIMEOUT_MS = 15 * 60 * 1000L;
    static final long RENEW_MS = 5 * 60 * 1000L;

    interface Handle {
        void acquire(long timeoutMs);
        void release();
    }

    private final Handle handle;
    private boolean held;
    private long lastAcquireMs;

    SessionWake(Handle handle) { this.handle = handle; }

    // Returns true when the lock was acquired, renewed or released.
    boolean update(boolean needed, long nowMs) {
        if (!needed) return release();
        if (!held) {
            held = true;
            lastAcquireMs = nowMs;
            handle.acquire(TIMEOUT_MS);
            return true;
        }
        if (nowMs - lastAcquireMs >= RENEW_MS) {
            lastAcquireMs = nowMs;
            handle.acquire(TIMEOUT_MS);
            return true;
        }
        return false;
    }

    boolean release() {
        if (!held) return false;
        held = false;
        handle.release();
        return true;
    }

    boolean isHeld() { return held; }
}
