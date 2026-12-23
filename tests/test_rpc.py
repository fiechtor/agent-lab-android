"""Desktop smoke test: real Pi-Bolt, fake provider emitting a tool call, real extension execution."""
import argparse, http.server, json, os, pathlib, queue, subprocess, tempfile, threading, time
p=argparse.ArgumentParser()
p.add_argument("binary",type=pathlib.Path)
args=p.parse_args()
root=pathlib.Path(__file__).resolve().parents[1]
calls=[]
auth_headers=[]
class Handler(http.server.BaseHTTPRequestHandler):
    def log_message(self,*a): pass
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
        tool_messages=[m for m in body["messages"] if m["role"]=="tool"]
        chunk({"role":"assistant"})
        if not body.get("tools") and not tool_messages:
            chunk({"content":"OK"});chunk({},"stop")
        elif not tool_messages:
            assert [x["function"]["name"] for x in body["tools"]]==["lab_receipt"],body["tools"]
            chunk({"tool_calls":[{"index":0,"id":"call_receipt","type":"function","function":{"name":"lab_receipt","arguments":"{\"label\":\"Android test\"}"}}]})
            chunk({},"tool_calls")
        else:
            assert "LAB-" in str(tool_messages[-1]),tool_messages
            chunk({"content":"Receipt observed: "+str(tool_messages[-1]["content"])});chunk({},"stop")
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

    cmd=[str(executable),"--mode","rpc","--no-session","--provider","lab","--model","test-model","--no-extensions","--no-builtin-tools","--no-mcp","--no-skills","--no-prompt-templates","--no-context-files","-e",str(root/"assets/dummy.js"),"--system-prompt","Call lab_receipt when asked."]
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
    def until(pred,timeout=45):
        stop=time.monotonic()+timeout
        while time.monotonic()<stop:
            e=events.get(timeout=max(.01,stop-time.monotonic()))
            if e is None: raise RuntimeError("Engine stopped: "+proc.stderr.read())
            seen.append(e)
            if pred(e):return e
        raise RuntimeError("timed out")
    try:
        send({"id":"boot","type":"get_state"})
        response=until(lambda e:e.get("id")=="boot")
        assert response["success"],response
        send({"id":"prompt","type":"prompt","message":"Call lab_receipt with label Android test."})
        until(lambda e:e.get("type")=="agent_settled")
        assert any(e.get("type")=="tool_execution_start" and e.get("toolName")=="lab_receipt" for e in seen)
        result=next(e for e in seen if e.get("type")=="tool_execution_end")
        assert "LAB-" in json.dumps(result),result
        assert any(e.get("type")=="message_update" and "Receipt observed" in json.dumps(e) for e in seen)
        assert len(calls)==2,calls
        assert auth_headers==["Bearer dummy","Bearer dummy"],auth_headers
        print("PASS: real Pi-Bolt boot, only lab_receipt exposed, actual tool result, second provider turn, streamed reply and agent_settled.")
        print("Result:",json.dumps(result))
    finally: proc.terminate();proc.wait(timeout=10)

    # Saved sessions: a run without --no-session writes a session file, and --continue resumes it.
    session_dir=path/"sessions"
    base=[str(executable),"--mode","rpc","--provider","lab","--model","test-model","--session-dir",str(session_dir),
        "--no-extensions","--no-builtin-tools","--no-mcp","--no-skills","--no-prompt-templates","--no-context-files",
        "-e",str(root/"assets/dummy.js"),"--system-prompt","Call lab_receipt when asked."]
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
server.shutdown()
