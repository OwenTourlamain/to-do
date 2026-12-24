"""Scheduling rules, driven by data that other implementations can share."""

import json
from datetime import date, datetime, time
from pathlib import Path
from typing import Any
from zoneinfo import ZoneInfo

import pytest

from todo_server.ids import uuid7
from todo_server.models import Due, Trigger, TriggerKind
from todo_server.scheduling import (
    Interval,
    due_on,
    first_occurrence,
    is_overdue,
    is_stale,
    local_parts,
    next_due,
    split_rule,
)

CASES = json.loads((Path(__file__).parent / "fixtures" / "scheduling.json").read_text("utf-8"))


def cases(group: str) -> pytest.MarkDecorator:
    return pytest.mark.parametrize("case", CASES[group], ids=lambda case: case["name"])


def _time(text: str | None) -> time | None:
    return time.fromisoformat(text) if text else None


@cases("overdue")
def test_due_and_overdue(case: dict[str, Any]) -> None:
    tz = ZoneInfo(case["timezone"])
    day, at = date.fromisoformat(case["date"]), _time(case["time"])
    due = due_on(day, at, tz)
    assert due == Due(at=datetime.fromisoformat(case["due_at"]), all_day=at is None)
    assert local_parts(due, tz) == (day, at)
    assert is_overdue(due, datetime.fromisoformat(case["now"]), tz) is case["overdue"]


@cases("after_completion")
def test_next_due_after_completion(case: dict[str, Any]) -> None:
    config = {"interval": case["interval"]} | ({"time": case["time"]} if case["time"] else {})
    trigger = Trigger(
        id=uuid7(),
        kind=TriggerKind.AFTER_COMPLETION,
        config=config,
        timezone=case["timezone"],
    )
    due = next_due((trigger,), done_at=datetime.fromisoformat(case["done_at"]))
    all_day = case["time"] is None and "T" not in case["interval"]
    assert due == Due(at=datetime.fromisoformat(case["due_at"]), all_day=all_day)


@pytest.mark.parametrize("text", ["P1D", "P2W", "P12M", "P1Y", "PT6H"])
def test_intervals_round_trip(text: str) -> None:
    assert str(Interval.parse(text)) == text


@pytest.mark.parametrize(
    "text", ["", "P", "P0D", "P1000D", "P1M2D", "PT5M", "P-1D", "3 days", "P1H"]
)
def test_bad_intervals(text: str) -> None:
    with pytest.raises(ValueError, match="interval"):
        Interval.parse(text)


@cases("stale")
def test_habit_is_stale(case: dict[str, Any]) -> None:
    done, now = case["last_done_at"], datetime.fromisoformat(case["now"])
    last = datetime.fromisoformat(done) if done else None
    interval, tz = Interval.parse(case["interval"]), ZoneInfo(case["timezone"])
    assert is_stale(interval, last, now, tz) is case["stale"]


@cases("schedule")
def test_next_due_on_a_schedule(case: dict[str, Any]) -> None:
    all_day = "BYHOUR" not in case["rrule"]
    trigger = Trigger(
        id=uuid7(),
        kind=TriggerKind.SCHEDULE,
        config={"rrule": case["rrule"], "start": case["start"]},
        timezone=case["timezone"],
    )
    found = next_due(
        (trigger,),
        done_at=datetime.fromisoformat(case["done_at"]),
        due=Due(at=datetime.fromisoformat(case["due_at"]), all_day=all_day),
    )
    expected = case["next_due_at"]
    assert found == (
        Due(at=datetime.fromisoformat(expected), all_day=all_day) if expected else None
    )


@pytest.mark.parametrize(
    ("rule", "start", "expected"),
    [
        ("FREQ=DAILY", "2026-12-24", "2026-12-24T00:00Z"),
        ("FREQ=DAILY;BYHOUR=8", "2026-12-24", "2026-12-25T08:00Z"),  # 08:00 has gone
        ("FREQ=DAILY;BYHOUR=18", "2026-12-24", "2026-12-24T18:00Z"),
        ("FREQ=WEEKLY;INTERVAL=2;BYDAY=WE", "2026-12-02", "2026-12-30T00:00Z"),
        ("FREQ=WEEKLY;BYDAY=WE", "2027-02-01", "2027-02-03T00:00Z"),
    ],
)
def test_first_occurrence(rule: str, start: str, expected: str) -> None:
    now = datetime.fromisoformat("2026-12-24T15:00Z")
    due = first_occurrence(rule, date.fromisoformat(start), now, ZoneInfo("Europe/London"))
    assert due is not None and due.at == datetime.fromisoformat(expected)


@pytest.mark.parametrize(
    "rule",
    ["", "DAILY", "FREQ=HOURLY", "FREQ=DAILY;FREQ=DAILY", "FREQ=DAILY;BYSECOND=1", "BYDAY=MO"],
)
def test_unsupported_rules(rule: str) -> None:
    with pytest.raises(ValueError, match="repeat rule"):
        split_rule(rule)
