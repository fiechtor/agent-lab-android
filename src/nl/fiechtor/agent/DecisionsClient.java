package nl.fiechtor.agent;

import java.io.*;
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
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("Enter a valid provider base URL.");
        }
        if (timeoutMs <= 0) throw new IllegalArgumentException("Timeout must be positive.");
        this.key = apiKey == null ? "" : apiKey.trim();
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
        byte[] data = Grants.canonical(body).getBytes(StandardCharsets.UTF_8);
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) url.openConnection();
            c.setRequestMethod("POST");
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(timeoutMs);
            c.setReadTimeout(timeoutMs);
            c.setUseCaches(false);
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            c.setRequestProperty("Accept", "application/json");
            if (!key.isEmpty()) c.setRequestProperty("Authorization", "Bearer " + key);
            try (OutputStream out = c.getOutputStream()) { out.write(data); }
            int status = c.getResponseCode();
            String text = "";
            InputStream stream = status >= 200 && status < 300 ? c.getInputStream() : c.getErrorStream();
            if (stream != null) try (InputStream in = stream) { text = read(in); }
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
            return failure(message == null || message.trim().isEmpty()
                ? "The provider could not be reached." : "The provider could not be reached: " + clean(message), 0);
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
        if (detail == null) detail = text;
        detail = clean(detail);
        if (detail.length() > 300) detail = detail.substring(0, 300) + "…";
        return detail.isEmpty() ? "HTTP " + status + "." : "HTTP " + status + ": " + detail;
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

    private static String read(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int n;
        while ((n = in.read(buffer)) != -1) {
            if (out.size() + n > MAX_BYTES) throw new IOException("The provider's answer is too large.");
            out.write(buffer, 0, n);
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }
}
