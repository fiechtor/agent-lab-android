# Embedding droid-mcp and granting read and write separately

Research for [issue 4](https://github.com/fiechtor/agent-lab-android/issues/4).
Source read: [stixez/droid-mcp](https://github.com/stixez/droid-mcp) at `aad2fcc` (release 0.20.0, 2026-12-22).
Nothing was built or run, neither droid-mcp nor an Agent Lab build that includes it.

## Answer

1. **Separate read and write grants work.** Registration is per tool object, not per module. Each profile gets its own registry holding only the tools it was granted. The limit is that this is enforced by our code, not by Android: permissions belong to the whole app.
2. **Embedding works without Gradle**, as far as the sources show. droid-mcp publishes prebuilt AARs, so the Kotlin and AGP requirements apply to building it, not to calling it. `build.sh` has to take on the jars, manifest entries and multidex by hand.
3. **Skip droid-mcp's HTTP server** and call the tools in-process. Pi reaches them through a small Pi extension that talks to the app over the RPC pipe it already has. This is a proposal and needs a prototype.

## What droid-mcp is

A Kotlin library of 50+ Android modules, one per area (`droid-mcp-files`, `droid-mcp-calendar`, ...), plus `droid-mcp-core`. Apache 2.0. It also ships a standalone host app.
It offers two ways to call tools ([README](https://github.com/stixez/droid-mcp#use-the-sdk)): in-process (`listToolsJson()`, `callTool()`) and an optional Ktor/Netty MCP HTTP server.

## Per-tool and read/write gating

Verified in source:

- A tool is one `McpTool` object with a `name` and `annotations` (`readOnlyHint`, `destructiveHint`, `openWorldHint`) ([McpTool.kt](https://github.com/stixez/droid-mcp/blob/aad2fcc/droid-mcp-core/src/main/kotlin/io/droidmcp/core/McpTool.kt)).
- A module's `all(context)` just returns a `List<McpTool>`. `Builder.addTool` / `addTools` take any tool or list, so filtering by name before registering is supported ([DroidMcp.kt](https://github.com/stixez/droid-mcp/blob/aad2fcc/droid-mcp-core/src/main/kotlin/io/droidmcp/core/DroidMcp.kt)).
- A call to a tool that is not registered returns `Unknown tool`. `setDisabledTools` also hides and blocks registered tools ([ToolRegistry.kt](https://github.com/stixez/droid-mcp/blob/aad2fcc/droid-mcp-core/src/main/kotlin/io/droidmcp/core/ToolRegistry.kt)).
- `confirmToolCalls` asks the host before destructive or open-world tools, for in-process calls too.
- For the HTTP server only: `ClientToolPolicy` limits tools per token, and `readOnly = true` keeps only tools with `readOnlyHint`.

### The two examples from the ticket

**Notification read only.** `droid-mcp-notifications` is not the one to use: `get_active_notifications` reads only the host app's own notifications. Other apps' notifications need `droid-mcp-notifications-reply` on top of `droid-mcp-notification-listener`. That module mixes read and write, so register by name:

| Grant | Tools |
|---|---|
| read | `list_notifications`, `list_repliable_notifications` |
| write | `reply_to_notification`, `dismiss_notification`, `invoke_notification_action` |

`list_notifications` has a `package_name` parameter that the model chooses. Limiting a profile to certain apps would be our own check.

**File write only.** `FilesTools.all(context)` gives the read tools; `all(context, true)` adds the write tools ([FilesTools.kt](https://github.com/stixez/droid-mcp/blob/aad2fcc/droid-mcp-files/src/main/kotlin/io/droidmcp/files/FilesTools.kt)).

| Grant | Tools |
|---|---|
| read | `browse_files`, `read_file`, `search_files` |
| write | `write_file`, `create_directory`, `move_file`, `delete_file` |

A write-only profile is possible by registering only the second row.

### Limits that matter for profiles

- **Android permissions are app-wide.** Once notification access is granted, the app can read, reply and dismiss. Only our registration keeps a profile to reading.
- **No per-folder grant.** The file tools allow all of external storage ([PathValidator.kt](https://github.com/stixez/droid-mcp/blob/aad2fcc/droid-mcp-files/src/main/kotlin/io/droidmcp/files/PathValidator.kt)). Restricting a profile to one folder means checking `path`, `source` and `destination` ourselves before dispatching.
- **App-private storage is out of reach** for these tools, for the same reason. A workspace under `/data/data/nl.fiechtor.agent` needs other file tools.
- **Scoped storage.** On Android 11+ the app sees only its own files and shared media unless it declares and is granted `MANAGE_EXTERNAL_STORAGE`. droid-mcp does not declare it.
- **A shell tool can get around grants.** A shell running under the app's UID has the app's file access whatever the file tool grants say, and can read app-private files, including other profiles' data.
- **Some state is process-global.** `NotificationStore` is shared by all registries (intended), and so is the watch registry in `droid-mcp-notification-watch`, so one profile's watches would be visible to another. Leave that module out unless needed.
- Do not add resource providers (`FilesTools.resources()` and the like) without gating them too. They are a second read path, shown when the tools they require are enabled.

## Build requirements

README: "Android 9 (API 28)+ at runtime; `compileSdk` 36+, AGP 8.9.1+ and Kotlin 2.3+ to build". The repo itself uses Kotlin 2.5.0, AGP 9.5.3, `compileSdk` 36, `minSdk` 28, Gradle 9.9.4 and Java 11 bytecode (`gradle/libs.versions.toml`, module build files).

For our `javac` + `d8` build:

- **AARs are on JitPack**, for example `com.github.stixez.droid-mcp:droid-mcp-core:0.20.0` (the `core`, `files`, `notifications-reply` and `notification-listener` AARs all return HTTP 200). GitHub releases attach only the standalone app's APKs.
- `compileSdk` 36 and the AGP minimum are checks Gradle makes on consumers. `javac` does not make them. `minSdk` 28 matches ours and `targetSdk` 35 stays ours.
- No Kotlin compiler is needed. The API is callable from Java: `DroidMcp.Companion.builder()`, `FilesTools.INSTANCE.all(context, true)`. `callTool` is a `suspend` function, so wrap it in `BuildersKt.runBlocking(EmptyCoroutineContext.INSTANCE, ...)` with an anonymous `Function2`, on a background thread.
- `javac` must be JDK 11 or newer to read the class files.

Changes `build.sh` would need:

1. Download the AARs and dependency jars with pinned SHA-256 values, as the engine APK is pinned now.
2. Unpack `classes.jar` from each AAR; put all jars on the `javac` classpath and pass them to `d8`.
3. Package `classes*.dex`. It currently zips only `classes.dex`.
4. Merge manifest entries by hand: the storage permissions and the notification listener service.

Dependencies for in-process use (from the [core POM](https://jitpack.io/com/github/stixez/droid-mcp/droid-mcp-core/0.20.0/droid-mcp-core-0.20.0.pom) and imports): `kotlin-stdlib` 2.4.21, `kotlinx-coroutines-core` 1.11.0, `kotlinx-serialization-json` and `-core` 1.13.0, `androidx.core` 1.18.0 (used for permission checks) and whatever those pull in. The POM also lists Ktor 3.6.3 and Netty 4.2.22; in core only the HTTP transport imports them.

**Not verified:** that `d8` 35.0.0 dexes these cleanly, that leaving out Ktor and Netty causes no runtime class errors (`DroidMcp` references `HttpTransport` but only constructs it when the server is enabled), and the full transitive list.

## Java glue for notifications

```java
public final class AgentNotificationListener extends McpNotificationListenerServiceBase {}
// at startup:
NotificationListenerHolder.INSTANCE.set(new ComponentName(context, AgentNotificationListener.class));
```

Declare the service with `android:permission="android.permission.BIND_NOTIFICATION_LISTENER_SERVICE"` and the `android.service.notification.NotificationListenerService` intent filter, then grant Notification access in Settings.

## How Pi would reach the tools

The engine is a child process, so something has to cross the process boundary.

| Option | How | For | Against |
|---|---|---|---|
| **A. In-process tools plus a bridge extension** (recommended) | A Pi extension registers each granted tool and forwards calls over the RPC pipe with `ctx.ui.input`; the app answers with `extension_ui_response` ([RPC extension UI](https://github.com/earendil-works/pi/blob/main/packages/coding-agent/docs/rpc-extension-ui.md)) | No port, no token, no Ktor or Netty; each engine process sees only its own registry | Uses a dialog channel as a tool channel; not tried |
| B. Embedded HTTP server, Pi's native MCP client | Pi-Bolt supports streamable HTTP MCP servers via `mcp.json` or `pi.registerMcpServer` ([mcp.md](https://github.com/opensec-git/Pi-Bolt/blob/android-v0.7.2/packages/coding-agent/docs/mcp.md)); droid-mcp accepts older protocol versions | Standard protocol, little glue | Ktor and Netty jar set in a hand-written build; a loopback port any app can reach; a shell tool could read a token and use another profile's grants |
| C. Install the droid-mcp app, do not embed | Point Pi's MCP client at it, one token per profile with its own tool set | No build changes | Second app to install and permit; grants are configured there, not in the profile |

In option A, `listToolsJson()` gives the name, description and JSON Schema for each tool. Whether `pi.registerTool` accepts that schema unchanged also needs the prototype.

Option B or C is still how user-configured external MCP servers would work, and the engine currently starts with `--no-mcp`.

## Open questions

- Prototype: build `core` + `files` with `build.sh`, and run one tool call from Pi through the bridge on the phone.
- Should the app take `MANAGE_EXTERNAL_STORAGE`?
- Where does a profile's workspace live: app-private (needs other file tools, shell can use it) or shared storage (droid-mcp tools work)?
- How are folder or app scopes expressed in a profile, given droid-mcp has neither?
- Does a profile with shell access get treated as having every file grant?
- Which confirmations does a profile need, and how does voice mode ask for them?
