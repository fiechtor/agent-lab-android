package nl.fiechtor.agent;

import java.util.*;

// The unsaved changes of one Settings category or one profile. It is made of parts (one per
// form or record). A screen reads its values through sync, so it can be redrawn at any time.
final class SettingsDraft {
    // Async work that follows a save, such as restarting sessions. It must call done once.
    interface Step { void run(Runnable done); }
    static final class Problem {
        final String field, message;
        Problem(String field, String message) { this.field = field; this.message = message; }
    }
    static abstract class Saver {
        // True when the record this part edits no longer exists.
        boolean gone(Part part) { return false; }
        // Null when the part can be saved.
        Problem check(Part part) { return null; }
        // A question the owner must accept before this part is saved, or null.
        String question(Part part) { return null; }
        // The screen that shows this part, so an invalid field can be opened.
        String screen(Part part) { return null; }
        abstract Step save(Part part) throws Exception;
    }
    static final class Part {
        final String kind;
        String id;
        Saver saver;
        private final LinkedHashMap<String,String> saved = new LinkedHashMap<>();
        private final LinkedHashMap<String,String> now = new LinkedHashMap<>();
        private final HashSet<String> synced = new HashSet<>();
        private Part(String kind, String id) { this.kind = kind; this.id = id; }

        // The draft value of a field. An untouched field follows the stored value.
        String sync(String field, String stored) {
            String value = stored == null ? "" : stored;
            if (!now.containsKey(field) || now.get(field).equals(saved.get(field))) now.put(field, value);
            saved.put(field, value);
            synced.add(field);
            return now.get(field);
        }
        // A form that syncs all its fields brackets them with these, so that fields of
        // records that are gone do not stay in the draft.
        void startSync() { synced.clear(); }
        void endSync() { saved.keySet().retainAll(synced); now.keySet().retainAll(synced); }
        String get(String field) { String v = now.get(field); return v == null ? "" : v; }
        boolean on(String field) { return "1".equals(get(field)); }
        String saved(String field) { String v = saved.get(field); return v == null ? "" : v; }
        void set(String field, String value) {
            if (!saved.containsKey(field)) saved.put(field, "");
            now.put(field, value == null ? "" : value);
        }
        void reset(String field) { if (saved.containsKey(field)) now.put(field, saved.get(field)); }
        boolean changed(String field) { return !get(field).equals(saved(field)); }
        // Field names with the given prefix, for grants, picks and rules.
        List<String> fields(String prefix) {
            ArrayList<String> out = new ArrayList<>();
            for (String f : now.keySet()) if (f.startsWith(prefix)) out.add(f);
            return out;
        }
        int changes() {
            int n = 0;
            for (String f : now.keySet()) if (changed(f)) n++;
            return n;
        }
        private void commit() { saved.clear(); saved.putAll(now); }
    }
    static final class Result {
        // Set when nothing further was saved.
        Part part;
        Problem problem;
        final ArrayList<Step> steps = new ArrayList<>();
    }

    private final ArrayList<Part> parts = new ArrayList<>();

    Part find(String kind, String id) {
        for (Part p : parts) if (p.kind.equals(kind) && p.id.equals(id)) return p;
        return null;
    }
    Part part(String kind, String id) {
        Part p = find(kind, id);
        if (p == null) parts.add(p = new Part(kind, id));
        return p;
    }
    List<Part> parts(String kind) {
        ArrayList<Part> out = new ArrayList<>();
        for (Part p : parts) if (p.kind.equals(kind)) out.add(p);
        return out;
    }
    void remove(String kind, String id) {
        Part p = find(kind, id);
        if (p != null) parts.remove(p);
    }
    // Drops the parts of records that were removed elsewhere.
    void prune() {
        for (Iterator<Part> i = parts.iterator(); i.hasNext();) {
            Part p = i.next();
            if (p.saver != null && p.saver.gone(p)) i.remove();
        }
    }
    int changes() {
        int n = 0;
        for (Part p : parts) n += p.changes();
        return n;
    }
    List<String> questions() {
        ArrayList<String> out = new ArrayList<>();
        for (Part p : parts) {
            String q = p.changes() == 0 || p.saver == null ? null : p.saver.question(p);
            if (q != null) out.add(q);
        }
        return out;
    }
    // Every changed part is checked before the first one is saved.
    Result save() {
        Result result = new Result();
        ArrayList<Part> changed = new ArrayList<>();
        for (Part p : parts) if (p.changes() > 0 && p.saver != null) changed.add(p);
        for (Part p : changed) {
            Problem problem = p.saver.check(p);
            if (problem != null) { result.part = p; result.problem = problem; return result; }
        }
        for (Part p : changed) {
            try {
                Step step = p.saver.save(p);
                if (step != null) result.steps.add(step);
                p.commit();
            } catch (Exception e) {
                result.part = p;
                result.problem = new Problem("", e.getMessage() == null ? "Could not save." : e.getMessage());
                return result;
            }
        }
        return result;
    }
    // One step at a time: the app refuses a second session change while one is running.
    static void run(List<Step> steps, Runnable after) {
        if (steps.isEmpty()) { after.run(); return; }
        steps.get(0).run(() -> run(steps.subList(1, steps.size()), after));
    }
}
