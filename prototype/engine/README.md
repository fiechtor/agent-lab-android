# PROTOTYPE: Pi-Bolt 1.6.0 on Android (issue #32). Throwaway, not part of Agent Lab.

The engine pack keeps glibc, bash, certificates and terminfo from the upstream Android 0.7.2 APK and
swaps in `pi` and the package files from the `pi-bolt-linux-arm64.tar.gz` release (`swap_engine.py`).
A probe app (`nl.fiechtor.probe`, fake key) runs it; a driver on the Mac plays the model and an MCP server.

    ./build.sh 1.6.0 <pi-bolt-linux-arm64 dir> <cc-safety-net package> <opensec-pi-todo package>
    adb install -r build/probe-1.6.0.apk && python3 drive.py

Inputs used: Pi-Bolt 1.6.0 (release signature verified), cc-safety-net 2.11.0, opensec-pi-todo 2.13.2.

## Verdict
It builds and runs on the phone. All checks passed on 1.6.0: version, the app's own auth test (local
model, and TLS to openrouter.ai with a fake key giving 401), the app's engine flags, file tools, the
bash gate and guard (same 71 verdicts as 1.1.7), the tool bridge, MCP over HTTP, resumed sessions,
the todo extension and an explicit skill. The probe upgraded from 1.1.7 to 1.6.0 in place.
`tests/test_rpc.py` passes with the 1.6.0 macOS binary.

Not tried: the app's own screens, a real model, the linux-x64 binary CI uses, long sessions, memory use.

## For the build
- `swap_engine.py` does not update `assets/engine/licenses/VERSIONS.txt`, which still says 1.1.7.
- Pin the release tarball by SHA-256 next to the APK pin, and move CI to 1.6.0.
- The todo extension asks nothing of the UI over RPC; the list is in each tool result's `details.tasks`.
