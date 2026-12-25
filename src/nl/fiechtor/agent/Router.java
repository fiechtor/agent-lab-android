package nl.fiechtor.agent;

import java.time.*;
import java.util.*;
import java.util.regex.*;

// Routing of one spoken home command (docs/spec/next/04-intent-routing.md): the questions for the decision and
// extraction models and, from their answers, the Home Assistant calls or "hand it to the LLM". No network, no Android.
// Questions and answers are plain maps shaped like the /decisions JSON; answers are keyed by question id.
final class Router {
    static final double THRESHOLD = 0.8; // for decisions and for values the command needs

    static final class Area {
        final String name; final List<String> aliases;
        Area(String name, List<String> aliases) { this.name = name; this.aliases = aliases == null ? Collections.<String>emptyList() : aliases; }
    }
    // domain: light, switch (plugs too), fan, scene or climate; others are ignored. area is an Area's name or null.
    static final class Device {
        final String name, domain, area; final List<String> aliases;
        Device(String name, List<String> aliases, String domain, String area) {
            this.name = name; this.aliases = aliases == null ? Collections.<String>emptyList() : aliases; this.domain = domain; this.area = area;
        }
    }
    static final class Call {
        final String tool; final Map<String,Object> args;
        final long forSeconds;   // above 0: act now and undo after this long
        final ZonedDateTime at;  // not null: act at this moment, not now
        Call(String tool, Map<String,Object> args, long forSeconds, ZonedDateTime at) {
            this.tool = tool; this.args = args; this.forSeconds = forSeconds; this.at = at;
        }
    }
    static final class Outcome {
        enum Kind { LLM, ACT, VALUES } // VALUES: wait for the extraction model, then finish()
        final Kind kind; final List<Call> calls;
        private Outcome(Kind kind, List<Call> calls) { this.kind = kind; this.calls = calls; }
    }
    private static final Outcome LLM = new Outcome(Outcome.Kind.LLM, Collections.<Call>emptyList());
    private static final Outcome VALUES = new Outcome(Outcome.Kind.VALUES, Collections.<Call>emptyList());

    // What the decision model wants done to one device.
    private static final class Change {
        final String action, when;
        Change(String action, String when) { this.action = action; this.when = when; }
    }
    // A change with its value and time filled in.
    private static final class Effect {
        final String action; final Integer brightness; final Double temperature; final long forSeconds; final ZonedDateTime at;
        Effect(String action, Integer brightness, Double temperature, long forSeconds, ZonedDateTime at) {
            this.action = action; this.brightness = brightness; this.temperature = temperature; this.forSeconds = forSeconds; this.at = at;
        }
        String key() { return action + " " + brightness + " " + forSeconds + " " + at; }
    }
    private static final class Unsure extends RuntimeException {}

    // Words that name any heating, beside its own names and aliases.
    private static final List<String> HEATING = Arrays.asList("heating", "thermostat", "degrees", "verwarming", "graden");
    // Words that mean all lights, and words in a lamp's name that do not single it out.
    private static final Pattern ALL = Pattern.compile("\\b(all|everything|every|alle|alles)\\b");
    private static final Pattern NOT_ALL = Pattern.compile(
        "\\b(all (right|set|good|done)|(at|after|of) all|that s all|every (time|day|night|morning|evening))\\b");
    private static final List<String> LAMP = Arrays.asList("light", "lights", "lamp", "lamps", "licht", "lampen");

    private final List<Area> areas;
    private final List<Device> devices;
    private final String previous, utterance;
    private final Map<String,Object> questions = new LinkedHashMap<>();
    private boolean lightsMeant; // a room, a lamp or all lights is named, so lights may be switched

    Router(List<Area> areas, List<Device> devices, String previous, String utterance) {
        this.areas = areas; this.devices = devices; this.previous = previous; this.utterance = utterance;
        build();
    }

    String state() {
        return "Previous command (already carried out): " + (previous == null ? "none" : previous) + "\nNew utterance: " + utterance;
    }

    Map<String,Object> decisionQuestions() { return questions; }

    // ---- questions

    private static Map<String,Object> choice(String instructions, Map<String,Object> criteria) {
        Map<String,Object> q = new LinkedHashMap<>();
        q.put("type", "choice"); q.put("instructions", instructions); q.put("criteria", criteria);
        return q;
    }

    private static Map<String,Object> map(Object... pairs) {
        Map<String,Object> m = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) m.put((String) pairs[i], pairs[i + 1]);
        return m;
    }

    private static Map<String,Object> when() {
        return map("now", "Immediately, and it stays that way", "for_a_while", "Immediately, but only for a stated duration",
            "later", "Not now: after a stated delay or at a clock time");
    }

    private static String also(List<String> aliases) {
        return aliases.isEmpty() ? "" : " (also: " + String.join(", ", aliases) + ")";
    }

    private String describe(Device d) {
        String text = "\"" + d.name + "\"" + also(d.aliases);
        if (d.area == null) return text;
        for (Area a : areas) if (a.name.equals(d.area)) return text + " in the " + a.name + also(a.aliases);
        return text + " in the " + d.area;
    }

    private void build() {
        Set<String> areaWords = new HashSet<>(Arrays.asList("the", "and", "het"));
        for (Area a : areas) for (String n : names(a.name, a.aliases)) Collections.addAll(areaWords, words(n).split(" "));
        String said = " " + words((previous == null ? "" : previous + " ") + utterance) + " ";
        lightsMeant = ALL.matcher(NOT_ALL.matcher(said).replaceAll(" ")).find();
        for (Area a : areas) for (String n : names(a.name, a.aliases)) lightsMeant |= room(n, said);
        Set<String> notALamp = new HashSet<>(areaWords);
        notALamp.addAll(LAMP);
        boolean heating = false;
        for (String w : HEATING) heating |= said.contains(" " + w + " ");
        List<String> switches = new ArrayList<>(), scenes = new ArrayList<>();
        Map<String,Object> climate = new LinkedHashMap<>(), scene = map("none", "No scene is asked for");
        for (int i = 0; i < devices.size(); i++) {
            Device d = devices.get(i);
            if (d.domain.equals("light")) {
                lightsMeant |= named(d, said, notALamp);
                ask(i, "light " + describe(d), map("on", "Switch it on", "off", "Switch it off", "toggle", "Flip its state",
                    "brightness", "Set it to a stated brightness level", "unchanged",
                    "Leave it as it is: the new utterance does not mean this light. 'All', 'everything' and 'the rest' cover the lights."));
                continue;
            }
            boolean named = named(d, said, areaWords);
            if (d.domain.equals("switch") || d.domain.equals("fan")) {
                switches.add(d.name);
                if (named) ask(i, describe(d), map("on", "Switch it on", "off", "Switch it off", "toggle", "Flip its state", "unchanged",
                    "Leave it as it is. It changes only if the new utterance, or the command it follows up, means " + describe(d)
                    + ". Naming a room, lights, 'everything' or 'the rest' does not."));
            } else if (d.domain.equals("climate")) {
                if (named || heating) climate.put("d" + i, describe(d));
            } else if (d.domain.equals("scene")) {
                scenes.add(d.name);
                if (named) scene.put("d" + i, describe(d));
            }
        }
        if (!climate.isEmpty()) {
            climate.put("none", "No heating temperature is asked for. Switching lights or devices on or off, or a brightness, is never heating");
            questions.put("climate", choice("Which heating gets a new target temperature because of the new utterance?"
                + " 'The heating' with no room named means the main thermostat.", climate));
        }
        if (scene.size() > 1) questions.put("scene", choice("Which scene should be started because of the new utterance?", scene));
        if (questions.containsKey("climate") || questions.containsKey("scene"))
            questions.put("other_when", choice("When does the new temperature or the scene apply?", when()));
        questions.put("day", choice("Which day does the new utterance ask for?", map("today", "Today, tonight, or no day is named",
            "tomorrow", "Tomorrow", "other", "Any other day, or a repeating day")));
        String command = "A clear instruction to switch lights" + (switches.isEmpty() ? "" : " or " + String.join(", ", switches))
            + (scenes.isEmpty() ? "" : ", start a scene (" + String.join(", ", scenes) + ")")
            + ", set lights to a stated brightness or the heating to a stated temperature; now, for a stated time, after a delay or at a clock time. "
            + "Includes follow-ups and corrections to the previous command.";
        // The gate reads first; rebuild the map so it is also first in the request.
        Map<String,Object> rest = new LinkedHashMap<>(questions);
        questions.clear();
        questions.put("gate", choice("Is the new utterance a clear instruction that can be carried out as it is?", map("command", command,
            "other", "Anything else: a question, chat, a vague wish that names no device, 'the light' or 'the lights' with no room named and no "
            + "previous command to take it from, brighter or warmer without a number, another device, two different delays, brightnesses or "
            + "temperatures, a repeating schedule, a condition, a hypothetical, or a cancelled request")));
        questions.putAll(rest);
    }

    private void ask(int i, String label, Map<String,Object> actions) {
        questions.put("d" + i + "_action", choice("What should happen to the " + label + " because of the new utterance?", actions));
        questions.put("d" + i + "_when", choice("When does the change to the " + label + " apply?", when()));
    }

    // Lower case words separated by single spaces.
    private static String words(String text) {
        return text.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{M}\\p{N}]+", " ").trim();
    }

    private static List<String> names(String name, List<String> aliases) {
        List<String> all = new ArrayList<>(aliases);
        all.add(0, name);
        return all;
    }

    // Named: a whole name or alias is said, or a word of one that is not also a word for a room. A plural counts.
    private static boolean named(Device d, String said, Set<String> areaWords) {
        for (String n : names(d.name, d.aliases)) {
            String whole = words(n);
            if (whole.isEmpty()) continue;
            if (said.contains(" " + whole + " ")) return true;
            for (String w : whole.split(" "))
                if (w.length() >= 3 && !areaWords.contains(w) && (said.contains(" " + w + " ") || said.contains(" " + w + "s "))) return true;
        }
        return false;
    }

    // Is this room said? Spaces and, in longer names, one slip is forgiven ("halway", "kitchin", "bed room").
    private static boolean room(String name, String said) {
        String wanted = words(name).replace(" ", "");
        if (wanted.isEmpty()) return false;
        String[] heard = said.trim().split(" ");
        for (int from = 0; from < heard.length; from++) {
            String span = "";
            for (int to = from; to < heard.length && span.length() <= wanted.length(); to++) {
                span += heard[to];
                if (span.equals(wanted) || (wanted.length() >= 6 && slip(span, wanted))) return true;
            }
        }
        return false;
    }

    // One letter added or left out, or one vowel heard as another. The first letter must be right: "torch" is no porch.
    private static boolean slip(String a, String b) {
        if (a.isEmpty() || a.charAt(0) != b.charAt(0) || Math.abs(a.length() - b.length()) > 1) return false;
        int start = 0, end = 0, shorter = Math.min(a.length(), b.length());
        while (start < shorter && a.charAt(start) == b.charAt(start)) start++;
        while (end < shorter - start && a.charAt(a.length() - 1 - end) == b.charAt(b.length() - 1 - end)) end++;
        if (start + end < Math.max(a.length(), b.length()) - 1) return false;
        return a.length() != b.length() || start == a.length() || (vowel(a.charAt(start)) && vowel(b.charAt(start)));
    }

    private static boolean vowel(char c) { return "aeiouy".indexOf(c) >= 0; }

    static Map<String,Object> extractionQuestions() {
        String refer = " Read it from the new utterance. Only if the new utterance refers back without stating one ('same for', 'and the'), read it from the previous command.";
        return map(
            "brightness", value("extract_number", "The light brightness asked for, in percent. 'Half' is 50, 'a quarter' is 25, 'full' is 100." + refer,
                map("unit", "percent", "integer", true)),
            "temperature", value("extract_number", "The heating temperature asked for, in degrees Celsius." + refer,
                map("unit", "degrees Celsius", "decimals", 1)),
            "duration", value("extract_duration", "The length of time stated: how long the change lasts, or the delay before it. Not a clock time." + refer,
                map("unit", "seconds", "integer", true)),
            "clock", value("extract_time", "The clock time at which to carry out the command. Not a delay or a length of time." + refer, null));
    }

    private static Map<String,Object> value(String type, String instructions, Map<String,Object> criteria) {
        Map<String,Object> q = map("type", type, "instructions", instructions);
        if (criteria != null) q.put("criteria", criteria);
        return q;
    }

    // ---- answers

    private static final Pattern NUMBER = Pattern.compile("\\d|\\b(one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|fifteen|twenty|thirty|forty|"
        + "fifty|sixty|hundred|half|quarter|full|percent|seconds?|minutes?|hours?|noon|midnight|tonight|tomorrow|morning|afternoon|evening|night|later|"
        + "een|twee|drie|vier|vijf|zes|zeven|acht|negen|tien|elf|twaalf|kwart|uur|minuten|minuut|straks|vanavond|vannacht|morgen)\\b", Pattern.CASE_INSENSITIVE);
    // Words and forms that say which half of the day a clock time is in.
    private static final Pattern CUE = Pattern.compile("\\d\\s*[ap]\\.?m\\b|\\b[ap]\\.m\\.|\\b(morning|afternoon|evening|tonight|night|midnight|noon|"
        + "ochtend|morgenochtend|middag|avond|vanavond|nacht)\\b|\\b(0\\d|1[3-9]|2[0-3])[:.]\\d\\d\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern SAYS_TIME = Pattern.compile("\\d|\\b(at|om)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern CLOCK = Pattern.compile("(?:^|T)(\\d{1,2}):(\\d\\d)");

    // The choice made for one question, if it was offered and is sure enough.
    private String sure(Map<String,?> answers, String id) {
        Object answer = answers.get(id);
        if (!(answer instanceof Map)) throw new Unsure();
        Map<?,?> a = (Map<?,?>) answer;
        Object chosen = a.get("choice"), p = null;
        Object probabilities = a.get("probabilities");
        if (probabilities instanceof Map) p = ((Map<?,?>) probabilities).get(chosen);
        if (p == null) p = a.get("confidence");
        Object criteria = ((Map<?,?>) questions.get(id)).get("criteria");
        if (!((Map<?,?>) criteria).containsKey(chosen) || !(p instanceof Number) || !(((Number) p).doubleValue() >= THRESHOLD)) throw new Unsure();
        return (String) chosen;
    }

    // Device index to change, in the order the calls are made: lights, switches, then the heating and the scene.
    private Map<Integer,Change> wanted(Map<String,?> answers) {
        if (answers == null || !sure(answers, "gate").equals("command")) throw new Unsure();
        Map<Integer,Change> wanted = new LinkedHashMap<>();
        for (boolean lights : new boolean[]{true, false}) {
            for (int i = 0; i < devices.size(); i++) {
                if (devices.get(i).domain.equals("light") != lights || !questions.containsKey("d" + i + "_action")) continue;
                String action = sure(answers, "d" + i + "_action");
                if (action.equals("toggle")) throw new Unsure(); // only on and off are routed
                if (lights && !action.equals("unchanged") && !lightsMeant) throw new Unsure(); // "lights off": which?
                if (!action.equals("unchanged")) wanted.put(i, new Change(action, sure(answers, "d" + i + "_when")));
            }
        }
        for (String kind : new String[]{"climate", "scene"}) {
            if (!questions.containsKey(kind)) continue;
            String id = sure(answers, kind);
            if (!id.equals("none")) wanted.put(Integer.parseInt(id.substring(1)),
                new Change(kind.equals("climate") ? "temperature" : "on", sure(answers, "other_when")));
        }
        if (wanted.isEmpty()) throw new Unsure();
        return wanted;
    }

    private boolean waitsForValues(Map<Integer,Change> wanted) {
        for (Change c : wanted.values())
            if (c.action.equals("brightness") || c.action.equals("temperature") || !c.when.equals("now")) return true;
        return NUMBER.matcher(utterance).find();
    }

    // With the decision model's answers alone: act at once, wait for the values, or hand the command to the LLM.
    Outcome sort(Map<String,?> decision) {
        try {
            Map<Integer,Change> wanted = wanted(decision);
            if (waitsForValues(wanted)) return VALUES;
            Map<Integer,Effect> effects = new LinkedHashMap<>();
            for (Map.Entry<Integer,Change> e : wanted.entrySet())
                effects.put(e.getKey(), new Effect(e.getValue().action, null, null, 0, null));
            return new Outcome(Outcome.Kind.ACT, calls(effects));
        } catch (Unsure e) { return LLM; }
    }

    // After sort() said VALUES. values is null when the extraction request failed.
    Outcome finish(Map<String,?> decision, Map<String,?> values, ZonedDateTime now) {
        if (values == null) return LLM;
        try {
            Map<Integer,Change> wanted = wanted(decision);
            Double brightness = read(values, "brightness"), temperature = read(values, "temperature"), duration = read(values, "duration");
            String clock = readClock(values);
            boolean dims = false, later = false, heats = false;
            for (Change c : wanted.values()) {
                dims |= c.action.equals("brightness");
                heats |= c.action.equals("temperature");
                later |= c.when.equals("later");
            }
            // Extraction models invent "0%" or "100%" beside a plain off or on.
            if (!dims && brightness != null && (brightness == 0 || brightness == 100)) brightness = null;
            String day = later ? sure(decision, "day") : "today";
            if (day.equals("other")) return LLM;
            Set<String> used = new HashSet<>();
            Map<Integer,Effect> effects = new LinkedHashMap<>();
            for (Map.Entry<Integer,Change> e : wanted.entrySet()) {
                Change c = e.getValue();
                Integer percent = null;
                Double degrees = null;
                long forSeconds = 0;
                ZonedDateTime at = null;
                if (c.action.equals("brightness")) {
                    if (brightness == null || !(brightness >= 0 && brightness <= 100)) return LLM;
                    percent = (int) Math.round(brightness);
                    used.add("brightness");
                } else if (c.action.equals("temperature")) {
                    if (temperature == null || !(temperature >= 5 && temperature <= 30)) return LLM;
                    degrees = temperature;
                    used.add("temperature");
                }
                if (c.when.equals("for_a_while")) {
                    // Only on and off can be undone afterwards.
                    if (!(c.action.equals("on") || c.action.equals("off")) || devices.get(e.getKey()).domain.equals("scene")
                            || duration == null || Math.round(duration) <= 0) return LLM;
                    forSeconds = Math.round(duration);
                    used.add("duration");
                } else if (c.when.equals("later")) {
                    boolean delayed = duration != null && duration != 0;
                    if (delayed == (clock != null) || (delayed && (day.equals("tomorrow") || Math.round(duration) <= 0))) return LLM;
                    at = delayed ? now.plusSeconds(Math.round(duration)) : resolve(clock, day.equals("tomorrow"), now);
                    used.add(delayed ? "duration" : "clock");
                }
                effects.put(e.getKey(), new Effect(c.action, percent, degrees, forSeconds, at));
            }
            // A time (or a brightness) that was read but that nothing uses means the two models disagree.
            if ((duration != null && !used.contains("duration")) || (clock != null && !used.contains("clock"))
                    || (brightness != null && !used.contains("brightness") && !heats)) return LLM;
            for (String name : used) {
                Object confidence = ((Map<?,?>) values.get(name)).get("confidence");
                if (!(confidence instanceof Number) || !(((Number) confidence).doubleValue() >= THRESHOLD)) return LLM;
            }
            return new Outcome(Outcome.Kind.ACT, calls(effects));
        } catch (Unsure e) { return LLM; }
    }

    // A number or duration in seconds; null when not stated, refused or unreadable.
    private static Double read(Map<String,?> values, String name) {
        Object answer = values.get(name);
        if (!(answer instanceof Map)) throw new Unsure();
        Map<?,?> a = (Map<?,?>) answer;
        if (!(a.get("value") instanceof Number)) return null;
        double value = ((Number) a.get("value")).doubleValue();
        if (name.equals("duration")) value *= seconds(a.get("unit"));
        return value;
    }

    // A unit we do not know must not be guessed. None given: the seconds that were asked for.
    private static int seconds(Object unit) {
        String u = unit == null ? "s" : String.valueOf(unit).toLowerCase(Locale.ROOT);
        if (u.matches("s|secs?|seconds?")) return 1;
        if (u.matches("m|mins?|minutes?")) return 60;
        if (u.matches("h|hrs?|hours?")) return 3600;
        if (u.matches("d|days?")) return 86400;
        throw new Unsure();
    }

    private static String readClock(Map<String,?> values) {
        Object answer = values.get("clock");
        if (!(answer instanceof Map)) throw new Unsure();
        Object value = ((Map<?,?>) answer).get("value");
        if (value == null) return null;
        Matcher m = CLOCK.matcher(String.valueOf(value));
        if (!m.find() || Integer.parseInt(m.group(1)) > 23 || Integer.parseInt(m.group(2)) > 59) return null;
        return m.group(1) + ":" + m.group(2);
    }

    // "H:MM" to the moment meant. Without am or pm it is the next such time; with "tomorrow", the morning one.
    private ZonedDateTime resolve(String clock, boolean tomorrow, ZonedDateTime now) {
        int colon = clock.indexOf(':'), h = Integer.parseInt(clock.substring(0, colon)), m = Integer.parseInt(clock.substring(colon + 1));
        String said = SAYS_TIME.matcher(utterance).find() ? utterance : previous + " " + utterance;
        boolean ambiguous = h >= 1 && h <= 12 && !CUE.matcher(said).find();
        int[] hours = !ambiguous ? new int[]{h} : tomorrow ? new int[]{h == 12 ? 12 : h % 12} : new int[]{h % 12, h % 12 + 12};
        LocalDate day = now.toLocalDate().plusDays(tomorrow ? 1 : 0);
        ZonedDateTime best = null;
        for (int hour : hours) {
            ZonedDateTime moment = day.atTime(hour, m).atZone(now.getZone());
            if (!moment.isAfter(now)) moment = day.plusDays(1).atTime(hour, m).atZone(now.getZone());
            if (best == null || moment.isBefore(best)) best = moment;
        }
        return best;
    }

    // ---- calls

    private List<Call> calls(Map<Integer,Effect> effects) {
        List<Call> calls = new ArrayList<>();
        Set<String> wholeAreas = new HashSet<>();
        for (Map.Entry<Integer,Effect> e : effects.entrySet()) {
            Device d = devices.get(e.getKey());
            Effect effect = e.getValue();
            Map<String,Object> args = new LinkedHashMap<>();
            if (d.domain.equals("light")) {
                if (d.area != null && wholeArea(d.area, effect, effects)) {
                    if (!wholeAreas.add(d.area)) continue;
                    args.put("area", d.area);
                } else target(args, d);
            } else target(args, d);
            // Without the domain a name can hit another kind of entity. The climate tool takes none.
            if (!d.domain.equals("climate")) args.put("domain", Collections.singletonList(d.domain));
            String tool;
            if (effect.temperature != null) {
                tool = "climate__HassClimateSetTemperature";
                args.put("temperature", effect.temperature);
            } else if (effect.brightness != null) {
                tool = "light__HassLightSet";
                args.put("brightness", effect.brightness);
            } else tool = effect.action.equals("on") ? "intent__HassTurnOn" : "intent__HassTurnOff";
            calls.add(new Call(tool, args, effect.forSeconds, effect.at));
        }
        return calls;
    }

    // Every light of the area changes the same way: one call for the area.
    private boolean wholeArea(String area, Effect effect, Map<Integer,Effect> effects) {
        for (int i = 0; i < devices.size(); i++) {
            Device d = devices.get(i);
            if (!d.domain.equals("light") || !area.equals(d.area)) continue;
            if (!effects.containsKey(i) || !effects.get(i).key().equals(effect.key())) return false;
        }
        return true;
    }

    // By name, with the area when another device of the kind has that name. Without an area they cannot be told apart.
    private void target(Map<String,Object> args, Device d) {
        args.put("name", d.name);
        for (Device other : devices)
            if (other != d && other.domain.equals(d.domain) && other.name.equalsIgnoreCase(d.name)) {
                if (d.area == null || d.area.equals(other.area)) throw new Unsure();
                args.put("area", d.area);
                return;
            }
    }
}
