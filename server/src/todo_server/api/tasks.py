"""Task endpoints."""

from collections.abc import Iterator
from contextlib import contextmanager
from dataclasses import replace
from datetime import date, datetime, time
from typing import Any
from uuid import UUID

from fastapi import APIRouter, HTTPException, Request
from pydantic import AwareDatetime, BaseModel, ConfigDict

from todo_server.clock import utc_now
from todo_server.identity import CurrentUser
from todo_server.models import (
    Behaviour,
    Completion,
    CompletionKind,
    CompletionSource,
    Task,
    TaskStatus,
    TriggerKind,
    User,
)
from todo_server.services import tasks as service

router = APIRouter(prefix="/api/v1/tasks", tags=["tasks"])


class TaskCreate(BaseModel):
    model_config = ConfigDict(extra="forbid")

    title: str
    notes: str | None = None
    behaviour: Behaviour = Behaviour.ONCE
    due_date: date | None = None
    due_time: time | None = None
    repeat_after: str | None = None
    repeat_rule: str | None = None
    target_interval: str | None = None
    show_days_before: int | None = None
    next_step: str | None = None
    important: bool = False
    fixed_date: bool = False


class TaskEdit(BaseModel):
    """Only the fields that are sent change. Send null to clear one."""

    model_config = ConfigDict(extra="forbid")

    title: str = ""
    notes: str | None = None
    behaviour: Behaviour = Behaviour.ONCE
    due_date: date | None = None
    due_time: time | None = None
    repeat_after: str | None = None
    repeat_rule: str | None = None
    target_interval: str | None = None
    show_days_before: int | None = None
    next_step: str | None = None
    important: bool = False
    fixed_date: bool = False


class TriggerOut(BaseModel):
    model_config = ConfigDict(from_attributes=True)

    kind: TriggerKind
    config: dict[str, Any]
    timezone: str | None


class WaitingOut(BaseModel):
    model_config = ConfigDict(from_attributes=True)

    reason: str | None
    until: datetime | None


class TaskOut(BaseModel):
    model_config = ConfigDict(from_attributes=True)

    id: UUID
    title: str
    notes: str | None
    behaviour: Behaviour
    status: TaskStatus
    next_due: datetime | None
    next_due_all_day: bool
    triggers: list[TriggerOut]
    last_done_at: datetime | None
    target_interval: str | None
    show_days_before: int | None
    next_step: str | None
    important: bool
    fixed_date: bool
    is_stale: bool = False
    waiting: WaitingOut | None
    created_by: UUID
    created_at: datetime
    updated_at: datetime


class CompletionIn(BaseModel):
    model_config = ConfigDict(extra="forbid")

    note: str | None = None


class ProgressIn(BaseModel):
    model_config = ConfigDict(extra="forbid")

    note: str
    next_step: str | None = None  # "" clears it; leave it out to keep it


class WaitIn(BaseModel):
    model_config = ConfigDict(extra="forbid")

    reason: str | None = None
    until: date | None = None


class MoveIn(BaseModel):
    """null takes the date off a one-off task."""

    model_config = ConfigDict(extra="forbid")

    day: date | None


class DoneIn(CompletionIn):
    """`done_at` is for something done earlier; leave it out for now."""

    done_at: AwareDatetime | None = None


class CompletionOut(BaseModel):
    model_config = ConfigDict(from_attributes=True)

    id: UUID
    user_id: UUID
    kind: CompletionKind
    source: CompletionSource
    at: datetime
    note: str | None


def _out(task: Task, user: User) -> TaskOut:
    is_stale = service.needs_doing(task, user, utc_now())
    return TaskOut.model_validate(task).model_copy(update={"is_stale": is_stale})


def _details(body: TaskCreate) -> service.TaskDetails:
    return service.TaskDetails(**dict(body))


@contextmanager
def _http_errors() -> Iterator[None]:
    try:
        yield
    except service.TaskNotFound as error:
        raise HTTPException(404, "Task not found.") from error
    except service.InvalidTask as error:
        raise HTTPException(422, str(error)) from error


@router.post("", status_code=201, response_model=TaskOut)
def create_task(request: Request, user: CurrentUser, body: TaskCreate) -> TaskOut:
    with _http_errors(), request.app.state.db.unit_of_work() as uow:
        return _out(service.create_task(uow, user, _details(body), now=utc_now()), user)


@router.get("", response_model=list[TaskOut])
def list_tasks(
    request: Request, user: CurrentUser, status: TaskStatus | None = None
) -> list[TaskOut]:
    with request.app.state.db.unit_of_work() as uow:
        return [_out(task, user) for task in service.list_tasks(uow, user, status, now=utc_now())]


@router.get("/{task_id}", response_model=TaskOut)
def get_task(request: Request, user: CurrentUser, task_id: UUID) -> TaskOut:
    with _http_errors(), request.app.state.db.unit_of_work() as uow:
        return _out(service.get_task(uow, user, task_id, now=utc_now()), user)


@router.patch("/{task_id}", response_model=TaskOut)
def edit_task(request: Request, user: CurrentUser, task_id: UUID, body: TaskEdit) -> TaskOut:
    changes = {name: getattr(body, name) for name in body.model_fields_set}
    if "due_date" in changes and changes["due_date"] is None:
        changes.setdefault("due_time", None)
        changes.setdefault("show_days_before", None)
        changes.setdefault("fixed_date", False)
    with _http_errors(), request.app.state.db.unit_of_work() as uow:
        current = service.details_of(service.get_task(uow, user, task_id, now=utc_now()), user)
        current = service.with_behaviour(current, changes.get("behaviour", current.behaviour))
        return _out(
            service.edit_task(uow, user, task_id, replace(current, **changes), now=utc_now()), user
        )


@router.post("/{task_id}/complete", response_model=TaskOut)
def complete_task(
    request: Request, user: CurrentUser, task_id: UUID, body: DoneIn | None = None
) -> TaskOut:
    body = body or DoneIn()
    with _http_errors(), request.app.state.db.unit_of_work() as uow:
        return _out(
            service.complete_task(
                uow,
                user,
                task_id,
                now=utc_now(),
                source=CompletionSource.API,
                note=body.note,
                done_at=body.done_at,
            ),
            user,
        )


@router.post("/{task_id}/skip", response_model=TaskOut)
def skip_task(
    request: Request, user: CurrentUser, task_id: UUID, body: CompletionIn | None = None
) -> TaskOut:
    note = body.note if body else None
    with _http_errors(), request.app.state.db.unit_of_work() as uow:
        return _out(
            service.skip_task(
                uow, user, task_id, now=utc_now(), source=CompletionSource.API, note=note
            ),
            user,
        )


@router.post("/{task_id}/move", response_model=TaskOut)
def move_task(request: Request, user: CurrentUser, task_id: UUID, body: MoveIn) -> TaskOut:
    with _http_errors(), request.app.state.db.unit_of_work() as uow:
        return _out(service.move_task(uow, user, task_id, body.day, now=utc_now()), user)


@router.post("/{task_id}/progress", response_model=TaskOut)
def log_progress(request: Request, user: CurrentUser, task_id: UUID, body: ProgressIn) -> TaskOut:
    with _http_errors(), request.app.state.db.unit_of_work() as uow:
        task = service.log_progress(
            uow,
            user,
            task_id,
            body.note,
            now=utc_now(),
            source=CompletionSource.API,
            next_step=body.next_step,
        )
        return _out(task, user)


@router.post("/{task_id}/wait", response_model=TaskOut)
def wait_for(request: Request, user: CurrentUser, task_id: UUID, body: WaitIn) -> TaskOut:
    with _http_errors(), request.app.state.db.unit_of_work() as uow:
        task = service.wait_for(
            uow, user, task_id, now=utc_now(), reason=body.reason, until=body.until
        )
        return _out(task, user)


@router.post("/{task_id}/resume", response_model=TaskOut)
def resume_task(request: Request, user: CurrentUser, task_id: UUID) -> TaskOut:
    with _http_errors(), request.app.state.db.unit_of_work() as uow:
        return _out(service.resume_task(uow, user, task_id, now=utc_now()), user)


@router.get("/{task_id}/completions", response_model=list[CompletionOut])
def list_completions(request: Request, user: CurrentUser, task_id: UUID) -> list[Completion]:
    with _http_errors(), request.app.state.db.unit_of_work() as uow:
        return service.list_history(uow, user, task_id, now=utc_now())


@router.post("/{task_id}/completions/{completion_id}/undo", response_model=TaskOut)
def undo_completion(
    request: Request, user: CurrentUser, task_id: UUID, completion_id: UUID
) -> TaskOut:
    with _http_errors(), request.app.state.db.unit_of_work() as uow:
        return _out(service.undo_completion(uow, user, task_id, completion_id, now=utc_now()), user)


@router.post("/{task_id}/reopen", response_model=TaskOut)
def reopen_task(request: Request, user: CurrentUser, task_id: UUID) -> TaskOut:
    with _http_errors(), request.app.state.db.unit_of_work() as uow:
        return _out(service.reopen_task(uow, user, task_id, now=utc_now()), user)


@router.delete("/{task_id}", status_code=204)
def delete_task(request: Request, user: CurrentUser, task_id: UUID) -> None:
    with _http_errors(), request.app.state.db.unit_of_work() as uow:
        service.delete_task(uow, user, task_id, now=utc_now())
