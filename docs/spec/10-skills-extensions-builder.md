# Skills, extensions and the Builder (#29)

## What they are

- An extension adds tools and nothing else; the app refuses one that visibly does more (not a security boundary). No third-party packages. It may not use the `phone_` prefix (#8).
- A skill is written instructions, with any scripts they need. The owner can add skills by hand, but not extensions.
- The owner adds a skill by hand from Settings by picking a folder or zip containing a `SKILL.md` (#52).
- Approved code runs inside the engine process, so it is as trusted as the shell.
- One shared list; profiles pick from it and are granted extension tools one by one, Ask by default.

## Built-in skills and / commands (#130)

- The app ships one skill per built-in tool area: `using-workspace`, `using-shell`, `using-asking`, `using-todo`, `using-sessions`, `using-alarms`, `using-location`, `using-phone-control`, `using-web`, `using-files`, `using-notifications`, `using-calendar`, `using-contacts`, `using-sms`. The texts are in `assets/skills/`. The Builder's own tools are not an area.
- One is on exactly when the profile has a tool of its area (Ask or Allow). There is no switch of its own. A session's copy keeps only the lines about tools the profile has.
- Skill names starting with `using-` are reserved: adding, submitting or importing one is refused.
- The model sees a one-line description and reads the file when it needs it. A session with skills has the `read` tool even without the grant; it then opens only that session's skill copies. Those are read without a confirmation under any grant.
- Typing `/` in the chat lists the session's skills, built-in and picked. Text after the name is sent with it, and the chat shows what was typed.

## Skills from MCP servers (#83)

- A server's skills are imported into the shared list as reviewed copies, not loaded live. The tap that fetches its tools also lists its skills, each with **Import**; files download only after that tap. Owner only, not the Builder.
- Checksums, sizes and frontmatter must match what the server listed, or the import fails and says why. Plain text only, 64 KiB a file, 100 files, 512 KiB in all. Skills the server generates on request are shown but cannot be imported.
- Import and update use the approval screen. Nothing is active before approval, and importing picks the skill for no profile. Updates are seen on a manual refresh only; the approved copy stays in use until then.
- A skill is known by its server and URI. A name already held by any other skill is refused.
- Scripts run only through the profile's shell grant, and `allowed-tools` grants nothing. The skill shows its server to the owner and to the model, and the profile editor notes when that server is not picked.
- Deleting a server keeps its imported skills, without updates; the delete prompt lists them.
- Accepted differences from the MCP specification: files are downloaded for review before approval; the approved copy outlives a change or removal on the server; limits are lower and text only; a skill missing from the server's list cannot be added by address.

## The Builder

A fixed, built-in profile that cannot be deleted. The owner can change its model, thinking level, system prompt (with reset) and ordinary grants. Only it holds the tools to test and submit extensions and skills and to propose profile changes. No shell by default; drafts live in its workspace.
- It starts with the same provider and model as the default profile; the owner can change them later (#53).

## Profile change proposals (#7, #16)

The Builder may propose creating, editing or deleting a profile (its own included), rules included, and removing an extension or skill. A full screen shows its reason and one checkbox per change, risky ones marked: "Apply N of M" or "Reject all". Tap only, never by voice, never set to Allow. Unticking a change drops those that depend on it (a rule on a grant). The Builder cannot add an MCP server or see a token (#13).

## Test runs

- A draft extension runs in a separate test process without the provider key, after a tap for **every** run, showing what changed since the last one. This is not a sandbox.
- If it has settings, the tap shows the settings form, marked as not yet approved. Filled-in values reach the draft and are kept for the approval; it may be left empty.
- Skills get no test run.

## Approval

- Submitting keeps an exact copy in the app's own store, outside any workspace, in a pending list with a notification. The Builder does not wait.
- A full screen shows the reason, the tools added, the files (only changes for an update), the last test result and a warning that approved code is fully trusted.
- Approve or reject as a whole, by tap only; a rejection can carry a note. Approving grants nothing.

## After approval

- Any edit is a new version needing approval; the old one stays in use until then. The owner can go back to the previous version.
- Grants stay on existing tools; new tools start off. A new version applies to sessions started or resumed afterwards.
- Removing takes it from every profile and quarantines it.
- One that fails to load: the session starts without it and says so.

## Manifest

A data file the app reads without running code (names illustrative):

```json
{
  "name": "weather",
  "description": "Forecasts from the weather service",
  "tools": [{ "name": "weather_forecast", "description": "Forecast for a place" }],
  "settings": [
    { "key": "api_key", "label": "API key", "type": "secret", "required": true },
    { "key": "units", "label": "Units", "type": "choice", "choices": ["metric", "imperial"], "default": "metric" }
  ]
}
```

- Types: text, number, switch, choice, secret. The app builds the form from them.
- A tool registered but not listed makes the extension fail to load.
- One set of values per extension, shared by all profiles, editable later. Secrets are encrypted like MCP tokens. The Builder never sees what the owner types; the running code does.
- An update that adds a required setting asks for it on approval. Without a required value the extension's tools are unavailable.
