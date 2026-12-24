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
    static final int MAX_RESULT = 50000;

    private static final String READ_CALENDAR = "android.permission.READ_CALENDAR";
    private static final String WRITE_CALENDAR = "android.permission.WRITE_CALENDAR";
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

        new Tool("web_search", WEB, false, "Search the web", "Search the web?",
            NONE, "query", "limit"),
        new Tool("fetch_webpage", WEB, false, "Fetch a web page's readable text", "Fetch this web page?",
            NONE, "url", "max_length")
    };

    private static Tool files(String name, boolean write, String description, String question, String... mainArgs) {
        return new Tool(name, FILES, write, description, question, ALL_FILES, mainArgs);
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
    static String question(String name, Map<String,?> args) {
        if (args == null) args = Collections.emptyMap();
        Tool t = tool(name);
        if (t == null) return "Allow " + name + "?";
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

    static String clip(String result) {
        if (result == null) return "";
        if (result.length() <= MAX_RESULT) return result;
        return result.substring(0, MAX_RESULT) + "\n[Cut off after " + MAX_RESULT + " characters; ask for less at a time.]";
    }
}
