# Libraries in the app's dex

The APK ships these libraries unmodified, compiled to Android's dex format. The pinned files are listed in
`deps.lock`. Except for jsoup (MIT, text below), they are under the Apache License, Version 2.0, whose
text follows this list.

- droid-mcp 0.20.0, `core`, `files`, `alarms`, `location`, `apps`, `intent`, `playback`,
  `notification-listener`, `notifications-reply`, `calendar`, `contacts`, `sms`, `settings`, `dnd`,
  `flashlight` and `web` (https://github.com/stixez/droid-mcp):
  droid-mcp-core-0.20.0, droid-mcp-files-0.20.0, droid-mcp-alarms-0.20.0, droid-mcp-location-0.20.0,
  droid-mcp-apps-0.20.0, droid-mcp-intent-0.20.0, droid-mcp-playback-0.20.0,
  droid-mcp-notification-listener-0.20.0, droid-mcp-notifications-reply-0.20.0,
  droid-mcp-calendar-0.20.0, droid-mcp-contacts-0.20.0, droid-mcp-sms-0.20.0,
  droid-mcp-settings-0.20.0, droid-mcp-dnd-0.20.0, droid-mcp-flashlight-0.20.0, droid-mcp-web-0.20.0
- AndroidX (https://developer.android.com/jetpack/androidx), Copyright The Android Open Source Project:
  annotation-experimental-1.4.1, annotation-jvm-1.8.1, collection-jvm-1.4.2, concurrent-futures-1.1.0,
  core-1.18.0, core-common-2.2.0, core-ktx-1.18.0, core-runtime-2.2.0, core-viewtree-1.0.0, interpolator-1.0.0,
  lifecycle-common-2.6.2, lifecycle-runtime-2.6.2, profileinstaller-1.3.0, startup-runtime-1.1.1, tracing-1.2.0,
  versionedparcelable-1.1.1
- Kotlin standard library (https://github.com/JetBrains/kotlin), Copyright 2010-2024 JetBrains s.r.o and
  respective authors and developers:
  kotlin-stdlib-2.4.21, kotlin-stdlib-common-1.9.10
- kotlinx.coroutines and kotlinx.serialization (https://github.com/Kotlin), Copyright JetBrains s.r.o. and
  contributors:
  kotlinx-coroutines-android-1.11.0, kotlinx-coroutines-core-jvm-1.11.0, kotlinx-serialization-core-jvm-1.13.0,
  kotlinx-serialization-json-jvm-1.13.0
- JetBrains annotations (https://github.com/JetBrains/java-annotations), Copyright JetBrains s.r.o.:
  annotations-23.0.0
- Guava ListenableFuture (https://github.com/google/guava), Copyright The Guava Authors:
  listenablefuture-1.0
- Square OkHttp and Okio (https://github.com/square/okhttp, https://github.com/square/okio),
  Copyright Square, Inc.:
  okhttp-4.12.1, okio-jvm-3.6.0
- JSpecify (https://github.com/jspecify/jspecify), Copyright The JSpecify Authors:
  jspecify-1.0.0
- SnakeYAML Engine (https://bitbucket.org/snakeyaml/snakeyaml-engine), Copyright SnakeYAML:
  snakeyaml-engine-2.10
- jsoup (https://jsoup.org/), Copyright (c) 2009-2026 Jonathan Hedley:
  jsoup-1.24.1
- commonmark-java (https://github.com/commonmark/commonmark-java), BSD-2-Clause, Copyright (c) 2015
  Atlassian Pty Ltd:
  commonmark-0.33.0, commonmark-ext-gfm-tables-0.33.0, commonmark-ext-gfm-strikethrough-0.33.0,
  commonmark-ext-task-list-items-0.33.0
- Apache Commons Compress (https://commons.apache.org/proper/commons-compress/), Copyright
  The Apache Software Foundation: commons-compress-1.25.0

## jsoup MIT License

Copyright (c) 2009-2026 Jonathan Hedley <https://jsoup.org/>

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.

## commonmark-java BSD-2-Clause License

Copyright (c) 2015, Atlassian Pty Ltd
All rights reserved.

Redistribution and use in source and binary forms, with or without
modification, are permitted provided that the following conditions are met:

* Redistributions of source code must retain the above copyright notice, this
  list of conditions and the following disclaimer.

* Redistributions in binary form must reproduce the above copyright notice,
  this list of conditions and the following disclaimer in the documentation
  and/or other materials provided with the distribution.

THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS"
AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE
IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE ARE
DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT HOLDER OR CONTRIBUTORS BE LIABLE
FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR CONSEQUENTIAL
DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR
SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER
CAUSED AND ON ANY THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY,
OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE
OF THIS SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.

## Models and native libraries

The wake word engine ships sherpa-onnx's arm64 native libraries and these models. ONNX Runtime is MIT
(`licenses/LICENSE-onnxruntime.txt`), Silero VAD is MIT (`licenses/LICENSE-silero-vad.txt`), and the CMU
Pronouncing Dictionary data in `en.phone` uses the CMU license below (`licenses/LICENSE-cmudict.txt`).
WeSpeaker and the keyword spotter model are Apache-2.0; their notices are in `licenses/LICENSE-wespeaker.txt`,
`licenses/LICENSE-sherpa-onnx.txt` and `licenses/LICENSE-kotlin.txt`.

- sherpa-onnx 2.0.4 (https://github.com/k2-fsa/sherpa-onnx), Copyright k2-fsa:
  sherpa-onnx-2.0.4 (Java classes, libsherpa-onnx-jni.so)
- ONNX Runtime (https://github.com/microsoft/onnxruntime), Copyright (c) Microsoft Corporation:
  libonnxruntime.so
- Silero VAD (https://github.com/snakers4/silero-vad), Copyright (c) 2020-present Silero Team:
  silero_vad.onnx
- WeSpeaker (https://github.com/wenet-e2e/wespeaker), Copyright WeSpeaker:
  wespeaker_en_voxceleb_CAM++, bundled as speaker_embedding.onnx
- Keyword spotter model sherpa-onnx-kws-zipformer-zh-en-3M-2025-12-20
  (https://github.com/k2-fsa/sherpa-onnx/releases/tag/kws-models): encoder, decoder, joiner, tokens.txt, en.phone
- CMU Pronouncing Dictionary (http://www.speech.cs.cmu.edu/cgi-bin/cmudict), Copyright (C) 1993-2015
  Carnegie Mellon University: en.phone
- espeak-ng phonemizer (https://github.com/espeak-ng/espeak-ng, fork
  https://github.com/csukuangfj/espeak-ng at commit ed530aa113046142eb5115cf2fc9157854d0ffe1, version
  1.52.0.1), Copyright espeak-ng contributors: libespeakng_phonemize.so, built from the pinned fork source
  and shipped as a separate program in the APK. GPL-3.0 (`licenses/LICENSE-espeak-ng.txt`); its exact
  source is attached to each release as `espeak-ng-ed530aa113046142eb5115cf2fc9157854d0ffe1-source.tar.gz`.
  The `espeak-ng-data` folders inside the downloaded Piper model archives are espeak-ng's data files under
  the same GPL-3.0.

## Speech models downloaded on the phone

These models are not in the APK; they are downloaded from
https://github.com/k2-fsa/sherpa-onnx/releases/tag/tts-models when the owner asks. Each Piper archive ships
its own `MODEL_CARD` and `espeak-ng-data`.

- Supertonic 3 (`sherpa-onnx-supertonic-3-tts-int8-2026-05-11`, Supertone Inc.): the model weights are
  OpenRAIL-M, with use-based restrictions (`licenses/LICENSE-supertonic.txt`); the sample code and archive
  LICENSE are MIT.
- Piper voices (sherpa-onnx `tts-models` release, from rhasspy/piper-voices):
  - `vits-piper-en_US-lessac-medium`: Blizzard 2013 Lessac dataset license
    (https://www.cstr.ed.ac.uk/projects/blizzard/2013/lessac_blizzard2013/license.html)
  - `vits-piper-en_US-ryan-medium`: CC BY-NC-SA 4.0 (Kaggle RyanSpeech)
  - `vits-piper-en_US-amy-medium`: model card points to https://github.com/MycroftAI/mimic3-voices for its license
  - `vits-piper-en_GB-alba-medium`: CC BY 4.0 (Edinburgh DataShare 10283/3270)
  - `vits-piper-en_GB-cori-medium`: public domain (LibriVox recordings, per its model card)
  - `vits-piper-nl_NL-pim-medium`: CC0 (OHF-Voice voice-datasets, per its model card)
  - `vits-piper-nl_NL-ronnie-medium`: CC0 (OHF-Voice voice-datasets, per its model card)
  - `vits-piper-nl_BE-nathalie-medium`: CC0 (rhasspy/dataset-voice-nathalie, per its model card)

## Optional downloaded speech model

The app can download this English streaming model on request into its private storage; it is not bundled
in the APK. Recognition runs locally on the phone and the model is only used after the owner downloads it.

- Kroko-ASR community streaming model `sherpa-onnx-streaming-zipformer-en-kroko-2025-08-06`
  (https://huggingface.co/Banafo/Kroko-ASR, ONNX conversion at
  https://huggingface.co/csukuangfj/sherpa-onnx-streaming-zipformer-en-kroko-2025-08-06), Copyright Kroko AI
  / Banafo: encoder.onnx, decoder.onnx, joiner.onnx, tokens.txt. The community models are licensed under
  Creative Commons Attribution-ShareAlike 4.0 International (CC-BY-SA 4.0); the full license text is in
  `licenses/LICENSE-kroko.txt` (https://creativecommons.org/licenses/by-sa/4.0/legalcode).

## ONNX Runtime MIT License

MIT License

Copyright (c) Microsoft Corporation

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.

## Silero VAD MIT License

MIT License

Copyright (c) 2020-present Silero Team

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.

## CMU Pronouncing Dictionary License

Copyright (C) 1993-2015 Carnegie Mellon University. All rights reserved.

Redistribution and use in source and binary forms, with or without
modification, are permitted provided that the following conditions
are met:

1. Redistributions of source code must retain the above copyright
   notice, this list of conditions and the following disclaimer.
   The contents of this file are deemed to be source code.

2. Redistributions in binary form must reproduce the above copyright
   notice, this list of conditions and the following disclaimer in
   the documentation and/or other materials provided with the
   distribution.

This work was supported in part by funding from the Defense Advanced
Research Projects Agency, the Office of Naval Research and the National
Science Foundation of the United States of America, and by member
companies of the Carnegie Mellon Sphinx Speech Consortium. We acknowledge
the contributions of many volunteers to the expansion and improvement of
this dictionary.

THIS SOFTWARE IS PROVIDED BY CARNEGIE MELLON UNIVERSITY ``AS IS'' AND
ANY EXPRESSED OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO,
THE IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR
PURPOSE ARE DISCLAIMED.  IN NO EVENT SHALL CARNEGIE MELLON UNIVERSITY
NOR ITS EMPLOYEES BE LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL,
SPECIAL, EXEMPLARY, OR CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT
LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES; LOSS OF USE,
DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON ANY
THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT
(INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE
OF THIS SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
