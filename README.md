# Agent Lab – Android Pi-Bolt proof of concept

Standalone ARM64 Android application demonstrating a real local Pi-Bolt runtime, with a remote OpenAI-compatible inference provider and one local extension tool. No Termux deployment, MCP, root, or background listener.

## Test
1. Install AgentLab.apk on a primary-user ARM64 Android 9+ device. Android may ask permission to install from the downloading application because this APK is debug-signed. Install only if you trust this prototype.
2. Open Settings. **Providers** is a list: tap a provider (or Add provider) to choose OpenRouter, OpenCode Go, or Custom (HTTPS OpenAI Chat Completions endpoint); enter the base URL and API key, test authentication if wanted, and save. **Profiles** is a list: tap a profile (or Add profile) to set its name, system prompt, provider, model ID and thinking level, then save. The model is chosen in the profile, not on the provider. Profiles share provider keys. Existing settings become a provider and a profile named "Default" on upgrade.
3. Tap **Test authentication** on a provider to validate the current (unsaved) fields. Pi runs `auth check --provider lab --model <model> --json --credentials --no-refresh` privately, compares its resolved credential against the input, then makes one small inference request through an isolated Pi-Bolt process, using a model from a profile that refers to this provider or the preset's example model. Neither the resolved credential nor raw diagnostic output is displayed or logged. A passed local check alone does not establish provider acceptance. Save the provider and choose a profile, then wait for "Engine ready" (the local RPC startup check, not a provider connectivity check).
4. Type a normal chat message or tap "Test local tool". Ask for lab_receipt with a label. A successful turn displays a tool call, tool result including LAB-..., and a follow-up assistant response.
5. Opening a profile resumes its last session. New starts a fresh one, and Sessions lists the older ones to open or delete. Stop aborts an active response. Switching profile or changing the active profile or its provider restarts the engine on that profile's last session.

Network access is required for cloud inference. Keys are encrypted with Android Keystore when stored and passed to the subprocess as an environment variable, not placed in models.json (which references "$AGENT_LAB_KEY"). The configured provider receives messages and tool output. Sessions are saved on the phone by the engine, one session directory per profile. Deleted profiles and sessions move to quarantine, which no agent can read; Settings lists it with restore, delete and retention. The engine's per-profile files (models.json, settings.json) are regenerated from the app's own records at every start.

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
- MainActivity.java: original non-Material chat/settings UI, provider list and form, profile list and editor settings section, session list, quarantine section, streaming events, tool cards, abort and session lifecycle.
- Store.java: pure-Java provider and profile records, validation, and upgrade from the single provider setting.
- EngineFiles.java: pure-Java generation of the engine's models.json and settings.json.
- AppStorage.java: SharedPreferences and Keystore backing for Store.
- Engine.java: runtime setup, per-profile engine files and directories, saved and resumed sessions, child process JSON-lines RPC.
- Quarantine.java: pure-Java quarantine for deleted profiles and sessions (move, list, restore, purge, size), never following symlinks.
- SessionIndex.java: pure-Java index of a profile's saved sessions and their titles.
- SecretStore.java: AES-GCM Android Keystore-backed provider key encryption.
- assets/dummy.js: genuine Pi extension with one random local test receipt tool; built-ins, discovered extensions, skills, and MCP are disabled.
- prepare_engine.py: reproducible native pack assembly and same-length prefix relocation.
- tests/java-tests.sh: compiles and runs the pure-Java tests in tests/java/.

## Verification and limitations
- Signed APK, archive integrity, manifest, native ABI, asset completeness verified. Version 0.1.1 was signed using the original 0.1.0 certificate for in-place upgrades.
- Regression: reproduced literal AGENT_LAB_KEY credential resolution, verified the corrected $AGENT_LAB_KEY, confirmed the actual Authorization header on the mock provider for RPC chat and one-shot test, and confirmed rejection of a deliberately wrong key with HTTP 401.
- Host-side smoke test: Pi-Bolt 1.6.0 on Linux x64 or macOS (separate from the APK engine) conversed with mock SSE provider; confirmed exact single tool exposure, local receipt execution, tool result fed back, streamed reply and agent_settled event. Run `python3 tests/test_rpc.py /path/to/pi`.
- Java tests: pure-Java checks for provider/profile storage, validation, upgrade of today's settings, engine file generation, profile deletion/restore, quarantine (move, restore, retention, symlink-safe size and purge) and the session index. Run `tests/java-tests.sh`.
- Bundled engine: Pi-Bolt 1.6.0 (Pi 1.10.0). The owner installed 0.2.0 over the earlier app on their phone and it works. A prototype pack with the same engine was also checked in a separate probe app with a scripted model (#32). Prefix relocation is experimental. APK is a prototype, not a production-hardened app. Model availability/tool capabilities depend on provider.
- No voice mode, background service, external tools, or hardware permissions yet.

## Upstream licenses / corresponding source
Pi-Bolt: MIT, upstream copyright notices included inside the APK under assets/engine/licenses/. The engine links a modified JavaScriptCore (LGPL-2.0); GNU C Library and GNU Bash are shipped as separate native files.

Every release of this project attaches the corresponding source next to the APK:
- `pi-bolt-android-engine-sources.tar`: glibc and bash, with patches and build scripts, as published for [Android 0.7.2](https://github.com/opensec-git/Pi-Bolt/releases/tag/android-v0.7.2).
- `pi-bolt-1.6.0-source.tar.gz`: [Pi-Bolt at `pi-bolt-v1.6.0`](https://github.com/opensec-git/Pi-Bolt/tree/pi-bolt-v1.6.0), with `patches/webkit.patch` and its build scripts.
- `webkit-d28f16e5cc23-source.tar.xz`: [WebKit at `d28f16e5cc23`](https://github.com/oven-sh/WebKit/tree/d28f16e5cc234c19054d7edec2a2de5519500a1f).

Our only binary modifications are reproducible with prepare_engine.py: the same-length application ID substitution and the engine's interpreter path. Other upstream notices are also in the APK.
