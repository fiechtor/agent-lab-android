package nl.fiechtor.agent;

public class RearmFlowTest {
    static int checks = 0;
    static void check(boolean ok, String message) {
        checks++;
        if (!ok) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        RearmFlow flow = new RearmFlow();
        check(!flow.beginCapture(), "first start is not a resume");
        check(!flow.resumed(), "not resumed");
        flow.contextUnmatched();
        check(flow.beginCapture(), "initial context pause still resumes");
        check(flow.resumed(), "resumed after context pause");
        flow.reset();
        check(!flow.beginCapture(), "reset clears resume");
        flow.handoffReady();
        check(flow.beginCapture(), "handoff resumes");
        check(flow.resumed(), "resumed after handoff");
        check(!flow.waitForIdle(true, true), "busy microphone waits");
        check(flow.waitForIdle(true, false), "idle resumed microphone proceeds");
        check(!flow.waitForIdle(false, false), "not resumed microphone does not wait");
        flow.reset();
        check(!flow.beginCapture(), "reset after wait");
        check(flow.failure(), "first failure");
        check(flow.failure(), "second failure");
        flow.handoffReady();
        check(flow.beginCapture(), "busy capture routes to handoff wait");
        check(flow.failures() == 2, "failure count carries across busy-mic handoff wait");
        check(flow.failure() && flow.failures() == 3, "preserved count continues");
        flow.healthy();
        check(flow.failures() == 0, "healthy reset");
        check(flow.failure() && flow.failures() == 1, "new failure after healthy starts fresh");
        flow.reset();
        check(flow.failures() == 0 && !flow.beginCapture(), "final reset");
        System.out.println("RearmFlowTest: " + checks + " checks passed.");
    }
}
