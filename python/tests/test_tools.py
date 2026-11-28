from datetime import datetime

from crumb.tools import check_pickup_slots, run_tool


def test_full_slots_are_not_offered():
    now = datetime.fromisoformat("2026-11-02T06:00:00-06:00")
    result = check_pickup_slots({"location_id": "lincoln-park", "date": "2026-11-03", "earliest": "12:45"}, now)
    assert "13:00" not in result["slots"]
    assert "13:15" in result["slots"]


def test_returns_at_most_eight_slots_from_earliest():
    now = datetime.fromisoformat("2026-11-03T06:00:00-06:00")
    result = check_pickup_slots({"location_id": "pearl-district", "date": "2026-11-05", "earliest": "09:00"}, now)
    assert result["closed"] is False
    assert result["slots"] == ["09:00", "09:15", "09:30", "09:45", "10:00", "10:15", "10:30", "10:45"]


def test_no_slots_after_closing():
    now = datetime.fromisoformat("2026-11-03T06:00:00-06:00")
    result = check_pickup_slots({"location_id": "lincoln-park", "date": "2026-11-05", "earliest": "17:40"}, now)
    assert result["slots"] == ["17:45"]


def test_closed_day_has_no_slots():
    now = datetime.fromisoformat("2026-11-08T14:00:00-06:00")
    result = check_pickup_slots({"location_id": "lincoln-park", "date": "2026-11-09"}, now)
    assert result["closed"] is True
    assert result["slots"] == []


def test_unknown_location_is_an_error():
    now = datetime.fromisoformat("2026-11-03T06:00:00-06:00")
    result = check_pickup_slots({"location_id": "wicker-park", "date": "2026-11-03"}, now)
    assert "error" in result


def test_wrong_typed_arguments_are_a_tool_error():
    now = datetime.fromisoformat("2026-11-03T06:00:00-06:00")
    for args in [
        {"location_id": "lincoln-park", "date": 20261103},
        {"location_id": ["lincoln-park"], "date": "2026-11-03"},
    ]:
        result, is_error = run_tool("check_pickup_slots", args, now)
        assert is_error is True
        assert "error" in result

def test_same_day_chicago_lookup_returns_requested_slot():
    now = datetime.fromisoformat("2026-11-03T09:05:00-06:00")

    result = check_pickup_slots(
        {"location_id": "lincoln-park", "date": "2026-11-03", "earliest": "11:30"},
        now,
    )

    assert result["slots"][0] == "11:30"
