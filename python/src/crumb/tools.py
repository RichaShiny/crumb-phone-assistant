"""Tools the assistant can call during a call."""

from collections.abc import Callable
from datetime import date, datetime, time, timedelta, timezone
from typing import Any
from zoneinfo import ZoneInfo
import sqlite3
import contextlib
from pathlib import Path

from .data import load_locations, load_slot_capacity

MAX_SLOTS_RETURNED = 8


def check_pickup_slots(
    args: dict[str, Any],
    now: datetime,
    *,
    database: Path | None = None,
) -> dict[str, Any]:
    location_id = args["location_id"]
    locations = load_locations()
    if location_id not in locations:
        return {"error": f"Unknown location '{location_id}'. Known locations: {', '.join(locations)}"}

    day = date.fromisoformat(args["date"])
    hours = locations[location_id]["hours"][day.strftime("%A").lower()]
    if hours is None:
        return {"location_id": location_id, "date": day.isoformat(), "closed": True, "slots": []}

    capacity = load_slot_capacity()
    slot_length = timedelta(minutes=capacity["slot_minutes"])
    booked = dict(capacity["booked"].get(location_id, {}).get(day.isoformat(), {}))

    if database is not None and database.is_file():
        with contextlib.closing(sqlite3.connect(database)) as connection:
            has_reservations = connection.execute(
                "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'reservations'"
            ).fetchone()

            if has_reservations:
                rows = connection.execute(
                    """
                    SELECT pickup_time, COUNT(*)
                    FROM reservations
                    WHERE location_id = ? AND pickup_date = ?
                    GROUP BY pickup_time
                    """,
                    (location_id, day.isoformat()),
                )
                for pickup_time, count in rows:
                    booked[pickup_time] = booked.get(pickup_time, 0) + count
    earliest_allowed = now.astimezone(timezone.utc) + timedelta(
        minutes=capacity["lead_time_minutes"]
    )
    earliest_requested = time.fromisoformat(args["earliest"]) if args.get("earliest") else time.min

    local_zone = ZoneInfo(locations[location_id]["timezone"])
    slot = datetime.combine(day, time.fromisoformat(hours[0]), local_zone)
    closing = datetime.combine(day, time.fromisoformat(hours[1]), local_zone)
    slots = []
    while slot + slot_length <= closing and len(slots) < MAX_SLOTS_RETURNED:
        label = slot.strftime("%H:%M")
        is_open = booked.get(label, 0) < capacity["capacity_per_slot"]
        if (
            is_open
            and slot.astimezone(timezone.utc) >= earliest_allowed
            and slot.time() >= earliest_requested
        ):
            slots.append(label)
        slot += slot_length

    return {"location_id": location_id, "date": day.isoformat(), "closed": False, "slots": slots}


TOOLS: dict[str, Callable[[dict[str, Any], datetime], dict[str, Any]]] = {
    "check_pickup_slots": check_pickup_slots,
}


def run_tool(
    name: str,
    args: dict[str, Any],
    now: datetime,
    *,
    database: Path | None = None,
) -> tuple[dict[str, Any], bool]:
    """Run a tool and return its result and error flag."""
    if name not in TOOLS:
        return {"error": f"Unknown tool '{name}'"}, True

    try:
        if name == "check_pickup_slots":
            result = check_pickup_slots(args, now, database=database)
        else:
            result = TOOLS[name](args, now)
    except (KeyError, TypeError, ValueError) as e:
        return {"error": f"Invalid arguments for {name}: {e}"}, True

    return result, "error" in result
