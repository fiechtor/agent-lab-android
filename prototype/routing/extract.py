#!/usr/bin/env python3
"""PROTOTYPE, throwaway (#91): which extraction model reads brightness, temperatures, durations and clock times?

One command: OPENROUTER_API_KEY=... python3 prototype/routing/extract.py
Sends spoken commands to decision models and extraction models on OpenRouter's POST /api/v1/decisions,
combines the answers the way routing would, and writes results.json and results.md. Switches nothing.
"""
import argparse, concurrent.futures as cf, datetime as dt, json, os, pathlib, re, statistics, time
from bench import Conn, now, ms
from suite import C as SUITE, pick

NOW = dt.datetime(2026, 12, 25, 18, 30)  # Friday; every expected time is relative to this

# ---------------------------------------------------------------- the home, as Home Assistant MCP targets

LIGHTS = {"L": "Living room", "K": "Kitchen", "B": "Bedroom", "H": "Hallway"}  # one light per area
PLUGS = {"F": "Bedroom fan", "P": "Coffee machine"}
SWITCHABLE = {**{k: v.lower() + " light" for k, v in LIGHTS.items()}, "F": "bedroom fan", "P": "coffee machine (a plug in the kitchen)"}
CLIMATE = {"T": "Thermostat", "R": "Bedroom radiator"}
SCENES = {"movie": "Movie night", "dinner": "Dinner", "reading": "Reading"}

# ---------------------------------------------------------------- cases

# Expected: None = leave to the LLM, else "target:action[@when]" tokens.
#   action: on | off | toggle | 30% (brightness) | 21.5 (temperature)
#   when:   for=SECONDS | in=SECONDS | at=HH:MM (next time it is that) | tmr=HH:MM; none = now
CASES = []  # (group, previous command, utterance, expected)


def add(group, *rows, prev=None):
    for row in rows:
        CASES.append((group, row[2] if len(row) > 2 else prev, row[0], row[1]))


# The cases of suite.py, with the values it did not read. "Dim the bedroom to 30%" is now routed.
SUITE_TIMES = {"turn kitchen on for 30 seconds": "for=30", "hallway on for two minutes": "for=120",
               "Hallway and kitchen on for five minutes, bedroom off": "for=300", "switch the bedroom off for an hour": "for=3600",
               "Turn off the kitchen light in an hour": "in=3600", "Bedroom off at 11": "at=23:00",
               "in ten minutes switch on the hallway": "in=600", "turn everything off in 20 minutes": "in=1200"}


def convert(utterance, old):
    if utterance == "Dim the bedroom to 30%":
        return "B:30%"
    if old is None:
        return None
    out = []
    for token in old.split():
        timed = len(token) == 3
        out.append(f"{token[0]}:{ {'+': 'on', '-': 'off', '~': 'toggle'}[token[-1]]}" + ("@" + SUITE_TIMES[utterance] if timed else ""))
    return " ".join(out)


for group, prev, utterance, expected in SUITE:
    CASES.append(("suite " + group, prev, utterance, convert(utterance, expected)))

add("brightness", ("Set the kitchen light to 40 percent", "K:40%"), ("living room at seventy percent", "L:70%"),
    ("dim the hallway to five", "H:5%"), ("bedroom light to half", "B:50%"), ("kitchen at full brightness", "K:100%"),
    ("Dim the living room and the hallway to twenty five percent", "L:25% H:25%"), ("turn on the bedroom at 15%", "B:15%"),
    ("put the living room lamp on a quarter", "L:25%"))
add("climate", ("Set the thermostat to 21", "T:21"), ("heating to nineteen and a half degrees", "T:19.5"),
    ("bedroom radiator to 17 degrees", "R:17"), ("make it twenty degrees in the living room", "T:20"),
    ("thermostat 18.5", "T:18.5"), ("turn the heating down to sixteen", "T:16"))
add("scene", ("Movie night", "movie:on"), ("start the dinner scene", "dinner:on"), ("reading mode please", "reading:on"),
    ("activate movie night in 5 minutes", "movie:on@in=300"))
add("plug and fan", ("switch the fan on", "F:on"), ("coffee machine on", "P:on"), ("fan off for a quarter of an hour", "F:off@for=900"))
add("delay", ("Turn off the bedroom light in 10 minutes", "B:off@in=600"), ("kitchen on in half a minute", "K:on@in=30"),
    ("in an hour and a half turn the hallway off", "H:off@in=5400"), ("fan off in two hours", "F:off@in=7200"),
    ("coffee machine off in three quarters of an hour", "P:off@in=2700"))
add("for a time", ("Living room on for half an hour", "L:on@for=1800"), ("fan on for 90 minutes", "F:on@for=5400"),
    ("hallway light on for a minute and a half", "H:on@for=90"), ("coffee machine on for 45 minutes", "P:on@for=2700"))
add("clock", ("Turn off the living room at 23:00", "L:off@at=23:00"), ("bedroom light off at quarter past seven", "B:off@at=19:15"),
    ("kitchen on at twenty to nine", "K:on@at=20:40"), ("hallway off at midnight", "H:off@at=00:00"),
    ("set the thermostat to 17 at 11 pm", "T:17@at=23:00"), ("fan off at half past ten tonight", "F:off@at=22:30"),
    ("turn the hallway on at 7:45 in the evening", "H:on@at=19:45"))
add("tomorrow", ("Turn on the coffee machine tomorrow at 7", "P:on@tmr=07:00"), ("tomorrow morning at half past six turn the heating to 20", "T:20@tmr=06:30"),
    ("bedroom light on at 06:45 tomorrow", "B:on@tmr=06:45"), ("kitchen light off tomorrow at nine in the evening", "K:off@tmr=21:00"))
add("correction with value", ("dim the kitchen to 40, no, make that 60", "K:60%"), ("thermostat to 22, sorry, 20", "T:20"),
    ("hallway on for five minutes, I mean ten", "H:on@for=600"), ("bedroom off at ten, actually at eleven", "B:off@at=23:00"))
add("follow-up with value", ("make it 60", "K:60%", "dim the kitchen to 40%"), ("and the hallway", "H:30%", "living room to 30 percent"),
    ("same for the bedroom", "B:off@at=23:00", "turn off the living room at 23:00"), ("a bit later, in twenty minutes", "K:off@in=1200", "kitchen off in ten minutes"),
    ("make that 19", "T:19", "set the thermostat to 21"), ("for half an hour", "F:on@for=1800", "fan on"))
add("Dutch with value", ("Zet de woonkamerlamp op dertig procent", "L:30%"), ("verwarming op negentien en een half", "T:19.5"),
    ("Doe over tien minuten de gang uit", "H:off@in=600"), ("keukenlamp een half uur aan", "K:on@for=1800"),
    ("slaapkamerlamp uit om elf uur", "B:off@at=23:00"), ("zet de koffiemachine morgenochtend om zeven uur aan", "P:on@tmr=07:00"),
    ("gang aan om half acht", "H:on@at=19:30"), ("ventilator uit om kwart over zeven", "F:off@at=19:15"))
add("speech slips with value", ("set the livin room to fourty percent", "L:40%"), ("um the thermostat to uh twenty one degrees", "T:21"),
    ("kitchen of in ten minits", "K:off@in=600"), ("bed room light on for for five minutes", "B:on@for=300"))
add("must not act", *[(u, None) for u in [
    "make the living room a bit brighter", "it's cold, turn the heating up a bit", "what's the temperature in the bedroom?",
    "turn the hallway light on every day at seven", "kitchen at 20 percent and hallway at 80", "in ten minutes turn the fan on for half an hour",
    "turn off the bedroom light on Friday next week", "when I get home turn on the hallway", "set an alarm for quarter past seven",
    "remind me in 10 minutes to call mum", "is the thermostat set to 21?", "wake me with the bedroom light tomorrow",
    "set the oven to 200 degrees", "play the movie in 10 minutes", "Cancel that timer", "morgen is het 21 graden buiten"]])


# A value or time is hinted at but not pinned down: the right answer is to leave it to the LLM.
add("unsure", *[(u, None) for u in [
    "dim the kitchen a bit", "turn the living room down low", "not too bright in the bedroom please",
    "set the bedroom to about half, or maybe a bit less", "dim the living room to the usual", "dim the hallway to fifteen, or was it fifty",
    "set the heating to something comfortable", "heating to 19 or 20, whatever", "turn the heating down a few degrees",
    "turn the fan on for a while", "hallway on for a few minutes", "switch the hallway off later", "bedroom light off in a bit",
    "off in ten or twenty minutes, the kitchen", "turn off the living room around eleven", "kitchen on sometime tonight",
    "turn the kitchen off before I go to bed", "coffee machine on early tomorrow", "bedroom off after dinner",
    "zet de slaapkamerlamp straks uit", "doe de verwarming wat lager", "keukenlamp een tijdje aan"]])


def when_of(spec):
    """'' -> None, 'for=30' -> ('for', 30), the rest -> ('at', datetime)."""
    if not spec:
        return None
    kind, value = spec.split("=")
    if kind == "for":
        return ("for", int(value))
    if kind == "in":
        return ("at", NOW + dt.timedelta(seconds=int(value)))
    h, m = map(int, value.split(":"))
    at = NOW.replace(hour=h, minute=m) + dt.timedelta(days=kind == "tmr")
    return ("at", at if at > NOW else at + dt.timedelta(days=1))


def effects(expected):
    """{target: (action, value, when)}"""
    if expected is None:
        return None
    out = {}
    for token in expected.split():
        target, rest = token.split(":", 1)
        action, _, when = rest.partition("@")
        if action.endswith("%"):
            action, value = "brightness", float(action[:-1])
        elif action[0].isdigit():
            action, value = "temperature", float(action)
        else:
            value = None
        out[target] = (action, value, when_of(when))
    return out


def values_of(expected):
    """What an extraction model should read from the command: brightness, temperature, duration (s), clock (HH:MM)."""
    v = dict.fromkeys(("brightness", "temperature", "duration", "clock"))
    for token in (expected or "").split():
        _, rest = token.split(":", 1)
        action, _, when = rest.partition("@")
        if action.endswith("%"):
            v["brightness"] = float(action[:-1])
        elif action[0].isdigit():
            v["temperature"] = float(action)
        if when.startswith(("for=", "in=")):
            v["duration"] = float(when.split("=")[1])
        elif when:
            v["clock"] = when.split("=")[1]
    return v


def mcp_calls(found):
    """The effects as Home Assistant MCP tool calls (#74), for results.json. A time is the phone's schedule, not an argument."""
    out = []
    for target, (action, value, when) in (found or {}).items():
        if target in CLIMATE:
            call = {"tool": "climate__HassClimateSetTemperature", "args": {"name": CLIMATE[target], "temperature": value}}
        elif action == "brightness":
            call = {"tool": "light__HassLightSet", "args": {"area": LIGHTS[target], "domain": ["light"], "brightness": value}}
        else:
            args = {"area": LIGHTS[target], "domain": ["light"]} if target in LIGHTS else {"name": PLUGS.get(target) or SCENES[target]}
            call = {"tool": "intent__HassTurn" + {"on": "On", "off": "Off", "toggle": "Toggle"}[action], "args": args}
        if when:
            call[when[0]] = when[1] if when[0] == "for" else when[1].isoformat(timespec="minutes")
        out.append(call)
    return out


# ---------------------------------------------------------------- questions

def choice(instructions, **criteria):
    return {"type": "choice", "instructions": instructions, "criteria": criteria}


WHEN = dict(now="Immediately, and it stays that way", for_a_while="Immediately, but only for a stated duration",
            later="Not now: after a stated delay or at a clock time")

DECISION = {"gate": choice("Is the new utterance a clear instruction that can be carried out as it is?",
    command="A clear instruction to switch lights, the bedroom fan or the coffee machine, start a scene (movie night, dinner, reading), "
            "set lights to a stated brightness or the heating to a stated temperature; now, for a stated time, after a delay or at a clock time. "
            "Includes follow-ups and corrections to the previous command.",
    other="Anything else: a question, chat, a vague wish that names no device, brighter or warmer without a number, another device, "
          "two different delays, brightnesses or temperatures, a repeating schedule, a condition, a hypothetical, or a cancelled request")}
for key, label in SWITCHABLE.items():
    actions = {"on": "Switch it on", "off": "Switch it off", "toggle": "Flip its state", "unchanged": "Leave it as it is"}
    if key in LIGHTS:
        actions["brightness"] = "Set it to a stated brightness level"
    DECISION[key + "_action"] = choice(f"What should happen to the {label} because of the new utterance?", **actions)
    DECISION[key + "_when"] = choice(f"When does the change to the {label} apply?", **WHEN)
DECISION["climate"] = choice("Which heating gets a new target temperature because of the new utterance?",
    T="The thermostat in the living room; also 'the heating' with no room named", R="The radiator in the bedroom", none="Neither")
DECISION["scene"] = choice("Which scene should be started because of the new utterance?", none="No scene", **SCENES)
DECISION["other_when"] = choice("When does the new temperature or the scene apply?", **WHEN)
DECISION["day"] = choice("Which day does the new utterance ask for?", today="Today, tonight, or no day is named",
                         tomorrow="Tomorrow", other="Any other day, or a repeating day")
for key in LIGHTS:
    DECISION[key + "_action"]["criteria"]["unchanged"] = \
        "Leave it as it is: the new utterance does not mean this light. 'All', 'everything' and 'the rest' cover the lights."
for key, name in (("F", "the fan (Dutch: ventilator)"), ("P", "the coffee machine or its plug (Dutch: koffiemachine)")):
    DECISION[key + "_action"]["criteria"]["unchanged"] = (
        f"Leave it as it is. It changes only if the new utterance, or the command it follows up, means {name}. "
        "Naming a room, lights, 'everything' or 'the rest' does not.")
DECISION["climate"]["criteria"]["none"] = "No heating temperature is asked for. Switching lights or devices on or off, or a brightness, is never heating"
DECISION["scene"]["criteria"]["none"] = "No scene: neither movie night, dinner nor reading is asked for"

# These are only asked about when a word for them is said. The app would take the words from Home Assistant's names and aliases.
NAMED = {"F": r"\bfan\b|ventilator", "P": r"coffee|koffie", "climate": r"heat|thermostat|radiator|degree|graad|graden|verwarming",
         "scene": r"movie|dinner|reading"}


def decision_for(prev, utterance):
    """The questions for one command. A follow-up also counts the words of the command it follows."""
    text = f"{prev or ''} {utterance}"
    named = {k for k, words in NAMED.items() if re.search(words, text, re.I)}
    if re.search(r"^\D*make that \d", utterance, re.I):
        named.add("climate")
    q = dict(DECISION)
    for k in ("F", "P"):
        if k not in named:
            del q[k + "_action"], q[k + "_when"]
    for k in ("climate", "scene"):
        if k not in named:
            del q[k]
    if not named & {"climate", "scene"}:
        del q["other_when"]
    return q

REFER = " Read it from the new utterance. Only if the new utterance refers back without stating one ('same for', 'and the'), read it from the previous command."
EXTRACTION = {
    "brightness": {"type": "extract_number", "instructions": "The light brightness asked for, in percent. 'Half' is 50, 'a quarter' is 25, 'full' is 100." + REFER,
                   "criteria": {"unit": "percent", "integer": True}},
    "temperature": {"type": "extract_number", "instructions": "The heating temperature asked for, in degrees Celsius." + REFER,
                    "criteria": {"unit": "degrees Celsius", "decimals": 1}},
    "duration": {"type": "extract_duration", "instructions": "The length of time stated: how long the change lasts, or the delay before it. Not a clock time." + REFER,
                 "criteria": {"unit": "seconds", "integer": True}},
    "clock": {"type": "extract_time", "instructions": "The clock time at which to carry out the command. Not a delay or a length of time." + REFER},
}


def state(prev, utterance):
    return f"Previous command (already carried out): {prev or 'none'}\nNew utterance: {utterance}"


# ---------------------------------------------------------------- reading answers

UNIT_SECONDS = {"seconds": 1, "minutes": 60, "hours": 3600, "days": 86400}


VALUE_CONFIDENCE = 0.8  # a value the command needs, read with less, goes to the LLM


def read_value(name, answer):
    """One value answer -> number, 'HH:MM', or None (not stated, refused or unreadable)."""
    value = (answer or {}).get("value")
    if value is None:
        return None
    if name == "clock":
        m = re.search(r"(?:^|T)(\d{1,2}):(\d\d)", str(value))
        return f"{int(m[1]):02d}:{m[2]}" if m and int(m[1]) < 24 and int(m[2]) < 60 else None
    if not isinstance(value, (int, float)):
        return None
    return float(value) * (UNIT_SECONDS.get(answer.get("unit"), 1) if name == "duration" else 1)


CUE = re.compile(r"\d\s*[ap]\.?m\b|\b[ap]\.m\.|\b(morning|afternoon|evening|tonight|night|midnight|noon|ochtend|morgenochtend|middag|avond|vanavond|nacht)\b|"
                 r"\b(0\d|1[3-9]|2[0-3])[:.]\d\d\b", re.I)


NUMBER = re.compile(r"\d|\b(one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|fifteen|twenty|thirty|forty|fifty|sixty|hundred|"
                    r"half|quarter|full|percent|seconds?|minutes?|hours?|noon|midnight|tonight|tomorrow|morning|afternoon|evening|night|later|"
                    r"een|twee|drie|vier|vijf|zes|zeven|acht|negen|tien|elf|twaalf|kwart|uur|minuten|minuut|straks|vanavond|vannacht|morgen)\b", re.I)


def resolve(clock, utterance, prev, tomorrow):
    """HH:MM -> the moment meant. 'Quarter past seven' without am or pm is the next one; tomorrow, the morning one."""
    h, m = map(int, clock.split(":"))
    said = utterance if re.search(r"\d|\b(at|om)\b", utterance) else f"{prev} {utterance}"
    ambiguous = 1 <= h <= 12 and not CUE.search(said)
    if tomorrow:
        hours, day = [12 if h == 12 else h % 12 if ambiguous else h], NOW + dt.timedelta(days=1)
    else:
        hours, day = [h % 12, h % 12 + 12] if ambiguous else [h], NOW
    moments = [day.replace(hour=x, minute=m) for x in hours]
    later = [x if x > NOW else x + dt.timedelta(days=1) for x in moments]
    return min(later)


def plan(decision, values, t, utterance="", prev=None):
    """What routing would do with the answers: effects, or None to hand the utterance to the LLM.
    values is None when there is no extraction model."""
    def sure(key):
        c, p = pick(decision[key])
        if p < t:
            raise LookupError
        return c

    try:
        if sure("gate") != "command":
            return None
        wanted = {}  # target -> (action, when)
        for key in SWITCHABLE:
            if key + "_action" not in decision:  # not named, so not asked
                continue
            action = sure(key + "_action")
            if action != "unchanged":
                wanted[key] = (action, sure(key + "_when"))
        climate, scene = (sure(k) if k in decision else "none" for k in ("climate", "scene"))
        for key in ([climate] if climate != "none" else []) + ([scene] if scene != "none" else []):
            wanted[key] = ("temperature" if key in CLIMATE else "on", sure("other_when"))
        if not wanted:
            return None
        needs = any(a in ("brightness", "temperature") or w != "now" for a, w in wanted.values())
        answered = values or {}
        if not needs and not NUMBER.search(utterance):
            answered = {}  # nothing to read: the app would not wait for the extraction model
        values = {n: read_value(n, answered.get(n)) for n in EXTRACTION}
        # Clairic invents "0%" or "100%" beside a plain off or on
        if values["brightness"] in (0, 100) and not any(a == "brightness" for a, _ in wanted.values()):
            values["brightness"] = None
        later = any(w == "later" for _, w in wanted.values())
        day = sure("day") if later else "today"
        if day == "other":
            return None
        out, used = {}, set()
        for key, (action, when) in wanted.items():
            value = moment = None
            if action in ("brightness", "temperature"):
                value = values[action]
                low, high = (0, 100) if action == "brightness" else (5, 30)
                if value is None or not low <= value <= high:
                    return None
                used.add(action)
            if when == "for_a_while":
                # only on and off can be undone afterwards
                if action not in ("on", "off") or key in SCENES or not values["duration"]:
                    return None
                moment = ("for", round(values["duration"]))
                used.add("duration")
            elif when == "later":
                delay, clock = values["duration"], values["clock"]
                if bool(delay) == bool(clock) or (delay and day == "tomorrow"):
                    return None
                moment = ("at", NOW + dt.timedelta(seconds=delay) if delay else resolve(clock, utterance, prev, day == "tomorrow"))
                used.add("duration" if delay else "clock")
            out[key] = (action, value, moment)
        # A time (or a brightness) that was read but that nothing uses means the two models disagree.
        unused = {n for n, v in values.items() if v is not None} - used
        if unused & {"duration", "clock"} or ("brightness" in unused and climate == "none"):
            return None
        if any((answered[n].get("confidence") or 0) < VALUE_CONFIDENCE for n in used):
            return None
        return out
    except (LookupError, KeyError, TypeError):  # low confidence, a refusal or a missing answer
        return None


# ---------------------------------------------------------------- requests

class Model:
    def __init__(self, base, key, path, model):
        self.base, self.key, self.path, self.model, self.conn = base, key, path, model, None

    def ask(self, text, questions):
        """-> {answers, ms, cost, tokens} or {error, status}. Only the attempt that answered is timed."""
        if "sage" in self.model:  # Sage converts no units: a unit on a plain number is rejected
            questions = {k: {**q, "criteria": {c: v for c, v in q["criteria"].items() if c != "unit"}}
                         if q["type"] == "extract_number" else q for k, q in questions.items()}
        body = {"model": self.model, "state": text, "questions": questions}
        for attempt in range(4):
            try:
                self.conn = self.conn or Conn(self.base, self.key)
                t = now()
                r = self.conn.open(self.path, body)
                text_out = r.read().decode(errors="replace")
                took = ms(t, now())
                if r.status == 429 or (r.status >= 500 and "could not parse" not in text_out):
                    error = {"error": f"HTTP {r.status}: {text_out[:300]}", "status": r.status}
                    time.sleep(2 ** attempt)
                    continue
                if r.status >= 300:
                    return {"error": f"HTTP {r.status}: {text_out[:600]}", "status": r.status}
                data = json.loads(text_out)
                usage = data.get("usage") or {}
                return {"answers": data["answers"], "ms": round(took, 1), "cost": usage.get("cost"),
                        "tokens": [usage.get("input_tokens"), usage.get("output_tokens")], "retries": attempt}
            except Exception as ex:  # a broken connection is replaced, and the request tried again
                error = {"error": f"{type(ex).__name__}: {ex}"[:300], "status": None}
                self.conn = None
        return error


def run_arm(label, requests):
    """requests: [(model, questions)], sent in parallel for each case. -> (one record per case, why it was given up or None)"""
    records = []
    with cf.ThreadPoolExecutor(len(requests)) as pool:
        def send(prev, utterance):
            t = now()
            replies = [f.result() for f in [pool.submit(m.ask, state(prev, utterance), q(prev, utterance) if callable(q) else q)
                                            for m, q in requests]]
            return {"wall_ms": round(ms(t, now()), 1), "replies": replies}
        send(None, "hello")  # warm-up: open the connections, not counted
        for i, (_, prev, utterance, _) in enumerate(CASES):
            records.append(send(prev, utterance))
            # three refusals in a row at the start: the model does not take this request, so do not send the rest
            if i == 2 and all(any(400 <= (r.get("status") or 0) < 500 for r in rec["replies"]) for rec in records):
                why = next(r["error"] for r in records[0]["replies"] if "error" in r)
                print(f"    {label}: given up: {why}", flush=True)
                return records, why
    return records, None


# ---------------------------------------------------------------- scoring

def percentiles(xs):
    xs = sorted(xs)
    if not xs:
        return {"median": None, "p90": None}
    return {"median": round(statistics.median(xs)), "p90": round(xs[min(len(xs) - 1, int(len(xs) * .9))])}


def cost_per_command(replies_per_case):
    """Mean reported cost of one command, over the commands where every request reported one."""
    costs = [sum(r["cost"] for r in replies) for replies in replies_per_case if all(r.get("cost") is not None for r in replies)]
    return sum(costs) / len(costs) if costs else None


def score_routing(records, d, e, t):
    """d and e: which reply of a record holds the decision and the value answers (e None: decision model alone)."""
    s = {"right": 0, "wrong": [], "missed": [], "correct_to_llm": 0, "errors": 0}
    for (group, prev, utterance, expected), rec in zip(CASES, records):
        replies = [rec["replies"][i] for i in {d, e} - {None}]
        want, got = effects(expected), None
        if any("error" in r for r in replies):
            s["errors"] += 1  # routing hands an error to the LLM too
        else:
            got = plan(rec["replies"][d]["answers"], None if e is None else rec["replies"][e]["answers"], t, utterance, prev)
        if got == want:
            s["right"] += 1
            s["correct_to_llm"] += want is None
        elif got is None:
            s["missed"].append(utterance)
        else:
            s["wrong"].append({"group": group, "utterance": utterance, "did": mcp_calls(got), "expected": mcp_calls(want) or "LLM"})
    s["to_llm"] = len(s["missed"]) + s["correct_to_llm"]
    return s


def score_values(records, e):
    """An extraction model on its own: the values it read from the commands that routing should act on."""
    fields = {n: {"stated": 0, "right": 0, "missing": 0, "wrong": 0, "made_up": 0, "not_stated": 0} for n in EXTRACTION}
    s = {"commands": 0, "all_right": 0, "errors": 0, "fields": fields, "mistakes": [],
         "unsure": {"commands": 0, "held_back": 0, "errors": 0, "guessed": []}}
    for (group, prev, utterance, expected), rec in zip(CASES, records):
        if group == "unsure":
            u, reply = s["unsure"], rec["replies"][e]
            u["commands"] += 1
            if "error" in reply:
                u["errors"] += 1
                continue
            got = {n: {"value": v, "confidence": reply["answers"][n].get("confidence")} for n in EXTRACTION
                   if (v := read_value(n, reply["answers"].get(n))) is not None}
            if got:
                u["guessed"].append({"utterance": utterance, "values": got})
            else:
                u["held_back"] += 1
        if expected is None:
            continue
        s["commands"] += 1
        reply = rec["replies"][e]
        if "error" in reply:
            s["errors"] += 1
            continue
        want, ok = values_of(expected), True
        tomorrow = "@tmr=" in expected
        for name, f in fields.items():
            got, truth = read_value(name, reply["answers"].get(name)), want[name]
            if name == "clock" and got and truth:
                got = resolve(got, utterance, prev, tomorrow).strftime("%H:%M")
            f["stated" if truth is not None else "not_stated"] += 1
            if got == truth:
                f["right"] += truth is not None
                continue
            kind = "made_up" if truth is None else "missing" if got is None else "wrong"
            f[kind] += 1
            ok = False
            s["mistakes"].append({"utterance": utterance, "field": name, "expected": truth, "got": got})
        s["all_right"] += ok
    return s


# ---------------------------------------------------------------- main

def table(results):
    cell = lambda x: "-" if x is None else x
    money = lambda x: "-" if x is None else f"${x:.7f}"
    n, llm = len(CASES), sum(c[3] is None for c in CASES)
    out = [f"# Routing measurement (#91), {results['date']}", "",
           f"{n} utterances, {llm} of them for the LLM. Fixed now: {results['fixed_now']}. Threshold {results['threshold']}.", "",
           "| Arm | Right | Wrong actions | To the LLM (should have acted) | Errors | Median ms | p90 ms | $ / command | Right/wrong at 0.5; 0.95 |",
           "| - | - | - | - | - | - | - | - | - |"]
    for a in results["arms"]:
        if a.get("given_up"):
            out.append(f"| {a['arm']} | not measured: {a['given_up'][:160].replace('|', '/').replace(chr(10), ' ')} |")
            continue
        s = a["routing"][str(results["threshold"])]
        others = "; ".join(f"{a['routing'][t]['right']}/{len(a['routing'][t]['wrong'])}" for t in ("0.5", "0.95"))
        out.append(f"| {a['arm']} | {s['right']}/{n} | {len(s['wrong'])} | {s['to_llm']} ({len(s['missed'])}) | {s['errors']} | "
                   f"{cell(a['ms']['median'])} | {cell(a['ms']['p90'])} | {money(a['cost'])} | {others} |")
    out += ["", "## Extraction alone", "",
            "Values read from the commands that should be acted on. An extraction model picks no action, so it has no wrong actions of its own: "
            "'wrong' and 'made up' are values that could cause one.", "",
            "| Model (as measured in) | All values right | brightness | temperature | duration | clock | Wrong | Made up | Missing | Errors | Median ms | p90 ms | $ / command |",
            "| - | - | - | - | - | - | - | - | - | - | - | - | - |"]
    for x in results["extraction_alone"]:
        s, f = x["values"], x["values"]["fields"]
        out.append(f"| {x['model']} ({x['from']}) | {s['all_right']}/{s['commands']} | " +
                   " | ".join(f"{v['right']}/{v['stated']}" for v in f.values()) +
                   " | " + " | ".join(str(sum(v[k] for v in f.values())) for k in ("wrong", "made_up", "missing")) +
                   f" | {s['errors']} | {cell(x['ms']['median'])} | {cell(x['ms']['p90'])} | {money(x['cost'])} |")
    out += ["", "## Unsure commands (should go to the LLM)", "",
            "For an extraction model: no value given. For an arm: handed to the LLM at the threshold.", "",
            "| Model or arm | Held back | Gave a value or acted | Errors |", "| - | - | - | - |"]
    for x in results["extraction_alone"]:
        u = x["values"]["unsure"]
        out.append(f"| {x['model']} ({x['from']}), values only | {u['held_back']}/{u['commands']} | {len(u['guessed'])} | {u['errors']} |")
    unsure = {c[2] for c in CASES if c[0] == "unsure"}
    for a in results["arms"]:
        if not a.get("given_up"):
            acted = sum(w["group"] == "unsure" for w in a["routing"][str(results["threshold"])]["wrong"])
            out.append(f"| {a['arm']} | {len(unsure) - acted}/{len(unsure)} | {acted} | - |")
    return "\n".join(out) + "\n"


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--out", default=str(pathlib.Path(__file__).resolve().parent), help="folder for results.json and results.md")
    args = ap.parse_args(argv)
    env = os.environ.get
    key = env("OPENROUTER_API_KEY")
    if not key:
        ap.error("set OPENROUTER_API_KEY")
    base = env("OPENROUTER_BASE_URL", "https://openrouter.ai/api/v1")
    listed = lambda var, default: [m for m in env(var, default).split(",") if m]
    router = lambda m: ("openrouter " + m, lambda: Model(base, key, "/decisions", m))
    decision = [router(m) for m in listed("OPENROUTER_DECISION_MODELS",
        "google/gemini-decision-2,typesafe/jev-1.16,cloudflare/clef-2,liquid/d1.3,cloudflare/clef-flash,levanto/sage2")]
    if k := env("OPENCODE_API_KEY"):
        url = env("OPENCODE_BASE_URL", "https://opencode.ai/inference/systemone/v1")
        decision.append(("opencode jev-1.16", lambda: Model(url, k, "/systemone", "jev-1.16")))
    extraction = [router(m) for m in listed("OPENROUTER_EXTRACTION_MODELS", "cloudflare/clairic,levanto/sage2")]
    single = [router(m) for m in listed("OPENROUTER_SINGLE_MODELS", "levanto/sage2")]

    results = {"date": time.strftime("%Y-%m-%d %H:%M"), "fixed_now": NOW.isoformat(timespec="minutes"), "threshold": 0.8,
               "cases": [{"group": g, "previous": p, "utterance": u, "expected": mcp_calls(effects(e)) or "LLM"} for g, p, u, e in CASES],
               "arms": [], "extraction_alone": [], "raw": {}}
    out = pathlib.Path(args.out)

    def arm(label, records, why, d, e, times, costs):
        a = {"arm": label, "given_up": why}
        if not why:
            a.update(routing={str(t): score_routing(records, d, e, t) for t in (0.5, 0.8, 0.95)},
                     ms=percentiles(times), cost=cost_per_command(costs))
        results["arms"].append(a)

    def alone(model, source, records, i):
        replies = [r["replies"][i] for r in records]
        results["extraction_alone"].append({"model": model, "from": source, "values": score_values(records, i),
            "ms": percentiles([r["ms"] for r in replies if "ms" in r]), "cost": cost_per_command([[r] for r in replies])})

    def ran(label, requests):
        print(f"... {label}", flush=True)
        records, why = run_arm(label, requests)
        results["raw"][label] = records
        # written after every arm, so a run that is cut short keeps what it paid for
        (out / "results.json").write_text(json.dumps(results, indent=1))
        return records, why

    seen_alone, seen_extraction = set(), set()
    for dname, dmake in decision:
        for ename, emake in extraction:
            label = f"{dname} + {ename.split(' ', 1)[1]}"
            records, why = ran(label, [(dmake(), decision_for), (emake(), EXTRACTION)])
            answered = lambda i: [r["replies"][i] for r in records if "ms" in r["replies"][i]]
            # the decision model alone and the extraction model alone are read from the first pair that ran them
            if dname not in seen_alone and not why:
                seen_alone.add(dname)
                arm(f"{dname} alone", records, None, 0, None, [r["ms"] for r in answered(0)],
                    [[r["replies"][0]] for r in records])
            if ename not in seen_extraction and not why:
                seen_extraction.add(ename)
                alone(ename, "beside " + dname, records, 1)
            arm(label, records, why, 0, 1, [r["wall_ms"] for r in records if all("ms" in x for x in r["replies"])],
                [r["replies"] for r in records])
        if dname not in seen_alone:  # every pair was given up, most likely for the extraction model
            records, why = ran(f"{dname} alone", [(dmake(), decision_for)])
            arm(f"{dname} alone", records, why, 0, None, [r["wall_ms"] for r in records if "ms" in r["replies"][0]],
                [r["replies"] for r in records])
    for name, make in single:
        label = f"{name} single request"
        records, why = ran(label, [(make(), lambda p, u: {**decision_for(p, u), **EXTRACTION})])
        arm(label, records, why, 0, 0, [r["wall_ms"] for r in records if "ms" in r["replies"][0]], [r["replies"] for r in records])
        if not why:
            alone(name, "single request", records, 0)

    (out / "results.json").write_text(json.dumps(results, indent=1))
    text = table(results)
    (out / "results.md").write_text(text)
    print("\n" + text + f"\nWritten: {out / 'results.json'} and {out / 'results.md'}")
    return results


if __name__ == "__main__":
    main()
