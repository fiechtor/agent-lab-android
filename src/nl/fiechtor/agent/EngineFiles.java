package nl.fiechtor.agent;

import java.util.*;

// Pure-Java generator for the engine's per-start config files.
final class EngineFiles {
    // Custom (OpenAI-compatible) providers only. A built-in provider uses the engine's own catalog.
    static String modelsJson(String preset, String base, String model, String openCodeSession, String thinking) {
        StringBuilder b = new StringBuilder();
        b.append("{\n  \"providers\": {\n    \"lab\": {\n");
        b.append("      \"baseUrl\": ").append(quote(base)).append(",\n");
        b.append("      \"api\": \"openai-completions\",\n");
        b.append("      \"apiKey\": \"$AGENT_LAB_KEY\",\n");
        b.append("      \"authHeader\": true,\n");
        if (openCodeSession != null && !openCodeSession.isEmpty())
            b.append("      \"headers\": {\"x-opencode-session\": ").append(quote(openCodeSession)).append("},\n");
        b.append("      \"models\": [{\"id\": ").append(quote(model)).append(", \"name\": ").append(quote(model));
        // Thinking off sends the provider's off value explicitly ("none"), including on Custom
        // endpoints; the map keeps xhigh and max from being clamped to high.
        b.append(", \"reasoning\": true, \"thinkingLevelMap\": {\"off\": \"none\", \"xhigh\": \"xhigh\", \"max\": \"max\"}");
        b.append("}]\n");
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
    // Engine tool filter flags. Without an mcp__ entry, --tools leaves MCP tools reachable,
    // so a profile without MCP must also pass --no-mcp.
    static List<String> toolArgs(Collection<String> tools, boolean mcp) {
        ArrayList<String> out = new ArrayList<>();
        LinkedHashSet<String> names = new LinkedHashSet<>();
        if (tools != null) for (String name : tools) if (name != null && !name.isEmpty()) names.add(name);
        if (names.isEmpty()) out.add("--no-tools");
        else {
            out.add("--tools");
            StringBuilder b = new StringBuilder();
            for (String name : names) { if (b.length() > 0) b.append(','); b.append(name); }
            out.add(b.toString());
        }
        if (!mcp) out.add("--no-mcp");
        return out;
    }
    // A skill is loaded by reading its file, so a session with skills has the read tool even without
    // the grant. The app then lets it open the session's skill copies and nothing else.
    static List<String> sessionTools(List<String> tools, Collection<String> skillPaths) {
        ArrayList<String> out = new ArrayList<>(tools);
        if (!skillPaths.isEmpty() && !out.contains("read")) out.add("read");
        return out;
    }
    static String skillReadNote(List<String> tools, Collection<String> skillPaths) {
        return skillPaths.isEmpty() || tools.contains("read") ? ""
            : "\n\nYou have the read tool only to load your skill files; it opens nothing else.";
    }
    // Profile skills, extensions and todo are user code. A restricted no-session engine
    // (a locked-phone wake command) starts without them; built-in gate/ask/session assets stay.
    static boolean profileAssetsAllowed(boolean noSession) {
        return !noSession;
    }
    static boolean todoAllowed(Collection<String> tools, boolean noSession) {
        return profileAssetsAllowed(noSession) && tools != null && tools.contains("todo");
    }
    static List<String> skillArgs(boolean noSession, Collection<String> paths) {
        ArrayList<String> out = new ArrayList<>();
        if (!profileAssetsAllowed(noSession) || paths == null) return out;
        for (String path : paths) if (path != null && !path.isEmpty()) {
            out.add("--skill");
            out.add(path);
        }
        return out;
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
