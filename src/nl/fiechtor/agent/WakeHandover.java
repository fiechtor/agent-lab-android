package nl.fiechtor.agent;

import java.util.*;

// One-breath hand-over rules: audio endpoint timing, stripping the wake phrase from a
// transcript, and choosing a fixed prompt only when no command was spoken.
final class WakeHandover {
    static final int END_SILENCE_MS = 1200, IDLE_WAIT_MS = 3000, HARD_CAP_MS = 6000;

    private static final int NONE = 0, SPEECH_ENDED = 1, IDLE = 2, HARD_CAP = 3;

    private WakeHandover() {}

    // Times live audio after wake detection. Speech end wins once speech was heard;
    // without speech the stream waits a few seconds for a command, then gives up.
    static final class Endpoint {
        final long startedAt;
        long lastSpeechAt = -1;
        boolean speech;

        Endpoint(long startedAt) { this.startedAt = startedAt; }

        int update(boolean frameSpeech, long now) {
            if (now - startedAt >= HARD_CAP_MS) return HARD_CAP;
            if (frameSpeech) {
                speech = true;
                lastSpeechAt = now;
                return NONE;
            }
            if (speech) return now - lastSpeechAt >= END_SILENCE_MS ? SPEECH_ENDED : NONE;
            return now - startedAt >= IDLE_WAIT_MS ? IDLE : NONE;
        }

        boolean speechHeard() { return speech; }
        static boolean isEnd(int state) { return state == SPEECH_ENDED || state == IDLE || state == HARD_CAP; }
        static String name(int state) {
            return state == SPEECH_ENDED ? "speech_end" : state == IDLE ? "idle" : state == HARD_CAP ? "hard_cap" : "listening";
        }
    }

    private static final class Token {
        final String text;
        final int start;
        Token(String text, int start) { this.text = text; this.start = start; }
    }

    private static List<Token> tokens(String text) {
        ArrayList<Token> out = new ArrayList<>();
        if (text == null) return out;
        int i = 0, n = text.length();
        while (i < n) {
            char c = text.charAt(i);
            if (Character.isLetterOrDigit(c) || c == '\'' || c == '-') {
                int start = i;
                while (i < n) {
                    char d = text.charAt(i);
                    if (!(Character.isLetterOrDigit(d) || d == '\'' || d == '-')) break;
                    i++;
                }
                String raw = text.substring(start, i).toLowerCase(Locale.ROOT);
                String normalized = KeywordPhrases.normalize(raw);
                if (!normalized.isEmpty()) out.add(new Token(normalized, start));
            } else i++;
        }
        return out;
    }

    private static List<String[]> patterns(WakeStore.WakeWord word) {
        ArrayList<String[]> out = new ArrayList<>();
        if (word == null) return out;
        LinkedHashSet<String> phrases = new LinkedHashSet<>();
        try {
            for (String p : KeywordPhrases.expand(word.phrase, word.variants, word.aliases)) {
                String n = KeywordPhrases.normalize(p);
                if (!n.isEmpty()) phrases.add(n);
            }
        } catch (IllegalArgumentException ignored) {}
        String base = KeywordPhrases.normalize(word.phrase == null ? "" : word.phrase);
        if (!base.isEmpty()) phrases.add(base);
        for (String phrase : phrases) {
            String[] parts = phrase.split(" ");
            if (parts.length > 0) out.add(parts);
        }
        Collections.sort(out, new Comparator<String[]>() {
            public int compare(String[] a, String[] b) {
                int byLength = b.length - a.length;
                if (byLength != 0) return byLength;
                return String.join(" ", b).length() - String.join(" ", a).length();
            }
        });
        return out;
    }

    private static int charEdits(String a, String b) {
        int[] prev = new int[b.length() + 1], cur = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) prev[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            cur[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                cur[j] = Math.min(Math.min(cur[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost);
            }
            int[] swap = prev; prev = cur; cur = swap;
        }
        return prev[b.length()];
    }

    private static boolean exactAt(List<Token> tokens, int pos, String[] pattern) {
        if (pos + pattern.length > tokens.size()) return false;
        for (int i = 0; i < pattern.length; i++)
            if (!pattern[i].equals(tokens.get(pos + i).text)) return false;
        return true;
    }

    private static boolean fuzzyAt(List<Token> tokens, int pos, String[] pattern) {
        if (pattern.length > tokens.size() - pos) return false;
        StringBuilder heard = new StringBuilder();
        for (int i = 0; i < pattern.length; i++) {
            if (i > 0) heard.append(' ');
            heard.append(tokens.get(pos + i).text);
        }
        String expected = String.join(" ", pattern);
        int limit = Math.max(1, expected.length() / 4);
        return charEdits(heard.toString(), expected) <= limit;
    }

    private static int matchLength(List<Token> tokens, int pos, List<String[]> patterns, boolean fuzzy) {
        for (String[] pattern : patterns) {
            if (fuzzy ? fuzzyAt(tokens, pos, pattern) : exactAt(tokens, pos, pattern)) return pattern.length;
        }
        return -1;
    }

    private static int firstMatch(List<Token> tokens, List<String[]> patterns, boolean fuzzy) {
        for (int pos = 0; pos < tokens.size(); pos++) {
            int len = matchLength(tokens, pos, patterns, fuzzy);
            if (len > 0) return pos + len;
        }
        return -1;
    }

    // The command after a wake phrase. If leading words precede an exact phrase, everything
    // up to and including the phrase is dropped. Repeated phrases (including fuzzy repeats)
    // are stripped so a phrase-only transcript is never delivered.
    static String stripWakePhrase(String transcript, WakeStore.WakeWord word) {
        return stripWakePhrase(transcript, word, true);
    }

    // When the recognizer feed started at the wake phrase (timestamps known), a transcript
    // without a phrase is delivered as-is unless it is only a misheard phrase. When more
    // history was fed (start unknown), an absent phrase fails closed so leading audio cannot
    // be delivered.
    static String stripWakePhrase(String transcript, WakeStore.WakeWord word, boolean trimmedToWakeStart) {
        List<Token> tokens = tokens(transcript);
        if (tokens.isEmpty()) return null;
        List<String[]> patterns = patterns(word);
        if (patterns.isEmpty()) {
            String text = transcript == null ? "" : transcript.trim();
            return text.isEmpty() ? null : text;
        }
        int pos = firstMatch(tokens, patterns, false);
        if (pos < 0) pos = firstMatch(tokens, patterns, true);
        if (pos < 0) {
            if (!trimmedToWakeStart) return null;
            if (onlyMisheardPhrase(tokens, patterns)) return null;
            String text = transcript == null ? "" : transcript.trim();
            return text.isEmpty() ? null : text;
        }
        while (pos < tokens.size()) {
            int len = matchLength(tokens, pos, patterns, false);
            if (len < 0) len = matchLength(tokens, pos, patterns, true);
            if (len < 0) break;
            pos += len;
        }
        if (pos >= tokens.size()) return null;
        String command = transcript.substring(tokens.get(pos).start).trim();
        return command.isEmpty() ? null : command;
    }

    // A short transcript wholly close to the wake phrase is a misheard wake phrase with no
    // command, not a command to deliver.
    private static boolean onlyMisheardPhrase(List<Token> tokens, List<String[]> patterns) {
        StringBuilder heardBuilder = new StringBuilder();
        for (Token token : tokens) {
            if (heardBuilder.length() > 0) heardBuilder.append(' ');
            heardBuilder.append(token.text);
        }
        String heard = heardBuilder.toString();
        for (String[] pattern : patterns) {
            if (tokens.size() > pattern.length + 1) continue;
            String expected = String.join(" ", pattern);
            int limit = Math.max(2, expected.length() / 2);
            if (charEdits(heard, expected) <= limit) return true;
        }
        return false;
    }

    // A spoken command wins over the wake word's optional fixed prompt.
    static String promptFor(WakeStore.WakeWord word, String command) {
        if (command != null && !command.trim().isEmpty()) return command;
        if (word != null && word.prompt != null && !word.prompt.trim().isEmpty()) return word.prompt;
        return null;
    }
}
