"""The demo's sample data: it covers every state whatever the day, and stays in its own place."""

import importlib.util
from datetime import UTC, datetime
from pathlib import Path

import pytest

from todo_server.config import load_settings
from todo_server.db import Database
from todo_server.models import Behaviour, CompletionKind, TaskStatus
from todo_server.scheduling import is_overdue
from todo_server.services import tasks as service

SCRIPT = Path(__file__).parent.parent / "scripts" / "demo.py"
_spec = importlib.util.spec_from_file_location("demo", SCRIPT)
demo = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(demo)


@pytest.mark.parametrize(
    "now",
    [
        datetime(2026, 12, 24, 15, 40, tzinfo=UTC),
        datetime(2028, 2, 29, 0, 1, tzinfo=UTC),
        datetime(2027, 3, 28, 1, 30, tzinfo=UTC),  # the clocks have just gone forward
        datetime(2027, 10, 31, 23, 59, tzinfo=UTC),
    ],
    ids=str,
)
def test_shows_every_state(tmp_path: Path, now: datetime) -> None:
    demo.reset(tmp_path, now)
    database = Database(f"sqlite:///{tmp_path / 'todo.db'}")
    with database.unit_of_work() as uow:
        users = uow.users.list()
        assert [user.name for user in users] == ["Nell", "Rafi", "Bea", "Gus"]
        nell, tz = users[0], service.user_timezone(users[0])
        assert service.list_tasks(uow, users[-1], now=now) == []

        tasks = service.list_tasks(uow, nell, now=now)
        for behaviour in Behaviour:
            statuses = {task.status for task in tasks if task.behaviour is behaviour}
            assert {TaskStatus.ACTIVE, TaskStatus.WAITING} <= statuses
        dues = [(task, task.due) for task in tasks if task.due and task.status is TaskStatus.ACTIVE]
        for behaviour in (Behaviour.ONCE, Behaviour.RECURRING):
            overdue = {is_overdue(due, now, tz) for t, due in dues if t.behaviour is behaviour}
            assert overdue == {True, False}
        routines = [
            task
            for task in tasks
            if task.behaviour is Behaviour.HABIT and task.status is TaskStatus.ACTIVE
        ]
        assert {service.needs_doing(task, nell, now) for task in routines} == {True, False}

        entries = [
            entry for task in tasks for entry in service.list_history(uow, nell, task.id, now=now)
        ]
        assert {entry.kind for entry in entries} == {
            CompletionKind.DONE,
            CompletionKind.SKIPPED,
            CompletionKind.PROGRESS,
        }
        assert max(entry.at for entry in entries) <= now
        assert (now - min(entry.at for entry in entries)).days > 120
    database.close()


def test_reset_replaces_what_is_there_while_it_is_open(tmp_path: Path) -> None:
    now = datetime(2026, 12, 24, 15, 40, tzinfo=UTC)
    demo.reset(tmp_path, now)
    database = Database(f"sqlite:///{tmp_path / 'todo.db'}")
    with database.unit_of_work() as uow:
        nell = uow.users.list()[0]
        service.create_task(uow, nell, service.TaskDetails(title="Mine"), now=now)

    demo.reset(tmp_path, now)

    with database.unit_of_work() as uow:
        nell = uow.users.list()[0]
        titles = [task.title for task in service.list_tasks(uow, nell, now=now)]
    database.close()
    assert "Clean the oven" in titles
    assert "Mine" not in titles


def test_never_uses_the_real_database(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    started = []
    monkeypatch.setenv("DATABASE_URL", "sqlite:///real.db")
    monkeypatch.setenv("DATA_DIR", "real")
    monkeypatch.setenv("RELEASE_CHANNEL", "stable")
    monkeypatch.setenv("APP_TIMEZONE", "UTC")
    monkeypatch.setattr(demo, "DEMO_DIR", tmp_path)
    monkeypatch.setattr("uvicorn.run", lambda *args, **kwargs: started.append(kwargs["port"]))

    demo.run()

    settings = load_settings()
    assert started == [demo.PORT]
    assert settings.database_url == f"sqlite:///{tmp_path}/todo.db"
    assert settings.channel == "demo"
