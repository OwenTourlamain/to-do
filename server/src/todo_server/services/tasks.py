"""One-off tasks: create, edit, list, complete, reopen and delete.

For now a task belongs to the user who created it, and nobody else can see or
change it. Audiences (shared tasks) will replace that rule here.
"""

from dataclasses import dataclass, replace
from datetime import date, datetime, time
from uuid import UUID
from zoneinfo import ZoneInfo

from todo_server.db import UnitOfWork
from todo_server.ids import uuid7
from todo_server.models import (
    Behaviour,
    Completion,
    CompletionKind,
    CompletionSource,
    Task,
    TaskStatus,
    Trigger,
    TriggerKind,
    User,
)
from todo_server.scheduling import due_on, local_parts

MAX_TITLE_LENGTH = 500
MAX_NOTES_LENGTH = 20_000


class InvalidTask(ValueError):
    """The task can't be saved. The message is suitable for showing to the user."""


class TaskNotFound(LookupError):
    """There is no such task, or this user can't see it."""


@dataclass(frozen=True, kw_only=True)
class TaskDetails:
    """What someone fills in to describe a task. Dates and times are local to them."""

    title: str
    notes: str | None = None
    due_date: date | None = None
    due_time: time | None = None


def details_of(task: Task, user: User) -> TaskDetails:
    """The details that describe `task` as it is now, as a starting point for editing it."""
    due_date, due_time = local_parts(task.due, user_timezone(user)) if task.due else (None, None)
    return TaskDetails(title=task.title, notes=task.notes, due_date=due_date, due_time=due_time)


def user_timezone(user: User) -> ZoneInfo:
    return ZoneInfo(user.timezone)


def create_task(uow: UnitOfWork, user: User, details: TaskDetails, *, now: datetime) -> Task:
    details = _checked(details)
    task = Task(
        id=uuid7(),
        title=details.title,
        notes=details.notes,
        behaviour=Behaviour.ONCE,
        status=TaskStatus.ACTIVE,
        created_by=user.id,
        created_at=now,
        updated_at=now,
    )
    task = _scheduled(task, details, user)
    uow.tasks.add(task)
    return task


def edit_task(
    uow: UnitOfWork, user: User, task_id: UUID, details: TaskDetails, *, now: datetime
) -> Task:
    """Replace the task's details. Saving them unchanged leaves the task as it was."""
    task = get_task(uow, user, task_id)
    before = details_of(task, user)
    details = _checked(details)
    if details == before:
        return task
    task = replace(task, title=details.title, notes=details.notes, updated_at=now)
    if (details.due_date, details.due_time) != (before.due_date, before.due_time):
        task = _scheduled(task, details, user)
    uow.tasks.update(task)
    return task


def _checked(details: TaskDetails) -> TaskDetails:
    """Tidy the details, or explain what is wrong with them."""
    title = " ".join(details.title.split())
    if not title:
        raise InvalidTask("Enter a title.")
    if len(title) > MAX_TITLE_LENGTH:
        raise InvalidTask(f"Titles can be up to {MAX_TITLE_LENGTH} characters.")
    if details.due_time and not details.due_date:
        raise InvalidTask("Choose a date to go with the time.")
    if details.due_time and details.due_time.tzinfo:
        raise InvalidTask("Give the time without a timezone: it is in your own.")
    if details.due_date and not 2000 <= details.due_date.year <= 2999:
        raise InvalidTask("Choose a year between 2000 and 2999.")
    return replace(
        details, title=title, notes=_checked_text(details.notes), due_time=_minute(details.due_time)
    )


def _checked_text(text: str | None) -> str | None:
    text = (text or "").replace("\r\n", "\n").strip()
    if len(text) > MAX_NOTES_LENGTH:
        raise InvalidTask(f"Notes can be up to {MAX_NOTES_LENGTH} characters.")
    return text or None


def _minute(at: time | None) -> time | None:
    return at.replace(second=0, microsecond=0) if at else None


def _scheduled(task: Task, details: TaskDetails, user: User) -> Task:
    """The task with the trigger and due time that its details ask for."""
    if details.due_date is None:
        return replace(task, triggers=(), next_due=None, next_due_all_day=False)
    config = {"date": details.due_date.isoformat()}
    if details.due_time:
        config["time"] = details.due_time.isoformat("minutes")
    trigger = Trigger(id=uuid7(), kind=TriggerKind.AT, config=config, timezone=user.timezone)
    due = due_on(details.due_date, details.due_time, user_timezone(user))
    return replace(task, triggers=(trigger,), next_due=due.at, next_due_all_day=due.all_day)


def list_tasks(uow: UnitOfWork, user: User, status: TaskStatus | None = None) -> list[Task]:
    """The user's tasks, soonest due first, then undated ones, oldest first.

    Done tasks on their own are latest first.
    """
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
