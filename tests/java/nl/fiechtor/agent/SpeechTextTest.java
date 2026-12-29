package nl.fiechtor.agent;

import java.util.*;

public class SpeechTextTest {
    static int checks = 0;
    static void check(boolean ok, String message) {
        checks++;
        if (!ok) throw new AssertionError(message);
    }
    static void equal(Object expected, Object actual, String message) {
        check(expected == null ? actual == null : expected.equals(actual), message + " (expected " + expected + ", got " + actual + ")");
    }

    public static void main(String[] args) {
        sentences();
        phonemes();
        System.out.println("SpeechTextTest: " + checks + " checks passed.");
    }

    static void sentences() {
        equal(Arrays.asList("One.", "Two!", "Three?"), SpeechText.sentences("One. Two! Three?"), "splits sentences");
        equal(Arrays.asList("Hello there"), SpeechText.sentences("  Hello\n\nthere  "), "collapses whitespace and keeps the end");
        equal(Arrays.asList("Wait; listen, then act."), SpeechText.sentences("Wait; listen, then act."), "semicolon and comma stay in the sentence");
        equal(Arrays.asList("Version 1.2 is out.", "Next one."), SpeechText.sentences("Version 1.2 is out. Next one."), "decimal is not a boundary");
        equal(Arrays.asList("See example.com today.", "Next."), SpeechText.sentences("See example.com today. Next."), "dotted host is not a boundary");
        equal(Arrays.asList("Mr. Smith lives here.", "He left."), SpeechText.sentences("Mr. Smith lives here. He left."), "abbreviation is not a boundary");
        equal(Arrays.asList("He said \"Hi.\"", "She left."), SpeechText.sentences("He said \"Hi.\" She left."), "quoted punctuation ends a sentence");
        check(SpeechText.sentences(null).isEmpty(), "null text");
        check(SpeechText.sentences("   ").isEmpty(), "blank text");
    }

    static void phonemes() {
        // ç is one precomposed codepoint on input and c + combining cedilla after NFD.
        int[] cps = SpeechText.phonemeCodepoints("ç");
        equal(2, cps.length, "cedilla decomposes");
        equal((int) 'c', cps[0], "base letter");
        equal(0x0327, cps[1], "combining mark");
        int[] astral = SpeechText.phonemeCodepoints("a\uD83D\uDE00b");
        equal(3, astral.length, "surrogate pair is one codepoint");
        equal(0x1F600, astral[1], "astral codepoint");
        equal(Arrays.asList("aɪ", "tˈɜːnd"), SpeechText.phonemeLines("aɪ\r\ntˈɜːnd\n\n"), "phoneme lines drop CR and blanks");
        check(SpeechText.phonemeLines(null).isEmpty(), "no lines from null");
    }
}
