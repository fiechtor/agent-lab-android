package nl.fiechtor.agent;

import java.util.*;

public class AskTest {
    static int checks = 0;
    static void check(boolean ok, String message) {
        checks++;
        if (!ok) throw new AssertionError(message);
    }
    static void equal(Object expected, Object actual, String message) {
        check(expected == null ? actual == null : expected.equals(actual), message + " (expected " + expected + ", got " + actual + ")");
    }

    static final class FakeClock implements Ask.Clock {
        long now = 5000;
        public long nowMs() { return now; }
    }

    public static void main(String[] args) {
        FakeClock clock = new FakeClock();
        final ArrayList<String> answers = new ArrayList<>();
        Ask asks = new Ask(clock, new Ask.Responder() {
            public void answer(Ask.Request request, String answer, boolean cancelled) {
                answers.add(request.id + ":" + (cancelled ? "cancelled" : answer));
            }
        });

        check(!asks.hasPending(), "nothing pending at first");
        equal(0L, asks.remainingMs(), "no deadline without a question");

        asks.enqueue(new Ask.Request("a1", "Which colour?", Arrays.asList("Red", "Blue")), 60);
        check(asks.hasPending(), "first question pending");
        equal("a1", asks.pending().id, "first question is shown");
        equal(60000L, asks.remainingMs(), "deadline starts at the timeout");
        equal(60L, asks.remainingSeconds(), "remaining seconds rounded up");
        equal(2, asks.pending().choices.size(), "choices are kept");

        asks.enqueue(new Ask.Request("a2", "And size?", null), 60);
        equal("a1", asks.pending().id, "queue keeps the first question");
        equal(0, answers.size(), "queued question is not answered");

        clock.now += 30000;
        check(!asks.tick(), "not expired before the deadline");
        equal(30000L, asks.remainingMs(), "remaining tracks the clock");
        equal(30L, asks.remainingSeconds(), "remaining seconds tracks the clock");

        asks.answer("Blue");
        equal(Arrays.asList("a1:Blue"), answers, "an answer is passed on");
        check(asks.hasPending() && "a2".equals(asks.pending().id), "queue advances to the next question");
        equal(60000L, asks.remainingMs(), "next question gets a fresh deadline");

        asks.cancel();
        equal(Arrays.asList("a1:Blue", "a2:cancelled"), answers, "dismissing cancels the question");
        check(!asks.hasPending(), "nothing pending after a cancel");

        clock.now = 100000;
        asks.enqueue(new Ask.Request("t1", "First", null), 30);
        asks.enqueue(new Ask.Request("t2", "Second", null), 30);
        clock.now += 29999;
        check(!asks.tick(), "tick does not fire one millisecond early");
        clock.now += 1;
        check(asks.tick(), "tick fires at the deadline");
        equal("t1:cancelled", answers.get(2), "timeout cancels and the agent is told there was no answer");
        check(asks.hasPending() && "t2".equals(asks.pending().id), "queued question runs after the timeout");
        equal(30000L, asks.remainingMs(), "queued question gets its own deadline");

        answers.clear();
        asks.enqueue(new Ask.Request("c1", "Queued", null), 60);
        asks.clear();
        check(!asks.hasPending(), "clear drops the pending question");
        check(!asks.tick(), "tick with nothing pending is false");
        equal(0, answers.size(), "clear answers nothing; the engine is going away");

        asks.enqueue(new Ask.Request("d1", "Default timeout", null), 0);
        equal(Store.DEFAULT_CONFIRM_TIMEOUT * 1000L, asks.remainingMs(), "a missing timeout uses the default");

        System.out.println("PASS: " + checks + " checks");
    }
}
