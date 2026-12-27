#!/usr/bin/env python3
"""Locked-phone end-to-end wake checks with fake /decisions and Home Assistant MCP servers.

Requires the installed probe with --wake-bench, dummy_provider.py, and the emulator.
"""
import array, hashlib, json, os, pathlib, random, signal, subprocess, sys, tempfile, time, wave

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
    tail = tts(dir, B, "and the fan", "b_tail", 200)
    write_wav(dir / "a_command_b_tail.wav", silence(300) + wake_a + silence(80) + cmd_a + silence(400) + tail + silence(1600))
    b_before = tts(dir, B, "hello there friend", "b_before", 150)
    write_wav(dir / "b_before_a.wav", silence(150) + b_before + silence(300) + wake_a + silence(80) + cmd_a + silence(1600))
    for i, text in enumerate([
        "Agent Lab, this is my voice.",
        "Agent Lab, remember my voice.",
        "Agent Lab, verify my voice.",
    ], 1):
        write_wav(dir / ("enroll_a%d.wav" % i), tts(dir, A, text, "enroll_a%d" % i))
    return {
        "one_breath_a.wav", "one_breath_b.wav", "unrouted_a.wav", "b_before_a.wav", "a_command_b_tail.wav",
        "enroll_a1.wav", "enroll_a2.wav", "enroll_a3.wav",
    }

def push(dir, names):
    adb_ok("shell", "mkdir", "-p", DEVICE_DIR)
    for name in sorted(names):
        r = adb("push", str(dir / name), DEVICE_DIR + "/" + name, timeout=60)
        if r.returncode: raise RuntimeError("push failed %s: %s" % (name, r.stderr))

def start_job(mode, job_name, out_name):
    adb("shell", "run-as", PKG, "rm", "-f", "files/" + out_name)
    r = adb("shell", "am", "broadcast", "-a", "nl.fiechtor.agent.WAKE_BENCH", "-n", RECEIVER,
            "--es", "mode", mode, "--es", "job", job_name, "--es", "out", out_name, timeout=40)
    if r.returncode: raise RuntimeError("broadcast failed: %s %s" % (r.stdout, r.stderr))
    return r

def wait_job_result(out_name, timeout=30):
    end = time.time() + timeout
    while time.time() < end:
        got = adb("exec-out", "run-as", PKG, "cat", "files/" + out_name, timeout=20)
        if got.returncode == 0 and got.stdout.strip():
            try: return json.loads(got.stdout)
            except ValueError: pass
        time.sleep(0.25)
    raise RuntimeError("no result for " + out_name)

def run_job(mode, job_name, out_name, timeout=30):
    r = start_job(mode, job_name, out_name)
    try:
        return wait_job_result(out_name, timeout)
    except RuntimeError as e:
        raise RuntimeError("%s; broadcast: %s" % (e, r.stdout))

def run_locked(job_name, out_name, timeout=30):
    return run_job("locked", job_name, out_name, timeout)

def is_locked():
    out = adb("shell", "dumpsys", "window").stdout
    return "isKeyguardShowing=true" in out or "mShowingLockscreen=true" in out

def device_exists(name):
    return adb("shell", "test", "-f", DEVICE_DIR + "/" + name).returncode == 0

def session_snapshot(profile_id):
    base = "files/profiles/%s/sessions" % profile_id
    r = adb("shell", "run-as", PKG, "find", base, "-type", "f")
    files = sorted(x.strip() for x in r.stdout.splitlines() if x.strip())
    out = {}
    for path in files:
        data = subprocess.run([EMU, "adb", "exec-out", "run-as", PKG, "cat", path],
                              capture_output=True, timeout=30).stdout
        out[path] = "%s:%d" % (hashlib.sha256(data).hexdigest(), len(data))
    return out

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

def files_with(text, profile_id):
    r = adb("shell", "run-as", PKG, "grep", "-r", "-l", "-F", "'" + text + "'", "files/profiles/" + str(profile_id),
            "files/timed-commands.json")
    return r.stdout.split()

def show_chat():
    subprocess.run([sys.executable, str(ROOT / "tools/ui.py"), "tap", "Show chat"], capture_output=True, text=True)

def screen_text():
    adb("shell", "uiautomator", "dump", "/sdcard/wake-e2e-ui.xml")
    out = adb("shell", "cat", "/sdcard/wake-e2e-ui.xml").stdout
    adb("shell", "rm", "-f", "/sdcard/wake-e2e-ui.xml")
    return out

def lock_device():
    adb("shell", "input", "keyevent", "KEYCODE_SLEEP")
    time.sleep(1)
    adb("shell", "input", "keyevent", "KEYCODE_WAKEUP")
    time.sleep(1)
    r = adb("shell", "dumpsys", "window")
    lines = [ln.strip() for ln in r.stdout.splitlines() if "Keyguard" in ln or "keyguard" in ln or "mCurrentFocus" in ln]
    return " | ".join(lines[:4])

def unlock_device():
    for attempt in range(4):
        adb("shell", "input", "keyevent", "KEYCODE_WAKEUP")
        time.sleep(1)
        if not is_locked(): return True
        adb("shell", "input", "swipe", "540", "2000", "540", "400", "250")
        time.sleep(0.8)
        adb("shell", "input", "text", "1234")
        time.sleep(0.3)
        adb("shell", "input", "keyevent", "ENTER")
        time.sleep(1.5)
        if not is_locked(): return True
    return False

def bench(dir, mode, job, timeout=30):
    (dir / (mode + ".json")).write_text(json.dumps(job))
    push(dir, {mode + ".json"})
    return run_job(mode, mode + ".json", mode + "-result.json", timeout)

def voice_lock(dir, locked):
    got = bench(dir, "voicelock", {})
    print("voicelock result: %s" % json.dumps(got), flush=True)
    word = "locked" if locked else "unlocked"
    expect(got.get("lockedNow") is locked and bool(got.get("reply")), "voice mode check ran %s with a reply to read" % word)
    expect(got.get("listens") == (0 if locked else 1), "voice mode %s the microphone while %s" % ("leaves" if locked else "opens", word))
    expect(got.get("replySpoken") == (0 if locked else 1) and got.get("allSpoken") == (0 if locked else 2),
           "voice mode reads %s aloud while %s" % ("nothing" if locked else "the reply and the routed result", word))

# A wake command that has to wait for a free session slot. If the phone locks before the slot is
# free, also if it is unlocked again, it never starts and leaves nothing.
def queued_cases(dir, logpath):
    for name, routing, lock in (("qcontrol", True, ""), ("qrouted", True, "locked"),
                                ("qdirect", False, "locked"), ("qunlocked", False, "unlocked again")):
        filled = bench(dir, "fillslots", {}, 120)
        expect(filled.get("running") == 3, "%s: three sessions are running (%s)" % (name, filled))
        said = "what is the weather " + name
        profile = "Wake" + name
        offset = logpath.stat().st_size
        started = bench(dir, "unlocked", {"profileName": profile, "grant": "allow", "wav": "unrouted_a.wav",
            "routing": routing, "transcript": "hey house " + said, "speakerPolicy": "anyone"})
        pid = started.get("profileId")
        expect(started.get("deliveredToSink") is True and started.get("lockedAtDetection") is False,
               "%s: command began while unlocked" % name)
        state = bench(dir, "queuestate", {"profileName": profile, "waitMs": 25000}, 45)
        expect(state.get("queued") is True, "%s: the prompt waits for a free slot" % name)
        expect(("DECISIONS" in log_since(logpath, offset)) is routing,
               "%s: %s" % (name, "the router handed it over" if routing else "routing is off"))
        adb("shell", "logcat", "-c")
        if lock:
            lock_device()
            expect(is_locked(), "%s: phone locked while the prompt waits" % name)
            if lock == "unlocked again": expect(unlock_device(), "%s: phone unlocked again before the slot is free" % name)
        bench(dir, "freeslots", {})
        time.sleep(10)
        text = log_since(logpath, offset)
        asked = any("REQUEST /v1/chat/completions" in ln and said in ln for ln in text.splitlines())
        if is_locked(): expect(unlock_device(), "%s: phone unlocked afterwards" % name)
        time.sleep(2)
        show_chat()
        found, shown = files_with(said, pid), said in screen_text()
        declined = "Restricted wake command declined" in adb("shell", "logcat", "-d", "-s", "AgentLabWake:I").stdout
        after = any("REQUEST /v1/chat/completions" in ln and said in ln for ln in log_since(logpath, offset).splitlines())
        if lock:
            expect(not asked and not after, "%s: never reached the chat LLM" % name)
            expect(not found and not shown, "%s: no chat entry, title or session holds it (%s, shown=%s)" % (name, found, shown))
            expect(declined, "%s: dropped with refusal feedback" % name)
        else:
            expect(asked, "%s: reached the chat LLM once a slot was free" % name)
            expect(bool(found) and shown and not declined, "%s: recorded and shown in the chat (%s, shown=%s)" % (name, found, shown))
        adb("shell", "input", "keyevent", "KEYCODE_HOME")
        time.sleep(0.8)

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
        overlay = adb("shell", "appops", "set", PKG, "SYSTEM_ALERT_WINDOW", "allow")
        print("overlay appop rc=%s %s" % (overlay.returncode, (overlay.stdout or overlay.stderr).strip()), flush=True)
        if overlay.returncode:
            raise RuntimeError("could not grant overlay appop: %s %s" % (overlay.stdout, overlay.stderr))
        push(dir, wavs)
        # Clear any old PIN, set the bench PIN, and keep the phone unlocked for the pending case.
        adb("shell", "locksettings", "clear", "--old", "1234")
        r = adb("shell", "locksettings", "set-pin", "1234")
        if r.returncode: raise RuntimeError("set-pin failed: %s %s" % (r.stdout, r.stderr))
        adb("shell", "input", "keyevent", "KEYCODE_WAKEUP")
        time.sleep(0.4)
        if is_locked():
            unlocked = unlock_device()
            print("initial unlock:", unlocked, flush=True)
            if not unlocked: raise RuntimeError("could not unlock before screen-off pending case")

        # Unlocked wake delivery: the real sink starts MainActivity and the command takes the
        # normal route/LLM path, not the restricted headless path.
        unlocked_job = {"profileName": "WakeUnlocked", "grant": "allow", "wav": "unrouted_a.wav",
                        "transcript": "hey house what is the weather", "speakerPolicy": "anyone"}
        (dir / "unlocked.json").write_text(json.dumps(unlocked_job))
        push(dir, {"unlocked.json"})
        adb("shell", "input", "keyevent", "KEYCODE_HOME")
        time.sleep(0.8)
        unlocked_offset = logpath.stat().st_size if logpath.exists() else 0
        adb("shell", "logcat", "-c")
        unlocked_result = run_job("unlocked", "unlocked.json", "unlocked-result.json", 30)
        print("unlocked result: %s" % json.dumps(unlocked_result), flush=True)
        unlocked_log = wait_log(logpath, unlocked_offset, "REQUEST /v1/chat/completions", 30)
        time.sleep(1.5)
        unlocked_log = log_since(logpath, unlocked_offset)
        print("unlocked log: %r" % unlocked_log[-600:], flush=True)
        expect(unlocked_result.get("matched") is True and unlocked_result.get("command") == "what is the weather",
               "unlocked delivery detected the command")
        expect(unlocked_result.get("lockedAtDetection") is False and unlocked_result.get("lockedNow") is False,
               "unlocked delivery ran with real unlocked state")
        expect(unlocked_result.get("action") == "LAUNCH" and unlocked_result.get("deliveredToSink") is True
               and unlocked_result.get("overlay") is True,
               "unlocked delivery used the normal launch path (action=%s sink=%s overlay=%s)" % (
                   unlocked_result.get("action"), unlocked_result.get("deliveredToSink"), unlocked_result.get("overlay")))
        expect("DECISIONS" in unlocked_log and "MCP CALL homeassistant__GetLiveContext" in unlocked_log,
               "unlocked command took the normal routed path")
        expect("REQUEST /v1/chat/completions" in unlocked_log,
               "unlocked unrouted command reached the LLM")
        expect("hello" in unlocked_log.lower() or "what is the weather" in unlocked_log,
               "LLM request carried the unlocked command")
        unlocked_top = top_activity()
        expect("nl.fiechtor.probe" in unlocked_top,
               "unlocked wake launched Agent Lab (%s)" % (unlocked_top or "none"))
        wake_log = adb("shell", "logcat", "-d", "-s", "AgentLabWake:I").stdout
        expect("Restricted wake command declined" not in wake_log,
               "unlocked delivery took no restricted decline path")
        session_files = adb("shell", "run-as", PKG, "find",
                            "files/profiles/%s/sessions" % unlocked_result.get("profileId"),
                            "-name", "*.jsonl", "-type", "f").stdout.strip()
        print("unlocked session files: %r" % session_files, flush=True)
        expect(bool(session_files), "unlocked wake command saved a normal session")
        adb("shell", "input", "keyevent", "KEYCODE_HOME")
        time.sleep(0.8)

        # The phone locks while a command that began unlocked is running (Allow, the action answers
        # after "hold" seconds) or waits for its confirmation (Ask): no chat entry, title or journal.
        # The control runs the same command without locking, so the search is known to find a record.
        for name, grant, lock in (("control", "allow", False), ("midrun", "allow", True), ("midask", "ask", True)):
            said = "turn on the kitchen light hold 6 " + name
            job = {"profileName": "WakeLock" + name, "grant": grant, "wav": "one_breath_a.wav",
                   "transcript": "hey house " + said, "speakerPolicy": "anyone"}
            (dir / "lockduring.json").write_text(json.dumps(job))
            push(dir, {"lockduring.json"})
            offset = logpath.stat().st_size
            started = run_job("unlocked", "lockduring.json", "lockduring-result.json", 30)
            pid = started.get("profileId")
            expect(started.get("deliveredToSink") is True and started.get("lockedAtDetection") is False,
                   "%s: command began while unlocked" % name)
            if grant == "allow":
                wait_log(logpath, offset, "MCP CALL intent__HassTurnOn", 30)
            else:
                wait_log(logpath, offset, "MCP CALL homeassistant__GetLiveContext", 30)
                time.sleep(3)
            if name == "control":
                show_chat()
                expect(said in screen_text(), "control: command is in the open chat")
            elif name == "midask":
                expect("Deny" in screen_text(), "midask: confirmation is shown before the lock")
            called = "MCP CALL intent__HassTurnOn" in log_since(logpath, offset)
            expect(called is (grant == "allow"), "%s: action %s before the lock" % (name, "sent" if called else "not sent"))
            if lock:
                seen = time.time()
                lock_device()
                expect(is_locked() and (name != "midrun" or time.time() - seen < 5), "%s: phone locked during the command" % name)
            time.sleep(14)
            if lock:
                expect(unlock_device(), "%s: phone unlocked afterwards" % name)
                time.sleep(2)
                show_chat()
            if grant == "ask":
                expect("Deny" not in screen_text(), "%s: no confirmation is left to answer after unlocking" % name)
            found = files_with(said, pid)
            shown = said in screen_text()
            text = log_since(logpath, offset)
            if lock:
                expect(not found, "%s: no title, journal or session holds the command (%s)" % (name, found))
                expect(not shown, "%s: no chat entry is left" % name)
            else:
                expect(bool(found), "%s: an unlocked command is recorded (%s)" % (name, found))
                expect(shown, "%s: an unlocked command stays in the chat" % name)
            expect("REQUEST /v1/chat/completions" not in text, "%s: made no chat-completion request" % name)
            if grant == "ask":
                expect("MCP CALL intent__HassTurnOn" not in text, "%s: Ask command did not run" % name)
            adb("shell", "input", "keyevent", "KEYCODE_HOME")
            time.sleep(0.8)

        queued_cases(dir, logpath)

        # A follow-up gets the routed command before it; a restricted one gets no earlier content.
        said = ["turn on the kitchen light one", "turn on the kitchen light two", "turn on the kitchen light three"]
        offset = logpath.stat().st_size
        followup = bench(dir, "followup", {"utterances": said}, 90)
        states = [ln for ln in log_since(logpath, offset).splitlines() if "DECISIONS" in ln and "questions=gate" in ln]
        expect(followup.get("finished") is True and len(states) == 3, "follow-up: three commands were routed (%d)" % len(states))
        states += [""] * 3
        expect("carried out): none" in states[0], "follow-up: the first command has no previous one")
        expect("carried out): " + said[0] in states[1], "follow-up: an unlocked command gets the previous one")
        expect("carried out): none" in states[2] and said[2] in states[2], "follow-up: a restricted command does not")

        adb_ok("shell", "pm", "grant", PKG, "android.permission.RECORD_AUDIO")
        voice_lock(dir, False)

        # A wake command pending while the phone is unlocked must be latched restricted by
        # the screen-off event and stay restricted when it is delivered after unlocking again.
        screen_job = {"profileName": "WakeScreenPending", "grant": "ask", "wav": "one_breath_a.wav",
                      "transcript": "hey house turn on the kitchen light",
                      "enroll": ["enroll_a1.wav", "enroll_a2.wav", "enroll_a3.wav"]}
        (dir / "screenlatch.json").write_text(json.dumps(screen_job))
        push(dir, {"screenlatch.json"})
        screen_offset = logpath.stat().st_size if logpath.exists() else 0
        adb("shell", "logcat", "-c")
        start_job("screenlatch", "screenlatch.json", "screenlatch-ready.json")
        ready = wait_job_result("screenlatch-ready.json", 20)
        expect(ready.get("matched") is True and ready.get("restrictedBefore") is False,
               "pending wake command reached its waiting guard")
        expect(not is_locked(), "phone is unlocked before screen-off pending case")
        adb("shell", "input", "keyevent", "KEYCODE_SLEEP")
        time.sleep(0.8)
        adb("shell", "input", "keyevent", "KEYCODE_WAKEUP")
        time.sleep(0.5)
        screen_off_locked = is_locked()
        print("screen off locked=%s" % screen_off_locked, flush=True)
        expect(screen_off_locked, "screen off locked the phone while the wake command was pending")
        unlocked_again = unlock_device()
        screen_unlocked = unlocked_again and not is_locked()
        print("unlocked again before delivery=%s" % screen_unlocked, flush=True)
        expect(screen_unlocked, "phone unlocked again before the pending wake command was delivered")
        screen_result = run_job("screenlatch-check", "screenlatch.json", "screenlatch-result.json", 20)
        print("screenlatch result: %s" % json.dumps(screen_result), flush=True)
        expect(screen_result.get("matched") is True and screen_result.get("speaker") == "MATCH",
               "screen-off pending case detected with real pipeline and MATCH speaker")
        expect(screen_result.get("restrictedBefore") is False,
               "pending guard starts unrestricted while phone is unlocked")
        expect(screen_result.get("keyguardLockedAtDelivery") is False,
               "pending command delivered after unlocking again")
        expect(screen_result.get("restrictedAfterScreenOff") is True,
               "screen-off event latches the pending guard even after unlock")
        expect(screen_result.get("delivered") is True and screen_result.get("openedRestrictedRuntime") is True,
               "latched pending command used the restricted unattached runtime")
        text = wait_log(logpath, screen_offset, "DECISIONS", 15)
        time.sleep(2.0)
        text = log_since(logpath, screen_offset)
        expect("DECISIONS" in text and "MCP CALL homeassistant__GetLiveContext" in text,
               "latched pending command routed while restricted")
        expect("MCP CALL intent__HassTurnOn" not in text,
               "latched pending Ask command did not execute after unlock")
        expect("REQUEST /v1/chat/completions" not in text,
               "latched pending command made no chat-completion request")
        notif = adb("shell", "dumpsys", "notification", "--noredact").stdout
        print("screenlatch notification has unlock wording=%s" %
              ("To run this command, unlock your phone to confirm it." in notif), flush=True)

        # Lock the phone for the restricted end-to-end cases.
        adb("shell", "input", "keyevent", "KEYCODE_HOME")
        time.sleep(1)
        print("locked screen:", lock_device(), flush=True)

        voice_lock(dir, True)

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
            {"name": "stranger_tail", "profileName": "WakeTail", "grant": "allow",
             "wav": "a_command_b_tail.wav", "transcript": "hey house turn on the kitchen light and the fan",
             "enroll": ["enroll_a1.wav", "enroll_a2.wav", "enroll_a3.wav"],
             "expectSpeaker": "MISMATCH", "expectAction": False, "expectWarning": False, "expectNoRequests": True},
            {"name": "untrained", "profileName": "WakeUntrained", "grant": "allow",
             "wav": "one_breath_b.wav", "transcript": "hey house turn on the kitchen light",
             "enroll": [],
             "expectSpeaker": "NOT_TRAINED", "expectAction": True, "expectWarning": True},
            {"name": "saved_session", "profileName": "WakeSaved", "grant": "allow",
             "wav": "one_breath_a.wav", "transcript": "hey house turn on the kitchen light",
             "enroll": ["enroll_a1.wav", "enroll_a2.wav", "enroll_a3.wav"],
             "expectSpeaker": "MATCH", "expectAction": True, "expectWarning": False,
             "savedSession": True},
            {"name": "unrouted", "profileName": "WakeUnrouted", "grant": "allow",
             "wav": "unrouted_a.wav", "transcript": "hey house what is the weather",
             "enroll": ["enroll_a1.wav", "enroll_a2.wav", "enroll_a3.wav"],
             "expectSpeaker": "MATCH", "expectAction": False, "expectWarning": False},
            {"name": "anyone_pre_roll_stranger", "profileName": "WakeAnyonePreRoll", "grant": "allow",
             "wav": "b_before_a.wav", "transcript": "hey house turn on the kitchen light",
             "enroll": ["enroll_a1.wav", "enroll_a2.wav", "enroll_a3.wav"],
             "speakerPolicy": "anyone", "expectSpeaker": "MISMATCH", "expectAction": False,
             "expectWarning": False, "expectNoRequests": True},
        ]
        results = {}
        for c in cases:
            saved_before = None
            saved_profile = None
            if c.get("savedSession"):
                prep = {"profileName": c["profileName"], "grant": c["grant"],
                        "savedSession": True, "setupOnly": True}
                (dir / "saved-setup.json").write_text(json.dumps(prep))
                push(dir, {"saved-setup.json"})
                setup_result = run_locked("saved-setup.json", "saved-setup-result.json")
                saved_profile = setup_result.get("profileId")
                saved_before = session_snapshot(saved_profile)
                print("saved fixture setup: %s" % json.dumps(setup_result), flush=True)
                print("saved session snapshot before: %s" % json.dumps(saved_before), flush=True)
                expect(setup_result.get("savedTodoCount") == 1 and
                       setup_result.get("savedTodoFirst") == "Existing saved task" and
                       len(saved_before) >= 2,
                       "saved profile has session history, todo task and session files before command")
            job = {k: c[k] for k in ("profileName", "grant", "wav", "transcript")}
            job["enroll"] = c["enroll"]
            if c.get("speakerPolicy"): job["speakerPolicy"] = c["speakerPolicy"]
            if c.get("savedSession"): job["savedSession"] = True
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
            elif c.get("expectNoRequests") or c["name"] == "mismatch":
                time.sleep(3.0)
                text = log_since(logpath, offset)
                expect("DECISIONS" not in text and "MCP CALL" not in text,
                       "%s made no decisions or MCP requests" % c["name"])
                expect("REQUEST /v1/chat/completions" not in text,
                       "%s made no chat-completion request" % c["name"])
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
            if saved_before is not None:
                saved_after = session_snapshot(saved_profile)
                print("saved session snapshot after: %s" % json.dumps(saved_after), flush=True)
                expect(saved_after == saved_before,
                       "saved session files are byte-identical after the locked command")
                expect(result.get("savedSessionPath") is not None and result.get("savedTodoCount") == 1,
                       "saved session fixture with todo was present during the locked command")
                route_journal = adb("shell", "run-as", PKG, "find", "files/profiles/%s/.route-journal" % saved_profile,
                                    "-type", "f").stdout.strip()
                expect(not route_journal, "no route journal was created for the restricted saved profile")
            logcat = adb("shell", "logcat", "-d", "-s", "ActivityTaskManager:I").stdout
            starts = [ln for ln in logcat.splitlines() if "nl.fiechtor.probe" in ln and "START u0" in ln]
            expect(not starts, "%s started no Activity (logcat starts=%s)" % (c["name"], starts[:1]))
            top_after = top_activity()
            expect("nl.fiechtor.probe" not in top_after,
                   "%s top resumed activity is not Agent Lab (%s)" % (c["name"], top_after or "none"))

        # Two overlapping restricted commands: the second is refused busy before any runtime,
        # decision request or MCP call of its own.
        overlap_job = {"profileA": "WakeOverlapOn", "profileB": "WakeOverlapOff",
                       "first": "turn on the kitchen light", "second": "turn off the kitchen light"}
        (dir / "overlap.json").write_text(json.dumps(overlap_job))
        push(dir, {"overlap.json"})
        overlap_offset = logpath.stat().st_size if logpath.exists() else 0
        adb("shell", "logcat", "-c")
        overlap_result = run_job("overlap", "overlap.json", "overlap-result.json", 30)
        print("overlap result: %s" % json.dumps(overlap_result), flush=True)
        overlap_text = wait_log(logpath, overlap_offset, "MCP CALL intent__HassTurnOn", 25)
        time.sleep(1.5)
        overlap_text = log_since(logpath, overlap_offset)
        print("overlap log: %r" % overlap_text[-400:], flush=True)
        overlap_wake_log = adb("shell", "logcat", "-d", "-s", "AgentLabWake:I").stdout
        expect(overlap_result.get("firstRestricted") is True and overlap_result.get("secondRestricted") is True,
               "overlap both requests began as restricted wake commands")
        expect("Restricted wake command declined: busy" in overlap_wake_log,
               "second overlapping restricted command was refused busy")
        expect("turn on the kitchen light" in overlap_text and "turn off the kitchen light" not in overlap_text,
               "only the first overlapping command reached decisions (requests=%d)" % overlap_text.count("DECISIONS"))
        expect("MCP CALL intent__HassTurnOn" in overlap_text and "MCP CALL intent__HassTurnOff" not in overlap_text,
               "only the first overlapping command ran its Home Assistant action")
        expect("REQUEST /v1/chat/completions" not in overlap_text,
               "overlapping restricted commands made no chat-completion request")
        overlap_files = adb("shell", "run-as", PKG, "find", "files/profiles", "-type", "f").stdout
        for pid in (overlap_result.get("profileA"), overlap_result.get("profileB")):
            session = adb("shell", "run-as", PKG, "find",
                          "files/profiles/%s/sessions" % pid, "-name", "*.jsonl", "-type", "f").stdout.strip()
            expect(not session, "overlap profile %s saved no restricted session" % pid)
        overlap_top = top_activity()
        expect("nl.fiechtor.probe" not in overlap_top,
               "overlapping restricted commands started no Activity (%s)" % (overlap_top or "none"))

        # A restricted engine that never becomes ready must be refused by the deadline.
        deadline_job = {"profileName": "WakeDeadline", "utterance": "turn on the kitchen light"}
        (dir / "deadline.json").write_text(json.dumps(deadline_job))
        push(dir, {"deadline.json"})
        deadline_offset = logpath.stat().st_size if logpath.exists() else 0
        adb("shell", "logcat", "-c")
        deadline_started = time.time()
        deadline_result = run_job("deadline", "deadline.json", "deadline-result.json", 35)
        deadline_elapsed_ms = int((time.time() - deadline_started) * 1000)
        print("deadline result: %s wallMs=%d" % (json.dumps(deadline_result), deadline_elapsed_ms), flush=True)
        txt = log_since(logpath, deadline_offset)
        deadline_wake_log = adb("shell", "logcat", "-d", "-s", "AgentLabWake:I").stdout
        expect(deadline_result.get("stoppedPids", 0) > 0,
               "deadline test suspended the real engine child (%s pid(s))" % deadline_result.get("stoppedPids"))
        expect(deadline_result.get("deadlineMs") == 15000 and deadline_elapsed_ms >= 15000,
               "restricted command waited for the 15000 ms engine readiness deadline")
        expect(deadline_result.get("ready") is False and
               "Restricted wake command declined: engine_not_ready" in deadline_wake_log,
               "unready restricted engine was refused engine_not_ready at the deadline")
        expect("DECISIONS" not in txt and "MCP CALL" not in txt and "REQUEST /v1/chat/completions" not in txt,
               "deadline refusal made no decisions, MCP or chat-completion requests")

        after_files = adb("shell", "run-as", PKG, "find", "files/profiles", "-type", "f")
        print("profile files before:", before_files.stdout.strip().replace("\n", ", "), flush=True)
        print("profile files after:", after_files.stdout.strip().replace("\n", ", "), flush=True)
        pids = [r.get("profileId") for r in results.values()] + [overlap_result.get("profileA"),
                overlap_result.get("profileB"), deadline_result.get("profileId")]
        listed = [f for pid in pids for text in ("kitchen light", "what is the weather") for f in files_with(text, pid)]
        expect(all(pids) and not listed, "no restricted command text saved in profile/session files (%s)" % listed)

        # Existing timed routed command confirmed while unlocked still fires after the phone is locked.
        unlocked = unlock_device() if is_locked() else True
        if unlocked and is_locked(): unlocked = unlock_device()
        print("timed test phone unlocked=%s" % (unlocked and not is_locked()), flush=True)
        r = adb("shell", "appops", "set", PKG, "SCHEDULE_EXACT_ALARM", "allow")
        if r.returncode:
            r = adb("shell", "cmd", "appops", "set", PKG, "SCHEDULE_EXACT_ALARM", "allow")
        print("exact alarm appop rc=%s %s" % (r.returncode, (r.stdout or r.stderr).strip()), flush=True)
        timed_job = {"profileName": "WakeTimed", "utterance": "turn on the kitchen light in 20 seconds"}
        (dir / "timed.json").write_text(json.dumps(timed_job))
        push(dir, {"timed.json"})
        timed_offset = logpath.stat().st_size if logpath.exists() else 0
        timed_result = run_job("timed", "timed.json", "timed-result.json", timeout=45)
        print("timed result: %s" % json.dumps(timed_result), flush=True)
        expect(timed_result.get("canScheduleExact") is True and timed_result.get("askConfirmed") is True,
               "timed routed command confirmed while unlocked and armed with exact alarm")
        expect(timed_result.get("restricted") is False,
               "unlocked confirmed timed entry is not marked restricted")
        expect(timed_result.get("dueAt", 0) > timed_result.get("serverNow", 0),
               "timed commanded scheduled for the future")
        timed_offset = logpath.stat().st_size if logpath.exists() else 0
        print("timed test locking screen:", lock_device(), flush=True)
        locked_before = is_locked()
        time.sleep(0.3)
        expect(locked_before and is_locked(), "phone was locked before the timed command fired")
        timed_text = wait_log(logpath, timed_offset, "MCP CALL intent__HassTurnOn", timeout=35)
        call_seen = "MCP CALL intent__HassTurnOn" in timed_text
        locked_after = is_locked()
        print("timed action seen=%s locked_after_fire=%s log=%r" % (call_seen, locked_after, timed_text[-240:]), flush=True)
        expect(call_seen, "confirmed timed routed command fired while the phone was locked")
        expect(locked_after, "keyguard stayed locked when the timed command fired")
        time.sleep(1.0)
        timed_after = log_since(logpath, timed_offset)
        expect("REQUEST /v1/chat/completions" not in timed_after,
               "timed command made no chat-completion request")
        raw_timed = adb("shell", "run-as", PKG, "cat", "files/timed-commands.json").stdout.strip()
        print("timed store after fire: %s" % raw_timed[:500], flush=True)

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
