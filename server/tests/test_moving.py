"""Moving a task to another day, fixed dates, and important tasks."""

import re
from datetime import date, datetime, timedelta
from typing import Any
from zoneinfo import ZoneInfo

import pytest
from fastapi.testclient import TestClient
from pages import group, titles

from todo_server.clock import utc_now

TASKS = "/api/v1/tasks"
LONDON = ZoneInfo("Europe/London")


def _create(client: TestClient, **body: Any) -> dict[str, Any]:
    response = client.post(TASKS, json={"title": "Food shop"} | body)
    assert response.status_code == 201, response.text
    return response.json()


def _day(ahead: int) -> date:
    return utc_now().astimezone(LONDON).date() + timedelta(days=ahead)


def _move(client: TestClient, task: dict[str, Any], day: date | None) -> Any:
    body = {"day": str(day) if day else None}
    return client.post(f"{TASKS}/{task['id']}/move", json=body)


def _due(task: dict[str, Any]) -> datetime:
    return datetime.fromisoformat(task["next_due"]).astimezone(LONDON)


def test_a_one_off_keeps_its_time_and_can_lose_its_date(client: TestClient) -> None:
    task = _create(client, due_date="2026-07-01", due_time="09:30", show_days_before=3)
    moved = _move(client, task, date(2027, 1, 5)).json()
    assert _due(moved) == datetime(2027, 1, 5, 9, 30, tzinfo=LONDON)
    assert moved["show_days_before"] == 3
    cleared = _move(client, task, None).json()
    assert (cleared["next_due"], cleared["triggers"]) == (None, [])
    assert _due(_move(client, task, _day(1)).json()).date() == _day(1)


def test_a_repeating_task_moves_this_turn_only(client: TestClient) -> None:
    body = {"behaviour": "recurring", "repeat_rule": "FREQ=WEEKLY;BYDAY=TU"}
    task = _create(client, **body, due_date="2030-01-01", due_time="18:00")
    moved = _move(client, task, date(2030, 1, 4)).json()
    assert _due(moved) == datetime(2030, 1, 4, 18, 0, tzinfo=LONDON)
    assert moved["triggers"] == task["triggers"]
    done = client.post(f"{TASKS}/{task['id']}/complete").json()
    assert _due(done) == datetime(2030, 1, 8, 18, 0, tzinfo=LONDON)
    assert _move(client, task, None).status_code == 422


@pytest.mark.parametrize(
    "body",
    [
        {"due_date": "2026-07-01", "fixed_date": True},
        {"behaviour": "habit", "target_interval": "P1D"},
        {"behaviour": "someday"},
    ],
)
def test_what_cannot_be_moved(client: TestClient, body: dict[str, Any]) -> None:
    task = _create(client, **body)
    assert _move(client, task, _day(1)).status_code == 422
    client.post(f"{TASKS}/{task['id']}/complete")
    assert _move(client, task, _day(1)).status_code == 422


def test_done_tasks_and_silly_years_are_refused(client: TestClient) -> None:
    task = _create(client)
    assert _move(client, task, date(1, 1, 1)).status_code == 422
    client.post(f"{TASKS}/{task['id']}/complete")
    assert _move(client, task, _day(1)).status_code == 422


def test_moving_from_the_list_and_back(client: TestClient) -> None:
    task = _create(client, due_date=str(_day(-2)))
    html = client.get("/").text
    assert ">2 days late</span>" in html
    offered = re.findall(r'name="day" value="([^"]+)"', html)
    assert offered == [str(_day(ahead)) for ahead in range(1, 8)]

    form = {"day": offered[0], "was": str(_day(-2)), "date": ""}
    for _ in range(2):  # the second is a double click, which keeps the way back
        html = client.post(f"/tasks/{task['id']}/move", data=form).text
        assert "Moved: Food shop. Tomorrow" in html
    undo = {"day": str(_day(-2)), "undo": "1"}
    assert f'name="day" value="{_day(-2)}"' in html
    html = client.post(f"/tasks/{task['id']}/move", data=undo).text
    assert "Put back: Food shop" in html and ">2 days late</span>" in html


def test_undoing_the_first_date(client: TestClient) -> None:
    task = _create(client)
    client.post(f"/tasks/{task['id']}/move", data={"day": "", "date": str(_day(9)), "was": ""})
    assert _due(client.get(f"{TASKS}/{task['id']}").json()).date() == _day(9)
    client.post(f"/tasks/{task['id']}/move", data={"day": "", "undo": "1"})
    assert client.get(f"{TASKS}/{task['id']}").json()["next_due"] is None


def test_moving_needs_a_day(client: TestClient) -> None:
    task = _create(client)
    response = client.post(f"/tasks/{task['id']}/move", data={"date": ""})
    assert response.status_code == 422 and "Choose a date." in response.text


def test_a_fixed_date_offers_no_move(client: TestClient) -> None:
    _create(client, due_date=str(_day(0)), fixed_date=True)
    html = client.get("/").text
    assert "/move" not in html and "label--fixed" in html


def test_important_tasks_come_first(client: TestClient) -> None:
    _create(client, title="Shop", due_date=str(_day(0)))
    _create(client, title="Tax", due_date=str(_day(0)), important=True)
    _create(client, title="Far off", due_date=str(_day(60)), important=True)
    _create(client, title="Pills", behaviour="habit", target_interval="P1D", important=True)
    html = client.get("/").text
    assert titles(group(html, "important")) == ["Tax", "Pills"]
    assert titles(group(html, "today")) == ["Shop"]
    assert titles(group(html, "later")) == ["Far off"]


@pytest.mark.parametrize(
    "body", [{"fixed_date": True}, {"behaviour": "someday", "important": True}]
)
def test_bad_combinations_are_rejected(client: TestClient, body: dict[str, Any]) -> None:
    assert client.post(TASKS, json={"title": "x"} | body).status_code == 422


def test_the_form_sets_and_clears_them(client: TestClient) -> None:
    form = {"title": "Tax", "when": str(_day(0))}
    client.post("/tasks/new", data=form | {"important": "on", "fixed_date": "on"})
    [task] = client.get(TASKS).json()
    assert (task["important"], task["fixed_date"]) == (True, True)
    page = client.get(f"/tasks/{task['id']}/edit").text
    assert 'name="important" checked' in page and 'name="fixed_date" checked' in page
    client.post(f"/tasks/{task['id']}", data=form)
    [task] = client.get(TASKS).json()
    assert (task["important"], task["fixed_date"]) == (False, False)


def test_changing_kind_or_clearing_the_date_drops_them(client: TestClient) -> None:
    for change in ({"due_date": None}, {"behaviour": "someday"}):
        task = _create(client, due_date=str(_day(0)), fixed_date=True, important=True)
        changed = client.patch(f"{TASKS}/{task['id']}", json=change).json()
        assert changed["fixed_date"] is False
        assert changed["important"] is ("behaviour" not in change)


def test_theme(client: TestClient) -> None:
    assert "data-theme" not in client.get("/").text
    client.post("/settings/theme", data={"theme": "dark"})
    assert 'data-theme="dark"' in client.get("/").text
    client.post("/settings/theme", data={"theme": "<x>"})
    assert "data-theme" not in client.get("/").text
