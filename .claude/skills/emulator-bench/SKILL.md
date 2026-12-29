---
name: emulator-bench
description: Check Agent Lab on the Android emulator with the repo's bench tools - probe app build and upgrade, screen driving, dummy HTTPS provider. Use when a change needs verifying on a device, a device check or screenshot is asked for, or an upgrade from master has to be tested.
---

# Emulator bench

Use these tools; do not write your own UI driver, provider or probe patch. If one is wrong, fix it in your branch. Run from the root of your checkout or worktree.

| Tool | Does |
|---|---|
| `tools/emulator.sh` | `start`, `wait [seconds]`, `status`, `stop`, `adb <args>` |
| `tools/probe.sh <ref>` | builds the probe app from a commit and installs it over the previous one |
| `tools/ui.py` | reads and drives the screen by its text |
| `tools/dummy_provider.py` | scripted OpenAI-compatible HTTPS provider |
| `tools/smoke.sh` | desktop engine test (no emulator) |

## Rules

- The owner's phone is on the same `adb` server. Reach adb only through `tools/emulator.sh adb ...`, which names the serial and refuses anything but `emulator-<port>`. Do not run `adb` directly and never touch the phone.
- One agent on the emulator at a time. Use it only when your task says it is yours.
- If Safety Net blocks a command, do not work around it. No step here needs you to name a keystore file.

## A check, start to end

```sh
tools/emulator.sh start                    # AVD agentlab, emulator-5554; waits for boot
tools/probe.sh --fresh origin/master       # --fresh uninstalls any earlier probe and its data
python3 tools/dummy_provider.py            # leave running in the background; prints the URL and key
# set up in the app (below), then upgrade to your committed work:
tools/probe.sh HEAD
# ... checks ...
tools/emulator.sh adb uninstall nl.fiechtor.probe
tools/emulator.sh stop
```

The first run of `probe.sh` needs Docker and downloads the engine inputs; `ui.py wait "Engine ready"` after each install. `probe.sh` builds committed work only, so commit first.

Setting up: notifications prompt, tap `ALLOW` or `DON’T ALLOW`; `Configure inference`; `Providers`, `Add provider`, `Custom`, base URL `https://10.0.2.2:8787/v1`, key `dummy-secret`, the save icon (`tap "Save "`); `Back` until the main page; `Profiles`, `Add profile`, name it, `MCP, skills, extensions` and `Tools` as needed, `Model` to pick one, the save icon; `Close`. An app from before the Settings categories (#120) has one long page with `Save provider` and `Save profile` buttons and `Done`.

## Screen

```sh
tools/ui.py show                        # text, centre x y, [on]/[off] for switches
tools/ui.py tap "Add provider"          # also: tap <label> exact, tap <label> 1 (second match)
tools/ui.py tap "api.example.com"; tools/ui.py text 'https://10.0.2.2:8787/v1'
tools/ui.py wait "Engine ready" 60      # also: tapxy, clear, key KEYCODE_BACK, swipe up|down
tools/ui.py shot /path/in/scratch.png
```

An empty field is found by its hint text. Close the keyboard with `key KEYCODE_BACK` before tapping what it covers. A label below the fold is not found until you swipe.

## Dummy provider

What you type in the app scripts the reply:

```text
call write {"path": "outbox/a.txt", "content": "hi"}     a tool call; one line each for several
think Look first.                                         reasoning before the reply or calls
say I will check.                                         text before the calls
markdown                                                  the reply (after any calls) is a Markdown sample
hold 20                                                   pauses mid-reply (live thinking, Stop with a call streamed)
stream 200                                                a long reply that arrives a few lines at a time
usage 200000                                              reports that many prompt tokens, so the engine compacts
slow 30                                                   delays the reply (running state, queue, background)
find SOME-MARKER                                          "seen" or "missing": was it in the prompt or history
```

Its stdout shows each request's offered tools, the last message, and whether the key arrived (`auth=ok`), never the header itself. `ui.py text` cannot type a newline: write ` ;; ` between lines.

## Probe app

`nl.fiechtor.probe`: your commit with a new package ID, `debuggable`, and the dummy provider's throwaway CA added to the engine's trust bundle. App code is unpatched. Every probe is signed with one throwaway key under `~/.cache/agentlab/probe` (`AGENTLAB_CACHE` moves it), so a later one upgrades an earlier one and keeps its data. Nothing is edited in the checkout.

Inspect its files with `tools/emulator.sh adb shell run-as nl.fiechtor.probe ls -R files/profiles`, its log with `tools/emulator.sh adb logcat -d --pid="$(tools/emulator.sh adb shell pidof nl.fiechtor.probe)"`.

## Hygiene

Before you end, undo what you changed on the device:

- PIN: `tools/emulator.sh adb shell locksettings clear --old 1234`. Use 1234 when you set one; `start` knows only that PIN.
- Permissions and app ops you granted, and any `settings put`, `dumpsys battery` or `deviceidle` override (`... reset`, `deviceidle unforce`).
- Files you pushed to shared storage, then the probe app and `tools/emulator.sh stop`. Stop the dummy provider by its task or process ID.

If the emulator is stuck, `tools/emulator.sh stop` and start again. `start -wipe-data` erases the whole AVD; use it only when a restart does not help.

A "System UI isn't responding" dialog after boot: `tools/ui.py tap Wait exact`.

## Limits

Say "emulator, not phone" in what you report. The emulator is stock Android (API 35, arm64, headless):

- It does not show the phone maker's battery killing, notification or lock-screen behaviour, or other Android versions.
- Keystore is software-backed; there is no fingerprint hardware in use.
- The dummy provider proves the app's handling of a reply, not how a real model or provider behaves.
- The probe is not the release build: other package ID, debuggable, other signing key. A release-signed upgrade of `nl.fiechtor.agent` is not covered.
