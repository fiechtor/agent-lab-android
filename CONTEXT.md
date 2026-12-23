# Agent Lab

An on-device agent harness for Android, used by its owner on their own phone.

## Language

**Agent profile**:
A named configuration of an agent: its system prompt, model, granted phone tools, shell access, skills, extensions and MCP servers. It has only what it is explicitly granted.
_Avoid_: Agent, persona, mode

**Session**:
One conversation with one agent profile, with its own chat history. A profile has many sessions.
_Avoid_: Chat, thread

**Workspace**:
The private folder of one agent profile, where its files and `AGENTS.md` live. All its sessions share it.
_Avoid_: Sandbox, working directory

**Quarantine**:
Where deleted agent profiles and sessions are kept. No agent can read it.
_Avoid_: Trash, archive

**Extension**:
An on-device addition that gives agent profiles new tools.
_Avoid_: Plugin

**Builder agent**:
The agent profile specialised in writing extensions.
