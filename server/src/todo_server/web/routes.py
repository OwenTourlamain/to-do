"""Web UI routes."""

from contextlib import suppress
from typing import Annotated, Any, Literal
from urllib.parse import parse_qsl
from uuid import UUID

from fastapi import APIRouter, Depends, Request
from fastapi.responses import HTMLResponse, RedirectResponse

from todo_server.clock import utc_now
from todo_server.identity import CurrentUser, remember_user
from todo_server.models import CompletionSource, TaskStatus, User
from todo_server.services import tasks as task_service
from todo_server.services.users import InvalidUserName, add_user

router = APIRouter(include_in_schema=False)


async def _form(request: Request) -> dict[str, str]:
    """A submitted HTML form. (FastAPI's own form support needs an extra dependency.)"""
    body = (await request.body()).decode("utf-8", errors="replace")
    return dict(parse_qsl(body, keep_blank_values=True))


Form = Annotated[dict[str, str], Depends(_form)]


def _page(
    request: Request, template: str, user: User, *, status_code: int = 200, **context: Any
) -> HTMLResponse:
    """Render a full page, including what the user picker in base.html needs."""
    with request.app.state.db.unit_of_work() as uow:
        users = uow.users.list()
    return request.app.state.templates.TemplateResponse(
        request,
        template,
        {"current_user": user, "users": users, **context},
        status_code=status_code,
    )


def _tasks_page(
    request: Request, user: User, *, status_code: int = 200, **context: Any
) -> HTMLResponse:
    with request.app.state.db.unit_of_work() as uow:
        open_tasks = task_service.list_tasks(uow, user, TaskStatus.ACTIVE)
        done_tasks = task_service.list_tasks(uow, user, TaskStatus.DONE)
    return _page(
        request,
        "tasks.html",
        user,
        status_code=status_code,
        open_tasks=open_tasks,
        done_tasks=done_tasks,
        **context,
    )


@router.get("/", response_class=HTMLResponse)
def index(request: Request, user: CurrentUser) -> HTMLResponse:
    return _tasks_page(request, user)


# Every task action redirects to the full page, so it works as a plain form post.
# With htmx, the page's own attributes pick out just the parts to swap in.


@router.post("/tasks", response_model=None)
def create_task(request: Request, form: Form, user: CurrentUser) -> HTMLResponse | RedirectResponse:
    title = form.get("title", "")
    try:
        with request.app.state.db.unit_of_work() as uow:
            task_service.create_task(uow, user, title, now=utc_now())
    except task_service.InvalidTask as error:
        return _tasks_page(
            request, user, status_code=422, add_task_error=str(error), add_task_title=title
        )
    return RedirectResponse("/", status_code=303)


@router.post("/tasks/{task_id}/{action}")
def act_on_task(
    request: Request,
    user: CurrentUser,
    task_id: UUID,
    action: Literal["complete", "reopen", "delete"],
) -> RedirectResponse:
    now = utc_now()
    # A task that has gone (say, deleted in another tab) needs no error: the fresh list shows it.
    with suppress(task_service.TaskNotFound), request.app.state.db.unit_of_work() as uow:
        match action:
            case "complete":
                task_service.complete_task(uow, user, task_id, now=now, source=CompletionSource.WEB)
            case "reopen":
                task_service.reopen_task(uow, user, task_id, now=now)
            case "delete":
                task_service.delete_task(uow, user, task_id, now=now)
    return RedirectResponse("/", status_code=303)


@router.post("/users/current")
def pick_user(request: Request, form: Form) -> RedirectResponse:
    """Remember the picked user in this browser. An unknown user changes nothing."""
    response = RedirectResponse("/", status_code=303)
    try:
        user_id = UUID(form.get("user_id", ""))
    except ValueError:
        return response
    with request.app.state.db.unit_of_work() as uow:
        user = uow.users.get(user_id)
    if user:
        remember_user(request, response, user)
    return response


@router.post("/users", response_model=None)
def create_user(request: Request, form: Form, user: CurrentUser) -> HTMLResponse | RedirectResponse:
    name = form.get("name", "")
    timezone = request.app.state.settings.timezone.key
    try:
        with request.app.state.db.unit_of_work() as uow:
            add_user(uow, name, now=utc_now(), timezone=timezone)
    except InvalidUserName as error:
        return _tasks_page(
            request, user, status_code=422, add_user_error=str(error), add_user_name=name
        )
    return RedirectResponse("/", status_code=303)
