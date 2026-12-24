#!/usr/bin/env python3
"""Drive the emulator screen by the text on it. All adb goes through tools/emulator.sh, which refuses real devices."""
import html, pathlib, re, shlex, subprocess, sys, time

EMULATOR = str(pathlib.Path(__file__).resolve().parent / "emulator.sh")
USAGE = """usage: tools/ui.py show
       tools/ui.py tap <label> [exact] [index] | tapxy <x> <y>
       tools/ui.py wait <label> [seconds]
       tools/ui.py text <string> | clear | key <KEYCODE>...
       tools/ui.py swipe up|down | shot <file.png>
A label matches a node's text or content description, case-insensitively unless 'exact'."""

def adb(*args, binary=False):
    r = subprocess.run([EMULATOR, "adb", *args], capture_output=True, timeout=60)
    if r.returncode:
        sys.exit(r.stderr.decode(errors="replace").strip() or "adb failed: " + " ".join(args))
    return r.stdout if binary else r.stdout.decode(errors="replace")

def nodes():
    # uiautomator fails now and then while the screen is animating.
    for _ in range(5):
        if "dumped" in adb("shell", "uiautomator dump /sdcard/ui.xml 2>&1 || true").lower():
            break
        time.sleep(1)
    else:
        sys.exit("uiautomator could not dump the screen")
    out = []
    for tag in re.findall(r"<node[^>]*>", adb("exec-out", "cat", "/sdcard/ui.xml")):
        attr = dict(re.findall(r'([\w-]+)="([^"]*)"', tag))
        x1, y1, x2, y2 = map(int, re.findall(r"\d+", attr["bounds"]))
        out.append({"text": html.unescape(attr.get("text", "")), "desc": html.unescape(attr.get("content-desc", "")),
                    "x": (x1 + x2) // 2, "y": (y1 + y2) // 2, "checked": attr.get("checked") == "true",
                    "checkable": attr.get("checkable") == "true"})
    return out

def find(label, exact=False):
    found = []
    for n in nodes():
        t = n["text"] or n["desc"]
        if (t == label) if exact else (label.lower() in t.lower()):
            found.append(n)
    return found

def tapxy(x, y):
    adb("shell", "input", "tap", str(x), str(y))
    time.sleep(0.8)

def main(cmd="show", *args):
    if cmd == "show":
        for n in nodes():
            if n["text"] or n["desc"] or n["checkable"]:
                state = (" [on]" if n["checked"] else " [off]") if n["checkable"] else ""
                print(repr(n["text"] or n["desc"]), n["x"], n["y"], state)
    elif cmd == "tap" and args:
        exact = "exact" in args[1:]
        index = next((int(a) for a in args[1:] if a.isdigit()), 0)
        found = find(args[0], exact)
        if len(found) <= index:
            sys.exit("not found: %r (matches=%d); swipe up if it is below the fold" % (args[0], len(found)))
        n = found[index]
        print("tap", repr(n["text"] or n["desc"]), n["x"], n["y"], "(%d matches)" % len(found))
        tapxy(n["x"], n["y"])
    elif cmd == "tapxy" and len(args) == 2:
        tapxy(*args)
    elif cmd == "wait" and args:
        end = time.time() + float(args[1] if len(args) > 1 else 30)
        while not find(args[0]):
            if time.time() > end:
                sys.exit("timed out waiting for %r" % args[0])
            time.sleep(1)
        print("seen", args[0])
    elif cmd == "text" and len(args) == 1:
        # `input text` reads %s as a space; the device shell parses the rest, so quote it.
        adb("shell", "input", "text", shlex.quote(args[0].replace(" ", "%s")))
    elif cmd == "clear":
        adb("shell", "input", "keyevent", "KEYCODE_MOVE_END", *["KEYCODE_DEL"] * 80)
    elif cmd == "key" and args:
        adb("shell", "input", "keyevent", *args)
    elif cmd == "swipe" and args and args[0] in ("up", "down"):
        w, h = map(int, re.findall(r"(\d+)x(\d+)", adb("shell", "wm", "size"))[-1])
        a, b = (0.7, 0.3) if args[0] == "up" else (0.3, 0.7)
        adb("shell", "input", "swipe", str(w // 2), str(int(h * a)), str(w // 2), str(int(h * b)), "300")
        time.sleep(0.8)
    elif cmd == "shot" and len(args) == 1:
        pathlib.Path(args[0]).write_bytes(adb("exec-out", "screencap", "-p", binary=True))
        print(args[0])
    else:
        sys.exit(USAGE)

if __name__ == "__main__":
    main(*sys.argv[1:])
