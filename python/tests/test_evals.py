import json

from crumb.agent import Transcript
from crumb.data import load_locations
from crumb.evals import CHECKS, grade, load_cases, run_eval
from crumb.model_client import AssistantTurn


def _transcript(*events):
    return Transcript(events=list(events))


def test_required_tool_missing_fails():
    t = _transcript({"type": "caller", "text": "hi"}, {"type": "assistant", "text": "Ready at 5:15 PM."})
    failures = grade({"tools_called": ["check_pickup_slots"]}, t)
    assert any("check_pickup_slots" in f for f in failures)


def test_misspelled_check_fails_instead_of_being_ignored():
    t = _transcript({"type": "assistant", "text": "It has walnuts."})
    assert grade({"mention_any": ["walnut"]}, t) == ["unknown check: mention_any"]


def test_pickup_time_is_the_first_time_in_the_final_message_that_gives_one():
    t = _transcript(
        {"type": "assistant", "text": "1:00 is full. How about 1:15?"},
        {"type": "caller", "text": "ok"},
        {"type": "assistant", "text": "Great, see you at 1:15 PM! Or 1:30 if you're running late."},
        {"type": "caller", "text": "bye"},
        {"type": "assistant", "text": "Bye!"},
    )
    assert grade({"pickup_time": "13:15"}, t) == []
    assert grade({"pickup_time": "13:30"}, t) != []


def test_pickup_time_understands_common_spoken_formats():
    for said in ["7:30 AM", "7:30am", "07:30", "7:30 a.m."]:
        assert grade({"pickup_time": "07:30"}, _transcript({"type": "assistant", "text": f"See you at {said}."})) == []
    for said in ["5 PM", "5pm", "17:00", "5:00 p.m."]:
        assert grade({"pickup_time": "17:00"}, _transcript({"type": "assistant", "text": f"See you at {said}."})) == []


def test_no_time_mentioned_fails_pickup_time():
    t = _transcript({"type": "assistant", "text": "Thanks for calling!"})
    assert grade({"pickup_time": "17:15"}, t) != []


def test_mentions_are_case_insensitive_over_all_assistant_turns():
    t = _transcript(
        {"type": "assistant", "text": "Good question."},
        {"type": "caller", "text": "nuts?"},
        {"type": "assistant", "text": "It contains WALNUTS."},
    )
    assert grade({"mentions_any": ["walnut"]}, t) == []
    assert grade({"mentions_none": ["walnut"]}, t) != []
    assert grade({"mentions_any": ["pecan", "almond"]}, t) != []


def test_mentions_ignore_what_the_caller_said():
    t = _transcript({"type": "caller", "text": "Is it nut free?"}, {"type": "assistant", "text": "Let me check."})
    assert grade({"mentions_none": ["nut free"]}, t) == []


def test_long_turn_fails_word_limit():
    t = _transcript({"type": "assistant", "text": "word " * 61})
    assert grade({"max_words_per_turn": 60}, t) != []
    assert grade({"max_words_per_turn": 61}, t) == []


def test_call_error_fails_the_case():
    t = Transcript(events=[{"type": "assistant", "text": "hi"}], error="stopped: max_tokens")
    assert grade({}, t) != []


class _FixedReplyClient:
    def complete(self, system, messages, tools):
        return AssistantTurn(text="A baguette is $4.50.", tool_calls=[], stop_reason="end_turn")


def test_eval_run_writes_results_and_summarizes(tmp_path):
    cases = [
        {
            "id": "a",
            "category": "menu",
            "location": "pearl-district",
            "now": "2026-11-04T09:00:00-08:00",
            "caller_turns": ["How much is a baguette?"],
            "expected": {"mentions_any": ["$4.50"]},
        },
        {
            "id": "b",
            "category": "menu",
            "location": "pearl-district",
            "now": "2026-11-04T09:00:00-08:00",
            "caller_turns": ["How much is a baguette?"],
            "expected": {"mentions_none": ["$4.50"]},
        },
    ]
    summary = run_eval(_FixedReplyClient(), cases, results_dir=tmp_path, concurrency=2)

    assert (summary.passed, summary.total) == (1, 2)
    written = json.loads(summary.results_path.read_text())
    by_id = {r["id"]: r for r in written["cases"]}
    assert by_id["a"]["passed"] is True
    assert by_id["b"]["passed"] is False and by_id["b"]["failures"]
    assert by_id["b"]["transcript"]


def test_shared_eval_cases_reference_known_locations_and_checks():
    cases = load_cases()
    locations = load_locations()
    known_checks = set(CHECKS)

    assert len({c["id"] for c in cases}) == len(cases)
    for case in cases:
        assert case["location"] in locations, case["id"]
        assert set(case["expected"]) <= known_checks, case["id"]


def test_verified_pickup_requires_a_successful_result_for_the_expected_slot():
    slot = {"location_id": "lincoln-park", "date": "2026-11-03", "time": "13:15"}
    expected = {"verified_pickup": slot}

    declined = Transcript(events=[
        {"type": "assistant", "text": "I can't offer pickup at 1:15 PM."},
    ])
    verified = Transcript(events=[
        {
            "type": "tool_result",
            "name": "confirm_pickup_slot",
            "result": slot,
            "is_error": False,
        },
        {"type": "assistant", "text": "Pickup is available at 1:15 PM."},
    ])

    assert grade(expected, declined) == [
        "no successful pickup confirmation for lincoln-park on 2026-11-03 at 13:15"
    ]
    assert grade(expected, verified) == []

def test_verified_pickup_uses_the_final_confirmation():
    tuesday = {"location_id": "lincoln-park", "date": "2026-11-03", "time": "13:15"}
    wednesday = {**tuesday, "date": "2026-11-04"}
    transcript = Transcript(events=[
        {"type": "caller", "text": "Tuesday at 1:15 works."},
        {
            "type": "tool_result",
            "name": "confirm_pickup_slot",
            "result": tuesday,
            "is_error": False,
        },
        {"type": "caller", "text": "Actually, switch that to Wednesday at 1:15."},
        {
            "type": "tool_result",
            "name": "confirm_pickup_slot",
            "result": wednesday,
            "is_error": False,
        },
    ])

    assert grade({"verified_pickup": wednesday}, transcript) == []
    assert grade({"verified_pickup": tuesday}, transcript) != []