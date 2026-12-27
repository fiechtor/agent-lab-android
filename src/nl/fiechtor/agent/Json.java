package nl.fiechtor.agent;

import java.util.*;

// Minimal JSON reader for the engine's session files. Objects become LinkedHashMap,
// arrays ArrayList, numbers Long or Double, plus String, Boolean and null.
final class Json {
    private final String text;
    private int pos;

    private Json(String text) { this.text = text == null ? "" : text; }

    static Object parse(String text) {
        Json reader = new Json(text);
        Object value = reader.value();
        reader.space();
        if (reader.pos < reader.text.length()) throw new IllegalArgumentException("Trailing data at " + reader.pos);
        return value;
    }

    @SuppressWarnings("unchecked")
    static Map<String,Object> object(String text) {
        Object value;
        try { value = parse(text); } catch (RuntimeException | StackOverflowError e) { return null; }
        return value instanceof Map ? (Map<String,Object>) value : null;
    }

    private RuntimeException error(String message) {
        return new IllegalArgumentException(message + " at " + pos);
    }

    private void space() {
        while (pos < text.length()) {
            char c = text.charAt(pos);
            if (c == ' ' || c == '\t' || c == '\n' || c == '\r') pos++;
            else break;
        }
    }

    private Object value() {
        space();
        if (pos >= text.length()) throw error("Unexpected end");
        char c = text.charAt(pos);
        if (c == '{') return objectValue();
        if (c == '[') return arrayValue();
        if (c == '"') return string();
        if (text.startsWith("true", pos)) { pos += 4; return Boolean.TRUE; }
        if (text.startsWith("false", pos)) { pos += 5; return Boolean.FALSE; }
        if (text.startsWith("null", pos)) { pos += 4; return null; }
        return number();
    }

    private Map<String,Object> objectValue() {
        LinkedHashMap<String,Object> map = new LinkedHashMap<>();
        pos++;
        space();
        if (pos < text.length() && text.charAt(pos) == '}') { pos++; return map; }
        while (true) {
            space();
            if (pos >= text.length() || text.charAt(pos) != '"') throw error("Expected a key");
            String key = string();
            space();
            if (pos >= text.length() || text.charAt(pos) != ':') throw error("Expected ':'");
            pos++;
            map.put(key, value());
            space();
            if (pos >= text.length()) throw error("Unterminated object");
            char c = text.charAt(pos++);
            if (c == '}') return map;
            if (c != ',') throw error("Expected ',' or '}'");
        }
    }

    private List<Object> arrayValue() {
        ArrayList<Object> list = new ArrayList<>();
        pos++;
        space();
        if (pos < text.length() && text.charAt(pos) == ']') { pos++; return list; }
        while (true) {
            list.add(value());
            space();
            if (pos >= text.length()) throw error("Unterminated array");
            char c = text.charAt(pos++);
            if (c == ']') return list;
            if (c != ',') throw error("Expected ',' or ']'");
        }
    }

    private String string() {
        StringBuilder out = new StringBuilder();
        pos++;
        while (pos < text.length()) {
            char c = text.charAt(pos++);
            if (c == '"') return out.toString();
            if (c != '\\') { out.append(c); continue; }
            if (pos >= text.length()) break;
            char e = text.charAt(pos++);
            switch (e) {
                case '"': out.append('"'); break;
                case '\\': out.append('\\'); break;
                case '/': out.append('/'); break;
                case 'b': out.append('\b'); break;
                case 'f': out.append('\f'); break;
                case 'n': out.append('\n'); break;
                case 'r': out.append('\r'); break;
                case 't': out.append('\t'); break;
                case 'u':
                    if (pos + 4 > text.length()) throw error("Bad unicode escape");
                    try { out.append((char) Integer.parseInt(text.substring(pos, pos + 4), 16)); }
                    catch (NumberFormatException ex) { throw error("Bad unicode escape"); }
                    pos += 4;
                    break;
                default: throw error("Bad escape");
            }
        }
        throw error("Unterminated string");
    }

    private Object number() {
        int start = pos;
        while (pos < text.length() && "+-0123456789.eE".indexOf(text.charAt(pos)) >= 0) pos++;
        String raw = text.substring(start, pos);
        if (raw.isEmpty()) throw error("Unexpected character");
        if (raw.indexOf('.') < 0 && raw.indexOf('e') < 0 && raw.indexOf('E') < 0) {
            try { return Long.valueOf(raw); } catch (NumberFormatException ignored) {}
        }
        try { return Double.valueOf(raw); } catch (NumberFormatException e) { throw error("Bad number"); }
    }
}
