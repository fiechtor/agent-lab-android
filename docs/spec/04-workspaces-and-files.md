# Workspaces and files (#8, #9)

- One workspace per profile, app-private, shared by its sessions and by no other profile. Its `AGENTS.md` loads the way Pi loads it.
- The engine's file tools work only inside the workspace: the gate refuses other paths. A fixed limit, not a setting. It does not bind the shell.
- Files moved by the app, not by an agent tool:
  - In: files the owner attaches or shares to Agent Lab are copied to `inbox/`.
  - Out: files in `outbox/` are copied to `Documents/AgentLab/<profile>/`, even without a *Your files* grant.
- The app takes `MANAGE_EXTERNAL_STORAGE` (for `outbox/` and the *Your files* tools).
