# PROTOTYPE: voice mode (issue #12). Throwaway, not part of Agent Lab.

Question: how should voice mode look and behave?

A separate app (`nl.fiechtor.voiceproto`) with the phone's own SpeechRecognizer and
TextToSpeech and a scripted fake agent. Three variants, switched with the arrows on top:

- A "Sheet": a bottom sheet over whatever you were doing.
- B "Full screen": a hands-free conversation, tap to interrupt.
- C "In chat": voice is a bar inside the chat window.

    ./run.sh        # build in Docker, install, launch

Say something with "message", "send" or "delete" to get a confirmation.
Timings and recognizer support are logged: `adb logcat -s voiceproto`.

## Verdict

B and C ship first, switchable; A comes later. The decisions are in the closing comment of issue #12.
This code is not the design: it matches yes/no loosely, speaks the whole reply and ignores other apps' audio.
