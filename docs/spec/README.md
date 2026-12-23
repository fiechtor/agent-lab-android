# Spec: the next version of Agent Lab

What to build, from the decisions on the [planning map](https://github.com/fiechtor/agent-lab-android/issues/1). Words are used as in [`CONTEXT.md`](../../CONTEXT.md). Numbers like (#7) name the issue holding a decision and its reasons. The work is tracked by one build issue per slice.

## Build order

| Step | Spec | Release after |
|---|---|---|
| 1 | [Engine](01-engine.md) | yes |
| 2 | [Profiles and sessions](02-profiles-and-sessions.md) | |
| 3 | [Grants and confirmations](03-grants-and-confirmations.md) | |
| 4 | [Workspaces and files](04-workspaces-and-files.md) | yes |
| 5 | [Phone tools](05-phone-tools.md) | |
| 6 | [Shell](06-shell.md) | |
| 7 | [MCP servers](07-mcp.md) | yes |
| 8 | [Launching](08-launching.md) | |
| 9 | [Voice mode](09-voice.md) | |
| 10 | [Skills, extensions and the Builder](10-skills-extensions-builder.md) | yes |

Releases are cut when the owner asks.

## Rules for every slice

- Each ends with an app that can be installed and tried, and merges to `master` in a working state (#34).
- From step 2 on, app data (profiles, sessions, keys, grants) survives upgrades.
- Stay on `build.sh`, Java and hand-built views ([ADR 0001](../adr/0001-build-sh-and-java.md)).
- Done means: it builds, CI passes (with new Java tests for logic that runs off the phone), and it has been checked on the phone.
- An agent checks on the phone with a separate test app that has its own application ID (17 characters, such as `nl.fiechtor.probe`) and its own data. Only the owner installs on the real Agent Lab.
- What needs the owner's hands or voice is listed in the pull request.

## Not in this version

Our own phone tools in place of droid-mcp, limits of a grant to a folder or app, stdio MCP and OAuth, full-duplex voice, voice as a sheet over other apps or with the screen off or in Dutch, sherpa-onnx speech, the assistant role (#28), Play Store and other users, scheduled or notification-triggered runs, on-device models, export and backup, memory beyond `AGENTS.md` (#21), shell isolation (#25), extra shell programs, subagents (#31).

## Not decided

The planning did not cover these. The slice that meets one asks the owner; it does not decide silently.

- The screen for adding and editing providers (keys are shared; a profile refers to a provider).
- The name of the profile created from today's settings.
- Which provider and model the built-in Builder starts with.
- Whether anything can be restored from quarantine.
- Skills: how the owner adds one by hand.
