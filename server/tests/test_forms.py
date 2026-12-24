"""The form for a new or changed task."""

import re
from datetime import timedelta
from typing import Any

import pytest
from fastapi.testclient import TestClient

from todo_server.clock import utc_now
from todo_server.web.forms import fill_task_form, read_task_form

TASKS = "/api/v1/tasks"
EVERY_2_DAYS = {"title": "x", "repeat_count": "2", "repeat_unit": "days"}


@pytest.mark.parametrize(
    ("form", "behaviour"),
    [
        ({"title": "x"}, "once"),
        ({"title": "x", "repeat_unit": "", "repeat_count": "2", "repeat_mode": "after"}, "once"),
        (EVERY_2_DAYS | {"repeat_mode": "after"}, "recurring"),
        (EVERY_2_DAYS | {"repeat_mode": "schedule"}, "recurring"),
        (EVERY_2_DAYS | {"repeat_mode": "routine"}, "habit"),
        ({"title": "x", "behaviour": "someday"}, "someday"),
    ],
)
def test_the_kind_follows_from_the_repeat(form: dict[str, str], behaviour: str) -> None:
    details = read_task_form(form, now=utc_now())
    assert details.behaviour == behaviour
    shown = fill_task_form(details)
    assert fill_task_form(read_task_form(shown, now=utc_now())) == shown


def test_changing_a_task_to_a_project_and_back(client: TestClient) -> None:
    body = {"title": "Shed", "due_date": "2030-01-01", "important": True, "notes": "Roof"}
    task = client.post(TASKS, json=body).json()
    url = f"/tasks/{task['id']}"
    page = client.get(f"{url}/edit").text
    # Enter presses the first button, so it must not be the one that changes the kind.
    first = re.search(r'<form class="task-form".*?(<button.*?>)', page, re.S)
    assert first and "behaviour" not in first[1]

    form = {"title": "Shed", "notes": "Roof", "when": "1 Jan 2030", "important": "on"}
    assert "<h1>Projects</h1>" in client.post(url, data=form | {"behaviour": "someday"}).text
    assert "Edit project" in client.get(f"{url}/edit").text
    client.post(url, data={"title": "Shed", "notes": "Roof", "behaviour": "once"})
    [task] = client.get(TASKS).json()
    assert (task["behaviour"], task["notes"], task["important"]) == ("once", "Roof", False)


def test_the_form_shows_the_next_dates(client: TestClient) -> None:
    def ask(**fields: Any) -> str:
        form = {"repeat_mode": "schedule", "repeat_count": "2", "repeat_unit": "weeks"} | fields
        return client.get("/tasks/repeats", params=form).text

    assert ask(when="Sat 5 Jan 2030", day_SA="on") == (
        "Sat 5 Jan 2030, Sat 19 Jan 2030, Sat 2 Feb 2030"
    )
    for nothing in ({"repeat_unit": ""}, {"repeat_mode": "after"}, {"repeat_count": "x"}):
        assert ask(**nothing) == ""
    assert ask(when="<b>") == "" and client.get("/tasks/repeats").text == ""


def test_edit_page_of_a_missing_task_goes_to_the_list(client: TestClient) -> None:
    page = client.get("/tasks/00000000-0000-0000-0000-000000000000/edit").text
    assert "<h1>To do</h1>" in page


def test_adding_from_the_timeline_goes_back_there(client: TestClient) -> None:
    assert 'name="back" value="timeline"' in client.get("/tasks/new?back=timeline").text
    form = {"title": "Vet", "when": "tomorrow", "back": "timeline"}
    page = client.post("/tasks/new", data=form).text
    assert "<h1>Timeline</h1>" in page and "Added: Vet" in page


def _days(html: str) -> dict[str, list[str]]:
    found = re.findall(r'<section class="day" data-day="(.*?)">(.*?)</section>', html, re.S)
    return {day: re.findall(r'class="title">(.*?)<', cards) for day, cards in found}


def test_the_week(client: TestClient) -> None:
    today = utc_now().date()
    for title, ahead in (("Late", -1), ("Soon", 2), ("Far", 9)):
        due = str(today + timedelta(days=ahead))
        client.post(TASKS, json={"title": title, "due_date": due})
    week = _days(client.get("/timeline").text)
    assert len(week) == 7 and week[str(today + timedelta(days=2))] == ["Soon"]
    assert ["Late"] not in week.values()

    html = client.get("/timeline", params={"from": str(today + timedelta(days=7))}).text
    assert _days(html)[str(today + timedelta(days=9))] == ["Far"]
    assert 'aria-label="Week before"' in html
    for odd in ("x", "2020-01-01", "9999-12-31"):
        assert str(today) in _days(client.get("/timeline", params={"from": odd}).text)


def test_the_compact_view(client: TestClient) -> None:
    assert _days(client.get("/").text) == {}
    assert 'value="compact" aria-pressed="true"' in (
        client.post("/settings/view", data={"view": "compact"}).text
    )
    html = client.get("/").text
    assert len(_days(html)) == 7 and 'data-view="compact"' in html
    client.post("/settings/view", data={"view": ""})
    assert _days(client.get("/").text) == {}
