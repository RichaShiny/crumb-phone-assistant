from datetime import datetime
from concurrent.futures import ThreadPoolExecutor
from threading import Barrier
from crumb.tools import check_pickup_slots

from crumb.reservations import reserve_pickup


def test_retry_returns_the_original_booking(tmp_path):
    database = tmp_path / "reservations.sqlite3"
    request = {
        "request_id": "lee-order-1",
        "location_id": "lincoln-park",
        "date": "2026-11-03",
        "time": "17:15",
    }
    now = datetime.fromisoformat("2026-11-03T16:40:00-06:00")

    first = reserve_pickup(database, request, now)
    retry = reserve_pickup(database, request, now)

    assert first["booking_id"]
    assert retry["booking_id"] == first["booking_id"]

def test_two_callers_competing_for_last_spot(tmp_path):
    database = tmp_path / "reservations.sqlite3"
    now = datetime.fromisoformat("2026-11-03T10:00:00-08:00")
    start = Barrier(2)

    def book(request_id):
        request = {
            "request_id": request_id,
            "location_id": "pearl-district",
            "date": "2026-11-03",
            "time": "10:30",
        }
        start.wait(timeout=5)
        return reserve_pickup(database, request, now)

    with ThreadPoolExecutor(max_workers=2) as pool:
        results = list(pool.map(book, ["order-a", "order-b"]))

    assert sum("booking_id" in result for result in results) == 1
    assert sum(result.get("error") == "That pickup slot is full." for result in results) == 1

def test_availability_skips_a_slot_after_its_last_spot_is_booked(tmp_path):
    database = tmp_path / "reservations.sqlite3"
    now = datetime.fromisoformat("2026-11-03T10:00:00-08:00")
    request = {
        "request_id": "last-portland-spot",
        "location_id": "pearl-district",
        "date": "2026-11-03",
        "time": "10:30",
    }

    booking = reserve_pickup(database, request, now)
    assert "booking_id" in booking

    availability = check_pickup_slots(
        {"location_id": "pearl-district", "date": "2026-11-03", "earliest": "10:30"},
        now,
        database=database,
    )

    assert "10:30" not in availability["slots"]
    assert availability["slots"][0] == "10:45"