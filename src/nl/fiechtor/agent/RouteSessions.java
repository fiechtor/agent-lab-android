package nl.fiechtor.agent;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Instant;
import java.util.*;

// App-side journal for routed commands whose record is not safely in the Pi session file yet.
// Pi creates a new session file only after a user or assistant message, and route context is
// sent asynchronously; the journal is materialized after the engine closes or on the next app
// start, creating a session file or appending only route records the Pi file does not contain.
final class RouteSessions {
    static final String JOURNAL_DIR = ".route-journal";
    private static final String SUFFIX = ".journal";

    private RouteSessions() {}

    static final class Materialized {
        final File file;
        final String title;
        final long time;
        Materialized(File file, String title, long time) {
            this.file = file; this.title = title == null ? "" : title; this.time = time;
        }
    }

    private static final class CustomEntry {
        final String id, line, routeId;
        CustomEntry(String id, String line, String routeId) {
            this.id = id; this.line = line; this.routeId = routeId;
        }
    }

    private static File journalDir(File profileDir) {
        return new File(profileDir, JOURNAL_DIR);
    }

    private static File journalFile(File profileDir, String sessionName) {
        return new File(journalDir(profileDir), sessionName + SUFFIX);
    }

    private static Map<String,Object> loadJournal(File file) {
        if (file == null || !file.isFile()) return null;
        try {
            byte[] bytes = Files.readAllBytes(file.toPath());
            return Json.object(new String(bytes, StandardCharsets.UTF_8));
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static String string(Object value) { return value instanceof String ? (String) value : ""; }

    private static String routeId(Object details) {
        if (!(details instanceof Map)) return "";
        return string(((Map<?,?>) details).get("routeId"));
    }

    private static String readString(File file) throws IOException {
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }

    // Existing Pi session entries: route ids already present and the current leaf id.
    private static String existingRouteIds(String content, Set<String> ids, Set<String> entryIds) {
        String last = null;
        for (String line : content.split("\r?\n")) {
            if (line.trim().isEmpty()) continue;
            Map<String,Object> entry = Json.object(line);
            if (entry == null) continue;
            if (entry.get("id") instanceof String) {
                String id = (String) entry.get("id");
                entryIds.add(id);
                last = id;
            }
            if ("custom_message".equals(entry.get("type"))
                    && "agentlab-route".equals(entry.get("customType"))) {
                String rid = routeId(entry.get("details"));
                if (!rid.isEmpty()) ids.add(rid);
            }
        }
        return last;
    }

    private static boolean fileHasRoute(File target, String routeId) {
        if (routeId == null || routeId.isEmpty() || !target.isFile()) return false;
        try {
            Set<String> ids = new HashSet<>();
            existingRouteIds(readString(target), ids, new HashSet<String>());
            return ids.contains(routeId);
        } catch (IOException e) {
            return false;
        }
    }

    // Records one completed routed record. If the Pi file already contains this routeId (route.js
    // wrote it), nothing is stored; otherwise it stays in the journal even when the session file
    // exists but has not received the asynchronous route command before the engine closes.
    static boolean record(File profileDir, File sessionsDir, String sessionPath, String sessionId,
            String cwd, String utterance, String context, Map<?,?> details, long timeMs) {
        if (profileDir == null || sessionsDir == null || !SessionPaths.isInside(sessionsDir, sessionPath)
                || context == null || context.isEmpty()) return false;
        File target = new File(sessionPath);
        String name = target.getName();
        if (name.isEmpty() || name.contains("/") || name.contains("\\")) return false;
        String rid = routeId(details);
        if (target.isFile() && !rid.isEmpty() && fileHasRoute(target, rid)) return true;
        File file = journalFile(profileDir, name);
        Map<String,Object> journal = loadJournal(file);
        if (journal == null) {
            journal = new LinkedHashMap<>();
            journal.put("sessionName", name);
            journal.put("sessionId", sessionId == null ? "" : sessionId);
            journal.put("cwd", cwd == null ? "" : cwd);
            journal.put("title", utterance == null ? "" : utterance);
            journal.put("time", timeMs);
            journal.put("entries", new ArrayList<Object>());
        }
        if (string(journal.get("sessionId")).isEmpty() && sessionId != null && !sessionId.isEmpty())
            journal.put("sessionId", sessionId);
        if (string(journal.get("cwd")).isEmpty() && cwd != null && !cwd.isEmpty())
            journal.put("cwd", cwd);
        if (string(journal.get("title")).isEmpty() && utterance != null && !utterance.isEmpty())
            journal.put("title", utterance);
        Object oldTime = journal.get("time");
        if (!(oldTime instanceof Number) || ((Number) oldTime).longValue() < timeMs)
            journal.put("time", timeMs);
        Object entriesValue = journal.get("entries");
        List<Object> entries;
        if (entriesValue instanceof List) {
            @SuppressWarnings("unchecked") List<Object> list = (List<Object>) entriesValue;
            entries = list;
        } else {
            entries = new ArrayList<>();
            journal.put("entries", entries);
        }
        boolean already = false;
        if (!rid.isEmpty()) for (Object raw : entries) {
            if (raw instanceof Map && rid.equals(routeId(((Map<?,?>) raw).get("details")))) {
                already = true;
                break;
            }
        }
        if (!already) {
            LinkedHashMap<String,Object> entry = new LinkedHashMap<>();
            entry.put("time", timeMs);
            entry.put("utterance", utterance == null ? "" : utterance);
            entry.put("context", context);
            entry.put("details", details == null ? Collections.<String,Object>emptyMap() : details);
            entries.add(entry);
        }
        try {
            AtomicFiles.write(file, Grants.canonical(journal));
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    // Writes target sessionPath from its journal if needed, then removes the journal.
    // Returns the target file, or null when there is no pending record.
    static File materialize(File profileDir, File sessionsDir, String sessionPath) {
        Materialized m = materializeResult(profileDir, sessionsDir, sessionPath);
        return m == null ? null : m.file;
    }

    static Materialized materializeResult(File profileDir, File sessionsDir, String sessionPath) {
        if (profileDir == null || sessionsDir == null || !SessionPaths.isInside(sessionsDir, sessionPath)) return null;
        File target = new File(sessionPath);
        String name = target.getName();
        if (name.isEmpty() || name.contains("/") || name.contains("\\")) return null;
        File file = journalFile(profileDir, name);
        if (!file.isFile()) return null;
        Map<String,Object> journal = loadJournal(file);
        if (journal == null) return null;
        Object entriesValue = journal.get("entries");
        if (!(entriesValue instanceof List)) return null;
        List<?> entries = (List<?>) entriesValue;
        if (entries.isEmpty()) { file.delete(); return null; }
        String sessionId = string(journal.get("sessionId"));
        if (sessionId.isEmpty()) sessionId = sessionIdFromName(name);
        String cwd = string(journal.get("cwd"));
        String title = string(journal.get("title"));
        long time = journal.get("time") instanceof Number ? ((Number) journal.get("time")).longValue() : System.currentTimeMillis();

        String existing = "";
        if (target.isFile()) {
            try { existing = readString(target); } catch (IOException e) { return null; }
        }
        Set<String> presentRoutes = new HashSet<>();
        Set<String> usedIds = new HashSet<>();
        String parent = existingRouteIds(existing, presentRoutes, usedIds);
        StringBuilder added = new StringBuilder();
        int addedCount = 0, index = 0;
        for (Object raw : entries) {
            if (!(raw instanceof Map)) continue;
            Map<?,?> entry = (Map<?,?>) raw;
            String context = string(entry.get("context"));
            if (context.isEmpty()) continue;
            String rid = routeId(entry.get("details"));
            index++;
            if (!rid.isEmpty() && presentRoutes.contains(rid)) continue;
            long entryTime = entry.get("time") instanceof Number ? ((Number) entry.get("time")).longValue() : time;
            CustomEntry custom = buildCustom(sessionId, index, entryTime, rid, context,
                entry.get("details") instanceof Map ? entry.get("details") : Collections.emptyMap(), parent, usedIds);
            added.append(custom.line).append('\n');
            parent = custom.id;
            presentRoutes.add(rid);
            addedCount++;
        }
        if (addedCount == 0) {
            file.delete();
            return null;
        }
        try {
            if (existing.isEmpty()) {
                long firstTime = time;
                if (entries.get(0) instanceof Map && ((Map<?,?>) entries.get(0)).get("time") instanceof Number)
                    firstTime = ((Number) ((Map<?,?>) entries.get(0)).get("time")).longValue();
                LinkedHashMap<String,Object> header = new LinkedHashMap<>();
                header.put("type", "session");
                header.put("version", 3);
                header.put("id", sessionId);
                header.put("timestamp", Instant.ofEpochMilli(firstTime).toString());
                header.put("cwd", cwd);
                AtomicFiles.write(target, Grants.canonical(header) + "\n" + added.toString());
            } else {
                String separator = existing.endsWith("\n") || existing.isEmpty() ? "" : "\n";
                AtomicFiles.write(target, existing + separator + added.toString());
            }
        } catch (IOException e) {
            return null;
        }
        file.delete();
        return new Materialized(target, title, time);
    }

    private static CustomEntry buildCustom(String sessionId, int index, long timeMs, String rid,
            String context, Object details, String parent, Set<String> usedIds) {
        String id = idFor(sessionId, index, timeMs);
        int bump = index;
        while (!usedIds.add(id)) {
            bump++;
            id = idFor(sessionId, bump, timeMs);
        }
        LinkedHashMap<String,Object> custom = new LinkedHashMap<>();
        custom.put("type", "custom_message");
        custom.put("customType", "agentlab-route");
        custom.put("content", context);
        custom.put("display", false);
        custom.put("details", details);
        custom.put("id", id);
        custom.put("parentId", parent);
        custom.put("timestamp", Instant.ofEpochMilli(timeMs).toString());
        return new CustomEntry(id, Grants.canonical(custom), rid);
    }

    private static String sessionIdFromName(String name) {
        String stem = name.endsWith(".jsonl") ? name.substring(0, name.length() - 6) : name;
        int underscore = stem.lastIndexOf('_');
        return underscore >= 0 && underscore + 1 < stem.length() ? stem.substring(underscore + 1) : stem;
    }

    private static String idFor(String sessionId, int index, long timeMs) {
        String base = sessionId + ":" + index + ":" + timeMs;
        return McpServers.sha256(base).substring(0, 8);
    }

    // Materializes every pending routed-only session for one profile (app start, after a crash)
    // and records their titles/times in the profile's session index.
    static List<Materialized> materializeAll(File profileDir, File sessionsDir, SessionIndex index) {
        ArrayList<Materialized> out = new ArrayList<>();
        File dir = journalDir(profileDir);
        File[] files = dir == null ? null : dir.listFiles();
        if (files == null) return out;
        for (File file : files) {
            if (file == null || !file.isFile() || !file.getName().endsWith(SUFFIX)) continue;
            String name = file.getName().substring(0, file.getName().length() - SUFFIX.length());
            File target = new File(sessionsDir, name);
            if (!SessionPaths.isInside(sessionsDir, target.getPath())) { file.delete(); continue; }
            Materialized m = materializeResult(profileDir, sessionsDir, target.getPath());
            if (m == null) continue;
            out.add(m);
            if (index != null) index.touch(m.file.getName(), m.title, m.time);
        }
        return out;
    }
}
