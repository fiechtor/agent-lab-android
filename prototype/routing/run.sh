#!/bin/sh
# PROTOTYPE, throwaway (issue #71). One command: prototype/routing/run.sh
# LOCAL=1 also downloads llama.cpp and two small models (about 1.0 GB, macOS arm64) and measures them.
# CPU=1 keeps the local models off the GPU, closer to a phone.
set -eu
here=$(cd "$(dirname "$0")" && pwd)
if [ "${LOCAL:-}" = 1 ]; then
  cache=${CACHE:-$here/.cache}; mkdir -p "$cache/llama" "$cache/models"
  get() { [ -f "$2" ] || { curl -fL --progress-bar -o "$2.part" "$1" && mv "$2.part" "$2"; }; }
  get https://github.com/ggml-org/llama.cpp/releases/download/b13683/llama-b13683-bin-macos-arm64.tar.gz "$cache/llama.tar.gz"
  server=$cache/llama/llama-b13683/llama-server
  [ -x "$server" ] || tar -xzf "$cache/llama.tar.gz" -C "$cache/llama"
  get https://huggingface.co/ggml-org/Laya-GGUF/resolve/main/Laya-Q8_0.gguf "$cache/models/Laya-Q8_0.gguf"
  get https://huggingface.co/ggml-org/Qwen3.5-0.8B-GGUF/resolve/main/Qwen3.5-0.8B-Q4_0.gguf "$cache/models/Qwen3.5-0.8B-Q4_0.gguf"
  gpu=""; [ "${CPU:-}" = 1 ] && gpu="--device none"
  # shellcheck disable=SC2086
  "$server" -m "$cache/models/Laya-Q8_0.gguf" --host 127.0.0.1 --port 18731 -b 4096 -ub 4096 $gpu >"$cache/laya.log" 2>&1 & p1=$!
  # shellcheck disable=SC2086
  "$server" -m "$cache/models/Qwen3.5-0.8B-Q4_0.gguf" --host 127.0.0.1 --port 18732 --jinja --reasoning off -c 16384 $gpu >"$cache/qwen.log" 2>&1 & p2=$!
  trap 'kill $p1 $p2 2>/dev/null || true' EXIT
  for port in 18731 18732; do
    n=0; until curl -sf "http://127.0.0.1:$port/health" >/dev/null; do n=$((n+1)); [ $n -lt 120 ] || { echo "server on $port did not start, see $cache" >&2; exit 1; }; sleep 1; done
  done
  export LOCAL_DECISION_URL=http://127.0.0.1:18731 LOCAL_LLM_URL=http://127.0.0.1:18732
fi
python3 "$here/bench.py" "$@"
