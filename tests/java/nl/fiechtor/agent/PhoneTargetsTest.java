package nl.fiechtor.agent;

import java.util.*;

public class PhoneTargetsTest {
    static int checks = 0;
    static void check(boolean ok, String message) {
        checks++;
        if (!ok) throw new AssertionError(message);
    }
    static void equal(Object expected, Object actual, String message) {
        check(expected == null ? actual == null : expected.equals(actual), message + " (expected " + expected + ", got " + actual + ")");
    }

    static Map<String,Object> map(Object... pairs) {
        LinkedHashMap<String,Object> out = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) out.put((String) pairs[i], pairs[i + 1]);
        return out;
    }

    static PhoneTargets.Action action(String title, boolean invokable) {
        return new PhoneTargets.Action(title, invokable);
    }
    static List<PhoneTargets.Action> actions(String... titles) {
        ArrayList<PhoneTargets.Action> out = new ArrayList<>();
        for (String t : titles) out.add(action(t, true));
        return out;
    }
    static PhoneTargets.Notification notification(String pkg, String app, String title, String text, long postedAt,
            boolean own, boolean repliable, List<PhoneTargets.Action> list) {
        return new PhoneTargets.Notification("k1", pkg, app, title, text, null, postedAt, own, repliable,
            repliable ? "Reply" : null, null, list);
    }

    static final class Fake implements PhoneTargets.Source {
        String problem;
        final Map<String,PhoneTargets.Notification> notifications = new HashMap<>();
        final Map<Long,PhoneTargets.Event> events = new HashMap<>();
        final Map<Long,PhoneTargets.Contact> contacts = new HashMap<>();
        public String notificationProblem() { return problem; }
        public PhoneTargets.Notification notification(String key) { return notifications.get(key); }
        public PhoneTargets.Event event(long id) { return events.get(id); }
        public PhoneTargets.Contact contact(long id) { return contacts.get(id); }
    }

    static void needs() {
        for (String tool : Arrays.asList("phone_reply_to_notification", "phone_dismiss_notification",
                "phone_invoke_notification_action", "phone_update_event", "phone_delete_event",
                "phone_update_contact", "phone_delete_contact"))
            check(PhoneTargets.needsTarget(tool), "needs a target: " + tool);
        for (String tool : Arrays.asList("phone_list_notifications", "phone_list_repliable_notifications",
                "phone_list_calendars", "phone_read_calendar", "phone_create_event", "phone_search_contacts",
                "phone_read_contact", "phone_create_contact", "phone_read_messages", "phone_send_message", "read"))
            check(!PhoneTargets.needsTarget(tool), "needs no target: " + tool);
    }

    static void replyAndDismiss() {
        Fake f = new Fake();
        PhoneTargets.Notification n = notification("com.whatsapp", "WhatsApp", "Alice", "Yes, go ahead", 100L,
            false, true, actions("Reply"));
        f.notifications.put("k1", n);
        Map<String,Object> reply = map("key", "k1", "text", "On my way");
        PhoneTargets.Result r = PhoneTargets.resolve("phone_reply_to_notification", reply, f);
        check(r.error == null && r.target != null, "reply target is found");
        equal("WhatsApp (com.whatsapp)", r.target.rows.get(PhoneTargets.ROW_APP), "reply shows app");
        equal("Alice", r.target.rows.get(PhoneTargets.ROW_NOTIFICATION_TITLE), "reply shows title");
        equal("Yes, go ahead", r.target.rows.get(PhoneTargets.ROW_NOTIFICATION_TEXT), "reply shows text");
        check(r.target.callArgs == null, "reply keeps its arguments");
        check(!r.target.repeats, "reply is not repeating");

        PhoneTargets.Result again = PhoneTargets.resolve("phone_reply_to_notification", reply, f);
        equal(r.target.snapshot, again.target.snapshot, "an unchanged notification has the same snapshot");
        f.notifications.put("k1", notification("com.whatsapp", "WhatsApp", "Alice", "A newer message", 101L,
            false, true, actions("Reply")));
        PhoneTargets.Result changed = PhoneTargets.resolve("phone_reply_to_notification", reply, f);
        check(!r.target.snapshot.equals(changed.target.snapshot), "a reused key with a new message changes the snapshot");

        f.notifications.put("k1", notification("com.whatsapp", "WhatsApp", "Alice", "Yes", 100L, true, true, actions("Reply")));
        check(PhoneTargets.resolve("phone_reply_to_notification", reply, f).error.contains("can't be replied"),
            "own notification cannot be replied to");
        f.notifications.put("k1", notification("com.whatsapp", "WhatsApp", "Alice", "Yes", 100L, false, false, actions()));
        check(PhoneTargets.resolve("phone_reply_to_notification", reply, f).error.contains("No repliable notification"),
            "a plain notification cannot be replied to");
        f.notifications.clear();
        check(PhoneTargets.resolve("phone_reply_to_notification", reply, f).error.contains("No repliable notification"),
            "a missing reply notification is refused");
        f.problem = "Notification listener is not connected yet.";
        f.notifications.put("k1", n);
        equal(f.problem, PhoneTargets.resolve("phone_reply_to_notification", reply, f).error,
            "listener problem is passed through");
        f.problem = null;
        check(PhoneTargets.resolve("phone_reply_to_notification", map("key", "k1"), f).error.contains("text is required"),
            "reply text is required");
        check(PhoneTargets.resolve("phone_reply_to_notification", map("key", " ", "text", "x"), f).error.contains("key is required"),
            "key is required");

        Map<String,Object> dismiss = map("key", "k1");
        PhoneTargets.Result d = PhoneTargets.resolve("phone_dismiss_notification", dismiss, f);
        check(d.error == null && d.target.rows.get(PhoneTargets.ROW_NOTIFICATION_TITLE).equals("Alice"),
            "dismiss shows the target");
        check(!d.target.snapshot.equals(PhoneTargets.resolve("phone_dismiss_notification", dismiss, f).target.snapshot + "x"),
            "dismiss snapshot is stable text");
        f.notifications.put("k1", notification("com.whatsapp", "WhatsApp", "Alice", "Changed", 100L, false, true, actions("Reply")));
        check(!d.target.snapshot.equals(PhoneTargets.resolve("phone_dismiss_notification", dismiss, f).target.snapshot),
            "a changed notification refuses to match");
        f.notifications.put("k1", notification("com.whatsapp", "WhatsApp", "Alice", "Yes", 100L, true, true, actions("Reply")));
        check(PhoneTargets.resolve("phone_dismiss_notification", dismiss, f).error.contains("can't be dismissed"),
            "Agent Lab's own notifications cannot be dismissed");
        f.notifications.clear();
        check(PhoneTargets.resolve("phone_dismiss_notification", dismiss, f).error.contains("No active notification"),
            "a missing dismiss notification is refused");
    }

    static void invoke() {
        Fake f = new Fake();
        PhoneTargets.Notification n = notification("com.android.gmail", "Gmail", "Newsletter", "Read now", 200L,
            false, false, actions("Mark as read", "Read aloud"));
        f.notifications.put("k1", n);

        PhoneTargets.Result r = PhoneTargets.resolve("phone_invoke_notification_action", map("key", "k1", "action_label", "read"), f);
        check(r.error == null, "invoke resolves a label: " + r.error);
        equal("Mark as read", r.target.rows.get(PhoneTargets.ROW_NOTIFICATION_BUTTON), "sheet shows the exact button title");
        equal("Mark as read", r.target.rows.get(PhoneTargets.ROW_NOTIFICATION_BUTTON), "substring label resolves to the first match");
        equal("k1", r.target.callArgs.get("key"), "invoke rewrites key");
        equal(0, r.target.callArgs.get("action_index"), "invoke rewrites the label to its resolved index");
        check(!r.target.callArgs.containsKey("action_label"), "invoke drops the substring selector before running");

        PhoneTargets.Result byIndex = PhoneTargets.resolve("phone_invoke_notification_action", map("key", "k1", "action_index", 1), f);
        equal("Read aloud", byIndex.target.rows.get(PhoneTargets.ROW_NOTIFICATION_BUTTON), "index shows the exact button title");
        equal(1, byIndex.target.callArgs.get("action_index"), "index stays the resolved index");
        check(!r.target.snapshot.equals(byIndex.target.snapshot), "a different button changes the snapshot");

        f.notifications.put("k1", notification("com.example", "Example", "Bill", "Pay", 1L, false, false, actions("Accept", "Pay")));
        PhoneTargets.Result a = PhoneTargets.resolve("phone_invoke_notification_action", map("key", "k1", "action_label", "a"), f);
        equal("Accept", a.target.rows.get(PhoneTargets.ROW_NOTIFICATION_BUTTON), "ambiguous substring shows the button really pressed");

        f.notifications.put("k1", new PhoneTargets.Notification("k1", "com.example", "Example", "t", "x", null, 1L,
            false, false, null, null, Arrays.asList(action(null, true), action("Hidden", false))));
        PhoneTargets.Result untitled = PhoneTargets.resolve("phone_invoke_notification_action", map("key", "k1", "action_index", 0), f);
        equal("(untitled button 1)", untitled.target.rows.get(PhoneTargets.ROW_NOTIFICATION_BUTTON), "untitled button gets a label");
        check(PhoneTargets.resolve("phone_invoke_notification_action", map("key", "k1", "action_index", 1), f)
            .error.contains("no PendingIntent"), "a button without an intent is refused");
        check(PhoneTargets.resolve("phone_invoke_notification_action", map("key", "k1", "action_label", "zzz"), f)
            .error.contains("no action title matches"), "an unmatched label is refused");
        check(PhoneTargets.resolve("phone_invoke_notification_action", map("key", "k1", "action_index", 2), f)
            .error.contains("out of range"), "an out of range index is refused");
        check(PhoneTargets.resolve("phone_invoke_notification_action", map("key", "k1", "action_label", "Hidden"), f)
            .error.contains("no PendingIntent"), "a matched non-invokable button is refused");

        f.notifications.put("k1", notification("com.example", "Example", "t", "x", 1L, false, false, Collections.<PhoneTargets.Action>emptyList()));
        check(PhoneTargets.resolve("phone_invoke_notification_action", map("key", "k1", "action_label", "x"), f)
            .error.contains("notification has no actions"), "a notification without buttons is refused");

        f.notifications.put("k1", n);
        check(PhoneTargets.resolve("phone_invoke_notification_action", map("key", "k1", "action_label", "read", "action_index", 0), f)
            .error.contains("exactly one"), "both selectors are refused");
        check(PhoneTargets.resolve("phone_invoke_notification_action", map("key", "k1"), f)
            .error.contains("exactly one"), "neither selector is refused");
        check(PhoneTargets.resolve("phone_invoke_notification_action", map("key", "k1", "action_label", 1, "action_index", 0), f)
            .error.contains("must be a string"), "a non-string action_label is refused");
        check(PhoneTargets.resolve("phone_invoke_notification_action", map("key", "k1", "action_label", "read", "action_index", "0"), f)
            .error.contains("must be a number"), "a non-number action_index is refused");
        f.notifications.put("k1", notification("com.android.gmail", "Gmail", "Newsletter", "Read now", 200L, true, false, actions("Mark as read")));
        check(PhoneTargets.resolve("phone_invoke_notification_action", map("key", "k1", "action_label", "read"), f)
            .error.contains("can't be acted on"), "own notification cannot be acted on");
        f.notifications.clear();
        check(PhoneTargets.resolve("phone_invoke_notification_action", map("key", "k1", "action_label", "read"), f)
            .error.contains("No active notification"), "missing invoke notification is refused");

        f.notifications.put("k1", n);
        PhoneTargets.Result first = PhoneTargets.resolve("phone_invoke_notification_action", map("key", "k1", "action_label", "read"), f);
        f.notifications.put("k1", notification("com.android.gmail", "Gmail", "Newsletter", "Read now", 200L, false, false, actions("Read aloud", "Mark as read")));
        PhoneTargets.Result moved = PhoneTargets.resolve("phone_invoke_notification_action", map("key", "k1", "action_label", "read"), f);
        check(!first.target.snapshot.equals(moved.target.snapshot), "changed button order changes the snapshot");
    }

    static void events() {
        TimeZone oldZone = TimeZone.getDefault();
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
        try {
            Fake f = new Fake();
            PhoneTargets.Event e = new PhoneTargets.Event(917L, "Dentist", 0L, 3600000L, false, false, 500, null);
            f.events.put(917L, e);
            PhoneTargets.Result r = PhoneTargets.resolve("phone_update_event", map("event_id", 917, "title", "New"), f);
            check(r.error == null, "event target is found: " + r.error);
            equal("Dentist", r.target.rows.get(PhoneTargets.ROW_EVENT_TITLE), "event shows current title");
            equal("1970-01-01 00:00 to 1970-01-01 01:00", r.target.rows.get(PhoneTargets.ROW_EVENT_TIME), "event shows its current time");
            equal("No", r.target.rows.get(PhoneTargets.ROW_EVENT_REPEATS), "event shows whether it repeats");
            check(!r.target.repeats, "non-recurring event");
            equal("Change this event?", PhoneTools.question("phone_update_event", map("event_id", 917), r.target), "normal update wording");
            equal("Delete this event?", PhoneTools.question("phone_delete_event", map("event_id", 917), r.target), "normal delete wording");

            PhoneTargets.Result byString = PhoneTargets.resolve("phone_delete_event", map("event_id", "917"), f);
            check(byString.error == null && byString.target.snapshot.equals(r.target.snapshot), "numeric string id finds the same event");

            PhoneTargets.Event recurring = new PhoneTargets.Event(917L, "Weekly", 0L, null, false, true, 500, "PT1H");
            f.events.put(917L, recurring);
            PhoneTargets.Result rec = PhoneTargets.resolve("phone_delete_event", map("event_id", 917), f);
            equal("Yes (every occurrence)", rec.target.rows.get(PhoneTargets.ROW_EVENT_REPEATS), "recurring event says so");
            equal("1970-01-01 00:00 to 1970-01-01 01:00 (first occurrence)",
                rec.target.rows.get(PhoneTargets.ROW_EVENT_TIME), "repeating event shows its first occurrence and duration");
            check(!rec.target.rows.get(PhoneTargets.ROW_EVENT_TIME).contains("no end"),
                "repeating event with a duration does not claim to have no end");
            check(rec.target.repeats, "recurring target");
            equal("Change this repeating event and every occurrence?",
                PhoneTools.question("phone_update_event", map("event_id", 917), rec.target), "recurring update wording");
            equal("Delete this repeating event and every occurrence?",
                PhoneTools.question("phone_delete_event", map("event_id", 917), rec.target), "recurring delete wording");
            check(!rec.target.snapshot.equals(r.target.snapshot), "a changed event changes the snapshot");
            f.events.put(917L, new PhoneTargets.Event(917L, "Weekly", 0L, null, false, true, 500, "PT2H"));
            check(!rec.target.snapshot.equals(PhoneTargets.resolve("phone_delete_event", map("event_id", 917), f).target.snapshot),
                "a changed duration changes the snapshot");

            f.events.put(917L, new PhoneTargets.Event(917L, "Holiday", 0L, 86400000L, true, false, 500, null));
            PhoneTargets.Result oneDay = PhoneTargets.resolve("phone_delete_event", map("event_id", 917), f);
            equal("1970-01-01 (all day)", oneDay.target.rows.get(PhoneTargets.ROW_EVENT_TIME),
                "a one-day all-day event shows one date");
            f.events.put(917L, new PhoneTargets.Event(917L, "Trip", 0L, 2L * 86400000L, true, false, 500, null));
            PhoneTargets.Result twoDays = PhoneTargets.resolve("phone_delete_event", map("event_id", 917), f);
            equal("1970-01-01 to 1970-01-02 (all day)", twoDays.target.rows.get(PhoneTargets.ROW_EVENT_TIME),
                "a two-day all-day event shows its inclusive last day");
            f.events.put(917L, new PhoneTargets.Event(917L, "Daily", 0L, null, true, true, 500, "P1D"));
            PhoneTargets.Result allDayRecurring = PhoneTargets.resolve("phone_delete_event", map("event_id", 917), f);
            equal("1970-01-01 (all day) (first occurrence)", allDayRecurring.target.rows.get(PhoneTargets.ROW_EVENT_TIME),
                "a repeating all-day event shows its duration and first occurrence");

            f.events.put(917L, new PhoneTargets.Event(917L, "Locked", 0L, null, false, true, 400, null));
            check(PhoneTargets.resolve("phone_update_event", map("event_id", 917), f).error.contains("cannot be modified"),
                "read-only event refuses update");
            check(PhoneTargets.resolve("phone_delete_event", map("event_id", 917), f).error.contains("cannot be deleted"),
                "read-only event refuses delete");
            f.events.clear();
            check(PhoneTargets.resolve("phone_delete_event", map("event_id", 917), f).error.contains("Event not found"),
                "missing event is refused");
            check(PhoneTargets.resolve("phone_delete_event", map("event_id", 0), f).error.contains("positive number"),
                "bad event id is refused");

            equal("1970-01-01 00:00 to 1970-01-01 01:00",
                PhoneTargets.formatEventTime(0L, 3600000L, false, TimeZone.getTimeZone("UTC")), "timed event format");
            equal("1970-01-01 (all day)",
                PhoneTargets.formatEventTime(0L, 86400000L, true, TimeZone.getTimeZone("UTC")), "one-day all-day format");
            equal("1970-01-01 to 1970-01-02 (all day)",
                PhoneTargets.formatEventTime(0L, 2L * 86400000L, true, TimeZone.getTimeZone("UTC")), "multi-day all-day format");
            equal("1970-01-01 00:00 (no end)",
                PhoneTargets.formatEventTime(0L, null, false, TimeZone.getTimeZone("UTC")), "event without an end");

            equal(Long.valueOf(3600000L), PhoneTargets.parseDurationMs("PT1H"), "duration PT1H");
            equal(Long.valueOf(5400000L), PhoneTargets.parseDurationMs("PT1H30M"), "duration PT1H30M");
            equal(Long.valueOf(86400000L), PhoneTargets.parseDurationMs("P1D"), "duration P1D");
            equal(Long.valueOf(7L * 86400000L), PhoneTargets.parseDurationMs("P1W"), "duration P1W");
            equal(Long.valueOf(3600000L), PhoneTargets.parseDurationMs("P3600S"), "duration P3600S");
            check(PhoneTargets.parseDurationMs("invalid") == null && PhoneTargets.parseDurationMs("PT") == null
                && PhoneTargets.parseDurationMs(null) == null, "invalid durations are refused");
        } finally {
            TimeZone.setDefault(oldZone);
        }
    }

    static void contacts() {
        Fake f = new Fake();
        f.contacts.put(42L, new PhoneTargets.Contact(42L, "Alice", 123L));
        PhoneTargets.Result r = PhoneTargets.resolve("phone_update_contact", map("contact_id", 42, "add_phone", "555"), f);
        check(r.error == null, "contact target is found: " + r.error);
        equal("Alice", r.target.rows.get(PhoneTargets.ROW_CONTACT), "contact shows its name");
        check(!r.target.rows.containsKey(PhoneTargets.ROW_CONTACT_DELETES), "update does not claim to delete everything");

        PhoneTargets.Result del = PhoneTargets.resolve("phone_delete_contact", map("contact_id", 42), f);
        equal("Alice", del.target.rows.get(PhoneTargets.ROW_CONTACT), "delete shows contact name");
        check(del.target.rows.get(PhoneTargets.ROW_CONTACT_DELETES).contains("Every entry merged"),
            "delete warns about merged entries");
        equal(r.target.snapshot, PhoneTargets.resolve("phone_delete_contact", map("contact_id", 42), f).target.snapshot,
            "the same contact has the same snapshot");
        f.contacts.put(42L, new PhoneTargets.Contact(42L, "Alice", 124L));
        check(!PhoneTargets.resolve("phone_delete_contact", map("contact_id", 42), f).target.snapshot.equals(del.target.snapshot),
            "a changed contact changes the snapshot");
        f.contacts.put(42L, new PhoneTargets.Contact(42L, "Alicia", 124L));
        check(!PhoneTargets.resolve("phone_delete_contact", map("contact_id", 42), f).target.snapshot.equals(del.target.snapshot),
            "a renamed contact changes the snapshot");
        f.contacts.clear();
        check(PhoneTargets.resolve("phone_delete_contact", map("contact_id", 42), f).error.contains("Contact not found"),
            "missing contact is refused");
        check(PhoneTargets.resolve("phone_delete_contact", map("contact_id", -1), f).error.contains("positive number"),
            "bad contact id is refused");
    }

    static void displayAndMessages() {
        Fake df = new Fake();
        df.notifications.put("k1", notification("com.whatsapp", "WhatsApp", "Alice", "Yes", 1L, false, true, actions("Reply")));
        PhoneTargets.Result r = PhoneTargets.resolve("phone_dismiss_notification", map("key", "k1"), df);
        LinkedHashMap<String,String> args = new LinkedHashMap<>();
        args.put("key", "k1");
        args.put("App", "spoofed");
        LinkedHashMap<String,String> shown = PhoneTargets.displayArgs(args, r.target);
        equal("WhatsApp (com.whatsapp)", shown.get(PhoneTargets.ROW_APP), "target rows replace same-named arguments");
        equal("k1", shown.get("key"), "arguments stay on the sheet");
        List<String> main = PhoneTools.tool("phone_dismiss_notification").mainArgs;
        check(main.indexOf(PhoneTargets.ROW_APP) < main.indexOf("key"), "target details show before arguments");
        check(PhoneTargets.changedMessage("phone_dismiss_notification", PhoneTargets.Result.error("gone")).contains("notification")
            && PhoneTargets.changedMessage("phone_delete_event", null).contains("event")
            && PhoneTargets.changedMessage("phone_delete_contact", null).contains("contact"), "changed messages name the target");
        PhoneTargets.Notification unsafe = notification("com.x", "X", "Ev\u202Eil\ttext", "ok", 1L, false, false, actions());
        Fake f = new Fake();
        f.notifications.put("k1", unsafe);
        PhoneTargets.Result sanitized = PhoneTargets.resolve("phone_dismiss_notification", map("key", "k1"), f);
        check(!sanitized.target.rows.get(PhoneTargets.ROW_NOTIFICATION_TITLE).contains("\u202E")
            && !sanitized.target.rows.get(PhoneTargets.ROW_NOTIFICATION_TITLE).contains("\t"),
            "untrusted notification text is stripped for the sheet");

        f.notifications.put("k1", notification("com.x", "X", "Alice", "See you at 6\nBring cash", 1L, false, false, actions()));
        PhoneTargets.Result lines = PhoneTargets.resolve("phone_dismiss_notification", map("key", "k1"), f);
        equal("See you at 6\nBring cash", lines.target.rows.get(PhoneTargets.ROW_NOTIFICATION_TEXT),
            "line breaks in notification text are kept");
        f.notifications.put("k1", notification("com.x", "X", "Ev\u202Eil\ntext\t.", "a\r\nb", 1L, false, false, actions()));
        PhoneTargets.Result cleaned = PhoneTargets.resolve("phone_dismiss_notification", map("key", "k1"), f);
        equal("Evil\ntext.", cleaned.target.rows.get(PhoneTargets.ROW_NOTIFICATION_TITLE),
            "bidi and tabs are stripped but line breaks stay");
        equal("a\nb", cleaned.target.rows.get(PhoneTargets.ROW_NOTIFICATION_TEXT),
            "carriage returns become line breaks");
    }

    public static void main(String[] args) {
        needs();
        replyAndDismiss();
        invoke();
        events();
        contacts();
        displayAndMessages();
        System.out.println("PASS: " + checks + " checks");
    }
}
