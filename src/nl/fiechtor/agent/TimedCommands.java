package nl.fiechtor.agent;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

// Pure-Java schedule of timed routed commands and their pending results. The phone arms the
// alarms; this keeps the record across restarts, cancels entries and decides what may still run.
final class TimedCommands {
    // A command never runs more than this long after its time, and Home Assistant is retried for it.
    static final long WINDOW_MS = 120000L;
    static final long RETRY_MS = 10000L;
    static final String ACCESS_MISSING_MESSAGE =
        "Not run: Alarms & reminders access is missing. Allow it in Settings > Routing and schedule the command again.";
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm");

    static final class Entry {
        String id = "";
        String profileId = "", profileName = "";
        String sessionPath = "", sessionId = "";
        String utterance = "";
        String serverId = "";
        int serverRevision;
        String tool = "";       // Home Assistant MCP tool name, e.g. intent__HassTurnOn
        String engineTool = ""; // engine name, e.g. mcp__home_assistant__intent__HassTurnOn
        Map<String,Object> args = new LinkedHashMap<>();
        LinkedHashMap<String,String> canonical = new LinkedHashMap<>();
        LinkedHashMap<String,String> display = new LinkedHashMap<>();
        long dueAt;
        boolean askConfirmed;
        boolean inFlight;
        boolean undo;           // this entry switches back a temporary duration
        boolean restricted;     // created by a restricted wake command; no confirmation allowed later
        WakeGuard.Speaker speaker = WakeGuard.Speaker.MISMATCH;

        Entry copy() {
            Entry e = new Entry();
            e.id = id; e.profileId = profileId; e.profileName = profileName; e.sessionPath = sessionPath;
            e.sessionId = sessionId; e.utterance = utterance; e.serverId = serverId; e.serverRevision = serverRevision;
            e.tool = tool; e.engineTool = engineTool;
            e.args = copyMap(args);
            e.canonical = new LinkedHashMap<>(canonical);
            e.display = new LinkedHashMap<>(display);
            e.dueAt = dueAt; e.askConfirmed = askConfirmed; e.inFlight = inFlight; e.undo = undo;
            e.restricted = restricted;
            e.speaker = speaker;
            if (e.restricted) { e.sessionPath = ""; e.sessionId = ""; e.utterance = ""; }
            return e;
        }
    }

    static final class Result {
        String id = "";
        String profileId = "", profileName = "";
        String sessionPath = "", sessionId = "";
        String utterance = "";
        String tool = "", engineTool = "";
        Map<String,Object> args = new LinkedHashMap<>();
        LinkedHashMap<String,String> canonical = new LinkedHashMap<>();
        LinkedHashMap<String,String> display = new LinkedHashMap<>();
        String state = ChatModel.State.NOT_RUN.name();
        String message = "";
        boolean maybeHappened, partial, undo, restricted;
        WakeGuard.Speaker speaker = WakeGuard.Speaker.MISMATCH;
        long dueAt, finishedAt;

        Result copy() {
            Result r = new Result();
            r.id = id; r.profileId = profileId; r.profileName = profileName; r.sessionPath = sessionPath;
            r.sessionId = sessionId; r.utterance = utterance; r.tool = tool; r.engineTool = engineTool;
            r.args = copyMap(args);
            r.canonical = new LinkedHashMap<>(canonical);
            r.display = new LinkedHashMap<>(display);
            r.state = state; r.message = message; r.maybeHappened = maybeHappened; r.partial = partial;
            r.undo = undo; r.restricted = restricted; r.speaker = speaker;
            r.dueAt = dueAt; r.finishedAt = finishedAt;
            if (r.restricted) { r.sessionPath = ""; r.sessionId = ""; r.utterance = ""; }
            return r;
        }

        boolean ok() { return ChatModel.State.DONE.name().equals(state); }
        boolean progressed() { return ok() || partial; }

        // The details shape the chat model and route.js already understand.
        LinkedHashMap<String,Object> details() {
            LinkedHashMap<String,Object> details = new LinkedHashMap<>();
            details.put("routeId", "timed-" + id);
            details.put("utterance", utterance);
            details.put("timedResult", Boolean.TRUE);
            LinkedHashMap<String,Object> call = new LinkedHashMap<>();
            call.put("callId", "timed-" + id);
            call.put("tool", engineTool);
            call.put("args", args);
            call.put("state", state);
            call.put("output", message);
            call.put("reason", ok() ? "" : message);
            ArrayList<Object> calls = new ArrayList<>();
            calls.add(call);
            details.put("calls", calls);
            details.put("answer", message);
            details.put("maybeHappened", maybeHappened);
            details.put("partial", partial);
            return details;
        }
    }

    private final File file;
    private final ArrayList<Entry> entries = new ArrayList<>();
    private final ArrayList<Result> results = new ArrayList<>();

    TimedCommands(File file) {
        this.file = file;
        load();
    }

    synchronized List<Entry> entries() {
        ArrayList<Entry> out = new ArrayList<>();
        for (Entry e : entries) out.add(e.copy());
        return out;
    }

    synchronized Entry find(String id) {
        Entry e = internal(id);
        return e == null ? null : e.copy();
    }

    synchronized boolean contains(String id) { return internal(id) != null; }

    synchronized List<Result> results() {
        ArrayList<Result> out = new ArrayList<>();
        for (Result r : results) out.add(r.copy());
        return out;
    }

    synchronized void add(Entry entry) throws IOException {
        if (entry == null || entry.id == null || entry.id.isEmpty()) throw new IOException("The timed command has no id.");
        Entry copy = entry.copy();
        internalRemove(copy.id);
        entries.add(copy);
        save();
    }

    // Removes one waiting entry. A call already in flight is not cancelled.
    synchronized boolean cancel(String id) throws IOException {
        Entry e = internal(id);
        if (e == null || e.inFlight) return false;
        entries.remove(e);
        save();
        return true;
    }

    // Moves an undo to run after its primary call returned, without changing confirmation state.
    synchronized boolean reschedule(String id, long dueAt) throws IOException {
        Entry e = internal(id);
        if (e == null || e.inFlight) return false;
        e.dueAt = dueAt;
        save();
        return true;
    }

    // Links an entry to the command and session it came from, once that command may be recorded.
    // A restricted entry is never linked.
    synchronized void attach(String id, String sessionPath, String sessionId, String utterance) throws IOException {
        Entry e = internal(id);
        if (e == null || e.restricted) return;
        e.sessionPath = sessionPath == null ? "" : sessionPath;
        e.sessionId = sessionId == null ? "" : sessionId;
        e.utterance = utterance == null ? "" : utterance;
        save();
    }

    // Removes every scheduled command and pending result of a deleted profile.
    synchronized List<Entry> cancelProfile(String profileId) throws IOException {
        ArrayList<Entry> removed = new ArrayList<>();
        for (Entry e : new ArrayList<>(entries))
            if (Objects.equals(profileId, e.profileId)) { entries.remove(e); removed.add(e.copy()); }
        boolean changed = !removed.isEmpty();
        Iterator<Result> it = results.iterator();
        while (it.hasNext()) {
            if (Objects.equals(profileId, it.next().profileId)) { it.remove(); changed = true; }
        }
        if (changed) save();
        return removed;
    }

    synchronized boolean markInFlight(String id) throws IOException {
        Entry e = internal(id);
        if (e == null || e.inFlight) return false;
        e.inFlight = true;
        save();
        return true;
    }

    synchronized void clearInFlight(String id) throws IOException {
        Entry e = internal(id);
        if (e == null || !e.inFlight) return;
        e.inFlight = false;
        save();
    }

    synchronized boolean complete(String id, Result result) throws IOException {
        Entry e = internal(id);
        if (e == null) return false;
        entries.remove(e);
        // Without a command text it belongs to no chat; only its notification is shown.
        if (result != null && !e.restricted && !result.restricted && !result.utterance.isEmpty()) {
            Result copy = result.copy();
            if (copy.id == null || copy.id.isEmpty()) copy.id = id;
            results.add(copy);
        }
        save();
        return true;
    }

    // Exact-alarm access was withdrawn: waiting entries can no longer run, so report them
    // now with that reason rather than waiting for the inexact backstop and blaming lateness.
    // Active runs and in-flight calls are left to complete normally.
    synchronized List<Result> accessMissing(long now, Set<String> activeIds) throws IOException {
        ArrayList<Result> made = new ArrayList<>();
        boolean changed = false;
        for (Entry e : new ArrayList<>(entries)) {
            if (activeIds != null && activeIds.contains(e.id)) continue;
            if (e.inFlight) continue;
            entries.remove(e);
            Result r = result(e, ChatModel.State.NOT_RUN.name(), ACCESS_MISSING_MESSAGE, now);
            if (!e.restricted && !r.utterance.isEmpty()) results.add(r);
            made.add(r.copy());
            changed = true;
        }
        if (changed) save();
        return made;
    }

    // After a restart or app start: an entry left in flight may already have reached Home
    // Assistant, so it is never run again; one more than two minutes late is missed.
    synchronized List<Result> reconcile(long now, Set<String> activeIds) throws IOException {
        ArrayList<Result> made = new ArrayList<>();
        boolean changed = false;
        for (Entry e : new ArrayList<>(entries)) {
            if (activeIds != null && activeIds.contains(e.id)) continue;
            if (e.inFlight) {
                entries.remove(e);
                Result r = result(e, ChatModel.State.UNKNOWN.name(),
                    "Outcome unknown: the scheduled command may have run before the app interrupted it; it was not run again.",
                    now, true, false);
                if (!e.restricted && !r.utterance.isEmpty()) results.add(r);
                made.add(r.copy());
                changed = true;
            } else if (expired(e, now)) {
                entries.remove(e);
                Result r = result(e, ChatModel.State.NOT_RUN.name(),
                    "Not run: the scheduled command was more than two minutes overdue.", now);
                if (!e.restricted && !r.utterance.isEmpty()) results.add(r);
                made.add(r.copy());
                changed = true;
            }
        }
        if (changed) save();
        return made;
    }

    synchronized List<Result> takeResults(String profileId, String sessionPath) throws IOException {
        return takeResults(profileId, sessionPath, "");
    }

    synchronized List<Result> takeResults(String profileId, String sessionPath, String sessionId) throws IOException {
        String path = sessionPath == null ? "" : sessionPath;
        String sid = sessionId == null ? "" : sessionId;
        ArrayList<Result> taken = new ArrayList<>();
        Iterator<Result> it = results.iterator();
        while (it.hasNext()) {
            Result r = it.next();
            String rp = r.sessionPath == null ? "" : r.sessionPath;
            boolean sameSession = !sid.isEmpty() && sid.equals(r.sessionId);
            if (Objects.equals(profileId, r.profileId) && (path.equals(rp) || sameSession)) {
                if (!r.restricted) taken.add(r.copy());
                it.remove();
            }
        }
        if (!taken.isEmpty()) save();
        return taken;
    }

    private Entry internal(String id) {
        if (id == null) return null;
        for (Entry e : entries) if (id.equals(e.id)) return e;
        return null;
    }

    private void internalRemove(String id) {
        Entry e = internal(id);
        if (e != null) entries.remove(e);
    }

    // ---- policy helpers

    static long deadline(Entry e) { return e.dueAt + WINDOW_MS; }

    // More than two minutes overdue, so it must not run.
    static boolean expired(Entry e, long now) { return now - e.dueAt > WINDOW_MS; }

    // Null when the profile may still run this tool now; otherwise the reason it may not.
    static String checkGrant(Store.Profile profile, String engineTool, boolean askConfirmed) {
        if (profile == null) return "the profile no longer exists.";
        String level = profile.grants.get(engineTool);
        if (!Store.GRANT_ASK.equals(level) && !Store.GRANT_ALLOW.equals(level))
            return "this profile is not granted the " + engineTool + " tool.";
        if (Store.GRANT_ASK.equals(level) && !askConfirmed)
            return "the " + engineTool + " tool now needs a confirmation that was not given when the command was given.";
        return null;
    }

    static Result result(Entry e, String state, String message, long now) {
        return result(e, state, message, now, false, false);
    }

    static Result result(Entry e, String state, String message, long now, boolean maybeHappened, boolean partial) {
        Result r = new Result();
        r.maybeHappened = maybeHappened; r.partial = partial;
        r.id = e.id == null || e.id.isEmpty() ? UUID.randomUUID().toString() : e.id;
        r.profileId = e.profileId; r.profileName = e.profileName;
        r.sessionPath = e.restricted ? "" : e.sessionPath;
        r.sessionId = e.restricted ? "" : e.sessionId;
        r.utterance = e.restricted ? "" : e.utterance; r.tool = e.tool; r.engineTool = e.engineTool;
        r.args = copyMap(e.args);
        r.canonical = new LinkedHashMap<>(e.canonical);
        r.display = new LinkedHashMap<>(e.display);
        r.state = state == null ? ChatModel.State.NOT_RUN.name() : state;
        r.undo = e.undo;
        r.restricted = e.restricted;
        r.speaker = e.speaker;
        r.message = messageFor(e.undo, r.state, message, maybeHappened);
        r.dueAt = e.dueAt; r.finishedAt = now;
        return r;
    }

    // An undo's result says what undo action failed and tells the owner to switch it back
    // by hand, rather than suggesting the original timed command be scheduled again.
    static String messageFor(boolean undo, String state, String message, boolean maybeHappened) {
        if (!undo || ChatModel.State.DONE.name().equals(state)) return message == null ? "" : message;
        String m = message == null ? "" : message.trim();
        if (m.equals(ACCESS_MISSING_MESSAGE))
            return "Not run: Alarms & reminders access is missing. Allow it in Settings > Routing; "
                + "this undo did not happen, so switch it back by hand.";
        if (m.contains("by hand")) return m;
        String advice = maybeHappened || ChatModel.State.UNKNOWN.name().equals(state)
            ? "Check and switch it back by hand if needed." : "Switch it back by hand.";
        if (m.isEmpty()) return advice;
        boolean ended = m.endsWith(".") || m.endsWith("!") || m.endsWith("?");
        return m + (ended ? " " : ". ") + advice;
    }

    static String clock(long millis) { return clock(millis, ZoneId.systemDefault()); }

    static String clock(long millis, ZoneId zone) {
        return ZonedDateTime.ofInstant(Instant.ofEpochMilli(millis), zone == null ? ZoneId.systemDefault() : zone).format(CLOCK);
    }

    // Whether the instant falls on the next local calendar day.
    static boolean tomorrow(long millis, long now, ZoneId zone) {
        ZoneId z = zone == null ? ZoneId.systemDefault() : zone;
        return Instant.ofEpochMilli(millis).atZone(z).toLocalDate()
            .equals(Instant.ofEpochMilli(now).atZone(z).toLocalDate().plusDays(1));
    }

    static boolean isTomorrow(long millis) {
        return tomorrow(millis, System.currentTimeMillis(), ZoneId.systemDefault());
    }

    // "at 19:00" today, "tomorrow at 07:00" tomorrow.
    static String at(long millis) { return at(millis, System.currentTimeMillis(), ZoneId.systemDefault()); }

    static String at(long millis, long now, ZoneId zone) {
        return tomorrow(millis, now, zone) ? "tomorrow at " + clock(millis, zone) : "at " + clock(millis, zone);
    }

    // "19:00" today, "tomorrow at 07:00" tomorrow, for phrases after "for".
    static String forTime(long millis) { return forTime(millis, System.currentTimeMillis(), ZoneId.systemDefault()); }

    static String forTime(long millis, long now, ZoneId zone) {
        return tomorrow(millis, now, zone) ? "tomorrow at " + clock(millis, zone) : clock(millis, zone);
    }

    // ---- persistence

    @SuppressWarnings("unchecked")
    private void load() {
        if (file == null || !file.isFile()) return;
        try {
            String text = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
            if (text.trim().isEmpty()) return;
            Map<String,Object> root = Json.object(text);
            if (root == null) return;
            Object rawEntries = root.get("entries");
            if (rawEntries instanceof List) for (Object raw : (List<Object>) rawEntries) {
                Entry e = decodeEntry(raw);
                if (e != null && !e.id.isEmpty()) entries.add(e);
            }
            Object rawResults = root.get("results");
            if (rawResults instanceof List) for (Object raw : (List<Object>) rawResults) {
                Result r = decodeResult(raw);
                if (r != null && !r.id.isEmpty() && !r.restricted) results.add(r);
            }
        } catch (IOException | RuntimeException ignored) {
            // A corrupt schedule must not crash the app; nothing is run from it.
        }
    }

    private void save() throws IOException {
        if (file == null) return;
        LinkedHashMap<String,Object> root = new LinkedHashMap<>();
        ArrayList<Object> es = new ArrayList<>();
        for (Entry e : entries) es.add(encodeEntry(e));
        ArrayList<Object> rs = new ArrayList<>();
        for (Result r : results) rs.add(encodeResult(r));
        root.put("entries", es);
        root.put("results", rs);
        AtomicFiles.write(file, Grants.canonical(root));
    }

    private static LinkedHashMap<String,Object> encodeEntry(Entry e) {
        LinkedHashMap<String,Object> m = new LinkedHashMap<>();
        m.put("id", e.id);
        m.put("profileId", e.profileId);
        m.put("profileName", e.profileName);
        if (!e.restricted) {
            m.put("sessionPath", e.sessionPath);
            m.put("sessionId", e.sessionId);
            m.put("utterance", e.utterance);
        }
        m.put("serverId", e.serverId);
        m.put("serverRevision", e.serverRevision);
        m.put("tool", e.tool);
        m.put("engineTool", e.engineTool);
        m.put("args", e.args);
        m.put("canonical", e.canonical);
        m.put("display", e.display);
        m.put("dueAt", e.dueAt);
        m.put("askConfirmed", e.askConfirmed);
        m.put("inFlight", e.inFlight);
        m.put("undo", e.undo);
        m.put("restricted", e.restricted);
        m.put("speaker", speakerName(e.speaker));
        return m;
    }

    private static LinkedHashMap<String,Object> encodeResult(Result r) {
        LinkedHashMap<String,Object> m = new LinkedHashMap<>();
        m.put("id", r.id);
        m.put("profileId", r.profileId);
        m.put("profileName", r.profileName);
        if (!r.restricted) {
            m.put("sessionPath", r.sessionPath);
            m.put("sessionId", r.sessionId);
            m.put("utterance", r.utterance);
        }
        m.put("tool", r.tool);
        m.put("engineTool", r.engineTool);
        m.put("args", r.args);
        m.put("canonical", r.canonical);
        m.put("display", r.display);
        m.put("state", r.state);
        m.put("message", r.message);
        m.put("maybeHappened", r.maybeHappened);
        m.put("partial", r.partial);
        m.put("undo", r.undo);
        m.put("restricted", r.restricted);
        m.put("speaker", speakerName(r.speaker));
        m.put("dueAt", r.dueAt);
        m.put("finishedAt", r.finishedAt);
        return m;
    }

    @SuppressWarnings("unchecked")
    private static Entry decodeEntry(Object raw) {
        if (!(raw instanceof Map)) return null;
        Map<String,Object> m = (Map<String,Object>) raw;
        Entry e = new Entry();
        e.id = str(m.get("id"));
        e.profileId = str(m.get("profileId"));
        e.profileName = str(m.get("profileName"));
        e.sessionPath = str(m.get("sessionPath"));
        e.sessionId = str(m.get("sessionId"));
        e.utterance = str(m.get("utterance"));
        e.serverId = str(m.get("serverId"));
        e.serverRevision = (int) num(m.get("serverRevision"), 0);
        e.tool = str(m.get("tool"));
        e.engineTool = str(m.get("engineTool"));
        e.args = mapOf(m.get("args"));
        e.canonical = stringMap(m.get("canonical"));
        e.display = stringMap(m.get("display"));
        e.dueAt = num(m.get("dueAt"), 0);
        e.askConfirmed = Boolean.TRUE.equals(m.get("askConfirmed"));
        e.inFlight = Boolean.TRUE.equals(m.get("inFlight"));
        e.undo = Boolean.TRUE.equals(m.get("undo"));
        e.restricted = Boolean.TRUE.equals(m.get("restricted"));
        e.speaker = parseSpeaker(str(m.get("speaker")));
        if (e.restricted) { e.sessionPath = ""; e.sessionId = ""; e.utterance = ""; }
        return e.id.isEmpty() ? null : e;
    }

    @SuppressWarnings("unchecked")
    private static Result decodeResult(Object raw) {
        if (!(raw instanceof Map)) return null;
        Map<String,Object> m = (Map<String,Object>) raw;
        Result r = new Result();
        r.id = str(m.get("id"));
        r.profileId = str(m.get("profileId"));
        r.profileName = str(m.get("profileName"));
        r.sessionPath = str(m.get("sessionPath"));
        r.sessionId = str(m.get("sessionId"));
        r.utterance = str(m.get("utterance"));
        r.tool = str(m.get("tool"));
        r.engineTool = str(m.get("engineTool"));
        r.args = mapOf(m.get("args"));
        r.canonical = stringMap(m.get("canonical"));
        r.display = stringMap(m.get("display"));
        r.state = str(m.get("state"));
        if (r.state.isEmpty()) r.state = ChatModel.State.NOT_RUN.name();
        r.message = str(m.get("message"));
        r.maybeHappened = Boolean.TRUE.equals(m.get("maybeHappened"));
        r.partial = Boolean.TRUE.equals(m.get("partial"));
        r.undo = Boolean.TRUE.equals(m.get("undo"));
        r.restricted = Boolean.TRUE.equals(m.get("restricted"));
        r.speaker = parseSpeaker(str(m.get("speaker")));
        if (r.restricted) { r.sessionPath = ""; r.sessionId = ""; r.utterance = ""; }
        r.dueAt = num(m.get("dueAt"), 0);
        r.finishedAt = num(m.get("finishedAt"), 0);
        return r.id.isEmpty() ? null : r;
    }

    private static String speakerName(WakeGuard.Speaker speaker) {
        return speaker == null ? WakeGuard.Speaker.MISMATCH.name() : speaker.name();
    }

    private static WakeGuard.Speaker parseSpeaker(String value) {
        if (WakeGuard.Speaker.MATCH.name().equals(value)) return WakeGuard.Speaker.MATCH;
        if (WakeGuard.Speaker.NOT_TRAINED.name().equals(value)) return WakeGuard.Speaker.NOT_TRAINED;
        return WakeGuard.Speaker.MISMATCH;
    }

    private static String str(Object value) { return value instanceof String ? (String) value : ""; }

    private static long num(Object value, long fallback) {
        if (value instanceof Number) return ((Number) value).longValue();
        if (value instanceof String) try { return Long.parseLong((String) value); } catch (NumberFormatException ignored) {}
        return fallback;
    }

    private static Map<String,Object> copyMap(Map<String,Object> source) {
        LinkedHashMap<String,Object> out = new LinkedHashMap<>();
        if (source == null) return out;
        for (Map.Entry<String,Object> e : source.entrySet()) out.put(e.getKey(), copyValue(e.getValue()));
        return out;
    }

    @SuppressWarnings("unchecked")
    private static Object copyValue(Object value) {
        if (value instanceof Map) return copyMap((Map<String,Object>) value);
        if (value instanceof List) {
            ArrayList<Object> out = new ArrayList<>();
            for (Object item : (List<Object>) value) out.add(copyValue(item));
            return out;
        }
        return value;
    }

    @SuppressWarnings("unchecked")
    private static Map<String,Object> mapOf(Object raw) {
        if (!(raw instanceof Map)) return new LinkedHashMap<>();
        return copyMap((Map<String,Object>) raw);
    }

    @SuppressWarnings("unchecked")
    private static LinkedHashMap<String,String> stringMap(Object raw) {
        LinkedHashMap<String,String> out = new LinkedHashMap<>();
        if (!(raw instanceof Map)) return out;
        for (Map.Entry<String,Object> e : ((Map<String,Object>) raw).entrySet())
            out.put(String.valueOf(e.getKey()), e.getValue() instanceof String ? (String) e.getValue() : String.valueOf(e.getValue()));
        return out;
    }
}
