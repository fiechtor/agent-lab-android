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

    // The command after a leading wake phrase. The wake phrase may be absent (the whole
    // transcript is the command) or misheard (a close leading match is removed). An empty
    // or wake-phrase-only transcript is never delivered.
    static String stripWakePhrase(String transcript, WakeStore.WakeWord word) {
        List<Token> tokens = tokens(transcript);
        if (tokens.isEmpty()) return null;
        List<String[]> patterns = patterns(word);
        int pos = 0;
        boolean stripped = false;
        while (pos < tokens.size()) {
            boolean found = false;
            for (String[] pattern : patterns) {
                if (exactAt(tokens, pos, pattern)) {
                    pos += pattern.length;
                    stripped = true;
                    found = true;
                    break;
                }
            }
            if (!found) break;
        }
        if (!stripped && pos == 0) {
            for (String[] pattern : patterns) {
                if (fuzzyAt(tokens, 0, pattern)) {
                    pos = pattern.length;
                    stripped = true;
                    break;
                }
            }
        }
        if (pos >= tokens.size()) return null;
        String command = transcript.substring(tokens.get(pos).start).trim();
        return command.isEmpty() ? null : command;
    }

    // A spoken command wins over the wake word's optional fixed prompt.
    static String promptFor(WakeStore.WakeWord word, String command) {
        if (command != null && !command.trim().isEmpty()) return command;
        if (word != null && word.prompt != null && !word.prompt.trim().isEmpty()) return word.prompt;
        return null;
    }
}
