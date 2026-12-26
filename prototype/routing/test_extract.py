#!/usr/bin/env python3
"""PROTOTYPE, throwaway (#91): check extract.py offline against canned responses on localhost. No key, no network.

The canned server answers in the documented shapes from the expected results, so it says nothing about any model.
"""
import contextlib, datetime as dt, http.server, io, json, os, tempfile
import extract as x
from bench import serve

BY_STATE = {x.state(prev, u): e for _, prev, u, e in x.CASES}
assert len(BY_STATE) == len(x.CASES), "two cases send the same text"


def oracle(expected, name):
    want = x.effects(expected)
    if name in x.EXTRACTION:
        v = x.values_of(expected)[name]
        kind = x.EXTRACTION[name]["type"]
        if v is None:
            return {"type": kind, "value": None, "p_null": 0.99}
        return {"type": kind, "value": v + ":00" if name == "clock" else v, "p_null": 0.01, "confidence": 0.99}
    wanted = want or {}
    when = lambda k: "now" if wanted[k][2] is None else "for_a_while" if wanted[k][2][0] == "for" else "later"
    if name == "gate":
        c = "command" if want else "other"
    elif name.endswith("_action"):
        k = name[:-7]
        c = wanted[k][0] if k in wanted else "unchanged"
    elif name == "climate":
        c = next((k for k in wanted if k in x.CLIMATE), "none")
    elif name == "scene":
        c = next((k for k in wanted if k in x.SCENES), "none")
    elif name == "other_when":
        c = next((when(k) for k in wanted if k in x.CLIMATE or k in x.SCENES), "now")
    elif name == "day":
        c = "tomorrow" if "@tmr=" in (expected or "") else "today"
    else:
        k = name[:-5]
        c = when(k) if k in wanted else "now"
    return {"type": "choice", "choice": c, "probabilities": {c: 0.99}, "confidence": 0.99}


class Canned(http.server.BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    disable_nagle_algorithm = True
    def log_message(self, *a): pass

    def do_POST(self):
        body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        assert self.path == "/decisions" and set(body) == {"model", "state", "questions"}
        assert len(body["questions"]) <= 32, "Sage 2 takes at most 32 questions"
        for q in body["questions"].values():
            if q["type"] == "choice":
                assert q["instructions"] and len(q["criteria"]) >= 2
            else:  # the value question types and settings of the schema
                assert q["type"] in ("extract_number", "extract_duration", "extract_time")
                extra = {"unit", "integer", "decimals", "null_threshold"} if q["type"] != "extract_time" else {"unit", "null_threshold"}
                assert set(q.get("criteria", {})) <= extra
        if body["model"].startswith("refuses/") and "clock" in body["questions"]:
            return self.reply(400, {"error": {"code": 400, "message": "does not accept extract_number questions"}})
        expected = BY_STATE.get(body["state"])
        answers = {name: oracle(expected, name) for name in body["questions"]}
        self.reply(200, {"model": body["model"], "answers": answers, "usage": {"input_tokens": 900, "output_tokens": 0, "cost": 0.00009}})

    def reply(self, status, body):
        data = json.dumps(body).encode()
        self.send_response(status)
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)


def answers(expected, **change):
    d = {n: oracle(expected, n) for n in x.DECISION}
    v = {n: oracle(expected, n) for n in x.EXTRACTION}
    v.update(change)
    return d, v


# ---- the router's own rules
at = lambda d, h, m: dt.datetime(2026, 12, d, h, m)
assert x.resolve("07:15", "at quarter past seven", None, False) == at(25, 19, 15)
assert x.resolve("07:00", "tomorrow at seven", None, True) == at(26, 7, 0)
assert x.resolve("07:00", "at seven in the morning", None, False) == at(26, 7, 0)
assert x.resolve("00:00", "off at midnight", None, False) == at(26, 0, 0)
assert x.resolve("23:00", "same for the bedroom", "off at 23:00", False) == at(25, 23, 0)
assert x.read_value("duration", {"value": 10, "unit": "minutes"}) == 600
assert x.read_value("clock", {"value": "2026-12-25T23:00:00Z"}) == "23:00"
assert x.read_value("clock", {"value": "soon"}) is None
none = {"type": "extract_number", "value": None}
assert x.plan(*answers("B:30%", brightness=none), 0.8) is None, "a missing value goes to the LLM"
assert x.plan(*answers("B:30%", brightness={"value": 300}), 0.8) is None, "so does one out of range"
low = {"type": "extract_number", "value": 30, "confidence": 0.5}
assert x.plan(*answers("B:30%", brightness=low), 0.8) is None, "so does one read with low confidence"
assert x.plan(*answers("B:off", duration={"value": 600, "confidence": 0.1}), 0.8, "off in ten minutes") is None, "an unsure time still counts as one"
assert x.plan(*answers("B:off", duration={"value": 600}), 0.8, "bedroom off") == x.effects("B:off"), "no number said: the value is not waited for"
made_up = {"type": "extract_number", "value": 0, "confidence": 0.99}
assert x.plan(*answers("B:off", brightness=made_up), 0.8, "bedroom off, one light") == x.effects("B:off"), "an invented 0% is ignored"
assert "F_action" not in x.decision_for(None, "kitchen off") and "F_action" in x.decision_for("fan on", "and off again")
assert x.plan(*answers("B:off", duration={"value": 600}), 0.8,
              "kitchen off in ten minutes") is None, "so does a time that nothing uses"
assert x.plan(answers("K:off@in=600")[0], None, 0.8) is None, "a decision model alone cannot time anything"
assert x.plan(answers("K:off")[0], None, 0.8) == x.effects("K:off")
assert x.plan(answers("K:off")[0], None, 0.999) is None
d, v = answers("K:off")
d["gate"] = {"type": "refusal"}
assert x.plan(d, v, 0.8) is None

# ---- the whole run, over HTTP
os.environ.update(OPENROUTER_API_KEY="canned", OPENROUTER_BASE_URL=serve(Canned), OPENROUTER_DECISION_MODELS="canned/decision",
                  OPENROUTER_EXTRACTION_MODELS="canned/extraction", OPENROUTER_SINGLE_MODELS="canned/both,refuses/mixed")
os.environ.pop("OPENCODE_API_KEY", None)
with tempfile.TemporaryDirectory() as tmp, contextlib.redirect_stdout(io.StringIO()):
    r = x.main(["--out", tmp])
    table = open(os.path.join(tmp, "results.md")).read()
    assert json.load(open(os.path.join(tmp, "results.json")))["arms"]

arms = {a["arm"]: a for a in r["arms"]}
n = len(x.CASES)
for label in ("openrouter canned/decision + canned/extraction", "openrouter canned/both single request"):
    s = arms[label]["routing"]["0.8"]
    assert (s["right"], s["wrong"], s["missed"], s["errors"]) == (n, [], [], 0), (label, s["wrong"], s["missed"])
alone = arms["openrouter canned/decision alone"]["routing"]["0.8"]
assert alone["wrong"] == [] and alone["missed"] and alone["right"] + len(alone["missed"]) == n
assert arms["openrouter refuses/mixed single request"]["given_up"].startswith("HTTP 400")
assert abs(arms["openrouter canned/decision + canned/extraction"]["cost"] - 0.00018) < 1e-12
for e in r["extraction_alone"]:
    assert e["values"]["all_right"] == e["values"]["commands"], e["values"]["mistakes"]
assert "not measured: HTTP 400" in table

# an extraction model that refuses must not cut the decision model's own score short
os.environ.update(OPENROUTER_EXTRACTION_MODELS="refuses/extraction", OPENROUTER_SINGLE_MODELS="")
with tempfile.TemporaryDirectory() as tmp, contextlib.redirect_stdout(io.StringIO()):
    again = x.main(["--out", tmp])
assert again["extraction_alone"] == []
assert [bool(a["given_up"]) for a in again["arms"]] == [True, False]
assert again["arms"][1]["routing"]["0.8"]["right"] == alone["right"]
print(f"OK: {n} cases, {sum(c[3] is None for c in x.CASES)} for the LLM; decision alone reaches {alone['right']}/{n} with perfect answers")
print(table)
