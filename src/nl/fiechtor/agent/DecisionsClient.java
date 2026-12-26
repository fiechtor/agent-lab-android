package nl.fiechtor.agent;

import java.io.*;
import java.math.BigDecimal;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

// Pure-Java client for a provider's POST <base>/decisions endpoint: one request, no retries.
// It blocks, so never call it on the UI thread. The key goes into the Authorization header
// and nowhere else; error text never includes it.
final class DecisionsClient {
    static final int DEFAULT_TIMEOUT_MS = 5000;
    private static final int MAX_BYTES = 1024 * 1024;

    static final class Reply {
        // Answers keyed by question id, kept in the parsed JSON shapes from the wire.
        final LinkedHashMap<String,Object> answers;
        final String error;
        final int status;
        Reply(LinkedHashMap<String,Object> answers, String error, int status) {
            this.answers = answers;
            this.error = error;
            this.status = status;
        }
        boolean ok() { return error == null; }
    }

    private final URL url;
    private final String key;
    private final int timeoutMs;
    private final boolean cleartext;

    DecisionsClient(String baseUrl, String apiKey) {
        this(baseUrl, apiKey, DEFAULT_TIMEOUT_MS);
    }

    DecisionsClient(String baseUrl, String apiKey, int timeoutMs) {
        String base = baseUrl == null ? "" : baseUrl.trim().replaceAll("/+$", "");
        if (base.isEmpty()) throw new IllegalArgumentException("Enter a provider base URL.");
        try {
            URI uri = new URI(base);
            String scheme = uri.getScheme();
            if (!"https".equalsIgnoreCase(scheme) && !"http".equalsIgnoreCase(scheme))
                throw new IllegalArgumentException("Enter an HTTPS base URL.");
            String host = uri.getHost();
            if (host == null || host.isEmpty() || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null)
                throw new IllegalArgumentException("Enter a base URL without query parameters.");
            if ("http".equalsIgnoreCase(scheme)) {
                boolean loopback = "localhost".equalsIgnoreCase(host) || "127.0.0.1".equals(host)
                    || "::1".equals(host) || "[::1]".equals(host);
                if (!loopback) throw new IllegalArgumentException("Enter an HTTPS base URL.");
            }
            this.url = new URI(base + "/decisions").toURL();
            this.cleartext = "http".equalsIgnoreCase(scheme);
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("Enter a valid provider base URL.");
        }
        if (timeoutMs <= 0) throw new IllegalArgumentException("Timeout must be positive.");
        String k = apiKey == null ? "" : apiKey.trim();
        for (int i = 0; i < k.length(); i++) {
            char c = k.charAt(i);
            if (c < 0x20 || c == 0x7f)
                throw new IllegalArgumentException("The provider key contains an invalid character.");
        }
        this.key = k;
        this.timeoutMs = timeoutMs;
    }

    // questions and the returned answers use the wire shape: question id -> object.
    Reply ask(String model, String state, Map<String,?> questions) {
        if (model == null || model.trim().isEmpty()) throw new IllegalArgumentException("Enter a model ID.");
        if (questions == null || questions.isEmpty()) throw new IllegalArgumentException("Ask at least one question.");
        LinkedHashMap<String,Object> body = new LinkedHashMap<>();
        body.put("model", model.trim());
        body.put("state", state == null ? "" : state);
        body.put("questions", questions);
        byte[] data = json(body).getBytes(StandardCharsets.UTF_8);
        long deadline = System.currentTimeMillis() + timeoutMs;
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) (cleartext ? url.openConnection(Proxy.NO_PROXY) : url.openConnection());
            c.setRequestMethod("POST");
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(timeoutMs);
            c.setReadTimeout(timeoutMs);
            c.setUseCaches(false);
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            c.setRequestProperty("Accept", "application/json");
            if (!key.isEmpty()) c.setRequestProperty("Authorization", "Bearer " + key);
            // Fixed length keeps the JDK from silently retrying the POST (and the key) on a dropped connection.
            c.setFixedLengthStreamingMode(data.length);
            try (OutputStream out = c.getOutputStream()) { out.write(data); }
            int status = c.getResponseCode();
            String text = "";
            InputStream stream = status >= 200 && status < 300 ? c.getInputStream() : c.getErrorStream();
            if (stream != null) try (InputStream in = stream) { text = read(in, deadline); }
            if (status >= 300 && status < 400) return failure("The provider redirects. Enter the final URL.", status);
            if (status < 200 || status >= 300) return failure(httpError(status, text), status);
            Map<String,Object> reply = Json.object(text);
            if (reply == null) return failure("The provider did not answer with JSON.", status);
            Object answers = reply.get("answers");
            if (!(answers instanceof Map)) {
                String bodyError = errorInBody(reply);
                return failure(bodyError == null ? "The provider sent no answers." : clean(bodyError), status);
            }
            LinkedHashMap<String,Object> out = new LinkedHashMap<>();
            for (Map.Entry<?,?> e : ((Map<?,?>) answers).entrySet()) {
                String name = String.valueOf(e.getKey());
                if (!(e.getValue() instanceof Map))
                    return failure("The provider sent an invalid answer for " + clean(name) + ".", status);
                out.put(name, e.getValue());
            }
            return new Reply(out, null, status);
        } catch (SocketTimeoutException e) {
            return failure("Timed out.", 0);
        } catch (IOException e) {
            String message = e.getMessage();
            String lower = (e.getClass().getName() + " " + (message == null ? "" : message)).toLowerCase(Locale.ROOT);
            if (lower.contains("certificate") || lower.contains("certpath") || lower.contains("sslhandshake")
                || lower.contains("trust anchor") || lower.contains("pkix"))
                return failure("The provider could not be reached: TLS/certificate error.", 0);
            return failure(message == null || message.trim().isEmpty()
                ? "The provider could not be reached." : "The provider could not be reached: " + clean(message), 0);
        } catch (RuntimeException e) {
            return failure("The request could not be sent.", 0);
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static Reply failure(String error, int status) {
        return new Reply(new LinkedHashMap<String,Object>(), error, status);
    }

    private String httpError(int status, String text) {
        Map<String,Object> body = Json.object(text);
        String detail = body == null ? null : errorInBody(body);
        if (detail == null) detail = stripHtml(text);
        detail = clean(detail);
        if (detail.length() > 200) detail = detail.substring(0, 200) + "…";
        return detail.isEmpty() ? "HTTP " + status + "." : "HTTP " + status + ": " + detail;
    }

    // Server error pages should not reach the status line as raw markup.
    private static String stripHtml(String text) {
        if (text == null) return "";
        String s = text;
        if (s.contains("<")) {
            s = s.replaceAll("(?is)<(script|style)[^>]*>.*?</\\1>", " ");
            s = s.replaceAll("(?s)<!--.*?-->", " ");
            s = s.replaceAll("(?s)<[^>]+>", " ");
            s = s.replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<")
                .replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'");
        }
        return s.replaceAll("\\s+", " ").trim();
    }

    private static String errorInBody(Map<String,Object> body) {
        Object error = body.get("error");
        if (error instanceof Map) {
            Object message = ((Map<?,?>) error).get("message");
            if (message instanceof String) return (String) message;
        }
        if (error instanceof String) return (String) error;
        return null;
    }

    // Server text as shown: no control characters and never the provider key.
    private String clean(String text) {
        if (text == null) return "";
        if (!key.isEmpty()) text = McpServers.redact(text, Collections.singletonList(key));
        return McpServers.clean(text);
    }

    private static String read(InputStream in, long deadline) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        while (true) {
            if (System.currentTimeMillis() > deadline) throw new SocketTimeoutException("Timed out.");
            int n = in.read(buffer);
            if (System.currentTimeMillis() > deadline) throw new SocketTimeoutException("Timed out.");
            if (n == -1) break;
            if (out.size() + n > MAX_BYTES) throw new IOException("The provider's answer is too large.");
            out.write(buffer, 0, n);
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    // JSON with maps kept in insertion order: question order and criteria order are part of the request.
    private static String json(Object value) {
        StringBuilder b = new StringBuilder();
        writeJson(b, value);
        return b.toString();
    }

    private static void writeJson(StringBuilder b, Object value) {
        if (value == null) { b.append("null"); return; }
        if (value instanceof CharSequence || value instanceof Character) { Grants.quote(b, value.toString()); return; }
        if (value instanceof Boolean) { b.append(value.toString()); return; }
        if (value instanceof Number) {
            Number n = (Number) value;
            if (n instanceof BigDecimal) b.append(((BigDecimal) n).stripTrailingZeros().toPlainString());
            else if (n instanceof Double || n instanceof Float) {
                double d = n.doubleValue();
                if (Double.isNaN(d) || Double.isInfinite(d)) Grants.quote(b, n.toString());
                else if (d == Math.rint(d) && Math.abs(d) < 1e15) b.append((long) d);
                else b.append(BigDecimal.valueOf(d).stripTrailingZeros().toPlainString());
            } else b.append(n.toString());
            return;
        }
        if (value instanceof Map) {
            b.append('{');
            boolean first = true;
            for (Map.Entry<?,?> e : ((Map<?,?>) value).entrySet()) {
                if (!first) b.append(',');
                first = false;
                Grants.quote(b, String.valueOf(e.getKey()));
                b.append(':');
                writeJson(b, e.getValue());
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
                writeJson(b, o);
            }
            b.append(']');
            return;
        }
        if (value.getClass().isArray()) {
            b.append('[');
            int n = java.lang.reflect.Array.getLength(value);
            for (int i = 0; i < n; i++) {
                if (i > 0) b.append(',');
                writeJson(b, java.lang.reflect.Array.get(value, i));
            }
            b.append(']');
            return;
        }
        Grants.quote(b, String.valueOf(value));
    }
}
