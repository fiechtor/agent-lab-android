#!/usr/bin/env python3
"""Locked-phone end-to-end wake checks with fake /decisions and Home Assistant MCP servers.

Requires the installed probe with --wake-bench, dummy_provider.py, and the emulator.
"""
import array, json, os, pathlib, random, signal, subprocess, sys, tempfile, time, wave

ROOT = pathlib.Path(__file__).resolve().parents[2]
EMU = str(ROOT / "tools/emulator.sh")
PKG = "nl.fiechtor.probe"
RECEIVER = "nl.fiechtor.probe/nl.fiechtor.agent.WakeBenchReceiver"
DEVICE_DIR = "/sdcard/Android/data/%s/files/wake-bench" % PKG
RATE = 16000
A, B = "Samantha", "Daniel"
FAILS = []

def run(cmd, **kw):
    r = subprocess.run(cmd, capture_output=True, text=True, **kw)
    if r.returncode:
        raise RuntimeError("command failed %s\n%s\n%s" % (" ".join(cmd), r.stdout, r.stderr))
    return r.stdout

def adb(*args, timeout=60):
    return subprocess.run([EMU, "adb", *args], capture_output=True, text=True, timeout=timeout)

def adb_ok(*args):
    r = adb(*args)
    if r.returncode:
        raise RuntimeError("adb failed %s\n%s\n%s" % (" ".join(args), r.stdout, r.stderr))
    return r.stdout

def read_wav(path):
    with wave.open(str(path), "rb") as w:
        data = w.readframes(w.getnframes())
    a = array.array("h"); a.frombytes(data)
    if sys.byteorder != "little": a.byteswap()
    return list(a)

def write_wav(path, samples):
    a = array.array("h", (max(-32768, min(32767, int(round(x)))) for x in samples))
    if sys.byteorder != "little": a.byteswap()
    with wave.open(str(path), "wb") as w:
        w.setnchannels(1); w.setsampwidth(2); w.setframerate(RATE); w.writeframes(a.tobytes())

def silence(ms): return [0] * int(RATE * ms / 1000)

def tts(dir, voice, text, name, rate=None):
    aiff = dir / (name + ".aiff"); wav = dir / (name + ".wav")
    cmd = ["say", "-v", voice]
    if rate: cmd += ["-r", str(rate)]
    cmd += ["-o", str(aiff), text]
    run(cmd)
    run(["afconvert", "-f", "WAVE", "-d", "LEI16@16000", "-c", "1", str(aiff), str(wav)])
    aiff.unlink(missing_ok=True)
    return read_wav(wav)

def generate(dir):
    wake_a = tts(dir, A, "Hey house", "wake_a", 150)
    wake_b = tts(dir, B, "Hey house", "wake_b", 150)
    cmd_a = tts(dir, A, "turn on the kitchen light", "cmd_a")
    cmd_b = tts(dir, B, "turn on the kitchen light", "cmd_b")
    unrouted = tts(dir, A, "what is the weather", "weather")
    write_wav(dir / "one_breath_a.wav", silence(300) + wake_a + silence(80) + cmd_a + silence(1600))
    write_wav(dir / "one_breath_b.wav", silence(300) + wake_b + silence(80) + cmd_b + silence(1600))
    write_wav(dir / "unrouted_a.wav", silence(300) + wake_a + silence(80) + unrouted + silence(1600))
    for i, text in enumerate([
        "Agent Lab, this is my voice.",
        "Agent Lab, remember my voice.",
        "Agent Lab, verify my voice.",
    ], 1):
        write_wav(dir / ("enroll_a%d.wav" % i), tts(dir, A, text, "enroll_a%d" % i))
    return {
        "one_breath_a.wav", "one_breath_b.wav", "unrouted_a.wav",
        "enroll_a1.wav", "enroll_a2.wav", "enroll_a3.wav",
    }

def push(dir, names):
    adb_ok("shell", "mkdir", "-p", DEVICE_DIR)
    for name in sorted(names):
        r = adb("push", str(dir / name), DEVICE_DIR + "/" + name, timeout=60)
        if r.returncode: raise RuntimeError("push failed %s: %s" % (name, r.stderr))

def run_locked(job_name, out_name):
    adb("shell", "run-as", PKG, "rm", "-f", "files/" + out_name)
    r = adb("shell", "am", "broadcast", "-a", "nl.fiechtor.agent.WAKE_BENCH", "-n", RECEIVER,
            "--es", "mode", "locked", "--es", "job", job_name, "--es", "out", out_name, timeout=40)
    if r.returncode: raise RuntimeError("broadcast failed: %s %s" % (r.stdout, r.stderr))
    end = time.time() + 30
    while time.time() < end:
        got = adb("exec-out", "run-as", PKG, "cat", "files/" + out_name, timeout=20)
        if got.returncode == 0 and got.stdout.strip():
            try: return json.loads(got.stdout)
            except ValueError: pass
        time.sleep(0.25)
    raise RuntimeError("no result for locked job %s: %s" % (job_name, r.stdout))

def log_since(path, offset):
    try:
        with open(path, "r", errors="replace") as f:
            f.seek(offset)
            return f.read()
    except FileNotFoundError:
        return ""

def wait_log(path, offset, needle, timeout=18):
    end = time.time() + timeout
    while time.time() < end:
        text = log_since(path, offset)
        if needle in text: return text
        time.sleep(0.3)
    return log_since(path, offset)

def expect(cond, msg):
    print(("PASS " if cond else "FAIL ") + msg, flush=True)
    if not cond: FAILS.append(msg)

def top_activity():
    r = adb("shell", "dumpsys", "activity", "activities")
    lines = [ln.strip() for ln in r.stdout.splitlines()
             if ("ResumedActivity" in ln or "topResumedActivity" in ln) and "nl.fiechtor" in ln]
    return " | ".join(lines)

def lock_device():
    adb("shell", "input", "keyevent", "KEYCODE_SLEEP")
    time.sleep(1)
    adb("shell", "input", "keyevent", "KEYCODE_WAKEUP")
    time.sleep(1)
    r = adb("shell", "dumpsys", "window")
    lines = [ln.strip() for ln in r.stdout.splitlines() if "Keyguard" in ln or "keyguard" in ln or "mCurrentFocus" in ln]
    return " | ".join(lines[:4])

def unlock_device():
    adb("shell", "input", "keyevent", "KEYCODE_WAKEUP")
    time.sleep(0.5)
    adb("shell", "input", "swipe", "540", "2000", "540", "400", "250")
    time.sleep(0.8)
    adb("shell", "input", "text", "1234")
    time.sleep(0.3)
    adb("shell", "input", "keyevent", "ENTER")
    time.sleep(1.5)
    r = adb("shell", "dumpsys", "window")
    return not ("isKeyguardShowing=true" in r.stdout or "mShowingLockscreen=true" in r.stdout)

def main():
    dir = pathlib.Path(tempfile.mkdtemp(prefix="wake-locked-"))
    print("generated locked WAVs in", dir, flush=True)
    wavs = generate(dir)
    logpath = dir / "dummy.log"
    server = subprocess.Popen([sys.executable, str(ROOT / "tools/dummy_provider.py")],
                              stdout=open(logpath, "w"), stderr=subprocess.STDOUT, text=True)
    try:
        end = time.time() + 15
        while time.time() < end and "base URL" not in log_since(logpath, 0):
            time.sleep(0.2)
        if "base URL" not in log_since(logpath, 0):
            raise RuntimeError("dummy provider did not start: " + log_since(logpath, 0))
        print("dummy provider:", log_since(logpath, 0).strip().splitlines()[0], flush=True)

        adb_ok("shell", "pm", "grant", PKG, "android.permission.POST_NOTIFICATIONS")
        push(dir, wavs)
        # Clear any old PIN, set the bench PIN and lock the phone.
        adb("shell", "locksettings", "clear", "--old", "1234")
        r = adb("shell", "locksettings", "set-pin", "1234")
        if r.returncode: raise RuntimeError("set-pin failed: %s %s" % (r.stdout, r.stderr))
        adb("shell", "input", "keyevent", "KEYCODE_HOME")
        time.sleep(1)
        print("locked screen:", lock_device(), flush=True)

        before_files = adb("shell", "run-as", PKG, "find", "files/profiles", "-type", "f")

        cases = [
            {"name": "allow", "profileName": "WakeAllow", "grant": "allow",
             "wav": "one_breath_a.wav", "transcript": "hey house turn on the kitchen light",
             "enroll": ["enroll_a1.wav", "enroll_a2.wav", "enroll_a3.wav"],
             "expectSpeaker": "MATCH", "expectAction": True, "expectWarning": False},
            {"name": "ask", "profileName": "WakeAsk", "grant": "ask",
             "wav": "one_breath_a.wav", "transcript": "hey house turn on the kitchen light",
             "enroll": ["enroll_a1.wav", "enroll_a2.wav", "enroll_a3.wav"],
             "expectSpeaker": "MATCH", "expectAction": False, "expectWarning": False},
            {"name": "mismatch", "profileName": "WakeMismatch", "grant": "allow",
             "wav": "one_breath_b.wav", "transcript": "hey house turn on the kitchen light",
             "enroll": ["enroll_a1.wav", "enroll_a2.wav", "enroll_a3.wav"],
             "expectSpeaker": "MISMATCH", "expectAction": False, "expectWarning": False},
            {"name": "untrained", "profileName": "WakeUntrained", "grant": "allow",
             "wav": "one_breath_b.wav", "transcript": "hey house turn on the kitchen light",
             "enroll": [],
             "expectSpeaker": "NOT_TRAINED", "expectAction": True, "expectWarning": True},
            {"name": "unrouted", "profileName": "WakeUnrouted", "grant": "allow",
             "wav": "unrouted_a.wav", "transcript": "hey house what is the weather",
             "enroll": ["enroll_a1.wav", "enroll_a2.wav", "enroll_a3.wav"],
             "expectSpeaker": "MATCH", "expectAction": False, "expectWarning": False},
        ]
        results = {}
        for c in cases:
            job = {k: c[k] for k in ("profileName", "grant", "wav", "transcript")}
            job["enroll"] = c["enroll"]
            job_name = "locked-%s.json" % c["name"]
            out_name = "locked-result-%s.json" % c["name"]
            (dir / job_name).write_text(json.dumps(job))
            push(dir, {job_name})

            # Ensure the phone is still locked before each case.
            screen = adb("shell", "dumpsys", "window").stdout
            if "isKeyguardShowing=true" not in screen and "mShowingLockscreen=true" not in screen:
                print("relocking:", lock_device(), flush=True)

            offset = logpath.stat().st_size if logpath.exists() else 0
            adb("shell", "logcat", "-c")
            top_before = top_activity()
            result = run_locked(job_name, out_name)
            results[c["name"]] = result
            print("%s result: %s" % (c["name"], json.dumps(result)), flush=True)
            print("%s locked=%s speaker=%s matched=%s" % (c["name"], result.get("keyguardLocked"),
                  result.get("speaker"), result.get("matched")), flush=True)

            expect(result.get("keyguardLocked") is True, "%s ran with real keyguard locked" % c["name"])
            expect(result.get("matched") is True and result.get("speaker") == c["expectSpeaker"],
                   "%s speaker fact %s (real pipeline)" % (c["name"], c["expectSpeaker"]))

            if c["expectAction"]:
                text = wait_log(logpath, offset, "MCP CALL intent__HassTurnOn")
                time.sleep(1.0)
                text = log_since(logpath, offset)
                expect("DECISIONS" in text, "%s decisions endpoint called" % c["name"])
                expect("MCP CALL homeassistant__GetLiveContext" in text, "%s live context read" % c["name"])
                expect("MCP CALL intent__HassTurnOn" in text, "%s allowed Home Assistant action ran" % c["name"])
                expect("REQUEST /v1/chat/completions" not in text, "%s made no chat-completion request" % c["name"])
            elif c["name"] == "ask":
                text = wait_log(logpath, offset, "MCP CALL homeassistant__GetLiveContext")
                time.sleep(2.0)
                text = log_since(logpath, offset)
                expect("DECISIONS" in text, "ask decisions endpoint called")
                expect("MCP CALL homeassistant__GetLiveContext" in text, "ask live context read")
                expect("MCP CALL intent__HassTurnOn" not in text and "MCP CALL intent__HassTurnOff" not in text,
                       "ask action tool did not run")
                expect("REQUEST /v1/chat/completions" not in text, "ask made no chat-completion request")
            elif c["name"] == "mismatch":
                time.sleep(3.0)
                text = log_since(logpath, offset)
                expect("DECISIONS" not in text and "MCP CALL" not in text,
                       "mismatch made no decisions or MCP requests")
                expect("REQUEST /v1/chat/completions" not in text, "mismatch made no chat-completion request")
            elif c["name"] == "unrouted":
                text = wait_log(logpath, offset, "DECISIONS")
                time.sleep(2.5)
                before_unlock = log_since(logpath, offset)
                expect("DECISIONS" in before_unlock, "unrouted decisions endpoint called")
                expect("MCP CALL homeassistant__GetLiveContext" in before_unlock, "unrouted live context read")
                expect("MCP CALL intent__HassTurnOn" not in before_unlock,
                       "unrouted made no Home Assistant action call")
                expect("REQUEST /v1/chat/completions" not in before_unlock,
                       "unrouted made no chat-completion request while locked")
                unlocked = unlock_device()
                expect(unlocked, "phone unlocked with PIN 1234 for after-unlock check")
                time.sleep(3.0)
                after_unlock = log_since(logpath, offset)
                expect("REQUEST /v1/chat/completions" not in after_unlock,
                       "unrouted made no chat-completion request after unlock")
                # relock for the session-file and Activity checks
                lock_device()

            if c["expectWarning"]:
                notif = adb("shell", "dumpsys", "notification", "--noredact").stdout
                expect("Voice training is advised for wake commands while the phone is locked." in notif,
                       "untrained command posted the voice-training warning notice")
            logcat = adb("shell", "logcat", "-d", "-s", "ActivityTaskManager:I").stdout
            starts = [ln for ln in logcat.splitlines() if "nl.fiechtor.probe" in ln and "START u0" in ln]
            expect(not starts, "%s started no Activity (logcat starts=%s)" % (c["name"], starts[:1]))
            top_after = top_activity()
            expect("nl.fiechtor.probe" not in top_after,
                   "%s top resumed activity is not Agent Lab (%s)" % (c["name"], top_after or "none"))

        after_files = adb("shell", "run-as", PKG, "find", "files/profiles", "-type", "f")
        print("profile files before:", before_files.stdout.strip().replace("\n", ", "), flush=True)
        print("profile files after:", after_files.stdout.strip().replace("\n", ", "), flush=True)
        listed = adb("shell", "run-as", PKG, "sh", "-c",
                     "grep -R -l -E 'kitchen light|what is the weather|Turned on the kitchen|HassTurnOn' files/profiles 2>/dev/null || true")
        expect(not listed.stdout.strip(), "no restricted command text saved in profile/session files (%s)" % listed.stdout.strip())
        print("dummy server log:", logpath, flush=True)
        if FAILS:
            print("\nFAILURES (%d):" % len(FAILS))
            for f in FAILS: print(" -", f)
            sys.exit(1)
        print("\nALL LOCKED END-TO-END CASES PASSED")
    finally:
        try: server.terminate(); server.wait(timeout=5)
        except Exception: server.kill()

if __name__ == "__main__":
    main()
