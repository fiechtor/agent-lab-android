# Launching (#11, #12)

- Any app can launch a profile by name. Its prompt is only filled in.
- Wake Router, checked by its signing key (`knownSigner` permission, untested), has its prompt sent at once.
- One home screen shortcut per profile, which follows renames.
- Opens the profile's last session. If Wake Router sends a prompt while that session is replying or waiting, it goes to a new session.
- Voice or text as the launch says, otherwise the profile's default. Only Wake Router and Agent Lab's own shortcuts start listening; another app's voice launch opens with the mic off. How the app tells its own shortcuts apart is open to the build.
- Nothing opens until the phone is unlocked.
- An unknown name shows an error and the profile list, never another profile.

## Wake Router (its own repo)

An "Agent Lab" preset: pick a profile from a list Agent Lab provides, choose voice or text, optionally add a prompt. Any app can request the list, so profile names are not private.
