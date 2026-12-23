package nl.fiechtor.agent;

// Pure-Java generator for the engine's per-start config files.
final class EngineFiles {
    static String modelsJson(String preset, String base, String model, String openCodeSession) {
        StringBuilder b = new StringBuilder();
        b.append("{\n  \"providers\": {\n    \"lab\": {\n");
        b.append("      \"baseUrl\": ").append(quote(base)).append(",\n");
        b.append("      \"api\": \"openai-completions\",\n");
        b.append("      \"apiKey\": \"$AGENT_LAB_KEY\",\n");
        b.append("      \"authHeader\": true,\n");
        if ("OpenCode Go".equals(preset) && openCodeSession != null && !openCodeSession.isEmpty())
            b.append("      \"headers\": {\"x-opencode-session\": ").append(quote(openCodeSession)).append("},\n");
        b.append("      \"models\": [{\"id\": ").append(quote(model)).append(", \"name\": ").append(quote(model)).append("}]\n");
        b.append("    }\n  }\n}");
        return b.toString();
    }
    static String settingsJson(String model, String thinking) {
        String level = Store.normalizeThinking(thinking);
        StringBuilder b = new StringBuilder();
        b.append("{\n");
        b.append("  \"defaultProvider\": \"lab\",\n");
        b.append("  \"defaultModel\": ").append(quote(model)).append(",\n");
        b.append("  \"defaultThinkingLevel\": ").append(quote(level)).append('\n');
        b.append("}");
        return b.toString();
    }
    private static String quote(String s) {
        if (s == null) s = "";
        StringBuilder b = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': b.append("\\\""); break;
                case '\\': b.append("\\\\"); break;
                case '\n': b.append("\\n"); break;
                case '\r': b.append("\\r"); break;
                case '\t': b.append("\\t"); break;
                case '\b': b.append("\\b"); break;
                case '\f': b.append("\\f"); break;
                default:
                    if (c < 0x20) b.append(String.format("\\u%04x", (int) c));
                    else b.append(c);
            }
        }
        return b.append('"').toString();
    }
}
