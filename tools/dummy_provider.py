#!/usr/bin/env python3
"""An OpenAI-compatible HTTPS provider for bench checks, scripted by the message you type in the app.

  call <tool> <json arguments>   answer with that tool call (one per line for several)
  slow <seconds>                 wait before answering
  hold <seconds>                 pause after the thinking and again before the answer or calls are finished
  stream <lines>                 reply with that many numbered lines, a few at a time
  usage <tokens>                 report that many prompt tokens, to make the engine compact
  think <text>                   reasoning_content before the reply or its calls
  say <text>                     text before the calls
  markdown                       end with a reply that has a heading, list, table and code block
  find <string>                  say whether the request (system prompt, history) contains <string>
  anything else                  a fixed greeting
" ;; " stands for a newline, which the app's test driver cannot type.
A tool result is echoed back as text. Each request's reasoning fields are printed as thinking={...}.

The throwaway CA and server certificate live in $AGENTLAB_CACHE/probe/tls (default ~/.cache/agentlab);
tools/probe.sh adds that CA to the probe app's trust bundle. `--certs` only creates them.
"""
import argparse, http.server, json, os, pathlib, re, ssl, subprocess, sys, tempfile, time

KEY = "dummy-secret"
MARKDOWN = """## Done

Some **bold**, `code` and a [link](https://example.com).

- one
- two

| Tool | Result |
|---|---|
| read | ok |

```sh
echo hello
```
"""
CACHE = pathlib.Path(os.environ.get("AGENTLAB_CACHE") or pathlib.Path.home() / ".cache/agentlab")
TLS = CACHE / "probe/tls"

def certs():
    if (TLS / "server.pem").exists():
        return
    TLS.mkdir(parents=True, exist_ok=True)
    def openssl(*args):
        subprocess.run(["openssl", *args], cwd=TLS, check=True, capture_output=True)
    (TLS / "ca.cnf").write_text("[req]\ndistinguished_name=dn\nprompt=no\nx509_extensions=v3\n[dn]\nCN=AgentLab probe CA\n"
                                "[v3]\nbasicConstraints=critical,CA:TRUE\nkeyUsage=critical,keyCertSign\nsubjectKeyIdentifier=hash\n")
    (TLS / "server.ext").write_text("basicConstraints=CA:FALSE\nkeyUsage=digitalSignature,keyEncipherment\n"
                                    "extendedKeyUsage=serverAuth\nsubjectAltName=IP:10.0.2.2,IP:127.0.0.1\n"
                                    "authorityKeyIdentifier=keyid\n")
    openssl("req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "3650", "-config", "ca.cnf", "-keyout", "ca.key", "-out", "ca.pem")
    openssl("req", "-newkey", "rsa:2048", "-nodes", "-subj", "/CN=10.0.2.2", "-keyout", "server.key", "-out", "server.csr")
    openssl("x509", "-req", "-in", "server.csr", "-CA", "ca.pem", "-CAkey", "ca.key", "-CAcreateserial", "-days", "3650",
            "-extfile", "server.ext", "-out", "server.pem")

def text_of(message):
    content = message.get("content")
    if isinstance(content, str):
        return content
    return "\n".join(x.get("text", "") for x in content or [] if isinstance(x, dict) and x.get("type") == "text")

class Handler(http.server.BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def do_POST(self):
        body = json.loads(self.rfile.read(int(self.headers.get("Content-Length", "0"))))
        messages = body.get("messages") or [{}]
        last = messages[-1]
        text = text_of(last)
        tools = [x["function"]["name"] for x in body.get("tools", [])]
        auth = self.headers.get("Authorization")
        # Never print the header: a mistyped setup could send a real key here.
        thinking = {k: v for k, v in body.items() if k in ("reasoning", "reasoning_effort", "thinking", "enable_thinking")}
        print("REQUEST %s role=%s auth=%s thinking=%s tools=%s text=%r" % (
            self.path, last.get("role"), "none" if not auth else "ok" if auth == "Bearer " + KEY else "wrong",
            json.dumps(thinking), ",".join(tools), text[:300]), flush=True)

        asked = next((text_of(m) for m in reversed(messages) if m.get("role") == "user"), "").replace(" ;; ", "\n")
        text = text.replace(" ;; ", "\n")
        calls, reply, think, say = [], "Hello from the dummy provider.", None, None
        if last.get("role") == "tool":
            reply = "The tool said: " + text[:600]
        else:
            think = re.search(r"^\s*think\s+(.+)$", text, re.M)
            say = re.search(r"^\s*say\s+(.+)$", text, re.M)
            for name, arguments in re.findall(r"^\s*call\s+(\S+)\s+(\{.*\})\s*$", text, re.M):
                try:
                    calls.append((name, json.loads(arguments)))
                except ValueError as e:
                    reply = "Bad JSON for %s: %s" % (name, e)
            slow = re.search(r"\bslow\s+(\d+)", text)
            if slow:
                time.sleep(int(slow.group(1)))
            needle = re.search(r"\bfind\s+(\S+)", text)
            if needle:
                elsewhere = json.dumps(body.get("messages", [])[:-1])
                reply = "%s %s" % (needle.group(1), "seen" if needle.group(1) in elsewhere else "missing")
            missing = [n for n, _ in calls if n not in tools]
            if missing:
                calls, reply = [], "Not offered: %s. Offered: %s" % (", ".join(missing), ", ".join(tools))
        if not calls and re.search(r"^\s*markdown\s*$", asked, re.M):
            reply = MARKDOWN

        self.send_response(200)
        self.send_header("Content-Type", "text/event-stream")
        self.end_headers()

        held = re.search(r"^\s*hold\s+(\d+)", text, re.M)
        lines = re.search(r"^\s*stream\s+(\d+)", text, re.M)
        used = re.search(r"^\s*usage\s+(\d+)", asked, re.M)

        def chunk(delta, finish=None):
            data = {"id": "chatcmpl-dummy", "object": "chat.completion.chunk", "created": int(time.time()),
                    "model": body.get("model"), "choices": [{"index": 0, "delta": delta, "finish_reason": finish}]}
            if finish and used:
                data["usage"] = {"prompt_tokens": int(used.group(1)), "completion_tokens": 1, "total_tokens": int(used.group(1)) + 1}
            self.wfile.write(("data: " + json.dumps(data) + "\n\n").encode())

        def hold():
            if held:
                self.wfile.flush()
                time.sleep(int(held.group(1)))

        chunk({"role": "assistant"})
        if think:
            chunk({"reasoning_content": think.group(1)})
            hold()
        if calls:
            if say:
                chunk({"content": say.group(1)})
            chunk({"tool_calls": [{"index": i, "id": "call_%d_%d" % (len(messages), i), "type": "function",
                                   "function": {"name": n, "arguments": json.dumps(a)}} for i, (n, a) in enumerate(calls)]})
            hold()
            chunk({}, "tool_calls")
        else:
            if lines:
                for i in range(int(lines.group(1))):
                    chunk({"content": "streamed line %d of the reply\n\n" % (i + 1)})
                    if i % 5 == 4:
                        self.wfile.flush()
                        time.sleep(0.1)
            else:
                chunk({"content": reply})
            hold()
            chunk({}, "stop")
        self.wfile.write(b"data: [DONE]\n\n")
        self.wfile.flush()

def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--port", type=int, default=8787)
    parser.add_argument("--certs", action="store_true", help="create the certificates and exit")
    args = parser.parse_args()
    certs()
    if args.certs:
        return
    # Loopback only: the emulator reaches it as 10.0.2.2.
    server = http.server.ThreadingHTTPServer(("127.0.0.1", args.port), Handler)
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.load_cert_chain(TLS / "server.pem", TLS / "server.key")
    server.socket = context.wrap_socket(server.socket, server_side=True)
    print("base URL https://10.0.2.2:%d/v1  key %s  any model ID" % (args.port, KEY), flush=True)
    server.serve_forever()

if __name__ == "__main__":
    main()
