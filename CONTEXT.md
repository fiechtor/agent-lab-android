# Agent Lab

An on-device agent harness for Android, used by its owner on their own phone.

## Language

**Agent profile**:
A named configuration of an agent: its system prompt, model, granted phone tools, shell access, skills, extensions and MCP servers. It has only what it is explicitly granted.
_Avoid_: Agent, persona, mode

**Phone tool**:
A tool that acts on the phone's data or functions and is run by the app, outside the engine.
_Avoid_: Droid tool

**Session**:
One conversation with one agent profile, with its own chat history. A profile has many sessions.
_Avoid_: Chat, thread

**Extension**:
An on-device addition that gives agent profiles new tools.
_Avoid_: Plugin

**Builder agent**:
The agent profile specialised in writing extensions.
