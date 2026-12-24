"""Task endpoints."""

from collections.abc import Iterator
from contextlib import contextmanager
from datetime import datetime
from uuid import UUID

from fastapi import APIRouter, HTTPException, Request
from pydantic import BaseModel, ConfigDict

from todo_server.clock import utc_now
from todo_server.identity import CurrentUser
from todo_server.models import Behaviour, CompletionSource, Task, TaskStatus
from todo_server.services import tasks as service

router = APIRouter(prefix="/api/v1/tasks", tags=["tasks"])


class TaskCreate(BaseModel):
    model_config = ConfigDict(extra="forbid")

    title: str


class TaskOut(BaseModel):
    model_config = ConfigDict(from_attributes=True)

    id: UUID
    title: str
    behaviour: Behaviour
    status: TaskStatus
    created_by: UUID
    created_at: datetime
    updated_at: datetime


@contextmanager
def _http_errors() -> Iterator[None]:
    try:
        yield
    except service.TaskNotFound as error:
        raise HTTPException(404, "Task not found.") from error
    except service.InvalidTask as error:
        raise HTTPException(422, str(error)) from error


@router.post("", status_code=201, response_model=TaskOut)
def create_task(request: Request, user: CurrentUser, body: TaskCreate) -> Task:
    with _http_errors(), request.app.state.db.unit_of_work() as uow:
        return service.create_task(uow, user, body.title, now=utc_now())


@router.get("", response_model=list[TaskOut])
def list_tasks(request: Request, user: CurrentUser, status: TaskStatus | None = None) -> list[Task]:
    with request.app.state.db.unit_of_work() as uow:
        return service.list_tasks(uow, user, status)


@router.get("/{task_id}", response_model=TaskOut)
def get_task(request: Request, user: CurrentUser, task_id: UUID) -> Task:
    with _http_errors(), request.app.state.db.unit_of_work() as uow:
        return service.get_task(uow, user, task_id)


@router.post("/{task_id}/complete", response_model=TaskOut)
def complete_task(request: Request, user: CurrentUser, task_id: UUID) -> Task:
    with _http_errors(), request.app.state.db.unit_of_work() as uow:
        return service.complete_task(uow, user, task_id, now=utc_now(), source=CompletionSource.API)


@router.post("/{task_id}/reopen", response_model=TaskOut)
def reopen_task(request: Request, user: CurrentUser, task_id: UUID) -> Task:
    with _http_errors(), request.app.state.db.unit_of_work() as uow:
        return service.reopen_task(uow, user, task_id, now=utc_now())


@router.delete("/{task_id}", status_code=204)
def delete_task(request: Request, user: CurrentUser, task_id: UUID) -> None:
    with _http_errors(), request.app.state.db.unit_of_work() as uow:
        service.delete_task(uow, user, task_id, now=utc_now())
