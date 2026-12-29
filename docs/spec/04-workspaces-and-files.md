# Workspaces and files (#8, #9)

- One workspace per profile, app-private, shared by its sessions and by no other profile. Its `AGENTS.md` loads the way Pi loads it.
- The engine's file tools work only inside the workspace: the gate refuses other paths. A fixed limit, not a setting. It does not bind the shell. One exception (#52): `read`, `grep`, `find` and `ls` may also open the session's own skill copies. A session with skills has `read` even without the grant, for those copies only, and they are read without a confirmation (#130).
- Each profile gets its own export folder under `Documents/AgentLab/`. When a name is taken (another profile, including a deleted one, or names that sanitise to the same folder), add a suffix such as `Research (2)`. The folder a profile got stays its own across restarts and restore.
- Files moved by the app, not by an agent tool:
  - In: files the owner attaches or shares to Agent Lab are copied to `inbox/`.
  - Out: a file in `outbox/` is copied to the profile's export folder, even without a *Your files* grant, only when it changed in `outbox/` since it was last copied. The owner's edits and deletions in Documents are left alone until that outbox file changes.
- The app takes `MANAGE_EXTERNAL_STORAGE` (for `outbox/` and the *Your files* tools).
