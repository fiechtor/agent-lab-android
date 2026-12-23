#!/usr/bin/env bash
# Build build/AgentLab.apk in a container. Signs with the key in $AGENTLAB_KEYSTORE_DIR if there is one.
set -euo pipefail
cd "$(dirname "$0")/.."
keys=${AGENTLAB_KEYSTORE_DIR:-$HOME/.config/agentlab}
# CI builds the image itself, to cache its layers.
[ -n "${AGENTLAB_IMAGE_READY:-}" ] || docker build --load -q --platform linux/amd64 -t agentlab-build docker >/dev/null
args=(--rm --platform linux/amd64 -v "$PWD:/src" --user "$(id -u):$(id -g)" -e HOME=/tmp -e REUSE_ENGINE_PACK="${REUSE_ENGINE_PACK:-0}")
if [ -f "$keys/release.keystore" ]; then
  args+=(-v "$keys:/keys:ro" -e KEYSTORE=/keys/release.keystore -e KEYSTORE_PASS)
  KEYSTORE_PASS=$(cat "$keys/keystore.pass"); export KEYSTORE_PASS
else
  echo "warning: no release key in $keys; signing with a throwaway debug key" >&2
fi
docker run "${args[@]}" agentlab-build ./build.sh
