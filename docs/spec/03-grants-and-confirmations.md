# Grants and confirmations

## Grants (#7)

- Stored per tool, shown per area with Read and Write switches, expandable to single tools. A tool that appears later is off until granted.
- Each grant is Ask or Allow. Reading defaults to Allow, except the web tools, which default to Ask (05). Sending, changing, deleting, shell, extension and MCP tools default to Ask.
- No folder or app limits.

## Enforcement (#8, [ADR 0002](../adr/0002-phone-tools-over-a-bridge-extension.md))

- The app decides from its own record of the profile.
- Phone tools are checked in the app when they run. Engine, extension and MCP tools are checked by a gate extension that asks the app and blocks without a clear yes. This is weaker, since extensions share the engine process.
- If the gate fails to load, the session does not start.
- Engine flags are also a filter: `--tools` leaves MCP tools reachable unless an entry starts with `mcp__`; without MCP pass `--no-mcp` (#3). Change `tests/test_rpc.py` with the flags.

## Confirmation (#7, #16)

- A bottom sheet worded for the action ("Send this text?"), important arguments large. Once is the main button; For this session, Always for… and Deny below. A countdown shows when the call will be refused.
- With no answer the call is refused and the agent is told the owner did not answer. The timeout is one app-wide setting, default one minute.
- "Always for…" is a second step in the same sheet: tick the arguments that must match, with a sentence saying what will then run without asking.
- Wording is needed per phone tool, plus a generic form (tool name and arguments) for MCP and extension tools.
- In a session the owner is not looking at: a notification outside the app, a banner inside it; tapping opens that session with the sheet. No answer buttons on the notification (#24).

## Rules (#7, #16)

A rule belongs to a profile's grant and lets calls with exactly matching values of the chosen arguments through. No patterns; for `bash` only the whole command; a call with extra recipients still asks. Created by tap only, listed with Delete under their tool in the editor.

## Asking and todo (#30)

- Our own small tool lets an agent stop and ask, with choices: a bottom sheet with the choices and a text field. Read out and answered aloud in voice mode. Away: a notification, and after the confirmation timeout the agent is told there was no answer. A grant, Allow on new profiles.
- Bundle the upstream todo extension (`opensec-pi-todo` 2.13.2, pinned). One line above the message box ("3 of 7 · Book the train") that expands to the list; not shown or read in voice mode. A grant, Allow on new profiles. The list is in each tool result's `details.tasks` (#32).

As built in the #16 prototype, not explicitly confirmed: turning on an area switch sets write tools to Ask and read tools to Allow, except the web tools, which default to Ask (05).
