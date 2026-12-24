#!/usr/bin/env python3
"""PROTOTYPE, throwaway (#71): numbered labels, areas and a voice satellite's room, one decision model."""
import os, sys
from bench import Conn, now, ms
from suite import pick

# label -> area, as in Home Assistant
LIGHTS = {"kitchen 1": "living room", "kitchen 2": "living room", "living": "living room", "dining table": "living room",
          "bedroom": "bedroom", "hallway": "hallway"}
ROOM = ["kitchen 1", "kitchen 2", "living", "dining table"]
CASES = [("lights off", "living room", ROOM, "off"), ("turn off kitchen", "living room", ROOM[:2], "off"),
         ("turn off the kitchen lights", "living room", ROOM[:2], "off"), ("kitchen off", "bedroom", ROOM[:2], "off"),
         ("turn off kitchen 2", "living room", ["kitchen 2"], "off"), ("dining table on", "living room", ["dining table"], "on"),
         ("turn off the living room", "bedroom", ROOM, "off"), ("turn off living", "living room", None, "off"),
         ("lights off", "bedroom", ["bedroom"], "off"), ("everything off except the dining table", "living room", None, "off"),
         ("all lights off in the whole house", "living room", list(LIGHTS), "off"),
         ("lights off but keep the kitchen on", "living room", ["living", "dining table"], "off"),
         ("movie time, lights off", "living room", ROOM, "off")]

Q = {"gate": {"type": "choice", "instructions": "Is the new utterance a clear instruction to switch home lights?",
     "criteria": {"command": "A clear instruction to switch lights on or off, by name, by room, or just 'lights', which means the room it is spoken in.",
                  "other": "Anything else"}}}
for name, area in LIGHTS.items():
    Q[name.replace(" ", "_")] = {"type": "choice", "instructions": f"What should happen to the light labelled '{name}', in the {area} area?",
        "criteria": {"on": "Switch it on", "off": "Switch it off", "unchanged": "Leave it as it is"}}

conn = Conn("https://openrouter.ai/api/v1", os.environ["OPENROUTER_API_KEY"])
model = sys.argv[1] if len(sys.argv) > 1 else "google/gemini-decision-2"
for utt, room, want, action in CASES:
    state = ("Lights and their areas: " + "; ".join(f"'{n}' in {a}" for n, a in LIGHTS.items())
             + f"\nSpoken to the voice satellite in: {room}\nNew utterance: {utt}")
    t = now()
    a = conn.json("/decisions", {"model": model, "state": state, "questions": Q})["answers"]
    took = ms(t, now())
    gate = pick(a["gate"])
    got = {n: pick(a[n.replace(" ", "_")]) for n in LIGHTS}
    changed = {n: v for n, v in got.items() if v[0] != "unchanged"}
    low = min([gate[1]] + [v[1] for v in got.values()])
    print(f"{utt!r} (in {room}) {took:.0f} ms, gate {gate[0]}, lowest confidence {low:.2f}")
    print("    ->", ", ".join(f"{n} {v[0]} {v[1]:.2f}" for n, v in changed.items()) or "nothing")
    if want is not None:
        ok = set(changed) == set(want) and all(v[0] == action for v in changed.values()) and gate[0] == "command"
        print("   ", ("as expected" if low >= 0.8 else "right, but under 0.8 -> LLM") if ok else "DIFFERENT, expected " + ", ".join(want))
