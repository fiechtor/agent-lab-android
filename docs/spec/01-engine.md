# Engine

Ship Pi-Bolt 1.6.0 (Pi 1.10.0), pinned and updated by hand (#30, #32).

- Keep glibc, bash, certificates and terminfo from the Android 0.7.2 APK. Take `pi` and the package files from `pi-bolt-linux-arm64.tar.gz` of release `pi-bolt-v1.6.0` and rewrite the interpreter path in place. `prototype/engine/swap_engine.py` on branch `32-engine-latest` does this.
- Pin that tarball by SHA-256 beside the APK pin. Change `packFingerprint` so an upgrade re-extracts the pack.
- Move CI's smoke test to 1.6.0 (the linux-x64 binary has not been tried).
- Update the licence files in the APK: `VERSIONS.txt` and the engine's notices.

## Release sources

A release attaches the current Android engine source archive **and the exact engine source**: Pi-Bolt at tag `pi-bolt-v1.6.0`, and WebKit at commit `d28f16e5cc234c19054d7edec2a2de5519500a1f` with `patches/webkit.patch`. The engine links a modified JavaScriptCore (LGPL-2.0). The WebKit source is large and not measured; check it against GitHub's limit per release file. Update `release.yml`, `AGENTS.md` and `README.md` to match.

## Verified on the phone (#32)

Auth test, engine flags, file tools, bash with gate and guard, tool bridge, MCP over HTTP, resumed sessions, todo extension 2.13.2, an explicit skill, upgrade from 1.1.7. Not tried: the app's own screens, a real model, long sessions, memory use.
