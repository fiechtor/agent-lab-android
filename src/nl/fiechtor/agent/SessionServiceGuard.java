package nl.fiechtor.agent;

// Starting the session foreground service can be refused while the app is in the
// background (for example a locked wake command from another component). That refusal
// must not crash the session; the command still runs headlessly and can post its own notice.
final class SessionServiceGuard {
    private SessionServiceGuard() {}

    static boolean start(Runnable starter) {
        if (starter == null) return false;
        try {
            starter.run();
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }
}
