package nl.fiechtor.agent;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.*;

// Pure-Java record of what the router did with one message: outcome, reason, timings and the
// decision and extraction models' answers. Kept per session in <profile>/route-log/, shown in
// the chat and in Settings, never given to the model. Never holds keys, headers or tokens;
// a locked-phone command is kept without its words.
final class RouteTrace {
    static final String ACTED = "acted", SCHEDULED = "scheduled", MODEL = "model",
        REFUSED = "refused", SKIPPED = "skipped";
    static final int MAX_PER_SESSION = 200, MAX_SESSIONS = 200;
    private static final Object LOCK = new Object();

    private RouteTrace() {}

    static LinkedHashMap<String,Object> start(String utterance, String source, long atMillis) {
        LinkedHashMap<String,Object> t = new LinkedHashMap<>();
        t.put("at", atMillis);
        t.put("source", source);
        t.put("utterance", utterance == null ? "" : utterance);
        return t;
    }

    static LinkedHashMap<String,Object> call(String model, long ms, DecisionsClient.Reply reply) {
        LinkedHashMap<String,Object> c = new LinkedHashMap<>();
        c.put("model", model == null ? "" : model);
        if (ms >= 0) c.put("ms", ms);
        if (reply == null) c.put("error", ms < 0 ? "No answer yet." : "No answer.");
        else {
            c.put("status", reply.status);
            if (reply.ok()) c.put("answers", reply.answers);
            else c.put("error", reply.error);
        }
        return c;
    }

    // One line per question: the choice with how sure the model was, or the value it read.
    static List<String> answers(Object answers) {
        ArrayList<String> out = new ArrayList<>();
        if (!(answers instanceof Map)) return out;
        for (Map.Entry<?,?> e : new TreeMap<Object,Object>((Map<?,?>) answers).entrySet()) {
            Object value = e.getValue();
            String text = Grants.canonical(value);
            if (value instanceof Map) {
                Map<?,?> a = (Map<?,?>) value;
                Object choice = a.get("choice"), sure = null;
                Object probabilities = a.get("probabilities");
                if (probabilities instanceof Map) sure = ((Map<?,?>) probabilities).get(choice);
                if (sure == null) sure = a.get("confidence");
                if (choice != null) text = String.valueOf(choice);
                else if (a.containsKey("value")) text = String.valueOf(a.get("value"));
                if (sure instanceof Number)
                    text += String.format(Locale.US, " (%.2f)", ((Number) sure).doubleValue());
            }
            out.add(e.getKey() + ": " + text);
        }
        return out;
    }

    static String title(Map<?,?> t) {
        String outcome = text(t.get("outcome"));
        String what = ACTED.equals(outcome) ? "handled it"
            : SCHEDULED.equals(outcome) ? "scheduled it"
            : MODEL.equals(outcome) ? "handed to the model"
            : REFUSED.equals(outcome) ? "refused" : "skipped";
        return "Router · " + what;
    }

    static String reason(String code) {
        if (code == null || code.isEmpty()) return "";
        if (code.startsWith("router_error_")) return "The router failed (" + code.substring(13) + ").";
        switch (code) {
            case "engine_not_ready": return "The engine was not ready.";
            case "profile_missing": return "The profile no longer exists.";
            case "home_assistant_server_missing": return "No Home Assistant server is set in Settings > Routing.";
            case "home_assistant_server_key_error": return "The Home Assistant token is unavailable.";
            case "home_assistant_server_not_selected": return "This profile does not have the Home Assistant server picked.";
            case "routing_disabled": return "“Route simple commands” is off for this profile.";
            case "long_message": return "Long or multi-line messages go straight to the model.";
            case "decision_provider_unavailable": return "The decision model's provider is unavailable.";
            case "decision_model_unset": return "No decision model is set in Settings > Routing.";
            case "routing_deadline": return "Routing ran out of time.";
            case "decision_model_timed_out": return "The decision model timed out.";
            case "decision_model_failed": return "The decision model request failed.";
            case "extraction_provider_unavailable": return "A value was needed but the extraction model is not set up.";
            case "extraction_model_timed_out": return "The extraction model timed out.";
            case "extraction_model_failed": return "The extraction model request failed.";
            case "router_handed_to_llm": return "Not a clear home command, or the model was not sure enough.";
            case "router_no_action": return "Nothing to do for this command.";
            case "tools_not_granted": return "A needed tool is not granted to this profile.";
            default: return code;
        }
    }

    static String details(Map<?,?> t) {
        StringBuilder b = new StringBuilder();
        String why = reason(text(t.get("reason")));
        if (!why.isEmpty()) b.append(why).append('\n');
        if (t.get("ms") instanceof Number) b.append("Took ").append(seconds(t.get("ms")));
        if (t.get("homeMs") instanceof Number)
            b.append(", reading the home ").append(seconds(t.get("homeMs")));
        if (t.get("devices") instanceof Number)
            b.append(" (").append(t.get("devices")).append(" devices)");
        if (t.get("ms") instanceof Number) b.append('\n');
        model(b, "Decision", t.get("decision"));
        model(b, "Extraction", t.get("extraction"));
        return b.toString().trim();
    }

    private static void model(StringBuilder b, String name, Object raw) {
        if (!(raw instanceof Map)) return;
        Map<?,?> c = (Map<?,?>) raw;
        b.append(name).append(" model ").append(text(c.get("model")));
        if (c.get("ms") instanceof Number) b.append(", ").append(seconds(c.get("ms")));
        if (Boolean.TRUE.equals(c.get("unused"))) b.append(", not needed");
        b.append('\n');
        if (c.get("error") != null) {
            b.append("  ").append(text(c.get("error")));
            if (c.get("status") instanceof Number && ((Number) c.get("status")).intValue() > 0)
                b.append(" [HTTP ").append(((Number) c.get("status")).intValue()).append(']');
            b.append('\n');
        }
        for (String line : answers(c.get("answers"))) b.append("  ").append(line).append('\n');
    }

    // The newest records first, as shown in Settings.
    static String report(List<Map<String,Object>> traces) {
        StringBuilder b = new StringBuilder();
        SimpleDateFormat time = new SimpleDateFormat("d MMM HH:mm:ss", Locale.US);
        for (Map<String,Object> t : traces) {
            if (b.length() > 0) b.append("\n\n");
            long at = t.get("at") instanceof Number ? ((Number) t.get("at")).longValue() : 0;
            b.append(time.format(new Date(at))).append(" · ").append(text(t.get("source")))
                .append(" · ").append(title(t).substring("Router · ".length())).append('\n');
            String said = text(t.get("utterance"));
            if (!said.isEmpty()) b.append('“').append(said).append("”\n");
            b.append(details(t));
        }
        return b.toString();
    }

    static void append(File profileDir, String sessionId, Map<String,Object> trace) {
        synchronized (LOCK) {
            File dir = new File(profileDir, "route-log");
            if (!dir.isDirectory() && !dir.mkdirs()) return;
            File file = file(profileDir, sessionId);
            List<Map<String,Object>> all = read(file);
            all.add(trace);
            while (all.size() > MAX_PER_SESSION) all.remove(0);
            StringBuilder b = new StringBuilder();
            for (Map<String,Object> t : all) b.append(Grants.canonical(t)).append('\n');
            try (Writer out = new OutputStreamWriter(new FileOutputStream(file), StandardCharsets.UTF_8)) {
                out.write(b.toString());
            } catch (IOException ignored) {}
            File[] files = dir.listFiles();
            if (files == null || files.length <= MAX_SESSIONS) return;
            File oldest = files[0];
            for (File f : files) if (f.lastModified() < oldest.lastModified()) oldest = f;
            oldest.delete();
        }
    }

    static List<Map<String,Object>> session(File profileDir, String sessionId) {
        synchronized (LOCK) { return read(file(profileDir, sessionId)); }
    }

    static List<Map<String,Object>> recent(File profilesDir, int limit) {
        ArrayList<Map<String,Object>> out = new ArrayList<>();
        synchronized (LOCK) {
            File[] profiles = profilesDir.listFiles();
            if (profiles != null) for (File profile : profiles) {
                File[] files = new File(profile, "route-log").listFiles();
                if (files != null) for (File f : files) out.addAll(read(f));
            }
        }
        Collections.sort(out, (a, b) -> Long.compare(at(b), at(a)));
        return out.size() > limit ? new ArrayList<>(out.subList(0, limit)) : out;
    }

    static void delete(File profileDir, String sessionId) {
        synchronized (LOCK) { file(profileDir, sessionId).delete(); }
    }

    static void clear(File profilesDir) {
        synchronized (LOCK) {
            File[] profiles = profilesDir.listFiles();
            if (profiles != null) for (File profile : profiles) {
                File[] files = new File(profile, "route-log").listFiles();
                if (files != null) for (File f : files) f.delete();
            }
        }
    }

    private static File file(File profileDir, String sessionId) {
        String name = sessionId == null || sessionId.isEmpty() ? "other"
            : sessionId.replaceAll("[^A-Za-z0-9._-]", "_");
        return new File(new File(profileDir, "route-log"), name + ".jsonl");
    }

    private static List<Map<String,Object>> read(File file) {
        ArrayList<Map<String,Object>> out = new ArrayList<>();
        if (!file.isFile()) return out;
        try (BufferedReader in = new BufferedReader(new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            String line;
            while ((line = in.readLine()) != null) {
                Map<String,Object> t = Json.object(line);
                if (t != null) out.add(t);
            }
        } catch (IOException ignored) {}
        return out;
    }

    private static long at(Map<String,Object> t) {
        return t.get("at") instanceof Number ? ((Number) t.get("at")).longValue() : 0;
    }
    private static String text(Object value) { return value instanceof String ? (String) value : ""; }
    private static String seconds(Object ms) {
        return String.format(Locale.US, "%.1f s", ((Number) ms).doubleValue() / 1000);
    }
}
