# Launching (#11, #12)

- Any app can launch a profile by name. Its prompt is only filled in.
- The old Wake Router launch entry is removed; wake words use the internal token-protected wake source and Settings UI (see [Wake words](11-wake-words.md)).
- One home screen shortcut per profile, which follows renames.
- Opens the profile's last session. If an internal wake prompt arrives while that session is replying or waiting, it goes to a new session.
- Voice or text as the launch says, otherwise the profile's default. Only the internal wake source and Agent Lab's own shortcuts start listening; another app's voice launch opens with the mic off.
- Nothing opens until the phone is unlocked.
- An unknown name shows an error and the profile list, never another profile.

## Wake words in Agent Lab

Wake words and their profiles are configured in Agent Lab's Settings → Voice & wake words; the old Wake Router app is retired and its settings cannot be imported. Any app can read profile names from the provider, so names are not private.
