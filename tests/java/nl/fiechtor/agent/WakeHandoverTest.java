package nl.fiechtor.agent;

public class WakeHandoverTest {
    static int checks = 0;
    static void check(boolean ok, String message) {
        checks++;
        if (!ok) throw new AssertionError(message);
    }
    static void equal(Object expected, Object actual, String message) {
        check(expected == null ? actual == null : expected.equals(actual),
            message + " (expected " + expected + ", got " + actual + ")");
    }

    static WakeStore.WakeWord word(String phrase, boolean variants, String aliases) {
        WakeStore.WakeWord w = new WakeStore.WakeWord("w1");
        w.phrase = phrase;
        w.variants = variants;
        w.aliases = aliases;
        w.profileId = "p1";
        return w;
    }

    public static void main(String[] args) {
        stripping();
        prompts();
        endpoint();
        System.out.println("WakeHandoverTest: " + checks + " checks passed.");
    }

    static void stripping() {
        WakeStore.WakeWord house = word("Hey House", true, "");
        equal("turn off the lights.", WakeHandover.stripWakePhrase("Hey House, turn off the lights.", house), "exact phrase stripped with punctuation");
        equal(null, WakeHandover.stripWakePhrase("Hey House", house), "wake phrase alone is not a command");
        equal(null, WakeHandover.stripWakePhrase("Hey House.", house), "wake phrase with punctuation alone is empty");
        equal(null, WakeHandover.stripWakePhrase("   ", house), "empty transcript");
        equal(null, WakeHandover.stripWakePhrase(null, house), "null transcript");
        equal("turn off the lights", WakeHandover.stripWakePhrase("hey hows, turn off the lights", house), "misheard wake phrase stripped");
        equal(null, WakeHandover.stripWakePhrase("hey hows", house), "misheard wake phrase alone is not delivered");
        equal("turn off the lights", WakeHandover.stripWakePhrase("turn off the lights", house),
            "trimmed feed delivers a transcript with the wake phrase dropped");
        equal("blah blah turn off the lights", WakeHandover.stripWakePhrase("blah blah turn off the lights", house),
            "trimmed feed delivers an unmatched transcript as it is");
        equal("a mouse turn off the lights", WakeHandover.stripWakePhrase("a mouse turn off the lights", house),
            "misheard wake name plus command is delivered as it is");
        equal(null, WakeHandover.stripWakePhrase("a mouse", house),
            "a transcript that is only a misheard wake phrase is never delivered");
        equal(null, WakeHandover.stripWakePhrase("turn off the lights", house, false),
            "untrimmed feed fails closed when the phrase is absent");
        equal("turn off the lights", WakeHandover.stripWakePhrase("hey house turn off the lights", house, false),
            "untrimmed feed still delivers a command after the phrase");
        equal("turn off the house lights", WakeHandover.stripWakePhrase("hey house turn off the house lights", house), "wake word inside command is kept");
        equal("house lights off", WakeHandover.stripWakePhrase("hey house house lights off", house), "kept word right after stripped phrase");
        equal("turn it off", WakeHandover.stripWakePhrase("hey house hey house turn it off", house), "repeated wake phrase stripped");

        WakeStore.WakeWord alias = word("Computer", false, "Wake up computer\nComputer please");
        equal("open the door", WakeHandover.stripWakePhrase("wake up computer open the door", alias), "configured alias stripped");
        equal("do it", WakeHandover.stripWakePhrase("computer please do it", alias), "second alias stripped");
        equal("do it", WakeHandover.stripWakePhrase("computer do it", alias), "exact main phrase stripped");
        equal(null, WakeHandover.stripWakePhrase("wake up computer", alias), "alias alone is empty");

        WakeStore.WakeWord prefixed = word("Computer", true, "");
        equal("do it", WakeHandover.stripWakePhrase("hey computer do it", prefixed), "natural prefix variant stripped");
        equal("do it", WakeHandover.stripWakePhrase("okay computer do it", prefixed), "second prefix variant stripped");
        equal("do it", WakeHandover.stripWakePhrase("hey uh computer do it", prefixed), "uh prefix variant stripped");
        equal("do it", WakeHandover.stripWakePhrase("ok computer do it", prefixed), "short prefix variant stripped");
        equal(null, WakeHandover.stripWakePhrase("hey computer", prefixed), "prefixed phrase alone is empty");

        equal("turn it on", WakeHandover.stripWakePhrase("turn it on", null), "no wake word config leaves transcript as command");
        equal("lights on", WakeHandover.stripWakePhrase("  lights on  ", house),
            "trimmed feed trims whitespace when the phrase is absent");
    }

    static void prompts() {
        WakeStore.WakeWord w = word("Hey House", true, "");
        w.prompt = "Turn on the kitchen light";
        equal("turn off the lights", WakeHandover.promptFor(w, "turn off the lights"), "spoken command wins over fixed prompt");
        equal("Turn on the kitchen light", WakeHandover.promptFor(w, null), "fixed prompt used when no command was spoken");
        equal("Turn on the kitchen light", WakeHandover.promptFor(w, "   "), "blank command uses fixed prompt");
        w.prompt = "   ";
        equal(null, WakeHandover.promptFor(w, null), "blank fixed prompt is absent");
        equal(null, WakeHandover.promptFor(null, null), "missing wake word has no prompt");
        equal(" do it ", WakeHandover.promptFor(null, " do it "), "command does not need a wake word");
    }

    static void endpoint() {
        WakeHandover.Endpoint idle = new WakeHandover.Endpoint(1000);
        equal(0, idle.update(false, 1000), "just started waits");
        equal(0, idle.update(false, 2500), "still inside idle wait");
        equal(0, idle.update(false, 3999), "one ms before idle give-up");
        equal(2, idle.update(false, 4000), "idle give-up after a few seconds");
        check(!idle.speechHeard(), "no speech heard");
        check(WakeHandover.Endpoint.isEnd(2) && "idle".equals(WakeHandover.Endpoint.name(2)), "idle endpoint naming");

        WakeHandover.Endpoint command = new WakeHandover.Endpoint(1000);
        equal(0, command.update(true, 1100), "speech starts");
        check(command.speechHeard(), "speech heard");
        equal(0, command.update(false, 2200), "short silence not ended");
        equal(0, command.update(true, 2300), "new speech resets silence");
        equal(0, command.update(false, 3000), "silence restarted");
        equal(0, command.update(false, 3499), "one ms before speech end");
        equal(1, command.update(false, 3500), "speech ends after silence");
        check("speech_end".equals(WakeHandover.Endpoint.name(1)), "speech end naming");

        WakeHandover.Endpoint lateSpeech = new WakeHandover.Endpoint(1000);
        equal(0, lateSpeech.update(false, 3000), "quiet before command");
        equal(0, lateSpeech.update(true, 3200), "command begins during wait");
        equal(0, lateSpeech.update(false, 4300), "silence after command");
        equal(1, lateSpeech.update(false, 4400), "command end wins over idle give-up once speech heard");

        WakeHandover.Endpoint capped = new WakeHandover.Endpoint(0);
        int state = 0;
        for (int t = 0; t <= 6000; t += 500) {
            state = capped.update(true, t);
            if (t < 6000) equal(0, state, "speech before hard cap " + t);
        }
        equal(3, capped.update(true, 6000), "hard cap ends long speech");
        check(WakeHandover.Endpoint.isEnd(3) && "hard_cap".equals(WakeHandover.Endpoint.name(3)), "hard cap naming");
    }
}
