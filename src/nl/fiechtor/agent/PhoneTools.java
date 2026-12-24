package nl.fiechtor.agent;

import java.util.*;

// Pure-Java catalog of the phone tools: names, areas, the Android access each needs and the
// wording of its confirmation. A new area is rows here plus its tools in DroidTools.
final class PhoneTools {
    static final String PREFIX = "phone_";
    static final String CALL_TAG = "agentlab-phone:v1";
    // Android's "All files access": a settings screen, not a runtime permission name.
    static final String ALL_FILES = "all-files";
    // Notification listener access: also a settings screen, not a runtime permission name.
    static final String NOTIFICATION_ACCESS = "notification-access";
    static final String READ_CALENDAR = "android.permission.READ_CALENDAR";
    static final String WRITE_CALENDAR = "android.permission.WRITE_CALENDAR";
    static final String READ_CONTACTS = "android.permission.READ_CONTACTS";
    static final String WRITE_CONTACTS = "android.permission.WRITE_CONTACTS";
    static final String READ_SMS = "android.permission.READ_SMS";
    static final String SEND_SMS = "android.permission.SEND_SMS";
    static final int MAX_RESULT = 50000;

    static final class Tool {
        final String name, area, description, question;
        final boolean write;
        final List<String> access, mainArgs;
        Tool(String droidName, String area, boolean write, String description, String question, String access, String... mainArgs) {
            this(droidName, area, write, description, question, Collections.singletonList(access), mainArgs);
        }
        Tool(String droidName, String area, boolean write, String description, String question, List<String> access, String... mainArgs) {
            this.name = PREFIX + droidName; this.area = area; this.write = write;
            this.description = description; this.question = question;
            this.access = Collections.unmodifiableList(new ArrayList<>(access));
            this.mainArgs = Arrays.asList(mainArgs);
        }
    }

    private static final String FILES = "Your files";
    private static final String NOTIFICATIONS = "Notifications";
    private static final String CALENDAR = "Calendar";
    private static final String CONTACTS = "Contacts";
    private static final String SMS = "SMS";

    static final Tool[] CATALOG = {
        files("browse_files", false, "List a folder on shared storage", "List this folder?", "path"),
        files("search_files", false, "Find files on shared storage by name", "Search your files?", "query", "path"),
        files("read_file", false, "Read a text file on shared storage", "Read this file?", "path"),
        files("write_file", true, "Create or change a file on shared storage", "Write this file?", "path", "content"),
        files("create_directory", true, "Create a folder on shared storage", "Create this folder?", "path"),
        files("move_file", true, "Move or rename a file or folder", "Move this file?", "source", "destination"),
        files("delete_file", true, "Delete a file or folder for good", "Delete this file?", "path"),

        notifications("list_notifications", false, "List notifications from all apps", "List your notifications?", "package_name"),
        notifications("list_repliable_notifications", false, "List notifications you can reply to", "List notifications you can reply to?"),
        notifications("reply_to_notification", true, "Reply to a notification", "Send this reply?",
            PhoneTargets.ROW_APP, PhoneTargets.ROW_NOTIFICATION_TITLE, PhoneTargets.ROW_NOTIFICATION_TEXT, "text", "key"),
        notifications("dismiss_notification", true, "Dismiss a notification", "Dismiss this notification?",
            PhoneTargets.ROW_APP, PhoneTargets.ROW_NOTIFICATION_TITLE, PhoneTargets.ROW_NOTIFICATION_TEXT, "key"),
        notifications("invoke_notification_action", true, "Press a notification's button", "Press this notification button?",
            PhoneTargets.ROW_APP, PhoneTargets.ROW_NOTIFICATION_TITLE, PhoneTargets.ROW_NOTIFICATION_TEXT,
            PhoneTargets.ROW_NOTIFICATION_BUTTON, "action_label", "action_index", "key"),

        calendar("list_calendars", false, "List the calendars on this device", "List your calendars?"),
        calendar("read_calendar", false, "Read events on a date or range", "Read your calendar?", "start_date", "end_date"),
        calendar("search_events", false, "Search calendar events by keyword", "Search your calendar?", "query"),
        calendar("create_event", true, "Add an event to your calendar", "Create this event?", "title", "start", "end"),
        calendar("update_event", true, "Change a calendar event", "Change this event?",
            PhoneTargets.ROW_EVENT_TITLE, PhoneTargets.ROW_EVENT_TIME, PhoneTargets.ROW_EVENT_REPEATS,
            "event_id", "title", "start", "end"),
        calendar("delete_event", true, "Delete a calendar event (the whole series if it repeats)", "Delete this event?",
            PhoneTargets.ROW_EVENT_TITLE, PhoneTargets.ROW_EVENT_TIME, PhoneTargets.ROW_EVENT_REPEATS, "event_id"),

        contacts("list_contacts", false, "List your contacts", "List your contacts?"),
        contacts("search_contacts", false, "Search your contacts by name", "Search your contacts?", "query"),
        contacts("read_contact", false, "Read one contact's details", "Read this contact?", "contact_id"),
        contacts("create_contact", true, "Add a contact", "Add this contact?", "name", "phone", "email"),
        contacts("update_contact", true, "Change a contact", "Change this contact?",
            PhoneTargets.ROW_CONTACT, "contact_id", "name", "add_phone", "remove_phone", "add_email", "remove_email"),
        contacts("delete_contact", true, "Delete a contact and its details", "Delete this contact?",
            PhoneTargets.ROW_CONTACT, PhoneTargets.ROW_CONTACT_DELETES, "contact_id"),

        sms("read_messages", false, "Read SMS messages from the inbox or sent box", "Read your messages?", "address", "since"),
        sms("search_messages", false, "Search SMS messages by keyword", "Search your messages?", "query"),
        sms("send_message", true, "Send an SMS", "Send this text?", "to", "body")
    };

    private static Tool files(String name, boolean write, String description, String question, String... mainArgs) {
        return new Tool(name, FILES, write, description, question, ALL_FILES, mainArgs);
    }

    private static Tool notifications(String name, boolean write, String description, String question, String... mainArgs) {
        return new Tool(name, NOTIFICATIONS, write, description, question, NOTIFICATION_ACCESS, mainArgs);
    }

    private static Tool calendar(String name, boolean write, String description, String question, String... mainArgs) {
        List<String> access = write ? Arrays.asList(READ_CALENDAR, WRITE_CALENDAR) : Collections.singletonList(READ_CALENDAR);
        return new Tool(name, CALENDAR, write, description, question, access, mainArgs);
    }

    private static Tool contacts(String name, boolean write, String description, String question, String... mainArgs) {
        List<String> access = write ? Arrays.asList(READ_CONTACTS, WRITE_CONTACTS) : Collections.singletonList(READ_CONTACTS);
        return new Tool(name, CONTACTS, write, description, question, access, mainArgs);
    }

    private static Tool sms(String name, boolean write, String description, String question, String... mainArgs) {
        return new Tool(name, SMS, write, description, question, write ? SEND_SMS : READ_SMS, mainArgs);
    }

    static Tool tool(String name) {
        if (name == null) return null;
        for (Tool t : CATALOG) if (t.name.equals(name)) return t;
        return null;
    }

    static boolean isPhone(String name) { return name != null && name.startsWith(PREFIX); }

    // The confirmation's title, worded for what this call will do. Arguments are the typed values
    // that will run, so the wording follows droid-mcp's own type checks.
    static String question(String name, Map<String,?> args) { return question(name, args, null); }

    static String question(String name, Map<String,?> args, PhoneTargets.Target target) {
        Tool t = tool(name);
        if (t == null) return "Allow " + name + "?";
        if (target != null && target.repeats) {
            if (name.equals(PREFIX + "update_event")) return "Change this repeating event and every occurrence?";
            if (name.equals(PREFIX + "delete_event")) return "Delete this repeating event and every occurrence?";
        }
        Object rawMode = args.get("mode");
        String mode = rawMode == null ? "" : String.valueOf(rawMode).toLowerCase(Locale.ROOT);
        if (name.equals(PREFIX + "write_file")) {
            if (mode.equals("overwrite")) return "Overwrite this file?";
            if (mode.equals("append")) return "Add to this file?";
        }
        if (name.equals(PREFIX + "delete_file") && Boolean.TRUE.equals(args.get("recursive")))
            return "Delete this folder and everything in it?";
        if (name.equals(PREFIX + "move_file") && Boolean.TRUE.equals(args.get("overwrite")))
            return "Move, replacing what is at the destination?";
        return t.question;
    }

    // Refused before the owner is asked: a path with ".." reads as one place and means another.
    static String problem(Map<String,String> canonicalArgs) {
        for (String key : new String[]{"path", "source", "destination"}) {
            String value = canonicalArgs.get(key);
            if (value == null) continue;
            for (String part : Grants.decode(value).split("/"))
                if (part.equals("..")) return "The " + key + " may not contain \"..\"; give the full path.";
        }
        return null;
    }

    // Descriptions from droid-mcp name sibling tools without our prefix, and mention modules
    // that are not registered here. Both the tool description and each parameter are rewritten.
    static String rewriteDescription(String text) {
        if (text == null) return "";
        for (Tool t : CATALOG)
            text = text.replaceAll("\\b" + t.name.substring(PREFIX.length()) + "\\b", t.name);
        text = text.replace(" or notification-watch event", "");
        return text.replaceAll("\\s*(On )?Android 11\\+[^.]*\\.", "");
    }

    static String clip(String result) {
        if (result == null) return "";
        if (result.length() <= MAX_RESULT) return result;
        return result.substring(0, MAX_RESULT) + "\n[Cut off after " + MAX_RESULT + " characters; ask for less at a time.]";
    }
}
