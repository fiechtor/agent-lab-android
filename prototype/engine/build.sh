#!/usr/bin/env bash
# PROTOTYPE (#32): builds build/probe-<version>.apk under nl.fiechtor.probe (same length as the real id).
#   ./build.sh <version> <unpacked pi-bolt dir, or "stock"> <unpacked cc-safety-net> <unpacked opensec-pi-todo>
set -euo pipefail
cd "$(dirname "$0")"
version=$1; engine=$2; guard=$3; todo=$4; root=$(cd ../.. && pwd); tree=$PWD/build/tree
rm -rf "$tree"; mkdir -p "$tree/build" "$tree/assets/probe/ccsn" "$tree/assets/probe/todo" "$tree/src/nl/fiechtor/agent"
cp -R "$root/build.sh" "$root/version.txt" "$root/res" "$root/tools" "$root/docker" "$root/prepare_engine.py" "$tree/"
cp "$root/build/upstream.apk" "$tree/build/"
# Keep one debug key so one probe build upgrades another.
[ -f build/debug.keystore ] && cp build/debug.keystore "$tree/build/"
sed -i '' 's/nl\.fiechtor\.agent/nl.fiechtor.probe/' "$tree/prepare_engine.py"
python3 "$tree/prepare_engine.py" "$tree/build/upstream.apk" >/dev/null
[ "$engine" = stock ] || python3 -I swap_engine.py "$tree/build/engine-pack" "$engine" "$version"
cp app/AndroidManifest.xml "$tree/"
cp app/Probe.java "$tree/src/nl/fiechtor/agent/"
python3 -I - "$root/src/nl/fiechtor/agent/Engine.java" "$tree/src/nl/fiechtor/agent/Engine.java" app/probe_method.java <<'PY'
import sys
src,dst,method=sys.argv[1:]
text=open(src).read()
open(dst,'w').write(text[:text.index('    void start(Config cfg)')]+open(method).read())
PY
cp app/gate.js app/bridge.js "$root/assets/dummy.js" "$tree/assets/probe/"
cp -R "$guard/dist/api.js" "$guard/dist/pi" "$guard/dist/chunks" "$tree/assets/probe/ccsn/"
echo '{"type":"module"}' > "$tree/assets/probe/ccsn/package.json"
cp -R "$todo/." "$tree/assets/probe/todo/"
REUSE_ENGINE_PACK=1 AGENTLAB_KEYSTORE_DIR=/nonexistent "$tree/tools/docker-build.sh" >build/$version.log 2>&1 || { tail -30 build/$version.log; exit 1; }
cp "$tree/build/debug.keystore" build/
cp "$tree/build/AgentLab.apk" "build/probe-$version.apk"
ls -l "build/probe-$version.apk"
