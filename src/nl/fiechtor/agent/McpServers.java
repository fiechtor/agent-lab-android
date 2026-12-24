package nl.fiechtor.agent;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

// Pure-Java MCP server records, address rule, pasted JSON, engine tool names and the
// per-start engine setup (mcp.json and the environment that carries the header values).
final class McpServers {
    // Stands for a stored header value in the server form, so it is never shown again.
    static final String KEPT = "••••••";
    static final String CLEARTEXT_WARNING = "HTTP does not encrypt the token. Only the network itself (a VPN, or your own LAN) protects it.";
    static final String PREFIX = "mcp__";
    private static final int MAX_NAME = 32, MAX_TOOL_NAME = 64;

    static final class Tool {
        final String name, description;
        Tool(String name, String description) {
            this.name = name; this.description = description == null ? "" : description;
        }
    }

    static final class Server {
        final String id;
        String name, url;
        // Header values are secrets: stored encrypted, handed to the engine only as environment variables.
        final LinkedHashMap<String,String> headers = new LinkedHashMap<>();
        final ArrayList<Tool> tools = new ArrayList<>();
        boolean keyError;
        // Counts URL changes, so grants made against an earlier address are not trusted.
        int urlRevision;
        Server(String id, String name, String url) { this.id = id; this.name = name; this.url = url; }
    }

    // Server text as shown to the owner: no control, bidi or other invisible characters.
    static String clean(String text) {
        return clean(text, false);
    }

    // Tool results keep line breaks and tabs; everything else is cleaned like clean().
    static String cleanResult(String text) {
        return clean(text, true);
    }

    private static String clean(String text, boolean keepLines) {
        if (text == null) return "";
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < text.length(); ) {
            int c = text.codePointAt(i);
            i += Character.charCount(c);
            if (keepLines && (c == '\n' || c == '\t')) { b.appendCodePoint(c); continue; }
            int type = Character.getType(c);
            if (type == Character.FORMAT || type == Character.SURROGATE) continue;
            if (type == Character.CONTROL || type == Character.LINE_SEPARATOR || type == Character.PARAGRAPH_SEPARATOR) b.append(' ');
            else b.appendCodePoint(c);
        }
        return b.toString().trim();
    }

    // Whether saving these values changes what a running engine was started with.
    static boolean changed(Server server, String name, String url, Map<String,String> headers) {
        return server.keyError || !server.name.equals(name.trim()) || !server.url.equals(url.trim()) || !server.headers.equals(headers);
    }

    // Only the latest tool-list request of a server may save its answer. Main thread only.
    static final class Latest {
        private final HashMap<String,Integer> requests = new HashMap<>();
        int begin(String serverId) {
            int next = requests.containsKey(serverId) ? requests.get(serverId) + 1 : 1;
            requests.put(serverId, next);
            return next;
        }
        boolean is(String serverId, int request) { return Integer.valueOf(request).equals(requests.get(serverId)); }
    }

    // ---- names ----

    // Server names that differ only in - and _ share the engine's tool prefix.
    static String normalName(String name) { return name.replace('-', '_'); }

    static String checkName(String value) {
        String n = value == null ? "" : value.trim();
        if (n.isEmpty()) throw new IllegalArgumentException("Enter a server name.");
        if (n.length() > MAX_NAME) throw new IllegalArgumentException("Server names have at most " + MAX_NAME + " characters.");
        if (!n.matches("[A-Za-z0-9_-]+")) throw new IllegalArgumentException("Server names use letters, digits, - and _ only.");
        String plain = normalName(n);
        if (plain.startsWith("_") || plain.endsWith("_") || plain.contains("__"))
            throw new IllegalArgumentException("Server names cannot start, end or double up - or _.");
        return n;
    }

    // A pasted name made usable: "Home Assistant" becomes "Home-Assistant".
    static String cleanName(String value) {
        String n = (value == null ? "" : value).replaceAll("[^A-Za-z0-9_-]+", "-").replaceAll("[-_]{2,}", "-");
        if (n.length() > MAX_NAME) n = n.substring(0, MAX_NAME);
        n = n.replaceAll("^[-_]+|[-_]+$", "");
        return n.isEmpty() ? "server" : n;
    }

    // Raw tool name to the name the engine gives it (packages/mcp/src/naming.ts in Pi-Bolt).
    static LinkedHashMap<String,String> engineNames(Server server) {
        HashSet<String> seen = new HashSet<>(), duplicate = new HashSet<>();
        for (Tool t : server.tools) {
            String plain = plainName(server.name, t.name);
            if (!seen.add(plain)) duplicate.add(plain);
        }
        LinkedHashMap<String,String> out = new LinkedHashMap<>();
        HashSet<String> taken = new HashSet<>(), ambiguous = new HashSet<>();
        for (Tool t : server.tools) {
            if (out.containsKey(t.name)) continue;
            String name = plainName(server.name, t.name);
            if (name.length() > MAX_TOOL_NAME || duplicate.contains(name) || taken.contains(name)) {
                String hash = sha256(server.name + "\0" + t.name).substring(0, 8);
                name = name.substring(0, Math.min(name.length(), MAX_TOOL_NAME - hash.length() - 1)) + "_" + hash;
            }
            // The engine does not check the hashed name again: two tools can end up under one name,
            // and a grant could then reach the wrong one. Neither can be granted.
            if (!taken.add(name)) ambiguous.add(name);
            out.put(t.name, name);
        }
        out.values().removeIf(ambiguous::contains);
        return out;
    }

    private static String plainName(String server, String tool) {
        return (PREFIX + server + "__" + tool).replaceAll("[^A-Za-z0-9_]", "_");
    }

    static String sha256(String value) {
        try {
            StringBuilder b = new StringBuilder();
            for (byte x : MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)))
                b.append(String.format("%02x", x & 0xff));
            return b.toString();
        } catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    // ---- address rule ----

    static boolean isCleartext(String url) { return url != null && url.regionMatches(true, 0, "http://", 0, 7); }

    // https anywhere; http only to a private or VPN IP address. Names are refused for http, because
    // they can resolve to anything by the time the engine connects.
    static String checkUrl(String value) {
        String url = value == null ? "" : value.trim();
        URI u;
        try { u = new URI(url); } catch (Exception e) { throw new IllegalArgumentException("Enter a full https:// or http:// URL."); }
        String scheme = u.getScheme() == null ? "" : u.getScheme().toLowerCase(Locale.ROOT);
        if ((!scheme.equals("https") && !scheme.equals("http")) || u.getHost() == null)
            throw new IllegalArgumentException("Enter a full https:// or http:// URL.");
        // The URL is stored and shown in the clear, so nothing secret may travel in it.
        if (u.getRawUserInfo() != null || u.getRawQuery() != null || u.getRawFragment() != null)
            throw new IllegalArgumentException("Leave user names, passwords, ? and # out of the URL; send a token in the Authorization header.");
        if (scheme.equals("http") && !isPrivateAddress(u.getHost()))
            throw new IllegalArgumentException("http:// is only allowed to a private or VPN IP address. Use https:// for anything else.");
        return url;
    }

    // RFC 1918, carrier-grade NAT (Tailscale) and IPv6 unique local addresses, written as numbers.
    static boolean isPrivateAddress(String host) {
        if (host == null) return false;
        if (host.startsWith("[") && host.endsWith("]")) {
            String inner = host.substring(1, host.length() - 1);
            if (!inner.matches("[0-9A-Fa-f:]+")) return false;
            try {
                InetAddress address = InetAddress.getByName(inner); // a literal, so no lookup
                return address instanceof Inet6Address && (address.getAddress()[0] & 0xfe) == 0xfc;
            } catch (Exception e) { return false; }
        }
        String[] parts = host.split("\\.", -1);
        if (parts.length != 4) return false;
        int[] o = new int[4];
        for (int i = 0; i < 4; i++) {
            // A leading zero would be read as octal by the engine's URL parser.
            if (!parts[i].matches("0|[1-9][0-9]{0,2}")) return false;
            o[i] = Integer.parseInt(parts[i]);
            if (o[i] > 255) return false;
        }
        return o[0] == 10 || (o[0] == 172 && o[1] >= 16 && o[1] <= 31) || (o[0] == 192 && o[1] == 168)
            || (o[0] == 100 && o[1] >= 64 && o[1] <= 127);
    }

    // ---- headers ----

    // The engine follows redirects. It drops Authorization when one leaves the origin, but carries
    // every other header along, so no other header may ever hold a token.
    static final String HEADER_RULE = "Only the Authorization header is allowed: the engine follows redirects and would send any other header on to another address.";

    static void checkHeader(String name, String value) {
        if (name == null || !name.equalsIgnoreCase("Authorization")) throw new IllegalArgumentException(HEADER_RULE);
        if (value == null || value.isEmpty()) throw new IllegalArgumentException("Header " + name + " needs a value.");
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c != '\t' && (c < 0x20 || c > 0x7e))
                throw new IllegalArgumentException("Header " + name + " has a character that cannot be sent.");
        }
    }

    // Header names are case-insensitive: Authorization and authorization are the same header.
    static void checkHeaders(Map<String,String> headers) {
        if (headers == null) return;
        HashSet<String> lower = new HashSet<>();
        for (Map.Entry<String,String> h : headers.entrySet()) {
            checkHeader(h.getKey(), h.getValue());
            if (!lower.add(h.getKey().toLowerCase(Locale.ROOT)))
                throw new IllegalArgumentException("Header " + h.getKey() + " is there twice.");
        }
    }

    // The form's "Name: value" lines. KEPT stands for the stored value of that header.
    static LinkedHashMap<String,String> parseHeaders(String text, Map<String,String> stored) {
        LinkedHashMap<String,String> out = new LinkedHashMap<>();
        HashSet<String> lower = new HashSet<>();
        for (String line : (text == null ? "" : text).split("\n")) {
            if (line.trim().isEmpty()) continue;
            int colon = line.indexOf(':');
            if (colon <= 0) throw new IllegalArgumentException("Write each header as Name: value.");
            String name = line.substring(0, colon).trim(), value = line.substring(colon + 1).trim();
            if (value.equals(KEPT)) {
                value = stored == null ? null : stored.get(name);
                if (value == null) throw new IllegalArgumentException("Enter the value of " + name + " again.");
            }
            checkHeader(name, value);
            if (!lower.add(name.toLowerCase(Locale.ROOT))) throw new IllegalArgumentException("Header " + name + " is there twice.");
            out.put(name, value);
        }
        return out;
    }

    // ---- pasted mcpServers JSON ----

    static final class Pasted {
        final ArrayList<Server> servers = new ArrayList<>();
        final ArrayList<String> skipped = new ArrayList<>();
    }

    static Pasted parsePaste(String text) {
        Map<String,Object> root = Json.object(text == null ? "" : text.trim());
        Object list = root == null ? null : root.get("mcpServers");
        if (!(list instanceof Map)) throw new IllegalArgumentException("Paste JSON with an \"mcpServers\" object.");
        Pasted out = new Pasted();
        for (Map.Entry<?,?> e : ((Map<?,?>) list).entrySet()) {
            String label = String.valueOf(e.getKey());
            try {
                if (!(e.getValue() instanceof Map)) throw new IllegalArgumentException("not an object");
                Map<?,?> entry = (Map<?,?>) e.getValue();
                if (entry.get("command") != null) throw new IllegalArgumentException("stdio servers are not supported");
                if ("sse".equals(entry.get("type"))) throw new IllegalArgumentException("SSE is not supported; use the streamable HTTP URL");
                if (entry.get("oauth") != null || entry.get("auth") != null) throw new IllegalArgumentException("OAuth is not supported");
                if (!(entry.get("url") instanceof String)) throw new IllegalArgumentException("it has no url");
                Server server = new Server("", checkName(cleanName(label)), checkUrl((String) entry.get("url")));
                Object headers = entry.get("headers");
                if (headers != null && !(headers instanceof Map)) throw new IllegalArgumentException("headers is not an object");
                if (headers != null) {
                    HashSet<String> lower = new HashSet<>();
                    for (Map.Entry<?,?> h : ((Map<?,?>) headers).entrySet()) {
                        String name = String.valueOf(h.getKey());
                        if (!(h.getValue() instanceof String)) throw new IllegalArgumentException("header " + name + " is not text");
                        String value = ((String) h.getValue()).trim();
                        if (value.startsWith("!") || value.startsWith("$") || value.contains("${"))
                            throw new IllegalArgumentException("header " + name + " refers to a variable or command; paste the value itself");
                        checkHeader(name, value);
                        if (!lower.add(name.toLowerCase(Locale.ROOT))) throw new IllegalArgumentException("Header " + name + " is there twice.");
                        server.headers.put(name, value);
                    }
                }
                out.servers.add(server);
            } catch (IllegalArgumentException ex) {
                out.skipped.add(label + ": " + ex.getMessage());
            }
        }
        return out;
    }

    // ---- engine setup ----

    static final class Setup {
        // Null when no server is used, and the engine then gets --no-mcp.
        String json;
        // Ids of the servers with a granted tool; a change to one of them restarts the session.
        final LinkedHashSet<String> servers = new LinkedHashSet<>();
        final LinkedHashMap<String,String> env = new LinkedHashMap<>();
        final ArrayList<String> notices = new ArrayList<>();
    }

    // Only servers with a granted tool are connected. Every other tool of theirs stays hidden.
    static Setup setup(List<Server> selected, Collection<String> granted) {
        Setup setup = new Setup();
        LinkedHashMap<String,Object> entries = new LinkedHashMap<>();
        for (Server server : selected) {
            LinkedHashMap<String,Object> exposure = new LinkedHashMap<>();
            for (Map.Entry<String,String> t : engineNames(server).entrySet())
                if (granted.contains(t.getValue())) exposure.put(t.getKey(), "direct");
            if (exposure.isEmpty()) continue;
            String problem = null;
            if (server.keyError) problem = "its stored token is unavailable; enter it again in Settings";
            else try {
                checkUrl(server.url);
                checkHeaders(server.headers);
            } catch (IllegalArgumentException e) { problem = e.getMessage(); }
            if (problem != null) { setup.notices.add(notice(server.name, problem)); continue; }
            setup.servers.add(server.id);
            LinkedHashMap<String,Object> headers = new LinkedHashMap<>();
            for (Map.Entry<String,String> h : server.headers.entrySet()) {
                // The name is tied to the URL, so a mcp.json rewritten by another session of the
                // profile can never make this engine send a token to a different address.
                String variable = "AGENTLAB_MCP_" + sha256(server.id + "\n" + server.url + "\n" + h.getKey()).substring(0, 16).toUpperCase(Locale.ROOT);
                setup.env.put(variable, h.getValue());
                headers.put(h.getKey(), "${" + variable + "}");
            }
            LinkedHashMap<String,Object> entry = new LinkedHashMap<>();
            entry.put("url", server.url);
            if (!headers.isEmpty()) entry.put("headers", headers);
            entry.put("exposure", "hidden");
            entry.put("toolExposure", exposure);
            entries.put(server.name, entry);
        }
        if (!entries.isEmpty()) {
            LinkedHashMap<String,Object> root = new LinkedHashMap<>();
            root.put("autoEnableCodemode", false);
            root.put("mcpServers", entries);
            setup.json = Grants.canonical(root);
        }
        return setup;
    }

    private static String notice(String server, String reason) {
        return "MCP server " + server + " is unavailable, so this session has none of its tools: " + reason;
    }

    // The engine's startup warning, one line per server that did not connect.
    static List<String> startupProblems(String message) {
        ArrayList<String> out = new ArrayList<>();
        if (message == null) return out;
        if (message.startsWith("MCP failed to load:")) { out.add(clean(message)); return out; }
        if (!message.startsWith("MCP servers need attention:")) return out;
        for (String line : message.split("\n")) {
            if (!line.startsWith("  ")) continue;
            int colon = line.indexOf(": ");
            if (colon < 0) continue;
            String server = clean(line.substring(0, colon)), state = clean(line.substring(colon + 2));
            if (state.startsWith("failed")) out.add(notice(server, state));
            else if (state.startsWith("needs")) out.add(notice(server, "it wants a sign-in, or rejected the token"));
            else out.add("MCP server " + server + ": " + state);
        }
        return out;
    }

    static String redact(String text, Collection<String> values) {
        for (String value : values) {
            if (value.isEmpty()) continue;
            text = text.replace(value, "[redacted]");
            int space = value.indexOf(' '); // "Bearer <token>": the token may be echoed alone
            if (space >= 0 && value.length() - space > 8) text = text.replace(value.substring(space + 1), "[redacted]");
        }
        return text;
    }
}
