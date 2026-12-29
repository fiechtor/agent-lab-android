# Launching a profile

The app exports one public way to launch a profile and one read-only profile list; wake commands use an internal token-protected source.

## Any app: launch by profile name

Send `nl.fiechtor.agent.action.LAUNCH_PROFILE` to `nl.fiechtor.agent` (or the
exported `MainActivity`) with:

- `nl.fiechtor.agent.PROFILE_NAME`: exact profile name (required).
- `nl.fiechtor.agent.PROMPT`: optional prompt. It is put in the message box and
  **not** sent.
- `nl.fiechtor.agent.MODE`: optional `voice` or `text`. It chooses the profile's
  voice view or the chat. Without it the profile's default applies. Another
  app's voice launch opens the full voice screen with the microphone off.

The app switches to that profile and opens its last saved session. If the name
does not match a profile, the app shows an error dialog and the Settings
profile list; it does not open a different profile. The launch waits until the
phone is unlocked; launches received while locked are queued in order and
processed after unlock. Returning from Recents or restoring after process death
never replays an already handled launch or re-sends its prompt.

All other extras, including `nl.fiechtor.agent.PROFILE_ID`,
`nl.fiechtor.agent.SESSION_PATH` and the internal flags, are ignored for a
public launch.

## Wake commands (internal source)

The old Wake Router entry is removed: there is no `WakeRouterActivity`, no
`nl.fiechtor.agent.permission.WAKE_ROUTER` permission and no
`nl.fiechtor.agent.action.WAKE_LAUNCH` action. Wake commands use an internal
token-protected launch source from the app's wake service: trusted extras are
only honoured with the per-install launch token. The speaker fact
(`nl.fiechtor.agent.WAKE_SPEAKER`: `match`, `not_trained` or `mismatch`) and
locked-at-detection fact (`nl.fiechtor.agent.WAKE_LOCKED_AT_DETECTION`) travel
with that token; missing or unknown speaker facts are treated as `mismatch`
when restricted. A wake intent received while locked is never queued or saved,
and is handed to the restricted wake-command path instead.

Wake words are configured under Settings → Voice & wake words. Only Agent Lab profiles
are targets. On a locked phone only routed home commands may run: the profile
must have **Route simple commands** on and Allow grants for every tool used;
Ask tools are refused while the phone is locked. Restricted wake commands are
not saved in a session and never reach the LLM. The old Wake Router app's
settings cannot be imported; uninstall or stop it so both do not listen.

To query profile names:

```java
Cursor c = getContentResolver().query(
    Uri.parse("content://nl.fiechtor.agent.profiles"), null, null, null, null);
// column: name
```

## Agent Lab's own shortcuts and notifications

Home screen shortcuts use the stable id `profile:<profile id>`, so renames
update their labels, and they are refreshed after profile add/rename/delete. A
stale pinned shortcut shows the profile-not-found error. At most
`ShortcutManager.getMaxShortcutCountPerActivity()` dynamic shortcuts are
published (the launcher limit). Shortcut and notification intents carry a random
per-install token; without that token their extra profile/session fields have no
more effect than a public launch by name.

A voice launch (the `MODE` extra is `voice`, or the profile defaults to voice)
opens the full voice screen. Only the internal wake source and Agent Lab's own
shortcuts start listening; another app's voice launch opens with the microphone off.
