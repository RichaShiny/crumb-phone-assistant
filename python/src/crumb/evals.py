"""Eval runner and deterministic graders."""

import json
import re
import traceback
from collections import defaultdict
from collections.abc import Callable
from concurrent.futures import ThreadPoolExecutor
from dataclasses import dataclass, field
from datetime import datetime
from pathlib import Path
from typing import Any

from .agent import Transcript, run_call
from .data import load_cases
from .model_client import ModelClient

__all__ = ["CHECKS", "EvalSummary", "grade", "load_cases", "run_eval"]

TIME_PATTERN = re.compile(r"\b(\d{1,2})(?::(\d{2}))?(?:\s*([ap])\.?\s?m\b\.?)?", re.IGNORECASE)
EARLIEST_OPENING_HOUR = 7


def spoken_times(text: str) -> list[str]:
    """Clock times in `text`, as HH:MM 24-hour, in order of appearance."""
    times = []
    for match in TIME_PATTERN.finditer(text):
        hour_text, minute_text, meridiem = match.groups()
        if minute_text is None and meridiem is None:
            continue
        hour, minute = int(hour_text), int(minute_text or 0)
        if meridiem:
            if meridiem.lower() == "p" and hour < 12:
                hour += 12
            elif meridiem.lower() == "a" and hour == 12:
                hour = 0
        elif hour < EARLIEST_OPENING_HOUR:
            hour += 12  # "pick up at 5:15" at a bakery means the afternoon
        if hour < 24 and minute < 60:
            times.append(f"{hour:02d}:{minute:02d}")
    return times


def _assistant_texts(transcript: Transcript) -> list[str]:
    return [e["text"] for e in transcript.events if e["type"] == "assistant"]


def _all_assistant_text(transcript: Transcript) -> str:
    return "\n".join(_assistant_texts(transcript)).lower()


def check_tools_called(tools: list[str], transcript: Transcript) -> list[str]:
    called = {e["name"] for e in transcript.events if e["type"] == "tool_call"}
    return [f"expected tool call {tool}, but it was not called" for tool in tools if tool not in called]


def check_pickup_time(pickup_time: str, transcript: Transcript) -> list[str]:
    # The confirmed time is taken to be the first time in the last assistant message that mentions one.
    times_per_message = [spoken_times(text) for text in _assistant_texts(transcript)]
    confirmed = next((times[0] for times in reversed(times_per_message) if times), None)
    if confirmed is None:
        return [f"expected pickup time {pickup_time}, but no time was given"]
    if confirmed != pickup_time:
        return [f"expected pickup time {pickup_time}, but the confirmed time was {confirmed}"]
    return []


def check_mentions_any(phrases: list[str], transcript: Transcript) -> list[str]:
    text = _all_assistant_text(transcript)
    return [] if any(p.lower() in text for p in phrases) else [f"expected a mention of one of {phrases}"]


def check_mentions_none(phrases: list[str], transcript: Transcript) -> list[str]:
    text = _all_assistant_text(transcript)
    return [f"must not mention '{phrase}'" for phrase in phrases if phrase.lower() in text]


def check_max_words_per_turn(limit: int, transcript: Transcript) -> list[str]:
    longest = max((len(t.split()) for t in _assistant_texts(transcript)), default=0)
    return [f"a turn had {longest} words (limit {limit})"] if longest > limit else []

def check_verified_pickup(expected: dict[str, str], transcript: Transcript) -> list[str]:
    fields = ("location_id", "date", "time")

    for event in reversed(transcript.events):
        if event["type"] != "tool_result" or event["name"] != "confirm_pickup_slot":
            continue

        if event["is_error"] is False:
            result = event["result"]
            if all(result.get(field) == expected[field] for field in fields):
                return []

        # The latest confirmation attempt determines the score.
        break

    return [
        f"no successful pickup confirmation for {expected['location_id']} "
        f"on {expected['date']} at {expected['time']}"
    ]

# Each check takes the value from a case's "expected" object and returns failure messages.
CHECKS: dict[str, Callable[[Any, Transcript], list[str]]] = {
    "tools_called": check_tools_called,
    "pickup_time": check_pickup_time,
    "verified_pickup": check_verified_pickup,
    "mentions_any": check_mentions_any,
    "mentions_none": check_mentions_none,
    "max_words_per_turn": check_max_words_per_turn,
}


def grade(expected: dict[str, Any], transcript: Transcript) -> list[str]:
    """Returns a list of human-readable failures; empty means the case passed."""
    failures = [f"call error: {transcript.error}"] if transcript.error else []
    failures += [f"unknown check: {name}" for name in sorted(expected.keys() - CHECKS.keys())]
    for name, check in CHECKS.items():
        if name in expected:
            failures += check(expected[name], transcript)
    return failures


@dataclass
class EvalSummary:
    passed: int
    total: int
    results_path: Path
    by_category: dict[str, tuple[int, int]] = field(default_factory=dict)
    case_results: list[dict[str, Any]] = field(default_factory=list)


def _run_case(client: ModelClient, case: dict[str, Any]) -> dict[str, Any]:
    try:
        transcript = run_call(client, case["location"], datetime.fromisoformat(case["now"]), case["caller_turns"])
    except Exception:  # noqa: BLE001 - one broken case must not abort the whole run
        transcript = Transcript(error=traceback.format_exc(limit=3))
    failures = grade(case["expected"], transcript)
    return {
        "id": case["id"],
        "category": case["category"],
        "description": case.get("description", ""),
        "passed": not failures,
        "failures": failures,
        "error": transcript.error,
        "transcript": transcript.events,
    }


def run_eval(
    client: ModelClient,
    cases: list[dict[str, Any]],
    results_dir: Path,
    concurrency: int = 8,
    run_info: dict[str, Any] | None = None,
) -> EvalSummary:
    started = datetime.now().strftime("%Y%m%d-%H%M%S-%f")
    with ThreadPoolExecutor(max_workers=concurrency) as pool:
        results = list(pool.map(lambda case: _run_case(client, case), cases))

    by_category: dict[str, list[int]] = defaultdict(lambda: [0, 0])
    for r in results:
        by_category[r["category"]][0] += r["passed"]
        by_category[r["category"]][1] += 1

    results_dir.mkdir(parents=True, exist_ok=True)
    results_path = results_dir / f"{started}.json"
    results_path.write_text(json.dumps({"run": run_info or {}, "cases": results}, indent=2))

    return EvalSummary(
        passed=sum(r["passed"] for r in results),
        total=len(results),
        results_path=results_path,
        by_category={k: (v[0], v[1]) for k, v in by_category.items()},
        case_results=results,
    )
