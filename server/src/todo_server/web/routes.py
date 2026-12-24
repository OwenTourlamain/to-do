"""Web UI routes."""

from contextlib import suppress
from datetime import date, datetime, timedelta
from typing import Annotated, Any, Literal
from urllib.parse import parse_qsl
from uuid import UUID
from zoneinfo import ZoneInfo

from fastapi import APIRouter, Depends, Request
from fastapi.responses import HTMLResponse, RedirectResponse

from todo_server.clock import utc_now
from todo_server.identity import CurrentUser, remember_user
from todo_server.models import (
    Behaviour,
    Completion,
    CompletionSource,
    Task,
    TaskStatus,
    User,
    Waiting,
)
from todo_server.services import tasks as task_service
from todo_server.services.users import InvalidUserName, add_user
from todo_server.web.forms import fill_task_form, read_date, read_moment, read_task_form
from todo_server.web.views import TaskView, view_history, view_task

router = APIRouter(include_in_schema=False)

DATED = (Behaviour.ONCE, Behaviour.RECURRING)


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


def _today(user: User) -> date:
    return utc_now().astimezone(task_service.user_timezone(user)).date()


def _view(task: Task, user: User, now: datetime, latest: Completion | None = None) -> TaskView:
    stale = task_service.needs_doing(task, user, now)
    return view_task(task, now, task_service.user_timezone(user), stale=stale, latest=latest)


def _tasks_page(
    request: Request, user: User, *, status_code: int = 200, **context: Any
) -> HTMLResponse:
    now = utc_now()
    with request.app.state.db.unit_of_work() as uow:
        tasks = task_service.list_tasks(uow, user, now=now)
    views = [_view(task, user, now) for task in tasks if task.behaviour is not Behaviour.SOMEDAY]
    active = [view for view in views if view.task.status is TaskStatus.ACTIVE]
    done = [view for view in views if view.task.status is TaskStatus.DONE]
    done.sort(key=lambda view: (view.task.updated_at, view.task.id), reverse=True)
    habits = [view for view in active if view.task.behaviour is Behaviour.HABIT]
    habits.sort(key=lambda view: (not view.stale, view.task.last_done_at or view.task.created_at))
    dated = [view for view in active if view.task.behaviour in DATED]
    context.setdefault("add_task", {})
    return _page(
        request,
        "tasks.html",
        user,
        status_code=status_code,
        open_tasks=[view for view in dated if not view.later],
        habits=habits,
        later_tasks=[view for view in dated if view.later],
        waiting_tasks=[view for view in views if view.waiting],
        done_tasks=done,
        **context,
    )


def _projects_page(request: Request, user: User) -> HTMLResponse:
    """Projects to pick from: the ones worked on last come first, then new ones."""
    now = utc_now()
    with request.app.state.db.unit_of_work() as uow:
        views = []
        for task in task_service.list_tasks(uow, user, now=now):
            if task.behaviour is Behaviour.SOMEDAY:
                latest = task_service.list_history(uow, user, task.id, now=now, limit=1)
                views.append(_view(task, user, now, latest[0] if latest else None))
    views.sort(
        key=lambda view: view.latest.entry.at if view.latest else view.task.created_at, reverse=True
    )
    views.sort(key=lambda view: view.latest is None)
    return _page(
        request,
        "projects.html",
        user,
        projects=[view for view in views if view.task.status is TaskStatus.ACTIVE],
        on_hold=[view for view in views if view.waiting],
        finished=[view for view in views if view.task.status is TaskStatus.DONE],
    )


def _list_url(behaviour: Behaviour) -> str:
    """The page that lists this kind of task."""
    return "/projects" if behaviour is Behaviour.SOMEDAY else "/"


def _hold_values(task: Task, tz: ZoneInfo) -> dict[str, str]:
    """What the "put on hold" form starts with."""
    waiting = task.waiting or Waiting()
    until = waiting.until.astimezone(tz).date().isoformat() if waiting.until else ""
    return {"reason": waiting.reason or "", "until": until}


def _task_page(
    request: Request, user: User, task_id: UUID, *, status_code: int = 200, **context: Any
) -> HTMLResponse | RedirectResponse:
    """One task's own page, or the list if it isn't there (deleted, or another user's)."""
    now, tz = utc_now(), task_service.user_timezone(user)
    try:
        with request.app.state.db.unit_of_work() as uow:
            task = task_service.get_task(uow, user, task_id, now=now)
            history = task_service.list_history(uow, user, task_id, now=now)
    except task_service.TaskNotFound:
        return RedirectResponse("/", status_code=303)
    context.setdefault("values", fill_task_form(task_service.details_of(task, user)))
    return _page(
        request,
        "task.html",
        user,
        status_code=status_code,
        task=task,
        hold=_hold_values(task, tz),
        list_url=_list_url(task.behaviour),
        local_now=f"{now.astimezone(tz):%Y-%m-%dT%H:%M}",
        view=_view(task, user, now),
        history=[view_history(entry, now, tz) for entry in history],
        **context,
    )


@router.get("/", response_class=HTMLResponse)
def index(request: Request, user: CurrentUser) -> HTMLResponse:
    return _tasks_page(request, user)


@router.get("/projects", response_class=HTMLResponse)
def projects(request: Request, user: CurrentUser) -> HTMLResponse:
    return _projects_page(request, user)


# Every task action redirects to the full page, so it works as a plain form post.
# With htmx, the page's own attributes pick out just the parts to swap in.


@router.post("/tasks", response_model=None)
def create_task(request: Request, form: Form, user: CurrentUser) -> HTMLResponse | RedirectResponse:
    try:
        with request.app.state.db.unit_of_work() as uow:
            task_service.create_task(
                uow, user, read_task_form(form, today=_today(user)), now=utc_now()
            )
    except task_service.InvalidTask as error:
        return _tasks_page(request, user, status_code=422, add_task_error=str(error), add_task=form)
    return RedirectResponse("/", status_code=303)


@router.get("/tasks/new", response_class=HTMLResponse)
def new_task(request: Request, user: CurrentUser, kind: Behaviour = Behaviour.ONCE) -> HTMLResponse:
    values = fill_task_form(task_service.TaskDetails(title="", behaviour=kind))
    return _page(request, "task_new.html", user, values=values)


@router.post("/tasks/new", response_model=None)
def create_detailed_task(
    request: Request, form: Form, user: CurrentUser
) -> HTMLResponse | RedirectResponse:
    try:
        with request.app.state.db.unit_of_work() as uow:
            task = task_service.create_task(
                uow, user, read_task_form(form, today=_today(user)), now=utc_now()
            )
    except task_service.InvalidTask as error:
        return _page(request, "task_new.html", user, status_code=422, values=form, error=str(error))
    return RedirectResponse(_list_url(task.behaviour), status_code=303)


@router.get("/tasks/{task_id}", response_model=None)
def show_task(
    request: Request, user: CurrentUser, task_id: UUID
) -> HTMLResponse | RedirectResponse:
    return _task_page(request, user, task_id)


@router.post("/tasks/{task_id}", response_model=None)
def edit_task(
    request: Request, form: Form, user: CurrentUser, task_id: UUID
) -> HTMLResponse | RedirectResponse:
    url = "/"
    try:
        with (
            suppress(task_service.TaskNotFound),
            request.app.state.db.unit_of_work() as uow,
        ):
            task = task_service.get_task(uow, user, task_id, now=utc_now())
            current = task_service.details_of(task, user)
            details = read_task_form(form, today=_today(user), current=current)
            task_service.edit_task(uow, user, task_id, details, now=utc_now())
            url = _list_url(details.behaviour)
    except task_service.InvalidTask as error:
        return _task_page(request, user, task_id, status_code=422, values=form, error=str(error))
    return RedirectResponse(url, status_code=303)


@router.post("/tasks/{task_id}/progress", response_model=None)
def log_progress(
    request: Request, form: Form, user: CurrentUser, task_id: UUID
) -> HTMLResponse | RedirectResponse:
    note = form.get("note", "")
    try:
        with suppress(task_service.TaskNotFound), request.app.state.db.unit_of_work() as uow:
            task_service.log_progress(
                uow,
                user,
                task_id,
                note,
                now=utc_now(),
                source=CompletionSource.WEB,
                next_step=form.get("next_step"),
            )
    except task_service.InvalidTask as error:
        return _task_page(
            request,
            user,
            task_id,
            status_code=422,
            action_error=str(error),
            note=note,
            next_step=form.get("next_step"),
        )
    return RedirectResponse(f"/tasks/{task_id}", status_code=303)


@router.post("/tasks/{task_id}/wait", response_model=None)
def wait_for(
    request: Request, form: Form, user: CurrentUser, task_id: UUID
) -> HTMLResponse | RedirectResponse:
    try:
        with suppress(task_service.TaskNotFound), request.app.state.db.unit_of_work() as uow:
            task_service.wait_for(
                uow,
                user,
                task_id,
                now=utc_now(),
                reason=form.get("reason"),
                until=read_date(form, "until"),
            )
    except task_service.InvalidTask as error:
        return _task_page(
            request, user, task_id, status_code=422, action_error=str(error), wait=form
        )
    return RedirectResponse(f"/tasks/{task_id}", status_code=303)


@router.post("/tasks/{task_id}/resume")
def resume_task(request: Request, user: CurrentUser, task_id: UUID) -> RedirectResponse:
    with suppress(task_service.TaskNotFound), request.app.state.db.unit_of_work() as uow:
        task_service.resume_task(uow, user, task_id, now=utc_now())
    return RedirectResponse(f"/tasks/{task_id}", status_code=303)


@router.post("/tasks/{task_id}/{action}", response_model=None)
def act_on_task(
    request: Request,
    form: Form,
    user: CurrentUser,
    task_id: UUID,
    action: Literal["complete", "skip", "reopen", "delete"],
) -> HTMLResponse | RedirectResponse:
    now, note = utc_now(), form.get("note")
    tz, url = task_service.user_timezone(user), "/"
    try:
        # A task that has gone (say, deleted in another tab) needs no error: the fresh list
        # shows it.
        with suppress(task_service.TaskNotFound), request.app.state.db.unit_of_work() as uow:
            task = task_service.get_task(uow, user, task_id, now=now)
            url = _list_url(task.behaviour)
            if action in ("complete", "skip") and _already_moved_on(task, form, now, tz):
                return RedirectResponse(url, status_code=303)
            match action:
                case "complete":
                    task_service.complete_task(
                        uow,
                        user,
                        task_id,
                        now=now,
                        source=CompletionSource.WEB,
                        note=note,
                        done_at=read_moment(form, "done_at", tz),
                    )
                case "skip":
                    task_service.skip_task(
                        uow, user, task_id, now=now, source=CompletionSource.WEB, note=note
                    )
                case "reopen":
                    task_service.reopen_task(uow, user, task_id, now=now)
                case "delete":
                    task_service.delete_task(uow, user, task_id, now=now)
    except task_service.InvalidTask as error:
        return _task_page(
            request,
            user,
            task_id,
            status_code=422,
            action_error=str(error),
            note=note,
            done_at=form.get("done_at"),
        )
    return RedirectResponse(url, status_code=303)


def _already_moved_on(task: Task, form: Form, now: datetime, tz: ZoneInfo) -> bool:
    """Was this button for an earlier turn of a recurring task, or a double click on a habit?

    Pages send the due time they were showing, so that a double click, or a page
    left open since yesterday, can't tick off the next turn as well.
    """
    if task.behaviour is Behaviour.HABIT:
        if task.last_done_at is None:
            return False
        if earlier := read_moment(form, "done_at", tz):
            return earlier == task.last_done_at
        return now - task.last_done_at < timedelta(seconds=3)
    return (
        task.behaviour is Behaviour.RECURRING
        and "due" in form
        and form["due"] != str(task.next_due or "")
    )


@router.post("/tasks/{task_id}/completions/{completion_id}/undo", response_model=None)
def undo_completion(
    request: Request, user: CurrentUser, task_id: UUID, completion_id: UUID
) -> HTMLResponse | RedirectResponse:
    # An entry that is no longer the latest needs no error either: the fresh page shows why.
    with (
        suppress(task_service.TaskNotFound, task_service.InvalidTask),
        request.app.state.db.unit_of_work() as uow,
    ):
        task_service.undo_completion(uow, user, task_id, completion_id, now=utc_now())
    return RedirectResponse(f"/tasks/{task_id}", status_code=303)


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
