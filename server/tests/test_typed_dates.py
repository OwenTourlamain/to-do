"""Dates in words, and typing them into the task form."""

import json
from datetime import date, datetime, time, timedelta
from pathlib import Path
from typing import Any
from zoneinfo import ZoneInfo

import pytest
from fastapi.testclient import TestClient

from todo_server.clock import utc_now
from todo_server.typed_dates import read_typed_date, write_typed_date

CASES = json.loads((Path(__file__).parent / "fixtures" / "typed_dates.json").read_text())
LONDON = ZoneInfo(CASES["timezone"])
NOW = datetime.fromisoformat(CASES["now"]).replace(tzinfo=LONDON)
TASKS = "/api/v1/tasks"


@pytest.mark.parametrize("case", CASES["read"], ids=lambda case: case["text"])
def test_read(case: dict[str, Any]) -> None:
    at = time.fromisoformat(case["time"]) if case["time"] else None
    assert read_typed_date(case["text"], NOW) == (date.fromisoformat(case["date"]), at)


@pytest.mark.parametrize("text", CASES["unclear"])
def test_unclear(text: str) -> None:
    with pytest.raises(ValueError):
        read_typed_date(text, NOW)


def test_what_is_written_reads_back_the_same() -> None:
    for days in range(-800, 800, 7):
        day = NOW.date() + timedelta(days=days)
        for at in (None, time(0, 5), time(16, 30)):
            assert read_typed_date(write_typed_date(day, at), NOW) == (day, at)


def test_hours_are_real_hours_when_the_clocks_change() -> None:
    before = datetime(2027, 3, 28, 0, 30, tzinfo=LONDON)
    assert read_typed_date("in 2 hours", before) == (date(2027, 3, 28), time(3, 30))


def test_adding_and_editing_with_words(client: TestClient) -> None:
    tomorrow = utc_now().astimezone(LONDON).date() + timedelta(days=1)
    html = client.post("/tasks/new", data={"title": "Vet", "when": "tomorrow 4pm"}).text
    assert "Added: Vet. Tomorrow, 16:00" in html
    [task] = client.get(TASKS).json()
    shown = write_typed_date(tomorrow, time(16))
    assert f'name="when" value="{shown}"' in client.get(f"/tasks/{task['id']}/edit").text
    client.post(f"/tasks/{task['id']}", data={"title": "Vet", "when": shown})
    assert client.get(TASKS).json()[0]["next_due"] == task["next_due"]


def test_the_form_says_what_it_understood(client: TestClient) -> None:
    def ask(text: str) -> str:
        return client.get("/tasks/when", params={"when": text}).text

    assert ask("28 Dec 2030 4pm") == "Sat 28 Dec 2030, 16:00"
    assert ask("<b>") == ask("") == ""
