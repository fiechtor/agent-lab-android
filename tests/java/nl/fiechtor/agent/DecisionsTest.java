package nl.fiechtor.agent;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.Executors;

public class DecisionsTest {
    static int checks = 0;
    static void check(boolean ok, String message) {
        checks++;
        if (!ok) throw new AssertionError(message);
    }
    static void equal(Object expected, Object actual, String message) {
        check(expected == null ? actual == null : expected.equals(actual), message + " (expected " + expected + ", got " + actual + ")");
    }
    interface Action { void run() throws Exception; }
    static String refused(Action action, String message) {
        try { action.run(); }
        catch (Exception e) { checks++; return String.valueOf(e.getMessage()); }
        throw new AssertionError(message);
    }

    static Map<String,Object> choice(String... criteria) {
        LinkedHashMap<String,Object> out = new LinkedHashMap<>();
        out.put("type", "choice");
        out.put("instructions", "Choose one");
        LinkedHashMap<String,String> map = new LinkedHashMap<>();
        for (int i = 0; i < criteria.length; i += 2) map.put(criteria[i], criteria[i + 1]);
        out.put("criteria", map);
        return out;
    }

    static Map<String,Object> extract(String type, String instructions, Map<String,Object> criteria) {
        LinkedHashMap<String,Object> out = new LinkedHashMap<>();
        out.put("type", type);
        out.put("instructions", instructions);
        if (criteria != null) out.put("criteria", criteria);
        return out;
    }

    static LinkedHashMap<String,Object> questions() {
        LinkedHashMap<String,Object> out = new LinkedHashMap<>();
        out.put("gate", choice("command", "A clear instruction", "other", "Anything else"));
        LinkedHashMap<String,Object> number = new LinkedHashMap<>();
        number.put("unit", "percent");
        number.put("integer", true);
        out.put("brightness", extract("extract_number", "The brightness in percent.", number));
        LinkedHashMap<String,Object> duration = new LinkedHashMap<>();
        duration.put("unit", "seconds");
        out.put("duration", extract("extract_duration", "The length of time stated.", duration));
        out.put("clock", extract("extract_time", "The clock time.", null));
        return out;
    }

    public static void main(String[] args) throws Exception {
        requestsAndAnswers();
        refusalsAndErrors();
        timeoutAndDown();
        badArguments();
        System.out.println("PASS: DecisionsTest " + checks + " checks");
    }

    static void requestsAndAnswers() throws Exception {
        List<Map<String,Object>> bodies = Collections.synchronizedList(new ArrayList<Map<String,Object>>());
        List<String> seen = Collections.synchronizedList(new ArrayList<String>());
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r);
            t.setDaemon(true);
            return t;
        }));
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            byte[] raw = exchange.getRequestBody().readAllBytes();
            String body = new String(raw, StandardCharsets.UTF_8);
            Map<String,Object> parsed = Json.object(body);
            seen.add(exchange.getRequestMethod() + " " + path + " "
                + exchange.getRequestHeaders().getFirst("Authorization") + " "
                + exchange.getRequestHeaders().getFirst("Content-Type"));
            if (parsed != null) bodies.add(parsed);
            String answer;
            if (path.equals("/ok/decisions")) {
                answer = "{\"model\":\"m\",\"answers\":{"
                    + "\"gate\":{\"type\":\"choice\",\"choice\":\"command\",\"probabilities\":{\"command\":0.91,\"other\":0.09},\"confidence\":0.91},"
                    + "\"brightness\":{\"type\":\"extract_number\",\"value\":30,\"confidence\":0.88,\"p_null\":0.02},"
                    + "\"duration\":{\"type\":\"extract_duration\",\"value\":10,\"unit\":\"minutes\",\"confidence\":0.9},"
                    + "\"clock\":{\"type\":\"extract_time\",\"value\":\"2026-12-25T23:00:00Z\",\"confidence\":0.9},"
                    + "\"extra\":{\"type\":\"refusal\"}},"
                    + "\"usage\":{\"input_tokens\":900,\"output_tokens\":0,\"cost\":0.00009}}";
            } else if (path.equals("/keyless/decisions")) {
                answer = "{\"answers\":{\"gate\":{\"type\":\"choice\",\"choice\":\"other\",\"confidence\":0.7}}}";
            } else {
                answer = "{\"answers\":{}}";
            }
            byte[] bytes = answer.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            DecisionsClient client = new DecisionsClient(base + "/ok/", "sk-test");
            DecisionsClient.Reply reply = client.ask("google/gemini-decision-2", "Previous command: none\nNew utterance: kitchen on",
                questions());
            check(reply.ok(), "successful reply: " + reply.error);
            equal(200, reply.status, "status");
            equal(5, reply.answers.size(), "all answers kept");
            Map<?,?> gate = (Map<?,?>) reply.answers.get("gate");
            equal("choice", gate.get("type"), "choice type");
            equal("command", gate.get("choice"), "choice value");
            equal(0.91, ((Number) ((Map<?,?>) gate.get("probabilities")).get("command")).doubleValue(), "probability kept");
            equal(0.91, ((Number) gate.get("confidence")).doubleValue(), "confidence kept");
            Map<?,?> brightness = (Map<?,?>) reply.answers.get("brightness");
            equal(30.0, ((Number) brightness.get("value")).doubleValue(), "number value kept");
            equal(0.02, ((Number) brightness.get("p_null")).doubleValue(), "p_null kept");
            Map<?,?> duration = (Map<?,?>) reply.answers.get("duration");
            equal(10.0, ((Number) duration.get("value")).doubleValue(), "duration value kept");
            equal("minutes", duration.get("unit"), "duration unit kept");
            equal("2026-12-25T23:00:00Z", ((Map<?,?>) reply.answers.get("clock")).get("value"), "clock value kept");
            equal("refusal", ((Map<?,?>) reply.answers.get("extra")).get("type"), "per-question refusal kept");

            equal("POST /ok/decisions Bearer sk-test application/json", seen.get(0), "request line");
            Map<String,Object> body = bodies.get(0);
            equal(3, body.size(), "request body has model, state and questions");
            equal("google/gemini-decision-2", body.get("model"), "model sent");
            equal("Previous command: none\nNew utterance: kitchen on", body.get("state"), "state sent");
            Map<?,?> sent = (Map<?,?>) body.get("questions");
            equal("choice", ((Map<?,?>) sent.get("gate")).get("type"), "choice question sent");
            Map<?,?> sentCriteria = (Map<?,?>) ((Map<?,?>) sent.get("gate")).get("criteria");
            equal("A clear instruction", sentCriteria.get("command"), "choice criterion sent");
            Map<?,?> brightnessSent = (Map<?,?>) sent.get("brightness");
            equal("extract_number", brightnessSent.get("type"), "extraction question sent");
            Map<?,?> numberCriteria = (Map<?,?>) brightnessSent.get("criteria");
            equal(Boolean.TRUE, numberCriteria.get("integer"), "boolean criterion sent as JSON boolean");
            equal("percent", numberCriteria.get("unit"), "unit criterion sent");
            check(!((Map<?,?>) sent.get("clock")).containsKey("criteria"), "extract_time has no criteria");

            DecisionsClient keyless = new DecisionsClient(base + "/keyless", "");
            check(keyless.ask("m", "s", questions()).ok(), "keyless provider works");
            equal("POST /keyless/decisions null application/json", seen.get(1), "no Authorization header without a key");
        } finally { server.stop(0); }
    }

    static void refusalsAndErrors() throws Exception {
        List<String> seen = Collections.synchronizedList(new ArrayList<String>());
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r);
            t.setDaemon(true);
            return t;
        }));
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            exchange.getRequestBody().readAllBytes();
            seen.add(path + " " + exchange.getRequestHeaders().getFirst("Authorization"));
            String answer;
            int status = 200;
            if (path.equals("/refuse/decisions")) {
                answer = "{\"answers\":{\"gate\":{\"type\":\"refusal\"}}}";
            } else if (path.equals("/bad/decisions")) {
                status = 400;
                answer = "{\"error\":{\"code\":400,\"message\":\"does not accept extract_number questions\"}}";
            } else if (path.equals("/echo/decisions")) {
                status = 401;
                answer = "{\"error\":{\"code\":401,\"message\":\"bad key sk-secret-123\"}}";
            } else if (path.equals("/garbage/decisions")) {
                answer = "not json";
            } else if (path.equals("/noanswers/decisions")) {
                answer = "{\"model\":\"m\"}";
            } else if (path.equals("/badanswer/decisions")) {
                answer = "{\"answers\":{\"gate\":\"not a map\"}}";
            } else if (path.equals("/redirect/decisions")) {
                status = 307;
                answer = "";
                exchange.getResponseHeaders().add("Location", "/target/decisions");
            } else if (path.equals("/target/decisions")) {
                answer = "{\"answers\":{}}";
            } else {
                answer = "{\"answers\":{}}";
            }
            byte[] bytes = answer.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, status == 307 ? -1 : bytes.length);
            if (status != 307) exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            DecisionsClient.Reply refusedAnswer = new DecisionsClient(base + "/refuse", "k").ask("m", "s", questions());
            check(refusedAnswer.ok(), "a per-question refusal is still a valid reply: " + refusedAnswer.error);
            equal("refusal", ((Map<?,?>) refusedAnswer.answers.get("gate")).get("type"), "refusal type kept");

            DecisionsClient.Reply bad = new DecisionsClient(base + "/bad", "k").ask("m", "s", questions());
            check(!bad.ok(), "HTTP 400 is an error");
            equal(400, bad.status, "HTTP 400 status");
            check(bad.error.contains("400") && bad.error.contains("does not accept extract_number questions"),
                "error carries status and provider message: " + bad.error);
            check(bad.answers.isEmpty(), "failed reply has no answers");

            DecisionsClient.Reply echoed = new DecisionsClient(base + "/echo", "sk-secret-123").ask("m", "s", questions());
            check(!echoed.ok(), "HTTP 401 is an error");
            equal(401, echoed.status, "HTTP 401 status");
            check(!echoed.error.contains("sk-secret-123"), "the key is never echoed in an error: " + echoed.error);
            check(echoed.error.contains("[redacted]"), "the key is redacted from server text: " + echoed.error);

            DecisionsClient.Reply garbage = new DecisionsClient(base + "/garbage", "k").ask("m", "s", questions());
            check(!garbage.ok(), "non-JSON is an error");
            equal(200, garbage.status, "malformed body keeps status");
            check(garbage.error.contains("did not answer with JSON"), "says the body is not JSON: " + garbage.error);

            DecisionsClient.Reply noAnswers = new DecisionsClient(base + "/noanswers", "k").ask("m", "s", questions());
            check(!noAnswers.ok() && noAnswers.error.contains("no answers"), "missing answers is an error: " + noAnswers.error);

            DecisionsClient.Reply badAnswer = new DecisionsClient(base + "/badanswer", "k").ask("m", "s", questions());
            check(!badAnswer.ok() && badAnswer.error.contains("invalid answer for gate"),
                "non-object answer is an error: " + badAnswer.error);

            seen.clear();
            DecisionsClient.Reply redirect = new DecisionsClient(base + "/redirect", "sk-redirect").ask("m", "s", questions());
            check(!redirect.ok() && redirect.status == 307, "redirect is not followed");
            check(redirect.error.contains("redirects"), "says it redirects: " + redirect.error);
            check(!redirect.error.contains("sk-redirect"), "key not in redirect error");
            for (String s : seen) check(!s.startsWith("/target/"), "the redirect target is never requested: " + seen);
        } finally { server.stop(0); }
    }

    static void timeoutAndDown() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r);
            t.setDaemon(true);
            return t;
        }));
        server.createContext("/", exchange -> {
            try {
                exchange.getRequestBody().readAllBytes();
                Thread.sleep(700);
                byte[] bytes = "{\"answers\":{\"gate\":{\"type\":\"choice\",\"choice\":\"other\"}}}".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
            } catch (Exception ignored) {
            } finally { exchange.close(); }
        });
        server.start();
        String base;
        try {
            base = "http://127.0.0.1:" + server.getAddress().getPort() + "/slow";
            long start = System.nanoTime();
            DecisionsClient.Reply reply = new DecisionsClient(base, "sk-timeout", 150).ask("m", "s", questions());
            long tookMs = (System.nanoTime() - start) / 1000000L;
            check(!reply.ok(), "a slow provider times out");
            equal(0, reply.status, "timeout has no HTTP status");
            check(reply.error.contains("Timed out"), "timeout message: " + reply.error);
            check(!reply.error.contains("sk-timeout"), "no key in timeout message");
            check(tookMs < 650, "client stops at its timeout, took " + tookMs + "ms");
        } finally { server.stop(0); }
        DecisionsClient.Reply down = new DecisionsClient(base, "sk-down").ask("m", "s", questions());
        check(!down.ok(), "a server that is down fails");
        equal(0, down.status, "connection failure has no HTTP status");
        check(down.error.contains("could not be reached"), "says it could not be reached: " + down.error);
        check(!down.error.contains("sk-down"), "no key in connection error");
    }

    static void badArguments() {
        refused(() -> new DecisionsClient("", "k"), "empty base refused");
        refused(() -> new DecisionsClient("http://example.com/v1", "k"), "cleartext remote base refused");
        refused(() -> new DecisionsClient("https://example.com/v1?x=1", "k"), "query base refused");
        refused(() -> new DecisionsClient("https://user:pass@example.com/v1", "k"), "user info base refused");
        refused(() -> new DecisionsClient("https://example.com/v1#f", "k"), "fragment base refused");
        refused(() -> new DecisionsClient("not a url", "k"), "invalid base refused");
        refused(() -> new DecisionsClient("https://example.com/v1", "k", 0), "non-positive timeout refused");
        DecisionsClient client = new DecisionsClient("https://example.com/v1", "k");
        refused(() -> client.ask("", "s", questions()), "empty model refused");
        refused(() -> client.ask("m", "s", Collections.<String,Object>emptyMap()), "empty questions refused");
        refused(() -> client.ask("m", "s", null), "null questions refused");
    }
}
