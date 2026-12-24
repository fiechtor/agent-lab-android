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

    static void area(String name, List<String> read, List<String> write) {
        List<String> all = new ArrayList<>(), writes = new ArrayList<>();
        for (Grants.Tool t : Grants.areaTools(name, null)) {
            all.add(t.name);
            if (t.write) writes.add(t.name);
            equal(t.write ? "ask" : "allow", t.defaultLevel(), "default level of " + t.name);
        }
        List<String> expectedAll = new ArrayList<>(read);
        expectedAll.addAll(write);
        equal(expectedAll, all, name + " tools");
        equal(write, writes, name + " write tools");
    }

    static void catalog() {
        area("Your files",
            Arrays.asList("phone_browse_files", "phone_search_files", "phone_read_file"),
            Arrays.asList("phone_write_file", "phone_create_directory", "phone_move_file", "phone_delete_file"));
        area("Notifications",
            Arrays.asList("phone_list_notifications", "phone_list_repliable_notifications"),
            Arrays.asList("phone_reply_to_notification", "phone_dismiss_notification", "phone_invoke_notification_action"));
        area("Calendar",
            Arrays.asList("phone_list_calendars", "phone_read_calendar", "phone_search_events"),
            Arrays.asList("phone_create_event", "phone_update_event", "phone_delete_event"));
        area("Contacts",
            Arrays.asList("phone_list_contacts", "phone_search_contacts", "phone_read_contact"),
            Arrays.asList("phone_create_contact", "phone_update_contact", "phone_delete_contact"));
        area("SMS",
            Arrays.asList("phone_read_messages", "phone_search_messages"),
            Arrays.asList("phone_send_message"));
        equal(Arrays.asList("Workspace files", "Shell", "Asking", "Todo list", "Sessions", "Your files",
            "Notifications", "Calendar", "Contacts", "SMS"), Grants.areas(), "areas");
        for (PhoneTools.Tool t : PhoneTools.CATALOG) {
            check(PhoneTools.isPhone(t.name), "phone tools carry the prefix");
            check(!t.access.isEmpty(), "access of " + t.name);
            check(!Grants.defaultGrants().containsKey(t.name), "a new profile has no phone tool: " + t.name);
        }
        for (Grants.Tool t : Grants.CATALOG)
            if (PhoneTools.tool(t.name) == null) check(!PhoneTools.isPhone(t.name), "no engine tool takes the prefix");
        equal(Arrays.asList("read", "phone_read_file"),
            Grants.grantedTools(profile("phone_read_file", "allow", "read", "allow")), "granted phone tools reach the engine");

        // Each tool asks Android for exactly what it needs.
        List<String> calendarRead = Collections.singletonList(PhoneTools.READ_CALENDAR);
        List<String> calendarWrite = Arrays.asList(PhoneTools.READ_CALENDAR, PhoneTools.WRITE_CALENDAR);
        List<String> contactsRead = Collections.singletonList(PhoneTools.READ_CONTACTS);
        List<String> contactsWrite = Arrays.asList(PhoneTools.READ_CONTACTS, PhoneTools.WRITE_CONTACTS);
        List<String> smsRead = Collections.singletonList(PhoneTools.READ_SMS);
        List<String> smsSend = Collections.singletonList(PhoneTools.SEND_SMS);
        List<String> notifications = Collections.singletonList(PhoneTools.NOTIFICATION_ACCESS);
        equal(notifications, PhoneTools.tool("phone_list_notifications").access, "notification list access");
        equal(notifications, PhoneTools.tool("phone_list_repliable_notifications").access, "repliable list access");
        equal(notifications, PhoneTools.tool("phone_reply_to_notification").access, "reply access");
        equal(notifications, PhoneTools.tool("phone_dismiss_notification").access, "dismiss access");
        equal(notifications, PhoneTools.tool("phone_invoke_notification_action").access, "notification action access");
        equal(calendarRead, PhoneTools.tool("phone_list_calendars").access, "list calendars access");
        equal(calendarRead, PhoneTools.tool("phone_read_calendar").access, "read calendar access");
        equal(calendarRead, PhoneTools.tool("phone_search_events").access, "search events access");
        equal(calendarWrite, PhoneTools.tool("phone_create_event").access, "create event access");
        equal(calendarWrite, PhoneTools.tool("phone_update_event").access, "update event access");
        equal(calendarWrite, PhoneTools.tool("phone_delete_event").access, "delete event access");
        equal(contactsRead, PhoneTools.tool("phone_list_contacts").access, "list contacts access");
        equal(contactsRead, PhoneTools.tool("phone_search_contacts").access, "search contacts access");
        equal(contactsRead, PhoneTools.tool("phone_read_contact").access, "read contact access");
        equal(contactsWrite, PhoneTools.tool("phone_create_contact").access, "create contact access");
        equal(contactsWrite, PhoneTools.tool("phone_update_contact").access, "update contact access");
        equal(contactsWrite, PhoneTools.tool("phone_delete_contact").access, "delete contact access");
        equal(smsRead, PhoneTools.tool("phone_read_messages").access, "read messages access");
        equal(smsRead, PhoneTools.tool("phone_search_messages").access, "search messages access");
        equal(smsSend, PhoneTools.tool("phone_send_message").access, "send message access");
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

        // Every tool in the four new areas has its own wording.
        String[][] questions = {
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
        for (String[] pair : questions)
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
    }

    public static void main(String[] args) {
        catalog();
        wording();
        gateAndRun();
        access();
        System.out.println("PASS: " + checks + " checks");
    }
}
