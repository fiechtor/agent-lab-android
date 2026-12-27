# Agent Lab

An on-device agent harness for Android, used by its owner on their own phone.

## Language

**Agent profile**:
A named configuration of an agent: its system prompt, model, granted phone tools, shell access, skills, extensions and MCP servers. It has only what it is explicitly granted.
_Avoid_: Agent, persona, mode

**Grant**:
The permission for one agent profile to use one tool, set to either Ask or Allow. A tool without a grant is unavailable to that profile.
_Avoid_: Permission (reserved for Android permissions)

**Confirmation**:
The owner's answer to a tool call under an Ask grant.
_Avoid_: Approval (reserved for accepting a new extension or skill)

**Rule**:
An exception on an Ask grant that lets a call with exactly matching argument values through without a confirmation.
_Avoid_: Filter, allowlist

**Phone tool**:
A tool that acts on the phone's data or functions and is run by the app, outside the engine.
_Avoid_: Droid tool

**Session**:
One conversation with one agent profile, with its own chat history. A profile has many sessions.
_Avoid_: Chat, thread

**Workspace**:
The private folder of one agent profile, where its files and `AGENTS.md` live. All its sessions share it.
_Avoid_: Sandbox, working directory

**Quarantine**:
Where deleted agent profiles, sessions and removed skills are kept. No agent can read it.
_Avoid_: Trash, archive

**Extension**:
An on-device addition that gives agent profiles new tools, and does nothing else.
_Avoid_: Plugin

**Skill**:
Written instructions, with any scripts they need, that an agent profile can be granted. An imported skill is a reviewed copy of one an MCP server offers.

**Builder agent**:
The built-in agent profile specialised in writing extensions and skills. It can also propose changes to agent profiles, which apply only once the owner approves them.

**Private content**:
SMS bodies and notification text, which do not reach the model provider unless the owner allows it.
_Avoid_: Sensitive data, secrets

**Private sending**:
Sending a message the owner writes and the agent never sees.
_Avoid_: Secure send, blind send

**Routing**:
Carrying out a spoken home command with decision and extraction models instead of the LLM.
_Avoid_: Intent detection, fast path

**Wake word**:
A locally detected phrase (with optional natural prefixes and aliases) that opens one Agent Lab profile for a voice or text turn.
_Avoid_: Hotword, route

**Wake command**:
The optional speech that follows a wake word in the same breath. While the phone is locked, only routed home commands may run, and only with Allow grants or matching rules.
_Avoid_: Launch prompt

**Personalization**:
The optional per-wake-word verifier trained from positive and negative spoken examples, compared against the baseline detector by held-out evaluation.
_Avoid_: Training (reserved for voice training)

**Voice training**:
Owner voice enrollment, three guided speech samples producing normalized speaker embeddings for owner-only wake words. It is a convenience filter, not authentication.
_Avoid_: Personalization

**Wake diagnostics**:
The optional local log of the last 100 wake events and test-mode observations (correct, false trigger, missed trigger), exportable or clearable by the owner.
_Avoid_: Telemetry
