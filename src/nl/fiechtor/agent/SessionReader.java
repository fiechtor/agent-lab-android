package nl.fiechtor.agent;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

// Pure-Java reader behind the two session tools. It reads the profile's own session files
// (never the current one) and shows the owner's messages, the replies and one line per tool
// call; no tool results and no thinking. The app serves the text, so the agent never gets a path.
final class SessionReader {
    static final int PART_CHARS = 4000, DEFAULT_LIMIT = 10, MAX_LIMIT = 30;

    private SessionReader() {}

    static final class Entry {
        final String speaker, text;
        Entry(String speaker, String text) { this.speaker = speaker; this.text = text; }
    }

    private static String date(long time) {
        return java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(new Date(time));
    }

    private static String oneLine(String value, int max) {
        if (value == null) return "";
        String line = value.replace("\r", " ").replace("\n", " ").trim();
        return line.length() <= max ? line : line.substring(0, max - 1) + "…";
    }

    private static boolean sameFile(File file, String path) {
        if (file == null || path == null || path.isEmpty()) return false;
        return file.getAbsolutePath().equals(new File(path).getAbsolutePath());
    }

    // Entries of the active branch, oldest first: the tree in a session file can hold abandoned branches.
    static List<Map<String,Object>> branch(File file) {
        ArrayList<Map<String,Object>> entries = new ArrayList<>();
        if (file == null || !file.isFile()) return entries;
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.trim().isEmpty()) continue;
                Map<String,Object> entry = Json.object(line);
                if (entry != null && entry.get("id") instanceof String) entries.add(entry);
            }
        } catch (IOException | RuntimeException e) {
            return entries;
        }
        if (entries.isEmpty()) return entries;
        LinkedHashMap<String,Map<String,Object>> byId = new LinkedHashMap<>();
        for (Map<String,Object> entry : entries) byId.put((String) entry.get("id"), entry);
        ArrayDeque<Map<String,Object>> path = new ArrayDeque<>();
        HashSet<String> seen = new HashSet<>();
        Map<String,Object> current = entries.get(entries.size() - 1);
        while (current != null && seen.add((String) current.get("id"))) {
            path.addFirst(current);
            Object parent = current.get("parentId");
            current = parent instanceof String ? byId.get(parent) : null;
        }
        return new ArrayList<>(path);
    }

    static String text(Object content) {
        if (content == null) return "";
        if (content instanceof String) return (String) content;
        if (!(content instanceof List)) return String.valueOf(content);
        StringBuilder out = new StringBuilder();
        for (Object block : (List<?>) content) {
            if (!(block instanceof Map)) continue;
            Map<?,?> map = (Map<?,?>) block;
            if (!"text".equals(map.get("type"))) continue;
            Object value = map.get("text");
            if (value == null) continue;
            if (out.length() > 0) out.append('\n');
            out.append(value);
        }
        return out.toString();
    }

    // The readable part of one message entry: owner messages, replies and tool calls.
    static List<Entry> messageEntries(Map<String,Object> message) {
        ArrayList<Entry> out = new ArrayList<>();
        if (message == null) return out;
        Object role = message.get("role");
        if ("user".equals(role)) {
            String text = Voice.ownerText(text(message.get("content"))).trim();
            if (!text.isEmpty()) out.add(new Entry("You", text));
            return out;
        }
        if (!"assistant".equals(role)) return out;
        Object content = message.get("content");
        if (content instanceof String) {
            String text = ((String) content).trim();
            if (!text.isEmpty()) out.add(new Entry("Assistant", text));
            return out;
        }
        if (!(content instanceof List)) return out;
        StringBuilder reply = new StringBuilder();
        for (Object block : (List<?>) content) {
            if (!(block instanceof Map)) continue;
            Map<?,?> map = (Map<?,?>) block;
            String type = String.valueOf(map.get("type"));
            if ("text".equals(type)) {
                Object value = map.get("text");
                if (value == null) continue;
                if (reply.length() > 0) reply.append('\n');
                reply.append(value);
            } else if ("toolCall".equals(type)) {
                if (reply.length() > 0) { out.add(new Entry("Assistant", reply.toString().trim())); reply.setLength(0); }
                String name = String.valueOf(map.get("name"));
                Object args = map.get("arguments");
                String shown = args instanceof Map || args instanceof List ? Grants.canonical(args) : String.valueOf(args);
                out.add(new Entry("Tool call", name + " " + oneLine(shown, 300)));
            }
        }
        if (reply.length() > 0) out.add(new Entry("Assistant", reply.toString().trim()));
        return out;
    }

    static List<Entry> transcript(File file) {
        ArrayList<Entry> out = new ArrayList<>();
        for (Map<String,Object> entry : branch(file)) {
            if ("custom_message".equals(entry.get("type")) && "agentlab-route".equals(entry.get("customType"))) {
                routedEntries(entry.get("details"), out);
                continue;
            }
            if (!"message".equals(entry.get("type"))) continue;
            Object message = entry.get("message");
            if (message instanceof Map) {
                @SuppressWarnings("unchecked") Map<String,Object> map = (Map<String,Object>) message;
                out.addAll(messageEntries(map));
            }
        }
        return out;
    }

    // A saved spoken routed command: its owner message, one line per call and the result.
    static void routedEntries(Object details, List<Entry> out) {
        if (!(details instanceof Map)) return;
        Map<?,?> map = (Map<?,?>) details;
        Object utterance = map.get("utterance");
        if (utterance instanceof String && !((String) utterance).trim().isEmpty())
            out.add(new Entry("You", ((String) utterance).trim()));
        Object calls = map.get("calls");
        if (calls instanceof List) for (Object raw : (List<?>) calls) {
            if (!(raw instanceof Map)) continue;
            Map<?,?> call = (Map<?,?>) raw;
            Object tool = call.get("tool");
            if (!(tool instanceof String) || ((String) tool).isEmpty()) continue;
            Object args = call.get("args");
            String shown = args instanceof Map || args instanceof List ? Grants.canonical(args) : String.valueOf(args);
            out.add(new Entry("Tool call", tool + " " + oneLine(shown, 300)));
        }
        Object answer = map.get("answer");
        if (answer instanceof String && !((String) answer).trim().isEmpty())
            out.add(new Entry("Assistant", ((String) answer).trim()));
    }

    private static String render(List<Entry> entries) {
        StringBuilder out = new StringBuilder();
        for (Entry entry : entries) {
            if (out.length() > 0) out.append('\n');
            out.append(entry.speaker).append(": ").append(entry.text);
        }
        return out.toString();
    }

    private static List<String> parts(List<Entry> entries) {
        ArrayList<String> parts = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (Entry entry : entries) {
            for (String piece : split(entry.speaker + ": " + entry.text)) {
                if (current.length() > 0 && current.length() + piece.length() + 1 > PART_CHARS) {
                    parts.add(current.toString());
                    current.setLength(0);
                }
                if (current.length() > 0) current.append('\n');
                current.append(piece);
            }
        }
        if (current.length() > 0) parts.add(current.toString());
        return parts;
    }

    // Splits one transcript line so no piece is longer than a part, preferring a space or newline near the limit.
    static List<String> split(String line) {
        ArrayList<String> out = new ArrayList<>();
        String rest = line == null ? "" : line;
        while (rest.length() > PART_CHARS) {
            int cut = PART_CHARS;
            for (int i = PART_CHARS; i > PART_CHARS / 2; i--) {
                char c = rest.charAt(i);
                if (c == '\n' || c == ' ') { cut = i + 1; break; }
            }
            out.add(rest.substring(0, cut));
            rest = rest.substring(cut);
        }
        if (!rest.isEmpty()) out.add(rest);
        return out;
    }

    static String search(File sessionDir, SessionIndex index, String query, int limit, String excludePath) {
        String q = query == null ? "" : query.trim();
        String lower = q.toLowerCase(Locale.ROOT);
        int max = limit <= 0 ? DEFAULT_LIMIT : Math.min(limit, MAX_LIMIT);
        List<SessionIndex.Session> sessions = index == null ? Collections.emptyList() : index.scan(sessionDir);
        StringBuilder out = new StringBuilder();
        int shown = 0;
        for (SessionIndex.Session session : sessions) {
            if (sameFile(session.file, excludePath)) continue;
            List<Entry> entries = transcript(session.file);
            String snippet = null;
            if (!lower.isEmpty()) {
                if (session.displayTitle().toLowerCase(Locale.ROOT).contains(lower)) snippet = "title matches";
                for (Entry entry : entries) {
                    String haystack = (entry.speaker + " " + entry.text).toLowerCase(Locale.ROOT);
                    if (!haystack.contains(lower)) continue;
                    snippet = entry.speaker + ": " + oneLine(entry.text, 160);
                    break;
                }
                if (snippet == null) continue;
            }
            shown++;
            out.append(shown).append(". ").append(session.displayTitle())
               .append(" · ").append(date(session.lastUsed))
               .append(" · ").append(session.file.getName()).append('\n');
            if (snippet != null && !"title matches".equals(snippet)) out.append("   ").append(snippet).append('\n');
            if (shown >= max) break;
        }
        if (shown == 0) {
            return lower.isEmpty()
                ? "No other sessions in this profile."
                : "No session in this profile matches \"" + q + "\".";
        }
        if (shown >= max) out.append("\nShowing the first ").append(max).append("; use a keyword or a higher limit for more.");
        return out.toString().trim();
    }

    static String read(File sessionDir, SessionIndex index, String id, int part, String excludePath) {
        SessionIndex.Session found = null;
        if (index != null && id != null && !id.isEmpty()) {
            for (SessionIndex.Session session : index.scan(sessionDir)) {
                if (session.file.getName().equals(id)) { found = session; break; }
            }
        }
        if (found == null) return "No session named \"" + id + "\" in this profile. Use search_sessions to list them.";
        if (sameFile(found.file, excludePath)) return "That is the current session; this tool reads the profile's other sessions.";
        List<Entry> entries = transcript(found.file);
        if (entries.isEmpty()) return "Session \"" + found.displayTitle() + "\" has nothing to read.";
        List<String> parts = parts(entries);
        int wanted = Math.max(1, Math.min(part, parts.size()));
        StringBuilder out = new StringBuilder();
        out.append("Session: ").append(found.displayTitle()).append(" (").append(date(found.lastUsed)).append(")\n");
        out.append("Part ").append(wanted).append(" of ").append(parts.size()).append('.');
        if (wanted < parts.size()) {
            out.append(" Call read_session again with session=\"").append(id).append("\" and part=").append(wanted + 1).append(" for more.");
        }
        out.append("\n\n").append(parts.get(wanted - 1));
        return out.toString();
    }

    // The latest todo list saved in a session, so the line above the message box survives a resume.
    static List<Todos.Task> lastTodoTasks(File file) {
        ArrayList<Todos.Task> out = new ArrayList<>();
        List<Map<String,Object>> entries = branch(file);
        for (int i = entries.size() - 1; i >= 0; i--) {
            Map<String,Object> entry = entries.get(i);
            if (!"message".equals(entry.get("type"))) continue;
            Object message = entry.get("message");
            if (!(message instanceof Map)) continue;
            Object details = ((Map<?,?>) message).get("details");
            if (!(details instanceof Map)) continue;
            Object tasks = ((Map<?,?>) details).get("tasks");
            if (!(tasks instanceof List)) continue;
            for (Object item : (List<?>) tasks) {
                if (!(item instanceof Map)) continue;
                Map<?,?> task = (Map<?,?>) item;
                Object id = task.get("id"), subject = task.get("subject"), status = task.get("status");
                if (!(id instanceof Number)) continue;
                out.add(new Todos.Task(((Number) id).intValue(), subject == null ? "" : String.valueOf(subject), status == null ? "" : String.valueOf(status)));
            }
            return out;
        }
        return out;
    }
}
