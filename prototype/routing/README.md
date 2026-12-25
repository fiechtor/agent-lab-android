# PROTOTYPE: command routing (throwaway)

Answers [#71](https://github.com/fiechtor/agent-lab-android/issues/71): can decision models switch a light much faster than the LLM? Not part of the app and not to be built on. Model background: [`docs/research/decision-models.md`](../../docs/research/decision-models.md).

## Which models read numbers and times? (#91)

```sh
OPENROUTER_API_KEY=... python3 prototype/routing/extract.py
```

Needs only Python 3. It switches nothing, writes `results.json` (every answer, not tracked by git) and `results.md` (the short table) here, and prints the table. By list prices and a guess of 1,000 to 2,000 tokens a request, a run costs under $2; the table reports the real cost per command. **Not yet run against any real model.**

136 utterances (the 57 of `suite.py` plus brightness, temperatures, scenes, delays, durations, clock times, tomorrow, corrections, follow-ups, Dutch and speech slips; 33 must go to the LLM). "Now" is fixed at Friday 2026-12-25 18:30. Targets are those of the Home Assistant MCP tools in [#74](https://github.com/fiechtor/agent-lab-android/issues/74): areas for lights, names for the fan, plug, heating and scenes.

| Arm | Requests per command |
| - | - |
| *model* alone | the decision questions only; anything needing a number or time goes to the LLM |
| *model* + *extraction model* | both in parallel, as routing would; timed until both have answered |
| `levanto/sage2` single request | all questions in one request |

The decision models are those of `suite.py` plus `levanto/sage2`; the extraction models are `cloudflare/clairic` and `levanto/sage2`. `OPENROUTER_DECISION_MODELS`, `OPENROUTER_EXTRACTION_MODELS` and `OPENROUTER_SINGLE_MODELS` (comma-separated) override them. `OPENCODE_API_KEY` adds OpenCode's `jev-1.16`.

"Extraction alone" scores only the values read: an extraction model picks no action.

### What routing does with the answers

These rules are part of what is measured (`plan` in `extract.py`). The command goes to the LLM when a choice used is under the threshold, a needed value is missing or out of range (brightness 0 to 100, heating 5 to 30), a duration or clock time was read that no action uses, or a request fails. A time without am or pm ("quarter past seven") means the next such time; with "tomorrow", the morning one. Questions were written once and not tuned.

### The API, from OpenRouter's docs on 2026-12-25

Both kinds of question go to `POST https://openrouter.ai/api/v1/decisions` as `{model, state, questions}` ([guide](https://openrouter.ai/docs/guides/features/decisions), [extraction models](https://openrouter.ai/docs/guides/community/extractions)). Value questions are `extract_number`, `extract_duration` and `extract_time`, with `unit`, `integer` and `decimals` under `criteria`; answers carry `value` (`null` when not stated) and may carry `p_null` and `confidence`. `/api/alpha/extractions` is the older route.

Not confirmed, and what the run will show:

- **Whether Sage 2 takes value questions on this route.** The models API lists it for extraction and the guide mentions "Sage", but its [own page](https://openrouter.ai/levanto/sage2/llms.txt) and the guide's per-provider table list only `noul`, `choice` and `score`, and the extraction guide's model table leaves it out. So mixed requests are unconfirmed too. A refusal shows in the table as "not measured", with the error.
- The exact form of an `extract_time` value (the docs say "time of day"). The harness takes `HH:MM` with or without a date, seconds or zone.
- Rate limits, and whether Clairic's `confidence` is comparable with a decision model's. Only `value: null` counts as unread; no extraction confidence threshold is applied.

Offline check of the harness, with canned answers built from the expected results, so it says nothing about any model:

```sh
python3 prototype/routing/test_extract.py
```

## Run (#71)

```sh
OPENROUTER_API_KEY=... prototype/routing/run.sh
```

That is the measurement the go/no-go still needs. It needs Python 3 and, for the engine path, `pi` on `PATH` (or `PI_BIN=`). It prints each result and writes `results.json` here.

| Variable | Effect |
| - | - |
| `OPENROUTER_API_KEY`, `OPENCODE_API_KEY` | adds that provider's decision models and LLMs |
| `OPENROUTER_DECISION_MODELS`, `OPENROUTER_LLM_MODELS`, `OPENCODE_DECISION_MODELS`, `OPENCODE_LLM_MODELS` | comma-separated model ids. Set the LLM one to the model Agent Lab uses now |
| `HASS_URL`, `HASS_TOKEN`, `HASS_ENTITY` | real Home Assistant, **read-only**: times a GET of that light's state |
| `HASS_TOGGLE=1` | with the three above, really switches `HASS_ENTITY` (and nothing else) |
| `LOCAL=1` | downloads llama.cpp, Laya and Qwen3.5-0.8B (about 1.0 GB into `.cache/`, macOS arm64) |
| `CPU=1` | with `LOCAL=1`, keeps the local models off the GPU |

Without `HASS_*` a mock on localhost stands in for Home Assistant.

## Paths timed

1. **Decision, batched**: one request asking intent and target light, then Home Assistant.
2. **Decision, chain**: intent first, target only if the intent is a light command.
3. **LLM, direct**: streaming chat completion with one `set_light` tool. A best case: tiny prompt, connection already open.
4. **LLM, engine**: the same through `pi --mode rpc` with the app's flags, plus the engine's cold start.

Decision timings ignore the confidence threshold so that a hesitant model still gets timed. The routing score applies it (`--threshold`, default 0.8) to 22 utterances: 10 light commands and 12 that must be left to the LLM.

## Results without keys (2026-12-24)

Apple M4 Mac, **not the phone**; llama.cpp b13683, Pi-Bolt 1.6.0, mock Home Assistant. Medians in ms, "Turn on the kitchen light", 30 runs (engine: 10). Other builds and an Android emulator were running on the Mac, so local timings moved by up to 2x between runs.

| To the light switching | GPU (load 6 at start) | CPU only (load 26 at start) |
| - | - | - |
| Laya, batched (1 request) | 133 | 386 |
| Laya, chain (2 requests) | 174 | 422 |
| Qwen3.5-0.8B tool call, direct | 900 | 1214 |
| Qwen3.5-0.8B tool call, through the engine | 1430 | 3378 |

Engine cold start: 104 and 81 ms median, 813 and 224 ms p90 (one run saw 3.1 s on the binary's first launches). The mock Home Assistant call took 1 to 2 ms, which says nothing about a real one.

Network from this Mac, no key, so the request is rejected before any model runs:

| Host | DNS + TCP + TLS (sum of medians) | Request on an open connection |
| - | - | - |
| openrouter.ai | 28 | 19 |
| opencode.ai | 31 | 197 |

Laya routing at threshold 0.8: **15 of 22 right, only 4 of 10 commands acted on, 1 wrong action** ("Turn off the kitchen light in an hour" switched it off now). "Turn on the kitchen light" itself scores 0.68 and would go to the LLM. Two other wordings of the intent question, tried by hand, scored 16 of 22 with 1 or 2 wrong actions; thresholds of 0.9 gave no wrong actions but handled only 1 or 2 commands.

## Results with hosted models (2026-12-24)

Same Mac, **not the phone**; mock Home Assistant; "Turn on the kitchen light", 10 runs (engine: 5 starts). Medians in ms from prompt to switch; engine cold start (about 290 to 380 ms) not included. Routing is scored once over the 22 utterances at threshold 0.8.

| Decision model, one request | To switch | Right | Wrong actions |
| - | - | - | - |
| OpenRouter `typesafe/jev-1.16` | 167 | 21 | 1 |
| OpenRouter `cloudflare/clef-2` | 211 | 21 | 1 |
| OpenRouter `liquid/d1.3` | 252 | 21 | 1 |
| OpenRouter `google/gemini-decision-2` | 255 | 22 | 0 |
| OpenCode `jev-1.16` | 271 | 22 | 0 |
| OpenCode `jev-1.13-free` | 274 | 22 | 0 |
| OpenRouter `cloudflare/clef-flash` | 310 | 21 | 1 |

| LLM tool call | Direct | Through the engine |
| - | - | - |
| OpenRouter `deepseek/deepseek-v4.1-flash` | 438 | 682 |
| OpenCode `deepseek-v4.1-flash-fast` | 620 | 651 (p90 7599) |
| OpenRouter `openai/gpt-6-luna` | 574 | 754 |
| OpenRouter `anthropic/claude-haiku-5.5` | 701 | 846 |

Every wrong action was "Turn off the kitchen light in an hour", switched off at once. A two-request chain took about 1.5 to 2 times as long as one request.

## Harder command suite (2026-12-24)

`suite.py`: 57 utterances (several lights, exclusions, timed and scheduled, corrections, follow-ups, Dutch, speech slips; 18 must go to the LLM), four lights, one request with nine questions. Run with `python3 prototype/routing/suite.py` and the two API keys set. It scores which lights, what, and now / for a while / later. It does not read durations or clock times from the text, and switches nothing. Questions were written once and not tuned. Threshold applies to every answer used.

| Model | Median ms | Right / wrong at 0.5 | at 0.8 | at 0.95 |
| - | - | - | - | - |
| `google/gemini-decision-2` | 165 | 49 / 2 | 47 / 0 | 40 / 0 |
| `cloudflare/clef-2` | 146 | 49 / 6 | 47 / 2 | 46 / 0 |
| OpenCode `jev-1.16` | 283 | 51 / 2 | 45 / 2 | 38 / 0 |
| `typesafe/jev-1.16` | 178 | 50 / 3 | 43 / 1 | 38 / 0 |
| `liquid/d1.3` | 265 | 52 / 3 | 43 / 0 | 29 / 0 |
| `cloudflare/clef-flash` | 218 | 45 / 7 | 41 / 1 | 18 / 0 |

The rest of the 57 went to the LLM. Missed by most models at 0.8: "Only the hallway on", "halway on", "bedroom off... actually leave it, do the living room", "and the rest".

## What this does and does not show

- Shown: on the same machine a 421M decision model switches about 3 to 7 times sooner than a 0.8B LLM calling a tool.
- Shown: stock Laya is not accurate enough to route on.
- Shown: from the Mac, hosted decision models switch about 2 to 5 times sooner than a hosted LLM through the engine, depending on the pair.
- **Not measured:** real Home Assistant, anything on the phone (network, engine start, on-device models), and a second on-device model.

The direct LLM path turns reasoning off on OpenRouter. The engine path sends what the app sends today, no reasoning setting, so a reasoning model uses its provider's default. If that is why the engine path is slow, changing it is a cheaper fix than routing.
