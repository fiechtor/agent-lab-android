# Intent routing (#74)

Simple home commands skip the LLM. Measurements: [`prototype/routing/`](../../../prototype/routing/) (#71, #91).

## Entry and scope

- Spoken commands, including Wake Router's, are routed. Short one-line typed messages are too
  (owner's decision in #135); longer ones and `/` commands go to the LLM.
- A per-profile setting, off by default.
- Routed: on and off for lights, switches, plugs and fans; scenes; brightness; climate temperature.
- A decision model picks the command and an extraction model reads numbers, durations and times. Anything unclear or unreadable goes to the LLM. The #71 threshold was 0.8. A value the command needs that is read with confidence below 0.8 also goes to the LLM.
- One request to the decision model sorts a command: act at once, read a value first, or hand it to the LLM. The extraction model is asked at the same time, and its answer is only waited for when a value is needed or the command holds a number or time word.
- A device that is easy to confuse with "everything" (fan, coffee machine, heating, scene) is only asked about when the command, or the one it follows up, names it. The words come from Home Assistant's names and aliases.
- A brightness of 0 or 100% read beside a plain on or off is ignored.
- The decision model and the extraction model are each set app-wide as a provider and a model id, and may use different providers. Suggested: `google/gemini-decision-2` and `cloudflare/clairic` (#91).
- The app, not the engine, calls them: `POST <provider base URL>/decisions` with the provider's API key or a fresh access token from a logged-in provider. OpenRouter serves this; a provider that does not answer it cannot be used for routing.

## Home Assistant

The app calls the profile's Home Assistant MCP server, under the same grants and Ask or Allow as the LLM.

| Tool | Arguments |
|---|---|
| `intent__HassTurnOn`, `intent__HassTurnOff` | one of `name`, `area`, `floor`; optional `domain[]`, `device_class[]` |
| `light__HassLightSet` | the same, plus `brightness` (0-100), `color`, `temperature` (kelvin) |
| `climate__HassClimateSetTemperature` | `temperature` (required); `name`, `area`, `floor` |
| `homeassistant__GetLiveContext` | optional `name`, `domain`, `area` |

Read from Home Assistant's `dev` source, not from a running server; check against the owner's before relying on them. Targets are names, areas and floors, not entity ids. The live context includes areas. An admin token may be used to read labels too; agents still get only the tools granted.

No room detection: the router uses a room named in the command or the one from the previous command. Otherwise "lights off" goes to the LLM.

## Fallback to the LLM

- Every spoken command that reaches the LLM from the router, for any reason (failure, timeout,
  unsure, or not a device command), carries a hidden note with that prompt. The note is not the
  owner's words, is not shown in the chat and is not read aloud. It tells the LLM that routing
  cannot delay a call or undo it later; if this request asks for a later time or a limited
  duration, do not switch anything, and say it was not scheduled. The note applies only to that
  request; other requests are handled as before, and old notes are dropped from the model
  context once a later request exists. Typed messages and profiles with routing off get no
  note. It works for a queued prompt and for the first prompt of a new session.
- Reading `GetLiveContext` is retried once on failure inside the existing ~20 s routing deadline.
  An action call is never retried.
- The reason routing fell back is logged to logcat without keys, headers, tokens or the utterance.

## Timed commands

- One-off delays and clock times only (repeating: #90). The phone schedules them with Android exact alarms and lists and cancels them in Settings > Routing.
- With an Ask grant the owner confirms when giving the command; it then runs without asking. If the grant has been removed by then, it does not run.
- If Home Assistant cannot be reached, retry for two minutes, then notify. It never runs later than that.
- After a phone restart, timed commands are scheduled again. One that is more than two minutes overdue is not run, and the owner is notified.
- Scheduling exact alarms needs Android's Alarms & reminders special access (`SCHEDULE_EXACT_ALARM`); without it a timed command is not scheduled, and a duration's first half is not run either.
- For a temporary duration, if the first call definitely did not happen (refused, Home Assistant error, or never sent), its scheduled undo is cancelled and the chat/context record says so; a timeout after sending keeps the undo. With partial success, the undo is kept only for what succeeded where the call shape allows, otherwise the undo is kept.
- A duration's undo is persisted when the command is confirmed and moved to count from when the first call returns; it never runs while that first call is still in flight.
- A timed call that timed out after sending or was interrupted in flight is recorded as outcome unknown (may have happened); only refused, rejected or never-sent calls are recorded as not run.
- An inexact due-time check reports missing Alarms & reminders access as early as Android allows when exact-alarm access has been withdrawn, and an inexact backstop alarm after the two-minute window reconciles entries and notifies the owner without running the command, covering a lost process, a failed service start or lost exact-alarm access.
- Timed entries use the device wall clock: changing the clock or time zone can shift a pending time.

## What the owner sees

- The command and its result show in the chat and are in the context for follow-ups.
- Spoken commands get a short spoken sentence (default), a chime or silence, set per profile.

## Not decided

- How the app knows which MCP server is Home Assistant.
- Whether labels are worth keeping an admin token for.
- What happens to a routed command while the session is busy with the LLM.
- Whether Turn on activates a scene (verify on a real server).
