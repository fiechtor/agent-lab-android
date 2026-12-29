# AGENTS.md

Agent Lab is an Android app (`nl.fiechtor.agent`) that runs the Pi-Bolt agent engine on the phone, with inference from a remote OpenAI-compatible provider. It is for its owner's own sideloaded phone. See `README.md` for behaviour and known limits, and `CONTEXT.md` for the vocabulary (use those terms).

## Layout

`MainActivity` → `Engine.send` → engine child process (stdin/stdout, one JSON object per line) → events back to `MainActivity.handle`.

- `src/nl/fiechtor/agent/`: the whole app, in plain Java with views built in code.
  - `MainActivity.java`: chat UI, model selector, confirmation sheet, RPC event handling; delegates Settings to `SettingsUi` and provider sign-in UI to `AuthUi`.
  - `SettingsUi.java`: the Settings shell: screen stack keyed like `category:routing` or `profile:<id>/tools`, header with back and the save icon, search, discard prompt and the row widgets. A screen redraws from the store and its draft.
  - `Screens.java`: which screen a key names, and the Voice & wake words, Tools & add-ons, Chat, Files and About screens.
  - `ProviderUi.java` and `ProfilesUi.java`: the provider list and form, and the profile list and editor with grant cards, frozen rules and MCP/skill/extension picks. `Icons.java` draws the header icons.
  - `SettingsDraft.java`: pure-Java unsaved changes of one category or profile: check all parts, then save, then run the session restarts one at a time.
  - `SettingsSearch.java`: pure-Java category status lines and search entries; never keys, tokens or system prompt text.
  - `Store.java`: pure-Java provider, profile, grant, rule and app setting records, validation, upgrade from the single provider setting and schema 2, the per-profile route-simple-commands switch and routed-result voice (speak/chime/silence), and the app-wide Home Assistant MCP server pick.
  - `Grants.java`: pure-Java tool catalog, gate decision and exact rule matching.
  - `ShellGuard.java`: pure-Java cc-safety-net policy with the shell guard's protected paths.
  - `Workspace.java`: pure-Java file-tool path confinement to the profile workspace.
  - `WorkspaceFiles.java`: pure-Java inbox copies and outbox copies to the profile's export folder under `Documents/AgentLab/`, unique persistent profile folder naming, change tracking that leaves owner edits/deletions alone until the outbox file changes, name sanitizing and symlink refusal.
  - `Outbox.java`: Android All files access check and off-UI-thread outbox copy wrapper.
  - `Confirmations.java`: pure-Java confirmation queue, decisions and countdown deadline.
  - `RunQueue.java`: pure-Java limit of 3 running sessions and FIFO waiting queue.
  - `SessionNotices.java`: pure-Java notification wording and visibility decisions.
  - `ChatModel.java`: pure-Java chat: owner messages, each turn's ordered parts (text, thinking, calls with state and result) filled by live events and saved entries, notices and the group header.
  - `Palette.java` and `Icons.java`: the light and dark colours (neutral, with colour for status only; new views take their colours from here, not literals) and the line icons. `res/values` and `res/values-night` carry the same two looks for system dialogs; every `AlertDialog` is shown through `MainActivity.sheet` or `asSheet` as a bottom sheet.
  - `ChatViews.java`: draws the chat model, keeping views across updates; collapsed groups, call lines, the full-screen output viewer and following the bottom.
  - `Ask.java`: pure-Java queue and countdown for the ask tool's question.
  - `Router.java`: pure-Java intent routing of one spoken command: the decision and extraction questions from the home's areas and devices, and from their answers the Home Assistant calls with their time, or the LLM.
  - `Routing.java`: pure-Java glue for routed commands: reading `GetLiveContext` (names, aliases, domains and areas only), mapping router calls to MCP engine tool names and grants, and turning MCP results into chat, spoken and context text.
  - `RouteSessions.java`: pure-Java journal for in-flight/completed routed records (updated before asking/calling and on state changes) and materialization into a valid Pi JSONL session on runtime close or app start, appending only missing route records and showing interrupted calls as not run or outcome unknown.
  - `Todos.java`: pure-Java summary of the todo extension's list for the line above the message box.
  - `SessionReader.java` and `Json.java`: pure-Java reading of the profile's session files for the two session tools.
  - `McpServers.java` and `McpClient.java`: pure-Java MCP server records, address rule, pasted JSON, engine tool names (must match Pi-Bolt's), per-start `mcp.json` and environment, and the streamable HTTP client for listing tools and skills, reading a skill's files (protocol 2026-07-28 for skills, which some servers need, with the session protocol as fallback) and calling a tool, with UnsentException/RejectedException separating definitely-not-run calls from unknown outcomes.
  - `DecisionsClient.java`: pure-Java one-request client for a provider's `POST /decisions` endpoint (choice and extraction questions, timeouts, errors, refusals; the key stays in the request header and out of errors).
  - `RoutingUi.java`: the Routing category in Settings for the Home Assistant server picker, the app-wide decision and extraction models with a Test action, and the scheduled timed-command list and exact-alarm access status.
  - `TimedCommands.java`: pure-Java storage and policy for timed routed commands (due window, retry, grant checks, cancellation, restart reconciliation, pending results).
  - `TimedAlarm.java`, `TimedCommandReceiver.java`, `TimedCommandService.java`: Android exact alarms, boot/permission reconciliation and the foreground service that runs a due command with a wake lock and retries Home Assistant only when the action was not sent.
  - `McpUi.java`: MCP server list and form, and the description of MCP calls for the confirmation sheet.
  - `PhoneTools.java`: pure-Java catalog of the phone tools (name, area, Android access, confirmation wording) and the checks on their arguments.
  - `PhoneTargets.java`: pure-Java lookup details and change checks for phone tools that act on one notification, calendar event or contact.
  - `AccessWait.java` and `PhoneAccess.java`: the wait for a missing Android access (pure Java, with its deadline) and what asks Android for it, including special-access settings screens.
  - `WebSearch.java`: pure-Java `phone_web_search` (DuckDuckGo, then Mwmbl and Wikipedia when blocked or empty).
  - `DroidTools.java`: the only class that touches droid-mcp: makes the tools, lists their schemas, reads their targets and runs a call.
  - `Skills.java`: pure-Java `SKILL.md` validation, exact skill snapshots, zip extraction and diffs.
  - `McpSkills.java` and `Yaml.java`: pure-Java skills an MCP server offers (`io.modelcontextprotocol/skills`): list entries, what keeps one from being imported, the download checked against the listed checksums, sizes and frontmatter, and YAML frontmatter.
  - `SkillLibrary.java`: pure-Java shared skill list, approved/previous/pending versions, profile skill picks, session loading and quarantine.
  - `SkillCopies.java`: pure-Java per-session copies of the picked skills (`profiles/<id>/skills/`), which the engine loads and the read-only file tools may open.
  - `BuiltinSkills.java`: pure-Java names of the app's own `using-<toolkit>` skills (`assets/skills/`), which tools turn each on, the lines a session gets and the reserved `using-` prefix.
  - `Slash.java` and `SlashUi.java`: the chat's `/` commands (pure Java: matching, the engine's `/skill:` form and showing a saved expansion as typed) and the list above the message box.
  - `SkillsUi.java`: the Skills screen in Settings with folder/zip pickers and pending list.
  - `Extensions.java`: pure-Java extension manifest validation, settings normalization/JSON, file hashes/diffs, submission readability and wrapper status parsing.
  - `ExtensionLibrary.java`: pure-Java shared extension list with versions, exact copies, settings, test records, per-session selection and quarantine.
  - `ExtensionCopies.java`: pure-Java per-session extension copies and `AGENTLAB_EXTENSIONS` entries.
  - `ExtensionsUi.java`: Extensions list and settings screens, the approval screen and the Builder's test prompt/result screen.
  - `Builder.java`: pure-Java built-in Builder profile, its fixed id and tools, and skill-folder workspace confinement.
  - `Proposals.java`: pure-Java Builder profile-change proposals: validation, dependencies, labels, storage format and applying selected changes.
  - `BuilderTools.java`: pure-Java parsing for the Builder's tool calls and responses.
  - `ApprovalsUi.java`: the full-screen skill approval view and the proposal change checklist.
  - `EngineFiles.java`: pure-Java engine `models.json`, `settings.json` and tool filter flags.
  - `ModelCatalog.java`: pure-Java parsing of the engine's `get_providers` and `get_available_models` responses, provider extra fields and their environment variables, search, the routing provider limits and Copilot's token-derived decision host.
  - `AuthCredential.java`: pure-Java parsing/validation of Pi's OAuth credential JSON, refresh-expiry checks, secret redaction and whitelisted catalog metadata (never the refresh token or secret extras).
  - `AuthManager.java`: pure-Java credential lifecycle: serialized refresh, token handout after persistence, rejected/retryable split, sign-out and snapshot login commits; session token answers only the session profile's provider.
  - `AuthProtocol.java`: extension-UI protocol marker strings shared by the app and auth extensions.
  - `AuthEngine.java`: short-lived tool-less RPC engine wrapper that runs only `assets/loginauth.js` for login/refresh, passing credentials over stdin and discarding stderr.
  - `LoginFlow.java`, `LoginService.java`, `AuthUi.java`: process-wide active sign-in state and prompts, foreground service keeping it alive, and the re-creatable sign-in sheet/provider form section (manual-code prompts paste inline in the non-cancelable sheet next to Open browser and a copyable link; failures show a full redacted reason dialog).
  - `DeviceId.java`: stable per-install UUID for login flows that ask for a device id.
  - `LoginTemp.java`: per-process cleanup of cache `pi-login-*` directories left by a killed process before creating a new one.
  - `AppStorage.java`: SharedPreferences and Keystore backing for `Store`.
  - `Engine.java`: runtime setup, per-profile engine files and directories, the engine child process (JSON lines RPC); engine files are written through `AtomicFiles` temp-and-rename so two sessions of one profile can start concurrently.
  - `SessionManager.java`, `SessionRuntime.java`, `SessionServiceGuard.java`: open sessions, per-session engines, running limit, confirmation ticks, foreground service and notifications; `SessionServiceGuard` tolerates refused background foreground-service starts.
  - `AgentService.java`: special-use foreground service keeping sessions alive in the background, holding one non-reference-counted partial wake lock (with a renewed safety timeout) while any session is active.
  - `SessionNotifier.java`: notification channels and builders for running, finished/sign-in-again and waiting-confirmation/ask notices.
  - `SessionWake.java`: pure-Java wake-lock policy (acquire, periodic renewal, idempotent release).
  - `AtomicFiles.java`: pure-Java temp-file and atomic-rename writes for engine assets and config.
  - `Quarantine.java`: pure-Java quarantine for deleted profiles, sessions and removed skills or extensions; moves, restores, purges, measures, and never follows symlinks.
  - `SessionIndex.java`: pure-Java index of a profile's saved sessions and their titles.
  - `SessionPaths.java`: pure-Java canonical path confinement of session files to the profile's sessions directory.
  - `Voice.java`, `VoiceCommands.java`, `VoiceTurns.java`: pure-Java voice text rules (`<speak>`, sentences, confirmation wording, settings), spoken answer classification and voice view/turn/tap policy.
  - `VoiceIO.java`, `AndroidRecognizer.java`, `AndroidSpeaker.java`, `SherpaRecognizer.java`, `SherpaHandoverSpeech.java`, `SherpaSpeech.java`, `SpeechInputs.java`: speech recognition and offline text-to-speech behind small interfaces. `SpeechInputs` picks the app-wide recognition engine (Android on-device by default, or sherpa-onnx) everywhere `VoiceIO.Input` or the wake hand-over is used; `SherpaHandoverSpeech` preloads the model and queues fed audio to a decoder thread; its `close()` releases the preloaded recognizer (also when close happens while it is still loading) and every capture end, locked-listen end and probe run closes the factory, and `SherpaSpeech.finish` pads 1.6 s of silence (Kroko's 141-frame chunk) before ending the stream. `SpeechOutput.java` chooses between Android's engine and an on-device speech model, falling back to Android's engine while the model is missing or cannot load or run.
  - `SherpaModel.java` and `SherpaModelManager.java`: pure-Java pinned English streaming sherpa-onnx model files (URLs, sizes, SHA-256, wording, installed check) and the Android download/status/delete of that model into app-private storage on request. The model is not bundled in the APK; recognition never uses the network.
  - `SpeechModels.java` and `SpeechText.java`: pure-Java speech model catalog (family, URL, size, SHA-256, languages and voices; adding a Piper voice is adding an entry), required files, fallback wording, sentence splitting and phonemizer line codepoints.
  - `ModelArchive.java` and `ModelDownloads.java`: pure-Java tar.bz2 check, unpack confined to the model folder, installed marker and delete, and the Android download/check/install/delete manager; speech recognition models can reuse both.
  - `OnDeviceSpeaker.java`: Supertonic 3 and Piper through sherpa-onnx's `OfflineTts`, streaming sentence by sentence; Piper's phonemizer runs as the bundled `libespeakng_phonemize.so` program. Keeps interruption, chime fallback, `AppAudio` own-audio tracking and the `Envelope` loudness reading.
  - `SpeechModelsUi.java`: the speech engine model list and download/delete/progress rows in Settings → Voice & wake words.
  - `HologramView.java`, `WaveView.java` and `Envelope.java`: the full voice screen's looks (hologram, waves or both, picked in Settings), and the pure-Java loudness of the synthesized speech over time that moves them.
  - `VoiceController.java`: voice bar, full-screen voice view, listening turns and read-aloud integration.
  - `WakeStore.java`, `TestObservations.java`, `ScoreText.java`: pure-Java wake word records, listening settings/conditions, personalization templates, speaker profile, diagnostics, test observations and score formatting.
  - `WakeClips.java`: pure-Java recordings for improving waking: off by default, the last seconds of listening audio in memory, saved on a match or the notification's Missed me (or, with Save all speech, one clip per stretch of speech, dropping short, quiet or clipped ones), addable to the voice profile when labelled as the owner, labelled (built-in or the owner's own labels, each saying whether the wake word is in it), capped and exported. The screen is in `WakeUi.java`.
  - `WakeControl.java`: Android glue for arming/disarming the wake service, permissions, location and overlay status.
  - `WakeService.java`, `WakePipeline.java`, `WakeServiceState.java`, `WakeNotifier.java`, `ContextMonitor.java`: foreground wake-listening service, local KWS/VAD/personalization/speaker pipeline, handoff/re-arm state machine, notifications and event-driven conditions.
  - `WakeAudioSource.java`, `MicAudioSource.java`, `WavAudioSource.java`, `AndroidWakeSink.java`, `WakeHandover.java`, `WakeSpeech.java`, `AndroidHandoverSpeech.java`, `KwsFactory.java`, `ModelFiles.java`, `AppAudio.java`: microphone and WAV sources, one-breath command hand-over, delivery/launch sink, model files and own-audio tracking.
  - `HeadlessListen.java`: pure-Java locked fallback listen behind a small host interface: when it may start, when it must stop, refusing at once with voice training, and ignoring callbacks of an earlier recognizer.
  - `WakeGuard.java`: pure-Java locked-phone wake command policy (restriction, speaker policy, exact grants/rules, feedback).
  - `SpeechTake.java`: pure-Java trimming of a clip to its speech from the Silero detector's frames, used for training takes and the template matcher so silence and noise are not speech.
  - `PersonalizationRecorder.java`, `WakeTemplate.java`, `WakeVerifier.java`, `WakePersonalization.java`: guided personalization takes and held-out baseline comparison.
  - `SpeakerProfile.java`, `SpeakerModel.java`, `SpeakerFacts.java`, `SpeakerCheck.java`, `SpeakerVerifier.java`, `WakeSpeaker.java`: voice-training embeddings, speaker facts, the strict fail-closed voice check of a whole locked command and verification tests.
  - `AudioFeatures.java`, `AudioHistory.java`, `SpeakerSegments.java`, `WakeEvalStats.java`: pure audio/speaker segmentation helpers and held-out evaluation aggregates.
  - `ContextReason.java`, `ContextRules.java`, `MicrophoneRetryPolicy.java`, `RearmFlow.java`, `RearmPolicy.java`, `SpeechGate.java`, `FallbackGate.java`, `TemplateGate.java`, `KeywordPhrases.java`, `WakeDeliveryPolicy.java`, `WakeFallbackPolicy.java`, `WakeLifecycle.java`, `WakeSink.java`: pure listening-condition, microphone-retry, re-arm, speech/template/fallback gates, wake-phrase expansion, wake delivery/fallback/lifecycle policies and the sink interface.
  - `WakeUi.java` and `WakeUiModel.java`: the wake word screens in Settings and pure status/permission/evaluation formatting; `Launch.java`, `LaunchAuth.java` and `MainActivity.java` carry internal wake launches, trusted tokens and restricted commands.
  - `AssistantService.java`, `AssistantSessionService.java`, `AssistantSession.java`: the phone's assistant role; the session draws the bottom sheet over the open app and runs one spoken turn. `AssistantRecognitionService.java` only satisfies Android's requirement and refuses other apps.
  - `LockedListen.java`: the assistant on a locked phone: records the command, checks the whole clip against the trained voice (`CommandVoice.java`), and only then transcribes it for the wake command path.
  - `AssistantPolicy.java`: pure-Java rules for continuing a chat and what a locked phone allows.
  - `SecretStore.java`: Keystore encryption of provider keys.
- `assets/skills/<name>/SKILL.md`: the built-in skills. A line that names a tool in backticks is left out of a session without that tool, so write one statement per line and backtick every tool it needs.
- `assets/gate.js`: the Pi extension that checks every tool call with the app, signals readiness, calls cc-safety-net's `checkCommand` for `bash` and replaces `bash` without the provider key, extra fields or MCP tokens. `assets/auth.js` registers the selected built-in provider with the key from `AGENT_LAB_KEY` in memory, or in `AGENT_LAB_AUTH=oauth`/`oauth-catalog` mode replaces provider auth with the app-supplied current access token (session asks per request; catalog asks once with safe account metadata), reloads model catalogs on request for the Refresh action, strips reasoning settings when a saved Off targets a model whose thinkingLevelMap.off is null or an unlisted model, and clears PI_OFFLINE on session start so grep/find can fetch missing rg/fd; Pi's `auth.json` stays unused. `assets/loginauth.js` is loaded alone by login/refresh engines and bridges Pi's `oauth.login`/`oauth.refresh` and prompts/events to the app over extension UI. `assets/ccsn/` is the vendored `cc-safety-net` 2.11.0 (`api.js` and its chunk), pinned in its README. `assets/ask.js` and `assets/sessions.js` register the ask tool and the two session tools and bridge them to the app. `assets/route.js` registers the `agentlab-route` command that appends a hidden routed-command record to the session context without starting a turn. `assets/phone.js` registers the granted phone tools and forwards each call to the app. `assets/builder.js` registers the built-in Builder's `submit_skill`, `propose_profile_changes`, `test_extension` and `submit_extension` tools and is loaded only for the Builder profile. `assets/extloader.js` loads picked extensions, allows only manifest-listed tools and reports status. `assets/todo/` is the vendored `opensec-pi-todo` 2.13.2, pinned in its README.
- `prepare_engine.py`: builds the engine pack: glibc and bash from the pinned upstream APK, the engine from the pinned Pi-Bolt release.
- `native/phonemizer.c`: the small espeak-ng program (`libespeakng_phonemize.so`) that phonemizes Piper text the way piper-phonemize does; `build.sh` builds espeak-ng statically from the pinned fork archive and compiles this program for arm64 into the APK's lib folder. Models carry its `espeak-ng-data`. Its GPL source is attached to releases.
- `build.sh`: the whole build. There is no Gradle.
- `deps.lock`: the libraries (droid-mcp and what it needs) as `sha256 url` lines, written by `tools/resolve-deps.py`. `build.sh` dexes them once into `build/deps-out`.
- `tools/`: `docker-build.sh`, `new-worktree.sh`, `engine-sources.sh` (the engine and espeak-ng source a release attaches) and the emulator bench (`emulator.sh`, `probe.sh`, `ui.py`, `dummy_provider.py`, `smoke.sh`). `docker/` holds the build image.
- `version.txt`: the app version, maintained by release-please. `build.sh` derives `versionName` and `versionCode` from it.
- `tests/test_rpc.py`: desktop smoke test of the engine contract.
- `tests/mcp-skills.sh`: the skills import against the official example server and conformance client scenarios, at pinned versions (needs Node); run in CI.
- `tests/java-tests.sh` and `tests/java/`: pure-Java tests for store, settings drafts and search, validation, upgrade, grants and their defaults, rules, workspace confinement, inbox/outbox file copies, unique export folder naming, outbox change tracking, and symlink refusal, confirmations, phone tool grants and execution checks, the Android access wait, web search parsing and fallback, the ask queue, the session reader, todo summaries, engine files, sessions, run queue, session path confinement, atomic file writes, wake-lock policy, the chat model (live events, history and routed records), OAuth credential storage/refresh/login snapshots, session token restriction, the decisions client and routing settings, intent routing and the routing glue, built-in skills, `/` commands, reading skill copies, skill validation, snapshots, zip import, versions, approvals, profile skill picks, skill quarantine, extension manifests, settings/encryption, versions, test records, approvals, extension copies, profile extension grants, the built-in Builder profile and tools, skill/extension submissions and proposals, timed command storage/policy, and wake word storage, hand-over, speaker facts, personalization math, service state, audio source, guard and UI model; run in CI.

## Where things are

- Device checks: the `emulator-bench` skill (`.claude/skills/emulator-bench/SKILL.md`, symlinked from `.pi/skills/`) and its tools in `tools/`. Read it before touching `adb` or the emulator.
- Wake bench: `tools/wake-bench/` is a probe-only WAV harness; `run_matrix.py` generates and pushes a spoken corpus and runs the wake matrix, while `run_locked_e2e.py` runs locked-phone end-to-end checks with fake `/decisions` and Home Assistant MCP servers. Build the probe with `tools/probe.sh --wake-bench <ref>` (its `src/` adds `WakeBenchReceiver` and `WakeBenchCaptureSpeech` to that probe build only); it is never compiled into the normal app or release APK.
- Android SDK on the owner's Mac: `/opt/homebrew/share/android-commandlinetools` has `adb` and the emulator, but no `android.jar` or build-tools. Build with `tools/docker-build.sh`.
- Source and docs of the Pi version the app bundles (1.10.0): `~/.pi/agent/install/releases/1.10.0/node_modules/@earendil-works/pi-coding-agent`.
- Java tests: `tests/java/nl/fiechtor/agent/`. Tests for the speech model catalog, archive extraction and phoneme text rules run there without Android.

## Build

```sh
tools/docker-build.sh                        # writes build/AgentLab.apk; only needs Docker
ANDROID_SDK_ROOT=/path/to/sdk ./build.sh     # native, with a local SDK
```

The native build needs Python 3.12+, a JDK (or `ECJ_JAR`), `curl`, `zip`, `keytool`, `cmake`, Android SDK platform 35 with build-tools 35.0.0 and NDK 27.2.12479018 (set `ANDROID_NDK` if it is elsewhere). The first build downloads the pinned upstream APK, Pi-Bolt release and espeak-ng source. Set `REUSE_ENGINE_PACK=1` to skip re-extracting the engine.

## Test

```sh
tools/smoke.sh          # tests/test_rpc.py against the pinned Pi-Bolt, downloaded once
tests/java-tests.sh
tests/mcp-skills.sh     # MCP skills against the pinned official server and conformance; needs Node
```

The smoke test runs against a mock provider on localhost, so it needs no API key. It exercises a desktop Pi-Bolt 1.6.0 binary, the bundled version (the Node `pi` cannot load the todo extension), not the Android engine in the APK, and no app code. It checks the gate handshake, tool allowlist flags, workspace `AGENTS.md` loading, explicit skill loading with `--no-skills`, confirmation and refusal roundtrip, and session save/resume, plus that `/agentlab-route` appends hidden context without a turn while streaming, persists in an existing session file, and an app-materialized routed-only session resumes and reaches the model. The Java tests cover the pure-Java store, validation, legacy and schema 2 upgrades, grants, rules, workspace path confinement, inbox/outbox copies, unique export folder naming, outbox change tracking, and symlink refusal, confirmation queue/deadline, timeout setting, engine files, speech model catalog and archive handling, phoneme text rules, profile deletion/restore, quarantine and the session index without an Android SDK. Anything Android-specific is only verified by running it on the phone.

## Device

Check changes on the emulator (the `emulator-bench` skill). The phone is for the owner, or for a task that says so: it is reachable over `adb`, already runs Agent Lab, and `adb` commands for it name it with `-s`.

```sh
adb install -r build/AgentLab.apk   # upgrade, keeps app data
adb logcat --pid="$(adb shell pidof nl.fiechtor.agent)"
```

Engine errors show in the chat, not necessarily in logcat.

An APK only upgrades the installed app if signed with the same key. The release key is `~/.config/agentlab/release.keystore` (password in `keystore.pass` beside it), also stored as the `KEYSTORE_BASE64` and `KEYSTORE_PASS` repository secrets. Without it, builds get a throwaway debug key. Never commit it. Never uninstall the app to get around a signature mismatch without the owner's agreement: it deletes the stored provider key and settings.

## Gotchas

- `SherpaModel.java` pins the optional sherpa-onnx speech model (Kroko-ASR community model, CC-BY-SA 4.0) by Hugging Face revision, file size and SHA-256; it is downloaded only on request and never falls back silently to Android when the selected engine or its model is unavailable.
- A new tool area also needs its built-in skill: a row in `BuiltinSkills` and `assets/skills/using-<toolkit>/SKILL.md`; `BuiltinSkillsTest` checks both, and that every tool has a line.
- A new phone tool area is: rows in `PhoneTools.CATALOG`, its tools in `DroidTools`, its module in `tools/resolve-deps.py` (then rewrite `deps.lock` and list each new library in `licenses/LIBRARIES.md`), and any permission in `AndroidManifest.xml`. A special access that is not a runtime permission also needs a case in `PhoneAccess`. `build.sh` merges no AAR manifest or resources and packages no Java resources.
- Speech models are downloaded on the phone, never bundled in the APK; the catalog is `SpeechModels.CATALOG` and adding a Piper voice is adding an entry there (URL, size, SHA-256, language, espeak voice). `SpeechModelsTest` checks the entries. The espeak-ng phonemizer is a separate arm64 program in the APK (`libespeakng_phonemize.so`, named `lib*.so` so Android extracts it executable from the lib folder); it cannot be downloaded with a model because Android will not execute downloaded programs. Piper models' `espeak-ng-data` is its data. The pinned espeak source hash lives in `build.sh`, and `tools/engine-sources.sh` attaches its source to releases.
- `tests/test_rpc.py` also has its own copy of the `phone-tools.json` shape that `DroidTools.definitions` writes. `Engine.start` sets `AGENT_LAB_PHONE_EXT` for the gate's check that only `phone.js` may register `phone_` tools; update the test if that check changes.
- `tests/test_rpc.py` has its own copy of the engine flags in `Engine.start` and of the `mcp.json` shape in `McpServers.setup`. Change both, or the test keeps passing against the old ones.
- A new file in `assets/` is packaged but not visible to the engine until `Engine.start` copies it out, as it does `gate.js`, the `ccsn/` tree, `ask.js`, `sessions.js`, `route.js` and the `todo/` tree.
- The gate extension must send `agentlab-gate:ready` on `session_start`; without it the app refuses to mark the session ready.
- The Builder's own tools are not in `Grants.CATALOG` and cannot be granted: `Builder.isTool` names them, `Grants.grantedTools` adds them only for the built-in Builder, and the gate checks them before any grant.
- `Engine.start` must not pass `--no-context-files`, so the workspace's `AGENTS.md` loads the way Pi loads it.
- The old Wake Router launch entry (`WakeRouterActivity`, `nl.fiechtor.agent.permission.WAKE_ROUTER`, `nl.fiechtor.agent.action.WAKE_LAUNCH`) is removed; wake commands use the internal token-protected wake source only.
- Login and refresh engines must load `loginauth.js` only (`--no-extensions --no-skills --no-prompt-templates --no-context-files --no-tools --no-mcp`), with credentials sent over stdin, never env or argv, and stderr discarded. `AuthProtocol` tag strings must match `assets/auth.js` and `assets/loginauth.js`.
- A session `agentlab-token:v1` answer is always for the session profile's own provider, regardless of the requested provider id, and carries only the access token, never the refresh token or extra credential fields.
- LoginFlow/LoginService keep a sign-in process alive across backgrounding and Activity recreation; if Android kills the process nothing partial is saved. Store login snapshots compare an owner-only revision (sign-out, key save, new login); background refresh/rejection does not bump it, so it discards stale logins after owner changes without losing a fresh sign-in after a background refresh. A cancelled prompt is normalized to "Sign-in cancelled." and never shown as a failure; login error text is fully redacted without a length cap.

## Git

Every issue is picked up on a new branch in a new worktree, both named `<issue-number>-<short-kebab-desc>`:

```sh
tools/new-worktree.sh 14 droidmcp-build      # .worktrees/14-droidmcp-build
tools/new-worktree.sh 14 droidmcp-build 1    # .worktrees/14-droidmcp-build-1
```

The script branches from `master` and clones the downloaded build inputs from the main checkout.

When several subagents work on the same issue, the coordinating agent creates their numbered worktrees before starting them.

An issue is resolved in one of two ways: a pull request that closes it (`Closes #14`), or closing it with a comment that records the outcome. The owner merges pull requests. Work that belongs to no issue is committed on `master` directly.

Clean up once an issue is resolved and no work is left uncommitted or unmerged in its worktree. GitHub deletes the remote branch on merge.

```sh
git worktree remove .worktrees/14-droidmcp-build
git branch -d 14-droidmcp-build              # run from an up-to-date master
git fetch --prune
```

## Commits and releases

Commit messages and PR titles follow [Conventional Commits](https://www.conventionalcommits.org/) (`feat:`, `fix:`, `docs:`, `build:`, `ci:`, `refactor:`, `test:`, `chore:`). PRs are merged with a merge commit, so every commit on a branch reaches `master` and needs such a message; release-please builds `CHANGELOG.md` from them; do not edit it or `version.txt` by hand.

CI builds the APK and runs the smoke test on every PR and push to `master`.

Releases are manual, and only when the owner asks:

```sh
gh workflow run release.yml                  # opens or updates the release PR
# merge the release PR, then run it again to tag, release and attach the assets
gh workflow run release.yml
```

Each release carries the signed APK, a source zip, `SHA256SUMS` and the GPL/LGPL source: the upstream Android engine source archive (glibc, bash), Pi-Bolt at the bundled tag, its WebKit commit and the espeak-ng fork used by the phonemizer program (`tools/engine-sources.sh`). Those four archives must accompany any APK that is shared.

The engine version is pinned by hand. A bump changes `prepare_engine.py`, `build.sh`, `tools/new-worktree.sh`, `tools/engine-sources.sh`, `tools/probe.sh`, `tools/smoke.sh`, `ci.yml` and the docs together.

## Code conventions

- Java source and target level 8, `minSdk` 28, `targetSdk` 35.
- Match the surrounding code's compact style. There is no formatter or linter.
- The engine's prefix relocation relies on the application ID keeping its length (`nl.fiechtor.agent`, 17 characters). Do not rename it.

## Security

- The provider key reaches the engine only through the `AGENT_LAB_KEY` environment variable. Never write it to `models.json`, logs or the UI, and never log the output of `auth check --credentials`.
- Agent profiles get only what they are explicitly granted.
- A profile with shell access is fully trusted: it can reach the provider key and all app data. A command guard catches mistakes; it is not a security boundary (#10, #25).

## Planning

Current work is planned with wayfinder on GitHub Issues (`fiechtor/agent-lab-android`): the map is issue #1. It produces decisions, not code. Research notes live in `docs/research/`. The spec for the built version is in `docs/spec/`, and for what follows it in `docs/spec/next/`.

The old wake router app (`wakework-router-android`) is retired as a routing target; wake words live inside Agent Lab and its old settings cannot be imported.
