package nl.fiechtor.agent;

import java.io.*;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.*;

// Pure-Java streamable HTTP client for listing a server's tools and skills, reading a skill's files
// and calling a tool. It blocks: never call it on the UI thread. Header values go into requests and
// nowhere else. Tools use the initialize handshake; skills prefer the stateless revision, because
// some servers offer them only there.
final class McpClient {
    private static final int MAX_BYTES = 4 * 1024 * 1024, MAX_PAGES = 20, MAX_TOOLS = 500, MAX_SKILLS = 200;
    private static final String MODERN = "2026-07-28";
    // A skill can have many small files, each its own request.
    private static final long READ_SKILL_MS = 120000;

    private final URL url;
    private final Map<String,String> headers;
    private final boolean cleartext;
    private final int timeoutMs;
    private final long deadline;
    private String session, protocol;
    private int nextId = 1, received;
    // Stateless protocol: every request carries its version and method, and there is no session.
    private boolean modern;
    private String method, resource;
    private Map<?,?> capabilities = Collections.emptyMap();

    private McpClient(String url, Map<String,String> headers, int timeoutMs) throws IOException {
        this(url, headers, timeoutMs, 3L * timeoutMs);
    }

    private McpClient(String url, Map<String,String> headers, int timeoutMs, long totalMs) throws IOException {
        this.url = new URL(McpServers.checkUrl(url));
        this.headers = new LinkedHashMap<>(headers);
        McpServers.checkHeaders(this.headers);
        this.cleartext = McpServers.isCleartext(url);
        this.timeoutMs = timeoutMs;
        this.deadline = System.currentTimeMillis() + Math.max(1L, totalMs);
    }

    static List<McpServers.Tool> listTools(String url, Map<String,String> headers, int timeoutMs) throws IOException {
        McpClient client = new McpClient(url, headers, timeoutMs);
        try { return client.list(); }
        finally { client.end(); }
    }

    static final class Listing {
        // Null when the tools could not be asked for at all: keep the ones the app has.
        final List<McpServers.Tool> tools;
        final McpSkills.Listing skills;
        Listing(List<McpServers.Tool> tools, McpSkills.Listing skills) { this.tools = tools; this.skills = skills; }
    }

    // The server's tools and skills. A problem with the skills does not lose the tools.
    static Listing list(String url, Map<String,String> headers, int timeoutMs) throws IOException {
        McpClient client = new McpClient(url, headers, timeoutMs);
        try {
            ExplainedException noSession = null;
            try { client.initialize(); }
            catch (ExplainedException e) { noSession = e; } // perhaps a server without sessions
            McpClient stateless = new McpClient(url, headers, timeoutMs);
            McpSkills.Listing skills = new McpSkills.Listing();
            McpClient source = null;
            boolean tools = client.capabilities.containsKey("tools");
            try {
                stateless.discover();
                tools |= stateless.capabilities.containsKey("tools");
                if (McpSkills.declared(stateless.capabilities)) source = stateless;
            } catch (ExplainedException ignored) { // an older server
            } catch (IOException e) { skills.problem = "Could not check the server for skills."; }
            if (source == null && McpSkills.declared(client.capabilities)) source = client;
            List<McpServers.Tool> list = null;
            if (noSession != null) {
                if (source == null) throw noSession;
            } else try { list = client.list(); }
            catch (NoSuchMethodException e) {
                // A server that only has skills.
                if (source == null || tools) throw e;
                list = new ArrayList<>();
            }
            if (source != null) skills = source.skills();
            return new Listing(list, skills);
        } finally { client.end(); }
    }

    // Downloads and checks one listed skill. Its files end up in dest.
    static void readSkill(String url, Map<String,String> headers, McpSkills.Entry entry, boolean modern, File dest,
            int timeoutMs) throws IOException {
        McpClient client = new McpClient(url, headers, timeoutMs, READ_SKILL_MS);
        try {
            if (modern) client.stateless(); else client.initialize();
            McpSkills.download(entry, client::resource, dest);
        } finally { client.end(); }
    }

    // The text blocks a tool returned, and whether the server marked the call an error.
    static final class CallResult {
        final String text;
        final boolean isError;
        CallResult(String text, boolean isError) { this.text = text == null ? "" : text; this.isError = isError; }
    }

    // The action request could not even be sent (failed while connecting or initializing),
    // so retrying it cannot make the server carry it out twice. The message is plain for the
    // owner and the LLM; the Java cause stays in the cause chain only.
    static final class UnsentException extends IOException {
        static final String UNSENT_MESSAGE = "The call was not sent because Home Assistant could not be reached.";
        UnsentException(IOException cause) {
            super(UNSENT_MESSAGE);
            if (cause != null) initCause(cause);
        }
        UnsentException(String message, IOException cause) {
            super(message == null || message.isEmpty() ? UNSENT_MESSAGE : message);
            if (cause != null) initCause(cause);
        }
    }

    // Our own plain explanation about a server answer, not raw Java exception text.
    private static class ExplainedException extends IOException {
        ExplainedException(String message) { super(message); }
    }

    private static final class NoSuchMethodException extends ExplainedException {
        NoSuchMethodException(String message) { super(message); }
    }

    private UnsentException unsentFor(IOException error) {
        if (error instanceof ExplainedException) {
            String why = error.getMessage() == null ? "" : error.getMessage();
            why = McpServers.clean(McpServers.redact(why, headers.values()));
            if (why.isEmpty()) why = "The server refused the call.";
            return new UnsentException("The call was not sent: " + why, error);
        }
        return new UnsentException(error);
    }

    // The server refused the action request, or answered with a JSON-RPC error, so the action
    // definitely did not run. Unlike a timeout after sending, it is safe to record as not done.
    static final class RejectedException extends IOException {
        RejectedException(String message) { super(message); }
    }

    static CallResult callTool(String url, Map<String,String> headers, String tool, Map<String,Object> args, int timeoutMs) throws IOException {
        return callTool(url, headers, tool, args, timeoutMs, 3L * timeoutMs);
    }

    // A whole call budget: connect, headers, initialize, notification and tools/call together.
    static CallResult callTool(String url, Map<String,String> headers, String tool, Map<String,Object> args,
            int timeoutMs, long totalMs) throws IOException {
        McpClient client = new McpClient(url, headers, timeoutMs, totalMs);
        try { return client.call(tool, args); }
        finally { client.end(); }
    }

    private List<McpServers.Tool> list() throws IOException {
        initialize();

        LinkedHashMap<String,McpServers.Tool> tools = new LinkedHashMap<>();
        String cursor = null;
        for (int page = 0; page < MAX_PAGES; page++) {
            LinkedHashMap<String,Object> params = new LinkedHashMap<>();
            if (cursor != null) params.put("cursor", cursor);
            Map<?,?> result = request("tools/list", params);
            Object list = result.get("tools");
            if (!(list instanceof List)) throw new ExplainedException("The server sent no tool list.");
            for (Object item : (List<?>) list) {
                if (!(item instanceof Map)) continue;
                Object name = ((Map<?,?>) item).get("name"), description = ((Map<?,?>) item).get("description");
                if (!(name instanceof String) || ((String) name).isEmpty() || ((String) name).length() > 200) continue;
                String text = description instanceof String ? McpServers.clean((String) description) : "";
                if (text.length() > 300) text = text.substring(0, 299) + "…";
                if (tools.size() < MAX_TOOLS) tools.put((String) name, new McpServers.Tool((String) name, text));
            }
            Object next = result.get("nextCursor");
            if (!(next instanceof String) || ((String) next).isEmpty()) break;
            cursor = (String) next;
        }
        return new ArrayList<>(tools.values());
    }

    private void stateless() {
        modern = true;
        protocol = MODERN;
    }

    private void discover() throws IOException {
        stateless();
        Map<?,?> result = request("server/discover", new LinkedHashMap<String,Object>());
        Object versions = result.get("supportedVersions");
        if (!(versions instanceof List) || !((List<?>) versions).contains(MODERN))
            throw new ExplainedException("The server does not support " + MODERN + ".");
        if (result.get("capabilities") instanceof Map) capabilities = (Map<?,?>) result.get("capabilities");
    }

    private McpSkills.Listing skills() {
        McpSkills.Listing out = new McpSkills.Listing();
        out.modern = modern;
        int unusable = 0;
        String cursor = null;
        HashSet<String> uris = new HashSet<>();
        try {
            for (int page = 0; page < MAX_PAGES; page++) {
                LinkedHashMap<String,Object> params = new LinkedHashMap<>();
                if (cursor != null) params.put("cursor", cursor);
                Map<?,?> result = request("skills/list", params);
                if (!(result.get("skills") instanceof List)) throw new ExplainedException("The server sent no skill list.");
                cursor = result.get("nextCursor") instanceof String ? (String) result.get("nextCursor") : "";
                for (Object item : (List<?>) result.get("skills")) {
                    McpSkills.Entry entry = McpSkills.parse(item);
                    if (entry == null || !uris.add(entry.uri)) { unusable++; continue; }
                    if (out.skills.size() == MAX_SKILLS) { cursor = "more"; break; }
                    out.skills.add(entry);
                }
                if (cursor.isEmpty() || out.skills.size() == MAX_SKILLS) break;
            }
            if (!cursor.isEmpty()) out.problem = "The server has more skills than the " + out.skills.size() + " listed here.";
            else if (unusable > 0) out.problem = unusable + " skill" + (unusable == 1 ? " was" : "s were") + " left out: the entry is not valid.";
        } catch (IOException e) {
            out.problem = "Could not list the skills: " + (e instanceof ExplainedException ? e.getMessage() : "the connection failed.");
        }
        return out;
    }

    private byte[] resource(String uri) throws IOException {
        LinkedHashMap<String,Object> params = new LinkedHashMap<>();
        params.put("uri", uri);
        Object contents = request("resources/read", params).get("contents");
        Object only = contents instanceof List && ((List<?>) contents).size() == 1 ? ((List<?>) contents).get(0) : null;
        Object text = only instanceof Map ? ((Map<?,?>) only).get("text") : null;
        Object blob = only instanceof Map ? ((Map<?,?>) only).get("blob") : null;
        if (text instanceof String) return ((String) text).getBytes(StandardCharsets.UTF_8);
        if (blob instanceof String) try { return Base64.getDecoder().decode((String) blob); }
        catch (IllegalArgumentException ignored) {}
        throw new ExplainedException("The server sent no usable content for " + clip(uri) + ".");
    }

    private CallResult call(String tool, Map<String,Object> args) throws IOException {
        try { initialize(); }
        catch (IOException e) { throw unsentFor(e); }
        LinkedHashMap<String,Object> params = new LinkedHashMap<>();
        params.put("name", tool);
        params.put("arguments", args == null ? Collections.<String,Object>emptyMap() : args);
        Map<?,?> result = request("tools/call", params, true);
        boolean isError = Boolean.TRUE.equals(result.get("isError"));
        Object content = result.get("content");
        StringBuilder text = new StringBuilder();
        if (content instanceof List) for (Object raw : (List<?>) content) {
            if (!(raw instanceof Map)) continue;
            Map<?,?> block = (Map<?,?>) raw;
            String type = block.get("type") instanceof String ? (String) block.get("type") : "";
            if (!"text".equals(type)) continue;
            Object value = block.get("text");
            if (!(value instanceof String)) continue;
            if (text.length() > 0) text.append('\n');
            text.append((String) value);
        }
        return new CallResult(text.toString(), isError);
    }

    private void initialize() throws IOException {
        if (protocol != null) return;
        LinkedHashMap<String,Object> info = new LinkedHashMap<>();
        info.put("name", "Agent Lab");
        info.put("version", "1");
        LinkedHashMap<String,Object> init = new LinkedHashMap<>();
        init.put("protocolVersion", "2025-06-18");
        init.put("capabilities", new LinkedHashMap<String,Object>());
        init.put("clientInfo", info);
        Map<?,?> result = request("initialize", init);
        if (result.get("capabilities") instanceof Map) capabilities = (Map<?,?>) result.get("capabilities");
        Object version = result.get("protocolVersion");
        protocol = version instanceof String && ((String) version).matches("[0-9-]+") ? (String) version : null;
        send(message(null, "notifications/initialized", null), null);
    }

    private static String message(Integer id, String method, Map<String,Object> params) {
        LinkedHashMap<String,Object> m = new LinkedHashMap<>();
        m.put("jsonrpc", "2.0");
        if (id != null) m.put("id", id);
        m.put("method", method);
        if (params != null) m.put("params", params);
        return Grants.canonical(m);
    }

    private Map<?,?> request(String method, Map<String,Object> params) throws IOException {
        return request(method, params, false);
    }

    private Map<?,?> request(String method, Map<String,Object> params, boolean action) throws IOException {
        int id = nextId++;
        if (modern) {
            LinkedHashMap<String,Object> info = new LinkedHashMap<>(), meta = new LinkedHashMap<>();
            info.put("name", "Agent Lab");
            info.put("version", "1");
            meta.put("io.modelcontextprotocol/protocolVersion", MODERN);
            meta.put("io.modelcontextprotocol/clientInfo", info);
            meta.put("io.modelcontextprotocol/clientCapabilities", new LinkedHashMap<String,Object>());
            params = new LinkedHashMap<>(params);
            params.put("_meta", meta);
            this.method = method;
            resource = method.equals("resources/read") ? (String) params.get("uri") : null;
        }
        Map<?,?> reply = send(message(id, method, params), id, action);
        Object error = reply.get("error");
        if (error != null) {
            Object text = error instanceof Map ? ((Map<?,?>) error).get("message") : null;
            String message = "The server refused " + method + (text instanceof String ? ": " + clip((String) text) : ".");
            if (action) throw new RejectedException(message);
            Object code = ((Map<?,?>) error).get("code");
            if (code instanceof Number && ((Number) code).intValue() == -32601) throw new NoSuchMethodException(message);
            throw new ExplainedException(message);
        }
        if (!(reply.get("result") instanceof Map)) throw new ExplainedException("The server sent an invalid answer.");
        Map<?,?> result = (Map<?,?>) reply.get("result");
        Object kind = result.get("resultType");
        if (modern && kind != null && !"complete".equals(kind)) throw new ExplainedException("The server asks for input that Agent Lab cannot give.");
        return result;
    }

    private String clip(String text) {
        text = McpServers.clean(McpServers.redact(text, headers.values()));
        return text.length() > 160 ? text.substring(0, 159) + "…" : text;
    }

    private HttpURLConnection open(String method) throws IOException {
        long remaining = deadline - System.currentTimeMillis();
        if (remaining <= 0) throw new ExplainedException("The server took too long.");
        int timeout = (int) Math.min(timeoutMs, Math.max(1L, remaining));
        // A proxy would see the token of a cleartext request.
        HttpURLConnection c = (HttpURLConnection) (cleartext ? url.openConnection(Proxy.NO_PROXY) : url.openConnection());
        c.setRequestMethod(method);
        c.setInstanceFollowRedirects(false); // a redirect could carry the token somewhere else
        c.setConnectTimeout(timeout);
        c.setReadTimeout(timeout);
        c.setUseCaches(false);
        for (Map.Entry<String,String> h : headers.entrySet()) c.setRequestProperty(h.getKey(), h.getValue());
        if (session != null) c.setRequestProperty("Mcp-Session-Id", session);
        if (protocol != null) c.setRequestProperty("MCP-Protocol-Version", protocol);
        if (modern) {
            c.setRequestProperty("Mcp-Method", this.method);
            if (resource != null) c.setRequestProperty("Mcp-Name", resource);
        }
        return c;
    }

    // With no id this is a notification and the answer's body does not matter.
    private Map<?,?> send(String body, Integer id) throws IOException {
        return send(body, id, false);
    }

    private Map<?,?> send(String body, Integer id, boolean action) throws IOException {
        HttpURLConnection c;
        try { c = open("POST"); }
        catch (IOException e) { throw action ? unsentFor(e) : e; }
        try {
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            c.setRequestProperty("Accept", "application/json, text/event-stream");
            byte[] data = body.getBytes(StandardCharsets.UTF_8);
            c.setFixedLengthStreamingMode(data.length);
            OutputStream out;
            try { out = c.getOutputStream(); }
            catch (IOException e) { throw action ? unsentFor(e) : e; }
            try (OutputStream stream = out) { stream.write(data); }
            int code = c.getResponseCode();
            if (code >= 300 && code < 400) {
                String message = "The server redirects. Enter the final URL.";
                throw action ? new RejectedException(message) : new ExplainedException(message);
            }
            if (code == 401 || code == 403) {
                String message = "HTTP " + code + ": the server rejected the token or headers.";
                throw action ? new RejectedException(message) : new ExplainedException(message);
            }
            if (code >= 400 && code < 500) {
                String message = "HTTP " + code + " from the server.";
                throw action ? new RejectedException(message) : new ExplainedException(message);
            }
            if (code < 200 || code >= 300) throw action ? new IOException("HTTP " + code + " from the server.") : new ExplainedException("HTTP " + code + " from the server.");
            String sessionId = c.getHeaderField("Mcp-Session-Id");
            if (!modern && sessionId != null && sessionId.matches("[\\x21-\\x7e]+")) session = sessionId;
            if (id == null) return Collections.emptyMap();
            String type = c.getContentType();
            try (InputStream in = c.getInputStream()) {
                if (type != null && type.toLowerCase(Locale.ROOT).startsWith("text/event-stream")) return event(in, id);
                Map<String,Object> reply = Json.object(new String(all(in), StandardCharsets.UTF_8));
                if (reply == null) throw new ExplainedException("The server did not answer with JSON. Is this an MCP URL?");
                return reply;
            }
        } finally { c.disconnect(); }
    }

    private int read(InputStream in, byte[] buffer) throws IOException {
        if (System.currentTimeMillis() > deadline) throw new ExplainedException("The server took too long.");
        int n = in.read(buffer);
        if (n > 0 && (received += n) > MAX_BYTES) throw new ExplainedException("The server's answer is too large.");
        return n;
    }

    private byte[] all(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int n;
        while ((n = read(in, buffer)) != -1) out.write(buffer, 0, n);
        return out.toByteArray();
    }

    // Reads server-sent events until the one that answers this id; the stream may stay open.
    private Map<?,?> event(InputStream in, int id) throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        StringBuilder data = new StringBuilder();
        byte[] buffer = new byte[8192];
        int n;
        while ((n = read(in, buffer)) != -1) {
            for (int i = 0; i < n; i++) {
                if (buffer[i] != '\n') { line.write(buffer[i]); continue; }
                String text = new String(line.toByteArray(), StandardCharsets.UTF_8);
                line.reset();
                if (text.endsWith("\r")) text = text.substring(0, text.length() - 1);
                if (text.startsWith("data:")) {
                    if (data.length() > 0) data.append('\n');
                    data.append(text.substring(text.startsWith("data: ") ? 6 : 5));
                } else if (text.isEmpty() && data.length() > 0) {
                    Map<String,Object> reply = Json.object(data.toString());
                    data.setLength(0);
                    if (reply != null && reply.get("id") instanceof Number && ((Number) reply.get("id")).intValue() == id
                            && !reply.containsKey("method")) return reply;
                }
            }
        }
        throw new ExplainedException("The server closed the stream without answering.");
    }

    private void end() {
        if (session == null) return;
        try {
            HttpURLConnection c = open("DELETE");
            try { c.getResponseCode(); } finally { c.disconnect(); }
        } catch (IOException ignored) {}
    }
}
