package nl.fiechtor.agent;

import java.util.*;

// Pure-Java summary of the todo extension's task list for the one line above the message box.
final class Todos {
    static final class Task {
        final int id;
        final String subject, status;
        Task(int id, String subject, String status) {
            this.id = id;
            this.subject = subject == null ? "" : subject;
            this.status = status == null ? "pending" : status;
        }
        boolean done() { return "completed".equals(status); }
        boolean active() { return "in_progress".equals(status); }
        boolean deleted() { return "deleted".equals(status); }
    }

    private Todos() {}

    static List<Task> visible(List<Task> tasks) {
        ArrayList<Task> out = new ArrayList<>();
        if (tasks == null) return out;
        for (Task t : tasks) if (t != null && !t.deleted()) out.add(t);
        return out;
    }

    // "3 of 7 · Book the train": completed of all open and done tasks, then the current one.
    static String line(List<Task> tasks) {
        List<Task> shown = visible(tasks);
        if (shown.isEmpty()) return "";
        int done = 0;
        Task current = null;
        for (Task t : shown) {
            if (t.done()) done++;
            else if (current == null || (t.active() && !current.active())) current = t;
        }
        return done + " of " + shown.size() + (current == null ? "" : " · " + current.subject);
    }

    static String mark(Task task) {
        if (task == null) return "";
        if (task.done()) return "✓";
        if (task.active()) return "●";
        return "○";
    }
}
