# What the bundled Pi-Bolt engine supports

Research for issue #3. Subject: Pi-Bolt engine 1.1.7, as packaged in Android pack 0.7.2 and trimmed by `prepare_engine.py`.

## How claims were checked

- **[source]**: read in `opensec-git/Pi-Bolt` at tag `bolt-v1.1.7` (`b79762be`), the release the pack pins (`versions.env`). `packages/` showed no differences from `android-v0.7.2` (`1f25c454`). Paths below are relative to `packages/coding-agent/` unless noted.
- **[apk]**: inspected the upstream `pi-bolt-android-0.7.2.apk` (SHA-256 `3ca858c3…746bd`, matches the pin). Its manifest says engine 1.1.7, and the binary carries the build string `1.1.7 arm64 jit-off 9606e2f852e92ee9`. The shipped `docs/mcp.md` and `docs/cli.md` are identical to the tag's.
- **[not verified]**: not established. Nothing here was run, on a device or elsewhere. The binary was not rebuilt from the tag.

`upstream-engine-sources.tar` in this repo holds the pack build scripts and the glibc, git, curl, bash and busybox sources. It does **not** hold the Pi-Bolt engine source.

## Summary

The engine has MCP, skills, extensions, tool allow and deny lists, a blocking `tool_call` hook, saved sessions and a full RPC protocol. The app turns most of this off with flags. The trimmed pack mainly removes programs (Node, Python, git, busybox, rg, fd, curl) and the four bundled extensions, not engine features.

## MCP client [source]

`docs/mcp.md`, `src/extensions/mcp/`, `src/core/mcp-servers.ts`.

- **Transports**: stdio and streamable HTTP. Legacy SSE is rejected.
- **Config**: `<agent dir>/mcp.json`, plus `<cwd>/.pi/mcp.json` only if the project is trusted. A project entry replaces a user entry of the same name.
- **Format**: `{"mcpServers": {"name": {...}}}`. stdio takes `command`, `args`, `env`, `cwd`; HTTP takes `url`, `headers`, `oauth`. Both take `timeout`, `enabled`, `description`, `exposure`, `toolExposure`. `env` and `headers` expand `${VAR}` and `!command`.
- **Tool names**: `mcp__<server>__<tool>`.
- **Exposure**: `codemode` (the default: callable only from scripts), `deferred` (found via `tool_search`), `direct` (declared to the model), `hidden` (unreachable). `toolExposure` sets this per tool, with `*` patterns.
- **Extensions can add servers** for a session with `pi.registerMcpServer(name, config)`.
- **OAuth** is supported for HTTP servers; tokens go to `<agent dir>/mcp-auth.json`. Sign-in from RPC on Android is [not verified].
- **Off switches**: `--no-mcp`, and also `--no-extensions`, because MCP is a built-in extension. `--no-extensions -e builtin:mcp` keeps only MCP.
- **stdio in our pack**: there is no `node`, `npx`, `python` or `uvx` [apk], so the usual stdio servers cannot start. HTTP servers and programs or bash scripts we ship or that Android provides are what remain.
- Possible lead, [not verified]: the package manager runs the engine itself as Bun with `BUN_BE_BUN=1` when `npm` is absent (`src/core/package-manager.ts`, `getNpmCommand`). Whether this build can run JavaScript stdio servers that way is untested.

## Skills [source]

`docs/skills.md`, `src/core/resource-loader.ts`, `src/core/system-prompt.ts`.

- Agent Skills format: a directory with `SKILL.md`. Only name, description and path enter the system prompt; the model reads the file when needed.
- Found in `<agent dir>/skills`, `~/.agents/skills`, and, for trusted projects, `.pi/skills` and `.agents/skills`.
- `--skill <path>` (repeatable) adds one; `--no-skills` stops discovery but keeps explicit `--skill` paths. So a profile can get an exact set.
- The skill list appears only if `read` or `bash` is active.
- The pack ships one skill, `pibolt-mobile-ui`, loaded unless `--no-skills` [apk].

## Extensions [source]

`docs/extensions.md`, `src/core/extensions/`.

- TypeScript or JavaScript modules, loaded through jiti (no compile step).
- They can register tools, commands, providers and MCP servers, change the active tools, ask the user questions, and hook the lifecycle.
- Found in `<agent dir>/extensions`, `.pi/extensions` (trusted only), `settings.json`, and `-e <path>`. `--no-extensions` leaves only the `-e` ones.
- They run with the engine's full permissions. There is no sandbox.
- This is a jit-off build [apk]. Packages that need the JIT (`@ff-labs/fff-bun`) throw (`src/core/extensions/loader.ts`). Extension speed and native dependencies on the phone are [not verified].
- Installing packages with `pi install` without npm is [not verified].

## Per-tool allowlisting and permission hooks [source]

`docs/cli.md` (Tools), `src/core/agent-session.ts` (`_isAllowedTool`, `_beforeToolCall`).

- Built-in tools: `read`, `bash`, `edit`, `write`, `grep`, `find`, `ls` (and `powershell`, Windows only).
- `--tools a,b,'mcp__phone__get_*'` is an allowlist with `*` patterns; `--exclude-tools` is a denylist; `--no-builtin-tools` keeps only extension tools; `--no-tools` removes everything, MCP included.
- **Trap**: `--tools` does not filter MCP tools unless at least one entry starts with `mcp__`. Without such an entry, MCP tools stay registered for `codemode` and `tool_search`. A profile with no MCP access should pass `--no-mcp`.
- **Hook**: an extension's `pi.on("tool_call", …)` can return `{block: true, reason}` or change the arguments. It applies to built-in, extension and MCP tools, including calls made from codemode. A handler that throws blocks the call.
- A hook can ask the user with `ctx.ui.confirm`, which in RPC mode arrives as an `extension_ui_request` that the client must answer. The app has no handling for this today.
- There is no built-in permission prompt or per-path file policy: `read` and `write` are limited only by Android's app sandbox. Path rules would be an extension.
- What happens if a gate extension fails to load is [not verified].

## Session persistence and past sessions [source]

`docs/sessions.md`, `docs/session-format.md`, `src/core/session-manager.ts`.

- Saved by default as JSONL trees under `<agent dir>/sessions/--<cwd with separators as dashes>--/<timestamp>_<id>.jsonl`. The app currently passes `--no-session`, so nothing is saved.
- Flags: `--session-dir`, `--session`, `--session-id`, `--continue`, `--fork`, `--name`.
- RPC: `new_session`, `switch_session`, `fork`, `clone`, `set_session_name`, `get_messages`, `get_entries`, `get_tree`, all for the current session or by known path.
- **RPC has no command to list sessions.** Choices: the app reads the files itself, or an extension uses the exported `SessionManager.list`/`listAll`.
- There is no built-in tool for the model to read past sessions. It needs an extension tool, or `read` access to the session directory.

## RPC mode [source]

`docs/rpc.md`, `docs/rpc-commands.md`, `src/modes/rpc/rpc-types.ts`.

- JSON lines on stdin and stdout.
- Commands: `prompt`, `steer`, `follow_up` (prompts and steering take images), `abort`, `clear_queue`; model and thinking level; compaction and retry; `bash`; the session commands above; `get_state`, `get_commands`, `get_providers`, `get_session_stats`, `export_html`; extension pages and subagent subscriptions.
- Events: streamed messages, tool execution, `agent_settled`. Extension UI: `select`, `confirm`, `input`, `editor`, `notify`, and the mobile UI kit views for clients that declare them (`docs/mobile-ui.md`).
- There is no command to change tools, skills or MCP servers on a running process, or to list tools. Set these by flags and files at start, so **switching profile means a new process**.
- The RPC `bash` command runs a shell regardless of `--tools`. It is a client command, not a model tool.
- Project trust: with no saved decision and the default `ask`, a run that cannot prompt treats the project as untrusted. `--approve` and `--no-approve` force it.

## The shell tool and the trimmed pack

[apk]

- Kept: the engine, glibc, bash (`bin/bash`, `bin/sh`), CA certificates, terminfo, the package docs, themes and the skill. The declared library dependencies of `libpibolt.so` and `libbash_exe.so` are covered.
- Removed: busybox (so `PREFIX/bin` has no `ls`, `grep`, `sed`, `which`), git, curl, rg, fd, Node/npm, Python/pip, esbuild, and the extensions `opensec-pi-subagents` 0.20.9, `opensec-pi-todo` 2.13.1, `pi-web-access` 0.44.0, `@juicesharp/rpiv-ask-user-question` 2.15.0. So there are no subagents, todo list, web search/fetch or ask-user tool.

[source]

- `bash` is a normal built-in tool in RPC mode. The app disables it with `--no-builtin-tools`.
- It looks for `/bin/bash`, then runs `which bash`, then falls back to `sh` (`src/utils/shell.ts`). Our `PATH` ends in `/system/bin`, so it depends on Android's `which` and toybox. `shellPath` in `settings.json` sets it explicitly. Actual behaviour on the phone is [not verified] (issue #2).
- `grep` and `find` run in-process in Pi-Bolt builds, so they should not need rg or fd.
- Commands inherit the engine's environment, **including `AGENT_LAB_KEY`** (`getShellEnv`).
- `codemode` runs QuickJS compiled to WebAssembly. Whether it works in this jit-off build on Android is [not verified]. Using `direct` MCP exposure avoids depending on it.

## Consequences for the design

1. A profile maps well onto one process: its own `PI_CODING_AGENT_DIR` (settings, `mcp.json`, skills, extensions, sessions) plus `--tools`, `--skill`, `-e`. `~/.agents/skills` follows `HOME` and would be shared unless `HOME` differs too or `--no-skills` is used.
2. Tool lists are not a security boundary once a profile has `bash`: all profiles share one Android UID, so a shell can read other profiles' sessions and the provider key.
3. A profile with `write` or `bash` could edit its own settings, `mcp.json` or extensions and widen its grants on the next start. The app should rewrite these at each start and control which `-e` paths load. This matters for the Builder agent's approval step.
4. Phone tools can reach the engine as an HTTP MCP server or as an extension that bridges to the app. stdio is the weak option.

## Not verified

- Anything at run time on Android: bash, `which`, codemode, MCP connections, OAuth, extension loading, `BUN_BE_BUN`.
- Behaviour of engine releases newer than 1.1.7 (upstream is at 1.6.0); none of the above should be assumed to carry over or back.
