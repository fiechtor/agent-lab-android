#!/usr/bin/env bash
# Run tests/test_rpc.py against the pinned Pi-Bolt, downloaded once. The Node `pi` cannot load the todo extension.
set -euo pipefail
cd "$(dirname "$0")/.."
case $(uname -s)-$(uname -m) in
  Darwin-arm64) asset=pi-bolt-darwin-arm64.tar.gz sha=7c8eede27b9900aaac7c4ce394a5717286d550fa9e185dfa13c61196ef8e94b6 ;;
  Linux-x86_64) asset=pi-bolt-linux-x64.tar.gz sha=04d6f9b286ebef98944b4ea66c4d0de2336e6a14d47c43a6da5406fd49962421 ;;
  *) echo "no pinned Pi-Bolt for this host" >&2; exit 1 ;;
esac
dir=${AGENTLAB_CACHE:-$HOME/.cache/agentlab}/pi-bolt-1.6.0
if [ ! -f "$dir/.unpacked" ]; then
  mkdir -p "$dir/pi"
  curl -fsSL --retry 2 -o "$dir/$asset" "https://github.com/opensec-git/Pi-Bolt/releases/download/pi-bolt-v1.6.0/$asset"
  echo "$sha  $dir/$asset" | shasum -a 256 -c -
  tar -xzf "$dir/$asset" -C "$dir/pi"
  touch "$dir/.unpacked"
fi
binary=$(find "$dir/pi" -type f \( -name pi -o -name pi-bolt \) -perm -u+x | head -1)
python3 tests/test_rpc.py "$binary"
