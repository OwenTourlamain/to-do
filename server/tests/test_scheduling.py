"""Scheduling rules, driven by data that other implementations can share."""

import json
from datetime import date, datetime, time
from pathlib import Path
from typing import Any
from zoneinfo import ZoneInfo

import pytest

from todo_server.ids import uuid7
from todo_server.models import Due, Trigger, TriggerKind
from todo_server.scheduling import Interval, due_on, is_overdue, is_stale, local_parts, next_due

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
