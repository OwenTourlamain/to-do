"""One-off tasks: create, list, complete, reopen and delete.

For now a task belongs to the user who created it, and nobody else can see or
change it. Audiences (shared tasks) will replace that rule here.
"""

from dataclasses import replace
from datetime import datetime
from uuid import UUID

from todo_server.db import UnitOfWork
from todo_server.ids import uuid7
from todo_server.models import (
    Behaviour,
    Completion,
    CompletionKind,
    CompletionSource,
    Task,
    TaskStatus,
    User,
)

MAX_TITLE_LENGTH = 500


class InvalidTask(ValueError):
    """The task can't be saved. The message is suitable for showing to the user."""


class TaskNotFound(LookupError):
    """There is no such task, or this user can't see it."""


def create_task(uow: UnitOfWork, user: User, title: str, *, now: datetime) -> Task:
    title = " ".join(title.split())
    if not title:
        raise InvalidTask("Enter a title.")
    if len(title) > MAX_TITLE_LENGTH:
        raise InvalidTask(f"Titles can be up to {MAX_TITLE_LENGTH} characters.")
    task = Task(
        id=uuid7(),
        title=title,
        notes=None,
        behaviour=Behaviour.ONCE,
        status=TaskStatus.ACTIVE,
        created_by=user.id,
        created_at=now,
        updated_at=now,
    )
    uow.tasks.add(task)
    return task


def list_tasks(uow: UnitOfWork, user: User, status: TaskStatus | None = None) -> list[Task]:
    """The user's tasks, oldest first, except that done tasks alone are latest first."""
    tasks = uow.tasks.list([status] if status else None, created_by=user.id)
    if status is TaskStatus.DONE:
        tasks.sort(key=lambda task: (task.updated_at, task.id), reverse=True)
    return tasks


def get_task(uow: UnitOfWork, user: User, task_id: UUID) -> Task:
    task = uow.tasks.get(task_id)
    if task is None or task.created_by != user.id:
        raise TaskNotFound(str(task_id))
    return task


def complete_task(
    uow: UnitOfWork, user: User, task_id: UUID, *, now: datetime, source: CompletionSource
) -> Task:
    """Mark a task done and log who did it. Does nothing if it is already done."""
    task = get_task(uow, user, task_id)
    if task.status is TaskStatus.DONE:
        return task
    task = replace(task, status=TaskStatus.DONE, updated_at=now)
    uow.tasks.update(task)
    uow.completions.add(
        Completion(
            id=uuid7(),
            task_id=task.id,
            user_id=user.id,
            kind=CompletionKind.DONE,
            source=source,
            at=now,
        )
    )
    return task


def reopen_task(uow: UnitOfWork, user: User, task_id: UUID, *, now: datetime) -> Task:
    """Make a done task active again. The completion log is append-only, so it keeps its entry."""
    task = get_task(uow, user, task_id)
    if task.status is not TaskStatus.DONE:
        return task
    task = replace(task, status=TaskStatus.ACTIVE, updated_at=now)
    uow.tasks.update(task)
    return task


def delete_task(uow: UnitOfWork, user: User, task_id: UUID, *, now: datetime) -> None:
    get_task(uow, user, task_id)
    uow.tasks.delete(task_id, at=now)
