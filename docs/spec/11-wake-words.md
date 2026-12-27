# Wake words (#116)

## Configuration

- Settings → Wake words arms or stops on-device wake listening, with the live
  service status, context line, missing permissions and whether the microphone
  is off. Stop disarms the local service.
- Permissions are requested only after an in-app explanation: microphone,
  notifications (Android 13+), nearby devices for a Bluetooth condition,
  precise location plus Android location services for Wi-Fi network names, and
  display over other apps with the restricted-settings hint. Bluetooth and
  Wi-Fi listening release the microphone and pause when their conditions do
  not match; ALL/ANY combines enabled conditions.
- Wake words only open Agent Lab profiles. Each has a phrase, natural prefixes
  (hey/okay/ok plus uh/um), extra aliases, a profile, voice or text, an optional
  prompt and speaker policy (Anyone or Enrolled owner). Validation rejects
  malformed input, missing profiles and sound-alike conflicts; delete removes
  its templates too. An unknown profile shows as profile missing and a test
  launch opens the configured profile without listening.
- Detection settings are sensitivity, experimental VAD, automatic re-arm and
  the microphone idle grace period. Test mode logs matches without launching.

## Personalization and voice training

- Personalization is opt-in per saved wake word: record up to five positive
  and five negative takes with a level meter; raw audio is discarded and only
  compact templates stay on the device. At least two positives enable the
  more permissive keyword candidate threshold and DTW verifier; template-only
  fallback is measured in held-out evaluation. The eval result card shows
  baseline/candidate/verifier/template stages and the aggregate table compares
  counts for same/different speaker; the result card shows measured
  verify/template timings and the aggregate line shows average verify/template
  latency once measured (otherwise it says not measured yet).
- Voice training records three guided owner samples with a meter and status,
  can be reset/deleted, and tests similarity against the profile threshold with
  accept/reject counts. It is advised because Enrolled owner wake words are
  refused without a finished voice profile; for Anyone wake words, without a
  finished profile restricted wake commands can run for any voice, while with a
  finished profile the voice must match the enrolled voice. Training or
  resetting while listening applies to the next command.
- The locked voice check is strict and refuses when unsure. Silero VAD splits
  everything heard, from 2.5 s before detection to the end of the command, into
  speech runs. Every run needs at least 600 ms of speech, and every one-second
  window in it must match; a short run is never joined to its neighbour. So it
  also refuses some of the owner's own commands: a pause followed by a short
  word, a clipped word before the wake phrase, loud room noise that sounds like
  speech, or a window that scores just under the threshold.
- It is a filter, not authentication. It cannot reliably separate voices that
  overlap, and it can miss a voice similar to the owner's, a recording of the
  owner, whispering, and speech much quieter than the owner's. Words that ride
  along in one of these ways can reach a locked command, which is why locked
  commands stay limited to Allow grants.
- With voice training, a locked command is always refused when its voice cannot
  be checked, also for the owner: Android below 13 and any other case where the
  recognizer opens the microphone itself (no audio injection, or a second
  recognition after an error); a match found only by a personalized template,
  which does not say where the wake phrase starts; a speaker model or VAD that
  does not load; and an unfinished or unreadable voice profile. Unlocking the
  phone or resetting voice training makes these commands work again.

## Diagnostics

The last 100 local events are listed with kind, detail, route/alias, decode
timing and performance checkpoints. In test mode, matches can be marked
Correct or False trigger, and a missed trigger can be recorded for a configured
wake word while listening. Observation counts are summarized; export uses
Android's document picker as JSON and clear removes the local log. No audio,
transcripts, SSIDs or device identifiers are stored.

## Locked phone and migration

On a locked phone only routed home commands run: the destination profile needs
Route simple commands on and Allow grants for every tool used; Ask tools are
refused while locked. Restricted wake commands never reach the LLM, never
answer confirmations or read session content, and are not saved in any session
chat, title, journal, context or later timed result. This also holds for a
command that began unlocked when the phone locks before it ends: its chat entry
is removed, and its title and journal record are written only once it has ended
unlocked. The cost is that an unlocked wake command leaves no record if the
app dies or its session closes before it ends. Nothing is read aloud by voice
mode while the phone is locked. Setup from the old Wake
Router app cannot be imported; uninstall or stop it so both do not listen.
