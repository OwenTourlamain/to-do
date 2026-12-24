"""Habits: never due, but stale once their target interval has passed."""

from datetime import UTC, datetime, timedelta
from typing import Any
from uuid import UUID
from zoneinfo import ZoneInfo

import pytest
from fastapi.testclient import TestClient
from pages import group, titles

from todo_server.clock import utc_now
from todo_server.models import CompletionSource
from todo_server.services import tasks as service
from todo_server.web.views import describe_elapsed

TASKS = "/api/v1/tasks"


def _create(client: TestClient, **body: Any) -> dict[str, Any]:
    defaults = {"title": "Stretch", "behaviour": "habit", "target_interval": "P2D"}
    response = client.post(TASKS, json=defaults | body)
    assert response.status_code == 201, response.text
    return response.json()


def _do(client: TestClient, task: dict[str, Any], *, days_ago: int) -> None:
    with client.app.state.db.unit_of_work() as uow:
        [user] = uow.users.list()
        service.complete_task(
            uow,
            user,
            UUID(task["id"]),
            now=utc_now() - timedelta(days=days_ago),
            source=CompletionSource.WEB,
        )


def _get(client: TestClient, task: dict[str, Any]) -> dict[str, Any]:
    return client.get(f"{TASKS}/{task['id']}").json()


def test_doing_a_habit_keeps_it_open(client: TestClient) -> None:
    task = _create(client)
    assert (task["is_stale"], task["last_done_at"], task["next_due"]) == (True, None, None)
    _do(client, task, days_ago=3)
    assert _get(client, task)["is_stale"] is True
    done = client.post(f"{TASKS}/{task['id']}/complete").json()
    assert (done["status"], done["is_stale"]) == ("active", False)


def test_undo_goes_back_to_the_time_before(client: TestClient) -> None:
    task = _create(client)
    _do(client, task, days_ago=3)
    before = _get(client, task)["last_done_at"]
    client.post(f"{TASKS}/{task['id']}/complete")
    for expected in (before, None):
        entry = client.get(f"{TASKS}/{task['id']}/completions").json()[0]
        url = f"{TASKS}/{task['id']}/completions/{entry['id']}/undo"
        assert client.post(url).json()["last_done_at"] == expected


@pytest.mark.parametrize(
    "body",
    [
        {"behaviour": "habit"},
        {"behaviour": "habit", "target_interval": "P2D", "due_date": "2026-07-01"},
        {"behaviour": "habit", "target_interval": "P2D", "repeat_after": "P1D"},
        {"behaviour": "once", "target_interval": "P2D"},
    ],
)
def test_bad_habits_are_rejected(client: TestClient, body: dict[str, Any]) -> None:
    assert client.post(TASKS, json={"title": "x"} | body).status_code == 422


def test_changing_kind_drops_what_no_longer_applies(client: TestClient) -> None:
    task = client.post(TASKS, json={"title": "x", "due_date": "2026-07-01"}).json()
    url = f"{TASKS}/{task['id']}"
    habit = client.patch(url, json={"behaviour": "habit", "target_interval": "P1W"}).json()
    assert (habit["next_due"], habit["triggers"], habit["target_interval"]) == (None, [], "P1W")
    assert client.patch(url, json={"behaviour": "once"}).json()["target_interval"] is None


def test_pages(client: TestClient) -> None:
    form = {
        "title": "Stretch",
        "repeat_mode": "routine",
        "repeat_count": "1",
        "repeat_unit": "days",
        "when": "2026-07-01",  # hidden for a habit, so ignored
    }
    assert ">Not done yet</span>" in client.post("/tasks/new", data=form).text
    assert "<h2>Routines</h2>" in client.get("/").text
    [task] = client.get(TASKS).json()
    _do(client, task, days_ago=2)
    html = client.get("/").text
    assert titles(group(html, "routines-stale")) == ["Stretch"] and ">2 days ago</span>" in html
    for _ in range(2):  # the second is a double click
        html = client.post(f"/tasks/{task['id']}/complete").text
    assert ">Just now</span>" in html and titles(group(html, "routines")) == ["Stretch"]
    assert len(client.get(f"{TASKS}/{task['id']}/completions").json()) == 2


def test_stale_habits_come_first(client: TestClient) -> None:
    for title, days_ago in (("fresh", 0), ("stale", 5), ("staler", 9)):
        _do(client, _create(client, title=title), days_ago=days_ago)
    html = client.get("/").text
    assert html.index(">staler<") < html.index(">stale<") < html.index(">fresh<")


@pytest.mark.parametrize(
    ("elapsed", "in_hours", "words"),
    [
        (timedelta(seconds=59), True, "Just now"),
        (timedelta(minutes=1), True, "1 minute ago"),
        (timedelta(minutes=59), False, "59 minutes ago"),
        (timedelta(hours=1), True, "1 hour ago"),
        (timedelta(hours=19, minutes=50), True, "19 hours ago"),
        (timedelta(hours=26), True, "26 hours ago"),
        (timedelta(hours=16), False, "Yesterday"),
        (timedelta(hours=48), True, "2 days ago"),
        (timedelta(hours=51), True, "2 days 3 hours ago"),
        (timedelta(hours=51), False, "2 days ago"),
        (timedelta(hours=65), False, "3 days ago"),  # done late at night, so three dates back
        (timedelta(seconds=-5), True, "Just now"),
    ],
)
def test_describe_elapsed(elapsed: timedelta, in_hours: bool, words: str) -> None:
    now = datetime(2026, 12, 24, 15, 0, tzinfo=UTC)
    tz = ZoneInfo("Europe/London")
    assert describe_elapsed(now - elapsed, now, tz, in_hours=in_hours) == words
