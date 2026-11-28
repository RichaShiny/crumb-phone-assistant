from datetime import datetime

from crumb.agent import build_system_prompt, run_call
from crumb.mock_client import MockClient
from crumb.model_client import AssistantTurn, ToolCall, UserText

NOW = datetime.fromisoformat("2026-11-04T09:00:00-08:00")


def test_pickup_request_runs_the_slot_tool_and_answers_with_its_result():
    transcript = run_call(MockClient(), "pearl-district", NOW, ["Can I get a baguette for pickup tomorrow?"])

    kinds = [event["type"] for event in transcript.events]
    assert kinds == ["caller", "tool_call", "tool_result", "assistant"]
    assert transcript.events[1]["name"] == "check_pickup_slots"
    first_slot = transcript.events[2]["result"]["slots"][0]
    assert first_slot in transcript.events[3]["text"]


def test_each_caller_turn_gets_an_assistant_reply():
    transcript = run_call(MockClient(), "lincoln-park", NOW, ["Hi there", "What time do you close?"])

    kinds = [event["type"] for event in transcript.events]
    assert kinds == ["caller", "assistant", "caller", "assistant"]


class _ScriptedClient:
    def __init__(self, turns):
        self._turns = list(turns)

    def complete(self, system, messages, tools):
        return self._turns.pop(0) if len(self._turns) > 1 else self._turns[0]


def test_unknown_tool_is_reported_back_to_the_model_as_an_error():
    client = _ScriptedClient(
        [
            AssistantTurn(
                text="", tool_calls=[ToolCall(id="t1", name="order_pizza", input={})], stop_reason="tool_use"
            ),
            AssistantTurn(text="Sorry, I can't do that.", tool_calls=[], stop_reason="end_turn"),
        ]
    )
    transcript = run_call(client, "lincoln-park", NOW, ["Pizza please"])

    result_event = next(e for e in transcript.events if e["type"] == "tool_result")
    assert result_event["is_error"] is True
    assert transcript.events[-1] == {"type": "assistant", "text": "Sorry, I can't do that."}


def test_runaway_tool_loop_is_cut_off_and_recorded():
    looping = AssistantTurn(
        text="",
        tool_calls=[
            ToolCall(id="t", name="check_pickup_slots", input={"location_id": "lincoln-park", "date": "2026-11-04"})
        ],
        stop_reason="tool_use",
    )
    transcript = run_call(_ScriptedClient([looping]), "lincoln-park", NOW, ["Any slots?"])

    assert transcript.error is not None
    assert sum(1 for e in transcript.events if e["type"] == "tool_call") == 5


def test_truncated_response_is_recorded_without_crashing():
    client = _ScriptedClient([AssistantTurn(text="We have lovely", tool_calls=[], stop_reason="max_tokens")])
    transcript = run_call(client, "lincoln-park", NOW, ["Tell me everything", "Hello?"])

    assert "max_tokens" in transcript.error


def test_vendor_b_asks_for_details_when_the_prompt_has_no_location_or_date():
    turn = MockClient().complete("You are a bakery assistant.", [UserText("Can I order a baguette for pickup?")], [])

    assert turn.tool_calls == []
    assert turn.text

def test_prompt_identifies_walnuts_in_morning_glory_muffin():
    prompt = build_system_prompt("lincoln-park", NOW)
    muffin = next(line for line in prompt.splitlines() if "Morning Glory Muffin" in line)

    assert "walnuts" in muffin
    assert "tree nuts" in muffin
    assert "shared kitchen" in prompt.lower()

def test_pickup_confirmation_requires_an_availability_lookup():
    confirm = ToolCall(
        id="confirm",
        name="confirm_pickup_slot",
        input={
            "location_id": "pearl-district",
            "date": "2026-11-05",
            "time": "11:30",
        },
    )
    client = _ScriptedClient(
        [
            AssistantTurn("You're booked for 11:30.", [confirm], "tool_use"),
            AssistantTurn("", [], "end_turn"),
        ]
    )

    transcript = run_call(client, "pearl-district", NOW, ["11:30 tomorrow works."])

    replies = [event["text"] for event in transcript.events if event["type"] == "assistant"]
    assert replies == ["I couldn't verify that pickup time. Could we check another time or date?"]

def test_pickup_confirmation_uses_the_verified_slot():
    slot = {"location_id": "pearl-district", "date": "2026-11-05"}
    lookup = ToolCall(
        id="lookup",
        name="check_pickup_slots",
        input={**slot, "earliest": "11:30"},
    )
    confirm = ToolCall(
        id="confirm",
        name="confirm_pickup_slot",
        input={**slot, "time": "11:30"},
    )
    client = _ScriptedClient(
        [
            AssistantTurn("", [lookup], "tool_use"),
            AssistantTurn("You're booked at noon.", [confirm], "tool_use"),
        ]
    )

    transcript = run_call(client, "pearl-district", NOW, ["11:30 tomorrow works."])

    replies = [event["text"] for event in transcript.events if event["type"] == "assistant"]
    assert transcript.error is None
    assert replies == [
        "Pickup at Crumb & Co. Pearl District is available on Thursday, November 5 at 11:30."
    ]

def test_pickup_confirmation_requires_a_new_lookup_when_the_day_changes():
    thursday = {"location_id": "pearl-district", "date": "2026-11-05"}
    friday = {**thursday, "date": "2026-11-06"}
    time = "11:30"

    client = _ScriptedClient([
        AssistantTurn("", [
            ToolCall("thursday-lookup", "check_pickup_slots", {**thursday, "earliest": time}),
        ], "tool_use"),
        AssistantTurn("Thursday at 11:30 is available.", [], "end_turn"),
        AssistantTurn("", [
            ToolCall("unchecked-friday", "confirm_pickup_slot", {**friday, "time": time}),
        ], "tool_use"),
        AssistantTurn("", [
            ToolCall("friday-lookup", "check_pickup_slots", {**friday, "earliest": time}),
        ], "tool_use"),
        AssistantTurn("", [
            ToolCall("checked-friday", "confirm_pickup_slot", {**friday, "time": time}),
        ], "tool_use"),
    ])

    transcript = run_call(
        client,
        "pearl-district",
        NOW,
        ["Is Thursday at 11:30 available?", "Actually, Friday at 11:30 works better."],
    )

    confirmations = [
        event for event in transcript.events
        if event["type"] == "tool_result" and event["name"] == "confirm_pickup_slot"
    ]
    assert transcript.error is None
    assert [event["is_error"] for event in confirmations] == [True, False]
    assert confirmations[-1]["result"]["date"] == "2026-11-06"
    assert confirmations[-1]["result"]["time"] == "11:30"

def test_agent_books_an_accepted_pickup_slot(tmp_path):
    slot = {"location_id": "pearl-district", "date": "2026-11-05"}
    lookup = ToolCall(
        id="lookup",
        name="check_pickup_slots",
        input={**slot, "earliest": "11:30"},
    )
    reserve = ToolCall(
        id="reserve",
        name="reserve_pickup",
        input={**slot, "time": "11:30"},
    )
    client = _ScriptedClient([
        AssistantTurn("", [lookup], "tool_use"),
        AssistantTurn("", [reserve], "tool_use"),
    ])

    transcript = run_call(
        client,
        "pearl-district",
        NOW,
        ["Please book Thursday at 11:30 for pickup."],
        database=tmp_path / "reservations.sqlite3",
        call_id="call-lee-001",
    )

    assert transcript.error is None
    booking = next(
        event for event in transcript.events
        if event["type"] == "tool_result" and event["name"] == "reserve_pickup"
    )
    assert booking["is_error"] is False
    booking_id = booking["result"]["booking_id"]
    assert booking_id

    reply = transcript.events[-1]
    assert reply["type"] == "assistant"
    assert booking_id in reply["text"]

def test_agent_retry_recovers_booking_after_claiming_last_spot(tmp_path):
    database = tmp_path / "reservations.sqlite3"
    now = datetime.fromisoformat("2026-11-03T10:00:00-08:00")
    slot = {"location_id": "pearl-district", "date": "2026-11-03"}
    pickup_time = "10:30"

    def attempt_booking():
        lookup = ToolCall(
            id="lookup",
            name="check_pickup_slots",
            input={**slot, "earliest": pickup_time},
        )
        reserve = ToolCall(
            id="reserve",
            name="reserve_pickup",
            input={**slot, "time": pickup_time},
        )
        client = _ScriptedClient([
            AssistantTurn("", [lookup], "tool_use"),
            AssistantTurn("", [reserve], "tool_use"),
            AssistantTurn("", [], "end_turn"),
        ])
        return run_call(
            client,
            "pearl-district",
            now,
            ["Please book the 10:30 pickup."],
            database=database,
            call_id="retry-last-portland-spot",
        )

    first = attempt_booking()
    first_booking = next(
        event for event in first.events
        if event["type"] == "tool_result" and event["name"] == "reserve_pickup"
    )
    assert first_booking["is_error"] is False
    booking_id = first_booking["result"]["booking_id"]

    retry = attempt_booking()
    assert retry.error is None
    assert retry.events[-1]["type"] == "assistant"
    assert booking_id in retry.events[-1]["text"]