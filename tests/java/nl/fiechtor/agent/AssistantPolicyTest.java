package nl.fiechtor.agent;

import static nl.fiechtor.agent.AssistantPolicy.*;

public class AssistantPolicyTest {
    static void check(boolean ok, String name) { if (!ok) throw new AssertionError(name); }

    public static void main(String[] args) {
        check(start(false, false) == Start.OPEN, "unlocked opens without training");
        check(start(false, true) == Start.OPEN, "unlocked opens with training");
        check(start(true, true) == Start.LOCKED_LISTEN, "locked with training listens");
        check(start(true, false) == Start.LOCKED_NEEDS_UNLOCK, "locked without training asks to unlock");

        check(lockedMayRun(SpeakerFacts.Fact.MATCH, "lights off"), "trained voice runs");
        check(!lockedMayRun(SpeakerFacts.Fact.MISMATCH, "lights off"), "other voice does not");
        check(!lockedMayRun(SpeakerFacts.Fact.NOT_TRAINED, "lights off"), "untrained does not");
        check(!lockedMayRun(SpeakerFacts.Fact.MATCH, "  "), "empty command does not");
        check(!lockedMayRun(SpeakerFacts.Fact.MATCH, null), "no command does not");

        check(continues("p", "/s", 1000, "p", 1000 + CONTINUE_MS), "continues at two minutes");
        check(!continues("p", "/s", 1000, "p", 1001 + CONTINUE_MS), "new after two minutes");
        check(!continues("p", "/s", 1000, "q", 2000), "new for another profile");
        check(!continues("p", "", 1000, "p", 2000), "new without a saved chat");
        check(!continues("p", null, 1000, "p", 2000), "new without a path");
        check(!continues("p", "/s", 5000, "p", 4000), "new when the clock went back");
        System.out.println("AssistantPolicyTest OK");
    }
}
