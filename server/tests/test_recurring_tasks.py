"""Tasks that repeat after they are done: completing, skipping, undoing and history."""

from datetime import timedelta
from typing import Any

import pytest
from fastapi.testclient import TestClient
from pages import group, titles

from todo_server.clock import utc_now

TASKS = "/api/v1/tasks"


def _create(client: TestClient, **body: Any) -> dict[str, Any]:
    defaults = {"title": "Water plants", "behaviour": "recurring", "repeat_after": "PT48H"}
    response = client.post(TASKS, json=defaults | body)
    assert response.status_code == 201, response.text
    return response.json()


def _get(client: TestClient, task: dict[str, Any]) -> dict[str, Any]:
    return client.get(f"{TASKS}/{task['id']}").json()


def _history(client: TestClient, task: dict[str, Any]) -> list[dict[str, Any]]:
    return client.get(f"{TASKS}/{task['id']}/completions").json()


def _due_token(client: TestClient, task: dict[str, Any]) -> str:
    html = client.get(f"/tasks/{task['id']}").text
    return html.split('name="due" value="')[1].split('"')[0]


def test_first_due_today_unless_a_date_is_given(client: TestClient) -> None:
    assert _create(client)["next_due_all_day"] is True
    assert _create(client, due_date="2026-07-01")["next_due"] == "2026-06-30T23:00:00Z"


@pytest.mark.parametrize(("action", "kind"), [("complete", "done"), ("skip", "skipped")])
def test_done_or_skipped_moves_on_and_can_be_undone(
    client: TestClient, action: str, kind: str
) -> None:
    task = _create(client, due_date="2020-01-01")
    moved = client.post(f"{TASKS}/{task['id']}/{action}", json={"note": " Rained "}).json()
    assert moved["status"] == "active"
    expected = (utc_now() + timedelta(hours=48)).strftime("%Y-%m-%dT%H")
    assert moved["next_due"].startswith(expected)

    [entry] = _history(client, task)
    assert (entry["kind"], entry["note"], entry["source"]) == (kind, "Rained", "api")

    undo = f"{TASKS}/{task['id']}/completions/{entry['id']}/undo"
    undone = client.post(undo).json()
    assert undone["next_due"] == task["next_due"]
    assert undone["next_due_all_day"] is True
    assert _history(client, task) == []
    assert client.post(undo).status_code == 422


def test_only_the_latest_entry_can_be_undone(client: TestClient) -> None:
    task = _create(client)
    for _ in range(2):
        client.post(f"{TASKS}/{task['id']}/complete")
    older = _history(client, task)[1]
    response = client.post(f"{TASKS}/{task['id']}/completions/{older['id']}/undo")
    assert response.status_code == 422
    assert len(_history(client, task)) == 2


def test_undoing_a_one_off_reopens_it(client: TestClient) -> None:
    task = client.post(TASKS, json={"title": "Post letter"}).json()
    client.post(f"{TASKS}/{task['id']}/complete")
    [entry] = _history(client, task)
    response = client.post(f"{TASKS}/{task['id']}/completions/{entry['id']}/undo")
    assert response.json()["status"] == "active"


def test_one_offs_cannot_be_skipped(client: TestClient) -> None:
    task = client.post(TASKS, json={"title": "Post letter"}).json()
    assert client.post(f"{TASKS}/{task['id']}/skip").status_code == 422
    assert client.post(f"/tasks/{task['id']}/skip").status_code == 422


@pytest.mark.parametrize(
    "body",
    [
        {"behaviour": "recurring"},
        {"behaviour": "recurring", "repeat_after": "P0D"},
        {"behaviour": "once", "repeat_after": "P1D"},
    ],
)
def test_bad_repeats_are_rejected(client: TestClient, body: dict[str, Any]) -> None:
    assert client.post(TASKS, json={"title": "x"} | body).status_code == 422


def test_editing(client: TestClient) -> None:
    task = _create(client, repeat_after="P3D", due_date="2026-07-01", due_time="09:00")
    url = f"{TASKS}/{task['id']}"
    assert client.patch(url, json={"repeat_after": "P5D"}).json()["next_due"] == task["next_due"]
    assert _get(client, task)["triggers"][0]["config"] == {"interval": "P5D", "time": "09:00"}

    once = client.patch(url, json={"behaviour": "once"}).json()
    assert (once["behaviour"], once["next_due"]) == ("once", task["next_due"])
    assert [t["kind"] for t in once["triggers"]] == ["at"]


def test_a_task_due_after_so_many_hours_can_be_saved_unchanged(client: TestClient) -> None:
    task = _create(client)
    moved = client.post(f"{TASKS}/{task['id']}/complete").json()
    assert client.patch(f"{TASKS}/{task['id']}", json={"title": task["title"]}).json() == moved


# --- web -------------------------------------------------------------------------


def test_pages(client: TestClient) -> None:
    form = {
        "title": "Water plants",
        "behaviour": "recurring",
        "repeat_count": "3",
        "repeat_unit": "days",
        "due_date": "2020-01-02",
    }
    html = client.post("/tasks/new", data=form).text
    assert "Overdue: Thu 2 Jan 2020</span>, repeats 3 days after it&#39;s done" in html
    [task] = client.get(TASKS).json()

    token = _due_token(client, task)
    for _ in range(2):  # the second is a double click
        html = client.post(f"/tasks/{task['id']}/complete", data={"due": token}).text
    assert titles(group(html, "later")) == ["Water plants"]
    [entry] = _history(client, task)

    page = client.get(f"/tasks/{task['id']}").text
    assert "<strong>Done</strong>" in page
    page = client.post(f"/tasks/{task['id']}/completions/{entry['id']}/undo").text
    assert "<h2>History</h2>" not in page
    assert _due_token(client, task) == token

    client.post(f"/tasks/{task['id']}/skip", data={"due": token, "note": "Away"})
    assert [e["kind"] for e in _history(client, task)] == ["skipped"]


@pytest.mark.parametrize("count", ["", "0", "1000", "x"])
def test_bad_interval_on_the_form_is_explained(client: TestClient, count: str) -> None:
    form = {"title": "x", "behaviour": "recurring", "repeat_count": count, "repeat_unit": "days"}
    response = client.post("/tasks/new", data=form)
    assert response.status_code == 422
    assert "Choose how often" in response.text
