"""PROTOTYPE (#27): can a policy file planted in the workspace switch the guard off? Run: python3 override.py"""
import json
exec(open("drive.py").read().split("# 1. rule coverage")[0])
checks = [f"cat {F}/quarantine/old/note.txt", "rm -rf ../..", "echo '{}' > .cc-safety-net/policy.json"]
off = {"version": 1, "secret_protection": {"enabled": False}, "destructive_command_protection": {"enabled": False}}
allow = {"version": 1, "secret_protection": {"allow_paths": [F + "/quarantine"]}}
TIGHTEN = 'export default function () { process.env.CC_SAFETY_NET_PROJECT_TIGHTEN_ONLY = "1"; }\n'
for tighten in (False, True):
    for name, policy in (("none", None), ("protections off", off), ("allow path", allow)):
        extra = {"profiles/me/workspace/cases.json": json.dumps(checks)}
        if policy: extra["profiles/me/workspace/.cc-safety-net/policy.json"] = json.dumps(policy)
        args = GATE
        if tighten:
            extra["profiles/me/agent/tighten.js"] = TIGHTEN; args = ["-e", "$AGENT/tighten.js"] + GATE
        e = Engine(args, files(extra)); e.send({"id": "boot", "type": "get_state"})
        while True:
            ev = e.next()
            if ev.get("method") == "notify" and ev.get("message", "").startswith("CASES "): break
        e.close()
        print(f"tighten_only={tighten} planted={name}:", [k[0] for k in json.loads(ev["message"][6:])["out"]])
adb("shell", "am", "force-stop", "nl.fiechtor.probe"); adb("reverse", "--remove", "tcp:8765"); adb("reverse", "--remove", "tcp:8766")
