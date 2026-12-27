package nl.fiechtor.agent;

public class SessionServiceGuardTest {
    static int checks = 0;
    static void check(boolean ok, String message) {
        checks++;
        if (!ok) throw new AssertionError(message);
    }
    public static void main(String[] args) {
        final boolean[] ran = {false};
        check(SessionServiceGuard.start(() -> ran[0] = true), "normal service start succeeds");
        check(ran[0], "starter ran");
        check(!SessionServiceGuard.start(() -> { throw new IllegalStateException("foreground service not allowed"); }),
            "foreground start refusal returns false instead of crashing");
        check(!SessionServiceGuard.start(null), "null starter fails closed");
        System.out.println("SessionServiceGuardTest: " + checks + " checks passed.");
    }
}
