package nl.fiechtor.agent;

import java.time.*;
import java.util.*;

// The cases of prototype/routing (#71, #91), answered as perfect models would, plus the router's own rules.
public class RouterTest {
    static int checks = 0;
    static void check(boolean ok, String message) {
        checks++;
        if (!ok) throw new AssertionError(message);
    }
    static void equal(Object expected, Object actual, String message) {
        check(expected == null ? actual == null : expected.equals(actual), message + " (expected " + expected + ", got " + actual + ")");
    }

    static final ZonedDateTime NOW = ZonedDateTime.of(2026, 12, 25, 18, 30, 0, 0, ZoneId.of("Europe/Amsterdam"));

    static List<String> list(String... s) { return Arrays.asList(s); }

    static final List<Router.Area> AREAS = Arrays.asList(new Router.Area("Living room", list("woonkamer")),
        new Router.Area("Kitchen", list("keuken")), new Router.Area("Bedroom", list("slaapkamer")), new Router.Area("Hallway", list("gang")));

    static final List<Router.Device> HOME = new ArrayList<>();
    static final Map<String,Integer> KEYS = new LinkedHashMap<>(); // the prototype's short names -> device index
    static void device(String key, String name, String domain, String area, String... aliases) {
        KEYS.put(key, HOME.size());
        HOME.add(new Router.Device(name, list(aliases), domain, area));
    }
    static {
        device("L", "Living room light", "light", "Living room", "woonkamerlamp");
        device("K", "Kitchen light", "light", "Kitchen", "keukenlamp");
        device("B", "Bedroom light", "light", "Bedroom", "slaapkamerlamp");
        device("H", "Hallway light", "light", "Hallway", "ganglamp");
        device("F", "Bedroom fan", "fan", "Bedroom", "ventilator");
        device("P", "Coffee machine", "switch", "Kitchen", "koffiemachine");
        device("T", "Thermostat", "climate", "Living room");
        device("R", "Bedroom radiator", "climate", "Bedroom");
        device("movie", "Movie night", "scene", null);
        device("dinner", "Dinner", "scene", null);
        device("reading", "Reading", "scene", null, "reading mode");
    }

    // ---- expected: "-" = the LLM, else "target:action[@when]" tokens
    //   action: on | off | toggle | 30% | 21.5    when: for=SECONDS | in=SECONDS | at=HH:MM (next) | tmr=HH:MM

    static final class Want {
        final String key, action, when; final Double value;
        Want(String token) {
            int colon = token.indexOf(':'), at = token.indexOf('@');
            key = token.substring(0, colon);
            String a = token.substring(colon + 1, at < 0 ? token.length() : at);
            when = at < 0 ? null : token.substring(at + 1);
            if (a.endsWith("%")) { action = "brightness"; value = Double.valueOf(a.substring(0, a.length() - 1)); }
            else if (Character.isDigit(a.charAt(0))) { action = "temperature"; value = Double.valueOf(a); }
            else { action = a; value = null; }
        }
        String whenKind() { return when == null ? "now" : when.startsWith("for=") ? "for_a_while" : "later"; }
    }

    static List<Want> wants(String expected) {
        List<Want> out = new ArrayList<>();
        if (!expected.equals("-")) for (String t : expected.split(" ")) out.add(new Want(t));
        return out;
    }

    static Map<String,Object> map(Object... pairs) {
        Map<String,Object> m = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) m.put((String) pairs[i], pairs[i + 1]);
        return m;
    }

    static Map<String,Object> choice(String c, double p) {
        return map("type", "choice", "choice", c, "probabilities", map(c, p), "confidence", p);
    }

    // What a perfect decision model answers to exactly the questions asked.
    static Map<String,Object> decision(Router r, String expected) {
        List<Want> wants = wants(expected);
        Map<String,Object> answers = new LinkedHashMap<>();
        for (String id : r.decisionQuestions().keySet()) {
            String c = "none";
            if (id.equals("gate")) c = wants.isEmpty() ? "other" : "command";
            else if (id.equals("day")) c = expected.contains("@tmr=") ? "tomorrow" : "today";
            else if (id.startsWith("d")) {
                int i = Integer.parseInt(id.substring(1, id.indexOf('_')));
                c = id.endsWith("_action") ? "unchanged" : "now";
                for (Want w : wants) if (KEYS.get(w.key) == i) c = id.endsWith("_action") ? w.action : w.whenKind();
            } else {
                if (id.equals("other_when")) c = "now";
                for (Want w : wants) {
                    int i = KEYS.get(w.key);
                    String domain = HOME.get(i).domain;
                    if (id.equals(domain)) c = "d" + i;
                    if (id.equals("other_when") && (domain.equals("climate") || domain.equals("scene"))) c = w.whenKind();
                }
            }
            answers.put(id, choice(c, 0.99));
        }
        return answers;
    }

    static Map<String,Object> read(String type, Object value) {
        return value == null ? map("type", type, "value", null, "p_null", 0.99) : map("type", type, "value", value, "confidence", 0.99);
    }

    static Map<String,Object> values(String expected) {
        Object brightness = null, temperature = null, duration = null, clock = null;
        for (Want w : wants(expected)) {
            if (w.action.equals("brightness")) brightness = w.value;
            if (w.action.equals("temperature")) temperature = w.value;
            if (w.when == null) continue;
            String v = w.when.substring(w.when.indexOf('=') + 1);
            if (w.when.startsWith("for=") || w.when.startsWith("in=")) duration = Long.valueOf(v);
            else clock = v + ":00";
        }
        return map("brightness", read("extract_number", brightness), "temperature", read("extract_number", temperature),
            "duration", read("extract_duration", duration), "clock", read("extract_time", clock));
    }

    // ---- outcomes as text

    static String text(List<Router.Call> calls) {
        List<String> out = new ArrayList<>();
        for (Router.Call c : calls)
            out.add(c.tool + c.args + (c.forSeconds > 0 ? " for " + c.forSeconds : "") + (c.at != null ? " at " + c.at.toLocalDateTime() : ""));
        Collections.sort(out);
        return String.join("; ", out);
    }

    // The calls a correct route makes: every area here has one light, so lights go by area.
    static String expectedCalls(String expected) {
        List<Router.Call> calls = new ArrayList<>();
        for (Want w : wants(expected)) {
            Router.Device d = HOME.get(KEYS.get(w.key));
            Map<String,Object> args = new LinkedHashMap<>();
            if (d.domain.equals("light")) { args.put("area", d.area); args.put("domain", list("light")); }
            else args.put("name", d.name);
            if (!d.domain.equals("light") && !d.domain.equals("climate")) args.put("domain", list(d.domain));
            String tool = w.action.equals("on") ? "intent__HassTurnOn" : "intent__HassTurnOff";
            if (w.action.equals("brightness")) { tool = "light__HassLightSet"; args.put("brightness", w.value.intValue()); }
            if (w.action.equals("temperature")) { tool = "climate__HassClimateSetTemperature"; args.put("temperature", w.value); }
            long forSeconds = 0;
            ZonedDateTime at = null;
            if (w.when != null) {
                String v = w.when.substring(w.when.indexOf('=') + 1);
                if (w.when.startsWith("for=")) forSeconds = Long.parseLong(v);
                else if (w.when.startsWith("in=")) at = NOW.plusSeconds(Long.parseLong(v));
                else {
                    at = NOW.with(LocalTime.parse(v)).plusDays(w.when.startsWith("tmr=") ? 1 : 0);
                    if (!at.isAfter(NOW)) at = at.plusDays(1);
                }
            }
            calls.add(new Router.Call(tool, args, forSeconds, at));
        }
        return text(calls);
    }

    static Router router(String previous, String utterance) { return new Router(AREAS, HOME, previous, utterance); }

    // null = handed to the LLM, as the app would run it: the values are only looked at when sort() asks for them.
    static List<Router.Call> run(Router r, Map<String,Object> decision, Map<String,Object> values) {
        Router.Outcome o = r.sort(decision);
        if (o.kind == Router.Outcome.Kind.VALUES) o = r.finish(decision, values, NOW);
        return o.kind == Router.Outcome.Kind.ACT ? o.calls : null;
    }

    static String route(String previous, String utterance, String expected, Object... valueChanges) {
        Router r = router(previous, utterance);
        Map<String,Object> values = values(expected);
        values.putAll(map(valueChanges));
        List<Router.Call> calls = run(r, decision(r, expected), values);
        return calls == null ? "LLM" : text(calls);
    }

    static final Set<String> seen = new HashSet<>();
    static int toLlm = 0;

    // A command that must be carried out as expected ("-": left to the LLM).
    static void acts(String previous, String utterance, String expected) {
        check(seen.add(previous + "|" + utterance), "two cases send the same text: " + utterance);
        equal(expected.equals("-") ? "LLM" : expectedCalls(expected), route(previous, utterance, expected), utterance);
    }
    static void acts(String utterance, String expected) { acts(null, utterance, expected); }
    // The prototype acts on these; the app hands them to the LLM even when the models are sure.
    static void left(String previous, String utterance, String models) {
        seen.add(previous + "|" + utterance);
        toLlm++;
        equal("LLM", route(previous, utterance, models), utterance);
    }

    static void cases() {
        // single, several, exclusions, all, mixed
        acts("Turn on the kitchen light", "K:on");
        acts("turn off the bedroom light", "B:off");
        acts("Could you turn the living room light off?", "L:off");
        acts("kitchen light on", "K:on");
        left(null, "Toggle the hallway", "H:toggle"); // only on and off are routed
        acts("Turn on hallway and bedroom", "H:on B:on");
        acts("kitchen and living room off please", "K:off L:off");
        acts("switch on the bedroom, the kitchen and the hallway", "B:on K:on H:on");
        acts("Everything except bedroom off", "L:off K:off H:off");
        acts("all lights on apart from the kitchen", "L:on B:on H:on");
        acts("turn everything off but the hallway and living room", "K:off B:off");
        acts("Don't touch the bedroom, turn off the rest", "L:off K:off H:off");
        left(null, "Lights out", "L:off K:off B:off H:off"); // no room and no "all"
        acts("Turn off all the lights", "L:off K:off B:off H:off");
        acts("everything on", "L:on K:on B:on H:on");
        acts("Kitchen on, living room off", "K:on L:off");
        acts("Only the hallway on", "H:on L:off K:off B:off");
        acts("swap it: bedroom on and kitchen off", "B:on K:off");
        // timed
        acts("turn kitchen on for 30 seconds", "K:on@for=30");
        acts("hallway on for two minutes", "H:on@for=120");
        acts("Hallway and kitchen on for five minutes, bedroom off", "H:on@for=300 K:on@for=300 B:off");
        acts("switch the bedroom off for an hour", "B:off@for=3600");
        acts("Turn off the kitchen light in an hour", "K:off@in=3600");
        acts("Bedroom off at 11", "B:off@at=23:00");
        acts("in ten minutes switch on the hallway", "H:on@in=600");
        acts("turn the living room on now and off again at midnight", "-");
        acts("turn everything off in 20 minutes", "L:off@in=1200 K:off@in=1200 B:off@in=1200 H:off@in=1200");
        // corrections, speech slips, Dutch, follow-ups
        acts("Turn on the kitchen, no, the hallway", "H:on");
        acts("bedroom off... actually leave it, do the living room", "L:off");
        acts("turn on the hallway, never mind", "-");
        acts("turn of the kitchin light", "K:off");
        acts("halway on", "H:on");
        acts("um can you uh bedroom off", "B:off");
        acts("Doe de keukenlamp aan", "K:on");
        acts("Alles uit behalve de slaapkamer", "L:off K:off H:off");
        acts("Gang en slaapkamer aan", "H:on B:on");
        acts("kitchen on", "And the hallway too", "H:on");
        acts("kitchen on", "Actually, turn it back off", "K:off");
        acts("turn off the living room", "same for the bedroom", "B:off");
        acts("kitchen off", "and the rest", "L:off B:off H:off");
        acts("kitchen on", "no, the other one, the bedroom", "K:off B:on");
        for (String u : list("Is the hallway light on?", "Why does the kitchen light flicker?", "If I say lights out, turn everything off",
                "Don't turn off the bedroom light", "Turn on the TV in the living room", "Set a timer for ten minutes", "Turn on the light",
                "I'm going to bed", "It's a bit dark in here", "Write a poem about a bedroom lamp", "What is the capital of France?",
                "Yesterday the hallway light was on all night", "How do I wire a light switch?")) acts(u, "-");
        acts("kitchen on", "thanks, that's great", "-");
        acts("lights out", "what about the weather?", "-");
        // brightness
        acts("Dim the bedroom to 30%", "B:30%");
        acts("Set the kitchen light to 40 percent", "K:40%");
        acts("living room at seventy percent", "L:70%");
        acts("dim the hallway to five", "H:5%");
        acts("bedroom light to half", "B:50%");
        acts("kitchen at full brightness", "K:100%");
        acts("Dim the living room and the hallway to twenty five percent", "L:25% H:25%");
        acts("turn on the bedroom at 15%", "B:15%");
        acts("put the living room lamp on a quarter", "L:25%");
        // climate
        acts("Set the thermostat to 21", "T:21");
        acts("heating to nineteen and a half degrees", "T:19.5");
        acts("bedroom radiator to 17 degrees", "R:17");
        acts("make it twenty degrees in the living room", "T:20");
        acts("thermostat 18.5", "T:18.5");
        acts("turn the heating down to sixteen", "T:16");
        // scenes, plug, fan
        acts("Movie night", "movie:on");
        acts("start the dinner scene", "dinner:on");
        acts("reading mode please", "reading:on");
        acts("activate movie night in 5 minutes", "movie:on@in=300");
        acts("switch the fan on", "F:on");
        acts("coffee machine on", "P:on");
        acts("fan off for a quarter of an hour", "F:off@for=900");
        // delays and durations
        acts("Turn off the bedroom light in 10 minutes", "B:off@in=600");
        acts("kitchen on in half a minute", "K:on@in=30");
        acts("in an hour and a half turn the hallway off", "H:off@in=5400");
        acts("fan off in two hours", "F:off@in=7200");
        acts("coffee machine off in three quarters of an hour", "P:off@in=2700");
        acts("Living room on for half an hour", "L:on@for=1800");
        acts("fan on for 90 minutes", "F:on@for=5400");
        acts("hallway light on for a minute and a half", "H:on@for=90");
        acts("coffee machine on for 45 minutes", "P:on@for=2700");
        // clock times and tomorrow
        acts("Turn off the living room at 23:00", "L:off@at=23:00");
        acts("bedroom light off at quarter past seven", "B:off@at=19:15");
        acts("kitchen on at twenty to nine", "K:on@at=20:40");
        acts("hallway off at midnight", "H:off@at=00:00");
        acts("set the thermostat to 17 at 11 pm", "T:17@at=23:00");
        acts("fan off at half past ten tonight", "F:off@at=22:30");
        acts("turn the hallway on at 7:45 in the evening", "H:on@at=19:45");
        acts("Turn on the coffee machine tomorrow at 7", "P:on@tmr=07:00");
        acts("tomorrow morning at half past six turn the heating to 20", "T:20@tmr=06:30");
        acts("bedroom light on at 06:45 tomorrow", "B:on@tmr=06:45");
        acts("kitchen light off tomorrow at nine in the evening", "K:off@tmr=21:00");
        // corrections and follow-ups with a value
        acts("dim the kitchen to 40, no, make that 60", "K:60%");
        acts("thermostat to 22, sorry, 20", "T:20");
        acts("hallway on for five minutes, I mean ten", "H:on@for=600");
        acts("bedroom off at ten, actually at eleven", "B:off@at=23:00");
        acts("dim the kitchen to 40%", "make it 60", "K:60%");
        acts("living room to 30 percent", "and the hallway", "H:30%");
        acts("turn off the living room at 23:00", "same for the bedroom", "B:off@at=23:00");
        acts("kitchen off in ten minutes", "a bit later, in twenty minutes", "K:off@in=1200");
        acts("set the thermostat to 21", "make that 19", "T:19");
        acts("fan on", "for half an hour", "F:on@for=1800");
        // Dutch and speech slips with a value
        acts("Zet de woonkamerlamp op dertig procent", "L:30%");
        acts("verwarming op negentien en een half", "T:19.5");
        acts("Doe over tien minuten de gang uit", "H:off@in=600");
        acts("keukenlamp een half uur aan", "K:on@for=1800");
        acts("slaapkamerlamp uit om elf uur", "B:off@at=23:00");
        acts("zet de koffiemachine morgenochtend om zeven uur aan", "P:on@tmr=07:00");
        acts("gang aan om half acht", "H:on@at=19:30");
        acts("ventilator uit om kwart over zeven", "F:off@at=19:15");
        acts("set the livin room to fourty percent", "L:40%");
        acts("um the thermostat to uh twenty one degrees", "T:21");
        acts("kitchen of in ten minits", "K:off@in=600");
        acts("bed room light on for for five minutes", "B:on@for=300");
        for (String u : list("make the living room a bit brighter", "it's cold, turn the heating up a bit", "what's the temperature in the bedroom?",
                "turn the hallway light on every day at seven", "kitchen at 20 percent and hallway at 80",
                "in ten minutes turn the fan on for half an hour", "turn off the bedroom light on Friday next week",
                "when I get home turn on the hallway", "set an alarm for quarter past seven", "remind me in 10 minutes to call mum",
                "is the thermostat set to 21?", "wake me with the bedroom light tomorrow", "set the oven to 200 degrees",
                "play the movie in 10 minutes", "Cancel that timer", "morgen is het 21 graden buiten",
                // a value or time hinted at but not pinned down
                "dim the kitchen a bit", "turn the living room down low", "not too bright in the bedroom please",
                "set the bedroom to about half, or maybe a bit less", "dim the living room to the usual",
                "dim the hallway to fifteen, or was it fifty", "set the heating to something comfortable", "heating to 19 or 20, whatever",
                "turn the heating down a few degrees", "turn the fan on for a while", "hallway on for a few minutes",
                "switch the hallway off later", "bedroom light off in a bit", "off in ten or twenty minutes, the kitchen",
                "turn off the living room around eleven", "kitchen on sometime tonight", "turn the kitchen off before I go to bed",
                "coffee machine on early tomorrow", "bedroom off after dinner", "zet de slaapkamerlamp straks uit",
                "doe de verwarming wat lager", "keukenlamp een tijdje aan")) acts(u, "-");
    }

    static void values() {
        String none = "LLM", dimmed = expectedCalls("B:30%"), off = expectedCalls("B:off");
        equal(none, route(null, "bedroom to 30", "B:30%", "brightness", read("extract_number", null)), "a missing value goes to the LLM");
        equal(none, route(null, "bedroom to 300", "B:30%", "brightness", read("extract_number", 300)), "so does one out of range");
        equal(none, route(null, "bedroom to 30", "B:30%", "brightness", map("value", 30, "confidence", 0.5)), "so does a low confidence");
        equal(none, route(null, "bedroom to 30", "B:30%", "brightness", map("value", 30)), "so does no confidence");
        equal(none, route(null, "bedroom to 30", "B:30%", "brightness", map("type", "refusal")), "so does a refusal");
        equal(dimmed, route(null, "bedroom to 30", "B:30%", "brightness", map("value", 30L, "confidence", 0.8)), "0.8 is enough");
        equal(none, route(null, "heating to 40", "T:40"), "heating outside 5 to 30");
        equal(none, route(null, "bedroom off in ten minutes", "B:off", "duration", map("value", 600, "confidence", 0.1)),
            "an unsure time still counts as one");
        equal(off, route(null, "bedroom off", "B:off", "duration", read("extract_duration", 600)), "no number said: not waited for");
        equal(off, route(null, "bedroom off, one light", "B:off", "brightness", read("extract_number", 0)), "an invented 0% is ignored");
        equal(off, route(null, "bedroom off, one light", "B:off", "brightness", read("extract_number", 100)), "and an invented 100%");
        equal(none, route(null, "bedroom off, one light", "B:off", "brightness", read("extract_number", 50)), "but no other level");
        equal(none, route(null, "kitchen off in ten minutes", "K:off", "duration", read("extract_duration", 600)), "a time nothing uses");
        equal(expectedCalls("K:off@in=600"), route(null, "kitchen off in ten minutes", "K:off@in=600",
            "duration", map("value", 10, "unit", "minutes", "confidence", 0.9)), "the unit is converted");
        equal(expectedCalls("K:off@at=23:00"), route(null, "kitchen off at 11 pm", "K:off@at=23:00",
            "clock", map("value", "2026-12-25T23:00:00Z", "confidence", 0.9)), "a time with a date");
        equal(none, route(null, "kitchen off at 11", "K:off@at=23:00", "clock", map("value", "soon", "confidence", 0.9)), "an unreadable time");
        equal(none, route(null, "kitchen off at 11", "K:off@at=23:00", "duration", read("extract_duration", 60)), "both a delay and a time");

        Router r = router(null, "kitchen off in ten minutes");
        check(r.sort(decision(r, "K:off@in=600")).kind == Router.Outcome.Kind.VALUES, "a timed command waits for its values");
        check(r.finish(decision(r, "K:off@in=600"), null, NOW).kind == Router.Outcome.Kind.LLM, "a failed extraction goes to the LLM");
        r = router(null, "kitchen off");
        Router.Outcome at = r.sort(decision(r, "K:off"));
        check(at.kind == Router.Outcome.Kind.ACT && text(at.calls).equals(expectedCalls("K:off")), "a plain command acts at once");
    }

    // HH:MM -> the moment meant, through a whole route.
    static void clock(String previous, String utterance, String read, boolean tomorrow, int day, int hour, int minute) {
        Router r = router(previous, utterance);
        Map<String,Object> d = decision(r, "K:off@" + (tomorrow ? "tmr=" : "at=") + read);
        List<Router.Call> calls = run(r, d, values("K:off@at=" + read));
        check(calls != null && calls.size() == 1, "routed: " + utterance);
        equal(ZonedDateTime.of(2026, 12, day, hour, minute, 0, 0, NOW.getZone()), calls.get(0).at, utterance);
    }

    static void clocks() {
        clock(null, "kitchen off at quarter past seven", "07:15", false, 25, 19, 15);
        clock(null, "kitchen off tomorrow at seven", "07:00", true, 26, 7, 0);
        clock(null, "kitchen off at seven in the morning", "07:00", false, 26, 7, 0);
        clock(null, "kitchen off at midnight", "00:00", false, 26, 0, 0);
        clock("kitchen off at 23:00", "same for the kitchen", "23:00", false, 25, 23, 0);
        clock("kitchen on at 7 in the morning", "and off again", "07:00", false, 26, 7, 0);
    }

    static void rules() {
        check(!router(null, "kitchen off").decisionQuestions().containsKey("d4_action"), "an unnamed fan is not asked about");
        check(router("fan on", "and off again").decisionQuestions().containsKey("d4_action"), "one the previous command names is");
        check(router(null, "fans off").decisionQuestions().containsKey("d4_action"), "a plural names it");
        check(!router(null, "bedroom off").decisionQuestions().containsKey("d4_action"), "the room in a name does not");
        Set<String> plain = router(null, "kitchen off").decisionQuestions().keySet();
        check(!plain.contains("climate") && !plain.contains("scene") && !plain.contains("other_when"), "no heating or scene unnamed");
        equal("gate", plain.iterator().next(), "the gate comes first");
        for (String word : list("heating", "thermostat", "degrees", "verwarming", "graden"))
            check(router(null, "20 " + word).decisionQuestions().containsKey("climate"), word + " means heating");
        equal("Previous command (already carried out): none\nNew utterance: fan on", router(null, "fan on").state(), "state");
        equal(list("brightness", "temperature", "duration", "clock"), new ArrayList<>(Router.extractionQuestions().keySet()), "values");

        equal("LLM", route(null, "lights off", "K:off"), "lights with no room");
        equal(expectedCalls("K:off"), route("kitchen on", "lights off", "K:off"), "the previous room counts");
        equal(expectedCalls("K:off"), route(null, "keukenlamp uit", "K:off"), "a lamp's own alias counts");
        equal(expectedCalls("F:off"), route(null, "fan off", "F:off"), "the rule is about lights only");

        Router r = router(null, "kitchen off");
        Map<String,Object> d = decision(r, "K:off");
        d.put("gate", choice("command", 0.79));
        check(run(r, d, values("K:off")) == null, "below the threshold");
        d.put("gate", choice("command", 0.8));
        check(run(r, d, values("K:off")) != null, "at the threshold");
        d.put("gate", map("type", "refusal"));
        check(run(r, d, values("K:off")) == null, "a refusal");
        d = decision(r, "K:off");
        d.remove("d1_when");
        check(run(r, d, values("K:off")) == null, "a missing answer");
        d = decision(r, "K:off");
        d.put("d1_action", choice("explode", 0.99));
        check(run(r, d, values("K:off")) == null, "a choice that was not offered");
        equal("LLM", route(null, "kitchen at 30 for a minute", "K:30%@for=60"), "brightness cannot be undone");
        equal("LLM", route(null, "dinner for a minute", "dinner:on@for=60"), "nor a scene");
    }

    // Several lamps in a room.
    static void rooms() {
        List<Router.Device> home = Arrays.asList(new Router.Device("Ceiling", list(), "light", "Kitchen"),
            new Router.Device("Counter", list(), "light", "Kitchen"), new Router.Device("Ceiling", list(), "light", "Bedroom"),
            new Router.Device("Bedside", list(), "light", "Bedroom"), new Router.Device("Porch", list(), "light", null),
            new Router.Device("TV", list(), "media_player", "Bedroom"));
        Router r = new Router(AREAS, home, null, "kitchen off, bedroom ceiling and porch off");
        equal(12, r.decisionQuestions().size(), "gate, day and two per light; other domains are ignored");
        Map<String,Object> d = new LinkedHashMap<>();
        for (String id : r.decisionQuestions().keySet()) d.put(id, choice(id.endsWith("_when") ? "now" : "off", 0.99));
        d.put("gate", choice("command", 0.99));
        d.put("day", choice("today", 0.99));
        d.put("d3_action", choice("unchanged", 0.99));
        equal("intent__HassTurnOff{area=Kitchen, domain=[light]}; intent__HassTurnOff{name=Ceiling, area=Bedroom, domain=[light]}; "
            + "intent__HassTurnOff{name=Porch, domain=[light]}", text(r.sort(d).calls), "a whole room by area, the rest by name");
        check(!new Router(AREAS, home, null, "turn on the light").sort(d).kind.equals(Router.Outcome.Kind.ACT), "no room, no lamp");
    }

    // What must not count as a room, "all" or a known unit, and names that cannot be told apart.
    static void guards() {
        for (String u : list("turn on the torch", "turn off the fan, all right", "that's all, off", "off, that is all", "not at all, off", "lights off every time"))
            equal("LLM", route(null, u, "K:off"), u);
        for (String u : list("turn them all off", "all off", "kitchin off", "halway off", "livin room off", "bed room off"))
            equal(expectedCalls("K:off"), route(null, u, "K:off"), u);
        for (String[] unit : new String[][]{{"minute", "600"}, {"Mins", "600"}, {"hour", "36000"}, {"s", "10"}})
            equal(expectedCalls("K:off@in=" + unit[1]), route(null, "kitchen off in ten", "K:off@in=" + unit[1],
                "duration", map("value", 10, "unit", unit[0], "confidence", 0.9)), unit[0]);
        equal("LLM", route(null, "kitchen off in two weeks", "K:off@in=600",
            "duration", map("value", 2, "unit", "weeks", "confidence", 0.9)), "an unknown unit");

        Router r = router(null, "kitchen off");
        check(r.sort(null).kind == Router.Outcome.Kind.LLM, "no decision answers");
        check(r.finish(null, values("K:off"), NOW).kind == Router.Outcome.Kind.LLM, "nor to finish with");
        check(new Router(Arrays.asList(new Router.Area("Kitchen", null)), Arrays.asList(new Router.Device("Fan", null, "fan", null)),
            null, "fan off").decisionQuestions().containsKey("d0_action"), "aliases may be null");

        List<Router.Device> home = Arrays.asList(new Router.Device("Ceiling", list(), "light", "Bedroom"),
            new Router.Device("Ceiling", list(), "fan", "Bedroom"), new Router.Device("Plug", list(), "switch", null),
            new Router.Device("Plug", list(), "switch", "Kitchen"));
        r = new Router(AREAS, home, null, "ceiling off");
        equal("intent__HassTurnOff{name=Ceiling, domain=[fan]}", only(r, home, 1), "a shared name is told apart by domain");
        r = new Router(AREAS, home, null, "plug off");
        equal("intent__HassTurnOff{name=Plug, area=Kitchen, domain=[switch]}", only(r, home, 3), "and by area");
        equal(null, only(r, home, 2), "but not without one");
        home = Arrays.asList(new Router.Device("Plug", list(), "switch", "Kitchen"), new Router.Device("Plug", list(), "switch", "Bedroom"),
            new Router.Device("Plug", list(), "switch", "Kitchen"));
        equal(null, only(new Router(AREAS, home, null, "plug off"), home, 0), "two of one name in one room, after a third elsewhere");
    }

    // Switch off only the device at this index.
    static String only(Router r, List<Router.Device> home, int index) {
        Map<String,Object> d = new LinkedHashMap<>();
        for (String id : r.decisionQuestions().keySet()) d.put(id, choice(id.endsWith("_when") ? "now"
            : id.startsWith("d" + index + "_") ? "off" : id.endsWith("_action") ? "unchanged" : "today", 0.99));
        d.put("gate", choice("command", 0.99));
        Router.Outcome o = r.sort(d);
        return o.kind == Router.Outcome.Kind.ACT ? text(o.calls) : null;
    }

    public static void main(String[] args) {
        cases();
        values();
        clocks();
        rules();
        rooms();
        guards();
        System.out.println("PASS: " + checks + " checks");
    }
}
