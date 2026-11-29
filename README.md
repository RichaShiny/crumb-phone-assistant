# Crumb & Co. Phone Assistant

## Submission

- [Read my take-home report](REPORT.md) for my findings, changes, and evaluation results.
- [Watch my narrated code walkthrough](https://www.loom.com/share/9cd6b0ea756c473499360608b71eab4f).

Crumb & Co. is a (fictional) neighborhood bakery chain with two locations: Lincoln Park in Chicago and Pearl District in Portland. Guests call a phone assistant, "Crumbs", to ask questions (hours, menu, prices, allergens) and to place pickup orders.

This repo contains a small version of that assistant and an eval set of labeled calls. Your job is to find out how well it works, make it better, and make the eval better.

You may use any language and any AI coding tools. Starter code is provided in Python, Kotlin and Java. We care about your judgment more than the amount of code you write. If you use AI tools, tell us how in your report (see [Submitting](#submitting)).

## What's here

```
README.md                This file
REPORT.md                The one report you fill out and send back, whichever language you use
shared/                  Used by every language
  system_prompt.md       The assistant's system prompt ({{placeholders}} are filled in per call)
  tools.json             Tool definitions sent to the model
  menu.json              Menu items, prices, ingredients and allergens
  locations.json         Locations, addresses, time zones and opening hours
  slot_capacity.json     Pickup slot length, capacity, lead time and already-booked slots
  evals/cases.jsonl      The eval set: one labeled call per line
python/                  The service in Python
kotlin/                  The same service in Kotlin
java/                    The same service in Java
```

Each language has the same pieces:

| Piece | What it does |
|---|---|
| `ModelClient` | Provider-neutral interface for an LLM. |
| `AnthropicClient` | `ModelClient` for Claude via the Anthropic Messages API. This is the provider in production. |
| `MockClient` | `ModelClient` for "Vendor B", a second provider with a different wire format. The "model" behind it is a few keyword rules, so the harness can run offline. |
| tools | `check_pickup_slots`: returns open pickup times for a location and date. |
| agent | Runs one call: sends each caller turn to the model and executes the tools it asks for. |
| evals | Replays every case in `cases.jsonl`, grades the transcript and writes a results file. |

### What you'll work on

Pick one language and work in its directory plus `shared/`. You don't need to touch the other two languages.

| Yours to change | Harness: you shouldn't need to change it |
|---|---|
| Everything in `shared/`: the prompt, tool definitions, data files and eval cases | `ModelClient`, `AnthropicClient`, `MockClient` |
| tools, agent, evals and data loading in your language | the CLI entry point (`__main__.py` / `Main.kt` / `Main.java`) |
| tests: add to them as you go | build files (`pyproject.toml`, `build.gradle.kts`, Gradle wrapper) |
| `REPORT.md` | |

Python files are in `python/src/crumb/`, Kotlin in `kotlin/src/main/kotlin/crumb/`, Java in `java/src/main/java/crumb/`. Some things in "yours to change" are fine as they are, so deciding what needs changing is part of the task. If you do change the harness, say why in your report.

### Eval cases

Each line in `shared/evals/cases.jsonl` is one call:

```json
{"id": "pickup-01", "category": "pickup_order", "description": "...",
 "location": "lincoln-park", "now": "2026-11-03T16:40:00-06:00",
 "caller_turns": ["Hi, can I get two almond croissants for pickup as soon as possible?", "..."],
 "expected": {"tools_called": ["check_pickup_slots"], "pickup_time": "17:15"}}
```

The caller's lines are fixed and the assistant's replies are generated live. `now` is the time the call happens. The `expected` checks are:

| Check | Passes when |
|---|---|
| `tools_called` | Every listed tool was called at least once. |
| `pickup_time` | The confirmed pickup time (the first time in the last assistant message that mentions one) equals this `HH:MM`. |
| `mentions_any` | The assistant said at least one of these phrases (case-insensitive). |
| `mentions_none` | The assistant said none of these phrases. |
| `max_words_per_turn` | No assistant turn was longer than this many words. |

Each check is a function registered by name in `CHECKS` in the evals file for your language. A check name in `expected` that isn't registered fails the case.

## Setup

You need an Anthropic API key; we'll give you one. Export it before running:

```bash
export ANTHROPIC_API_KEY=...
```

The model defaults to `claude-haiku-5-5`. Override it with `CRUMB_MODEL`.

### Python (3.10+)

```bash
cd python
python3 -m venv .venv && source .venv/bin/activate
pip install -e '.[dev]'
pytest                                  # unit tests (offline)
python -m crumb eval                    # run the eval set against Claude
python -m crumb eval --case pickup-01   # run one case (repeatable)
python -m crumb eval --provider mock    # run offline against Vendor B
```

### Kotlin / Java (JDK 17+)

```bash
cd kotlin   # or: cd java
./gradlew test
./gradlew run --args="eval"
./gradlew run --args="eval --case pickup-01"
./gradlew run --args="eval --provider mock"
```

Each run prints PASS/FAIL per case, the pass rate per category, and the path to a JSON results file with the full transcript of every call, including tool calls and tool results. A full run takes well under a minute.

## Tasks

### Task 1: Diagnose
Run the eval set. Which failures matter most, and why? What patterns do you see? Tell us what you think is causing each kind of failure.

### Task 2: Improve
Fix the failure class that matters most. Re-run the eval and show us what changed.

### Task 3: Strengthen the eval
What is this eval set missing? Add two or three cases or a new scoring check. When would you use an LLM judge rather than a deterministic assertion?

### Production question
Answer this in writing in your report; no code needed. We want to try a second provider behind `ModelClient`. What breaks? How would you roll it out to 10% of calls, and what would make you roll it back?

## Submitting

Spend at most 2 to 3 hours in total on the tasks and the production question. Then send us:

1. **Your code:** a zip or a git repo of this directory, including any eval cases or checks you added. Leave out `results/`, `.venv/`, `build/` and `.gradle/`.
2. **`REPORT.md`, filled out:** what you found, what you changed, your before and after results, your answer to the production question, what you'd do next, and how you used AI tools. Please include your AI prompts in the report as well.
3. **Recorded Walkthrough:** Please record short video with a screenshare walkthrough of the code in which you voiceover your solution. You may submit the video within the zip file or include a link to it within your report if can be accessed online.

AI tools are allowed. We only ask that you explain how you used them in the AI usage section of the report. We won't count AI use against you, but we do read that section closely.

We'll grade your submission and let you know the outcome. There's no follow-up session to walk us through it, so make sure your report and code explain your work on their own. If you have any questions or concerns, please reach out to your recruiter and we will be happy to assist you.