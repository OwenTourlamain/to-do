"""Web UI routes."""

from contextlib import suppress
from datetime import date, datetime, timedelta
from typing import Annotated, Any, Literal
from urllib.parse import parse_qsl
from uuid import UUID
from zoneinfo import ZoneInfo

from fastapi import APIRouter, Depends, Request
from fastapi.responses import HTMLResponse, PlainTextResponse, RedirectResponse

from todo_server.clock import utc_now
from todo_server.identity import COOKIE_MAX_AGE, CurrentUser, remember_user
from todo_server.models import (
    Behaviour,
    Completion,
    CompletionSource,
    Task,
    TaskStatus,
    User,
    Waiting,
)
from todo_server.scheduling import first_occurrences
from todo_server.services import tasks as task_service
from todo_server.services.users import InvalidUserName, add_user
from todo_server.typed_dates import read_typed_date, write_typed_date
from todo_server.web.forms import fill_task_form, read_date, read_moment, read_task_form
from todo_server.web.views import (
    TaskView,
    WeekView,
    describe_day,
    describe_notice,
    lay_out_timeline,
    lay_out_week,
    next_days,
    view_history,
    view_task,
)

router = APIRouter(include_in_schema=False)

DATED = (Behaviour.ONCE, Behaviour.RECURRING)
HISTORY_SHOWN = 8  # the rest is folded away
THEMES = ("light", "dark")  # anything else follows the device


async def _form(request: Request) -> dict[str, str]:
    """A submitted HTML form. (FastAPI's own form support needs an extra dependency.)"""
    body = (await request.body()).decode("utf-8", errors="replace")
    return dict(parse_qsl(body, keep_blank_values=True))


Form = Annotated[dict[str, str], Depends(_form)]


def _page(
    request: Request, template: str, user: User, *, status_code: int = 200, **context: Any
) -> HTMLResponse:
    """Render a full page, including what the menu in base.html needs."""
    with request.app.state.db.unit_of_work() as uow:
        users = uow.users.list()
    return request.app.state.templates.TemplateResponse(
        request,
        template,
        {
            "current_user": user,
            "users": users,
            "theme": _theme(request),
            "compact": _compact(request),
            **context,
        },
        status_code=status_code,
    )


def _theme_cookie(request: Request) -> str:
    return f"todo_theme_{request.app.state.settings.channel}"


def _theme(request: Request) -> str | None:
    theme = request.cookies.get(_theme_cookie(request))
    return theme if theme in THEMES else None


def _view_cookie(request: Request) -> str:
    return f"todo_view_{request.app.state.settings.channel}"


def _compact(request: Request) -> bool:
    """On a wide screen, show the list and the week together. Phones ignore it."""
    return request.cookies.get(_view_cookie(request)) == "compact"


def _local_now(user: User) -> datetime:
    return utc_now().astimezone(task_service.user_timezone(user))


def _view(task: Task, user: User, now: datetime, latest: Completion | None = None) -> TaskView:
    stale = task_service.needs_doing(task, user, now)
    return view_task(task, now, task_service.user_timezone(user), stale=stale, latest=latest)


def _notice(request: Request, user: User, now: datetime) -> dict[str, Any] | None:
    """What the last action did, from `?did=done&task=<id>` on the page it led to."""
    try:
        task_id = UUID(request.query_params.get("task", ""))
        with request.app.state.db.unit_of_work() as uow:
            task = task_service.get_task(uow, user, task_id, now=now)
            latest = task_service.list_history(uow, user, task_id, now=now, limit=1)
    except (ValueError, task_service.TaskNotFound):
        return None
    did = request.query_params.get("did", "")
    text = describe_notice(did, _view(task, user, now))
    undo = latest[0] if latest and did in ("done", "skipped") else None
    if not text:
        return None
    was = request.query_params.get("was") if did == "moved" else None
    return {"text": text, "task": task, "undo": undo, "did": did, "was": was}


def _after(url: str, did: str, task_id: UUID) -> RedirectResponse:
    """Go to a page that says what was just done."""
    return RedirectResponse(f"{url}?did={did}&task={task_id}", status_code=303)


def _week(request: Request, views: list[TaskView], now: datetime, tz: ZoneInfo) -> WeekView:
    """The week from `?from=`, or from today."""
    today = now.astimezone(tz).date()
    try:
        start = date.fromisoformat(request.query_params.get("from", ""))
    except ValueError:
        start = today
    if start.year > 2999:
        start = today
    return lay_out_week(lay_out_timeline(views, now, tz), start, today)


def _tasks_page(request: Request, user: User) -> HTMLResponse:
    now, tz = utc_now(), task_service.user_timezone(user)
    with request.app.state.db.unit_of_work() as uow:
        tasks = task_service.list_tasks(uow, user, now=now)
        done_today = task_service.list_done_today(uow, user, now=now)
    views = [_view(task, user, now) for task in tasks if task.behaviour is not Behaviour.SOMEDAY]
    active = [view for view in views if view.task.status is TaskStatus.ACTIVE]
    done = [view for view in views if view.task.status is TaskStatus.DONE]
    done.sort(key=lambda view: (view.task.updated_at, view.task.id), reverse=True)
    habits = [view for view in active if view.task.behaviour is Behaviour.HABIT]
    habits.sort(key=lambda view: view.task.last_done_at or view.task.created_at)
    dated = [view for view in active if view.task.behaviour in DATED]
    current = [view for view in dated if not view.later] + [view for view in habits if view.stale]
    rest = [view for view in current if not view.task.important]
    return _page(
        request,
        "tasks.html",
        user,
        important=[view for view in current if view.task.important],
        today=[view for view in rest if view.today],
        stale_habits=[view for view in rest if view.stale],
        coming_up=[view for view in rest if view.task.due and not view.today],
        any_time=[view for view in rest if not view.task.due and not view.stale],
        fresh_habits=[view for view in habits if not view.stale],
        done_today=[(view_history(entry, now, tz), task) for entry, task in done_today],
        notice=_notice(request, user, now),
        later_tasks=[view for view in dated if view.later],
        waiting_tasks=[view for view in views if view.waiting],
        done_tasks=done,
        week=_week(request, active, now, tz) if _compact(request) else None,
        days=next_days((view.task for view in active), now, tz),
        today_date=now.astimezone(tz).date(),
    )


def _timeline_page(request: Request, user: User) -> HTMLResponse:
    """Everything with a day, in order, and routines on the day they come round again."""
    now, tz = utc_now(), task_service.user_timezone(user)
    with request.app.state.db.unit_of_work() as uow:
        tasks = task_service.list_tasks(uow, user, now=now)
    active = [task for task in tasks if task.status is TaskStatus.ACTIVE]
    views = [_view(task, user, now) for task in active]
    return _page(
        request,
        "timeline.html",
        user,
        stops=lay_out_timeline(views, now, tz),
        week=_week(request, views, now, tz),
        notice=_notice(request, user, now),
        days=next_days(active, now, tz),
        today_date=now.astimezone(tz).date(),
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
        notice=_notice(request, user, now),
        projects=[view for view in views if view.task.status is TaskStatus.ACTIVE],
        on_hold=[view for view in views if view.waiting],
        finished=[view for view in views if view.task.status is TaskStatus.DONE],
    )


def _list_url(behaviour: Behaviour) -> str:
    """The page that lists this kind of task."""
    return "/projects" if behaviour is Behaviour.SOMEDAY else "/"


def _back_url(form: dict[str, str], behaviour: Behaviour) -> str:
    """The page a button was on, for the lists of tasks."""
    return "/timeline" if form.get("back") == "timeline" else _list_url(behaviour)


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
            tasks = task_service.list_tasks(uow, user, now=now)
    except task_service.TaskNotFound:
        return RedirectResponse("/", status_code=303)
    return _page(
        request,
        "task.html",
        user,
        status_code=status_code,
        task=task,
        hold=_hold_values(task, tz),
        notice=_notice(request, user, now),
        history_shown=HISTORY_SHOWN,
        list_url=_list_url(task.behaviour),
        local_now=f"{now.astimezone(tz):%Y-%m-%dT%H:%M}",
        view=_view(task, user, now),
        history=[view_history(entry, now, tz) for entry in history],
        days=next_days((t for t in tasks if t.status is TaskStatus.ACTIVE), now, tz),
        today_date=now.astimezone(tz).date(),
        **context,
    )


def _form_page(
    request: Request,
    user: User,
    values: dict[str, str],
    *,
    task: Task | None = None,
    error: str | None = None,
) -> HTMLResponse:
    """The form for a new task, or for changing `task`."""
    someday = values.get("behaviour") == Behaviour.SOMEDAY
    back = values.get("back") or request.query_params.get("back")
    return _page(
        request,
        "task_form.html",
        user,
        status_code=422 if error else 200,
        values=values,
        task=task,
        error=error,
        back="timeline" if back == "timeline" else None,
        list_url=_list_url(Behaviour.SOMEDAY if someday else Behaviour.ONCE),
    )


@router.get("/", response_class=HTMLResponse)
def index(request: Request, user: CurrentUser) -> HTMLResponse:
    return _tasks_page(request, user)


@router.get("/timeline", response_class=HTMLResponse)
def timeline(request: Request, user: CurrentUser) -> HTMLResponse:
    return _timeline_page(request, user)


@router.get("/projects", response_class=HTMLResponse)
def projects(request: Request, user: CurrentUser) -> HTMLResponse:
    return _projects_page(request, user)


# Every task action redirects to the full page, so it works as a plain form post.
# With htmx, the page's own attributes pick out just the parts to swap in.


@router.get("/tasks/new", response_class=HTMLResponse)
def new_task(request: Request, user: CurrentUser, kind: Behaviour = Behaviour.ONCE) -> HTMLResponse:
    values = fill_task_form(task_service.TaskDetails(title="", behaviour=kind))
    return _form_page(request, user, values)


@router.post("/tasks/new", response_model=None)
def create_task(request: Request, form: Form, user: CurrentUser) -> HTMLResponse | RedirectResponse:
    try:
        with request.app.state.db.unit_of_work() as uow:
            task = task_service.create_task(
                uow, user, read_task_form(form, now=_local_now(user)), now=utc_now()
            )
    except task_service.InvalidTask as error:
        return _form_page(request, user, form, error=str(error))
    return _after(_back_url(form, task.behaviour), "added", task.id)


@router.get("/tasks/when")
def explain_typed_date(user: CurrentUser, when: str = "") -> PlainTextResponse:
    """What the form takes a typed date to mean. Empty while it can't tell."""
    try:
        return PlainTextResponse(write_typed_date(*read_typed_date(when, _local_now(user))))
    except ValueError:
        return PlainTextResponse("")


@router.get("/tasks/repeats")
def explain_repeat(request: Request, user: CurrentUser) -> PlainTextResponse:
    """The first few dates of the schedule on the form. Empty while it can't tell."""
    now = _local_now(user)
    try:
        details = read_task_form(request.query_params, now=now)
        if details.repeat_rule is None:
            return PlainTextResponse("")
        start = details.due_date or now.date()
        dues = first_occurrences(details.repeat_rule, start, now, now.tzinfo, 3)
    except (task_service.InvalidTask, ValueError, OverflowError):
        return PlainTextResponse("")
    days = [describe_day(due.at.astimezone(now.tzinfo).date(), now.date()) for due in dues]
    return PlainTextResponse(", ".join(days))


@router.get("/tasks/{task_id}/edit", response_model=None)
def edit_form(
    request: Request, user: CurrentUser, task_id: UUID
) -> HTMLResponse | RedirectResponse:
    try:
        with request.app.state.db.unit_of_work() as uow:
            task = task_service.get_task(uow, user, task_id, now=utc_now())
    except task_service.TaskNotFound:
        return RedirectResponse("/", status_code=303)
    values = fill_task_form(task_service.details_of(task, user))
    return _form_page(request, user, values, task=task)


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
            details = read_task_form(form, now=_local_now(user), current=current)
            task_service.edit_task(uow, user, task_id, details, now=utc_now())
            url = f"{_back_url(form, details.behaviour)}?did=saved&task={task_id}"
    except task_service.InvalidTask as error:
        return _form_page(request, user, form, task=task, error=str(error))
    return RedirectResponse(url, status_code=303)


@router.post("/tasks/{task_id}/move", response_model=None)
def move_task(
    request: Request, form: Form, user: CurrentUser, task_id: UUID
) -> HTMLResponse | RedirectResponse:
    """To one of the days on offer, or the picked date. `was` is the way back."""
    url = page = _back_url(form, Behaviour.ONCE)
    try:
        with suppress(task_service.TaskNotFound), request.app.state.db.unit_of_work() as uow:
            day = read_date(form, "day") or read_date(form, "date")
            if day is None and "undo" not in form:
                raise task_service.InvalidTask("Choose a date.")
            task_service.move_task(uow, user, task_id, day, now=utc_now())
            url = f"{page}?did=undone&task={task_id}"
            if "undo" not in form:
                was = read_date(form, "was")
                url = f"{page}?did=moved&task={task_id}&was={was or ''}"
    except task_service.InvalidTask as error:
        return _task_page(request, user, task_id, status_code=422, action_error=str(error))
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
    return _after(f"/tasks/{task_id}", "logged", task_id)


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
            url = _back_url(form, task.behaviour)
            if action in ("complete", "skip") and _already_moved_on(task, form, now, tz):
                # A double click still says what the first one did.
                if task.last_done_at and now - task.last_done_at < timedelta(seconds=3):
                    url = f"{url}?did=done&task={task_id}"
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
                        done_at=_done_at(form, now, tz),
                    )
                    url = f"{url}?did=done&task={task_id}"
                case "skip":
                    task_service.skip_task(
                        uow, user, task_id, now=now, source=CompletionSource.WEB, note=note
                    )
                    url = f"{url}?did=skipped&task={task_id}"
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


def _done_at(form: Form, now: datetime, tz: ZoneInfo) -> datetime | None:
    """When it was done, if not just now: "3 hours ago" from a button, or a day and time."""
    if ago := form.get("hours_ago"):
        if ago not in ("1", "3", "12", "24"):
            raise task_service.InvalidTask("Enter the day and time it was done.")
        return now - timedelta(hours=int(ago))
    return read_moment(form, "done_at", tz)


def _already_moved_on(task: Task, form: Form, now: datetime, tz: ZoneInfo) -> bool:
    """Was this button for an earlier turn of a recurring task, or a double click on a habit?

    Pages send the due time they were showing, so that a double click, or a page
    left open since yesterday, can't tick off the next turn as well.
    """
    if task.behaviour is Behaviour.HABIT:
        if task.last_done_at is None:
            return False
        done_at = _done_at(form, now, tz) or now
        return abs(done_at - task.last_done_at) < timedelta(seconds=3)
    return (
        task.behaviour is Behaviour.RECURRING
        and "due" in form
        and form["due"] != str(task.next_due or "")
    )


@router.post("/tasks/{task_id}/completions/{completion_id}/undo", response_model=None)
def undo_completion(
    request: Request, form: Form, user: CurrentUser, task_id: UUID, completion_id: UUID
) -> HTMLResponse | RedirectResponse:
    """`back` returns to the list it was undone from, for the Undo in the message there."""
    url = f"/tasks/{task_id}"
    # An entry that is no longer the latest needs no error either: the fresh page shows why.
    with (
        suppress(task_service.TaskNotFound, task_service.InvalidTask),
        request.app.state.db.unit_of_work() as uow,
    ):
        task = task_service.get_task(uow, user, task_id, now=utc_now())
        if form.get("back"):
            url = _back_url(form, task.behaviour)
        task_service.undo_completion(uow, user, task_id, completion_id, now=utc_now())
        url = f"{url}?did=undone&task={task_id}"
    return RedirectResponse(url, status_code=303)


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
        return _page(
            request,
            "settings.html",
            user,
            status_code=422,
            add_user_error=str(error),
            add_user_name=name,
        )
    return RedirectResponse("/settings", status_code=303)


@router.get("/settings", response_class=HTMLResponse)
def show_settings(request: Request, user: CurrentUser) -> HTMLResponse:
    return _page(request, "settings.html", user)


@router.post("/settings/theme")
def pick_theme(request: Request, form: Form) -> RedirectResponse:
    """Light, dark, or the same as the device. Remembered in this browser."""
    response = RedirectResponse("/settings", status_code=303)
    if form.get("theme") in THEMES:
        response.set_cookie(
            _theme_cookie(request),
            form["theme"],
            max_age=COOKIE_MAX_AGE,
            httponly=True,
            samesite="lax",
        )
    else:
        response.delete_cookie(_theme_cookie(request))
    return response


@router.post("/settings/view")
def pick_view(request: Request, form: Form) -> RedirectResponse:
    """How wide screens are laid out. Remembered in this browser."""
    response = RedirectResponse("/settings", status_code=303)
    if form.get("view") == "compact":
        response.set_cookie(
            _view_cookie(request),
            "compact",
            max_age=COOKIE_MAX_AGE,
            httponly=True,
            samesite="lax",
        )
    else:
        response.delete_cookie(_view_cookie(request))
    return response
