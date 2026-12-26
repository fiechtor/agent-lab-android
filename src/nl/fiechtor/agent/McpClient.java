package nl.fiechtor.agent;

import java.io.*;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.*;

// Pure-Java streamable HTTP client for listing a server's tools and calling one. It blocks:
// never call it on the UI thread. Header values go into requests and nowhere else.
final class McpClient {
    private static final int MAX_BYTES = 4 * 1024 * 1024, MAX_PAGES = 20, MAX_TOOLS = 500;

    private final URL url;
    private final Map<String,String> headers;
    private final boolean cleartext;
    private final int timeoutMs;
    private final long deadline;
    private String session, protocol;
    private int nextId = 1, received;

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
        final boolean retryable;
        UnsentException(IOException cause) {
            super(UNSENT_MESSAGE);
            this.retryable = true;
            if (cause != null) initCause(cause);
        }
        UnsentException(String message, IOException cause) {
            super(message == null || message.isEmpty() ? UNSENT_MESSAGE : message);
            this.retryable = false;
            if (cause != null) initCause(cause);
        }
        boolean retryable() { return retryable; }
    }

    // Our own plain explanation about a server answer, not raw Java exception text.
    private static final class ExplainedException extends IOException {
        ExplainedException(String message) { super(message); }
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
        Object version = request("initialize", init).get("protocolVersion");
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
        Map<?,?> reply = send(message(id, method, params), id, action);
        Object error = reply.get("error");
        if (error != null) {
            Object text = error instanceof Map ? ((Map<?,?>) error).get("message") : null;
            String message = "The server refused " + method + (text instanceof String ? ": " + clip((String) text) : ".");
            if (action) throw new RejectedException(message);
            throw new ExplainedException(message);
        }
        if (!(reply.get("result") instanceof Map)) throw new ExplainedException("The server sent an invalid answer.");
        return (Map<?,?>) reply.get("result");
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
            if (sessionId != null && sessionId.matches("[\\x21-\\x7e]+")) session = sessionId;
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
