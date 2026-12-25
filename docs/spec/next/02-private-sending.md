# Private sending (#67)

The owner writes a message that the agent sends but never sees. Covers SMS and notification replies.

## Flow

1. The agent calls a tool with the recipient, or the notification to reply to.
2. The app asks the owner for the message: dictated in voice mode, typed in a sheet otherwise.
3. The app stores it locally and gives the agent only an id.
4. The app reads it back (on-device speech in voice mode, shown otherwise). The owner says send, redo or cancel.
5. The agent learns only the outcome.

- The read-back always happens, even when sending is set to Allow or a Rule matches. It replaces the normal confirmation.
- The text never enters the engine or the session.
- Unsent text is deleted on cancel, when the session stops, or after 10 minutes.

## Not decided

- Tool names, and whether private sending has its own grant or comes with the sending grant.
- What the chat shows the owner for a sent private message once the app has deleted its copy.
- How a spoken "send" is told apart from dictation.
