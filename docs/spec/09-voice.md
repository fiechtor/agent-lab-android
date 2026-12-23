# Voice mode (#12, #5)

Prototype: branch `12-voice-mode-prototype`. Speech research: [`docs/research/speech.md`](../research/speech.md).

## Views

- Two views of one session: a full screen (hands-free) and a voice bar in the chat. The bar's expand button opens the full screen; "Show chat" returns. Switching does not interrupt.
- A voice launch opens the full screen; a mic button in the chat opens the bar.

## Turns

- The full screen listens again after a spoken reply and stops after one silent turn. The bar waits for a tap.
- Interrupting is by tap only: it stops the reply and starts listening. Keep the recognizer's end-of-speech timing.
- On leaving, the mic turns off and nothing more is read; the reply finishes as text and notifies (#24).
- The full screen keeps the screen on.

## Reading aloud

The agent ends a reply with a `<speak>` block of one or two sentences, and only that is read and captioned. Without one, read the first two sentences, skipping code. Tool calls and results are not read. Typed messages get silent replies. How the agent learns a message was spoken is open to the build.

## Confirmations

- The app words the question from the actual call. Long text is cut off aloud and shown in full.
- Any whole-answer agreement counts ("yes", "yeah", "yep", "sure", "ok", "go ahead", "do it", "allow"); "no" or "deny" refuses; anything else keeps waiting with the buttons.
- A tap is required while another app plays audio, and always for deletions, profile changes and guard hits.

## Engines

- Android's on-device `SpeechRecognizer` and `TextToSpeech` with offline voices, behind small interfaces. Audio stays on the phone.
- Check for the recognition model and request it (`triggerModelDownload` fetched `en-US` in under 20 s).
- English now; language is a setting. Voice and language belong to a profile, the engine is app-wide.
