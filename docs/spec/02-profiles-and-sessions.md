# Profiles and sessions

## Profiles (#7)

- Contents: name, system prompt, provider and model (no fallback), thinking level, voice or text default, voice and language (#12), grants, skills, extensions, MCP servers.
- Provider keys are shared; a profile refers to a provider.
- The app keeps its own record of each profile and regenerates the engine's files from it at every start. One engine process per session, set up by flags and files; switching profile means a new process (#3).
- The owner edits profiles in the app. Removing a grant restarts the engine at once, stopping a reply in progress. Other changes apply from the next message.
- Today's provider settings become the first provider and a default profile on upgrade. The `lab_receipt` tool is removed once profiles exist (#34).

## Profile editor (#16)

The profile editor lists the name and one row per subpage, each showing its current value: System prompt, Model, Voice, Routing, Tools (one card per grant area, see [grants](03-grants-and-confirmations.md)), and MCP servers, skills and extensions. One save covers all of them (#120).

## Sessions (#9, #24)

- All sessions are saved. Opening a profile resumes the last one; there is a new-session button and a list of older ones.
- A resumed session uses the profile's current settings. History is never rewritten.
- Two sessions of one profile can run at once. There is no file locking.
- A reply runs to the end when the owner switches session, leaves the app or turns the screen off.
- At most 3 sessions run at once, counting those waiting for a confirmation. A further prompt waits and says so.
- While anything runs, an ongoing notification shows it, with a Stop button. A reply finished out of sight notifies with the profile's name and its start, the text hidden on the lock screen.
- Needs a foreground service (today `onDestroy` closes the engine) and the notification permission. A `dataSync` service is limited to 6 hours a day since Android 15; choose the type with that in mind. Memory for three sessions is not measured.

## Deleting (#9)

Deleted profiles and sessions go to quarantine, which no agent can read. Kept indefinitely by default; Settings has a retention option and shows how much it holds. A workspace can contain symlinks: moving or purging must not follow them (#27).

Deleted profiles and sessions can be restored from quarantine: Settings lists what it holds, each item with a Restore button (decided by the owner for #39). Restoring a profile needs its provider, and restoring a session needs its profile.

## Reading other sessions (#23)

Two tools served by the app, over the profile's own sessions (not deleted ones, not the current one): search by keyword or list recent ones with title and date; read one, a part at a time. They show the owner's messages, the replies, and one line per tool call with its arguments. No tool results or thinking. A "Sessions" grant area, Allow on new profiles.
