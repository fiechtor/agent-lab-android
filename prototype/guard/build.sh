#!/usr/bin/env bash
# PROTOTYPE (#27): builds build/probe.apk, a copy of the engine under its own app id (nl.fiechtor.probe,
# same length as the real one). Needs the cc-safety-net package unpacked at $1.
set -euo pipefail
cd "$(dirname "$0")"
pkg=$1; root=$(cd ../.. && pwd); tree=$PWD/build/tree
rm -rf "$tree"; mkdir -p "$tree/build" "$tree/assets/ccsn" "$tree/src/nl/fiechtor/agent"
cp -R "$root/build.sh" "$root/version.txt" "$root/res" "$root/tools" "$root/docker" "$root/prepare_engine.py" "$tree/"
cp "$root/build/upstream.apk" "$tree/build/"
sed -i '' 's/nl\.fiechtor\.agent/nl.fiechtor.probe/' "$tree/prepare_engine.py"
cp app/AndroidManifest.xml "$tree/"
cp app/Probe.java "$tree/src/nl/fiechtor/agent/"
python3 - "$root/src/nl/fiechtor/agent/Engine.java" "$tree/src/nl/fiechtor/agent/Engine.java" app/probe_method.java <<'PY'
import sys
src,dst,method=sys.argv[1:]
text=open(src).read()
open(dst,'w').write(text[:text.index('    void start(Config cfg)')]+open(method).read())
PY
cp app/gate.js "$tree/assets/"
cp -R "$pkg/dist/api.js" "$pkg/dist/pi" "$pkg/dist/chunks" "$tree/assets/ccsn/"
echo '{"type":"module"}' > "$tree/assets/ccsn/package.json"
AGENTLAB_KEYSTORE_DIR=/nonexistent "$tree/tools/docker-build.sh"
cp "$tree/build/AgentLab.apk" build/probe.apk
