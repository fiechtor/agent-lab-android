package nl.fiechtor.agent;

import java.math.BigDecimal;
import java.util.*;

// Pure-Java tool catalog, gate decision and exact rule matching.
final class Grants {
    static final String GATE_TAG = "agentlab-gate:v1";
    static final String GATE_READY = "agentlab-gate:ready";
    static final String ASK_TAG = "agentlab-ask:v1";
    static final String SESSIONS_TAG = "agentlab-sessions:v1";
    static final String ALLOW = "allow", ASK = "ask", BLOCK = "block";
    static final String BASH = "bash";

    static final class Tool {
        final String name, area, description;
        final boolean write, grantedByDefault;
        private final String defaultGrant;
        Tool(String name, String area, String description, boolean write) {
            this(name, area, description, write, write ? Store.GRANT_ASK : Store.GRANT_ALLOW, true);
        }
        // Some tools default to Allow even though they change something, as the spec says.
        Tool(String name, String area, String description, boolean write, String defaultGrant) {
            this(name, area, description, write, defaultGrant, true);
        }
        // A new high-trust tool is off until granted, while its chosen default level stays Ask.
        Tool(String name, String area, String description, boolean write, String defaultGrant, boolean grantedByDefault) {
            this.name = name; this.area = area; this.description = description; this.write = write;
            this.defaultGrant = defaultGrant; this.grantedByDefault = grantedByDefault;
        }
        String defaultLevel() { return defaultGrant; }
    }

    // The engine's own tools; CATALOG adds the phone tools to them.
    private static final Tool[] ENGINE = {
        new Tool("read", "Workspace files", "Read a file in the workspace", false),
        new Tool("grep", "Workspace files", "Search files in the workspace", false),
        new Tool("find", "Workspace files", "Find files by name in the workspace", false),
        new Tool("ls", "Workspace files", "List workspace folders", false),
        new Tool("write", "Workspace files", "Create or overwrite a file", true),
        new Tool("edit", "Workspace files", "Change a file in place", true),
        new Tool(BASH, "Shell", "Run shell commands on the phone; fully trusted", true, Store.GRANT_ASK, false),
        new Tool("ask", "Asking", "Ask you a question and wait for the answer", false),
        new Tool("todo", "Todo list", "Keep the session's task list", true, Store.GRANT_ALLOW),
        new Tool("search_sessions", "Sessions", "Search this profile's other sessions", false),
        new Tool("read_session", "Sessions", "Read one of this profile's sessions, a part at a time", false)
    };

    static final Tool[] CATALOG = catalog();

    private static Tool[] catalog() {
        ArrayList<Tool> out = new ArrayList<>(Arrays.asList(ENGINE));
        for (PhoneTools.Tool t : PhoneTools.CATALOG)
            out.add(new Tool(t.name, t.area, t.description, t.write, PhoneTools.defaultLevel(t), false));
        return out.toArray(new Tool[0]);
    }

    static Tool tool(String name) {
        if (name == null) return null;
        for (Tool t : CATALOG) if (t.name.equals(name)) return t;
        return null;
    }

    static boolean toolExists(String name) { return tool(name) != null; }

    static List<String> areas() {
        LinkedHashSet<String> seen = new LinkedHashSet<>();
        for (Tool t : CATALOG) seen.add(t.area);
        return new ArrayList<>(seen);
    }

    static List<Tool> areaTools(String area, Boolean write) {
        ArrayList<Tool> out = new ArrayList<>();
        for (Tool t : CATALOG) if (t.area.equals(area) && (write == null || t.write == write)) out.add(t);
        return out;
    }

    static LinkedHashMap<String,String> defaultGrants() {
        LinkedHashMap<String,String> out = new LinkedHashMap<>();
        // Phone tools and bash have grantedByDefault=false: the owner switches those on.
        for (Tool t : CATALOG) if (t.grantedByDefault) out.put(t.name, t.defaultLevel());
        return out;
    }

    static List<String> grantedTools(Store.Profile p) {
        ArrayList<String> out = new ArrayList<>();
        if (p == null) return out;
        for (Tool t : CATALOG) {
            String level = p.grants.get(t.name);
            if (Store.GRANT_ASK.equals(level) || Store.GRANT_ALLOW.equals(level)) out.add(t.name);
        }
        // MCP tools come and go with the servers; the store only keeps grants that still stand.
        TreeSet<String> mcp = new TreeSet<>();
        for (String name : p.grants.keySet()) if (name.startsWith(McpServers.PREFIX)) mcp.add(name);
        out.addAll(mcp);
        // Only the built-in Builder holds its own tools; they are built in, not granted.
        if (Builder.isBuiltin(p)) for (String tool : Builder.tools()) if (!out.contains(tool)) out.add(tool);
        return out;
    }

    static LinkedHashMap<String,String> canonicalArgs(Map<?,?> args) {
        LinkedHashMap<String,String> out = new LinkedHashMap<>();
        if (args == null) return out;
        TreeMap<String,Object> sorted = new TreeMap<>();
        for (Map.Entry<?,?> e : args.entrySet()) sorted.put(String.valueOf(e.getKey()), e.getValue());
        for (Map.Entry<String,Object> e : sorted.entrySet()) out.put(e.getKey(), canonical(e.getValue()));
        return out;
    }

    static String canonical(Object value) {
        StringBuilder b = new StringBuilder();
        writeCanonical(b, value);
        return b.toString();
    }

    // The value the phone tool will see, chosen so its String.valueOf matches the sheet.
    static Object normalizedArg(Object value) {
        if (value == null) return null;
        if (value instanceof CharSequence || value instanceof Character) return value.toString();
        if (value instanceof Boolean) return value;
        if (value instanceof Number) {
            Number n = (Number) value;
            if (n instanceof BigDecimal) {
                BigDecimal d = ((BigDecimal) n).stripTrailingZeros();
                if (d.scale() <= 0) {
                    try { return d.toBigIntegerExact(); } catch (ArithmeticException ignored) {}
                }
                return n.toString().equals(canonical(value)) ? n : canonical(value);
            }
            if (n instanceof Double || n instanceof Float) {
                double d = n.doubleValue();
                if (Double.isNaN(d) || Double.isInfinite(d)) return canonical(value);
                if (d == Math.rint(d) && Math.abs(d) < 1e15) return (long) d;
                return n.toString().equals(canonical(value)) ? n : canonical(value);
            }
            return n;
        }
        // Objects and arrays reach droid-mcp through String.valueOf; pass the same text shown.
        return canonical(value);
    }

    private static void writeCanonical(StringBuilder b, Object value) {
        if (value == null) { b.append("null"); return; }
        if (value instanceof CharSequence || value instanceof Character) { quote(b, value.toString()); return; }
        if (value instanceof Boolean) { b.append(value.toString()); return; }
        if (value instanceof Number) {
            Number n = (Number) value;
            if (n instanceof BigDecimal) b.append(((BigDecimal) n).stripTrailingZeros().toPlainString());
            else if (n instanceof Double || n instanceof Float) {
                double d = n.doubleValue();
                if (Double.isNaN(d) || Double.isInfinite(d)) quote(b, n.toString());
                else if (d == Math.rint(d) && Math.abs(d) < 1e15) b.append((long) d);
                else b.append(BigDecimal.valueOf(d).stripTrailingZeros().toPlainString());
            } else b.append(n.toString());
            return;
        }
        if (value instanceof Map) {
            Map<?,?> map = (Map<?,?>) value;
            TreeMap<String,Object> sorted = new TreeMap<>();
            for (Map.Entry<?,?> e : map.entrySet()) sorted.put(String.valueOf(e.getKey()), e.getValue());
            b.append('{');
            boolean first = true;
            for (Map.Entry<String,Object> e : sorted.entrySet()) {
                if (!first) b.append(',');
                first = false;
                quote(b, e.getKey()); b.append(':'); writeCanonical(b, e.getValue());
            }
            b.append('}');
            return;
        }
        if (value instanceof Iterable) {
            b.append('[');
            boolean first = true;
            for (Object o : (Iterable<?>) value) {
                if (!first) b.append(',');
                first = false;
                writeCanonical(b, o);
            }
            b.append(']');
            return;
        }
        if (value.getClass().isArray()) {
            b.append('[');
            int n = java.lang.reflect.Array.getLength(value);
            for (int i = 0; i < n; i++) {
                if (i > 0) b.append(',');
                writeCanonical(b, java.lang.reflect.Array.get(value, i));
            }
            b.append(']');
            return;
        }
        quote(b, String.valueOf(value));
    }

    static void quote(StringBuilder b, String s) {
        b.append('"');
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
        b.append('"');
    }

    // The exact string a quoted canonical argument stands for; paths use this.
    static String decode(String canonical) {
        if (canonical == null) return "";
        if (canonical.length() >= 2 && canonical.charAt(0) == '"' && canonical.charAt(canonical.length() - 1) == '"') {
            StringBuilder b = new StringBuilder();
            for (int i = 1; i < canonical.length() - 1; i++) {
                char c = canonical.charAt(i);
                if (c != '\\') { b.append(c); continue; }
                if (++i >= canonical.length() - 1) break;
                char e = canonical.charAt(i);
                switch (e) {
                    case 'n': b.append('\n'); break;
                    case 'r': b.append('\r'); break;
                    case 't': b.append('\t'); break;
                    case 'b': b.append('\b'); break;
                    case 'f': b.append('\f'); break;
                    case 'u':
                        if (i + 4 < canonical.length() - 1) {
                            try {
                                b.append((char) Integer.parseInt(canonical.substring(i + 1, i + 5), 16));
                                i += 4;
                            } catch (NumberFormatException ex) { b.append("\\u"); }
                        } else b.append("\\u");
                        break;
                    default: b.append(e);
                }
            }
            return b.toString();
        }
        return canonical;
    }

    // What the confirmation sheet shows: decoded, with control and bidi characters removed.
    static String display(String canonical) {
        String text = decode(canonical);
        StringBuilder b = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (unsafeDisplayChar(c)) continue;
            b.append(c);
        }
        return b.toString();
    }

    private static boolean unsafeDisplayChar(char c) {
        if (Character.isISOControl(c)) return true;
        if (c == '\u061C' || c == '\u200E' || c == '\u200F') return true;
        if (c >= '\u202A' && c <= '\u202E') return true;
        if (c >= '\u2066' && c <= '\u2069') return true;
        return c == '\u2028' || c == '\u2029';
    }

    static final int SHEET_MAX_CHARS = 4000;
    static String clipForSheet(String shown) {
        if (shown == null) return "";
        if (shown.length() <= SHEET_MAX_CHARS) return shown;
        int end = SHEET_MAX_CHARS;
        if (end > 0 && Character.isHighSurrogate(shown.charAt(end - 1))) end--;
        return shown.substring(0, end) + "\n[cut off after " + end + " characters; " + shown.length() + " in all]";
    }

    static boolean ruleMatches(Store.Rule rule, String tool, Map<String,String> args) {
        if (rule == null || tool == null || args == null || !tool.equals(rule.tool)) return false;
        for (Map.Entry<String,String> e : rule.args.entrySet()) {
            if (!args.containsKey(e.getKey())) return false;
            String value = args.get(e.getKey());
            if (value == null ? e.getValue() != null : !value.equals(e.getValue())) return false;
        }
        return !rule.args.isEmpty();
    }

    // Parses the gate's optional guard claim. Absent means unguarded; a malformed claim is an
    // error so the caller refuses the call instead of silently auto-allowing it.
    static String[] guardFields(boolean claimed, Object guard) {
        if (!claimed) return null;
        if (!(guard instanceof Map)) throw new IllegalArgumentException("Malformed guard.");
        Map<?,?> map = (Map<?,?>) guard;
        Object ruleId = map.get("ruleId"), reason = map.get("reason");
        if (!(ruleId instanceof String) || !(reason instanceof String))
            throw new IllegalArgumentException("Malformed guard.");
        return new String[]{(String) ruleId, (String) reason};
    }

    static final class Decision {
        final String action, reason;
        Decision(String action, String reason) { this.action = action; this.reason = reason; }
    }

    static Decision check(Store.Profile profile, String tool, Map<String,String> args, Set<String> sessionAllowed) {
        if (profile == null) return new Decision(BLOCK, "No agent profile is active.");
        if (tool == null || tool.isEmpty()) return new Decision(BLOCK, "The tool name is missing.");
        if (Builder.isTool(tool)) {
            if (Builder.isBuiltin(profile)) return new Decision(ALLOW, null);
            return new Decision(BLOCK, "The Builder's own tools are built in and cannot be granted to another profile.");
        }
        String grant = profile.grants.get(tool);
        if (grant == null) return new Decision(BLOCK, "This profile is not granted the " + tool + " tool.");
        if (Store.GRANT_ALLOW.equals(grant)) return new Decision(ALLOW, null);
        if (sessionAllowed != null && sessionAllowed.contains(tool)) return new Decision(ALLOW, null);
        for (Store.Rule rule : profile.rules) if (ruleMatches(rule, tool, args)) return new Decision(ALLOW, null);
        return new Decision(ASK, null);
    }

    static String ruleSentence(Store.Rule rule) {
        StringBuilder b = new StringBuilder("Runs without asking when ");
        boolean first = true;
        for (Map.Entry<String,String> e : rule.args.entrySet()) {
            if (!first) b.append(" and ");
            first = false;
            b.append(e.getKey()).append(" is “").append(shortValue(display(e.getValue()))).append("”");
        }
        return b.toString();
    }

    static String alwaysSentence(String tool, Set<String> picked, Map<String,String> args) {
        StringBuilder b = new StringBuilder("Every ").append(tool).append(" call with ");
        boolean first = true;
        for (String key : args.keySet()) {
            if (!picked.contains(key)) continue;
            if (!first) b.append(" and ");
            first = false;
            b.append(key).append(" set to “").append(shortValue(display(args.get(key)))).append("”");
        }
        b.append(" will run without asking; unticked arguments can be anything.");
        return b.toString();
    }

    private static String shortValue(String value) {
        if (value == null) return "";
        String oneLine = value.replace("\n", " ");
        return oneLine.length() <= 48 ? oneLine : oneLine.substring(0, 45) + "…";
    }
}
