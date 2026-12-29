#!/usr/bin/env bash
# Write the exact source of the bundled engine to <dir>, for a release to attach: Pi-Bolt (with patches/webkit.patch),
# the WebKit commit the patch applies to, and the espeak-ng phonemizer source. git verifies all by commit hash.
# The WebKit fetch is several GB and
# takes about 18 minutes, so given the tag of an earlier release, an archive of the same name is taken from there
# (checked against that release's SHA256SUMS) and only built if that fails. The names carry the version or commit.
set -euo pipefail
[ $# -ge 1 ] && [ $# -le 2 ] || { echo "usage: tools/engine-sources.sh <dir> [earlier-release-tag]" >&2; exit 2; }
previous=${2:-}
mkdir -p "$1"
out=$(cd "$1" && pwd)
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT

# archive <repository> <commit> <file name without .tar.*> <compressor> <suffix>
archive() {
  local file=$3.tar.$5
  if [ -n "$previous" ] && gh release download "$previous" -D "$work/previous-$3" -p "$file" -p SHA256SUMS &&
     (cd "$work/previous-$3" && grep -F "  $file" SHA256SUMS | sha256sum -c -); then
    mv "$work/previous-$3/$file" "$out/$file"
    return
  fi
  git init -q --bare "$work/$3"
  git -C "$work/$3" fetch -q --depth 1 "$1" "$2"
  git -C "$work/$3" archive --format=tar --prefix="$3/" "$2" | $4 > "$out/$3.tar.$5"
  rm -rf "${work:?}/$3"
  # GitHub takes release files under 2 GiB.
  test "$(wc -c < "$out/$3.tar.$5")" -lt $((2 * 1024 * 1024 * 1024)) || { echo "$3.tar.$5 is too large for a release" >&2; exit 1; }
}
# Tag pi-bolt-v1.6.0.
archive https://github.com/opensec-git/Pi-Bolt.git 93c7927623c1128f92045d83a91fb5c359e10452 pi-bolt-1.6.0-source "gzip -n" gz
archive https://github.com/oven-sh/WebKit.git d28f16e5cc234c19054d7edec2a2de5519500a1f webkit-d28f16e5cc23-source "xz -T0" xz
archive https://github.com/csukuangfj/espeak-ng.git ed530aa113046142eb5115cf2fc9157854d0ffe1 espeak-ng-ed530aa113046142eb5115cf2fc9157854d0ffe1-source "gzip -n" gz
