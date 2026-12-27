---
name: using-shell
description: How to use your shell on this phone.
---
# Shell

These notes cover only the tools you have. Whether a call waits for the owner's confirmation is set by this profile's grants.

- `bash`: runs in your workspace on Android, with a small set of programs. Check that a program exists (`command -v name`) before you rely on it.
- `bash`: there is no package manager and no root. Do not try to install system software.
- `bash`: keep output short; filter or count instead of printing large files.
- `bash`: a command cannot answer prompts. Pass the options that make it non-interactive.
- `bash`: the shell reaches all of the app's data. Look before you delete or overwrite, and keep to what the owner asked.
- `bash`: some risky commands are always put to the owner, whatever the grant. If one is refused, do not rephrase it to get around the check.
