"""Showing a task in the main list some days before it's due."""

from datetime import timedelta
from typing import Any
from zoneinfo import ZoneInfo

import pytest
from fastapi.testclient import TestClient

from todo_server.clock import utc_now

TASKS = "/api/v1/tasks"


def _day(days: int) -> str:
    return str((utc_now().astimezone(ZoneInfo("Europe/London")) + timedelta(days=days)).date())


def _create(client: TestClient, **body: Any) -> dict[str, Any]:
    response = client.post(TASKS, json={"title": "Pay bills"} | body)
    assert response.status_code == 201, response.text
    return response.json()


def _open(client: TestClient) -> str:
    return client.get("/").text.split('id="open-tasks"')[1].split("</ul>")[0]


@pytest.mark.parametrize(("due_in", "early"), [(4, True), (5, True), (6, False)])
def test_shown_from_that_many_days_before(client: TestClient, due_in: int, early: bool) -> None:
    _create(client, due_date=_day(due_in), show_days_before=5)
    assert ("Pay bills" in _open(client)) is early
    assert (f"Due in {due_in} days, " in _open(client)) is early
    assert "Overdue" not in _open(client)


def test_a_repeating_task_goes_back_to_later_once_done(client: TestClient) -> None:
    rule = "FREQ=WEEKLY;INTERVAL=4"
    body = {"behaviour": "recurring", "repeat_rule": rule, "due_date": _day(2)}
    task = _create(client, **body, show_days_before=5)
    assert "Pay bills" in _open(client)
    done = client.post(f"{TASKS}/{task['id']}/complete").json()
    assert done["show_days_before"] == 5
    assert "Pay bills" not in _open(client)


def test_changing_it_leaves_an_overdue_turn_alone(client: TestClient) -> None:
    task = _create(client, behaviour="recurring", repeat_after="P1M", due_date="2020-01-28")
    response = client.patch(f"{TASKS}/{task['id']}", json={"show_days_before": 3})
    assert response.json()["next_due"] == task["next_due"]
    assert response.json()["triggers"] == task["triggers"]


@pytest.mark.parametrize(
    "body",
    [
        {"show_days_before": 3},
        {"show_days_before": 0, "due_date": "2030-01-01"},
        {"show_days_before": 366, "due_date": "2030-01-01"},
        {"show_days_before": 3, "behaviour": "someday"},
    ],
)
def test_bad_values_are_rejected(client: TestClient, body: dict[str, Any]) -> None:
    assert client.post(TASKS, json={"title": "x"} | body).status_code == 422


def test_clearing_the_date_or_changing_kind_drops_it(client: TestClient) -> None:
    for change in ({"due_date": None}, {"behaviour": "someday"}):
        task = _create(client, due_date=_day(9), show_days_before=3)
        response = client.patch(f"{TASKS}/{task['id']}", json=change)
        assert response.json()["show_days_before"] is None


def test_the_form(client: TestClient) -> None:
    form = {"title": "Pay bills", "due_date": _day(3), "show_days_before": "5"}
    client.post("/tasks/new", data=form)
    [task] = client.get(TASKS).json()
    assert task["show_days_before"] == 5
    assert 'name="show_days_before" value="5"' in client.get(f"/tasks/{task['id']}").text
    client.post(f"/tasks/{task['id']}", data=form | {"show_days_before": ""})
    assert client.get(TASKS).json()[0]["show_days_before"] is None
    assert client.post("/tasks/new", data=form | {"show_days_before": "x"}).status_code == 422
