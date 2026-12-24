"""Desktop smoke test: real Pi-Bolt, fake provider emitting a tool call, real gate and extension execution."""
import argparse, http.server, json, os, pathlib, queue, subprocess, tempfile, threading, time
p=argparse.ArgumentParser()
p.add_argument("binary",type=pathlib.Path)
args=p.parse_args()
root=pathlib.Path(__file__).resolve().parents[1]
calls=[]
auth_headers=[]
# What the fake provider does next: the tool names it expects, a queue of tool calls, and the reply prefix.
script={"tools":["read"],"calls":[],"text":"Read back: "}
class Handler(http.server.BaseHTTPRequestHandler):
    def log_message(self,*a): pass
    def text_of(self,message):
        content=message.get("content")
        if isinstance(content,str): return content
        if isinstance(content,list):
            return "\n".join(x.get("text","") for x in content if isinstance(x,dict) and x.get("type")=="text")
        return ""
    def do_POST(self):
        body=json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        calls.append(body)
        auth_headers.append(self.headers.get("Authorization"))
        if self.headers.get("Authorization")!="Bearer dummy":
            self.send_response(401);self.send_header("Content-Type","application/json");self.end_headers();self.wfile.write(b'{"error":{"message":"Invalid API key","type":"invalid_request_error","code":"invalid_api_key"}}');return
        self.send_response(200);self.send_header("Content-Type","text/event-stream");self.end_headers()
        def chunk(delta,finish=None):
            data={"id":"chatcmpl-test","object":"chat.completion.chunk","created":int(time.time()),"model":"test-model","choices":[{"index":0,"delta":delta,"finish_reason":finish}]}
            self.wfile.write(("data: "+json.dumps(data)+"\n\n").encode())
        messages=body.get("messages",[])
        last=messages[-1] if messages else {}
        if not body.get("tools"):
            chunk({"role":"assistant"});chunk({"content":"OK"});chunk({},"stop")
        elif last.get("role")=="tool":
            chunk({"role":"assistant"});chunk({"content":script["text"]+self.text_of(last)});chunk({},"stop")
        else:
            assert sorted(x["function"]["name"] for x in body["tools"])==sorted(script["tools"]),body["tools"]
            name,arguments=script["calls"].pop(0) if script["calls"] else ("read",{"path":"note.txt"})
            chunk({"role":"assistant"})
            chunk({"tool_calls":[{"index":0,"id":"call_"+name,"type":"function","function":{"name":name,"arguments":json.dumps(arguments)}}]})
            chunk({},"tool_calls")
        self.wfile.write(b"data: [DONE]\n\n")
        self.wfile.flush()
server=http.server.ThreadingHTTPServer(("127.0.0.1",0),Handler)
threading.Thread(target=server.serve_forever,daemon=True).start()
with tempfile.TemporaryDirectory() as tmp:
    path=pathlib.Path(tmp)
    (path/"models.json").write_text(json.dumps({"providers":{"lab":{"baseUrl":f"http://127.0.0.1:{server.server_port}/v1","api":"openai-completions","apiKey":"AGENT_LAB_KEY","models":[{"id":"test-model"}]}}}))
    env=os.environ.copy();env.update(HOME=tmp,PI_CODING_AGENT_DIR=tmp,AGENT_LAB_KEY="dummy")
    executable=args.binary.resolve()
    auth=[str(executable),"auth","check","--provider","lab","--model","test-model","--json","--credentials","--no-refresh"]
    broken=json.loads(subprocess.check_output(auth,cwd=tmp,env=env,text=True))
    assert broken["status"]=="ready" and broken["credentials"]=="AGENT_LAB_KEY",broken
    models=json.loads((path/"models.json").read_text())
    models["providers"]["lab"].update(apiKey="$AGENT_LAB_KEY",authHeader=True)
    (path/"models.json").write_text(json.dumps(models))
    fixed=json.loads(subprocess.check_output(auth,cwd=tmp,env=env,text=True))
    assert fixed["status"]=="ready" and fixed["credentials"]=="dummy",fixed
    print("PASS: original configuration resolved literal key; corrected configuration resolves actual key.")
    probe=[str(executable),"--mode","json","--print","--no-session","--provider","lab","--model","test-model","--no-extensions","--no-tools","--no-mcp","--no-skills","--no-prompt-templates","--no-context-files","--system-prompt","This is a connectivity check. Reply with OK only.","Reply OK."]
    test=subprocess.run(probe,cwd=tmp,env=env,text=True,capture_output=True,timeout=45)
    events=[json.loads(line) for line in test.stdout.splitlines() if line.startswith("{")]
    print("Probe events:",[(e.get("type"),e.get("message",{}).get("stopReason")) for e in events])
    assert test.returncode==0 and any(e.get("type")=="message_end" and e.get("message",{}).get("role")=="assistant" and e.get("message",{}).get("stopReason") not in ("error","aborted",None) for e in events),test.stdout
    assert auth_headers==["Bearer dummy"],auth_headers
    # Deliberately use a wrong secret: local check still reports ready, but real provider rejects it.
    rejected=subprocess.run(probe,cwd=tmp,env=dict(env,AGENT_LAB_KEY="wrong-key"),text=True,capture_output=True,timeout=45)
    assert "401" in rejected.stdout or "Invalid API key" in rejected.stdout, (rejected.stdout,rejected.stderr)
    print("PASS: provider probe verifies actual Authorization header; bad key rejected by HTTP 401.")
    calls.clear();auth_headers.clear()
    (path/"note.txt").write_text("GATE-OK-123\n")
    (path/"AGENTS.md").write_text("AGENTS-MARKER-431\n")

    # Flags mirror Engine.start: gate loaded with -e, only granted tools exposed, --no-mcp.
    cmd=[str(executable),"--mode","rpc","--no-session","--provider","lab","--model","test-model",
         "--no-extensions","--tools","read","--no-mcp","--no-skills","--no-prompt-templates",
         "-e",str(root/"assets/gate.js"),"--system-prompt","Read note.txt when asked."]
    proc=subprocess.Popen(cmd,cwd=tmp,env=env,stdin=subprocess.PIPE,stdout=subprocess.PIPE,stderr=subprocess.PIPE,text=True,bufsize=1)
    events=queue.Queue()
    def collect():
        for l in proc.stdout:
            try: events.put(json.loads(l))
            except ValueError: print("non-json:",l[:200])
        events.put(None)
    threading.Thread(target=collect,daemon=True).start()
    def send(x):
        proc.stdin.write(json.dumps(x)+"\n");proc.stdin.flush()
    seen=[]
    gate_requests=[]
    gate_allow={"value":True}
    def on_event(e):
        if e.get("type")=="extension_ui_request" and e.get("method")=="input" and e.get("title")=="agentlab-gate:v1":
            payload=json.loads(e.get("placeholder","{}"))
            gate_requests.append(payload)
            decision={"allow":True} if gate_allow["value"] else {"allow":False,"reason":"Denied by smoke test"}
            send({"type":"extension_ui_response","id":e["id"],"value":json.dumps(decision)})
    def until(pred,timeout=45):
        stop=time.monotonic()+timeout
        while time.monotonic()<stop:
            e=events.get(timeout=max(.01,stop-time.monotonic()))
            if e is None: raise RuntimeError("Engine stopped: "+proc.stderr.read())
            seen.append(e);on_event(e)
            if pred(e):return e
        raise RuntimeError("timed out")
    try:
        send({"id":"boot","type":"get_state"})
        response=until(lambda e:e.get("id")=="boot")
        assert response["success"],response
        assert any(e.get("type")=="extension_ui_request" and e.get("method")=="notify" and e.get("message")=="agentlab-gate:ready" for e in seen),seen
        send({"id":"prompt-1","type":"prompt","message":"Read note.txt with the read tool."})
        until(lambda e:e.get("type")=="agent_settled")
        assert gate_requests and gate_requests[0]["tool"]=="read" and gate_requests[0]["args"]["path"]=="note.txt",gate_requests
        assert any(e.get("type")=="tool_execution_start" and e.get("toolName")=="read" for e in seen),seen
        result=next(e for e in seen if e.get("type")=="tool_execution_end")
        assert "GATE-OK-123" in json.dumps(result),result
        assert any(e.get("type")=="message_update" and "Read back:" in json.dumps(e) for e in seen),seen
        assert len(calls)==2,calls
        assert "AGENTS-MARKER-431" in json.dumps(calls[0]),calls[0]
        assert auth_headers==["Bearer dummy","Bearer dummy"],auth_headers

        # Refusal: the gate blocks the call and the agent's tool result carries the reason.
        gate_allow["value"]=False
        send({"id":"prompt-2","type":"prompt","message":"Try reading note.txt again."})
        until(lambda e:e.get("type")=="agent_settled")
        assert len(gate_requests)==2,gate_requests
        assert any("Denied by smoke test" in json.dumps(e) for e in seen),seen
        assert len(calls)==4,calls
        print("PASS: real Pi-Bolt boot, gate ready handshake, only read exposed, gate confirms and blocks with reason, tool result returned, second provider turn, streamed reply and agent_settled.")
        print("Gate requests:",json.dumps(gate_requests))
    finally: proc.terminate();proc.wait(timeout=10)

    # Saved sessions: a run without --no-session writes a session file, and --continue resumes it.
    session_dir=path/"sessions"
    base=[str(executable),"--mode","rpc","--provider","lab","--model","test-model","--session-dir",str(session_dir),
        "--no-extensions","--no-tools","--no-mcp","--no-skills","--no-prompt-templates",
        "-e",str(root/"assets/gate.js"),"--system-prompt","Reply briefly."]
    def rpc_run(extra,interact):
        child=subprocess.Popen(base+extra,cwd=tmp,env=env,stdin=subprocess.PIPE,stdout=subprocess.PIPE,stderr=subprocess.PIPE,text=True,bufsize=1)
        events=queue.Queue()
        def collect():
            for l in child.stdout:
                try: events.put(json.loads(l))
                except ValueError: pass
            events.put(None)
        threading.Thread(target=collect,daemon=True).start()
        def send(x):
            child.stdin.write(json.dumps(x)+"\n");child.stdin.flush()
        seen=[]
        def until(pred,timeout=60):
            stop=time.monotonic()+timeout
            while time.monotonic()<stop:
                e=events.get(timeout=max(.01,stop-time.monotonic()))
                if e is None: raise RuntimeError("Engine stopped: "+child.stderr.read())
                seen.append(e)
                if pred(e): return e
            raise RuntimeError("timed out")
        try:
            send({"id":"boot","type":"get_state"})
            until(lambda e:e.get("id")=="boot")
            interact(send,until,seen)
        finally:
            child.terminate();child.wait(timeout=10)
        return seen
    rpc_run([],lambda send,until,seen:(send({"id":"p1","type":"prompt","message":"Remember the word pineapple."}),until(lambda e:e.get("type")=="agent_settled")))
    saved=list(session_dir.rglob("*.jsonl"))
    assert len(saved)==1,saved
    resumed=rpc_run(["--continue"],lambda send,until,seen:(send({"id":"history","type":"get_messages"}),until(lambda e:e.get("id")=="history")))
    history=next(e for e in resumed if e.get("id")=="history")
    assert history["success"],history
    blob=json.dumps(history["data"]["messages"])
    assert "pineapple" in blob,blob
    print("PASS: engine saves a session file and --continue resumes it with its messages.")

    # Extension tools the app loads: the vendored todo extension, ask and the session tools.
    # Flags mirror Engine.start: gate plus each extension, and only the granted tools.
    script["tools"]=["ask","search_sessions","read_session","todo"]
    script["calls"]=[
        ("todo",{"action":"create","subject":"Book the train"}),
        ("ask",{"question":"Which colour?","choices":["Red","Blue"]}),
        ("search_sessions",{"query":"pineapple"}),
    ]
    script["text"]="Tool said: "
    extensions=[root/"assets/gate.js",root/"assets/ask.js",root/"assets/sessions.js",root/"assets/todo/dist-bun/index.js"]
    cmd=[str(executable),"--mode","rpc","--no-session","--provider","lab","--model","test-model",
         "--no-extensions","--tools","ask,search_sessions,read_session,todo","--no-mcp","--no-skills","--no-prompt-templates"]
    for extension in extensions: cmd+= ["-e",str(extension)]
    cmd += ["--system-prompt","Use the tools."]
    proc=subprocess.Popen(cmd,cwd=tmp,env=env,stdin=subprocess.PIPE,stdout=subprocess.PIPE,stderr=subprocess.PIPE,text=True,bufsize=1)
    events=queue.Queue()
    def collect_extensions():
        for l in proc.stdout:
            try: events.put(json.loads(l))
            except ValueError: print("non-json:",l[:200])
        events.put(None)
    threading.Thread(target=collect_extensions,daemon=True).start()
    def send_extension(x):
        proc.stdin.write(json.dumps(x)+"\n");proc.stdin.flush()
    seen=[]
    ask_requests=[]
    session_requests=[]
    def on_event(e):
        if e.get("type")!="extension_ui_request" or e.get("method")!="input": return
        if e.get("title")=="agentlab-gate:v1":
            send_extension({"type":"extension_ui_response","id":e["id"],"value":json.dumps({"allow":True})})
        elif e.get("title")=="agentlab-ask:v1":
            ask_requests.append(json.loads(e["placeholder"]))
            send_extension({"type":"extension_ui_response","id":e["id"],"value":"Blue"})
        elif e.get("title")=="agentlab-sessions:v1":
            session_requests.append(json.loads(e["placeholder"]))
            send_extension({"type":"extension_ui_response","id":e["id"],"value":"CANNED SESSION TEXT"})
    def until_extension(pred,timeout=60):
        stop=time.monotonic()+timeout
        while time.monotonic()<stop:
            e=events.get(timeout=max(.01,stop-time.monotonic()))
            if e is None: raise RuntimeError("Engine stopped: "+proc.stderr.read())
            seen.append(e);on_event(e)
            if pred(e): return e
        raise RuntimeError("timed out")
    try:
        send_extension({"id":"boot","type":"get_state"})
        until_extension(lambda e:e.get("id")=="boot")
        for prompt in ["Create a task.","Ask me.","Search my sessions."]:
            send_extension({"id":"p","type":"prompt","message":prompt})
            until_extension(lambda e:e.get("type")=="agent_settled")
        assert ask_requests and ask_requests[0]["question"]=="Which colour?" and ask_requests[0]["choices"]==["Red","Blue"],ask_requests
        assert session_requests and session_requests[0]["tool"]=="search_sessions" and session_requests[0]["params"]["query"]=="pineapple",session_requests
        todo_end=next(e for e in seen if e.get("type")=="tool_execution_end" and e.get("toolName")=="todo")
        assert todo_end["result"]["details"]["tasks"][0]["subject"]=="Book the train",todo_end
        assert any(e.get("type")=="tool_execution_end" and e.get("toolName")=="ask" and "Blue" in json.dumps(e) for e in seen),seen
        assert any(e.get("type")=="tool_execution_end" and e.get("toolName")=="search_sessions" and "CANNED SESSION TEXT" in json.dumps(e) for e in seen),seen
        print("PASS: todo extension loads and returns details.tasks, ask and session tools bridge to the client and their answers reach the model.")
    finally: proc.terminate();proc.wait(timeout=10)
server.shutdown()
