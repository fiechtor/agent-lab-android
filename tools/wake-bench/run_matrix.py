#!/usr/bin/env python3
"""Generate WAV corpus with say/afconvert, push it to the probe and run the wake matrix.

The WAV files are generated in a temporary directory and never committed. The installed
probe app must include the --wake-bench harness (tools/probe.sh --wake-bench <ref>).
"""
import array, json, math, os, pathlib, random, shutil, subprocess, sys, tempfile, time, wave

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
        assert w.getnchannels() == 1 and w.getframerate() == RATE and w.getsampwidth() == 2, path
        data = w.readframes(w.getnframes())
    a = array.array("h")
    a.frombytes(data)
    if sys.byteorder != "little":
        a.byteswap()
    return list(a)

def write_wav(path, samples):
    vals = array.array("h", (max(-32768, min(32767, int(round(x)))) for x in samples))
    if sys.byteorder != "little":
        vals.byteswap()
    with wave.open(str(path), "wb") as w:
        w.setnchannels(1); w.setsampwidth(2); w.setframerate(RATE)
        w.writeframes(vals.tobytes())

def silence(ms):
    return [0] * int(RATE * ms / 1000)

def noise(n, amp, seed=7):
    rnd = random.Random(seed)
    return [rnd.randint(-amp, amp) for _ in range(n)]

def add_noise(samples, amp, seed=7):
    n = noise(len(samples), amp, seed)
    return [max(-32768, min(32767, s + x)) for s, x in zip(samples, n)]

def scale(samples, factor):
    return [max(-32768, min(32767, int(round(s * factor)))) for s in samples]

def active_ms(samples):
    frame = RATE // 50
    active = []
    for off in range(0, len(samples), frame):
        chunk = samples[off:off + frame]
        if not chunk: continue
        rms = math.sqrt(sum((x / 32768.0) ** 2 for x in chunk) / len(chunk))
        active.append(rms >= 0.002)
    if not any(active): return 0
    first = next(i for i, on in enumerate(active) if on)
    last = len(active) - 1 - next(i for i, on in enumerate(reversed(active)) if on)
    return (last - first + 1) * 20

def peak_rms(samples):
    frame = RATE // 50
    peak = 0.0
    for off in range(0, len(samples), frame):
        chunk = samples[off:off + frame]
        if not chunk: continue
        peak = max(peak, math.sqrt(sum((x / 32768.0) ** 2 for x in chunk) / len(chunk)))
    return peak

def tts(dir, voice, text, name, rate=None):
    aiff = dir / (name + ".aiff")
    wav = dir / (name + ".wav")
    cmd = ["say", "-v", voice]
    if rate:
        cmd += ["-r", str(rate)]
    cmd += ["-o", str(aiff), text]
    run(cmd)
    run(["afconvert", "-f", "WAVE", "-d", "LEI16@16000", "-c", "1", str(aiff), str(wav)])
    aiff.unlink()
    return read_wav(wav)

def generate(dir):
    files = {}
    def save(name, pcm):
        path = dir / name
        write_wav(path, pcm)
        files[name] = pcm

    wake_a = tts(dir, A, "Hey house", "wake_a", 150)
    wake_b = tts(dir, B, "Hey house", "wake_b", 150)
    cmd_a = tts(dir, A, "turn off the lights", "cmd_a")
    cmd_b = tts(dir, B, "turn off the lights", "cmd_b")
    cmd_b_short = tts(dir, B, "off", "cmd_b_short", 160)
    cmd_b_quiet = scale(cmd_b, 0.05)
    save("cmd_a.wav", cmd_a)
    save("cmd_b.wav", cmd_b)
    save("cmd_b_short.wav", cmd_b_short)
    save("cmd_b_quiet.wav", cmd_b_quiet)
    save("a_wake_b_short.wav", silence(300) + wake_a + silence(80) + cmd_b_short + silence(1400))
    save("a_wake_b_quiet.wav", silence(300) + wake_a + silence(80) + cmd_b_quiet + silence(1400))
    save("personal_one_breath.wav", silence(300) + wake_a + silence(80) + cmd_a + silence(1400))
    save("wake_only.wav", silence(300) + wake_a + silence(1400))
    one_a = silence(300) + wake_a + silence(80) + cmd_a + silence(1400)
    save("one_breath.wav", one_a)
    save("wake_noise.wav", add_noise(one_a, 80))
    b_one = silence(300) + wake_b + silence(80) + cmd_b + silence(1400)
    save("one_breath_b.wav", b_one)
    save("wake_noise_only.wav", add_noise(silence(2500), 150))
    save("other_speech.wav", silence(300) + tts(dir, A, "please turn on the kitchen light", "other") + silence(1400))
    save("near_miss_mouse.wav", silence(300) + tts(dir, A, "hey mouse turn off the lights", "mouse", 150) + silence(1400))
    save("near_miss_hey_honey.wav", silence(300) + tts(dir, A, "hey honey turn off the lights", "honey", 150) + silence(1400))
    save("near_miss_hey_horse.wav", silence(300) + tts(dir, A, "hey horse turn off the lights", "horse", 150) + silence(1400))
    save("near_miss_hey_there.wav", silence(300) + tts(dir, A, "hey there turn off the lights", "heythere", 150) + silence(1400))
    # Speaker enrollment: voice A, three different prompts.
    for i, text in enumerate([
        "Agent Lab, this is my voice.",
        "Agent Lab, remember my voice.",
        "Agent Lab, verify my voice.",
    ], 1):
        save("enroll_a%d.wav" % i, tts(dir, A, text, "enroll_a%d" % i))
    # B speech before A's wake phrase, within the pipeline's 2.5 second pre-roll.
    b_before = tts(dir, B, "hello there friend", "b_before", 150)
    save("b_before.wav", b_before)
    save("b_before_a.wav", silence(150) + b_before + silence(300) + wake_a + silence(80) + cmd_a + silence(1400))
    # Owner wake phrase followed by voice B's command, with a clear gap.
    save("a_wake_b_command.wav", silence(300) + wake_a + silence(400) + cmd_b + silence(1400))
    # The owner's command, then another person's short words after a pause, all in one capture.
    off = tts(dir, B, "open the door", "b_tail", 200)
    word = tts(dir, B, "off", "b_word", 160)
    clean = silence(300) + wake_a + silence(80) + cmd_a
    save("a_command_b_tail.wav", clean + silence(400) + off + silence(1400))
    save("a_command_b_word.wav", clean + silence(400) + word + silence(1400))
    save("a_command_b_tail_joined.wav", clean + off + silence(1400))
    save("a_command_b_word_noise.wav", add_noise(clean + silence(400) + word + silence(1400), 150))
    save("a_command_b_tail_noise.wav", add_noise(clean + silence(400) + off + silence(1400), 150))
    save("one_breath_noise.wav", add_noise(clean + silence(1400), 150))
    # Personalization takes / held-out evaluation clips.
    save("take_pos1.wav", silence(200) + tts(dir, A, "Hey house", "tp1", 140) + silence(800))
    save("take_pos2.wav", silence(200) + tts(dir, A, "Hey house", "tp2", 150) + silence(800))
    save("take_pos3.wav", silence(200) + tts(dir, A, "Hey house", "tp3", 160) + silence(800))
    save("take_neg1.wav", silence(200) + tts(dir, B, "Hey house", "tn1", 150) + silence(800))
    save("holdout_pos.wav", silence(200) + tts(dir, A, "Hey house", "hp", 145) + silence(800))
    save("holdout_other.wav", silence(200) + tts(dir, B, "Hey house", "ho", 145) + silence(800))
    return files

def push_files(dir, names):
    adb_ok("shell", "mkdir", "-p", DEVICE_DIR)
    for name in sorted(names):
        r = adb("push", str(dir / name), DEVICE_DIR + "/" + name, timeout=60)
        if r.returncode:
            raise RuntimeError("push %s failed: %s" % (name, r.stderr))

def run_job(mode, job_name, out_name):
    adb("shell", "run-as", PKG, "rm", "-f", "files/" + out_name)
    adb("shell", "rm", "-f", DEVICE_DIR + "/" + out_name)
    r = adb("shell", "am", "broadcast", "-a", "nl.fiechtor.agent.WAKE_BENCH", "-n", RECEIVER,
            "--es", "mode", mode, "--es", "job", job_name, "--es", "out", out_name, timeout=40)
    if r.returncode:
        raise RuntimeError("broadcast failed: %s\n%s" % (r.stdout, r.stderr))
    end = time.time() + 40
    while time.time() < end:
        got = adb("exec-out", "run-as", PKG, "cat", "files/" + out_name, timeout=20)
        if got.returncode == 0 and got.stdout.strip():
            try:
                return json.loads(got.stdout)
            except ValueError:
                pass
        time.sleep(0.25)
    raise RuntimeError("no result for %s/%s; broadcast output: %s" % (mode, job_name, r.stdout))

def expect(cond, message):
    print(("PASS " if cond else "FAIL ") + message)
    if not cond:
        FAILS.append(message)

def main():
    dir = pathlib.Path(tempfile.mkdtemp(prefix="wake-bench-"))
    print("generated WAVs in", dir)
    wavs = generate(dir)
    print("durations:", ", ".join("%s=%.2fs" % (k, len(v) / RATE) for k, v in sorted(wavs.items())))
    short_ms = active_ms(wavs["cmd_b_short.wav"])
    quiet_ms = active_ms(wavs["cmd_b_quiet.wav"])
    quiet_peak = peak_rms(wavs["cmd_b_quiet.wav"])
    print("short B command active=%d ms (<600 required); quiet B command active=%d ms peak_rms=%.5f (scale 0.05)" % (
        short_ms, quiet_ms, quiet_peak))
    expect(short_ms < 600, "short B command audio is under 600 ms of speech")
    expect(quiet_ms >= 600 and quiet_peak >= 0.002, "quiet B command is above the speech floor and has enough speech")

    basic = {
        "cases": [
            {"name": "one_breath_vad_off", "wav": "one_breath.wav", "transcript": "hey house turn off the lights", "vad": False},
            {"name": "one_breath_vad_on", "wav": "one_breath.wav", "transcript": "hey house turn off the lights", "vad": True},
            {"name": "wake_noise_vad_on", "wav": "wake_noise.wav", "transcript": "hey house turn off the lights", "vad": True},
            {"name": "phrase_only", "wav": "wake_only.wav", "transcript": "hey house", "vad": False},
            {"name": "other_speech", "wav": "other_speech.wav", "transcript": "please turn on the kitchen light", "vad": True},
            {"name": "near_miss_hey_mouse", "wav": "near_miss_mouse.wav", "transcript": "hey mouse turn off the lights", "vad": True},
            {"name": "near_miss_hey_honey", "wav": "near_miss_hey_honey.wav", "transcript": "hey honey turn off the lights", "vad": True},
            {"name": "near_miss_hey_horse", "wav": "near_miss_hey_horse.wav", "transcript": "hey horse turn off the lights", "vad": True},
            {"name": "near_miss_hey_there", "wav": "near_miss_hey_there.wav", "transcript": "hey there turn off the lights", "vad": True},
            {"name": "noise_only", "wav": "wake_noise_only.wav", "transcript": "", "vad": True},
            {"name": "feed_starts_at_wake", "wav": "b_before_a.wav", "transcript": "hey house turn off the lights", "vad": False},
            {"name": "transcript_dropped_phrase", "wav": "one_breath.wav", "transcript": "turn off the lights", "vad": False},
            {"name": "transcript_misheard_phrase", "wav": "one_breath.wav", "transcript": "hey hows turn off the lights", "vad": False},
            {"name": "transcript_misheard_only", "wav": "wake_only.wav", "transcript": "hey hows", "vad": False},
        ]
    }
    speaker = {
        "enroll": ["enroll_a1.wav", "enroll_a2.wav", "enroll_a3.wav"],
        "cases": [
            {"name": "speaker_a_match", "wav": "one_breath.wav", "transcript": "hey house turn off the lights", "vad": False, "useProfile": True},
            {"name": "speaker_b_mismatch", "wav": "one_breath_b.wav", "transcript": "hey house turn off the lights", "vad": False, "useProfile": True},
            {"name": "speaker_a_wake_b_command", "wav": "a_wake_b_command.wav", "transcript": "hey house turn off the lights", "vad": False, "useProfile": True},
            {"name": "speaker_b_before_a", "wav": "b_before_a.wav", "transcript": "hey house turn off the lights", "vad": False, "useProfile": True},
            {"name": "speaker_short_b_command", "wav": "a_wake_b_short.wav", "transcript": "hey house off", "vad": False, "useProfile": True},
            {"name": "speaker_quiet_b_command", "wav": "a_wake_b_quiet.wav", "transcript": "hey house turn off the lights", "vad": False, "useProfile": True},
            {"name": "owner_then_b_words", "wav": "a_command_b_tail.wav", "transcript": "hey house turn off the lights open the door", "vad": False, "useProfile": True, "locked": True},
            {"name": "owner_then_b_one_word", "wav": "a_command_b_word.wav", "transcript": "hey house turn off the lights off", "vad": False, "useProfile": True, "locked": True},
            {"name": "owner_then_b_no_pause", "wav": "a_command_b_tail_joined.wav", "transcript": "hey house turn off the lights open the door", "vad": False, "useProfile": True, "locked": True},
            {"name": "owner_then_b_words_noise", "wav": "a_command_b_tail_noise.wav", "transcript": "hey house turn off the lights open the door", "vad": False, "useProfile": True, "locked": True},
            {"name": "owner_then_b_one_word_noise", "wav": "a_command_b_word_noise.wav", "transcript": "hey house turn off the lights off", "vad": False, "useProfile": True, "locked": True},
            {"name": "owner_in_noise", "wav": "one_breath_noise.wav", "transcript": "hey house turn off the lights", "vad": False, "useProfile": True, "locked": True},
            {"name": "trained_after_arming_owner", "wav": "one_breath.wav", "transcript": "hey house turn off the lights", "vad": False, "useProfile": True, "trainAfterArming": True, "locked": True},
            {"name": "trained_after_arming_stranger", "wav": "one_breath_b.wav", "transcript": "hey house turn off the lights", "vad": False, "useProfile": True, "trainAfterArming": True, "locked": True},
            {"name": "owner_only_a", "wav": "one_breath.wav", "transcript": "hey house turn off the lights", "vad": False, "useProfile": True, "speakerPolicy": "owner"},
            {"name": "owner_only_b_reject", "wav": "one_breath_b.wav", "transcript": "hey house turn off the lights", "vad": False, "useProfile": True, "speakerPolicy": "owner"},
            {"name": "owner_only_b_before_a_reject", "wav": "b_before_a.wav", "transcript": "hey house turn off the lights", "vad": False, "useProfile": True, "speakerPolicy": "owner"},
            {"name": "anyone_enrolled_owner_unlocked", "wav": "one_breath.wav", "transcript": "hey house turn off the lights", "vad": False, "useProfile": True, "speakerPolicy": "anyone", "locked": False},
            {"name": "anyone_enrolled_stranger_unlocked", "wav": "one_breath_b.wav", "transcript": "hey house turn off the lights", "vad": False, "useProfile": True, "speakerPolicy": "anyone", "locked": False},
            {"name": "owner_enrolled_owner_unlocked", "wav": "one_breath.wav", "transcript": "hey house turn off the lights", "vad": False, "useProfile": True, "speakerPolicy": "owner", "locked": False},
            {"name": "owner_enrolled_stranger_unlocked", "wav": "one_breath_b.wav", "transcript": "hey house turn off the lights", "vad": False, "useProfile": True, "speakerPolicy": "owner", "locked": False},
        ]
    }
    personalized = {
        "personalTakes": ["take_pos1.wav", "take_pos2.wav", "take_pos3.wav"],
        "cases": [
            {"name": "personal_phrase_only", "wav": "wake_only.wav", "transcript": "hey house", "vad": False, "personal": True},
            {"name": "personal_one_breath", "wav": "personal_one_breath.wav", "transcript": "hey house turn off the lights", "vad": False, "personal": True},
        ]
    }
    personal_eval = {
        "phrase": "hey house",
        "positives": ["take_pos1.wav", "take_pos2.wav", "take_pos3.wav"],
        "negatives": ["take_neg1.wav"],
        "evals": [
            {"name": "holdout_owner_positive", "wav": "holdout_pos.wav", "actualPositive": True, "speaker": "self"},
            {"name": "holdout_other_negative", "wav": "holdout_other.wav", "actualPositive": False, "speaker": "other"},
        ],
    }
    jobs = {"pipeline-basic.json": basic, "pipeline-speaker.json": speaker,
            "pipeline-personalized.json": personalized, "personalization.json": personal_eval}
    for name, data in jobs.items():
        (dir / name).write_text(json.dumps(data, indent=2))
    push_files(dir, list(wavs.keys()) + list(jobs.keys()))

    r = run_job("pipeline", "pipeline-basic.json", "result-basic.json")
    recognizer_available = r.get("recognizerAvailable")
    print("recognizerAvailable=%s reason=%s" % (recognizer_available, r.get("recognizerReason")))
    by = {c.get("name"): c for c in r.get("cases", [])}
    def basic_case(name, matched, command=None, speaker_fact=None):
        c = by.get(name, {})
        ok = c.get("matched") is matched
        if command is not None:
            ok = ok and c.get("command") == command
        if speaker_fact is not None:
            ok = ok and c.get("speaker") == speaker_fact
        expect(ok, "%-32s matched=%s command=%r speaker=%s path=%s error=%s diagnostics=%s" % (
            name, c.get("matched"), c.get("command"), c.get("speaker"), c.get("handoverPath"), c.get("error"), c.get("diagnostics")))
    basic_case("one_breath_vad_off", True, "turn off the lights", "NOT_TRAINED")
    basic_case("one_breath_vad_on", True, "turn off the lights", "NOT_TRAINED")
    basic_case("wake_noise_vad_on", True, "turn off the lights", "NOT_TRAINED")
    basic_case("phrase_only", True, None)
    for n in ("other_speech", "near_miss_hey_mouse", "near_miss_hey_honey", "near_miss_hey_horse", "near_miss_hey_there", "noise_only"):
        basic_case(n, False)
    basic_case("feed_starts_at_wake", True, "turn off the lights", "NOT_TRAINED")
    basic_case("transcript_dropped_phrase", True, "turn off the lights", "NOT_TRAINED")
    basic_case("transcript_misheard_phrase", True, "turn off the lights", "NOT_TRAINED")
    c = by.get("transcript_misheard_only", {})
    expect(c.get("matched") is True and c.get("command") is None,
        "transcript_misheard_only matched=%s command=%r speaker=%s diagnostics=%s" % (
            c.get("matched"), c.get("command"), c.get("speaker"), c.get("diagnostics")))

    # Verify the fed audio contains the whole command from its first word.
    cap = dir / "capture-one_breath_vad_off.wav"
    r = adb("pull", DEVICE_DIR + "/capture-one_breath_vad_off.wav", str(cap), timeout=30)
    if r.returncode:
        expect(False, "capture pulled")
    else:
        captured = read_wav(cap)
        original = wavs["one_breath.wav"]
        cmd = wavs["cmd_a.wav"]
        cb = array.array("h", captured).tobytes()
        kb = array.array("h", cmd).tobytes()
        pos = cb.find(kb)
        expect(pos >= 0 and pos % 2 == 0, "fed-audio capture contains the whole command from its first word (captureSamples=%d, matchByteOffset=%d)" % (len(captured), pos))
        note = "transcription verified by on-device recognizer" if recognizer_available else "emulator has no on-device recognizer; transcription unverified"
        print("  capture=%s %s" % (cap, note))

    feed_cap = dir / "capture-feed_starts_at_wake.wav"
    r = adb("pull", DEVICE_DIR + "/capture-feed_starts_at_wake.wav", str(feed_cap), timeout=30)
    if r.returncode:
        expect(False, "feed start capture pulled")
    else:
        captured = read_wav(feed_cap)
        earlier = wavs["b_before.wav"]
        original = wavs["b_before_a.wav"]
        cmd = wavs["cmd_a.wav"]
        cb = array.array("h", captured).tobytes()
        eb = array.array("h", earlier).tobytes()
        kb = array.array("h", cmd).tobytes()
        earlier_pos = cb.find(eb)
        cmd_pos = cb.find(kb)
        print("feed start capture: capturedSamples=%d originalSamples=%d earlierSamples=%d earlierFound=%s cmdOffset=%s" % (
            len(captured), len(original), len(earlier), earlier_pos >= 0, cmd_pos), flush=True)
        expect(earlier_pos < 0, "recognizer feed excludes earlier speech before the wake phrase")
        expect(len(captured) < len(original) - len(earlier),
            "recognizer feed starts after the pre-roll (captured=%d original=%d earlier=%d)" % (
                len(captured), len(original), len(earlier)))
        expect(cmd_pos >= 0 and cmd_pos % 2 == 0, "recognizer feed still contains the command from its first word")

    r = run_job("pipeline", "pipeline-speaker.json", "result-speaker.json")
    enroll = r.get("enrollment", {})
    print("enrollment:", json.dumps(enroll))
    sb = {c.get("name"): c for c in r.get("cases", [])}
    def speaker_case(name, matched, speaker_fact=None, command=None):
        c = sb.get(name, {})
        ok = c.get("matched") is matched
        if speaker_fact is not None: ok = ok and c.get("speaker") == speaker_fact
        if command is not None: ok = ok and c.get("command") == command
        expect(ok, "%-32s matched=%s command=%r speaker=%s wholeSimilarity=%s diagnostics=%s" % (
            name, c.get("matched"), c.get("command"), c.get("speaker"), c.get("wholeSimilarity"), c.get("diagnostics")))
    speaker_case("speaker_a_match", True, "MATCH", "turn off the lights")
    speaker_case("speaker_b_mismatch", True, "MISMATCH", "turn off the lights")
    speaker_case("speaker_a_wake_b_command", True, "MISMATCH", "turn off the lights")
    speaker_case("speaker_b_before_a", True, "MISMATCH", "turn off the lights")
    speaker_case("speaker_short_b_command", True, "MISMATCH", "off")
    speaker_case("speaker_quiet_b_command", True, "MISMATCH", "turn off the lights")
    speaker_case("owner_then_b_words", True, "MISMATCH")
    speaker_case("owner_then_b_one_word", True, "MISMATCH")
    speaker_case("owner_then_b_no_pause", True, "MISMATCH")
    speaker_case("owner_then_b_words_noise", True, "MISMATCH")
    speaker_case("owner_then_b_one_word_noise", True, "MISMATCH")
    speaker_case("owner_in_noise", True, "MATCH", "turn off the lights")
    speaker_case("trained_after_arming_owner", True, "MATCH", "turn off the lights")
    speaker_case("trained_after_arming_stranger", True, "MISMATCH", "turn off the lights")
    print("pipeline run time per case:", ", ".join("%s=%sms" % (k, v.get("runMs")) for k, v in sb.items()))
    speaker_case("owner_only_a", True, "MATCH", "turn off the lights")
    speaker_case("owner_only_b_reject", False)
    speaker_case("owner_only_b_before_a_reject", False)
    speaker_case("anyone_enrolled_owner_unlocked", True, "MATCH", "turn off the lights")
    speaker_case("anyone_enrolled_stranger_unlocked", True, "MISMATCH", "turn off the lights")
    speaker_case("owner_enrolled_owner_unlocked", True, "MATCH", "turn off the lights")
    speaker_case("owner_enrolled_stranger_unlocked", False)

    r = run_job("pipeline", "pipeline-personalized.json", "result-personalized.json")
    pc = {c.get("name"): c for c in r.get("cases", [])}
    c = pc.get("personal_phrase_only", {})
    expect(c.get("matched") is True and c.get("command") is None,
        "personal_phrase_only matched=%s command=%r speaker=%s templateFallback=%s diagnostics=%s" % (
            c.get("matched"), c.get("command"), c.get("speaker"), c.get("templateFallback"), c.get("diagnostics")))
    c = pc.get("personal_one_breath", {})
    expect(c.get("matched") is True and c.get("command") == "turn off the lights",
        "personal_one_breath matched=%s command=%r speaker=%s templateFallback=%s diagnostics=%s" % (
            c.get("matched"), c.get("command"), c.get("speaker"), c.get("templateFallback"), c.get("diagnostics")))

    r = run_job("personalization", "personalization.json", "result-personalization.json")
    print("personalization:", json.dumps(r))
    expect(r.get("eligible") is True and r.get("positives") == 3 and r.get("negatives") == 1,
        "personalization takes stored (eligible=%s positives=%s negatives=%s bytes=%s errors=%s)" % (
            r.get("eligible"), r.get("positives"), r.get("negatives"), r.get("bytes"), r.get("takeErrors")))
    evals = {e.get("name"): e for e in r.get("evals", [])}
    e1 = evals.get("holdout_owner_positive", {})
    last1 = json.loads(e1.get("lastResult") or "null") if e1.get("lastResult") not in (None, "null") else {}
    expect(last1.get("personalizedHit") is True,
        "holdout_owner_positive personalizedHit=%s baselineHit=%s message=%r eval=%s" % (
            last1.get("personalizedHit"), last1.get("baselineHit"), last1.get("message"), e1.get("eval")))
    e2 = evals.get("holdout_other_negative", {})
    last2 = json.loads(e2.get("lastResult") or "null") if e2.get("lastResult") not in (None, "null") else {}
    expect(last2.get("personalizedHit") is False,
        "holdout_other_negative personalizedHit=%s baselineHit=%s message=%r eval=%s" % (
            last2.get("personalizedHit"), last2.get("baselineHit"), last2.get("message"), e2.get("eval")))
    stats = json.loads((e2.get("eval") or "{}"))
    if stats:
        print("eval aggregates:", json.dumps(stats))
        expect(stats.get("samplesSelf") == 1 and stats.get("samplesOther") == 1, "eval aggregates recorded self and other samples")
        expect(stats.get("self", {}).get("personalized", {}).get("tp") == 1 and stats.get("other", {}).get("personalized", {}).get("tn") == 1,
            "eval aggregates TP for owner and TN for other")

    print("\nCaptured audio files are in", dir)
    if FAILS:
        print("\nFAILURES (%d):" % len(FAILS))
        for f in FAILS: print(" -", f)
        sys.exit(1)
    print("\nALL WAKE AUDIO MATRIX CASES PASSED")

if __name__ == "__main__":
    main()
