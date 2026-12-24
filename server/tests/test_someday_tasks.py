"""Long-term projects with a progress log, and putting any task on hold."""

import re
from datetime import timedelta
from typing import Any
from uuid import UUID

import pytest
from fastapi.testclient import TestClient
from pages import open_tasks

from todo_server.clock import utc_now
from todo_server.models import TaskStatus
from todo_server.services import tasks as service

TASKS = "/api/v1/tasks"


def _create(client: TestClient, **body: Any) -> dict[str, Any]:
    response = client.post(TASKS, json={"title": "Shelving", "behaviour": "someday"} | body)
    assert response.status_code == 201, response.text
    return response.json()


def _post(client: TestClient, task: dict[str, Any], action: str, **body: Any) -> dict[str, Any]:
    response = client.post(f"{TASKS}/{task['id']}/{action}", json=body)
    assert response.status_code == 200, response.text
    return response.json()


def _day(days: int) -> str:
    return (utc_now() + timedelta(days=days)).date().isoformat()


def _kinds(client: TestClient, task: dict[str, Any]) -> list[str]:
    return [e["kind"] for e in client.get(f"{TASKS}/{task['id']}/completions").json()]


def test_progress_keeps_a_project_open_until_it_is_finished(client: TestClient) -> None:
    task = _create(client)
    assert _post(client, task, "progress", note="Cut wood")["status"] == "active"
    assert _post(client, task, "complete", note="Up at last")["status"] == "done"
    assert _kinds(client, task) == ["done", "progress"]
    response = client.post(f"{TASKS}/{task['id']}/progress", json={"note": "More"})
    assert response.status_code == 422


def test_progress_needs_a_project_and_a_note(client: TestClient) -> None:
    for task, note in ((_create(client), " "), (_create(client, behaviour="once"), "x")):
        response = client.post(f"{TASKS}/{task['id']}/progress", json={"note": note})
        assert response.status_code == 422


def test_projects_have_no_due_date(client: TestClient) -> None:
    body = {"title": "x", "behaviour": "someday", "due_date": "2026-07-01"}
    assert client.post(TASKS, json=body).status_code == 422


def test_wait_and_resume(client: TestClient) -> None:
    task = _create(client)
    waiting = _post(client, task, "wait", reason=" Brackets ")
    assert (waiting["status"], waiting["waiting"]) == (
        "waiting",
        {"reason": "Brackets", "until": None},
    )
    resumed = _post(client, task, "resume")
    assert (resumed["status"], resumed["waiting"]) == ("active", None)
    assert _post(client, task, "resume") == resumed


def test_undoing_progress_leaves_a_project_waiting(client: TestClient) -> None:
    task = _create(client)
    _post(client, task, "progress", note="Oops")
    _post(client, task, "wait", reason="Brackets")
    [entry] = client.get(f"{TASKS}/{task['id']}/completions").json()
    undone = _post(client, task, f"completions/{entry['id']}/undo")
    assert (undone["status"], undone["waiting"]["reason"]) == ("waiting", "Brackets")


@pytest.mark.parametrize("read", ["list", "get"])
def test_a_waiting_task_wakes_when_its_day_comes(client: TestClient, read: str) -> None:
    task = _create(client, behaviour="once", due_date="2020-01-01")
    _post(client, task, "wait", until=_day(3))
    task_id = UUID(task["id"])
    for days, status in ((1, TaskStatus.WAITING), (4, TaskStatus.ACTIVE)):
        now = utc_now() + timedelta(days=days)
        with client.app.state.db.unit_of_work() as uow:
            [user] = uow.users.list()
            if read == "list":
                [found] = service.list_tasks(uow, user, now=now)
            else:
                found = service.get_task(uow, user, task_id, now=now)
        assert (found.status, found.waiting is None) == (status, status is TaskStatus.ACTIVE)
        assert found.next_due is not None
    with client.app.state.db.unit_of_work() as uow:
        assert uow.tasks.get(task_id).status is TaskStatus.ACTIVE  # saved, not just shown


def test_cannot_wait_for_today_or_when_done(client: TestClient) -> None:
    task = _create(client)
    url = f"{TASKS}/{task['id']}/wait"
    assert client.post(url, json={"until": _day(-1)}).status_code == 422
    _post(client, task, "complete")
    assert client.post(url, json={}).status_code == 422


def test_doing_a_waiting_recurring_task_makes_it_active(client: TestClient) -> None:
    task = _create(client, behaviour="recurring", repeat_after="P1W")
    _post(client, task, "wait", reason="Delivery")
    done = _post(client, task, "complete")
    assert (done["status"], done["waiting"]) == ("active", None)


def _bank(client: TestClient) -> list[str]:
    """The projects on offer, in order."""
    html = client.get("/projects").text.split('id="projects"')[1].split("</ul>")[0]
    return re.findall(r'<a class="title"[^>]*>(.*?)</a>', html)


def test_the_bank_offers_open_projects_last_worked_on_first(client: TestClient) -> None:
    tasks = {name: _create(client, title=name) for name in ("a", "b", "c", "new", "held", "done")}
    for name in ("b", "c", "a"):
        _post(client, tasks[name], "progress", note=f"Worked on {name}")
    _post(client, tasks["held"], "wait")
    _post(client, tasks["done"], "complete")
    _create(client, title="not a project", behaviour="once")
    assert _bank(client) == ["a", "c", "b", "new"]
    html = client.get("/projects").text
    assert "On hold (1)" in html and "Finished (1)" in html and "Not started yet" in html


def test_next_step(client: TestClient) -> None:
    task = _create(client, next_step=" Buy  wood ")
    assert task["next_step"] == "Buy wood"
    assert _post(client, task, "progress", note="Hm")["next_step"] == "Buy wood"
    assert _post(client, task, "progress", note="Got it", next_step="Cut")["next_step"] == "Cut"
    assert "<strong>Next:</strong> Cut" in client.get("/projects").text
    assert _post(client, task, "progress", note="Cut", next_step="")["next_step"] is None

    url = f"/tasks/{task['id']}"
    client.post(f"{url}/progress", data={"note": "x", "next_step": "Sand"})
    page = client.post(f"{url}/progress", data={"note": "", "next_step": "Kept"}).text
    assert 'name="next_step" value="Kept"' in page
    page = client.post(url, data={"title": "S", "behaviour": "someday", "next_step": "Oil"}).text
    assert "<h1>Projects</h1>" in page and "Oil" in page
    once = client.patch(f"{TASKS}/{task['id']}", json={"behaviour": "once"}).json()
    assert once["next_step"] is None


def test_only_projects_have_a_next_step(client: TestClient) -> None:
    assert client.post(TASKS, json={"title": "x", "next_step": "y"}).status_code == 422


def test_add_a_project_starts_as_one(client: TestClient) -> None:
    page = client.get("/tasks/new?kind=someday").text
    assert 'name="behaviour" value="someday"' in page and "New project" in page
    assert 'name="when"' not in page and 'name="next_step"' in page


def test_pages(client: TestClient) -> None:
    client.post("/tasks/new", data={"title": "Shelving", "behaviour": "someday"})
    [task] = client.get(TASKS).json()
    url = f"/tasks/{task['id']}"
    assert "Cut wood" in client.post(f"{url}/progress", data={"note": "Cut wood"}).text
    page = client.get("/projects").text
    assert "Shelving" in page and "Cut wood" in page
    for project_page in ("/projects", url, "/tasks/new?kind=someday"):
        assert '<a href="/projects" aria-current="page">' in client.get(project_page).text
    assert '<a href="/" aria-current="page">' in client.get("/").text
    assert "Shelving" not in open_tasks(client.get("/").text)

    form = {"reason": "Brackets", "until": _day(30)}
    assert "Waiting: Brackets, until" in client.post(f"{url}/wait", data=form).text
    assert f'name="until" value="{_day(30)}"' in client.get(url).text
    assert _bank(client) == []
    assert "On hold (1)" in client.get("/projects").text
    assert "Shelving" not in open_tasks(client.get("/").text)
    assert "Stop waiting" not in client.post(f"{url}/resume").text

    for action, data in (("progress", {"note": ""}), ("wait", {"until": "2020-01-01"})):
        response = client.post(f"{url}/{action}", data=data)
        assert response.status_code == 422 and 'role="alert"' in response.text
