# Agent Lab – Android Pi-Bolt proof of concept

Standalone ARM64 Android application demonstrating a real local Pi-Bolt runtime, with a remote OpenAI-compatible inference provider and a gate extension that checks tool calls with the app. No Termux deployment, root, or background listener.

## Test
1. Install AgentLab.apk on a primary-user ARM64 Android 9+ device. Android may ask permission to install from the downloading application because this APK is debug-signed. Install only if you trust this prototype.
2. Open Settings. **Providers** is a list: tap a provider (or Add provider) to choose OpenRouter, OpenCode Go, or Custom (HTTPS OpenAI Chat Completions endpoint); enter the base URL and API key, test authentication if wanted, and save. **Profiles** is a list: tap a profile (or Add profile) to set its name, system prompt, provider, model ID and thinking level, then save. The model is chosen in the profile, not on the provider. Profiles share provider keys. Existing settings become a provider and a profile named "Default" on upgrade.
3. Tap **Test authentication** on a provider to validate the current (unsaved) fields. Pi runs `auth check --provider lab --model <model> --json --credentials --no-refresh` privately, compares its resolved credential against the input, then makes one small inference request through an isolated Pi-Bolt process, using a model from a profile that refers to this provider or the preset's example model. Neither the resolved credential nor raw diagnostic output is displayed or logged. A passed local check alone does not establish provider acceptance. Save the provider and choose a profile, then wait for "Engine ready" (the local RPC startup check and gate handshake, not a provider connectivity check).
4. Profiles have grant cards for the tools they may use. Today those are the workspace file tools (`read`, `grep`, `find`, `ls` as reading; `write`, `edit` as changing), plus `ask` (Asking), `todo` (Todo list) and `search_sessions`/`read_session` (Sessions). New profiles start with reads Allow and changes Ask; ask, todo and the session tools are Allow. Profiles upgraded from 0.2.0 start with every grant off until switched on. Turn an area on with its switch or pick Off, Ask or Allow per tool. A tool with no grant is unavailable. The file tools may only use paths inside the profile's workspace; this fixed limit applies to grants, confirmations and rules alike, resolving relative paths, `~`, `file://`, `@`, `..` and symlinks the way Pi does. Changing grants for the active profile restarts the engine on save.
5. Every tool call passes through the gate extension to the app. Allow grants run directly. Ask grants open a bottom sheet showing the tool and arguments, with **Once**, **For this session**, **Always for…** and **Deny**. The countdown refuses the call when it expires and tells the agent the owner did not answer. **Always for…** opens a second step in the same sheet to tick the arguments that must match exactly and saves a rule under the tool, listed with Delete in the profile editor. Rules match only the ticked arguments; unticked arguments can be anything, and a different value for a ticked argument still asks. The confirmation timeout is set in Settings (default one minute).
6. Type a normal chat message. A successful tool turn displays the tool call and result; a blocked call shows the refusal in the result. Stop aborts an active response. New starts a fresh session; opening a profile resumes its last one, and Sessions lists the older ones to open or delete. Switching session, profile, leaving the app or turning the screen off lets a reply run to the end. At most 3 sessions run at once, counting those waiting for a confirmation; a further prompt waits for a free slot and says so. While anything runs, an ongoing notification shows it with Stop (including whether a run is waiting for a confirmation or an answer), and a foreground service holds a partial wake lock and keeps the process alive. A reply finished out of sight notifies with the profile's name and start time, hidden on the lock screen. A session waiting for confirmation or an ask question while you are not looking at it shows a notification and an in-app banner; tapping either opens that session with the sheet. The confirmation and ask notifications have no answer buttons. Android 13+ asks for the notification permission.
7. The agent can ask you a question: a bottom sheet shows the question, any choices and a text field, with the same countdown as a confirmation; no answer is reported back as no answer. Its todo list shows as one line above the message box ("3 of 7 · Book the train") that expands to the list. The session tools let it search and read this profile's other sessions, a part at a time; it sees your messages, the replies and one line per tool call, never tool results or thinking. Each running session keeps its own todo line, pending ask and confirmations; switching sessions shows that session's own state.
8. MCP servers add tools. Settings holds one shared list; add a server with a name, URL and fixed headers, or paste `mcpServers` JSON. Only streamable HTTP is supported, without OAuth. `https://` works anywhere; `http://` only to a private or VPN IP address (10/8, 172.16/12, 192.168/16, 100.64/10, fc00::/7, written as numbers), with a warning that HTTP does not encrypt the token. The app fetches the tool list when a server is saved and on **Refresh tools**. A profile picks servers in its editor and grants their tools one by one; every tool is off until granted, and Ask is the usual choice. Calls go through the same gate, confirmation sheet and rules as other tools. Deleting a server removes it and its grants from every profile. If a picked server cannot be reached, the session starts without its tools and the chat names it.

Network access is required for cloud inference. Keys are encrypted with Android Keystore when stored and passed to the subprocess as an environment variable, not placed in models.json (which references "$AGENT_LAB_KEY"). The configured provider receives messages and tool output. Sessions are saved on the phone by the engine, one session directory per profile. Deleted profiles and sessions move to quarantine, which no agent can read; Settings lists it with restore, delete and retention. Header values of MCP servers are encrypted the same way, reach the engine as environment variables and appear in mcp.json only as `${VAR}`. The engine's per-profile files (models.json, settings.json, mcp.json) are regenerated from the app's own records at every start.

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
- MainActivity.java: original non-Material chat/settings UI, provider list and form, profile list and editor with grant cards, confirmation sheet and countdown, session list, quarantine section, streaming events, notification tap handling and session lifecycle.
- Store.java: pure-Java provider, profile, grant, rule and app setting records, validation, and upgrades from the single provider setting and schema 2.
- Grants.java: pure-Java tool catalog, gate decisions and exact rule matching.
- Workspace.java: pure-Java file-tool path confinement to the profile workspace.
- Confirmations.java: pure-Java confirmation queue, decisions and countdown deadline.
- RunQueue.java: pure-Java limit of three running sessions and FIFO waiting queue.
- SessionNotices.java: pure-Java notification wording and visibility decisions.
- Ask.java: pure-Java queue and countdown for the ask tool's question.
- Todos.java: pure-Java summary of the todo extension's list for the line above the message box.
- SessionReader.java: pure-Java reader of the profile's session files for the session tools (active branch, transcript, parts, search).
- Json.java: minimal JSON reader for session files.
- McpServers.java: pure-Java MCP server records, address rule, pasted JSON, engine tool names and the per-start mcp.json and environment.
- McpClient.java: pure-Java streamable HTTP client that fetches a server's tool list.
- McpUi.java: the MCP server list and form, and the server picks and tool grants in the profile editor.
- EngineFiles.java: pure-Java generation of the engine's models.json and settings.json, plus tool filter flags.
- Quarantine.java: pure-Java quarantine for deleted profiles and sessions (move, list, restore, purge, size), never following symlinks.
- SessionIndex.java: pure-Java index of a profile's saved sessions and their titles.
- SessionPaths.java: pure-Java canonical path check that an opened session file stays inside the profile's sessions directory.
- AtomicFiles.java: pure-Java temp-file and atomic-rename writes for engine assets and per-profile config.
- SessionWake.java: pure-Java wake-lock policy with a renewed safety timeout and idempotent release.
- AppStorage.java: SharedPreferences and Keystore backing for Store.
- Engine.java: runtime setup, per-profile engine files and directories, saved and resumed sessions, child process JSON-lines RPC.
- SessionManager.java and SessionRuntime.java: process-wide open sessions, their engines and chat state, confirmation timeout ticking, foreground service and notification updates, and background keep-running behaviour.
- AgentService.java: special-use foreground service that keeps the process alive while replies run, holding one partial wake lock while any session is active and releasing it on idle or service destroy.
- SessionNotifier.java: notification channels, ongoing progress with Stop, waiting-confirmation and finished notifications.
- SecretStore.java: AES-GCM Android Keystore-backed provider key encryption.
- assets/gate.js: Pi extension that signals readiness and asks the app before every tool call; discovered extensions and skills are disabled, and the app passes only granted tools with `--tools`. MCP is off (`--no-mcp`) unless the profile is granted an MCP tool.
- assets/ask.js and assets/sessions.js: Pi extensions that register the ask tool and the two session tools and bridge them to the app over the extension UI channel.
- assets/todo/: the vendored opensec-pi-todo 2.13.2 extension (Apache-2.0), pinned by version and tarball digest in its README.
- prepare_engine.py: reproducible native pack assembly and same-length prefix relocation.
- tests/java-tests.sh: compiles and runs the pure-Java tests in tests/java/.

## Verification and limitations
- Signed APK, archive integrity, manifest, native ABI, asset completeness verified. Version 0.1.1 was signed using the original 0.1.0 certificate for in-place upgrades.
- Regression: reproduced literal AGENT_LAB_KEY credential resolution, verified the corrected $AGENT_LAB_KEY, confirmed the actual Authorization header on the mock provider for RPC chat and one-shot test, and confirmed rejection of a deliberately wrong key with HTTP 401.
- Host-side smoke test: Pi-Bolt 1.6.0 on Linux x64 or macOS (separate from the APK engine) conversed with a mock SSE provider; confirmed exact tool exposure via `--tools`, gate readiness handshake, confirmation response, tool result fed back, refusal reason reaching the agent, session save/resume, streamed reply and agent_settled event. It also loads the vendored todo extension and the ask and session extensions: the todo tool's `details.tasks`, the ask and session requests reaching the client and their answers reaching the model. With a fake MCP server it checks that only the granted tool is declared, the header arrives, the call passes the gate, a server that is down is named and a project `mcp.json` is ignored. Run `python3 tests/test_rpc.py /path/to/pi`.
- Java tests: pure-Java checks for provider/profile storage, validation, upgrade of today's settings and schema 2, grants and their defaults, rules, workspace path confinement, confirmation queue/countdown, confirmation timeout, engine files/flags, profile deletion/restore, quarantine (move, restore, retention, symlink-safe size and purge), the session index, canonical session path confinement, the three-session run queue and notification wording/visibility, the ask queue/countdown the session reader (branch following, transcript, search, parts, todo restore) and MCP (address rule, pasted JSON, tool names, mcp.json, server grants and the tool-list client against a local server). Run `tests/java-tests.sh`.
- Bundled engine: Pi-Bolt 1.6.0 (Pi 1.10.0). The owner installed 0.2.0 over the earlier app on their phone and it works. A prototype pack with the same engine was also checked in a separate probe app with a scripted model (#32). Prefix relocation is experimental. APK is a prototype, not a production-hardened app. Model availability/tool capabilities depend on provider.
- No voice mode (so the ask sheet and todo line are not read out), external hardware permissions yet. Background sessions, notifications and the ask-away notification are Android-specific and are only verified on an emulator/probe or phone.

## Upstream licenses / corresponding source
Pi-Bolt: MIT, upstream copyright notices included inside the APK under assets/engine/licenses/. The engine links a modified JavaScriptCore (LGPL-2.0); GNU C Library and GNU Bash are shipped as separate native files.
The vendored todo extension, opensec-pi-todo 2.13.2, is Apache-2.0; its LICENSE and NOTICE ship in the APK under assets/todo/ and are shown with the other third-party notices in Settings.

Every release of this project attaches the corresponding source next to the APK:
- `pi-bolt-android-engine-sources.tar`: glibc and bash, with patches and build scripts, as published for [Android 0.7.2](https://github.com/opensec-git/Pi-Bolt/releases/tag/android-v0.7.2).
- `pi-bolt-1.6.0-source.tar.gz`: [Pi-Bolt at `pi-bolt-v1.6.0`](https://github.com/opensec-git/Pi-Bolt/tree/pi-bolt-v1.6.0), with `patches/webkit.patch` and its build scripts.
- `webkit-d28f16e5cc23-source.tar.xz`: [WebKit at `d28f16e5cc23`](https://github.com/oven-sh/WebKit/tree/d28f16e5cc234c19054d7edec2a2de5519500a1f).

Our only binary modifications are reproducible with prepare_engine.py: the same-length application ID substitution and the engine's interpreter path. Other upstream notices are also in the APK.
