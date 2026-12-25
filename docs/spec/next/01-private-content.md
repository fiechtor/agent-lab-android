# Private content (#66)

SMS bodies and notification text are private: they never reach the model provider unless the owner allows it. "Never reaches" covers the engine, its session files and session search. The owner still sees the content in the app.

## What the agent gets

- An id, the time, and the sender (contact name, or "unknown number") or the app name.
- No notification titles.

## Reading

- Each profile has a read setting, **off by default**. This applies to existing profiles too.
- Off: the agent may ask to read one message, and the owner confirms every time. "For this session" and "Always for…" are not offered.
- On: the profile reads content freely, under its usual grants.
- Keyword search inside private text is a separate grant, off by default, Ask or Allow. Searching by sender and date comes with the normal read grant.

## What the owner sees

Tapping the tool call shows the content. The app reads it from the phone by id when shown and never stores it in the session. A message that is gone from the phone says so.

## Shell

A profile with shell access may be given these restrictions, with a warning that they cannot be guaranteed (#10, #25).

## Not decided

- Whether the read setting is one per profile or one each for SMS and notifications.
- Whether voice mode reads private content aloud to the owner.
- What happens to content that reached session files before this version.
