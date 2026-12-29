package nl.fiechtor.agent;

import java.text.Normalizer;
import java.util.*;

// Pure-Java text rules for on-device speech: splitting a reply into sentences so the
// first sound comes early, and turning the phonemizer's UTF-8 lines into codepoints.
final class SpeechText {
    private SpeechText() {}

    static List<String> sentences(String text) {
        ArrayList<String> out = new ArrayList<>();
        if (text == null) return out;
        String value = text.replaceAll("\\s+", " ").trim();
        if (value.isEmpty()) return out;
        int start = 0;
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
                if (boundary && !decimal && !dotted && !abbreviation) { end = true; i = j - 1; }
            }
            if (end) {
                String sentence = value.substring(start, i + 1).trim();
                if (!sentence.isEmpty()) out.add(sentence);
                start = i + 1;
            }
        }
        if (start < value.length()) {
            String rest = value.substring(start).trim();
            if (!rest.isEmpty()) out.add(rest);
        }
        return out;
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

    // One phonemizer output line as NFD codepoints, as piper-phonemize hands them to VITS.
    static int[] phonemeCodepoints(String line) {
        String value = line == null ? "" : line;
        String normalized = Normalizer.normalize(value, Normalizer.Form.NFD);
        int count = normalized.codePointCount(0, normalized.length());
        int[] out = new int[count];
        int index = 0;
        for (int i = 0; i < normalized.length(); ) {
            int cp = normalized.codePointAt(i);
            out[index++] = cp;
            i += Character.charCount(cp);
        }
        return out;
    }

    static List<String> phonemeLines(String stdout) {
        ArrayList<String> out = new ArrayList<>();
        if (stdout == null) return out;
        for (String raw : stdout.split("\n")) {
            String line = raw.endsWith("\r") ? raw.substring(0, raw.length() - 1) : raw;
            if (!line.isEmpty()) out.add(line);
        }
        return out;
    }
}
