package nl.fiechtor.agent;

public class RearmPolicyTest {
    static int checks = 0;
    static void check(boolean ok, String message) {
        checks++;
        if (!ok) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        RearmPolicy p = new RearmPolicy(10);
        check(!p.ready(0, true, false, true), "grace starts at first ready");
        check(!p.ready(9999, true, false, true), "one ms before grace");
        check(!p.ready(10000, true, true, true), "busy microphone");
        check(!p.ready(50000, true, true, true), "busy microphone resets grace");
        check(!p.ready(50001, true, false, true), "grace restarts after busy");
        check(!p.ready(60000, true, false, true), "one ms before restarted grace");
        check(p.ready(60001, true, false, true), "grace elapsed");
        check(!p.ready(60002, false, false, true), "unknown state");
        check(!p.ready(70000, true, false, true), "unknown state resets grace");
        check(!p.ready(80000, true, false, false), "context mismatch");
        check(!p.ready(90000, true, false, true), "context mismatch resets grace");
        check(p.ready(100000, true, false, true), "grace after context returns");
        check(RearmPolicy.clamp(1) == 3 && RearmPolicy.clamp(90) == 60, "clamp");
        System.out.println("RearmPolicyTest: " + checks + " checks passed.");
    }
}
