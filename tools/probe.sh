#!/usr/bin/env bash
# Build the probe app (nl.fiechtor.probe) from a commit and install it on the emulator.
# The commit is exported to a scratch directory and patched there; the checkout is never edited.
set -euo pipefail

usage() { echo "usage: tools/probe.sh [--fresh] [--build-only] [--wake-bench] <ref>   # committed work only; --fresh uninstalls first" >&2; exit 2; }
fresh= wake_bench= install=1
while [ $# -gt 0 ]; do
  case $1 in
    --fresh) fresh=1 ;;
    --build-only) install= ;;
    --wake-bench) wake_bench=1 ;;
    -*) usage ;;
    *) break ;;
  esac
  shift
done
[ $# = 1 ] || usage

tools=$(cd "$(dirname "$0")" && pwd)
repo=$(dirname "$tools")
commit=$(git -C "$repo" rev-parse --verify "$1^{commit}")
main=$(git -C "$repo" worktree list --porcelain | sed -n '1s/^worktree //p')
cache=${AGENTLAB_CACHE:-$HOME/.cache/agentlab}/probe
# An empty key directory: docker-build.sh then cannot pick up the release key.
mkdir -p "$cache/inputs" "$cache/no-release-key"
python3 "$tools/dummy_provider.py" --certs

tree=$(mktemp -d "$cache/tree.XXXXXX")
trap 'rm -rf "${tree:?}"' EXIT
git -C "$repo" archive "$commit" | tar -x -C "$tree"
mkdir -p "$tree/build"
# The signing key build.sh generates on the first build; reusing it lets one probe upgrade another.
signer=debug.keystore
[ ! -f "$cache/$signer" ] || cp "$cache/$signer" "$tree/build/$signer"
inputs=(upstream.apk pi-bolt-linux-arm64-1.6.0.tar.gz)
for f in "${inputs[@]}"; do
  for from in "$cache/inputs/$f" "$main/build/$f"; do
    [ -f "$from" ] && { cp -c "$from" "$tree/build/$f" 2>/dev/null || cp "$from" "$tree/build/$f"; break; }
  done
done
# The libraries, their dex and the wake word models, so a probe build does not download or dex them again.
for d in deps deps-out models; do
  for from in "$cache/inputs/$d" "$main/build/$d"; do
    [ -d "$from" ] && { cp -R "$from" "$tree/build/$d"; break; }
  done
done
cp "$cache/tls/ca.pem" "$tree/probe-ca.pem"
# The probe app's own Java HTTPS clients (decisions and MCP) trust the same throwaway CA
# as the bundled engine. This is probe-only; release builds keep the normal trust store.
mkdir -p "$tree/res/xml" "$tree/res/raw"
cp "$tree/probe-ca.pem" "$tree/res/raw/probe_ca"
cat > "$tree/res/xml/network_security_config.xml" <<'XML'
<?xml version="1.0" encoding="utf-8"?>
<network-security-config>
  <base-config cleartextTrafficPermitted="true">
    <trust-anchors>
      <certificates src="system"/>
      <certificates src="user"/>
      <certificates src="@raw/probe_ca"/>
    </trust-anchors>
  </base-config>
  <domain-config cleartextTrafficPermitted="true">
    <domain includeSubdomains="true">10.0.2.2</domain>
    <domain includeSubdomains="true">localhost</domain>
    <domain includeSubdomains="true">127.0.0.1</domain>
    <trust-anchors>
      <certificates src="system"/>
      <certificates src="user"/>
      <certificates src="@raw/probe_ca"/>
    </trust-anchors>
  </domain-config>
</network-security-config>
XML

cd "$tree"
# patch <file> <python expression on s>: fails if it changes nothing, so a moved line cannot go unnoticed.
patch() {
  python3 - "$1" "$2" <<'PY'
import pathlib, re, sys
p = pathlib.Path(sys.argv[1]); s = p.read_text(); new = eval(sys.argv[2])
if new == s: sys.exit("probe patch no longer applies to %s: %s" % (sys.argv[1], sys.argv[2]))
p.write_text(new)
PY
}
# Package, class names that were relative to it, any provider authorities, label, run-as.
patch AndroidManifest.xml "s.replace('package=\"nl.fiechtor.agent\"', 'package=\"nl.fiechtor.probe\"')"
patch AndroidManifest.xml "s.replace('android:name=\".', 'android:name=\"nl.fiechtor.agent.')"
patch AndroidManifest.xml "s.replace('android:label=\"Agent Lab\"', 'android:label=\"Agent Lab Probe\"')"
patch AndroidManifest.xml "s.replace('<application ', '<application android:debuggable=\"true\" ')"
patch AndroidManifest.xml "s.replace('<application ', '<application android:networkSecurityConfig=\"@xml/network_security_config\" ')"
python3 - <<'PY'
import pathlib
p = pathlib.Path("AndroidManifest.xml")
p.write_text(p.read_text().replace('android:authorities="nl.fiechtor.agent', 'android:authorities="nl.fiechtor.probe'))
PY
# The engine's relocated prefix, and trust for the dummy provider's CA.
patch prepare_engine.py "s.replace('new=b\"nl.fiechtor.agent\"', 'new=b\"nl.fiechtor.probe\"')"
patch prepare_engine.py "re.sub(r'(?m)^(for f in m\\[\"files\"\\]: emit.*)$', r'\\1\\n(out/\"assets/engine/files/etc/ssl/certs/ca-certificates.crt\").open(\"ab\").write((root/\"probe-ca.pem\").read_bytes())', s)"
# Probe-only wake word WAV harness: never compiled into the normal app or release APK.
if [ -n "$wake_bench" ]; then
  [ -d tools/wake-bench/src ] || { echo "tools/wake-bench/src is missing" >&2; exit 2; }
  cp -R tools/wake-bench/src/. src/
  patch AndroidManifest.xml "s.replace('</application>', '    <receiver android:name=\"nl.fiechtor.agent.WakeBenchReceiver\" android:exported=\"true\"><intent-filter><action android:name=\"nl.fiechtor.agent.WAKE_BENCH\"/></intent-filter></receiver>\n  </application>')"
fi

AGENTLAB_KEYSTORE_DIR="$cache/no-release-key" tools/docker-build.sh

cp "build/$signer" "$cache/$signer"
for f in "${inputs[@]}"; do [ -f "$cache/inputs/$f" ] || cp "build/$f" "$cache/inputs/$f"; done
for d in deps deps-out models; do
  [ ! -d "build/$d" ] || { rm -rf "${cache:?}/inputs/$d"; cp -R "build/$d" "$cache/inputs/$d"; }
done
apk=$cache/probe.apk   # one file: each is about 100 MB
cp build/AgentLab.apk "$apk"
echo "built $apk from ${commit:0:9}"
[ -n "$install" ] || exit 0

[ -z "$fresh" ] || "$tools/emulator.sh" adb uninstall nl.fiechtor.probe || true
"$tools/emulator.sh" adb install -r -d "$apk"
"$tools/emulator.sh" adb shell am start -n nl.fiechtor.probe/nl.fiechtor.agent.MainActivity
