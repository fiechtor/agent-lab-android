"""PROTOTYPE (#32): drives the probe app on the phone with a fake model and MCP server.
Run: python3 drive.py [check ...]"""
import ast, hashlib, http.server, json, queue, socket, subprocess, sys, threading, time, traceback

W = "/data/data/nl.fiechtor.probe/files/profiles/me/workspace"
plan, seen_requests, mcp_auth = [], [], []

class Model(http.server.BaseHTTPRequestHandler):
    def log_message(self, *a): pass
    def reply(self, status, body=b"", kind="application/json"):
        self.send_response(status); self.send_header("Content-Type", kind)
        self.send_header("Content-Length", str(len(body))); self.end_headers(); self.wfile.write(body)
    def do_GET(self): self.reply(405)
    def do_DELETE(self): self.reply(405)
    def do_POST(self):
        body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        if self.path == "/mcp": return self.mcp(body)
        if self.headers.get("Authorization") != "Bearer sk-PROBE-SECRET": return self.reply(401, b'{"error":{"message":"Invalid API key"}}')
        seen_requests.append(body)
        self.send_response(200); self.send_header("Content-Type", "text/event-stream"); self.end_headers()
        def chunk(delta, finish=None):
            d = {"id": "c", "object": "chat.completion.chunk", "created": 0, "model": "test-model",
                 "choices": [{"index": 0, "delta": delta, "finish_reason": finish}]}
            self.wfile.write(f"data: {json.dumps(d)}\n\n".encode())
        chunk({"role": "assistant"})
        if body["messages"][-1]["role"] != "tool" and plan:
            name, args = plan.pop(0)
            chunk({"tool_calls": [{"index": 0, "id": f"call{time.time_ns()}", "type": "function",
                   "function": {"name": name, "arguments": json.dumps(args)}}]})
            chunk({}, "tool_calls")
        else:
            chunk({"content": "OK"}); chunk({}, "stop")
        self.wfile.write(b"data: [DONE]\n\n")
    def mcp(self, m):
        mcp_auth.append(self.headers.get("Authorization"))
        if "id" not in m: return self.reply(202)
        if m["method"] == "initialize":
            result = {"protocolVersion": m["params"]["protocolVersion"], "capabilities": {"tools": {}},
                      "serverInfo": {"name": "t", "version": "1"}}
        elif m["method"] == "tools/list":
            result = {"tools": [{"name": n, "description": n, "inputSchema": {"type": "object", "properties": {"text": {"type": "string"}}}}
                                for n in ("echo", "other")]}
        elif m["method"] == "tools/call":
            result = {"content": [{"type": "text", "text": "MCP-SAW " + m["params"]["arguments"]["text"]}]}
        else:
            return self.reply(200, json.dumps({"jsonrpc": "2.0", "id": m["id"], "error": {"code": -32601, "message": "no"}}).encode())
        self.reply(200, json.dumps({"jsonrpc": "2.0", "id": m["id"], "result": result}).encode())

model = http.server.ThreadingHTTPServer(("127.0.0.1", 8765), Model)
threading.Thread(target=model.serve_forever, daemon=True).start()
control = socket.create_server(("127.0.0.1", 8766)); control.settimeout(60)
def adb(*a): return subprocess.run(["adb", *a], check=True, capture_output=True, text=True).stdout
adb("reverse", "tcp:8765", "tcp:8765"); adb("reverse", "tcp:8766", "tcp:8766")

class Engine:
    def __init__(self, first):
        adb("shell", "am", "start", "-S", "-n", "nl.fiechtor.probe/nl.fiechtor.agent.Probe")
        self.sock, _ = control.accept(); self.sock.settimeout(120)
        self.io = self.sock.makefile("rw", encoding="utf-8")
        self.send(first); self.events = []
    def send(self, x): self.io.write(json.dumps(x) + "\n"); self.io.flush()
    def next(self):
        line = self.io.readline()
        if not line: raise RuntimeError("engine gone: " + json.dumps(self.events[-4:])[:1500])
        try: e = json.loads(line)
        except ValueError: e = {"type": "raw", "text": line.strip()}
        self.events.append(e); return e
    def request(self, command):
        self.send({"id": "r", **command})
        while True:
            e = self.next()
            if e.get("id") == "r" and e.get("type") == "response":
                assert e["success"], e
                return e.get("data")
    def prompt(self, calls, answer=None):
        """Run one prompt in which the fake model makes the given tool calls, one per turn."""
        out = {"results": [], "ui": []}
        for call in calls or [None]:
            if call: plan.append(call)
            self.send({"type": "prompt", "message": "go"})
            while True:
                e = self.next()
                if e.get("type") == "extension_ui_request":
                    out["ui"].append(e)
                    if e["method"] in ("confirm", "input", "select"):
                        self.send({"type": "extension_ui_response", "id": e["id"], **answer(e)})
                elif e.get("type") == "tool_execution_end":
                    out["results"].append(("".join(c.get("text", "") for c in e["result"]["content"]), e.get("isError")))
                elif e.get("type") == "agent_settled": break
        return out
    def close(self): self.sock.close()

def engine(args, files=None, env=None, keep=False):
    seen_requests.clear()
    return Engine({"args": args, "files": files or {}, "env": env or {}, "keep": keep})
def offered(): return [t["function"]["name"] for t in seen_requests[0].get("tools", [])]
def schema(name): return next(t["function"]["parameters"] for t in seen_requests[0]["tools"] if t["function"]["name"] == name)

OFF = ["--no-session", "--no-extensions", "--no-mcp", "--no-skills", "--no-prompt-templates", "--no-context-files"]
APP = OFF + ["--no-builtin-tools", "-e", "$AGENT/probe/dummy.js", "--system-prompt", "probe"]

def version():
    e = engine(APP)
    out = e.request({"type": "bash", "command": "\"$(readlink /proc/$PPID/exe)\" --version"})["output"]
    e.close(); return out.strip()

def auth():
    out = []
    for base, key in [("http://127.0.0.1:8765/v1", "sk-PROBE-SECRET"), ("https://openrouter.ai/api/v1", "sk-or-not-a-real-key")]:
        e = engine([]); e.close()  # make sure the pack is in place
        e = Engine({"auth": {"base": base, "key": key}})
        while True:
            m = e.next()
            if m.get("finished"): break
        out.append(f"{base}: passed={m['passed']} {m['message'].splitlines()[-1]}"); e.close()
    return "; ".join(out)

def app_flags():
    e = engine(APP); r = e.prompt([("lab_receipt", {"label": "probe"})]); e.close()
    assert offered() == ["lab_receipt"] and "LAB-" in r["results"][0][0], (offered(), r)
    return "only lab_receipt offered, receipt returned"

def files_tools():
    e = engine(OFF + ["--tools", "read,write,edit,grep,find,ls"])
    r = e.prompt([("write", {"path": "a/n.txt", "content": "needle one\n"}), ("edit", {"path": "a/n.txt", "edits": [{"oldText": "one", "newText": "two"}]}),
                  ("read", {"path": "a/n.txt"}), ("grep", {"pattern": "needle"}), ("find", {"pattern": "*.txt"}), ("ls", {"path": "a"})])
    e.close()
    assert not any(err for _, err in r["results"]) and "needle two" in r["results"][2][0] and "n.txt" in r["results"][4][0], r
    return "offered " + ",".join(offered()) + "; write, edit, read, grep, find, ls ran"

def guard():
    asked = []
    def deny(u): asked.append(u["message"].split("\n")[0]); return {"confirmed": False}
    e = engine(OFF + ["--no-builtin-tools", "-e", "$AGENT/probe/gate.js"])
    r = e.prompt([("bash", {"command": "echo ran; env | grep -c AGENT_LAB_KEY; ls /system/bin | head -1"}),
                  ("bash", {"command": "rm -rf ~"})], deny)
    e.close()
    assert r["results"][0][0].startswith("ran\n0") and len(asked) == 1 and r["results"][1][1], (r, asked)
    return f"bash ran without the key; rm -rf ~ asked ({asked[0]}) and deny blocked it"

def guard_cases():
    """The command lists from the #27 prototype, so the two engines can be compared."""
    source = subprocess.check_output(["git", "show", "27-cc-safety-net:prototype/guard/drive.py"], text=True)
    ns = {"P": "/data/data/nl.fiechtor.probe"}; ns["F"] = ns["P"] + "/files"
    for node in ast.parse(source).body:
        if isinstance(node, ast.Assign) and getattr(node.targets[0], "id", "") in ("POLICY", "BLOCK", "ALLOW"):
            exec(compile(ast.Module([node], []), "drive27", "exec"), ns)
    cases = ns["BLOCK"] + ns["ALLOW"]
    e = engine(OFF + ["--no-builtin-tools", "-e", "$AGENT/probe/gate.js"],
               {"guard/policy.json": json.dumps(ns["POLICY"]), "profiles/me/workspace/cases.json": json.dumps(cases)})
    e.send({"type": "get_state"})
    while True:
        m = e.next()
        if m.get("method") == "notify" and m.get("message", "").startswith("CASES "): break
    e.close()
    r = json.loads(m["message"][6:]); kinds = [k[0] for k in r["out"]]; n = len(ns["BLOCK"])
    digest = hashlib.sha256(json.dumps(r["out"]).encode()).hexdigest()[:12]
    return f"stopped {sum(k != 'allow' for k in kinds[:n])}/{n}, passed {sum(k == 'allow' for k in kinds[n:])}/{len(ns['ALLOW'])}, {r['ms']} ms, verdicts {digest}"

def bridge():
    spec = {"type": "object", "properties": {"text": {"type": "string"}}, "required": ["text"]}
    got = []
    def answer(u): got.append((u["title"], u.get("placeholder"))); return {"value": "BRIDGE-REPLY"}
    e = engine(OFF + ["--no-builtin-tools", "-e", "$AGENT/probe/bridge.js"],
               {"profiles/me/agent/tools.json": json.dumps([{"name": "phone_echo", "description": "echo", "parameters": spec}])},
               {"AGENT_LAB_TOOLS": "$AGENT/tools.json"})
    r = e.prompt([("phone_echo", {"text": "hi"})], answer); e.close()
    assert got and r["results"][0][0] == "BRIDGE-REPLY" and schema("phone_echo") == spec, (got, r)
    return f"tool forwarded as input request {got[0][0]}, reply returned, schema unchanged"

def mcp():
    mcp_auth.clear()
    config = {"mcpServers": {"t": {"url": "http://127.0.0.1:8765/mcp", "headers": {"Authorization": "Bearer ${MCP_TOKEN}"}, "exposure": "direct"}}}
    args = ["--no-session", "--no-extensions", "-e", "builtin:mcp", "--no-skills", "--no-prompt-templates", "--no-context-files",
            "--no-builtin-tools", "--tools", "mcp__t__echo"]
    e = engine(args, {"profiles/me/agent/mcp.json": json.dumps(config)}, {"MCP_TOKEN": "tok-PROBE"})
    time.sleep(4)
    r = e.prompt([("mcp__t__echo", {"text": "hi"})]); e.close()
    assert set(mcp_auth) == {"Bearer tok-PROBE"} and r["results"][0][0] == "MCP-SAW hi" and "mcp__t__other" not in offered(), (mcp_auth, r, offered())
    return "connected with env header; offered " + ",".join(offered()) + "; call returned"

def sessions():
    base = ["--no-extensions", "--no-mcp", "--no-skills", "--no-prompt-templates", "--no-context-files",
            "--no-builtin-tools", "-e", "$AGENT/probe/dummy.js", "--session-dir", "$AGENT/sessions"]
    e = engine(base); e.prompt([("lab_receipt", {"label": "kept"})]); first = e.request({"type": "get_state"})["sessionId"]; e.close()
    e = engine(base + ["--continue"], keep=True)
    state, messages = e.request({"type": "get_state"}), e.request({"type": "get_messages"})["messages"]
    e.prompt([]); e.close()
    assert state["sessionId"] == first and "LAB-" in json.dumps(messages) and any("LAB-" in json.dumps(m) for m in seen_requests[-1]["messages"]), (state, messages)
    return f"resumed after a restart with {len(messages)} messages, history sent to the model"

def todo():
    args = OFF + ["--no-builtin-tools", "-e", "$AGENT/probe/todo/dist-bun/index.js"]
    e = engine(args); e.prompt([])
    names = offered()
    seen_requests.clear()
    r = e.prompt([(names[0], {"action": "create", "subject": "Book the train"}), (names[0], {"action": "list"})])
    e.close()
    assert not any(err for _, err in r["results"]) and "Book the train" in r["results"][1][0], (names, r)
    ends = [x for x in e.events if x.get("type") == "tool_execution_end"]
    return (f"tool {names[0]}; create and list worked; result details keys {sorted(ends[-1]['result'].get('details', {}))}; "
            f"UI requests {sorted({u['method'] for u in r['ui']})}")

def skills():
    e = engine(OFF + ["--skill", "$AGENT/skills/probe-skill", "--tools", "read"],
               {"profiles/me/agent/skills/probe-skill/SKILL.md": "---\nname: probe-skill\ndescription: SKILL-MARKER description\n---\nDo it.\n"})
    e.prompt([]); e.close()
    assert "SKILL-MARKER" in json.dumps(seen_requests[0]["messages"]), seen_requests[0]["messages"][0]
    return "explicit skill listed in the system prompt"

checks = [version, auth, app_flags, files_tools, guard, guard_cases, bridge, mcp, sessions, todo, skills]
for check in [c for c in checks if not sys.argv[1:] or c.__name__ in sys.argv[1:]]:
    plan.clear()
    try: print(f"PASS {check.__name__}: {check()}", flush=True)
    except Exception as x:
        print(f"FAIL {check.__name__}: {type(x).__name__} {str(x)[:900]}", flush=True)
adb("shell", "am", "force-stop", "nl.fiechtor.probe"); adb("reverse", "--remove", "tcp:8765"); adb("reverse", "--remove", "tcp:8766")
