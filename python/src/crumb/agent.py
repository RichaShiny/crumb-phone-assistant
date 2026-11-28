"""Runs one phone call: feeds caller turns to the model and executes the tools it asks for."""

from dataclasses import dataclass, field
from datetime import date, datetime
from typing import Any
from zoneinfo import ZoneInfo
from pathlib import Path

from .data import load_locations, load_menu, load_system_prompt_template, load_tool_specs
from .model_client import Message, ModelClient, ToolResults, ToolSpec, UserText
from .tools import run_tool
from .reservations import reserve_pickup

MAX_TOOL_ROUNDS_PER_TURN = 5

CONFIRM_PICKUP_SLOT = ToolSpec(
    name="confirm_pickup_slot",
    description=(
        "Verify the exact pickup slot accepted by the caller. "
        "First check availability for the same store and date on the current caller turn."
    ),
    input_schema={
        "type": "object",
        "properties": {
            "location_id": {"type": "string"},
            "date": {"type": "string", "description": "Pickup date in YYYY-MM-DD"},
            "time": {"type": "string", "description": "Local time from the lookup in HH:MM"},
        },
        "required": ["location_id", "date", "time"],
        "additionalProperties": False,
    },
)

UNVERIFIED_PICKUP_REPLY = (
    "I couldn't verify that pickup time. Could we check another time or date?"
)


@dataclass
class Transcript:
    events: list[dict[str, Any]] = field(default_factory=list)
    error: str | None = None


def build_system_prompt(location_id: str, now: datetime) -> str:
    location = load_locations()[location_id]
    local_now = now.astimezone(ZoneInfo(location["timezone"]))
    current_time = (
        f"{local_now:%A}, {local_now:%B} {local_now.day}, {local_now.year}, "
        f"{local_now.strftime('%I:%M %p').lstrip('0')} "
        f"(date {local_now.date().isoformat()}, timezone {location['timezone']})"
    )
    menu = load_menu()
    menu_lines = []
    for item in menu["items"]:
        ingredients = ", ".join(item["ingredients"])
        allergens = ", ".join(name.replace("_", " ") for name in item["allergens"])
        menu_lines.append(
            f"- {item['name']}, ${item['price']:.2f}. "
            f"Ingredients: {ingredients}. Allergens: {allergens}."
        )
    menu_lines.append(menu["kitchen_note"])

    return (
        load_system_prompt_template()
        .replace("{{location_name}}", location["name"])
        .replace("{{location_id}}", location_id)
        .replace("{{location_address}}", location["address"])
        .replace("{{current_time}}", current_time)
        .replace("{{menu}}", "\n".join(menu_lines))
    )


def _verify_pickup_slot(
    proposed: dict[str, Any], lookup: dict[str, Any] | None
) -> bool:
    if lookup is None:
        return False

    return (
        proposed.get("location_id") == lookup["location_id"]
        and proposed.get("date") == lookup["date"]
        and proposed.get("time") in lookup["slots"]
    )


def run_call(
    client: ModelClient,
    location_id: str,
    now: datetime,
    caller_turns: list[str],
    *,
    database: Path | None = None,
    call_id: str | None = None,
) -> Transcript:
    system = build_system_prompt(location_id, now)
    tools = [ToolSpec(**spec) for spec in load_tool_specs()]
    tools.append(CONFIRM_PICKUP_SLOT)
    if database is not None and call_id:
        tools.append(ToolSpec(
            name="reserve_pickup",
            description=(
                "Reserve a pickup slot when the caller explicitly requests a booking. "
                "Check the exact store, date, and time on this turn first. "
                "A successful reservation returns a booking ID."
            ),
            input_schema=CONFIRM_PICKUP_SLOT.input_schema,
        ))
    messages: list[Message] = []
    transcript = Transcript()

    for caller_text in caller_turns:
        transcript.events.append({"type": "caller", "text": caller_text})
        messages.append(UserText(caller_text))
        latest_lookup = None
        attempted_confirmation = False

        for _ in range(MAX_TOOL_ROUNDS_PER_TURN):
            turn = client.complete(system, messages, tools)
            messages.append(turn)

            if any(call.name in (CONFIRM_PICKUP_SLOT.name, "reserve_pickup") for call in turn.tool_calls):
                attempted_confirmation = True

            if turn.text and not attempted_confirmation:
                transcript.events.append({"type": "assistant", "text": turn.text})

            if turn.stop_reason in ("max_tokens", "refusal"):
                transcript.error = f"model stopped: {turn.stop_reason}"
                return transcript

            if not turn.tool_calls:
                if attempted_confirmation:
                    transcript.events.append(
                        {"type": "assistant", "text": UNVERIFIED_PICKUP_REPLY}
                    )
                break

            results = ToolResults()
            verified_reply = None
            for call in turn.tool_calls:
                if call.name == CONFIRM_PICKUP_SLOT.name:
                    is_error = not _verify_pickup_slot(call.input, latest_lookup)
                    if is_error:
                        result = {
                            "error": "Check the requested store, date, and time before confirming."
                        }
                    else:
                        store = load_locations()[call.input["location_id"]]["name"]
                        pickup_date = date.fromisoformat(call.input["date"])
                        pickup_time = call.input["time"]
                        reply = (
                            f"Pickup at {store} is available on "
                            f"{pickup_date:%A, %B} {pickup_date.day} at {pickup_time}."
                        )
                        result = {
                            "location_id": call.input["location_id"],
                            "date": pickup_date.isoformat(),
                            "time": pickup_time,
                            "message": reply,
                        }
                        if verified_reply is None:
                            verified_reply = reply
                elif call.name == "reserve_pickup":
                    if database is None or not call_id:
                        result = {"error": "Booking is unavailable for this call."}
                    else:
                        request = {**call.input, "request_id": call_id}
                        result = reserve_pickup(
                            database,
                            request,
                            now,
                            allow_new_booking=_verify_pickup_slot(call.input, latest_lookup),
                        )

                    is_error = "error" in result
                    if not is_error:
                        store = load_locations()[call.input["location_id"]]["name"]
                        verified_reply = (
                            f"Your pickup slot at {store} is reserved for "
                            f"{call.input['date']} at {call.input['time']}. "
                            f"Your booking ID is {result['booking_id']}."
                        )
                else:
                    result, is_error = run_tool(call.name, call.input, now, database=database)
                    if call.name == "check_pickup_slots":
                        latest_lookup = None if is_error else result

                transcript.events.append({"type": "tool_call", "name": call.name, "input": call.input})
                transcript.events.append(
                    {"type": "tool_result", "name": call.name, "result": result, "is_error": is_error}
                )
                results.results[call.id] = (result, is_error)

            messages.append(results)
            if verified_reply is not None:
                transcript.events.append({"type": "assistant", "text": verified_reply})
                break
        else:
            transcript.error = f"tool loop exceeded {MAX_TOOL_ROUNDS_PER_TURN} rounds"
            return transcript

    return transcript