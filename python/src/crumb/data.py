"""Loads the data shared by every language's starter from ../shared."""

import json
from functools import cache
from pathlib import Path

SHARED_DIR = Path(__file__).resolve().parents[3] / "shared"


def _load_json(name: str):
    return json.loads((SHARED_DIR / name).read_text())


@cache
def load_locations() -> dict:
    return _load_json("locations.json")


@cache
def load_slot_capacity() -> dict:
    return _load_json("slot_capacity.json")


@cache
def load_tool_specs() -> list[dict]:
    return _load_json("tools.json")


def load_system_prompt_template() -> str:
    return (SHARED_DIR / "system_prompt.md").read_text()


def load_cases() -> list[dict]:
    lines = (SHARED_DIR / "evals" / "cases.jsonl").read_text().splitlines()
    return [json.loads(line) for line in lines if line.strip()]

@cache
def load_menu() -> dict:
    return _load_json("menu.json")