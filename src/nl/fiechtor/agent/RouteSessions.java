package nl.fiechtor.agent;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Instant;
import java.util.*;

// App-side journal for routed commands in a session Pi has not written yet. Pi creates a new
// session file only after a user or assistant message, so a routed-only session (for example
// from Wake Router) would otherwise vanish on switch or restart. The journal is materialized
// into a valid Pi JSONL session once the engine is closed or on the next app start.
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

    // Adds one completed routed record for sessionPath. When Pi already wrote the session file,
    // route.js persisted the custom message itself; a stale journal is removed and nothing is stored.
    static boolean record(File profileDir, File sessionsDir, String sessionPath, String sessionId,
            String cwd, String utterance, String context, Map<?,?> details, long timeMs) {
        if (profileDir == null || sessionsDir == null || !SessionPaths.isInside(sessionsDir, sessionPath)
                || context == null || context.isEmpty()) return false;
        File target = new File(sessionPath);
        if (target.isFile()) {
            File stale = journalFile(profileDir, target.getName());
            if (stale.isFile()) stale.delete();
            return true;
        }
        String name = target.getName();
        if (name.isEmpty() || name.contains("/") || name.contains("\\")) return false;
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
        LinkedHashMap<String,Object> entry = new LinkedHashMap<>();
        entry.put("time", timeMs);
        entry.put("utterance", utterance == null ? "" : utterance);
        entry.put("context", context);
        entry.put("details", details == null ? Collections.<String,Object>emptyMap() : details);
        entries.add(entry);
        try {
            AtomicFiles.write(file, Grants.canonical(journal));
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    // Writes target sessionPath from its journal if the file still does not exist, then removes
    // the journal. Returns the target file, or null when there is no pending record.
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
        if (target.isFile()) { file.delete(); return null; }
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
        long firstTime = time;
        StringBuilder out = new StringBuilder();
        LinkedHashMap<String,Object> header = new LinkedHashMap<>();
        header.put("type", "session");
        header.put("version", 3);
        header.put("id", sessionId);
        if (entries.get(0) instanceof Map && ((Map<?,?>) entries.get(0)).get("time") instanceof Number)
            firstTime = ((Number) ((Map<?,?>) entries.get(0)).get("time")).longValue();
        header.put("timestamp", Instant.ofEpochMilli(firstTime).toString());
        header.put("cwd", cwd);
        out.append(Grants.canonical(header)).append('\n');
        String parent = null;
        int index = 0;
        for (Object raw : entries) {
            if (!(raw instanceof Map)) continue;
            Map<?,?> entry = (Map<?,?>) raw;
            String context = string(entry.get("context"));
            if (context.isEmpty()) continue;
            Object details = entry.get("details") instanceof Map ? entry.get("details") : Collections.emptyMap();
            long entryTime = entry.get("time") instanceof Number ? ((Number) entry.get("time")).longValue() : time;
            String id = idFor(sessionId, index++, entryTime);
            LinkedHashMap<String,Object> custom = new LinkedHashMap<>();
            custom.put("type", "custom_message");
            custom.put("customType", "agentlab-route");
            custom.put("content", context);
            custom.put("display", false);
            custom.put("details", details);
            custom.put("id", id);
            custom.put("parentId", parent);
            custom.put("timestamp", Instant.ofEpochMilli(entryTime).toString());
            out.append(Grants.canonical(custom)).append('\n');
            parent = id;
        }
        if (parent == null) { file.delete(); return null; }
        try {
            AtomicFiles.write(target, out.toString());
        } catch (IOException e) {
            return null;
        }
        file.delete();
        return new Materialized(target, title, time);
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
            if (target.isFile()) { file.delete(); continue; }
            Materialized m = materializeResult(profileDir, sessionsDir, target.getPath());
            if (m == null) continue;
            out.add(m);
            if (index != null) index.touch(m.file.getName(), m.title, m.time);
        }
        return out;
    }
}
