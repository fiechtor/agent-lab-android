# Chat rendering prototype (issue #65)

Throwaway standalone Android app for comparing three ways to show replies, tool calls and thinking
in the chat. Package `nl.fiechtor.chatproto`, no Gradle, no network permission, no provider and no
engine: the conversation is the fixed sample in `Sample.java`.

## Build

Needs Docker (the build runs in the `agentlab-build` image used by `tools/docker-build.sh`).

```sh
prototype/chat-rendering/build.sh
```

This writes `prototype/chat-rendering/build/ChatRenderingProto.apk`. The script downloads the four
commonmark-java 0.33.0 jars listed with SHA-256 hashes in `jars.lock`, packages the library's
`entities.txt` resource, compiles `src/` against Android 35, dexes with d8 and signs with a
throwaway debug keystore under `build/`.

## Install and try it

On the emulator bench (all adb goes through `tools/emulator.sh`):

```sh
tools/emulator.sh start
tools/emulator.sh adb install -r prototype/chat-rendering/build/ChatRenderingProto.apk
tools/emulator.sh adb shell am start -n nl.fiechtor.chatproto/.MainActivity
```

The app opens on the complete sample conversation. The header has three chips:

- **A · Lines / B · Answer first / C · Cards** — tap to cycle the variant on the same conversation.
- **Show thinking: on/off** — hides every thinking block; while thinking streams with it off, only
  `Thinking…` shows in the status line.
- **Replay / Pause / Resume** — resets the chat and feeds the sample as timed events, so streaming,
  waiting, refused, failed and running states are visible. Pause is handy for inspecting a live
  state. Tap a call line (A/B) or the group header (B) to expand; thinking lines expand on tap;
  **Show all** opens the full-screen monospace output viewer; links show their address with Open
  and Copy. Copy Markdown copies the reply source.

## What each variant does

- **A · Lines** — owner bubbles, assistant replies full width without a bubble. One compact line per
  call in order, narration stays in place, thinking is a collapsed line, tables scroll sideways.
- **B · Answer first** — same messages with larger turn spacing. All calls, narration and thinking
  of an assistant turn are collected into one collapsible group above the final answer. While live
  the closed group shows only the current step; waiting, refused and failed states open the group
  themselves and the header names them.
- **C · Cards** — bubbles for both sides. Every call is a card with its arguments, status and first
  six output lines (coloured status and border for waiting/refused/failed). Thinking streams as a
  three-line live peek and then collapses; tables render as `column: value` lists, one row at a time.

## Screenshots

In `screenshots/`: top, tool calls, and table/code for each of A, B and C (plus
`B-live-current.png` and `C-live-thinking.png` for the live replay states).

## Notes

This is a prototype, not the app: the sample is canned, the full-screen output viewer and link
dialog are local, and the confirmation sheet is represented by the `waiting for you` state and an
expanded line/card rather than the real sheet.
