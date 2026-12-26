package nl.fiechtor.agent;

public class MicrophoneRetryPolicyTest {
    static int checks = 0;
    static void check(boolean ok, String message) {
        checks++;
        if (!ok) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        MicrophoneRetryPolicy p = new MicrophoneRetryPolicy();
        check(p.failures() == 0 && p.delayMs() == 2000, "initial state");
        check(p.recordFailure() && p.failures() == 1 && p.delayMs() == 2000, "first failure");
        check(p.recordFailure() && p.failures() == 2 && p.delayMs() == 4000, "second failure");
        check(p.recordFailure() && p.failures() == 3 && p.delayMs() == 8000, "third failure");
        check(p.recordFailure() && p.failures() == 4 && p.delayMs() == 16000, "fourth failure");
        check(!p.recordFailure() && p.failures() == 5 && p.delayMs() == 30000, "give-up");
        p.reset();
        check(p.failures() == 0 && p.recordFailure(), "reset");
        MicrophoneRetryPolicy capped = new MicrophoneRetryPolicy(7, 1000, 5000);
        check(capped.recordFailure() && capped.delayMs() == 1000, "capped first");
        check(capped.recordFailure() && capped.delayMs() == 2000, "capped second");
        check(capped.recordFailure() && capped.delayMs() == 4000, "capped third");
        check(capped.recordFailure() && capped.delayMs() == 5000, "capped fourth");
        check(capped.recordFailure() && capped.failures() == 5, "capped fifth");
        check(capped.recordFailure() && capped.failures() == 6, "capped sixth");
        check(!capped.recordFailure() && capped.failures() == 7, "capped give-up");
        MicrophoneRetryPolicy single = new MicrophoneRetryPolicy(1, 2000, 30000);
        check(!single.recordFailure() && single.failures() == 1, "single failure");
        check(!MicrophoneRetryPolicy.healthy(5000, 0), "zero frames not healthy");
        check(!MicrophoneRetryPolicy.healthy(2999, 10), "too early not healthy");
        check(MicrophoneRetryPolicy.healthy(3000, 1), "healthy");
        System.out.println("MicrophoneRetryPolicyTest: " + checks + " checks passed.");
    }
}
