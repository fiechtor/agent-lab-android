# Agent Lab – Android Pi-Bolt proof of concept

Standalone ARM64 Android application demonstrating a real local Pi-Bolt runtime, with a remote OpenAI-compatible inference provider and one local extension tool. No Termux deployment, MCP, root, or background listener.

## Test
1. Install AgentLab.apk on a primary-user ARM64 Android 9+ device. Android may ask permission to install from the downloading application because this APK is debug-signed. Install only if you trust this prototype.
2. Open Settings. Choose OpenRouter, OpenCode Go, or Custom (HTTPS OpenAI Chat Completions endpoint); enter a valid model ID and API key. Model presets are examples, change them if not available with the provider.
3. Tap **Test authentication** to validate the current (unsaved) fields. Pi runs `auth check --provider lab --model <model> --json --credentials --no-refresh` privately, compares its resolved credential against the input, then makes one small inference request through an isolated Pi-Bolt process. Neither the resolved credential nor raw diagnostic output is displayed or logged. A passed local check alone does not establish provider acceptance. Then tap Save & start engine. Wait for "Engine ready" (the local RPC startup check, not a provider connectivity check).
4. Type a normal chat message or tap "Test local tool". Ask for lab_receipt with a label. A successful turn displays a tool call, tool result including LAB-..., and a follow-up assistant response.
5. New clears the conversation and restarts the runtime. Stop aborts an active response. Changing provider resets the conversation.

Network access is required for cloud inference. Keys are encrypted with Android Keystore when stored and passed to the subprocess as an environment variable, not placed in models.json (which references "$AGENT_LAB_KEY"). The configured provider receives messages and tool output. No chat persistence in this POC.

## Build
Requires Python 3.12+, Java/JDK (or ECJ via ECJ_JAR), Android SDK API 35, build tools 35.0.0, curl, zip and keytool.
```sh
export ANDROID_SDK_ROOT=/path/to/sdk
./build.sh
```
Or, with only Docker installed: `tools/docker-build.sh`.
With the native `./build.sh` only, you can override ANDROID_JAR, BUILD_TOOLS_DIR, PI_BOLT_APK or PI_BOLT_ENGINE; `tools/docker-build.sh` does not pass them into the container. The build downloads two pinned files: the upstream Pi-Bolt Android 0.7.2 APK (SHA-256 and signing certificate verified), for glibc, bash, certificates and terminfo, and the Pi-Bolt 1.6.0 linux-arm64 release (SHA-256 verified), for the engine executable and Pi package files. It relocates fixed-length application ID paths to nl.fiechtor.agent, rewrites the engine's program interpreter path, and includes the notices. No upstream Android UI code is used. Builds are signed with `~/.config/agentlab/release.keystore` when present, otherwise with a generated debug key; only the same key can install over an existing app.

The engine runs directly from Android's nativeLibraryDir (APK extraction), with a private symlink farm for the runtime libraries and package data. Native glibc DNS configuration is copied from the Android active network. The engine is ARM64 only and uses the primary Android user path. See upstream contract: https://github.com/opensec-git/Pi-Bolt/blob/android-v0.7.2/android/engine/CONTRACT.md

## Architecture
- MainActivity.java: original non-Material chat/settings UI, streaming events, tool cards, abort and session lifecycle.
- Engine.java: runtime setup, provider models.json, child process JSON-lines RPC.
- SecretStore.java: AES-GCM Android Keystore-backed provider key encryption.
- assets/dummy.js: genuine Pi extension with one random local test receipt tool; built-ins, discovered extensions, skills, and MCP are disabled.
- prepare_engine.py: reproducible native pack assembly and same-length prefix relocation.

## Verification and limitations
- Signed APK, archive integrity, manifest, native ABI, asset completeness verified. Version 0.1.1 was signed using the original 0.1.0 certificate for in-place upgrades.
- Regression: reproduced literal AGENT_LAB_KEY credential resolution, verified the corrected $AGENT_LAB_KEY, confirmed the actual Authorization header on the mock provider for RPC chat and one-shot test, and confirmed rejection of a deliberately wrong key with HTTP 401.
- Host-side smoke test: Pi-Bolt 1.6.0 on Linux x64 or macOS (separate from the APK engine) conversed with mock SSE provider; confirmed exact single tool exposure, local receipt execution, tool result fed back, streamed reply and agent_settled event. Run `python3 tests/test_rpc.py /path/to/pi`.
- Bundled engine: Pi-Bolt 1.6.0 (Pi 1.10.0). This build has NOT been checked on a phone. A prototype pack with the same engine was, with a scripted model in a separate probe app (#32); the app's own screens and a real model were not part of that. Prefix relocation is experimental. APK is a prototype, not a production-hardened app. Model availability/tool capabilities depend on provider.
- No voice mode, background service, external tools, or hardware permissions yet.

## Upstream licenses / corresponding source
Pi-Bolt: MIT, upstream copyright notices included inside the APK under assets/engine/licenses/. The engine links a modified JavaScriptCore (LGPL-2.0); GNU C Library and GNU Bash are shipped as separate native files.

Every release of this project attaches the corresponding source next to the APK:
- `pi-bolt-android-engine-sources.tar`: glibc and bash, with patches and build scripts, as published for [Android 0.7.2](https://github.com/opensec-git/Pi-Bolt/releases/tag/android-v0.7.2).
- `pi-bolt-1.6.0-source.tar.gz`: [Pi-Bolt at `pi-bolt-v1.6.0`](https://github.com/opensec-git/Pi-Bolt/tree/pi-bolt-v1.6.0), with `patches/webkit.patch` and its build scripts.
- `webkit-d28f16e5cc23-source.tar.xz`: [WebKit at `d28f16e5cc23`](https://github.com/oven-sh/WebKit/tree/d28f16e5cc234c19054d7edec2a2de5519500a1f).

Our only binary modifications are reproducible with prepare_engine.py: the same-length application ID substitution and the engine's interpreter path. Other upstream notices are also in the APK.
