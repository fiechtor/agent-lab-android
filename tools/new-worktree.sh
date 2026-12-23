#!/usr/bin/env bash
# Create .worktrees/<issue>-<desc>[-<number>] on a branch of the same name, seeded from the main checkout.
set -euo pipefail

usage() { echo "usage: tools/new-worktree.sh <issue-number> <short-kebab-desc> [number]" >&2; exit 2; }
[ $# -ge 2 ] && [ $# -le 3 ] || usage
[[ $1 =~ ^[0-9]+$ ]] || usage
[[ $2 =~ ^[a-z0-9]+(-[a-z0-9]+)*$ ]] || usage
[[ ${3:-1} =~ ^[0-9]+$ ]] || usage
name=$1-$2${3:+-$3}

# The first entry is always the main checkout, wherever this is run from.
main=$(git worktree list --porcelain | sed -n '1s/^worktree //p')
dir=$main/.worktrees/$name
git -C "$main" worktree add "$dir" -b "$name" master

# Untracked files the build needs. `cp -c` makes an APFS copy-on-write clone: instant, no extra space,
# and unlike a hard link, writing to the copy leaves the original alone.
clone() {
  [ -e "$main/$1" ] || return 0
  mkdir -p "$(dirname "$dir/$1")"
  cp -cR "$main/$1" "$dir/$1" 2>/dev/null || { rm -rf "${dir:?}/$1"; cp -R "$main/$1" "$dir/$1"; }
  echo "copied $1"
}
clone build/debug.keystore
clone build/upstream.apk
clone build/engine-pack
[ -e "$main/build/debug.keystore" ] || echo "warning: no build/debug.keystore in the main checkout; an APK built here will not upgrade the installed app" >&2

echo "$dir"
