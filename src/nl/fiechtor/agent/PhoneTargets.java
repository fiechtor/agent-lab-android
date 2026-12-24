package nl.fiechtor.agent;

import java.text.SimpleDateFormat;
import java.util.*;

// Pure-Java lookup model and change checks for phone tools that act on one notification, calendar
// event or contact. Android reads the target through Source; the confirmation sheet shows these
// details before asking and the same snapshot is checked again before the tool runs.
final class PhoneTargets {
    static final int CAL_ACCESS_CONTRIBUTOR = 500;
    static final String ROW_APP = "App";
    static final String ROW_NOTIFICATION_TITLE = "Notification title";
    static final String ROW_NOTIFICATION_TEXT = "Notification text";
    static final String ROW_NOTIFICATION_BUTTON = "Notification button";
    static final String ROW_EVENT_TITLE = "Event now";
    static final String ROW_EVENT_TIME = "Event time";
    static final String ROW_EVENT_REPEATS = "Event repeats";
    static final String ROW_CONTACT = "Contact now";
    static final String ROW_CONTACT_DELETES = "Also deletes";

    static final class Action {
        final String title;
        final boolean invokable;
        Action(String title, boolean invokable) { this.title = title; this.invokable = invokable; }
    }

    static final class Notification {
        final String key, packageName, appLabel, title, text, bigText, replyLabel, replyHint;
        final long postedAt;
        final boolean ownApp, repliable;
        final List<Action> actions;
        Notification(String key, String packageName, String appLabel, String title, String text, String bigText,
                long postedAt, boolean ownApp, boolean repliable, String replyLabel, String replyHint, List<Action> actions) {
            this.key = key; this.packageName = packageName; this.appLabel = appLabel;
            this.title = title; this.text = text; this.bigText = bigText;
            this.postedAt = postedAt; this.ownApp = ownApp; this.repliable = repliable;
            this.replyLabel = replyLabel; this.replyHint = replyHint;
            this.actions = actions == null ? Collections.<Action>emptyList() : actions;
        }
    }

    static final class Event {
        final long id, start;
        final Long end;
        final String title;
        final boolean allDay, recurring;
        final int accessLevel;
        Event(long id, String title, long start, Long end, boolean allDay, boolean recurring, int accessLevel) {
            this.id = id; this.title = title; this.start = start; this.end = end;
            this.allDay = allDay; this.recurring = recurring; this.accessLevel = accessLevel;
        }
    }

    static final class Contact {
        final long id, updated;
        final String name;
        Contact(long id, String name, long updated) { this.id = id; this.name = name; this.updated = updated; }
    }

    // Implemented by DroidTools on Android; tests fake it.
    interface Source {
        String notificationProblem();
        Notification notification(String key);
        Event event(long id);
        Contact contact(long id);
    }

    static final class Target {
        final String tool, snapshot;
        final LinkedHashMap<String,String> rows;
        final Map<String,Object> callArgs;
        final boolean repeats;
        Target(String tool, LinkedHashMap<String,String> rows, String snapshot, Map<String,Object> callArgs, boolean repeats) {
            this.tool = tool; this.rows = rows; this.snapshot = snapshot;
            this.callArgs = callArgs; this.repeats = repeats;
        }
    }

    static final class Result {
        final String error;
        final Target target;
        private Result(String error, Target target) { this.error = error; this.target = target; }
        static Result error(String error) { return new Result(error, null); }
        static Result found(Target target) { return new Result(null, target); }
    }

    static boolean needsTarget(String tool) {
        return (PhoneTools.PREFIX + "reply_to_notification").equals(tool)
            || (PhoneTools.PREFIX + "dismiss_notification").equals(tool)
            || (PhoneTools.PREFIX + "invoke_notification_action").equals(tool)
            || (PhoneTools.PREFIX + "update_event").equals(tool)
            || (PhoneTools.PREFIX + "delete_event").equals(tool)
            || (PhoneTools.PREFIX + "update_contact").equals(tool)
            || (PhoneTools.PREFIX + "delete_contact").equals(tool);
    }

    static Result resolve(String tool, Map<String,Object> args, Source source) {
        Map<String,Object> a = args == null ? Collections.<String,Object>emptyMap() : args;
        if ((PhoneTools.PREFIX + "reply_to_notification").equals(tool)
                || (PhoneTools.PREFIX + "dismiss_notification").equals(tool)
                || (PhoneTools.PREFIX + "invoke_notification_action").equals(tool))
            return resolveNotification(tool, a, source);
        if ((PhoneTools.PREFIX + "update_event").equals(tool) || (PhoneTools.PREFIX + "delete_event").equals(tool))
            return resolveEvent(tool, a, source);
        if ((PhoneTools.PREFIX + "update_contact").equals(tool) || (PhoneTools.PREFIX + "delete_contact").equals(tool))
            return resolveContact(tool, a, source);
        return Result.error("This tool has no target to look up.");
    }

    private static Result resolveNotification(String tool, Map<String,Object> args, Source source) {
        String problem = source == null ? null : source.notificationProblem();
        if (problem != null && !problem.isEmpty()) return Result.error(problem);
        Object rawKey = args.get("key");
        String key = rawKey == null ? null : String.valueOf(rawKey);
        if (key == null || key.trim().isEmpty()) return Result.error("key is required");
        boolean reply = (PhoneTools.PREFIX + "reply_to_notification").equals(tool);
        boolean dismiss = (PhoneTools.PREFIX + "dismiss_notification").equals(tool);
        if (reply && args.get("text") == null) return Result.error("text is required");

        Notification n = source == null ? null : source.notification(key);
        if (reply) {
            if (n == null || !n.repliable) return Result.error("No repliable notification found for key '" + key + "'.");
            if (n.ownApp) return Result.error("Notifications from this app can't be replied to.");
            LinkedHashMap<String,String> rows = baseNotificationRows(n);
            return Result.found(new Target(tool, rows, notificationSnapshot(n, null), null, false));
        }
        if (dismiss) {
            if (n == null) return Result.error("No active notification found for key '" + key + "'.");
            if (n.ownApp) return Result.error("Notifications from this app can't be dismissed.");
            LinkedHashMap<String,String> rows = baseNotificationRows(n);
            return Result.found(new Target(tool, rows, notificationSnapshot(n, null), null, false));
        }

        Object rawLabel = args.get("action_label");
        String label = null;
        if (rawLabel != null) {
            if (!(rawLabel instanceof String)) return Result.error("action_label must be a string.");
            String text = (String) rawLabel;
            if (!text.trim().isEmpty()) label = text;
        }
        Integer index = null;
        Object rawIndex = args.get("action_index");
        if (rawIndex != null) {
            if (!(rawIndex instanceof Number)) return Result.error("action_index must be a number.");
            index = ((Number) rawIndex).intValue();
        }
        if (label != null && index != null) return Result.error("provide exactly one of action_label or action_index");
        if (label == null && index == null) return Result.error("provide exactly one of action_label or action_index");
        if (n == null) return Result.error("No active notification found for key '" + key + "'.");
        if (n.ownApp) return Result.error("Notifications from this app can't be acted on.");
        if (n.actions.isEmpty()) return Result.error("notification has no actions");
        int chosen = -1;
        if (index != null) {
            if (index < 0 || index >= n.actions.size())
                return Result.error("index " + index + " out of range (0.." + (n.actions.size() - 1) + ")");
            chosen = index;
        } else {
            String needle = label.toLowerCase(Locale.ROOT);
            for (int i = 0; i < n.actions.size(); i++) {
                String title = n.actions.get(i).title;
                if (title != null && title.toLowerCase(Locale.ROOT).contains(needle)) { chosen = i; break; }
            }
            if (chosen < 0) return Result.error("no action title matches '" + label + "'");
        }
        Action action = n.actions.get(chosen);
        if (!action.invokable)
            return Result.error("action '" + (action.title == null ? String.valueOf(chosen) : action.title) + "' has no PendingIntent");
        LinkedHashMap<String,String> rows = baseNotificationRows(n);
        rows.put(ROW_NOTIFICATION_BUTTON, action.title == null || action.title.isEmpty()
            ? "(untitled button " + (chosen + 1) + ")" : safe(action.title));
        LinkedHashMap<String,Object> callArgs = new LinkedHashMap<>();
        callArgs.put("key", key);
        callArgs.put("action_index", chosen);
        return Result.found(new Target(tool, rows, notificationSnapshot(n, chosen), callArgs, false));
    }

    private static Result resolveEvent(String tool, Map<String,Object> args, Source source) {
        Long id = parseId(args.get("event_id"));
        if (id == null) return Result.error("event_id is required and must be a positive number");
        Event e = source == null ? null : source.event(id);
        if (e == null) return Result.error("Event not found with ID: " + id);
        boolean delete = (PhoneTools.PREFIX + "delete_event").equals(tool);
        if (e.accessLevel < CAL_ACCESS_CONTRIBUTOR) {
            return Result.error("Event " + id + " is in a read-only calendar and cannot be "
                + (delete ? "deleted" : "modified"));
        }
        LinkedHashMap<String,String> rows = new LinkedHashMap<>();
        rows.put(ROW_EVENT_TITLE, displayOr(e.title, "(untitled event)"));
        rows.put(ROW_EVENT_TIME, formatEventTime(e.start, e.end, e.allDay, TimeZone.getDefault()));
        rows.put(ROW_EVENT_REPEATS, e.recurring ? "Yes (every occurrence)" : "No");
        LinkedHashMap<String,Object> snapshot = new LinkedHashMap<>();
        snapshot.put("kind", "event");
        snapshot.put("id", e.id);
        snapshot.put("title", e.title);
        snapshot.put("start", e.start);
        snapshot.put("end", e.end);
        snapshot.put("allDay", e.allDay);
        snapshot.put("recurring", e.recurring);
        snapshot.put("accessLevel", e.accessLevel);
        return Result.found(new Target(tool, rows, Grants.canonical(snapshot), null, e.recurring));
    }

    private static Result resolveContact(String tool, Map<String,Object> args, Source source) {
        Long id = parseId(args.get("contact_id"));
        if (id == null) return Result.error("contact_id is required and must be a positive number");
        Contact c = source == null ? null : source.contact(id);
        if (c == null) return Result.error("Contact not found with ID: " + id);
        LinkedHashMap<String,String> rows = new LinkedHashMap<>();
        rows.put(ROW_CONTACT, displayOr(c.name, "(no name)"));
        if ((PhoneTools.PREFIX + "delete_contact").equals(tool))
            rows.put(ROW_CONTACT_DELETES, "Every entry merged into this contact: all phone numbers and emails");
        LinkedHashMap<String,Object> snapshot = new LinkedHashMap<>();
        snapshot.put("kind", "contact");
        snapshot.put("id", c.id);
        snapshot.put("name", c.name);
        snapshot.put("updated", c.updated);
        return Result.found(new Target(tool, rows, Grants.canonical(snapshot), null, false));
    }

    private static LinkedHashMap<String,String> baseNotificationRows(Notification n) {
        LinkedHashMap<String,String> rows = new LinkedHashMap<>();
        String app = n.appLabel == null || n.appLabel.isEmpty() || n.appLabel.equals(n.packageName)
            ? n.packageName : n.appLabel + " (" + n.packageName + ")";
        rows.put(ROW_APP, safe(app));
        rows.put(ROW_NOTIFICATION_TITLE, displayOr(n.title, "(no title)"));
        String expanded = n.bigText != null && !n.bigText.trim().isEmpty() ? n.bigText : n.text;
        rows.put(ROW_NOTIFICATION_TEXT, displayOr(expanded, "(no text)"));
        return rows;
    }

    private static String notificationSnapshot(Notification n, Integer actionIndex) {
        LinkedHashMap<String,Object> m = new LinkedHashMap<>();
        m.put("kind", "notification");
        m.put("key", n.key);
        m.put("package", n.packageName);
        m.put("postedAt", n.postedAt);
        m.put("title", n.title);
        m.put("text", n.text);
        m.put("bigText", n.bigText);
        m.put("repliable", n.repliable);
        m.put("replyLabel", n.replyLabel);
        m.put("replyHint", n.replyHint);
        ArrayList<Object> actions = new ArrayList<>();
        for (Action a : n.actions) {
            LinkedHashMap<String,Object> am = new LinkedHashMap<>();
            am.put("title", a.title);
            am.put("invokable", a.invokable);
            actions.add(am);
        }
        m.put("actions", actions);
        if (actionIndex != null) {
            Action a = n.actions.get(actionIndex);
            m.put("actionIndex", actionIndex);
            m.put("actionTitle", a.title);
            m.put("actionInvokable", a.invokable);
        }
        return Grants.canonical(m);
    }

    private static Long parseId(Object value) {
        if (value == null) return null;
        if (value instanceof Number) {
            long id = ((Number) value).longValue();
            return id > 0 ? id : null;
        }
        try {
            long id = Long.parseLong(String.valueOf(value).trim());
            return id > 0 ? id : null;
        } catch (NumberFormatException e) { return null; }
    }

    static String formatEventTime(long start, Long end, boolean allDay, TimeZone zone) {
        TimeZone tz = allDay ? TimeZone.getTimeZone("UTC") : (zone == null ? TimeZone.getDefault() : zone);
        SimpleDateFormat f = new SimpleDateFormat(allDay ? "yyyy-MM-dd" : "yyyy-MM-dd HH:mm", Locale.US);
        f.setTimeZone(tz);
        String from = f.format(new Date(start));
        if (end == null) return from + " (no end)";
        return from + " to " + f.format(new Date(end));
    }

    static LinkedHashMap<String,String> displayArgs(LinkedHashMap<String,String> argDisplay, Target target) {
        LinkedHashMap<String,String> out = new LinkedHashMap<>();
        if (argDisplay != null) out.putAll(argDisplay);
        if (target != null) out.putAll(target.rows);
        return out;
    }

    static String changedMessage(String tool, Result now) {
        String noun = tool != null && tool.contains("notification") ? "notification"
            : tool != null && tool.contains("event") ? "event" : "contact";
        if (now != null && now.error != null)
            return "The call was refused because the " + noun + " changed or is no longer there: " + now.error;
        return "The call was refused because the " + noun + " changed after it was looked up. Call the tool again to see the current details.";
    }

    private static String displayOr(String value, String empty) {
        return value == null || value.isEmpty() ? empty : safe(value);
    }

    // Raw text from a notification or contact can carry control or bidi characters; the sheet
    // strips those the same way it does for quoted arguments.
    private static String safe(String value) {
        return value == null ? null : Grants.display(Grants.canonical(value));
    }
}
