#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
docker run --rm --platform linux/amd64 -v "$PWD:/src" --user "$(id -u):$(id -g)" -e HOME=/tmp agentlab-build ./build.sh
adb install -r build/voiceproto.apk
adb shell am start -n nl.fiechtor.voiceproto/.Proto
