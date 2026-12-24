package nl.fiechtor.agent;

import java.util.*;

// Pure-Java interpretation of a spoken answer to a confirmation or a choice question.
final class VoiceCommands {
    enum Answer { ALLOW, DENY, OTHER }

    private static final Set<String> ALLOW = new HashSet<>(Arrays.asList(
        "yes", "yeah", "yep", "sure", "ok", "okay", "goahead", "doit", "allow"));
    private static final Set<String> DENY = new HashSet<>(Arrays.asList("no", "deny"));

    private VoiceCommands() {}

    // Only a whole-answer agreement or refusal counts. Anything else leaves the call waiting.
    static Answer classify(String heard) {
        String phrase = normalize(heard);
        if (ALLOW.contains(phrase)) return Answer.ALLOW;
        if (DENY.contains(phrase)) return Answer.DENY;
        return Answer.OTHER;
    }

    // The matching choice as written, or null when the answer is free text or ambiguous.
    static String matchingChoice(String heard, List<String> choices) {
        String phrase = normalize(heard);
        if (phrase.isEmpty() || choices == null) return null;
        String match = null;
        for (String choice : choices) {
            if (choice != null && normalize(choice).equals(phrase)) {
                if (match != null) return null;
                match = choice;
            }
        }
        return match;
    }

    static String normalize(String value) {
        if (value == null) return "";
        String lower = value.toLowerCase(Locale.ROOT);
        StringBuilder b = new StringBuilder(lower.length());
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            if (Character.isLetterOrDigit(c)) b.append(c);
        }
        return b.toString();
    }
}
