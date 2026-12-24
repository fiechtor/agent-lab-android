package nl.fiechtor.agent;

import java.util.*;

// Pure-Java text rules for voice mode: settings values, the instructions that teach the
// agent <speak>, spoken and chat forms of a reply, and the wording read aloud for
// confirmations and questions. Android speech engines sit behind VoiceIO.
final class Voice {
    static final String MODE_VOICE = "voice", MODE_TEXT = "text";
    static final String DEFAULT_LANGUAGE = "en-US";
    static final String SPOKEN_PREFIX = "[spoken] ";
    static final String[] LANGUAGES = {"en-US", "en-GB", "en-AU", "en-CA", "en-IN"};
    static final int CONFIRM_SPEECH_MAX = 240, ASK_SPEECH_MAX = 320;
    private static final int MAX_VOICE_NAME = 200;

    private Voice() {}

    static String normalizeMode(String value) {
        String mode = normalizeModeOrNull(value);
        return mode == null ? MODE_TEXT : mode;
    }

    // Null when no mode was supplied, so a profile default can apply.
    static String normalizeModeOrNull(String value) {
        if (value == null) return null;
        String lower = value.trim().toLowerCase(Locale.ROOT);
        if (MODE_VOICE.equals(lower)) return MODE_VOICE;
        if (MODE_TEXT.equals(lower)) return MODE_TEXT;
        return null;
    }

    static String normalizeLanguage(String value) {
        if (value == null) return DEFAULT_LANGUAGE;
        String trimmed = value.trim();
        for (String language : LANGUAGES) if (language.equalsIgnoreCase(trimmed)) return language;
        return DEFAULT_LANGUAGE;
    }

    static String normalizeVoiceName(String value) {
        if (value == null) return "";
        String trimmed = value.trim();
        return trimmed.length() <= MAX_VOICE_NAME ? trimmed : trimmed.substring(0, MAX_VOICE_NAME);
    }

    // Appended to every profile's system prompt at engine start. System prompts live in the
    // store, so the voice rules are combined when the engine is launched.
    static String engineSystemPrompt(String base) {
        String prompt = base == null ? "" : base.trim();
        String rules = "Messages that begin with \"" + SPOKEN_PREFIX + "\" were spoken aloud by the owner, so write the reply to be heard. "
            + "End a reply to a spoken message with a <speak> block of one or two short sentences: only that block is read aloud and captioned. "
            + "Tool calls and their results are never read aloud.";
        return prompt.isEmpty() ? rules : prompt + "\n\n" + rules;
    }

    static String enginePrompt(String text, boolean spoken) {
        String value = text == null ? "" : text;
        return spoken ? SPOKEN_PREFIX + value : value;
    }

    // What to read aloud and caption for one assistant reply. A <speak> block wins; without
    // one the first two sentences are read, with code blocks skipped.
    static String spokenText(String reply) {
        if (reply == null) return "";
        String block = speakBlock(reply);
        if (block != null) {
            String cleaned = firstSentences(cleanSpoken(block), 2);
            if (!cleaned.isEmpty()) return cleaned;
        }
        return firstSentences(stripCode(reply), 2);
    }

    // The reply as shown in the chat. The machine-facing <speak> block is hidden; if the reply
    // held nothing else, its spoken words are shown instead.
    static String chatText(String reply) {
        if (reply == null) return "";
        String without = SPEAK_BLOCK.matcher(reply).replaceAll(" ").trim();
        if (!without.isEmpty()) return without;
        return spokenText(reply);
    }

    static String speakBlock(String reply) {
        if (reply == null) return null;
        java.util.regex.Matcher m = SPEAK_BLOCK.matcher(reply);
        String last = null;
        while (m.find()) last = m.group(1);
        return last;
    }

    private static String cleanSpoken(String text) {
        if (text == null) return "";
        return text.replace('`', ' ').replaceAll("\\s+", " ").trim();
    }

    private static String stripCode(String text) {
        String withoutFences = FENCE.matcher(text).replaceAll(" ");
        withoutFences = withoutFences.replace('`', ' ');
        return withoutFences.replaceAll("\\s+", " ").trim();
    }

    // First count sentences of a plain-text reply. Punctuation inside URLs or decimals does not
    // end a sentence; a newline after text also ends one.
    static String firstSentences(String text, int count) {
        if (text == null || count <= 0) return "";
        String value = text.replaceAll("\\s+", " ").trim();
        if (value.isEmpty()) return "";
        StringBuilder out = new StringBuilder();
        int sentences = 0, start = 0;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            boolean end = false;
            if (c == '.' || c == '!' || c == '?') {
                int j = i + 1;
                while (j < value.length() && "\"')]}".indexOf(value.charAt(j)) >= 0) j++;
                boolean boundary = j >= value.length() || Character.isWhitespace(value.charAt(j));
                boolean decimal = c == '.' && i > 0 && i + 1 < value.length()
                    && Character.isDigit(value.charAt(i - 1)) && Character.isDigit(value.charAt(i + 1));
                boolean dotted = c == '.' && i > 0 && i + 1 < value.length()
                    && Character.isLetter(value.charAt(i - 1)) && Character.isLetter(value.charAt(i + 1));
                boolean abbreviation = c == '.' && isAbbreviation(value, i);
                if (boundary && !decimal && !dotted && !abbreviation) {
                    end = true;
                    i = j - 1;
                }
            }
            if (end) {
                String sentence = value.substring(start, i + 1).trim();
                if (!sentence.isEmpty()) {
                    if (out.length() > 0) out.append(' ');
                    out.append(sentence);
                    sentences++;
                    if (sentences >= count) break;
                }
                start = i + 1;
            }
        }
        if (sentences < count && start < value.length()) {
            String rest = value.substring(start).trim();
            if (!rest.isEmpty()) {
                if (out.length() > 0) out.append(' ');
                out.append(rest);
            }
        }
        return out.toString().trim();
    }

    private static boolean isAbbreviation(String value, int dot) {
        int start = dot;
        while (start > 0 && !Character.isWhitespace(value.charAt(start - 1))
            && "([{\"'".indexOf(value.charAt(start - 1)) < 0) start--;
        String token = value.substring(start, dot).toLowerCase(Locale.ROOT);
        if (token.equals("e.g") || token.equals("i.e") || token.equals("mr") || token.equals("mrs")
            || token.equals("ms") || token.equals("dr") || token.equals("vs") || token.equals("etc")
            || token.equals("st") || token.equals("fig") || token.equals("approx") || token.equals("no")) return true;
        return token.length() == 1 && Character.isLetter(token.charAt(0));
    }

    // Cuts long text at a word boundary for speech. The sheet still shows the full value.
    static String cutForSpeech(String text, int max) {
        if (text == null) return "";
        String value = text.replaceAll("\\s+", " ").trim();
        if (max <= 1) return "";
        if (value.length() <= max) return value;
        int limit = max - 1;
        if (limit > 0 && Character.isHighSurrogate(value.charAt(limit - 1))) limit--;
        int space = value.lastIndexOf(' ', limit);
        int cut = space > max / 2 ? space : limit;
        if (cut <= 0) cut = limit;
        String head = value.substring(0, cut).trim();
        return head + "…";
    }

    // The sentence read aloud for a confirmation, worded from the call that is waiting.
    // Arguments stay in the sheet; the spoken form cuts long values.
    static String confirmSpoken(String title, String tool, Map<String,String> displayArgs,
            boolean guarded, String guardReason) {
        StringBuilder b = new StringBuilder();
        if (guarded) {
            b.append("Command guard stopped ");
            b.append(tool == null || tool.isEmpty() ? "this call" : tool);
            if (guardReason != null && !guardReason.trim().isEmpty()) b.append(": ").append(guardReason.trim());
            b.append(". ");
        } else {
            String heading = title == null || title.trim().isEmpty()
                ? "Allow " + (tool == null || tool.isEmpty() ? "this call" : tool) + "?"
                : title.trim();
            b.append(heading).append(' ');
        }
        if (displayArgs != null && !displayArgs.isEmpty()) {
            boolean first = true;
            for (Map.Entry<String,String> e : displayArgs.entrySet()) {
                if (e.getKey() == null) continue;
                if (!first) b.append(", ");
                first = false;
                b.append(e.getKey()).append(' ');
                String value = e.getValue() == null ? "" : e.getValue().replaceAll("\\s+", " ").trim();
                b.append(value.isEmpty() ? "(empty)" : value);
            }
        }
        return cutForSpeech(b.toString(), CONFIRM_SPEECH_MAX);
    }

    static String askSpoken(String question, List<String> choices) {
        StringBuilder b = new StringBuilder(question == null ? "" : question.trim());
        if (choices != null && !choices.isEmpty()) {
            if (b.length() > 0) b.append(' ');
            b.append("Choices: ");
            for (int i = 0; i < choices.size(); i++) {
                if (i > 0) b.append(", ");
                b.append(choices.get(i));
            }
            b.append('.');
        }
        return cutForSpeech(b.toString(), ASK_SPEECH_MAX);
    }

    static String launchMode(String requestedMode, String profileDefault) {
        if (requestedMode != null && !requestedMode.trim().isEmpty()) return normalizeMode(requestedMode);
        return normalizeMode(profileDefault);
    }

    private static final java.util.regex.Pattern SPEAK_BLOCK =
        java.util.regex.Pattern.compile("(?is)<speak\\b[^>]*>(.*?)</speak\\s*>");
    private static final java.util.regex.Pattern FENCE =
        java.util.regex.Pattern.compile("(?s)```.*?```");
}
