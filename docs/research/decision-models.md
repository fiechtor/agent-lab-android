# Decision models for intent routing

Research for [#70](https://github.com/fiechtor/agent-lab-android/issues/70), gathered 2026-12-24. The field is moving weekly, so treat model names and prices as a snapshot. Measurements are in [`prototype/routing/` on branch `71-decision-routing`](https://github.com/fiechtor/agent-lab-android/blob/71-decision-routing/prototype/routing/README.md). Anything not marked as measured there is the vendor's or a third party's claim.

## What they are

A **decision model** (TypeSafe calls its family **System One**) does not write text. It takes a `state` (the text to judge) and typed questions, and returns for each a probability over answers you defined ([TypeSafe](https://docs.typesafe.ai/concepts/system-one), [OpenRouter](https://openrouter.ai/docs/guides/features/decisions)).

| Question type | Returns |
| - | - |
| `choice` | one of your options, with a probability per option |
| `noul` | probability that a statement is true |
| `score` | position on your ordered scale |

Some providers add more: multi-select, bounding boxes, and `extract_*` value questions (text, number, date, duration and so on), which only certain models accept ([Decisions API](https://openrouter.ai/docs/guides/features/decisions)).

**For routing this means:**

- Intent choice is the native use. Several questions fit in one request and are answered in one pass.
- There are no free-form tool arguments. A tool argument has to be a `choice` over known values (the lights Home Assistant lists, on/off/toggle) or a value question on a model that supports it (a brightness percentage). Free text such as a message body still needs the LLM.
- Probabilities are calibrated over many cases, not per answer, and thresholds do not carry over between models.
- They cannot reply. A spoken "done" comes from a template, not the model.

## Hosted

### OpenRouter

`POST https://openrouter.ai/api/v1/decisions` (also `/api/v1/systemone` for the TypeSafe SDK), with an OpenRouter key. The public list, `GET /api/v1/models?output_modalities=decisions`, had on 2026-12-24 **57 entries: 42 distinct models from 20 makers**, plus 9 `-latest` aliases and 8 `:free` variants. We were told there are more than 100; this list does not show that.

| Model | Context tokens | Price per 1M input tokens | Input |
| - | - | - | - |
| `baseten/bison-1` | 135,168 | $0.1 | text, image |
| `baseten/elephant-1` | 16,384 | $0.035 | text, image |
| `baseten/groundhog-1` | 131,072 | $0.035 | text, image |
| `baseten/joey-1` | 16,384 | $0.01 | text, image |
| `baseten/mammoth-1` | 16,384 | $0.1 | text, image |
| `celeris/celeris-1.1-decision` | 131,072 | $0.004 | text |
| `cloudflare/clairic` | 65,536 | $0.1 | text, image |
| `cloudflare/clef` | 65,537 | $0.192 | text, image |
| `cloudflare/clef-2` | 65,536 | $0.24 | text, image |
| `cloudflare/clef-flash` | 24,576 | $0.038 | text, image |
| `cloudflare/clef-omni` | 65,536 | $0.15 | text, image, audio, video |
| `google/gemini-decision-1` | 262,144 | $0.1 | text, image, audio, video, file |
| `google/gemini-decision-2` | 262,144 | $0.1 | text, image, audio, video, file |
| `heygen/heygen-decision-1` | 262,144 | $0.14 | text, image, video, audio |
| `heygen/heygen-decision-1-turbo` | 262,144 | $0.09 | text, image, video, audio |
| `jaredpalmer/kev-4b` | 8,192 | $0.042 | text |
| `levanto/sage2` | 32,768 | $0.1 | text |
| `liquid/d1-ultra` | 32,768 | $0.042 | text, image |
| `liquid/d1.2` | 65,536 | $0.02 | text, image |
| `liquid/d1.3` | 65,536 | $0.02 | text, image |
| `liquid/d1.3-ultra` | 65,536 | $0.042 | text, image |
| `microsoft/microsoft-decision-1` | 32,768 | $0.042 | text |
| `microsoft/microsoft-decision-1.1` | 32,768 | $0.042 | text, image |
| `morph/prism` | 16,384 | $0.042 | text |
| `morph/reflex` | 65,536 | $0.042 | text, image |
| `nace-ai/drex-max-v2` | 262,144 | $0.06 | text, image |
| `nvidia/nemotron-3.5-decision-8b` (also `:free`) | 131,072 | $0.042 | text |
| `openai/gpt-6-luna-decisions` | 1,050,000 | $0.1 | text, image |
| `parallel/decisions-fast` | 32,000 | $0 + $0.001/request | text |
| `perplexity/guardian-1-decider` | 262,144 | $0.02 | text, image |
| `perplexity/pplx-decider-flash-v1.2` | 262,144 | $0.01 | text, image |
| `perplexity/pplx-decider-v1.2` | 262,144 | $0.02 | text, image |
| `respan/span-01` | 0 | $0.02 | text |
| `respan/span-01-lite` (also `:free`) | 0 | $0 | text |
| `respan/span-02` | 131,072 | $0.01 | text, image |
| `scaledown/classify-1` | 1,000,000 | $0.04 | text, image, file |
| `subquadratic/subq-snap-1.3` | 393,216 | $0.02 | text, image |
| `typesafe/jev-1.13` | 262,144 | $0.042 | text, image |
| `typesafe/jev-1.14` | 262,144 | $0.042 | text, image |
| `typesafe/jev-1.16` | 262,144 | $0.021 | text, image |
| `upstage/solar-decide` | 524,288 | $0.05 | text |
| `upstage/solar-decide-flash` | 524,288 | $0.05 | text |

Output tokens are free for decision models except `levanto/sage2`. Several are not general-purpose (`morph/prism` detects AI-written text, `respan/span-*` scores behaviours in transcripts, `perplexity/guardian-*` is for security, `parallel/decisions-fast` searches the web first).

The prototype's defaults are `typesafe/jev-1.16` (newest Jev; 50% off until 2026-12-31 per OpenCode), `liquid/d1.3`, `cloudflare/clef-flash` and the free `perplexity/pplx-decider-flash-v1.3:free`.

### OpenCode

OpenCode Zen serves `jev-1.16`, `jev-1.14`, `jev-1.13`, `jev-1.13-free` (limited time), `gemini-decision-1` and `gpt-6-luna-decision` at `https://opencode.ai/inference/systemone/v1/systemone`, with an OpenCode key ([Zen docs](https://opencode.ai/docs/zen)). Jev is listed at $0.042 per 1M input tokens ($0.021 for 1.16 while discounted), the other two at $0.10.

### Published latency

These are other people's figures. Our own measurements came later and are with the prototype: from a Mac, hosted decision models answered a two-question request in about 170 to 310 ms (#71).

| Claim | Source |
| - | - |
| Jev: 70 to 500 ms | TypeSafe, as quoted in third-party write-ups |
| Jev: median 267 to 316 ms per decision | [nibzard/decision-model-benchmark](https://github.com/nibzard/decision-model-benchmark) |
| Jev 1.13: 184 ms median via OpenRouter from a US-East server; 458 to 563 ms from a laptop 199 ms away | [WallerChen/jev-measured](https://github.com/WallerChen/jev-measured) |
| Jev 1.13: p50 313 ms direct, 734 ms via OpenRouter's old alpha route in the same run (other runs 339 to 453 ms) | same |

So "hundreds of milliseconds" is what independent measurements show for hosted Jev. "Tens of milliseconds" is shown only for models running on a local GPU.

## On-device

Ollama's [decision library](https://ollama.com/search?c=decision) listed 17 models. llama.cpp's `llama-server` serves native decision models at `/v1/systemone` ([server docs](https://github.com/ggml-org/llama.cpp/blob/master/tools/server/README.md#post-v1systemone-typesafe-compatible-system-one-api)) and publishes Android arm64 builds, so it is the plausible way to run one on the phone. Ollama is not an Android app runtime.

Models with a download under 1 GB:

| Model | Parameters | Smallest listed download | Notes |
| - | - | - | - |
| [Laya](https://ollama.com/library/laya) (Convai, Apache-2.0) | 421M | 449 MB ([Q8 GGUF](https://huggingface.co/ggml-org/Laya-GGUF)); 844 MB on Ollama | English; 512 tokens per question. **Measured** |
| [Laya multilingual](https://ollama.com/library/laya/tags) | 322M | 658 MB (Ollama) | Not tested; the one to try for Dutch |
| [d1-omni 600M](https://ollama.com/library/d1-omni) (Liquid, LFM Open License) | 587M | 850 MB | Also takes images and short English audio. Liquid reports 15.95 against 48.57 for its 3B d1 on Decision Index 0.2.1 |
| [Kev 0.8B](https://ollama.com/library/kev) (Apache-2.0) | 0.8B | 812 MB | Not tested |
| [Tev1 0.8B](https://ollama.com/library/tev1) (Together, experimental) | 0.8B | 834 MB | Not tested |

Larger ones start around 2 GB (d3.1-nano, strands-decider, d3, d1 2B to 3B) and go to tens of GB; they are poor candidates for a phone. Community projects list still smaller models (for example [jevos](https://github.com/feder-cr/jev), 619 MB, yes/no only); see [awesome-decision-models](https://github.com/AnotiaWang/awesome-decision-models). None of the figures above say anything about speed on a phone, and Ollama needs a newer version than the 0.33.3 installed on the Mac (0.35, 0.40 for Laya).

## Other options, not evaluated

- A fixed phrase matcher in the app (or Home Assistant's own [conversation API](https://developers.home-assistant.io/docs/intent_conversation_api/)) handles "turn on the kitchen light" with no model at all. Any routing model should be judged against it.
- The LLM with the engine, but with thinking off and a small fast model, shortens the current path without a second model.

## Second research pass

A separate pass (DeepSeek V4.1 Flash, 2026-12-24) reached the same counts and added the points below. Only the OpenRouter count, the Jev versions and the Ollama count were checked again afterwards.

**Speed, where the two passes differ.** The second pass reports median latency from OpenRouter's model pages (a 30-minute window): Jev 1.14 65 ms, Jev 1.16 about 116 ms, Liquid d1.2 86 ms, Liquid d1.3 156 ms, Gemini Decision 2 168 ms, Clef 2 124 ms. These are well below the independent measurements under "Published latency", which mostly cover Jev 1.13. The public endpoints API returned no latency figure, so neither set is settled. Measure it.

**On a phone.** No controlled Android benchmark was found. The one figure is a community report of about 0.5 s per decision for `d1-2B` Q4_K_M on a Pixel 8a ([discussion](https://huggingface.co/LiquidAI/d1-2B-GGUF/discussions/1)).

**More on-device candidates.** `d1-omni-600M` as GGUF is 407 MB (Q8_0) plus a 263 MB projector for image and audio ([files](https://huggingface.co/api/models/LiquidAI/d1-omni-600M-GGUF/tree/main)). [Julia-1](https://huggingface.co/SupersonicLabs/Julia-1) (144M, 168 MB, Apache-2.0) takes at most 20 options per call. Qualcomm [GenieX](https://geniex.aihub.qualcomm.com/en/run/cli/reference) lists some decision models for Snapdragon.

**Option limits differ by runtime** and matter once there are many entities: Jev and Gemini Decision take up to 255 per `choice`, Ollama 26 ([guide](https://docs.ollama.com/capabilities/decision)).

**Also worth timing:** `google/gemini-decision-2` and `cloudflare/clef-2`, and Jev's [smart home demo](https://docs.typesafe.ai/demos/smart-home), which asks category, domain, device and action in one request.

## Takeaways for routing

- Hosted decision models can do intent and target in one request. Measured from a Mac, they switched a light well before an LLM tool call through the engine did, and routing is a go with Gemini Decision 2 (#71). Nothing has been measured on the phone.
- On-device, the only model tried (Laya, stock) was fast but routed poorly: at a 0.8 threshold it acted on 4 of 10 light commands and made 1 wrong action over 22 utterances. Laya is English-only and the Dutch command was missed.
- Whatever routes, the fallback to the LLM and a confidence threshold are needed, and negations and delayed commands ("in an hour") belong in the test set.
