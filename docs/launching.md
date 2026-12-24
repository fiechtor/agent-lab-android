# Launching a profile

The app exports two public ways to launch a profile and one read-only profile list.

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

## Wake Router: signed launch

Wake Router requests the `nl.fiechtor.agent.permission.WAKE_ROUTER` permission.
The permission is declared `signature|knownSigner` with Wake Router's signing
certificate SHA-256 digest (`d1e9d20c822b21b21d63f688bdcf9af48b2f2356c3d86c05d40732e0af12f567`,
plain hex). Only an app signed by that certificate is granted it.

Start either the explicit component `nl.fiechtor.agent/.WakeRouterActivity` or
the exported action `nl.fiechtor.agent.action.WAKE_LAUNCH` with the same
`PROFILE_NAME` and optional `PROMPT` and `MODE` extras. Its prompt is sent as soon as the
engine is ready, and if the profile's last session is replying or waiting, the
prompt starts in a new session instead. A locked phone defers the launch until
unlock.

To query profile names:

```java
Cursor c = getContentResolver().query(
    Uri.parse("content://nl.fiechtor.agent.profiles"), null, null, null, null);
// column: name
```

On Android 11+, add a `<queries><provider android:authorities="nl.fiechtor.agent.profiles"/></queries>`
entry to Wake Router's manifest so the provider is visible.

## Agent Lab's own shortcuts and notifications

Home screen shortcuts use the stable id `profile:<profile id>`, so renames
update their labels, and they are refreshed after profile add/rename/delete. A
stale pinned shortcut shows the profile-not-found error. At most
`ShortcutManager.getMaxShortcutCountPerActivity()` dynamic shortcuts are
published (the launcher limit). Shortcut and notification intents carry a random
per-install token; without that token their extra profile/session fields have no
more effect than a public launch by name.

A voice launch (the `MODE` extra is `voice`, or the profile defaults to voice)
opens the full voice screen. Only Wake Router and Agent Lab's own shortcuts
start listening; another app's voice launch opens with the microphone off.
