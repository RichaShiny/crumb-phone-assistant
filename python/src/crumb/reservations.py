import sqlite3
from contextlib import closing
from datetime import datetime
from pathlib import Path
from uuid import uuid4

from .data import load_slot_capacity
from .tools import check_pickup_slots


def reserve_pickup(
    database: Path,
    request: dict[str, str],
    now: datetime,
    *,
    allow_new_booking: bool = True,
) -> dict[str, str]:
    request_id = request["request_id"]
    location = request["location_id"]
    day = request["date"]
    time = request["time"]
    slot = (location, day, time)

    with closing(sqlite3.connect(database)) as connection, connection:
        # Take the write lock before checking capacity so two callers
        # competing for the last spot cannot both claim it.
        connection.execute("BEGIN IMMEDIATE")
        connection.execute("""
            CREATE TABLE IF NOT EXISTS reservations (
                request_id TEXT PRIMARY KEY,
                booking_id TEXT NOT NULL UNIQUE,
                location_id TEXT NOT NULL,
                pickup_date TEXT NOT NULL,
                pickup_time TEXT NOT NULL
            )
        """)

        previous = connection.execute(
            """
            SELECT booking_id, location_id, pickup_date, pickup_time
            FROM reservations WHERE request_id = ?
            """,
            (request_id,),
        ).fetchone()

        if previous is not None:
            if previous[1:] != slot:
                return {"error": "This request ID was already used for a different slot."}
            return {"booking_id": previous[0]}

        if not allow_new_booking:
            return {"error": "Check this store, date, and time before booking."}
        availability = check_pickup_slots(
            {"location_id": location, "date": day, "earliest": time}, now
        )
        if time not in availability.get("slots", []):
            return {"error": "That pickup slot is unavailable."}

        capacity = load_slot_capacity()
        already_booked = capacity["booked"].get(location, {}).get(day, {}).get(time, 0)
        new_bookings = connection.execute(
            """
            SELECT COUNT(*) FROM reservations
            WHERE location_id = ? AND pickup_date = ? AND pickup_time = ?
            """,
            slot,
        ).fetchone()[0]

        if already_booked + new_bookings >= capacity["capacity_per_slot"]:
            return {"error": "That pickup slot is full."}

        booking_id = uuid4().hex
        connection.execute(
            """
            INSERT INTO reservations
                (request_id, booking_id, location_id, pickup_date, pickup_time)
            VALUES (?, ?, ?, ?, ?)
            """,
            (request_id, booking_id, *slot),
        )
        return {"booking_id": booking_id}