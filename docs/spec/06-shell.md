# Shell (#10, #27)

- A profile with `bash` is **fully trusted**: it can reach the provider key, all app data, shared storage, its own grants and the network. Granting it first shows a warning saying so. Ask by default. No sandbox.
- Guard: our gate calls cc-safety-net's `checkCommand` (2.11.0 tested) and turns a hit into a tap-only confirmation (Deny or Run anyway), even under Allow or a matching rule.
- Protected paths: app records, sessions, quarantine, other workspaces, shared storage including `/mnt/sdcard`.
- Set `CC_SAFETY_NET_PROJECT_TIGHTEN_ONLY=1`, or a policy file in the workspace switches protection off.
- Replace `bash` with one whose environment lacks `AGENT_LAB_KEY`. `/proc` still shows it.
- No programs added. Android's toybox tools and `curl` are on `PATH`; files in app data cannot be executed directly (#2).
- The guard catches plain mistakes only: wildcards, parent-folder searches, built paths and script files get through (25 of 39 stopped, 30 of 32 ordinary commands passed).
- Prototype: branch `27-cc-safety-net`.
