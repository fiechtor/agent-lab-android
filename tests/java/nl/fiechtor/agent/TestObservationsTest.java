package nl.fiechtor.agent;

import java.util.*;

public class TestObservationsTest {
    static int checks = 0;
    static void check(boolean ok, String message) {
        checks++;
        if (!ok) throw new AssertionError(message);
    }

    private static TestObservations.Event event(String id, String kind, boolean test, String observation) {
        return new TestObservations.Event(id, kind, test, observation);
    }

    public static void main(String[] args) {
        check(TestObservations.normalizeResult("correct").equals(TestObservations.CORRECT), "correct");
        check(TestObservations.normalizeResult(" FALSE-TRIGGER ").equals(TestObservations.FALSE_TRIGGER), "false dash");
        check(TestObservations.normalizeResult("false_trigger").equals(TestObservations.FALSE_TRIGGER), "false underscore");
        check(TestObservations.normalizeResult("false").equals(TestObservations.FALSE_TRIGGER), "false shorthand");
        check(TestObservations.normalizeResult("missed") == null && TestObservations.normalizeResult(null) == null, "invalid result");
        check(TestObservations.label(TestObservations.CORRECT).equals("Correct") && TestObservations.label(TestObservations.FALSE_TRIGGER).equals("False trigger") && TestObservations.label("other").isEmpty(), "labels");

        TestObservations.Event match = event("id-1", "match", true, "");
        TestObservations.Event launched = event("id-2", "match", false, "");
        TestObservations.Event missed = event("id-3", "missed", false, "");
        check(TestObservations.isTestMatch(match) && !TestObservations.isTestMatch(launched) && !TestObservations.isTestMatch(missed), "test match detection");
        check(TestObservations.markError(match, "false_trigger") == null, "valid mark rejected");
        check(TestObservations.markError(match, "something").equals(TestObservations.ERROR_INVALID), "invalid mark accepted");
        check(TestObservations.markError(launched, "correct").equals(TestObservations.ERROR_NOT_TEST_MATCH), "launched match markable");
        check(TestObservations.markError(missed, "correct").equals(TestObservations.ERROR_NOT_TEST_MATCH), "missed event markable");

        List<TestObservations.Event> events = Arrays.asList(
            event("a", "match", true, "correct"),
            event("b", "match", true, "false_trigger"),
            event("c", "match", true, ""),
            event("d", "match", false, "false_trigger"),
            event("e", "missed", false, ""),
            event("f", "missed", false, ""),
            null
        );
        TestObservations.Summary summary = TestObservations.summarize(events);
        check(summary.correct == 1 && summary.falseTriggers == 1 && summary.missed == 2, "summary " + summary.correct + "/" + summary.falseTriggers + "/" + summary.missed);
        TestObservations.Summary empty = TestObservations.summarize(null);
        check(empty.correct == 0 && empty.falseTriggers == 0 && empty.missed == 0, "empty summary");
        System.out.println("TestObservationsTest: " + checks + " checks passed.");
    }
}
