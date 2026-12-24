"""Saying that something was done earlier than now."""

from datetime import datetime, timedelta
from typing import Any
from zoneinfo import ZoneInfo

import pytest
from fastapi.testclient import TestClient

from todo_server.clock import utc_now

TASKS = "/api/v1/tasks"
LONDON = ZoneInfo("Europe/London")


def _create(client: TestClient, **body: Any) -> dict[str, Any]:
    response = client.post(TASKS, json={"title": "Litter"} | body)
    assert response.status_code == 201, response.text
    return response.json()


def _habit(client: TestClient) -> dict[str, Any]:
    return _create(client, behaviour="habit", target_interval="PT24H")


def _done(client: TestClient, task: dict[str, Any], at: datetime | str) -> Any:
    text = at if isinstance(at, str) else at.isoformat()
    return client.post(f"{TASKS}/{task['id']}/complete", json={"done_at": text})


def _ago(**units: int) -> datetime:
    return utc_now().replace(microsecond=0) - timedelta(**units)


def test_a_habit_counts_from_when_it_was_done(client: TestClient) -> None:
    task, then = _habit(client), _ago(hours=25)
    done = _done(client, task, then).json()
    assert datetime.fromisoformat(done["last_done_at"]) == then
    assert done["is_stale"] is True
    [entry] = client.get(f"{TASKS}/{task['id']}/completions").json()
    assert datetime.fromisoformat(entry["at"]) == then


def test_repeats_count_from_when_it_was_done(client: TestClient) -> None:
    after = _create(client, behaviour="recurring", repeat_after="PT48H")
    then = _ago(hours=5)
    due = datetime.fromisoformat(_done(client, after, then).json()["next_due"])
    assert due == (then + timedelta(hours=48)).replace(second=0)

    today = utc_now().astimezone(LONDON).date()
    daily = _create(client, behaviour="recurring", repeat_rule="FREQ=DAILY", due_date=str(today))
    midday = datetime.combine(today, datetime.min.time(), LONDON) - timedelta(hours=12)
    # Done yesterday, ahead of today's turn: that turn is the one it was for.
    due = datetime.fromisoformat(_done(client, daily, midday).json()["next_due"])
    assert due.astimezone(LONDON).date() == today + timedelta(days=1)


@pytest.mark.parametrize("hours", [-1, 3, 30])
def test_must_be_past_and_after_the_latest_entry(client: TestClient, hours: int) -> None:
    task = _habit(client)
    assert _done(client, task, _ago(hours=3)).status_code == 200
    assert _done(client, task, _ago(hours=hours) - timedelta(seconds=1)).status_code == 422
    assert len(client.get(f"{TASKS}/{task['id']}/completions").json()) == 1


def test_api_times_need_a_timezone(client: TestClient) -> None:
    assert _done(client, _habit(client), "2026-01-01T09:00:00").status_code == 422


def test_the_page_takes_local_time(client: TestClient) -> None:
    task = _habit(client)
    url = f"/tasks/{task['id']}/complete"
    form = {"done_at": "2026-07-01T09:30", "note": "Kept"}
    for _ in range(2):  # the second is a double click
        assert client.post(url, data=form).status_code == 200
    [entry] = client.get(f"{TASKS}/{task['id']}/completions").json()
    assert entry["at"] == "2026-07-01T08:30:00Z"

    for bad in ("2099-01-01T09:00", "2026-06-01T09:00", "soon"):
        response = client.post(url, data=form | {"done_at": bad})
        assert response.status_code == 422
        assert 'role="alert"' in response.text and f'value="{bad}"' in response.text
        assert 'value="Kept"' in response.text


def test_an_empty_time_means_now(client: TestClient) -> None:
    task = _habit(client)
    assert ">Just now<" in client.post(f"/tasks/{task['id']}/complete", data={"done_at": ""}).text
