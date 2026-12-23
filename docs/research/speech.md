# Speech-to-text and text-to-speech options for voice mode

Research for [issue #5](https://github.com/fiechtor/agent-lab-android/issues/5). Checked on 2026-12-23. Prices and model lists change often.

Target: Agent Lab (minSdk 28, targetSdk 35) on the owner's Nothing A059P (Android 17 / API 37, arm64, SM7635, about 11 GB RAM, locales en-NL, en-US, nl-NL).

## Short answer

Start with Android's own `SpeechRecognizer` and `TextToSpeech`. Both are already on the phone, need no new dependency, model download, API key or per-use cost, and work with half-duplex voice. Keep them behind one small STT interface and one small TTS interface, so that a cloud or sherpa-onnx implementation can replace either one. If recognition accuracy or voice quality is not good enough, the cheapest next step is OpenRouter's audio endpoints, because Agent Lab already holds an OpenRouter key.

This is a recommendation, not a measurement. Nothing was installed or run on the phone, so accuracy, latency and Dutch support are untested.

## What is on the phone

Read-only adb queries.

| Item | Value |
| --- | --- |
| Recognition services | `com.google.android.tts` (current default), `com.google.android.as`, Home Assistant, Claude |
| On-device recognizer (`config_defaultOnDeviceSpeechRecognitionService`) | `com.google.android.as` (Android System Intelligence, `AiAiSpeechRecognitionService`) |
| TTS engines | `com.google.android.tts` only (default) |
| Current assistant / voice interaction service | Home Assistant |

## Option 1: Android platform APIs

### SpeechRecognizer

Source: [SpeechRecognizer](https://developer.android.com/reference/android/speech/SpeechRecognizer), [RecognizerIntent](https://developer.android.com/reference/android/speech/RecognizerIntent).

- Needs `RECORD_AUDIO`. Must be called on the main thread; call `destroy()` when done.
- Gives partial results (`EXTRA_PARTIAL_RESULTS`) and does its own end-of-speech detection. It is not meant for continuous listening, which suits half-duplex turns.
- The default recognizer "is likely to stream audio to remote servers". `createOnDeviceSpeechRecognizer` (API 31+) forces the on-device one. `checkRecognitionSupport` and `triggerModelDownload` (API 33+) report and fetch installed languages.
- The current reference page marks `createOnDeviceSpeechRecognizer` and `isOnDeviceRecognitionAvailable` "Deprecated in API level 10000" (the placeholder for an unreleased level) and points to `createSpeechRecognizer` with `EXTRA_PREFER_OFFLINE`. Both work today; keep the choice in one place.
- Many extras (silence timeouts, biasing strings, formatting, language detection and switching) are documented as possibly having no effect, depending on the recognizer.
- `EXTRA_AUDIO_SOURCE` (API 33+) lets the app feed its own audio. Whether Google's recognizers honour it is untested.
- Manifest needs `<queries><intent><action android:name="android.speech.RecognitionService"/></intent></queries>` ([package visibility](https://developer.android.com/training/package-visibility/use-cases)).

### TextToSpeech

Source: [TextToSpeech](https://developer.android.com/reference/android/speech/tts/TextToSpeech), [UtteranceProgressListener](https://developer.android.com/reference/android/speech/tts/UtteranceProgressListener).

- `speak(..., QUEUE_ADD, ...)` lets the app queue the reply sentence by sentence while the model is still streaming. `stop()` interrupts.
- `UtteranceProgressListener` gives start, done, stop and (engine permitting) `onRangeStart` for highlighting. `onDone` is the signal to reopen the microphone.
- Input per call is limited to `getMaxSpeechInputLength()`.
- Each `Voice` says whether it needs the network (`isNetworkConnectionRequired()`).
- Manifest needs a `<queries>` entry for `android.intent.action.TTS_SERVICE`.

## Option 2: sherpa-onnx on device

Source: [releases](https://github.com/k2-fsa/sherpa-onnx/releases), [ASR models](https://github.com/k2-fsa/sherpa-onnx/releases/tag/asr-models), [TTS models](https://github.com/k2-fsa/sherpa-onnx/releases/tag/tts-models).

The wake router already ships sherpa-onnx v2.0.4 (latest release, 2026-12-09) for keyword spotting. The same AAR has streaming and offline recognizers, Silero VAD and offline TTS, with Java classes, so it works without Kotlin source (the Kotlin standard library is still needed at runtime, as in the wake router's build). The AAR is 58 MB before dropping unused ABIs.

Download sizes of the compressed model archives (installed size is larger):

| Use | Model | Size |
| --- | --- | --- |
| VAD | `silero_vad.int8.onnx` | 0.2 MB |
| STT, streaming, English | `streaming-zipformer-en-kroko-2025-08-06` | 57 MB |
| STT, per utterance, English | `moonshine-tiny-en-quantized` / `base-en` | 30 MB / 111 MB |
| STT, per utterance, many languages | `nemo-parakeet-tdt-0.6b-v3-int8` | 488 MB |
| STT, streaming, many languages | `nemotron-3.5-asr-streaming-0.6b-*-int8` | 475 MB |
| TTS, Piper, English or Dutch, per voice | `vits-piper-en_US-*`, `vits-piper-nl_NL-*` (medium int8) | about 21 MB |
| TTS, Kokoro | `kokoro-int8-en-v0_19` | 103 MB |
| TTS, others | Kitten nano, Supertonic 3 int8 | 31 MB, 129 MB |

- Fully offline and private, same behaviour across Android updates, and the app owns the microphone, so it controls endpointing and could accept audio from before the recognizer was ready.
- Costs: the app has to manage model download and storage, VAD and endpointing, `AudioRecord` and `AudioTrack`, and sentence chunking for TTS. TTS synthesizes on the CPU, so speed on this SoC has to be measured before choosing a voice.
- Each model has its own license; check it before picking one.

## Option 3: cloud

Cloud audio is a separate capability from the chat model. Of Agent Lab's three provider choices, only OpenRouter is known to offer it; the [OpenCode Go docs](https://opencode.ai/docs/go/) list no audio endpoints, and a custom endpoint only guarantees Chat Completions. A profile therefore cannot assume that its chat provider can do speech.

### OpenRouter (key already in the app)

Source: [TTS](https://openrouter.ai/docs/guides/overview/multimodal/tts), [STT](https://openrouter.ai/docs/guides/overview/multimodal/stt), and the public model list (`/api/v1/models?output_modalities=transcription` or `speech`).

- STT: `POST /api/v1/audio/transcriptions`, whole recording in, text out. The docs describe no live streaming, so the app must record and detect end of speech itself. Upstream timeout is 60 seconds.
- TTS: `POST /api/v1/audio/speech`, returns a byte stream (`pcm` or `mp3`), so playback can start early. Output formats differ per model.
- Examples of list prices: `openai/whisper-large-v3-turbo` about $0.012 per audio hour, `deepgram/nova-3` about $0.26 per hour, `openai/gpt-transcribe` about $0.27 per hour; `hexgrad/kokoro-82m` about $1 per million characters, `deepgram/aura-2` $30, `elevenlabs/eleven-flash-v2.5` $40.

### Direct providers (each needs a new key)

| Provider | STT | TTS |
| --- | --- | --- |
| [OpenAI](https://developers.openai.com/api/docs/pricing) | `gpt-transcribe` $0.0045/min ([files](https://developers.openai.com/api/docs/guides/speech-to-text), 25 MB); live transcription $0.017/min | Avoid `/v1/audio/speech`: `tts-1`, `tts-1-hd` and `gpt-4o-mini-tts` [shut down on 2027-01-06](https://developers.openai.com/api/docs/guides/text-to-speech); the replacement is the Realtime API |
| [Deepgram](https://deepgram.com/pricing) | Nova-3 live [WebSocket streaming](https://developers.deepgram.com/docs/live-streaming-audio), $0.0048/min monolingual | Aura-2 $0.030 per 1K characters |
| [ElevenLabs](https://elevenlabs.io/pricing/api) | Scribe realtime $0.22/hour | Flash/Turbo $0.04 per 1K characters |
| [Groq](https://console.groq.com/docs/speech-to-text) | Whisper large v3 turbo $0.04/hour, per file | not checked |

## Platform rules that affect voice mode

These apply whichever engine is chosen.

1. **Microphone sharing** ([docs](https://developer.android.com/media/platform/sharing-audio-input)). Two ordinary apps never both receive audio; the loser gets silence, not an error. The wake router records with `VOICE_RECOGNITION` and stops and releases its `AudioRecord` before it launches the target, then stops its service, so the handoff is clean. It must be re-armed by hand afterwards. Speech said in the gap between the wake word and the recognizer being ready is lost, so voice mode should show or sound a clear "listening now" cue.
2. **Foreground service** ([docs](https://developer.android.com/develop/background-work/services/fgs/restrictions-bg-start)). A visible activity can use the microphone without a service. To keep a conversation going with the screen off or another app in front, start a `microphone` type foreground service (`FOREGROUND_SERVICE_MICROPHONE`) while the activity is visible; it cannot be started from the background.
3. **Android 17 background audio hardening** ([docs](https://developer.android.com/about/versions/17/changes/bg-audio)). This applies to every app on the phone, whatever its target: playback and audio focus need a visible activity or a foreground service, otherwise playback is silently muted and the focus request fails. Apps targeting 37 additionally need the service to have while-in-use capability.
4. **Launching from the wake router.** Background activity launches are restricted; the wake router relies on its "display over other apps" permission ([docs](https://developer.android.com/guide/components/activities/background-starts)). Behaviour on a locked screen needs a device test.
5. **Audio focus and echo.** Request transient focus for a turn. With half-duplex, open the microphone only after TTS `onDone`, so echo cancellation is not needed.
6. **minSdk 28.** On-device recognizer APIs need API 31, support queries and audio injection need 33. Irrelevant on the owner's phone, but the code needs guards or minSdk has to go up.

## To test on the phone (prototype)

- On-device versus default recognizer: accuracy, time from end of speech to final text, and offline behaviour.
- `checkRecognitionSupport` output: is en-US (and nl-NL, if wanted) installed for on-device use?
- How aggressively the recognizer ends an utterance when the speaker pauses, since the silence extras may be ignored.
- Google TTS offline voice quality and time to first sound.
- Wake router to listening: total delay, with screen on, off and locked.

## Open questions

- Is Dutch needed, or only English?
- May audio leave the phone, or must voice mode work fully on device?
- Should voice mode continue with the screen off?
- Are voice, language and speech engine per-profile settings?
- Home Assistant is the phone's current assistant. Should Agent Lab ever take that role, or only be launched as an ordinary activity?
