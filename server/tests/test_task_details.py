"""Notes, due dates and editing, through the API and the web pages."""

from datetime import UTC, datetime
from typing import Any
from zoneinfo import ZoneInfo

import pytest
from alembic import command
from fastapi.testclient import TestClient
from sqlalchemy import text

from todo_server.db import Database
from todo_server.db.engine import build_engine  # test-only peek below the facade
from todo_server.db.migrate import alembic_config
from todo_server.models import Due
from todo_server.web.views import describe_due

TASKS = "/api/v1/tasks"


def _create(client: TestClient, **body: Any) -> dict[str, Any]:
    response = client.post(TASKS, json={"title": "Post letter"} | body)
    assert response.status_code == 201, response.text
    return response.json()


def _patch(client: TestClient, task: dict[str, Any], **body: Any) -> dict[str, Any]:
    response = client.patch(f"{TASKS}/{task['id']}", json=body)
    assert response.status_code == 200, response.text
    return response.json()


# --- API -------------------------------------------------------------------------


def test_create_with_details(client: TestClient) -> None:
    task = _create(client, notes=" By the door\r\n", due_date="2026-07-01", due_time="09:00")
    assert task["notes"] == "By the door"
    assert (task["next_due"], task["next_due_all_day"]) == ("2026-07-01T08:00:00Z", False)


def test_edit_changes_only_what_is_sent(client: TestClient) -> None:
    task = _create(client, notes="n", due_date="2026-07-01", due_time="09:00")
    edited = _patch(client, task, title="New")
    assert edited == task | {"title": "New", "updated_at": edited["updated_at"]}
    assert _patch(client, task, due_time=None)["next_due_all_day"] is True
    cleared = _patch(client, task, due_date=None, notes=None)
    assert (cleared["next_due"], cleared["notes"]) == (None, None)


def test_saving_unchanged_details_changes_nothing(client: TestClient) -> None:
    task = _create(client, due_date="2026-07-01")
    assert _patch(client, task, title="Post letter", due_date="2026-07-01") == task


@pytest.mark.parametrize(
    "body",
    [
        {"title": ""},
        {"title": None},
        {"notes": "x" * 20_001},
        {"due_time": "09:00"},
        {"due_date": "0001-01-01"},
        {"due_date": "2026-07-01", "due_time": "09:00Z"},
        {"status": "done"},
    ],
)
def test_bad_edits_are_rejected(client: TestClient, body: dict[str, Any]) -> None:
    task = _create(client)
    assert client.patch(f"{TASKS}/{task['id']}", json=body).status_code == 422
    assert client.get(f"{TASKS}/{task['id']}").json() == task


def test_only_your_own_tasks_can_be_edited(client: TestClient) -> None:
    task = _create(client)
    client.post("/users", data={"name": "Sam"})
    with client.app.state.db.unit_of_work() as uow:
        sam = str(uow.users.list()[1].id)
    client.post("/users/current", data={"user_id": sam})
    assert client.patch(f"{TASKS}/{task['id']}", json={"title": "x"}).status_code == 404
    assert "<h1>Tasks</h1>" in client.get(f"/tasks/{task['id']}").text
    client.post(f"/tasks/{task['id']}", data={"title": "x"})
    with client.app.state.db.unit_of_work() as uow:
        assert [t.title for t in uow.tasks.list()] == ["Post letter"]


# --- web -------------------------------------------------------------------------


def test_add_and_edit_through_the_pages(client: TestClient) -> None:
    form = {"title": "Bins", "notes": "a <b>\nc", "due_date": "2020-01-02", "due_time": "07:30"}
    html = client.post("/tasks/new", data=form).text
    assert "Overdue: Thu 2 Jan 2020, 07:30" in html
    [task] = client.get(TASKS).json()

    html = client.get(f"/tasks/{task['id']}").text
    assert 'value="2020-01-02"' in html and 'value="07:30"' in html
    assert "a &lt;b&gt;\nc</textarea>" in html

    client.post(f"/tasks/{task['id']}", data=form | {"title": "Black bins", "due_time": ""})
    [task] = client.get(TASKS).json()
    assert (task["title"], task["next_due_all_day"]) == ("Black bins", True)


def test_quick_add_takes_a_date(client: TestClient) -> None:
    client.post("/tasks", data={"title": "Bins", "due_date": "2026-07-01"})
    assert client.get(TASKS).json()[0]["next_due"] == "2026-06-30T23:00:00Z"


@pytest.mark.parametrize("bad", [{"due_date": "soon"}, {"due_time": "09:00"}, {"title": " "}])
def test_rejected_form_is_explained_and_kept(client: TestClient, bad: dict[str, str]) -> None:
    task = _create(client)
    form = {"title": "Kept", "notes": "Kept too"} | bad
    for url in ("/tasks/new", f"/tasks/{task['id']}"):
        response = client.post(url, data=form)
        assert response.status_code == 422
        assert 'role="alert"' in response.text and "Kept too" in response.text
    assert client.get(TASKS).json() == [task]


@pytest.mark.parametrize(
    ("at", "all_day", "words"),
    [
        ("2026-12-24T00:00Z", True, "Today"),
        ("2026-12-25T09:05Z", False, "Tomorrow, 09:05"),
        ("2026-12-23T00:00Z", True, "Yesterday"),
        ("2026-12-28T00:00Z", True, "Mon 28 Dec"),
        ("2027-01-02T00:00Z", True, "Sat 2 Jan 2027"),
    ],
)
def test_describe_due(at: str, all_day: bool, words: str) -> None:
    now = datetime(2026, 12, 24, 15, 0, tzinfo=UTC)
    due = Due(at=datetime.fromisoformat(at), all_day=all_day)
    assert describe_due(due, now, ZoneInfo("Europe/London")) == words


# --- migration -------------------------------------------------------------------


def test_existing_tasks_survive_the_migrations(database_url: str) -> None:
    """A database from before due dates keeps its tasks and history."""
    command.upgrade(alembic_config(database_url), "0001")
    engine = build_engine(database_url)
    at = "2026-12-24 12:00:00.000000"
    with engine.begin() as connection:
        for statement in (
            f"INSERT INTO users VALUES ('{'1' * 32}', 'Owner', 'admin', 'Europe/London',"
            f" '{at}', '{at}', NULL)",
            f"INSERT INTO tasks VALUES ('{'2' * 32}', 'Old', 'Note', 'once', 'done',"
            f" '{'1' * 32}', '{at}', '{at}', NULL)",
            f"INSERT INTO task_state VALUES ('{'2' * 32}', NULL, '{at}')",
            f"INSERT INTO completions VALUES ('{'3' * 32}', '{'2' * 32}', '{'1' * 32}', 'done',"
            f" 'web', '{at}', NULL)",
        ):
            connection.execute(text(statement))
    engine.dispose()

    database = Database(database_url)
    database.migrate()
    with database.unit_of_work() as uow:
        [task] = uow.tasks.list()
        [entry] = uow.completions.list_for_task(task.id)
    database.close()
    assert (task.title, task.notes, task.status, task.due) == ("Old", "Note", "done", None)
    assert entry.at == task.last_done_at == datetime(2026, 12, 24, 12, tzinfo=UTC)
