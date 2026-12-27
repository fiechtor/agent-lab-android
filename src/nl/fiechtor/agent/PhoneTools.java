package nl.fiechtor.agent;

import java.util.*;

// Pure-Java catalog of the phone tools: names, areas, the Android access each needs and the
// wording of its confirmation. A new area is rows here plus its tools in DroidTools.
final class PhoneTools {
    static final String PREFIX = "phone_";
    static final String CALL_TAG = "agentlab-phone:v1";
    // Android special accesses, which have no runtime permission dialog of their own.
    static final String ALL_FILES = "all-files"; // Settings > All files access
    static final String LOCATION = "location";   // ACCESS_FINE_LOCATION or ACCESS_COARSE_LOCATION
    static final String WRITE_SETTINGS = "write-settings"; // Settings > Modify system settings
    static final String DND_ACCESS = "dnd-access"; // Settings > Do Not Disturb access
    static final String NOTIFICATION_LISTENER = "notification-listener"; // Settings > Notification access
    static final String READ_CALENDAR = "android.permission.READ_CALENDAR";
    static final String WRITE_CALENDAR = "android.permission.WRITE_CALENDAR";
    static final String READ_CONTACTS = "android.permission.READ_CONTACTS";
    static final String WRITE_CONTACTS = "android.permission.WRITE_CONTACTS";
    static final String READ_SMS = "android.permission.READ_SMS";
    static final String SEND_SMS = "android.permission.SEND_SMS";
    static final int MAX_RESULT = 50000;

    private static final List<String> NONE = Collections.emptyList();
    private static final List<String> CALENDAR = Collections.unmodifiableList(Arrays.asList(READ_CALENDAR, WRITE_CALENDAR));

    static final class Tool {
        final String name, area, description, question;
        final boolean write;
        final List<String> access, mainArgs;
        Tool(String droidName, String area, boolean write, String description, String question, String access, String... mainArgs) {
            this(droidName, area, write, description, question,
                access == null || access.isEmpty() ? NONE : Collections.singletonList(access), mainArgs);
        }
        Tool(String droidName, String area, boolean write, String description, String question, List<String> access, String... mainArgs) {
            this.name = PREFIX + droidName; this.area = area; this.write = write;
            this.description = description; this.question = question;
            this.access = access == null ? NONE : Collections.unmodifiableList(new ArrayList<>(access));
            this.mainArgs = Arrays.asList(mainArgs);
        }
    }

    private static final String FILES = "Your files";
    private static final String NOTIFICATIONS = "Notifications";
    private static final String CALENDAR_AREA = "Calendar";
    private static final String CONTACTS = "Contacts";
    private static final String SMS = "SMS";
    private static final String ALARMS = "Alarms";
    private static final String PLACE = "Location";
    private static final String CONTROL = "Phone control";
    private static final String WEB = "Web";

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
        sms("send_message", true, "Send an SMS", "Send this text?", "to", "body"),

        new Tool("create_alarm", ALARMS, true, "Set an alarm in the clock app", "Set this alarm?",
            NONE, "hour", "minute", "message", "days"),
        new Tool("create_timer", ALARMS, true, "Start a countdown timer in the clock app", "Start this timer?",
            NONE, "seconds", "message"),
        new Tool("create_reminder", ALARMS, true, "Create a reminder as a calendar event with an alert", "Create this reminder?",
            CALENDAR, "title", "datetime", "minutes_before"),
        new Tool("get_next_alarm", ALARMS, false, "See the next scheduled alarm", "Check the next alarm?",
            NONE),

        new Tool("get_current_location", PLACE, false, "Get the phone's current location", "Read the phone's location?",
            LOCATION, "accuracy"),
        new Tool("get_location_address", PLACE, false, "Turn coordinates into a street address", "Look up this location's address?",
            NONE, "latitude", "longitude"),

        new Tool("launch_app", CONTROL, true, "Open an installed app", "Open this app?",
            NONE, "package_name"),
        new Tool("open_deep_link", CONTROL, true, "Open a link or URI in another app", "Open this link?",
            NONE, "uri", "package_name"),
        new Tool("share_content", CONTROL, true, "Share text through the system share sheet", "Share this text?",
            NONE, "text", "subject", "type"),
        new Tool("send_intent", CONTROL, true, "Start another app with an Android intent", "Start this app action?",
            NONE, "action", "data", "type", "package_name", "extras"),
        new Tool("get_now_playing", CONTROL, false, "See what media is playing", "See what is playing?",
            NOTIFICATION_LISTENER),
        new Tool("media_control", CONTROL, true, "Play, pause, skip or stop media", "Control this media playback?",
            NOTIFICATION_LISTENER, "command", "package_name"),
        new Tool("get_settings", CONTROL, false, "Read brightness, volume and connectivity settings", "Read these phone settings?",
            NONE),
        new Tool("set_volume", CONTROL, true, "Set the volume of an audio stream", "Change the volume?",
            NONE, "stream", "level"),
        new Tool("set_brightness", CONTROL, true, "Set the screen brightness", "Set the screen brightness?",
            WRITE_SETTINGS, "level"),
        new Tool("get_dnd_status", CONTROL, false, "Check whether Do Not Disturb is on", "Check Do Not Disturb?",
            NONE),
        new Tool("set_dnd_mode", CONTROL, true, "Set the Do Not Disturb mode", "Change Do Not Disturb?",
            DND_ACCESS, "mode"),
        new Tool("toggle_flashlight", CONTROL, true, "Turn the flashlight on or off", "Change the flashlight?",
            NONE, "enabled"),
        new Tool("set_flashlight_brightness", CONTROL, true, "Set the flashlight brightness", "Change the flashlight brightness?",
            NONE, "level"),

        new Tool("web_search", WEB, false, "Search the web (DuckDuckGo, else Mwmbl and Wikipedia)", "Search the web?",
            NONE, "query", "limit"),
        new Tool("fetch_webpage", WEB, false, "Fetch a web page's readable text", "Fetch this web page?",
            NONE, "url", "max_length")
    };

    private static Tool files(String name, boolean write, String description, String question, String... mainArgs) {
        return new Tool(name, FILES, write, description, question, ALL_FILES, mainArgs);
    }

    private static Tool notifications(String name, boolean write, String description, String question, String... mainArgs) {
        return new Tool(name, NOTIFICATIONS, write, description, question, NOTIFICATION_LISTENER, mainArgs);
    }

    private static Tool calendar(String name, boolean write, String description, String question, String... mainArgs) {
        List<String> access = write ? Arrays.asList(READ_CALENDAR, WRITE_CALENDAR) : Collections.singletonList(READ_CALENDAR);
        return new Tool(name, CALENDAR_AREA, write, description, question, access, mainArgs);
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

    // Web tools count as reading, but ask by default: a fetched address can carry private data out.
    static String defaultLevel(Tool t) {
        if (t.name.equals(PREFIX + "web_search") || t.name.equals(PREFIX + "fetch_webpage"))
            return Store.GRANT_ASK;
        return t.write ? Store.GRANT_ASK : Store.GRANT_ALLOW;
    }

    // The confirmation's title, worded for what this call will do. Arguments are the typed values
    // that will run, so the wording follows droid-mcp's own type checks.
    static String question(String name, Map<String,?> args) { return question(name, args, null); }

    static String question(String name, Map<String,?> args, PhoneTargets.Target target) {
        if (args == null) args = Collections.emptyMap();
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
        if (name.equals(PREFIX + "media_control")) {
            String command = lower(args.get("command"));
            if (command.equals("play")) return "Play this media?";
            if (command.equals("pause")) return "Pause this media?";
            if (command.equals("stop")) return "Stop this media?";
            if (command.equals("next")) return "Skip to the next track?";
            if (command.equals("previous")) return "Go to the previous track?";
        }
        if (name.equals(PREFIX + "set_volume")) {
            String stream = lower(args.get("stream"));
            if (stream.isEmpty()) stream = "media";
            if (stream.equals("media") || stream.equals("ring") || stream.equals("alarm") || stream.equals("notification"))
                return "Set the " + stream + " volume?";
        }
        if (name.equals(PREFIX + "set_dnd_mode")) {
            if (mode.equals("off")) return "Turn Do Not Disturb off?";
            if (mode.equals("priority")) return "Set Do Not Disturb to priority?";
            if (mode.equals("alarms")) return "Set Do Not Disturb to alarms?";
            if (mode.equals("none")) return "Silence notifications with Do Not Disturb?";
        }
        if (name.equals(PREFIX + "toggle_flashlight")) {
            if (Boolean.TRUE.equals(args.get("enabled"))) return "Turn the flashlight on?";
            if (Boolean.FALSE.equals(args.get("enabled"))) return "Turn the flashlight off?";
        }
        if (name.equals(PREFIX + "set_flashlight_brightness") && isZero(args.get("level")))
            return "Turn the flashlight off?";
        if (name.equals(PREFIX + "web_search")) {
            String query = shown(args.get("query"));
            if (!query.isEmpty()) return "Search the web for \u201c" + query + "\u201d?";
        }
        if (name.equals(PREFIX + "fetch_webpage")) {
            String url = shown(args.get("url"));
            if (!url.isEmpty()) return "Fetch this address?\n" + url;
        }
        return t.question;
    }

    private static String shown(Object value) {
        return value == null ? "" : Grants.display(Grants.canonical(value));
    }

    private static String lower(Object value) {
        return value == null ? "" : String.valueOf(value).toLowerCase(Locale.ROOT);
    }

    private static boolean isZero(Object value) {
        if (value instanceof Number) return ((Number) value).doubleValue() == 0;
        if (value == null) return false;
        try { return Double.parseDouble(String.valueOf(value)) == 0; }
        catch (NumberFormatException e) { return false; }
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
