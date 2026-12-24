"""Web UI routes."""

from typing import Annotated, Any
from urllib.parse import parse_qsl
from uuid import UUID

from fastapi import APIRouter, Depends, Request
from fastapi.responses import HTMLResponse, RedirectResponse

from todo_server.clock import utc_now
from todo_server.identity import CurrentUser, remember_user
from todo_server.models import User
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


@router.get("/", response_class=HTMLResponse)
def index(request: Request, user: CurrentUser) -> HTMLResponse:
    return _page(request, "index.html", user)


@router.get("/hello", response_class=HTMLResponse)
def hello(request: Request, user: CurrentUser) -> HTMLResponse:
    now = utc_now().astimezone(request.app.state.settings.timezone)
    return request.app.state.templates.TemplateResponse(
        request, "_hello.html", {"now": now, "current_user": user}
    )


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
            "index.html",
            user,
            status_code=422,
            add_user_error=str(error),
            add_user_name=name,
        )
    return RedirectResponse("/", status_code=303)
