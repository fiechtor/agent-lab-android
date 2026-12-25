# How replies, tool calls and thinking could look in the chat

Research for [issue #65](https://github.com/fiechtor/agent-lab-android/issues/65), map [#64](https://github.com/fiechtor/agent-lab-android/issues/64). Checked on 2026-12-25. The input to a switchable prototype; the owner picks.

## Recommendation

- Markdown: parse with **commonmark-java**, draw with our own block views and Spannables. No WebView.
- Tool calls: **one line per call**, expanding in place; long output opens full screen.
- Thinking: **one collapsed line** per block, live while streaming, with an app-wide "Show thinking" switch.

That is variant A below.

## What the engine gives us

Checked against Pi 1.10.0's `docs/json.md`, `message-types.md` and `session-format.md`, and by a probe: the desktop build of the pinned Pi-Bolt 1.6.0 in RPC mode with `assets/gate.js`, a mock provider sending `reasoning_content` and three parallel `read` calls (one succeeding, one failing, one denied). The Android binary was not run.

### Live events

| Event | Carries |
|---|---|
| `message_update` → `assistantMessageEvent` | `text_start/delta/end`, `thinking_start/delta/end`, `toolcall_start` (`id`, `toolName`), `toolcall_delta` (argument JSON fragments), `toolcall_end` (`toolCall`), each with `contentIndex` |
| `message_end` | the final message: ordered `content` blocks `text`, `thinking`, `toolCall {id,name,arguments}`; `stopReason`, `errorMessage` |
| `tool_execution_start` | `toolCallId`, `toolName`, `args` |
| `tool_execution_update` | the same plus `partialResult`. `bash` sends the current output tail: replace, don't append |
| `tool_execution_end` | `toolCallId`, `toolName`, `result {content, details}`, `isError`, `durationMs` (absent when the tool did not run) |

Ordering the UI must cope with:

- `thinking_end` and `text_end` arrive **after** the later blocks' deltas, just before `message_end`. A thinking block is finished for display when the next block starts.
- With several calls, each `tool_execution_start` comes before that call's gate question, a denied call ends at once (before earlier calls), and results arrive in any order. Match on `toolCallId`.
- The gate and phone requests (`extension_ui_request`) carry only tool and arguments. To show "waiting for you" on the right call, `gate.js` and `phone.js` must add `toolCallId` to their payloads (and `tests/test_rpc.py` follow).

### What session files keep

Assistant messages keep `thinking`, `text` and `toolCall` blocks in order. `toolResult` messages keep `toolCallId`, `toolName`, `content`, `details`, `isError` and `durationMs`. So a reopened session can look like the live one, except:

- Partial output and thinking time are not kept. Don't show a thinking duration that vanishes on reopening, or accept that it does.
- **Refused and failed look the same** (`isError: true` plus text). Recommendation: the app and `gate.js` start every refusal reason with `Refused: `. It is persisted, and works for gate and phone refusals. `durationMs` absent is not enough: phone tools are refused inside `execute`, and validation errors lack it too.
- A call with no result (reply stopped or errored while streaming it) must show as **Not run**.
- App notices ("Stopped before it ran", MCP and skill notices) are not in the file.

### Where the app drops things today (`SessionRuntime`)

- `handle` reads only `text_delta`. Thinking and tool-call blocks are ignored; deltas of several text blocks join with no separator, and `message_end` does not replace the streamed text.
- A call becomes two unrelated entries, `Tool · name` (arguments as a JSON string) and `Tool result` or a red `Error`. `toolCallId`, `details`, `durationMs`, `tool_execution_update` and image blocks are lost.
- `loadHistory` puts all of a message's text before its calls, ignores thinking, `errorMessage`, `stopReason` and `compactionSummary`, and uses `get_messages`, which is the *model context*: after compaction the older chat is gone. Use `get_entries` and walk `parentId` back from `leafId` (as `SessionReader.branch` does on the file).
- `loadHistory` does **not redact**. Live tool results are redacted and MCP results cleaned; reopened ones are not. Arguments are never redacted. Apply both to everything shown, on both paths.

### Thinking needs a provider that sends it

`EngineFiles.modelsJson` does not set `"reasoning": true`, so the engine treats every model as non-reasoning: the profile's thinking level is clamped to `off` and no `reasoning_effort` is sent (probe: `None` without the flag, `high` with it). **The thinking setting has no effect today.** Thinking still appears when a provider streams `reasoning_content`, `reasoning` or `reasoning_text` unasked. Fixing the flag is a separate decision (some endpoints may reject the parameter for models without reasoning); rendering does not depend on it.

## 1. Markdown

Model output is untrusted, and so is anything it quotes from mail, notifications or web pages.

| Option | Adds | For | Against |
|---|---|---|---|
| A. Own parser → blocks and Spannables | ~500 lines | no dependency; exactly our subset; testable in `java-tests` | nesting, emphasis and escapes are easy to get wrong |
| **B. commonmark-java 0.33.0 → our renderer** | 4 jars, ~270 KB; 163 KB dexed; ~250 lines of renderer | correct CommonMark and GFM tables; we decide what each node may do | one packaging step (below) |
| C. Markwon 4.6.2 | 3 AARs plus old commonmark 0.13 jars | ready-made Spannables | last release 2021; weak tables; opens any link scheme |
| D. WebView + HTML | commonmark's HTML renderer or a JS library | best tables, one selection across a reply | a browser engine fed untrusted input; poor fit with native cards and streaming |

**B, checked against the artifacts** (Maven Central jars and POMs):

- `org.commonmark:commonmark`, `-ext-gfm-tables`, `-ext-gfm-strikethrough`, `-ext-task-list-items`: plain jars, BSD-2-Clause, no runtime dependencies besides the core. Skip `-ext-autolink` (needs `org.nibor.autolink`); link bare URLs with `Patterns.WEB_URL`.
- Its README: Java 11; Android supported on a best-effort basis, **minimum API 24**. Class files are Java 11; the Docker image's `d8 --min-api 28` dexed all four. Not yet run on a device.
- **Trap:** it reads `org/commonmark/internal/util/entities.txt` as a Java resource, and `build.sh` packages none. Without adding that file to the APK, the first HTML entity in a reply would fail. A few lines in `build.sh`.
- Also: add the modules to `tools/resolve-deps.py` and `deps.lock`, names to `licenses/LIBRARIES.md` and the BSD text to what Settings shows. `tests/java-tests.sh` runs in CI without downloading libraries, so it must fetch these jars to test the block model.

**C, checked:** `io.noties.markwon:core`, `ext-tables`, `ext-strikethrough` 4.6.2 (Apache-2.0) are AARs on `com.atlassian.commonmark` 0.13.0 (which also needs a resource, `entities.properties`) and `androidx.annotation`. `build.sh` would take only `classes.jar`; the dropped resource ids are referenced only by the image scheduler. `ext-tables` documents equal-width columns, no horizontal scrolling (that needs `recycler-table`, RecyclerView and XML), no copying of table text and a special movement method for links. Its default link resolver sends any scheme to `ACTION_VIEW`, adding `https` only when there is none. flexmark-java was not considered further: 11 jars for the same job.

### How B draws a reply

`parse → list of blocks → views`, one column per reply:

- Paragraphs, headings, lists, quotes, rules: selectable `TextView`s with Spannables.
- **Code blocks:** monospace in a `HorizontalScrollView`, language label and Copy. No highlighting.
- **Tables:** `TableLayout` in a `HorizontalScrollView`; cell text wraps at about 60% of screen width.
- **Copy reply** copies the Markdown source, since selection no longer spans blocks.
- The owner's own messages stay plain text.

**Untrusted input, for B** (A the same):

| Input | Behaviour |
|---|---|
| Raw HTML (`HtmlInline`, `HtmlBlock`) | shown as literal text, never interpreted |
| Links | only `http`, `https` and `mailto` are tappable; a tap shows the full address with Open and Copy. Others stay text |
| Images | **never fetched**; shown as a link "image: alt". Fetching would let a reply send private data out in the URL |
| Invisible and bidi characters | stripped from link targets, tool names and arguments (`McpServers.clean`) |
| Huge or deeply nested text | cap nesting and views; on any failure show plain text |

For C: images and HTML need extra plugins (leave them out), and the link resolver must be replaced. For D: JavaScript off, `setBlockNetworkLoads(true)` (the app has internet permission, so images would load), `escapeHtml(true)` and `sanitizeUrls(true)` (commonmark does not sanitize beyond that), and every navigation intercepted.

**Streaming.** Probed on the desktop JVM: unclosed `**` or backtick shows literally until closed; an unclosed fence is already a code block; a table is plain text until its delimiter row starts. All acceptable. Re-parse the whole reply at most every ~100 ms and rebuild only blocks that changed (17,000 characters parse in under 1 ms there, warm; view building is the cost to watch). Also hide an unclosed trailing `<speak>`, which `Voice.chatText` shows until it closes.

## 2. Tool calls

States: **preparing** (arguments streaming), **running**, **waiting for you** (confirmation or ask), **done**, **failed**, **refused**, **not run**. Mark each with a symbol and a word, not colour alone.

| Option | Looks like | For | Against |
|---|---|---|---|
| **One line per call** | `✓ read · notes/plan.md`; tap for arguments and output | compact, chronological, simple | a long agent run is still a long list |
| Card per call | title, arguments, first lines of output, status | results visible without tapping | the answer drowns |
| Group per turn | `Worked · 6 steps · 1 refused` above the answer | the answer stands out | text before a call must move into the group once the call appears; hides what happened |
| Today's two bubbles | call and result apart | none | pairs break with parallel calls |

The line's summary is the one argument that says what happens (path, command, query, recipient), else the first. Failed and refused lines show the first line of the reason without tapping. Confirmations keep today's sheet; the line says "waiting for you" and tapping it reopens the sheet if dismissed. `ask` shows the question and the answer; `todo` stays one line, as the list is above the message box.

**Long output.** Expanding in place shows at most ~8 lines / 600 characters, then "Show all (312 lines)", which opens a full-screen monospace viewer with Copy. Expanding everything in place makes a huge `TextView`; a scroll box inside the chat is awkward by touch. The engine already truncates `read` and `bash` (50 KB or 2000 lines) and `PhoneTools.clip` cuts at 50,000 characters; the viewer should still cap what it lays out. Tool output is plain text, never Markdown. Image results show as `[image]`.

## 3. Thinking

Display ("Show thinking") is app-wide and separate from the profile's thinking *level*. Off: no blocks, only "Thinking…" in the status bar. Redacted or empty blocks show nothing. Draw as muted plain text.

| Option | While streaming | Afterwards | Trade-off |
|---|---|---|---|
| **Collapsed line** | `▸ Thinking… 12 s`, expandable | `▸ Thought` | quiet; progress hidden unless opened |
| Live peek | last 3 lines, rolling | collapses to `▸ Thought` | feels alive; moving text, height jump |
| Open box | grows in full | stays until collapsed | can bury the answer |

An expanded block stays expanded until the owner closes it, during and after streaming.

## Required in every variant

- A model of one turn's ordered parts (text, thinking, call with state and result), filled by both live events and history.
- Keep views across updates. `renderChat` now removes everything on each change, which would lose expanded state, selection and horizontal scroll.
- Follow the bottom only when already there; today every delta forces it.

## Prototype: three variants

A header chip switches A → B → C on the same fixed conversation; a second toggles "Show thinking"; **Replay** feeds it as timed events, so streaming is visible without a provider. All three use renderer B; if the prototype avoids the dependency, a throwaway parser for the sample is enough.

| | **A. Lines** (recommended) | **B. Answer first** | **C. Cards** |
|---|---|---|---|
| Messages | replies full width without a bubble; owner's in a bubble | same as A, larger space between turns | bubbles for both, as today |
| Calls | one line each, in order | one group per turn, collapsed; live it shows only the current step. Expanded: lines | a card each with arguments and first 6 output lines |
| Narration between calls | stays in place | moves into the group | stays in place |
| Thinking | collapsed line | inside the group | live 3-line peek, then collapsed |
| Waiting, refused, failed | on the line | group header says so and opens by itself | coloured status on the card |
| Tables | scroll sideways | scroll sideways | each row as a "column: value" list |

### Sample conversation

1. **Owner:** "Plan my Saturday from my notes and calendar, and text Sam that I'll be 20 minutes late."
2. **Assistant turn**, in this order: thinking (~10 lines); "I'll check your notes and calendar."; three parallel calls: `read notes/saturday.md` (done), `phone_` calendar lookup (done, long JSON), `read notes/old.md` (failed, no such file); more thinking; `phone_` send SMS (waiting for you, then **refused**); `phone_` send SMS with new text (waiting, then done); `bash` printing 300 lines with live updates; `web` fetch still running at one Replay step.
3. **Final answer** with: two headings; bold, italic, strikethrough, inline code; a nested numbered and bulleted list with task boxes; a quote; a 5-column table with a long cell; a fenced `python` block with a 120-character line; a `https` link, a bare URL, a `javascript:` link, `![chart](https://example.com/c.png?d=secret)`, `<b>raw HTML</b>`, `&amp;`; a `<speak>` block.
4. **Owner:** "Also delete the old note." **Assistant:** `bash rm notes/old.md`, stopped by the owner while the reply streams, leaving a half sentence, an unclosed fence and a call **not run**.
5. **Owner:** "Try again." A provider error.

## Not verified

Nothing was run on a phone or emulator. Unknown: commonmark on ART, view cost of long chats and streaming tables on the phone, link taps together with text selection, and the WebView settings in D.
