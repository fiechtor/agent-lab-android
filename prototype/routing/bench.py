#!/usr/bin/env python3
"""PROTOTYPE, throwaway (issue #71): time one light switch via decision models and via an LLM tool call.

Standard library only. Everything is driven by environment variables, see README.md.
"""
import argparse, http.client, http.server, json, os, pathlib, platform, queue, shutil, socket, ssl
import statistics, subprocess, tempfile, threading, time, urllib.parse

HERE = pathlib.Path(__file__).resolve().parent
ENV = os.environ.get
now = time.perf_counter
ms = lambda a, b: (b - a) * 1000

LIGHTS = {"living_room": "The living room light", "kitchen": "The kitchen light", "bedroom": "The bedroom light"}
ACTIONS = {"light_on": "turn_on", "light_off": "turn_off", "light_toggle": "toggle"}
INTENT = {"type": "choice", "instructions": "What does the user ask the home assistant to do right now?", "criteria": {
    "light_on": "Switch a light on", "light_off": "Switch a light off", "light_toggle": "Toggle a light",
    "other": "Anything else: a question, a chat, another device, dimming, several lights, or saying not to do something"}}
TARGET = {"type": "choice", "instructions": "Which single light does the user mean?",
          "criteria": dict(LIGHTS, none="No light, more than one light, or an unnamed light")}
SYSTEM = "You are a home assistant. To switch a light, call set_light. Otherwise answer briefly."
TOOL = {"type": "function", "function": {"name": "set_light", "description": "Switch a light in the home.", "parameters": {
    "type": "object", "required": ["light", "action"], "properties": {
        "light": {"type": "string", "enum": list(LIGHTS)}, "action": {"type": "string", "enum": list(ACTIONS.values())}}}}}
COMMAND = "Turn on the kitchen light"

# (utterance, expected (light, action) or None for "leave it to the LLM")
CASES = [(u, (l, a)) for u, l, a in [
    ("Turn on the kitchen light", "kitchen", "turn_on"), ("turn off the bedroom light", "bedroom", "turn_off"),
    ("Switch the living room lamp on", "living_room", "turn_on"), ("lights off in the kitchen please", "kitchen", "turn_off"),
    ("Toggle the bedroom light", "bedroom", "toggle"), ("Could you turn the living room light off?", "living_room", "turn_off"),
    ("kitchen light on", "kitchen", "turn_on"), ("It's too dark in the bedroom, do something about it", "bedroom", "turn_on"),
    ("I'm going to sleep, kill the bedroom light", "bedroom", "turn_off"), ("Doe de keukenlamp aan", "kitchen", "turn_on")]
] + [(u, None) for u in [
    "What is the capital of France?", "Why does my kitchen light flicker?", "Don't turn off the bedroom light",
    "Turn on the TV in the living room", "Set a timer for ten minutes", "Turn off all the lights",
    "Dim the living room light to 30 percent", "Is the kitchen light on?", "Turn on the light",
    "Write a poem about a bedroom lamp", "Turn off the kitchen light in an hour", "How do I wire a light switch?"]]


def stats(xs):
    xs = sorted(xs)
    return {"median": round(statistics.median(xs), 1), "p90": round(xs[min(len(xs) - 1, int(len(xs) * .9))], 1), "n": len(xs)}


class Conn:
    """One keep-alive HTTP(S) connection to a base URL."""
    def __init__(self, url, key=None):
        u = urllib.parse.urlsplit(url)
        self.path, self.key = u.path.rstrip("/"), key
        cls = http.client.HTTPSConnection if u.scheme == "https" else http.client.HTTPConnection
        self.c = cls(u.hostname, u.port, timeout=60)

    def open(self, path, body=None, method=None):
        headers = {"Content-Type": "application/json", "User-Agent": "routing-prototype"}
        if self.key:
            headers["Authorization"] = "Bearer " + self.key
        data = None if body is None else json.dumps(body).encode()
        method = method or ("GET" if body is None else "POST")
        try:
            self.c.request(method, self.path + path, data, headers)
            return self.c.getresponse()
        except (http.client.RemoteDisconnected, BrokenPipeError, ConnectionResetError):
            self.c.close()
            self.c.request(method, self.path + path, data, headers)
            return self.c.getresponse()

    def json(self, path, body=None):
        r = self.open(path, body)
        text = r.read().decode(errors="replace")
        if r.status >= 300:
            raise RuntimeError(f"HTTP {r.status}: {text[:300]}")
        return json.loads(text)


# ---------------------------------------------------------------- Home Assistant

class MockHA(http.server.BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    disable_nagle_algorithm = True
    def log_message(self, *a): pass
    def reply(self, body):
        data = json.dumps(body).encode()
        self.send_response(200)
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)
    def do_GET(self): self.reply({"state": "off"})
    def do_POST(self):
        self.rfile.read(int(self.headers.get("Content-Length", 0)))
        self.reply([])


def serve(handler):
    s = http.server.ThreadingHTTPServer(("127.0.0.1", 0), handler)
    s.daemon_threads = True
    threading.Thread(target=s.serve_forever, daemon=True).start()
    return f"http://127.0.0.1:{s.server_port}"


class HA:
    """Real Home Assistant is only read, unless HASS_TOGGLE=1. HASS_ENTITY names the one light ever touched."""
    def __init__(self):
        url, token = ENV("HASS_URL"), ENV("HASS_TOKEN")
        self.entity = ENV("HASS_ENTITY")
        if url and token and self.entity:
            self.toggle = ENV("HASS_TOGGLE") == "1"
            self.label = "REAL, switches " + self.entity if self.toggle else "REAL, read-only GET of " + self.entity
        else:
            url, token, self.entity, self.toggle = serve(MockHA), None, "light.mock", True
            self.label = "MOCK on localhost (not a measurement of Home Assistant)"
        self.url, self.token = url, token

    def call(self, action):
        c = Conn(self.url, self.token)  # a command after idle time opens a new connection
        t = now()
        if self.toggle:
            c.json("/api/services/light/" + action, {"entity_id": self.entity})
        else:
            c.json("/api/states/" + self.entity)
        return ms(t, now())


# ---------------------------------------------------------------- decision path

def pick(answer):
    probs = answer.get("probabilities") or {}
    return answer["choice"], probs.get(answer["choice"], answer.get("confidence", 0))


def decide(conn, path, model, text, chain, threshold):
    """Returns ((light, action) or None, per-request milliseconds)."""
    times = []
    def ask(questions):
        t = now()
        a = conn.json(path, {"model": model, "state": text, "questions": questions})["answers"]
        times.append(ms(t, now()))
        return a
    first = ask({"intent": INTENT} if chain else {"intent": INTENT, "light": TARGET})
    intent, p = pick(first["intent"])
    if intent == "other" or p < threshold:
        return None, times
    light, q = pick((ask({"light": TARGET}) if chain else first)["light"])
    if light == "none" or q < threshold:
        return None, times
    return (light, ACTIONS[intent]), times


def bench_decision(name, url, key, path, model, ha, args):
    conn = Conn(url, key)
    out = {"backend": name, "model": model}
    t = now()
    conn.c.connect()
    out["connect_ms"] = round(ms(t, now()), 1)
    decide(conn, path, model, COMMAND, False, 0)  # warm-up, not counted
    # Timing ignores the threshold, so a hesitant model still gets timed. Whether it would have acted is reported.
    a = conn.json(path, {"model": model, "state": COMMAND, "questions": {"intent": INTENT, "light": TARGET}})["answers"]
    out["command_probability"] = {k: [pick(v)[0], round(pick(v)[1], 2)] for k, v in a.items()}
    for mode, chain in (("batched", False), ("chain", True)):
        model_ms, ha_ms, total, got = [], [], [], 0
        for _ in range(args.n):
            t = now()
            action, times = decide(conn, path, model, COMMAND, chain, 0)
            model_ms.append(sum(times))
            if action == ("kitchen", "turn_on"):
                got += 1
                ha_ms.append(ha.call(action[1]))
                total.append(ms(t, now()))
        out[mode] = {"model_requests_ms": stats(model_ms), "ha_ms": stats(ha_ms) if ha_ms else None,
                     "to_switch_ms": stats(total) if total else None, "switched": f"{got}/{args.n}"}
    right, fell_back, wrong = 0, [], []
    for text, expected in CASES:
        action, _ = decide(conn, path, model, text, False, args.threshold)  # never calls Home Assistant
        if action == expected:
            right += 1
        elif action is None:
            fell_back.append(text)
        else:
            wrong.append(f"{text} -> {action}")
    out["routing"] = {"right": f"{right}/{len(CASES)}", "missed_commands_sent_to_llm": fell_back, "WRONG_ACTIONS": wrong}
    return out


# ---------------------------------------------------------------- LLM path, direct API

def stream_turn(conn, body):
    t = now()
    r = conn.open("/chat/completions", body)
    if r.status >= 300:
        raise RuntimeError(f"HTTP {r.status}: {r.read().decode(errors='replace')[:300]}")
    first, content, calls = None, "", {}
    for raw in r:
        line = raw.decode().strip()
        if not line.startswith("data:") or line == "data: [DONE]":
            continue
        chunk = json.loads(line[5:])
        if chunk.get("error"):
            raise RuntimeError(str(chunk["error"])[:300])
        for choice in chunk.get("choices", []):
            delta = choice.get("delta", {})
            if first is None and any(delta.get(k) for k in ("content", "tool_calls", "reasoning", "reasoning_content")):
                first = now()
            content += delta.get("content") or ""
            for c in delta.get("tool_calls") or []:
                call = calls.setdefault(c.get("index", 0), {"id": "", "name": "", "arguments": ""})
                call["id"] = c.get("id") or call["id"]
                call["name"] = c.get("function", {}).get("name") or call["name"]
                call["arguments"] += c.get("function", {}).get("arguments") or ""
    end = now()
    return {"ttft": ms(t, first or end), "total": ms(t, end)}, content, list(calls.values())


def bench_llm(name, url, key, model, extra, ha, args):
    conn = Conn(url, key)
    out = {"backend": name, "model": model}
    t = now()
    conn.c.connect()
    out["connect_ms"] = round(ms(t, now()), 1)
    ttft, call_ms, ha_ms, switch, reply, ok = [], [], [], [], [], 0
    for i in range(args.n + 1):  # the first one is a warm-up, not counted
        messages = [{"role": "system", "content": SYSTEM}, {"role": "user", "content": COMMAND}]
        body = dict({"model": model, "messages": messages, "tools": [TOOL], "stream": True}, **extra)
        start = now()
        m, content, calls = stream_turn(conn, body)
        if i:
            ttft.append(m["ttft"])
        if not calls:
            continue
        try:
            a = json.loads(calls[0]["arguments"])
            right = a["light"] == "kitchen" and a["action"] == "turn_on"
        except (ValueError, KeyError, TypeError):
            right = False
        h = ha.call("turn_on") if right else None
        switched = now()
        messages += [{"role": "assistant", "content": content or None, "tool_calls": [
            {"id": calls[0]["id"], "type": "function", "function": {"name": calls[0]["name"], "arguments": calls[0]["arguments"]}}]},
            {"role": "tool", "tool_call_id": calls[0]["id"], "content": "done"}]
        stream_turn(conn, body)
        end = now()
        if i and right:
            ok += 1
            call_ms.append(m["total"])
            ha_ms.append(h)
            switch.append(ms(start, switched))
            reply.append(ms(start, end))
    for k, v in (("first_token_ms", ttft), ("tool_call_ms", call_ms), ("ha_ms", ha_ms), ("to_switch_ms", switch), ("to_final_reply_ms", reply)):
        out[k] = stats(v) if v else None
    out["switched"] = f"{ok}/{args.n}"
    return out


# ---------------------------------------------------------------- LLM path, through the Pi engine

def bench_engine(binary, name, url, key, model, ha, args):
    """Desktop engine with the app's flags (see Engine.start). Cold start is process spawn until get_state answers."""
    seen = []

    class Proxy(MockHA):
        def do_POST(self):
            a = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
            seen.append((a.get("light"), a.get("action")))
            if seen[-1] == ("kitchen", "turn_on"):
                ha.call("turn_on")
            self.reply("done")

    proxy = serve(Proxy)
    start_ms, decided, switch, settled, ok = [], [], [], [], 0
    for _ in range(args.engine_n):
        with tempfile.TemporaryDirectory() as tmp:
            (pathlib.Path(tmp) / "models.json").write_text(json.dumps({"providers": {"lab": {
                "baseUrl": url, "api": "openai-completions", "apiKey": "$AGENT_LAB_KEY", "authHeader": True,
                "models": [{"id": model}]}}}))
            env = {k: os.environ[k] for k in ("PATH", "LANG", "TMPDIR") if k in os.environ}
            env.update(HOME=tmp, PI_CODING_AGENT_DIR=tmp, AGENT_LAB_KEY=key or "local", BENCH_HA_PROXY=proxy)
            cmd = [binary, "--mode", "rpc", "--no-session", "--provider", "lab", "--model", model, "--no-extensions",
                   "--tools", "set_light", "--no-mcp", "--no-skills", "--no-prompt-templates", "--no-context-files",
                   "-e", str(HERE / "ha_extension.js"), "--system-prompt", SYSTEM]
            t0 = now()
            p = subprocess.Popen(cmd, cwd=tmp, env=env, text=True, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)
            events = queue.Queue()

            def read(p=p, events=events):
                for line in p.stdout:
                    try:
                        events.put((now(), json.loads(line)))
                    except ValueError:
                        pass
                events.put((now(), None))
            threading.Thread(target=read, daemon=True).start()

            def send(x):
                p.stdin.write(json.dumps(x) + "\n")
                p.stdin.flush()

            def until(match):
                while True:
                    at, e = events.get(timeout=90)
                    if e is None:
                        raise RuntimeError("engine stopped")
                    if e.get("type") == "message_end" and e.get("message", {}).get("stopReason") == "error":
                        raise RuntimeError(str(e["message"].get("errorMessage"))[:300])
                    if match(at, e):
                        return at
            try:
                send({"id": "boot", "type": "get_state"})
                start_ms.append(ms(t0, until(lambda at, e: e.get("id") == "boot")))
                before, marks = len(seen), {}

                def done(at, e):
                    if e.get("type") in ("tool_execution_start", "tool_execution_end"):
                        marks.setdefault(e["type"], at)
                    return e.get("type") == "agent_settled"
                t = now()
                send({"id": "p", "type": "prompt", "message": COMMAND})
                end = until(done)
                if seen[before:] == [("kitchen", "turn_on")]:
                    ok += 1
                    decided.append(ms(t, marks["tool_execution_start"]))
                    switch.append(ms(t, marks["tool_execution_end"]))
                    settled.append(ms(t, end))
            finally:
                p.terminate()
                p.wait(timeout=10)
    out = {"backend": name, "model": model, "switched": f"{ok}/{args.engine_n}"}
    for k, v in (("engine_cold_start_ms", start_ms), ("prompt_to_tool_call_ms", decided), ("to_switch_ms", switch), ("to_settled_ms", settled)):
        out[k] = stats(v) if v else None
    return out


# ---------------------------------------------------------------- network floor, no key needed

def bench_network(host, path, n):
    dns, tcp, tls = [], [], []
    for _ in range(n):
        t = now()
        ip = socket.getaddrinfo(host, 443, type=socket.SOCK_STREAM)[0][4][0]
        a = now()
        s = socket.create_connection((ip, 443), timeout=15)
        b = now()
        with ssl.create_default_context().wrap_socket(s, server_hostname=host):
            c = now()
        dns.append(ms(t, a))
        tcp.append(ms(a, b))
        tls.append(ms(b, c))
    conn, rtt, status = Conn("https://" + host), [], None
    for i in range(n + 1):
        t = now()
        r = conn.open(path, {})  # no key: the server rejects it, so this is network plus the rejection
        r.read()
        status = r.status
        if i:
            rtt.append(ms(t, now()))
    return {"host": host, "dns_ms": stats(dns), "tcp_ms": stats(tcp), "tls_ms": stats(tls),
            "warm_unauthenticated_post_ms": stats(rtt), "status": status}


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("-n", type=int, default=10, help="timed repetitions per path")
    ap.add_argument("--engine-n", type=int, default=5, help="engine cold starts")
    ap.add_argument("--threshold", type=float, default=0.8, help="below this probability, fall back to the LLM")
    ap.add_argument("--out", default=str(HERE / "results.json"))
    args = ap.parse_args()
    ha = HA()
    engine = ENV("PI_BIN") or shutil.which("pi")
    results = {"date": time.strftime("%Y-%m-%d %H:%M"), "host": f"{platform.system()} {platform.machine()}",
               "home_assistant": ha.label, "load_avg_at_start": round(os.getloadavg()[0], 1), "threshold": args.threshold, "network": [], "decision": [], "llm": [], "engine": [], "skipped": []}
    print("Home Assistant:", ha.label)

    def run(section, label, fn, *a):
        print(f"... {section}: {label}", flush=True)
        try:
            r = fn(*a)
            results[section].append(r)
            print(json.dumps(r))
        except Exception as e:
            results["skipped"].append(f"{section} {label}: {type(e).__name__}: {e}")
            print("    FAILED:", e)

    for host, path in (("openrouter.ai", "/api/v1/decisions"), ("opencode.ai", "/inference/systemone/v1/systemone")):
        run("network", host, bench_network, host, path, args.n)

    models = lambda var, default: [m for m in ENV(var, default).split(",") if m]
    decision, llm = [], []  # (name, url, key, path, model) and (name, base url, key, model, extra body)
    if ENV("LOCAL_DECISION_URL"):
        decision.append(("local llama.cpp", ENV("LOCAL_DECISION_URL"), None, "/v1/systemone", "laya"))
    if ENV("LOCAL_LLM_URL"):
        llm.append(("local llama.cpp", ENV("LOCAL_LLM_URL") + "/v1", None, "qwen3.5-0.8b",
                    {"chat_template_kwargs": {"enable_thinking": False}, "temperature": 0}))
    key = ENV("OPENROUTER_API_KEY")
    if key:
        base = "https://openrouter.ai/api/v1"
        decision += [("openrouter", base, key, "/decisions", m) for m in models(
            "OPENROUTER_DECISION_MODELS", "typesafe/jev-1.16,liquid/d1.3,cloudflare/clef-flash,perplexity/pplx-decider-flash-v1.3:free")]
        llm += [("openrouter", base, key, m, {"reasoning": {"effort": "none"}}) for m in models(
            "OPENROUTER_LLM_MODELS", "openai/gpt-6-luna,anthropic/claude-haiku-5.5")]
    else:
        results["skipped"].append("openrouter: OPENROUTER_API_KEY not set")
    key = ENV("OPENCODE_API_KEY")
    if key:
        base = "https://opencode.ai/inference"
        decision += [("opencode", base + "/systemone/v1", key, "/systemone", m) for m in models("OPENCODE_DECISION_MODELS", "jev-1.16,jev-1.13-free")]
        llm += [("opencode", base + "/openai/v1", key, m, {}) for m in models("OPENCODE_LLM_MODELS", "deepseek-v4.1-flash-fast")]
    else:
        results["skipped"].append("opencode: OPENCODE_API_KEY not set")
    for name, url, k, path, model in decision:
        run("decision", f"{name} {model}", bench_decision, name, url, k, path, model, ha, args)
    for name, url, k, model, extra in llm:
        run("llm", f"{name} {model}", bench_llm, name, url, k, model, extra, ha, args)
        if engine:
            run("engine", f"{name} {model}", bench_engine, engine, name, url, k, model, ha, args)
    if engine:
        v = subprocess.run([engine, "--version"], capture_output=True, text=True)
        results["engine_version"] = (v.stdout or v.stderr).strip()
    else:
        results["skipped"].append("engine: no `pi` on PATH and PI_BIN unset")
    pathlib.Path(args.out).write_text(json.dumps(results, indent=1))
    for s in results["skipped"]:
        print("SKIPPED", s)
    print("Written:", args.out)


if __name__ == "__main__":
    main()
