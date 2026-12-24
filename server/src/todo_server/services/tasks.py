"""Tasks: create, edit, list, complete, skip, undo, put on hold, reopen and delete.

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
    Due,
    Task,
    TaskStatus,
    Trigger,
    TriggerKind,
    User,
    Waiting,
)
from todo_server.scheduling import Interval, IntervalUnit, due_on, is_stale, local_parts, next_due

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
    behaviour: Behaviour = Behaviour.ONCE
    due_date: date | None = None  # when it is next due, if it repeats
    due_time: time | None = None
    repeat_after: str | None = None  # an interval such as P3D, counted from the last completion
    target_interval: str | None = None  # how often to do a habit, such as P2D


def details_of(task: Task, user: User) -> TaskDetails:
    """The details that describe `task` as it is now, as a starting point for editing it."""
    due_date, due_time = local_parts(task.due, user_timezone(user)) if task.due else (None, None)
    config = {trigger.kind: trigger.config for trigger in task.triggers}
    return TaskDetails(
        title=task.title,
        notes=task.notes,
        behaviour=task.behaviour,
        due_date=due_date,
        due_time=due_time,
        repeat_after=config.get(TriggerKind.AFTER_COMPLETION, {}).get("interval"),
        target_interval=task.target_interval,
    )


def with_behaviour(details: TaskDetails, behaviour: Behaviour) -> TaskDetails:
    """The same details for another kind of task, without the ones that no longer apply."""
    if details.behaviour is behaviour:
        return details
    details = replace(details, behaviour=behaviour, repeat_after=None, target_interval=None)
    if behaviour in (Behaviour.ONCE, Behaviour.RECURRING):
        return details
    return replace(details, due_date=None, due_time=None)


def needs_doing(task: Task, user: User, now: datetime) -> bool:
    """Is this a habit whose target interval has passed?"""
    return task.target_interval is not None and is_stale(
        Interval.parse(task.target_interval), task.last_done_at, now, user_timezone(user)
    )


def user_timezone(user: User) -> ZoneInfo:
    return ZoneInfo(user.timezone)


def create_task(uow: UnitOfWork, user: User, details: TaskDetails, *, now: datetime) -> Task:
    details = _checked(details, user, now)
    task = Task(
        id=uuid7(),
        title=details.title,
        notes=details.notes,
        behaviour=details.behaviour,
        status=TaskStatus.ACTIVE,
        target_interval=details.target_interval,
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
    task = get_task(uow, user, task_id, now=now)
    before = details_of(task, user)
    details = _checked(details, user, now)
    if details == before:
        return task
    task = replace(
        task,
        title=details.title,
        notes=details.notes,
        behaviour=details.behaviour,
        target_interval=details.target_interval,
        updated_at=now,
    )
    if replace(details, title=before.title, notes=before.notes) != before:
        task = _scheduled(task, details, user)
    uow.tasks.update(task)
    return task


def _checked(details: TaskDetails, user: User, now: datetime) -> TaskDetails:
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
    details = replace(
        details, title=title, notes=_checked_text(details.notes), due_time=_minute(details.due_time)
    )
    match details.behaviour:
        case Behaviour.RECURRING:
            _checked_interval(details.repeat_after)
            if not details.due_date:
                details = replace(details, due_date=now.astimezone(user_timezone(user)).date())
        case Behaviour.HABIT:
            _checked_interval(details.target_interval)
    if details.repeat_after and details.behaviour is not Behaviour.RECURRING:
        raise InvalidTask("Only recurring tasks can repeat.")
    if details.target_interval and details.behaviour is not Behaviour.HABIT:
        raise InvalidTask("Only habits have a target interval.")
    if details.due_date and details.behaviour not in (Behaviour.ONCE, Behaviour.RECURRING):
        raise InvalidTask("Only one-off and recurring tasks can have a due date.")
    return details


def _checked_interval(text: str | None) -> Interval:
    try:
        return Interval.parse(text or "")
    except ValueError as error:
        raise InvalidTask("Choose how often: a whole number from 1 to 999.") from error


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
    config: dict[str, str] = {}
    if details.repeat_after:
        kind = TriggerKind.AFTER_COMPLETION
        config["interval"] = details.repeat_after
        timed = Interval.parse(details.repeat_after).unit is not IntervalUnit.HOURS
    else:
        kind = TriggerKind.AT
        config["date"] = details.due_date.isoformat()
        timed = True
    if details.due_time and timed:
        config["time"] = details.due_time.isoformat("minutes")
    trigger = Trigger(id=uuid7(), kind=kind, config=config, timezone=user.timezone)
    due = due_on(details.due_date, details.due_time, user_timezone(user))
    return replace(task, triggers=(trigger,), next_due=due.at, next_due_all_day=due.all_day)


def list_tasks(
    uow: UnitOfWork, user: User, status: TaskStatus | None = None, *, now: datetime
) -> list[Task]:
    """The user's tasks, soonest due first, then undated ones, oldest first.

    Done tasks on their own are latest first.
    """
    for task in uow.tasks.list([TaskStatus.WAITING], created_by=user.id):
        _wake_if_time(uow, task, now)
    tasks = uow.tasks.list([status] if status else None, created_by=user.id)
    if status is TaskStatus.DONE:
        tasks.sort(key=lambda task: (task.updated_at, task.id), reverse=True)
    return tasks


def get_task(uow: UnitOfWork, user: User, task_id: UUID, *, now: datetime) -> Task:
    task = uow.tasks.get(task_id)
    if task is None or task.created_by != user.id:
        raise TaskNotFound(str(task_id))
    return _wake_if_time(uow, task, now)


def _wake_if_time(uow: UnitOfWork, task: Task, now: datetime) -> Task:
    """Make a waiting task active again once its time has come.

    Nothing runs in the background, so this happens whenever tasks are read.
    """
    if task.waiting is None or task.waiting.until is None or now < task.waiting.until:
        return task
    task = replace(task, status=TaskStatus.ACTIVE, waiting=None, updated_at=now)
    uow.tasks.update(task)
    return task


def wait_for(
    uow: UnitOfWork,
    user: User,
    task_id: UUID,
    *,
    now: datetime,
    reason: str | None = None,
    until: date | None = None,
) -> Task:
    """Put a task on hold, until the start of a day or until it is resumed."""
    task = get_task(uow, user, task_id, now=now)
    if task.status is TaskStatus.DONE:
        raise InvalidTask("This task is already done.")
    tz = user_timezone(user)
    if until and until <= now.astimezone(tz).date():
        raise InvalidTask("Choose a day after today to wait until.")
    waiting = Waiting(
        reason=_checked_text(reason), until=due_on(until, None, tz).at if until else None
    )
    task = replace(task, status=TaskStatus.WAITING, waiting=waiting, updated_at=now)
    uow.tasks.update(task)
    return task


def resume_task(uow: UnitOfWork, user: User, task_id: UUID, *, now: datetime) -> Task:
    """Stop waiting. Does nothing if the task isn't waiting."""
    task = get_task(uow, user, task_id, now=now)
    if task.status is not TaskStatus.WAITING:
        return task
    task = replace(task, status=TaskStatus.ACTIVE, waiting=None, updated_at=now)
    uow.tasks.update(task)
    return task


def log_progress(
    uow: UnitOfWork,
    user: User,
    task_id: UUID,
    note: str,
    *,
    now: datetime,
    source: CompletionSource,
) -> Task:
    """Note some work on a long-term project, which stays open."""
    task = get_task(uow, user, task_id, now=now)
    if task.behaviour is not Behaviour.SOMEDAY or task.status is TaskStatus.DONE:
        raise InvalidTask("Only open projects have a progress log.")
    note = _checked_text(note)
    if note is None:
        raise InvalidTask("Say what you did.")
    task = replace(task, updated_at=now)
    uow.tasks.update(task)
    uow.completions.add(
        Completion(
            id=uuid7(),
            task_id=task.id,
            user_id=user.id,
            kind=CompletionKind.PROGRESS,
            source=source,
            at=now,
            note=note,
        )
    )
    return task


def complete_task(
    uow: UnitOfWork,
    user: User,
    task_id: UUID,
    *,
    now: datetime,
    source: CompletionSource,
    note: str | None = None,
) -> Task:
    """Log that a task was done. A recurring task moves on to its next due time, a habit
    stays open, and others close.

    Does nothing if the task is already closed.
    """
    return _finish(uow, user, task_id, CompletionKind.DONE, now=now, source=source, note=note)


def skip_task(
    uow: UnitOfWork,
    user: User,
    task_id: UUID,
    *,
    now: datetime,
    source: CompletionSource,
    note: str | None = None,
) -> Task:
    """Move a recurring task on to its next due time without doing it."""
    if get_task(uow, user, task_id, now=now).behaviour is not Behaviour.RECURRING:
        raise InvalidTask("Only recurring tasks can be skipped.")
    return _finish(uow, user, task_id, CompletionKind.SKIPPED, now=now, source=source, note=note)


def _finish(
    uow: UnitOfWork,
    user: User,
    task_id: UUID,
    kind: CompletionKind,
    *,
    now: datetime,
    source: CompletionSource,
    note: str | None,
) -> Task:
    task = get_task(uow, user, task_id, now=now)
    if task.status is TaskStatus.DONE:
        return task
    entry = Completion(
        id=uuid7(),
        task_id=task.id,
        user_id=user.id,
        kind=kind,
        source=source,
        at=now,
        note=_checked_text(note),
        due=task.due,
    )
    task = replace(task, status=TaskStatus.ACTIVE, waiting=None)
    if task.behaviour is Behaviour.RECURRING:
        task = _with_due(task, next_due(task.triggers, done_at=now), now)
    elif task.behaviour is Behaviour.HABIT:
        task = replace(task, updated_at=now)
    else:
        task = replace(task, status=TaskStatus.DONE, updated_at=now)
    if kind is CompletionKind.DONE:
        task = replace(task, last_done_at=now)
    uow.tasks.update(task)
    uow.completions.add(entry)
    return task


def _with_due(task: Task, due: Due | None, now: datetime) -> Task:
    return replace(
        task,
        next_due=due.at if due else None,
        next_due_all_day=due.all_day if due else False,
        updated_at=now,
    )


def list_history(
    uow: UnitOfWork, user: User, task_id: UUID, *, now: datetime, limit: int | None = None
) -> list[Completion]:
    """Everything done to a task, newest first."""
    return uow.completions.list_for_task(get_task(uow, user, task_id, now=now).id, limit)


def undo_completion(
    uow: UnitOfWork, user: User, task_id: UUID, completion_id: UUID, *, now: datetime
) -> Task:
    """Take back the latest history entry, and put the task back to how it was before it."""
    task = get_task(uow, user, task_id, now=now)
    latest = uow.completions.list_for_task(task.id, limit=1)
    if not latest or latest[0].id != completion_id:
        raise InvalidTask("Only the latest entry can be undone.")
    uow.completions.undo(completion_id, at=now)
    if task.behaviour is Behaviour.RECURRING and latest[0].due:
        task = _with_due(task, latest[0].due, now)
    elif task.status is TaskStatus.DONE:
        task = replace(task, status=TaskStatus.ACTIVE, updated_at=now)
    else:
        task = replace(task, updated_at=now)
    remaining = uow.completions.list_for_task(task.id)
    done = [entry.at for entry in remaining if entry.kind is CompletionKind.DONE]
    task = replace(task, last_done_at=done[0] if done else None)
    uow.tasks.update(task)
    return task


def reopen_task(uow: UnitOfWork, user: User, task_id: UUID, *, now: datetime) -> Task:
    """Make a done task active again. The completion log is append-only, so it keeps its entry."""
    task = get_task(uow, user, task_id, now=now)
    if task.status is not TaskStatus.DONE:
        return task
    task = replace(task, status=TaskStatus.ACTIVE, updated_at=now)
    uow.tasks.update(task)
    return task


def delete_task(uow: UnitOfWork, user: User, task_id: UUID, *, now: datetime) -> None:
    get_task(uow, user, task_id, now=now)
    uow.tasks.delete(task_id, at=now)
