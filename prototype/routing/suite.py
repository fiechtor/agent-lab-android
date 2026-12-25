#!/usr/bin/env python3
"""PROTOTYPE, throwaway (#71): score decision models on harder light commands. One request per utterance."""
import json, os, statistics, sys, concurrent.futures as cf
from bench import Conn, now, ms

L = {"L": "living room", "K": "kitchen", "B": "bedroom", "H": "hallway"}
A = {"+": "on", "-": "off", "~": "toggle"}
W = {"": "now", "f": "for_a_while", "l": "later"}

# (group, previous command, utterance, expected). Expected: "K+ Hf- Bl+" = light, when (f/l), action. None = hand to the LLM.
C = []
def group(name, *rows, prev=None):
    for r in rows:
        C.append((name, r[2] if len(r) > 2 else prev, r[0], r[1]))
group("single", ("Turn on the kitchen light", "K+"), ("turn off the bedroom light", "B-"), ("Toggle the hallway", "H~"),
      ("Could you turn the living room light off?", "L-"), ("kitchen light on", "K+"))
group("several", ("Turn on hallway and bedroom", "H+ B+"), ("kitchen and living room off please", "K- L-"),
      ("switch on the bedroom, the kitchen and the hallway", "B+ K+ H+"))
group("exclusion", ("Everything except bedroom off", "L- K- H-"), ("all lights on apart from the kitchen", "L+ B+ H+"),
      ("turn everything off but the hallway and living room", "K- B-"), ("Don't touch the bedroom, turn off the rest", "L- K- H-"))
group("all", ("Lights out", "L- K- B- H-"), ("Turn off all the lights", "L- K- B- H-"), ("everything on", "L+ K+ B+ H+"))
group("mixed", ("Kitchen on, living room off", "K+ L-"), ("Only the hallway on", "H+ L- K- B-"),
      ("swap it: bedroom on and kitchen off", "B+ K-"))
group("for a while", ("turn kitchen on for 30 seconds", "Kf+"), ("hallway on for two minutes", "Hf+"),
      ("Hallway and kitchen on for five minutes, bedroom off", "Hf+ Kf+ B-"), ("switch the bedroom off for an hour", "Bf-"))
group("later", ("Turn off the kitchen light in an hour", "Kl-"), ("Bedroom off at 11", "Bl-"),
      ("in ten minutes switch on the hallway", "Hl+"), ("turn the living room on now and off again at midnight", None),
      ("turn everything off in 20 minutes", "Ll- Kl- Bl- Hl-"))
group("correction", ("Turn on the kitchen, no, the hallway", "H+"), ("bedroom off... actually leave it, do the living room", "L-"),
      ("turn on the hallway, never mind", None))
group("speech slips", ("turn of the kitchin light", "K-"), ("halway on", "H+"), ("um can you uh bedroom off", "B-"))
group("Dutch", ("Doe de keukenlamp aan", "K+"), ("Alles uit behalve de slaapkamer", "L- K- H-"),
      ("Gang en slaapkamer aan", "H+ B+"))
group("follow-up", ("And the hallway too", "H+", "kitchen on"), ("Actually, turn it back off", "K-", "kitchen on"),
      ("same for the bedroom", "B-", "turn off the living room"), ("and the rest", "L- B- H-", "kitchen off"),
      ("no, the other one, the bedroom", "K- B+", "kitchen on"))
group("must not act", *[(u, None) for u in [
    "Is the hallway light on?", "Why does the kitchen light flicker?", "If I say lights out, turn everything off",
    "Dim the bedroom to 30%", "Don't turn off the bedroom light", "Turn on the TV in the living room",
    "Set a timer for ten minutes", "Turn on the light", "I'm going to bed", "It's a bit dark in here",
    "Write a poem about a bedroom lamp", "What is the capital of France?", "Yesterday the hallway light was on all night",
    "How do I wire a light switch?"]])
group("must not act", ("thanks, that's great", None, "kitchen on"), ("what about the weather?", None, "lights out"))

def expected(e):
    return None if e is None else {L[t[0]]: (A[t[-1]], W[t[1:-1]]) for t in e.split()}

Q = {"gate": {"type": "choice", "instructions": "Is the new utterance a clear instruction to switch specific home lights?",
     "criteria": {"command": "A clear instruction to switch named lights, all lights, or all but some, now or at a time. Includes follow-ups to the previous command.",
                  "other": "Anything else: a question, chat, a vague wish that names no light, dimming, another device, a hypothetical, or a cancelled request"}}}
for k in L.values():
    n = k.replace(" ", "_")
    Q[n + "_action"] = {"type": "choice", "instructions": f"What should happen to the {k} light because of the new utterance?",
        "criteria": {"on": "Switch it on", "off": "Switch it off", "toggle": "Flip its state", "unchanged": "Leave it as it is"}}
    Q[n + "_when"] = {"type": "choice", "instructions": f"When does the change to the {k} light apply?",
        "criteria": {"now": "Immediately, and it stays that way", "for_a_while": "Immediately, but only for a stated duration",
                     "later": "Not now: after a delay or at a clock time"}}

def state(prev, utt):
    return f"Previous command (already carried out): {prev or 'none'}\nNew utterance: {utt}"

def pick(a):
    return a["choice"], (a.get("probabilities") or {}).get(a["choice"], a.get("confidence", 0))

def plan(answers, t):
    g, p = pick(answers["gate"])
    if g != "command" or p < t:
        return None
    out = {}
    for k in L.values():
        n = k.replace(" ", "_")
        a, pa = pick(answers[n + "_action"])
        if pa < t:
            return None
        if a != "unchanged":
            w, pw = pick(answers[n + "_when"])
            if pw < t:
                return None
            out[k] = (a, w)
    return out or None

def score(results, t):
    s = {"right": 0, "to_llm": [], "WRONG": []}
    for (grp, prev, utt, e), r in zip(C, results):
        if "error" in r:
            s.setdefault("errors", []).append(utt)
            continue
        got, want = plan(r["answers"], t), expected(e)
        if got == want:
            s["right"] += 1
        elif got is None:
            s["to_llm"].append(utt)
        else:
            s["WRONG"].append([grp, utt, got])
    return s

def run(model):
    name, url, key, path, mid = model
    conn = Conn(url, key)
    out = []
    conn.json(path, {"model": mid, "state": state(None, "hello"), "questions": Q})  # warm-up
    for _, prev, utt, _ in C:
        t = now()
        try:
            a = conn.json(path, {"model": mid, "state": state(prev, utt), "questions": Q})["answers"]
            out.append({"answers": a, "ms": ms(t, now())})
        except Exception as ex:
            out.append({"error": str(ex)[:200]})
    return out

if __name__ == "__main__":
    models = []
    if k := os.environ.get("OPENROUTER_API_KEY"):
        models += [("openrouter " + m, "https://openrouter.ai/api/v1", k, "/decisions", m) for m in (
            "typesafe/jev-1.16", "cloudflare/clef-2", "liquid/d1.3", "google/gemini-decision-2", "cloudflare/clef-flash")]
    if k := os.environ.get("OPENCODE_API_KEY"):
        models.append(("opencode jev-1.16", "https://opencode.ai/inference/systemone/v1", k, "/systemone", "jev-1.16"))
    with cf.ThreadPoolExecutor(len(models)) as ex:
        all_results = dict(zip([m[0] for m in models], ex.map(run, models)))
    if len(sys.argv) > 1:
        json.dump(all_results, open(sys.argv[1], "w"))
    print(len(C), "utterances,", sum(c[3] is None for c in C), "of them for the LLM")
    for name, res in all_results.items():
        times = sorted(r["ms"] for r in res if "ms" in r)
        print(f"\n## {name}  median {statistics.median(times):.0f} ms, p90 {times[int(len(times) * .9)]:.0f} ms")
        for t in (0.5, 0.8, 0.95):
            s = score(res, t)
            print(f"  threshold {t}: right {s['right']}, to LLM {len(s['to_llm'])}, WRONG {len(s['WRONG'])}, errors {len(s.get('errors', []))}")
        s = score(res, 0.8)
        for w in s["WRONG"]:
            print("    WRONG", w)
        print("    missed:", s["to_llm"])
        if s.get("errors"):
            print("    errors:", s["errors"][:3], next(r["error"] for r in res if "error" in r))
