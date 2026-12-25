package nl.fiechtor.chatproto;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

// The fixed sample conversation and the timed events Replay feeds into ChatModel.
final class Sample {
    static final String OWNER1 = "Plan my Saturday from my notes and calendar, and text Sam that I'll be 20 minutes late.";
    static final String OWNER2 = "Also delete the old note.";
    static final String OWNER3 = "Try again.";

    static final String NOTE_SATURDAY = String.join("\n",
        "# Saturday",
        "- 09:00 gym at Riverside Fitness",
        "- 11:00 brunch with Alex at Market Hall",
        "- 14:00 work on the shed",
        "- 18:30 dinner with Sam at Rico's");

    static final String CALENDAR_JSON = String.join("\n",
        "{",
        "  \"events\": [",
        "    {",
        "      \"title\": \"Park run with Alex\",",
        "      \"start\": \"2026-12-26T08:00:00+01:00\",",
        "      \"end\": \"2026-12-26T08:45:00+01:00\",",
        "      \"location\": \"Riverside\",",
        "      \"calendar\": \"Personal\"",
        "    },",
        "    {",
        "      \"title\": \"Brunch\",",
        "      \"start\": \"2026-12-26T11:00:00+01:00\",",
        "      \"end\": \"2026-12-26T12:30:00+01:00\",",
        "      \"location\": \"Market Hall\",",
        "      \"calendar\": \"Personal\"",
        "    },",
        "    {",
        "      \"title\": \"Shed work\",",
        "      \"start\": \"2026-12-26T14:00:00+01:00\",",
        "      \"end\": \"2026-12-26T16:00:00+01:00\",",
        "      \"location\": \"Home\",",
        "      \"calendar\": \"Personal\"",
        "    },",
        "    {",
        "      \"title\": \"Dinner with Sam\",",
        "      \"start\": \"2026-12-26T18:30:00+01:00\",",
        "      \"end\": \"2026-12-26T20:30:00+01:00\",",
        "      \"location\": \"Rico's\",",
        "      \"calendar\": \"Personal\"",
        "    }",
        "  ]",
        "}");

    static final String THINK1 = String.join("\n",
        "Let me pull together Saturday's notes and the calendar.",
        "The owner wants a plan and a text to Sam saying they'll be 20 minutes late.",
        "I should read notes/saturday.md first to see what kind of day is planned.",
        "Check notes/old.md too, in case an earlier plan still has the meeting time.",
        "The calendar tool can list Saturday's events; I'll need the date and timezone.",
        "Sam's number should be in contacts, and the SMS needs the exact late wording.",
        "If I find a conflict, I can suggest moving the morning hike.",
        "Parallel reads are safe: the notes reads and the calendar lookup don't depend on each other.",
        "I'll avoid sending the text until I've checked the calendar.",
        "Then I'll summarise the plan with a table and a short schedule.");

    static final String THINK2 = String.join("\n",
        "The calendar confirms brunch at 11 and dinner at 18:30.",
        "notes/old.md is missing, so it is not part of this plan.",
        "Sam is already at the top of my contacts; one message is enough.",
        "I'll send a short note with the new time and then finish the plan.");

    static final String NARRATION1 = "I'll check your notes and calendar.";
    static final String MSG_OLD = "Running 20 minutes late.";
    static final String MSG_NEW = "Kalorama Trail is open again. I'll be 20 minutes late — see you at 6:30.";
    static final String WEB_OUTPUT = String.join("\n",
        "Trail report: Kalorama Trail",
        "Status: open",
        "Last checked: 2026-12-25 18:00",
        "Closure: none",
        "Surface: dry, some leaf litter on the north loop",
        "Water: fountain at the east gate is working");

    static final String FINAL_ANSWER = String.join("\n",
        "## Saturday plan",
        "",
        "You have **four blocks** in the day, with *dinner at 18:30* and one ~~early~~ late change.",
        "",
        "### Before you go",
        "",
        "1. Morning",
        "   - Gym at **09:00**",
        "   - Brunch with Alex at **11:00**",
        "2. Afternoon",
        "   - Shed work from **14:00** — sand the door first",
        "3. Evening",
        "   - Dinner with Sam at **18:30**",
        "",
        "- [x] Text Sam that you'll be 20 minutes late",
        "- [ ] Bring the green towel to the gym",
        "  - Pack the resistance band too",
        "",
        "> Dinner moved to 18:30 after Sam's practice ran over.",
        "",
        "| Time | Plan | Place | With | Notes |",
        "| --- | --- | --- | --- | --- |",
        "| 09:00 | Gym and a slow warm-up | Riverside Fitness | — | Bring the green towel and the resistance band; the locker room closes at ten |",
        "| 11:00 | Brunch | Market Hall | Alex | Table booked under Sam's name |",
        "| 14:00 | Work on the shed | Home | — | Sand the door before priming |",
        "| 18:30 | Dinner | Rico's | Sam | Running 20 minutes late |",
        "",
        "```python",
        "plan = [",
        "    (\"09:00\", \"Gym\", \"Riverside Fitness\", \"towel, resistance band, water bottle, membership card, and a clean pair of socks\"),",
        "    (\"11:00\", \"Brunch\", \"Market Hall\", \"Alex\"),",
        "]",
        "for time, what, where, notes in plan:",
        "    print(f\"{time}  {what:8}  {where:16}  {notes}\")",
        "```",
        "",
        "Your note is at [the Saturday plan](https://example.com/plans/saturday). The trail report is at https://example.com/trail-status and an old bookmark is [no longer safe](javascript:alert(1)). The chart ![weekly chart](https://example.com/c.png?d=secret) stays as a link only. <b>raw HTML</b> &amp; the old inline `~~no~~` formatting stays literal in code.",
        "",
        "<speak>You have gym and brunch, shed work, then dinner with Sam at half past six.</speak>");

    static final String HALF_REPLY = String.join("\n",
        "I'll remove that old note and tidy the list so the Saturday notes",
        "",
        "```bash",
        "rm notes/old.md");

    static final String PROVIDER_ERROR = "Provider error: 429 Too Many Requests — the rate limit was exceeded after 2 retries.";

    private Sample() {}

    static final class Step {
        final long delayMs;
        final Runnable action;
        Step(long delayMs, Runnable action) {
            this.delayMs = delayMs;
            this.action = action;
        }
    }

    static String trailLines(int count) {
        StringBuilder b = new StringBuilder();
        for (int i = 1; i <= count; i++) {
            if (i > 1) b.append('\n');
            b.append(String.format(Locale.US, "%03d  trail checkpoint %03d  status=open", i, i));
        }
        return b.toString();
    }

    static List<Step> timeline(final ChatModel m) {
        List<Step> steps = new ArrayList<>();
        // 1. Owner asks for the plan.
        steps.add(new Step(260, () -> m.addOwner("o1", OWNER1)));

        // 2. Assistant turn: thinking, narration, parallel calls, more thinking, calls, final answer.
        steps.add(new Step(260, () -> m.addAssistant("t1")));
        addThinking(steps, m, "t1", "t1-think1", THINK1, 12, 12, 170);
        addText(steps, m, "t1", "t1-text1", NARRATION1, 5, 150, true);

        // Three parallel calls start before results arrive.
        steps.add(new Step(180, () -> {
            ChatModel.Part p = m.addPart("t1", "t1-c1", "call");
            p.tool = "read";
            p.args = "{\"pa";
        }));
        steps.add(new Step(90, () -> {
            ChatModel.Part p = m.addPart("t1", "t1-c2", "call");
            p.tool = "phone_read_calendar";
            p.args = "{\"start";
        }));
        steps.add(new Step(90, () -> {
            ChatModel.Part p = m.addPart("t1", "t1-c3", "call");
            p.tool = "read";
            p.args = "{\"path\":\"notes/";
        }));
        steps.add(new Step(150, () -> {
            ChatModel.Part p = m.part("t1-c1");
            p.args = "{\"path\":\"notes/saturday.md\"}";
            p.summary = "notes/saturday.md";
        }));
        steps.add(new Step(110, () -> {
            ChatModel.Part p = m.part("t1-c2");
            p.args = "{\"start_date\":\"2026-12-26\",\"end_date\":\"2026-12-26\"}";
            p.summary = "Sat 2026-12-26";
        }));
        steps.add(new Step(130, () -> {
            ChatModel.Part p = m.part("t1-c3");
            p.args = "{\"path\":\"notes/old.md\"}";
            p.summary = "notes/old.md";
        }));
        steps.add(new Step(120, () -> m.part("t1-c1").status = ChatModel.Status.RUNNING));
        steps.add(new Step(90, () -> m.part("t1-c2").status = ChatModel.Status.RUNNING));
        steps.add(new Step(90, () -> m.part("t1-c3").status = ChatModel.Status.RUNNING));
        steps.add(new Step(520, () -> {
            ChatModel.Part p = m.part("t1-c3");
            p.status = ChatModel.Status.FAILED;
            p.reason = "Error: ENOENT: no such file or directory, open 'notes/old.md'";
        }));
        steps.add(new Step(360, () -> {
            ChatModel.Part p = m.part("t1-c1");
            p.output = NOTE_SATURDAY;
            p.status = ChatModel.Status.DONE;
            p.seconds = 1;
        }));
        steps.add(new Step(500, () -> {
            ChatModel.Part p = m.part("t1-c2");
            p.output = CALENDAR_JSON;
            p.status = ChatModel.Status.DONE;
            p.seconds = 2;
        }));

        addThinking(steps, m, "t1", "t1-think2", THINK2, 5, 5, 160);

        // First SMS: waiting for the owner, then refused.
        steps.add(new Step(180, () -> {
            ChatModel.Part p = m.addPart("t1", "t1-c4", "call");
            p.tool = "phone_send_message";
            p.args = "{\"to\":\"Sa";
        }));
        steps.add(new Step(140, () -> {
            ChatModel.Part p = m.part("t1-c4");
            p.args = "{\"to\":\"Sam\",\"body\":\"" + MSG_OLD + "\"}";
            p.summary = "to Sam: " + MSG_OLD;
        }));
        steps.add(new Step(100, () -> m.part("t1-c4").status = ChatModel.Status.RUNNING));
        steps.add(new Step(160, () -> m.part("t1-c4").status = ChatModel.Status.WAITING));
        steps.add(new Step(1500, () -> {
            ChatModel.Part p = m.part("t1-c4");
            p.status = ChatModel.Status.REFUSED;
            p.reason = "Refused: you denied the SMS, so it was not sent.";
        }));

        // Second SMS: waiting for the owner, then sent.
        steps.add(new Step(240, () -> {
            ChatModel.Part p = m.addPart("t1", "t1-c5", "call");
            p.tool = "phone_send_message";
            p.args = "{\"to\":\"Sa";
        }));
        steps.add(new Step(140, () -> {
            ChatModel.Part p = m.part("t1-c5");
            p.args = "{\"to\":\"Sam\",\"body\":\"" + MSG_NEW + "\"}";
            p.summary = "to Sam: " + MSG_NEW;
        }));
        steps.add(new Step(100, () -> m.part("t1-c5").status = ChatModel.Status.RUNNING));
        steps.add(new Step(160, () -> m.part("t1-c5").status = ChatModel.Status.WAITING));
        steps.add(new Step(1200, () -> {
            ChatModel.Part p = m.part("t1-c5");
            p.status = ChatModel.Status.DONE;
            p.output = "{\n  \"sent\": true,\n  \"to\": \"Sam\",\n  \"parts\": 1\n}";
            p.seconds = 1;
        }));

        // Bash: 300 lines, updated by replacement.
        steps.add(new Step(220, () -> {
            ChatModel.Part p = m.addPart("t1", "t1-c6", "call");
            p.tool = "bash";
            p.args = "{\"command\":\"python3 - <<'PY'\\nfor i in range(1, 301): print(f'{i:03d}  trail checkpoint {i:03d}  status=open')\\nPY\"}";
            p.summary = "print 300 trail checkpoint lines";
        }));
        steps.add(new Step(160, () -> m.part("t1-c6").status = ChatModel.Status.RUNNING));
        steps.add(new Step(180, () -> {
            ChatModel.Part p = m.part("t1-c6");
            p.output = trailLines(30);
        }));
        steps.add(new Step(380, () -> {
            ChatModel.Part p = m.part("t1-c6");
            p.output = trailLines(110);
        }));
        steps.add(new Step(380, () -> {
            ChatModel.Part p = m.part("t1-c6");
            p.output = trailLines(220);
        }));
        steps.add(new Step(380, () -> {
            ChatModel.Part p = m.part("t1-c6");
            p.output = trailLines(300);
            p.status = ChatModel.Status.DONE;
            p.seconds = 2;
        }));

        // Web fetch: visibly running for a replay step, then done.
        steps.add(new Step(220, () -> {
            ChatModel.Part p = m.addPart("t1", "t1-c7", "call");
            p.tool = "fetch_webpage";
            p.args = "{\"url\":\"https://example.com/trail-status\",\"max_length\":4000}";
            p.summary = "https://example.com/trail-status";
        }));
        steps.add(new Step(140, () -> m.part("t1-c7").status = ChatModel.Status.RUNNING));
        steps.add(new Step(1500, () -> {
            ChatModel.Part p = m.part("t1-c7");
            p.output = WEB_OUTPUT;
            p.status = ChatModel.Status.DONE;
            p.seconds = 2;
        }));

        addText(steps, m, "t1", "t1-answer", FINAL_ANSWER, 28, 115, true);

        // 3. Owner asks to delete the old note; the reply is stopped mid-stream and its call is not run.
        steps.add(new Step(420, () -> m.addOwner("o2", OWNER2)));
        steps.add(new Step(260, () -> m.addAssistant("t3")));
        addText(steps, m, "t3", "t3-text", HALF_REPLY, 3, 220, false);
        steps.add(new Step(260, () -> {
            ChatModel.Part p = m.addPart("t3", "t3-c8", "call");
            p.tool = "bash";
            p.args = "{\"comm";
            p.summary = "rm notes/old.md";
        }));
        steps.add(new Step(220, () -> {
            ChatModel.Part p = m.part("t3-c8");
            p.args = "{\"command\":\"rm notes/old.md\"}";
            p.summary = "rm notes/old.md";
        }));
        steps.add(new Step(500, () -> {
            ChatModel.Part text = m.part("t3-text");
            text.ended = true;
            ChatModel.Part call = m.part("t3-c8");
            call.status = ChatModel.Status.NOT_RUN;
            call.reason = "Stopped before it ran.";
            m.turn("t3").stopped = true;
        }));

        // 4. Owner tries again and the provider errors.
        steps.add(new Step(500, () -> m.addOwner("o4", OWNER3)));
        steps.add(new Step(700, () -> {
            ChatModel.Turn t = m.addAssistant("t5");
            t.error = true;
            t.errorMessage = PROVIDER_ERROR;
        }));
        steps.add(new Step(180, () -> { /* let the final error rest before the replay ends */ }));
        return steps;
    }

    static ChatModel completed() {
        ChatModel m = new ChatModel();
        for (Step s : timeline(m)) s.action.run();
        return m;
    }

    private static void addThinking(List<Step> steps, final ChatModel m, final String turnId,
            final String id, final String full, final int finalSeconds, final int chunks, final long delay) {
        steps.add(new Step(140, () -> m.addPart(turnId, id, "thinking")));
        for (int i = 1; i <= chunks; i++) {
            final int end = i == chunks ? full.length() : full.length() * i / chunks;
            final int sec = Math.round(finalSeconds * i / (float) chunks);
            steps.add(new Step(delay, () -> {
                ChatModel.Part p = m.part(id);
                p.text = full.substring(0, end);
                p.seconds = sec;
            }));
        }
        steps.add(new Step(90, () -> {
            ChatModel.Part p = m.part(id);
            p.text = full;
            p.seconds = finalSeconds;
            p.ended = true;
        }));
    }

    private static void addText(List<Step> steps, final ChatModel m, final String turnId,
            final String id, final String full, final int chunks, final long delay, final boolean finish) {
        steps.add(new Step(120, () -> m.addPart(turnId, id, "text")));
        for (int i = 1; i <= chunks; i++) {
            final int end = i == chunks ? full.length() : full.length() * i / chunks;
            steps.add(new Step(delay, () -> m.part(id).text = full.substring(0, end)));
        }
        if (finish) {
            steps.add(new Step(80, () -> {
                ChatModel.Part p = m.part(id);
                p.text = full;
                p.ended = true;
            }));
        }
    }
}
