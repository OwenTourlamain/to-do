"""Scheduling rules, driven by data that other implementations can share."""

import json
from datetime import date, datetime, time
from pathlib import Path
from typing import Any
from zoneinfo import ZoneInfo

import pytest

from todo_server.models import Due
from todo_server.scheduling import due_on, is_overdue, local_parts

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
