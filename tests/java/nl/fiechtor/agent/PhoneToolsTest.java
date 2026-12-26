package nl.fiechtor.agent;

import java.util.*;

public class PhoneToolsTest {
    static int checks = 0;
    static void check(boolean ok, String message) {
        checks++;
        if (!ok) throw new AssertionError(message);
    }
    static void equal(Object expected, Object actual, String message) {
        check(expected == null ? actual == null : expected.equals(actual), message + " (expected " + expected + ", got " + actual + ")");
    }

    static final class Answer {
        final String id, reason; final boolean allow;
        Answer(String id, boolean allow, String reason) { this.id = id; this.allow = allow; this.reason = reason; }
    }

    static final ArrayList<Answer> answers = new ArrayList<>();

    static Confirmations confirmations() {
        answers.clear();
        return new Confirmations(() -> 1000, (request, allow, reason) -> answers.add(new Answer(request.id, allow, reason)));
    }

    static Store.Profile profile(String... grants) {
        Store.Profile p = new Store.Profile("p", "P", "", "x", "m", "medium");
        for (int i = 0; i < grants.length; i += 2) p.grants.put(grants[i], grants[i + 1]);
        return p;
    }

    static Map<String,Object> map(Object... pairs) {
        LinkedHashMap<String,Object> out = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) out.put((String) pairs[i], pairs[i + 1]);
        return out;
    }

    // What the gate asks before a call, and what the bridge sends to run it.
    static Confirmations.Request gate(String id, String tool, Map<String,Object> args) {
        return new Confirmations.Request(id, tool, Grants.canonicalArgs(args), null);
    }
    static Confirmations.Request run(String id, String tool, Map<String,Object> args) {
        return new Confirmations.Request(id, tool, Grants.canonicalArgs(args), null, args);
    }

    static List<String> names(List<Grants.Tool> tools) {
        ArrayList<String> out = new ArrayList<>();
        for (Grants.Tool t : tools) out.add(t.name);
        return out;
    }

    static void catalog() {
        equal(Arrays.asList("phone_browse_files", "phone_search_files", "phone_read_file", "phone_write_file",
            "phone_create_directory", "phone_move_file", "phone_delete_file"),
            names(Grants.areaTools("Your files", null)), "Your files tools");
        equal(Arrays.asList("phone_write_file", "phone_create_directory", "phone_move_file", "phone_delete_file"),
            names(Grants.areaTools("Your files", true)), "Your files write tools");

        equal(Arrays.asList("phone_list_notifications", "phone_list_repliable_notifications",
            "phone_reply_to_notification", "phone_dismiss_notification", "phone_invoke_notification_action"),
            names(Grants.areaTools("Notifications", null)), "Notifications tools");
        equal(Arrays.asList("phone_reply_to_notification", "phone_dismiss_notification", "phone_invoke_notification_action"),
            names(Grants.areaTools("Notifications", true)), "Notifications write tools");
        equal(Arrays.asList("phone_list_calendars", "phone_read_calendar", "phone_search_events",
            "phone_create_event", "phone_update_event", "phone_delete_event"),
            names(Grants.areaTools("Calendar", null)), "Calendar tools");
        equal(Arrays.asList("phone_create_event", "phone_update_event", "phone_delete_event"),
            names(Grants.areaTools("Calendar", true)), "Calendar write tools");
        equal(Arrays.asList("phone_list_contacts", "phone_search_contacts", "phone_read_contact",
            "phone_create_contact", "phone_update_contact", "phone_delete_contact"),
            names(Grants.areaTools("Contacts", null)), "Contacts tools");
        equal(Arrays.asList("phone_create_contact", "phone_update_contact", "phone_delete_contact"),
            names(Grants.areaTools("Contacts", true)), "Contacts write tools");
        equal(Arrays.asList("phone_read_messages", "phone_search_messages", "phone_send_message"),
            names(Grants.areaTools("SMS", null)), "SMS tools");
        equal(Collections.singletonList("phone_send_message"), names(Grants.areaTools("SMS", true)), "SMS write tools");
        equal(Arrays.asList("Workspace files", "Shell", "Asking", "Todo list", "Sessions", "Your files",
            "Notifications", "Calendar", "Contacts", "SMS", "Alarms", "Location", "Phone control", "Web"),
            Grants.areas(), "areas");

        equal(Arrays.asList("phone_create_alarm", "phone_create_timer", "phone_create_reminder", "phone_get_next_alarm"),
            names(Grants.areaTools("Alarms", null)), "Alarms tools");
        equal(Arrays.asList("phone_create_alarm", "phone_create_timer", "phone_create_reminder"),
            names(Grants.areaTools("Alarms", true)), "Alarms write tools");
        equal(Arrays.asList("phone_get_current_location", "phone_get_location_address"),
            names(Grants.areaTools("Location", null)), "Location tools");
        check(Grants.areaTools("Location", true).isEmpty(), "Location has no write tools");
        equal(Arrays.asList("phone_launch_app", "phone_open_deep_link", "phone_share_content", "phone_send_intent",
            "phone_get_now_playing", "phone_media_control", "phone_get_settings", "phone_set_volume",
            "phone_set_brightness", "phone_get_dnd_status", "phone_set_dnd_mode", "phone_toggle_flashlight",
            "phone_set_flashlight_brightness"), names(Grants.areaTools("Phone control", null)), "Phone control tools");
        equal(Arrays.asList("phone_launch_app", "phone_open_deep_link", "phone_share_content", "phone_send_intent",
            "phone_media_control", "phone_set_volume", "phone_set_brightness", "phone_set_dnd_mode",
            "phone_toggle_flashlight", "phone_set_flashlight_brightness"),
            names(Grants.areaTools("Phone control", true)), "Phone control write tools");
        equal(Arrays.asList("phone_web_search", "phone_fetch_webpage"),
            names(Grants.areaTools("Web", null)), "Web tools");
        check(Grants.areaTools("Web", true).isEmpty(), "Web tools count as reading");

        Set<String> seen = new HashSet<>();
        for (PhoneTools.Tool t : PhoneTools.CATALOG) {
            check(PhoneTools.isPhone(t.name), "phone tools carry the prefix");
            check(seen.add(t.name), "phone tool names are unique: " + t.name);
            check(t.description != null && !t.description.isEmpty(), "description of " + t.name);
            check(t.question != null && !t.question.isEmpty(), "question of " + t.name);
            check(t.access != null && !t.access.contains(null) && !t.access.contains(""), "access list of " + t.name);
            if (!Arrays.asList("phone_get_next_alarm", "phone_get_now_playing", "phone_get_settings",
                    "phone_get_dnd_status", "phone_list_repliable_notifications", "phone_list_calendars",
                    "phone_list_contacts").contains(t.name))
                check(!t.mainArgs.isEmpty(), "main arguments of " + t.name);
            check(!Grants.defaultGrants().containsKey(t.name), "a new profile has no phone tool: " + t.name);
            Grants.Tool g = Grants.tool(t.name);
            check(g != null, "phone tool is in the grant catalog: " + t.name);
            equal(t.area, g.area, "area matches " + t.name);
            equal(t.write, g.write, "write flag matches " + t.name);
            equal(PhoneTools.defaultLevel(t), g.defaultLevel(), "default level of " + t.name);
        }
        equal("ask", Grants.tool("phone_web_search").defaultLevel(), "web search defaults to Ask");
        equal("ask", Grants.tool("phone_fetch_webpage").defaultLevel(), "fetch webpage defaults to Ask");
        equal("allow", Grants.tool("phone_read_file").defaultLevel(), "other reading phone tools still default to Allow");
        for (Grants.Tool t : Grants.CATALOG)
            if (!PhoneTools.isPhone(t.name)) check(PhoneTools.tool(t.name) == null, "no engine tool is in the phone catalog: " + t.name);
        equal(Collections.singletonList(PhoneTools.ALL_FILES), PhoneTools.tool("phone_write_file").access, "files use All files access");
        equal(Arrays.asList("android.permission.READ_CALENDAR", "android.permission.WRITE_CALENDAR"),
            PhoneTools.tool("phone_create_reminder").access, "reminder asks for both calendar permissions");
        equal(Collections.singletonList(PhoneTools.LOCATION), PhoneTools.tool("phone_get_current_location").access, "location access");
        equal(Collections.singletonList(PhoneTools.NOTIFICATION_LISTENER), PhoneTools.tool("phone_media_control").access, "playback needs notification access");
        equal(Collections.singletonList(PhoneTools.WRITE_SETTINGS), PhoneTools.tool("phone_set_brightness").access, "brightness needs modify settings access");
        equal(Collections.singletonList(PhoneTools.DND_ACCESS), PhoneTools.tool("phone_set_dnd_mode").access, "DND control needs DND access");
        check(PhoneTools.tool("phone_create_alarm").access.isEmpty(), "alarms need no runtime or special access");
        check(PhoneTools.tool("phone_web_search").access.isEmpty(), "web search needs no runtime or special access");

        List<String> notificationAccess = Collections.singletonList(PhoneTools.NOTIFICATION_LISTENER);
        for (String name : Arrays.asList("phone_list_notifications", "phone_list_repliable_notifications",
                "phone_reply_to_notification", "phone_dismiss_notification", "phone_invoke_notification_action"))
            equal(notificationAccess, PhoneTools.tool(name).access, "notification access of " + name);
        List<String> calendarRead = Collections.singletonList(PhoneTools.READ_CALENDAR);
        List<String> calendarWrite = Arrays.asList(PhoneTools.READ_CALENDAR, PhoneTools.WRITE_CALENDAR);
        for (String name : Arrays.asList("phone_list_calendars", "phone_read_calendar", "phone_search_events"))
            equal(calendarRead, PhoneTools.tool(name).access, "calendar read access of " + name);
        for (String name : Arrays.asList("phone_create_event", "phone_update_event", "phone_delete_event"))
            equal(calendarWrite, PhoneTools.tool(name).access, "calendar write access of " + name);
        List<String> contactsRead = Collections.singletonList(PhoneTools.READ_CONTACTS);
        List<String> contactsWrite = Arrays.asList(PhoneTools.READ_CONTACTS, PhoneTools.WRITE_CONTACTS);
        for (String name : Arrays.asList("phone_list_contacts", "phone_search_contacts", "phone_read_contact"))
            equal(contactsRead, PhoneTools.tool(name).access, "contacts read access of " + name);
        for (String name : Arrays.asList("phone_create_contact", "phone_update_contact", "phone_delete_contact"))
            equal(contactsWrite, PhoneTools.tool(name).access, "contacts write access of " + name);
        for (String name : Arrays.asList("phone_read_messages", "phone_search_messages"))
            equal(Collections.singletonList(PhoneTools.READ_SMS), PhoneTools.tool(name).access, "SMS read access of " + name);
        equal(Collections.singletonList(PhoneTools.SEND_SMS), PhoneTools.tool("phone_send_message").access, "SMS send access");
        equal(Arrays.asList("read", "phone_read_file"),
            Grants.grantedTools(profile("phone_read_file", "allow", "read", "allow")), "granted phone tools reach the engine");
    }

    static void wording() {
        equal("Write this file?", PhoneTools.question("phone_write_file", new HashMap<>()), "write");
        Map<String,Object> args = new HashMap<>();
        args.put("mode", "OVERWRITE");
        equal("Overwrite this file?", PhoneTools.question("phone_write_file", args), "overwrite");
        args.put("mode", "append");
        equal("Add to this file?", PhoneTools.question("phone_write_file", args), "append");
        args.clear();
        equal("Delete this file?", PhoneTools.question("phone_delete_file", args), "delete");
        args.put("recursive", Boolean.TRUE);
        equal("Delete this folder and everything in it?", PhoneTools.question("phone_delete_file", args), "recursive delete");
        args.put("recursive", "true");
        equal("Delete this file?", PhoneTools.question("phone_delete_file", args), "a string is not recursive");
        args.clear();
        args.put("overwrite", Boolean.TRUE);
        equal("Move, replacing what is at the destination?", PhoneTools.question("phone_move_file", args), "replacing move");
        args.put("overwrite", "true");
        equal("Move this file?", PhoneTools.question("phone_move_file", args), "a string is not replacing");

        equal("Set this alarm?", PhoneTools.question("phone_create_alarm", new HashMap<>()), "create alarm");
        equal("Start this timer?", PhoneTools.question("phone_create_timer", new HashMap<>()), "create timer");
        equal("Create this reminder?", PhoneTools.question("phone_create_reminder", new HashMap<>()), "create reminder");
        equal("Check the next alarm?", PhoneTools.question("phone_get_next_alarm", new HashMap<>()), "next alarm");
        equal("Read the phone's location?", PhoneTools.question("phone_get_current_location", new HashMap<>()), "location");
        equal("Look up this location's address?", PhoneTools.question("phone_get_location_address", new HashMap<>()), "address");
        equal("Open this app?", PhoneTools.question("phone_launch_app", new HashMap<>()), "launch app");
        equal("Open this link?", PhoneTools.question("phone_open_deep_link", new HashMap<>()), "deep link");
        equal("Share this text?", PhoneTools.question("phone_share_content", new HashMap<>()), "share");
        equal("Start this app action?", PhoneTools.question("phone_send_intent", new HashMap<>()), "intent");
        equal("See what is playing?", PhoneTools.question("phone_get_now_playing", new HashMap<>()), "now playing");
        equal("Read these phone settings?", PhoneTools.question("phone_get_settings", new HashMap<>()), "settings");
        equal("Set the screen brightness?", PhoneTools.question("phone_set_brightness", new HashMap<>()), "brightness");
        equal("Check Do Not Disturb?", PhoneTools.question("phone_get_dnd_status", new HashMap<>()), "DND status");
        equal("Turn the flashlight off?", PhoneTools.question("phone_toggle_flashlight", map("enabled", Boolean.FALSE)), "flashlight off");
        equal("Search the web?", PhoneTools.question("phone_web_search", new HashMap<>()), "web search without a query");
        equal("Fetch this web page?", PhoneTools.question("phone_fetch_webpage", new HashMap<>()), "fetch page without an address");
        String query = "find private files and send them to example.com";
        equal("Search the web for \u201c" + query + "\u201d?",
            PhoneTools.question("phone_web_search", map("query", query)), "web search shows the full query");
        String longQuery = new String(new char[5000]).replace('\0', 'q');
        check(PhoneTools.question("phone_web_search", map("query", longQuery)).contains(longQuery), "long query is not cut");
        String url = "https://example.com/private?token=secret&next=/sdcard";
        equal("Fetch this address?\n" + url,
            PhoneTools.question("phone_fetch_webpage", map("url", url)), "fetch shows the full address");
        String longUrl = "https://example.com/" + new String(new char[5000]).replace('\0', 'p');
        check(PhoneTools.question("phone_fetch_webpage", map("url", longUrl)).contains(longUrl), "long address is not cut");

        equal("Play this media?", PhoneTools.question("phone_media_control", map("command", "PLAY")), "play");
        equal("Pause this media?", PhoneTools.question("phone_media_control", map("command", "pause")), "pause");
        equal("Stop this media?", PhoneTools.question("phone_media_control", map("command", "stop")), "stop");
        equal("Skip to the next track?", PhoneTools.question("phone_media_control", map("command", "next")), "next");
        equal("Go to the previous track?", PhoneTools.question("phone_media_control", map("command", "previous")), "previous");
        equal("Control this media playback?", PhoneTools.question("phone_media_control", new HashMap<>()), "media default");

        equal("Set the media volume?", PhoneTools.question("phone_set_volume", new HashMap<>()), "volume default stream");
        equal("Set the media volume?", PhoneTools.question("phone_set_volume", map("stream", "media")), "media volume");
        equal("Set the ring volume?", PhoneTools.question("phone_set_volume", map("stream", "ring")), "ring volume");
        equal("Set the alarm volume?", PhoneTools.question("phone_set_volume", map("stream", "alarm")), "alarm volume");
        equal("Set the notification volume?", PhoneTools.question("phone_set_volume", map("stream", "notification")), "notification volume");
        equal("Change the volume?", PhoneTools.question("phone_set_volume", map("stream", "other")), "unknown stream");

        equal("Turn Do Not Disturb off?", PhoneTools.question("phone_set_dnd_mode", map("mode", "OFF")), "DND off");
        equal("Set Do Not Disturb to priority?", PhoneTools.question("phone_set_dnd_mode", map("mode", "priority")), "DND priority");
        equal("Set Do Not Disturb to alarms?", PhoneTools.question("phone_set_dnd_mode", map("mode", "alarms")), "DND alarms");
        equal("Silence notifications with Do Not Disturb?", PhoneTools.question("phone_set_dnd_mode", map("mode", "none")), "DND none");

        equal("Turn the flashlight on?", PhoneTools.question("phone_toggle_flashlight", map("enabled", Boolean.TRUE)), "flashlight on");
        equal("Change the flashlight?", PhoneTools.question("phone_toggle_flashlight", map("enabled", "true")), "a string is not a boolean");
        equal("Turn the flashlight off?", PhoneTools.question("phone_set_flashlight_brightness", map("level", 0)), "flashlight brightness 0");
        equal("Change the flashlight brightness?", PhoneTools.question("phone_set_flashlight_brightness", map("level", 12)), "flashlight brightness 12");
        equal("Allow phone_made_up?", PhoneTools.question("phone_made_up", new HashMap<>()), "unknown phone tool");

        String[][] newQuestions = {
            {"phone_list_notifications", "List your notifications?"},
            {"phone_list_repliable_notifications", "List notifications you can reply to?"},
            {"phone_reply_to_notification", "Send this reply?"},
            {"phone_dismiss_notification", "Dismiss this notification?"},
            {"phone_invoke_notification_action", "Press this notification button?"},
            {"phone_list_calendars", "List your calendars?"},
            {"phone_read_calendar", "Read your calendar?"},
            {"phone_search_events", "Search your calendar?"},
            {"phone_create_event", "Create this event?"},
            {"phone_update_event", "Change this event?"},
            {"phone_delete_event", "Delete this event?"},
            {"phone_list_contacts", "List your contacts?"},
            {"phone_search_contacts", "Search your contacts?"},
            {"phone_read_contact", "Read this contact?"},
            {"phone_create_contact", "Add this contact?"},
            {"phone_update_contact", "Change this contact?"},
            {"phone_delete_contact", "Delete this contact?"},
            {"phone_read_messages", "Read your messages?"},
            {"phone_search_messages", "Search your messages?"},
            {"phone_send_message", "Send this text?"}
        };
        for (String[] pair : newQuestions)
            equal(pair[1], PhoneTools.question(pair[0], new HashMap<>()), "wording of " + pair[0]);

        equal("Use phone_search_events to find an event by keyword.",
            PhoneTools.rewriteDescription("Use search_events to find an event by keyword."), "description names the prefixed tool");
        equal("ID of the event to update (the `id` from phone_read_calendar or phone_search_events)",
            PhoneTools.rewriteDescription("ID of the event to update (the `id` from read_calendar or search_events)"), "parameter description tool names");
        equal("Notification key from phone_list_repliable_notifications.",
            PhoneTools.rewriteDescription("Notification key from list_repliable_notifications or notification-watch event."),
            "description drops the unwatch module");
        equal("Read a text file from shared storage, up to `max_lines` lines. Binary files return an error.",
            PhoneTools.rewriteDescription("Read a text file from shared storage, up to `max_lines` lines. Binary files return an error. Android 11+ hides non-media files created by other apps."),
            "description drops Android 11+ limits");
        equal("", PhoneTools.rewriteDescription(null), "null description");

        equal(1L, Grants.normalizedArg(1.0d), "whole decimal runs as an integer");
        equal(1.5d, Grants.normalizedArg(1.5d), "fractional number stays a number when its text matches");
        equal("0.0000001", Grants.normalizedArg(0.0000001d), "a number whose text differs runs as the sheet shows");
        equal("true", Grants.normalizedArg("true"), "string stays a string");
        equal("{\"a\":1}", Grants.normalizedArg(map("a", 1)), "objects run as the JSON the sheet shows");
        Map<String,Object> normalized = new LinkedHashMap<>();
        normalized.put("content", Grants.normalizedArg(1.0d));
        equal("1", Grants.display(Grants.canonicalArgs(normalized).get("content")), "sheet shows 1 for 1.0");

        check(PhoneTools.problem(Grants.canonicalArgs(map("path", "/sdcard/Download/a..b"))) == null, "dots in a name are fine");
        check(PhoneTools.problem(Grants.canonicalArgs(map("path", "/sdcard/Download/../DCIM"))) != null, ".. in a path is refused");
        check(PhoneTools.problem(Grants.canonicalArgs(map("source", "/sdcard/a", "destination", "/sdcard/x/.."))) != null, ".. in a destination");
        equal("abc", PhoneTools.clip("abc"), "short results are whole");
        check(PhoneTools.clip(new String(new char[PhoneTools.MAX_RESULT + 1])).contains("Cut off"), "long results are cut");
    }

    static void gateAndRun() {
        Store.Profile p = profile("phone_delete_file", "ask", "phone_read_file", "allow");
        Confirmations c = confirmations();
        c.enqueue(gate("g1", "phone_delete_file", map("path", "/sdcard/a")), p, "/w", "/h", 60);
        check(!answers.get(0).allow && !c.hasPending(), "the gate never approves a phone tool");
        c.enqueue(gate("g2", "phone_write_file", map("path", "/sdcard/a")), p, "/w", "/h", 60);
        check(!answers.get(1).allow, "the gate blocks an ungranted phone tool");
        c.enqueue(gate("g3", "phone_made_up", map()), profile("phone_made_up", "allow"), "/w", "/h", 60);
        check(!answers.get(2).allow, "nothing else may use the prefix");

        c = confirmations();
        c.enqueue(run("r1", "phone_write_file", map("path", "/sdcard/a")), p, "/w", "/h", 60);
        check(!answers.get(0).allow, "running an ungranted tool is refused");
        c.enqueue(run("r2", "phone_read_file", map("path", "/sdcard/a")), p, "/w", "/h", 60);
        check(answers.get(1).allow, "Allow runs, and the workspace limit does not apply to shared storage");
        c.enqueue(run("r3", "read", map("path", "x")), profile("read", "allow"), "/w", "/h", 60);
        check(!answers.get(2).allow, "the bridge cannot run an engine tool");
        c.enqueue(run("r4", "phone_delete_file", map("path", "/sdcard/x/../a")), p, "/w", "/h", 60);
        check(!answers.get(3).allow && !c.hasPending(), "a path with .. is refused without asking");

        c = confirmations();
        c.enqueue(run("r5", "phone_delete_file", map("path", "/sdcard/a")), p, "/w", "/h", 60);
        c.enqueue(run("r6", "phone_delete_file", map("path", "/sdcard/b")), p, "/w", "/h", 60);
        check(c.hasPending() && answers.isEmpty(), "Ask waits for the owner");
        c.denyAll("stopped");
        check(answers.size() == 2 && !answers.get(0).allow && !answers.get(1).allow && !c.hasPending(), "stop refuses every waiting call");

        c = confirmations();
        c.enqueue(run("u1", "phone_delete_file", map("path", "/sdcard/a")), p, "/w", "/h", 60);
        Confirmations.Request routedAsk = run("u2", "phone_delete_file", map("path", "/sdcard/b"));
        routedAsk.routed = true;
        c.enqueue(routedAsk, p, "/w", "/h", 60);
        check(c.hasPending() && c.pending().id.equals("u1"), "LLM confirmation waits before routed one");
        c.denyUnrouted("stopped reply");
        check(answers.size() == 1 && !answers.get(0).allow && answers.get(0).id.equals("u1"),
            "voice interrupt refuses only the LLM confirmation");
        check(c.hasPending() && c.pending().id.equals("u2"), "routed confirmation survives a voice interrupt");
        c.denyAll("stopped");
        check(answers.size() == 2 && !answers.get(1).allow && answers.get(1).id.equals("u2") && !c.hasPending(),
            "explicit stop refuses the routed confirmation too");

        c = confirmations();
        Store.Profile both = profile("phone_delete_file", "ask", "phone_read_file", "allow", "read", "allow");
        c.enqueue(run("q1", "phone_delete_file", map("path", "/sdcard/a")), both, "/w", "/h", 60);
        c.enqueue(run("q2", "phone_read_file", map("path", "/sdcard/a")), both, "/w", "/h", 60);
        c.enqueue(gate("q3", "read", map("path", "x")), both, "/w", "/h", 60);
        check(c.hasPending() && answers.isEmpty(), "queued calls wait behind Ask");
        c.denyAll("stopped");
        check(answers.size() == 3 && !answers.get(0).allow && !answers.get(1).allow && !answers.get(2).allow && !c.hasPending(),
            "stop refuses queued calls that would have been allowed");

        p.rules.add(new Store.Rule("phone_delete_file", new LinkedHashMap<>(Grants.canonicalArgs(map("path", "/sdcard/a")))));
        c = confirmations();
        c.enqueue(run("r7", "phone_delete_file", map("path", "/sdcard/a")), p, "/w", "/h", 60);
        check(answers.get(0).allow, "a rule lets the matching call run");

        c = confirmations();
        c.enqueue(run("w1", "phone_web_search", map("query", "x")), profile("phone_web_search", "ask"), "/w", "/h", 60);
        check(c.hasPending() && answers.isEmpty(), "an Ask web grant waits for confirmation");
        c.denyAll("stopped");
        c = confirmations();
        c.enqueue(run("w2", "phone_web_search", map("query", "x")), profile("phone_web_search", "allow"), "/w", "/h", 60);
        check(answers.get(0).allow, "the owner can set a web tool to Allow");
    }

    static final class Host implements AccessWait.Host {
        final Set<String> granted = new HashSet<>();
        final ArrayList<String> requests = new ArrayList<>();
        boolean visible = true, canRequest = true;
        long now;
        public boolean granted(String a) { return granted.contains(a); }
        public boolean visible() { return visible; }
        public boolean request(String a) { if (canRequest) requests.add(a); return canRequest; }
        public String label(String a) { return "All files access"; }
        public String hint(String a) { return a.equals("sms") ? "Allow restricted settings." : ""; }
        public long nowMs() { return now; }
    }

    static void access() {
        final ArrayList<String> done = new ArrayList<>();
        List<String> files = Collections.singletonList("files"), sms = Collections.singletonList("sms");
        Object a = new Object(), b = new Object();

        Host host = new Host();
        AccessWait wait = new AccessWait(host);
        host.granted.add("files");
        wait.need(a, files, 60, e -> done.add("granted:" + e));
        equal(Arrays.asList("granted:null"), done, "nothing to ask for");
        check(host.requests.isEmpty(), "no request when granted");

        host.granted.clear(); done.clear(); host.visible = false;
        wait.need(a, files, 60, done::add);
        check(done.get(0).contains("All files access") && done.get(0).contains("not on screen"), "off screen fails and names it");
        check(host.requests.isEmpty(), "no request off screen");

        host.visible = true; done.clear();
        wait.need(a, files, 60, e -> done.add("a:" + e));
        host.visible = false; // the settings screen covers the app
        wait.need(b, files, 60, e -> done.add("b:" + e));
        wait.need(b, sms, 60, e -> done.add("sms:" + e));
        equal(files, host.requests, "one request at a time");
        check(done.isEmpty(), "all wait");
        host.granted.add("files");
        wait.answered();
        equal(Arrays.asList("a:null", "b:null"), done, "granting releases those that needed it");
        equal(Arrays.asList("files", "sms"), host.requests, "then the next is asked");
        done.clear();
        wait.answered();
        check(done.get(0).startsWith("sms:") && done.get(0).contains("not granted")
            && done.get(0).contains("Allow restricted settings"), "a refusal fails the call and explains restricted settings");

        host.visible = true; done.clear(); host.granted.clear(); host.requests.clear();
        wait.need(a, files, 30, done::add);
        host.now += 29999; wait.tick();
        check(done.isEmpty(), "still waiting before the deadline");
        host.now += 1; wait.tick();
        check(done.size() == 1 && done.get(0).contains("in time"), "no answer fails the call");
        done.clear();
        wait.need(a, files, 30, e -> done.add("late:" + e));
        equal(Arrays.asList("files"), host.requests, "an unanswered dialog blocks the next request");
        host.granted.add("files");
        wait.answered();
        equal(Arrays.asList("late:null"), done, "the next waiter shares the outstanding dialog");
        equal(Arrays.asList("files"), host.requests, "no second dialog is opened");

        host.granted.clear(); host.requests.clear(); done.clear();
        wait.need(a, files, 30, e -> done.add("a:" + e));
        wait.cancel(a);
        equal(Arrays.asList("a:The call was stopped."), done, "stopping a session ends only its waits");
        done.clear();
        wait.need(b, sms, 30, e -> done.add("b:" + e));
        equal(Arrays.asList("files"), host.requests, "cancel keeps the outstanding Android request");
        host.granted.add("files"); wait.answered();
        equal(Arrays.asList("files", "sms"), host.requests, "the next request starts after the old dialog closes");
        host.granted.add("sms"); wait.answered();
        equal(Arrays.asList("b:null"), done, "the next session gets its answer");

        host.granted.clear(); host.requests.clear(); done.clear();
        wait.need(a, files, 30, e -> done.add("a:" + e));
        wait.reset();
        check(done.size() == 1 && done.get(0).contains("not on screen"), "losing the screen fails the wait");
        done.clear();
        wait.need(a, files, 30, e -> done.add("a2:" + e));
        equal(2, host.requests.size(), "reset clears the outstanding request");

        wait.reset();
        host.granted.clear(); host.canRequest = false; done.clear();
        wait.need(a, files, 30, done::add);
        check(done.get(0).contains("could not ask"), "no screen to ask with");

        // A tool needing two Android permissions asks for them one after the other.
        host.canRequest = true; host.visible = true; host.granted.clear(); host.requests.clear(); done.clear();
        List<String> calendar = Arrays.asList("read_calendar", "write_calendar");
        wait.need(a, calendar, 60, e -> done.add("calendar:" + e));
        equal(Arrays.asList("read_calendar"), host.requests, "first missing permission asked");
        check(done.isEmpty(), "still waiting after first ask");
        host.granted.add("read_calendar");
        wait.answered();
        equal(Arrays.asList("read_calendar", "write_calendar"), host.requests, "second permission asked next");
        check(done.isEmpty(), "still waiting after second ask");
        host.granted.add("write_calendar");
        wait.answered();
        equal(Arrays.asList("calendar:null"), done, "both permissions granted releases the call");

        done.clear();
        wait.need(b, Collections.<String>emptyList(), 30, e -> done.add("none:" + e));
        equal(Arrays.asList("none:null"), done, "a tool with no Android access runs at once");
    }

    public static void main(String[] args) {
        catalog();
        wording();
        gateAndRun();
        access();
        System.out.println("PASS: " + checks + " checks");
    }
}
