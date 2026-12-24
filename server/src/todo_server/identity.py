"""Who is making this request? The only place that decides, for the web UI and the API.

Routes take a `CurrentUser` parameter. For now the user is whoever was picked in
this browser, with no proof: this is NOT authentication. When real login arrives,
`current_user` changes and the routes that use it don't.
"""

from typing import Annotated
from uuid import UUID

from fastapi import Depends, Request, Response

from todo_server.config import Settings
from todo_server.models import User
from todo_server.services.users import user_or_default

COOKIE_MAX_AGE = 400 * 24 * 60 * 60  # the longest browsers allow


def _cookie_name(settings: Settings) -> str:
    # Browsers share cookies between ports on one host, so keep each environment's apart.
    return f"todo_user_{settings.channel}"


def current_user(request: Request) -> User:
    try:
        user_id = UUID(request.cookies.get(_cookie_name(request.app.state.settings), ""))
    except ValueError:
        user_id = None
    with request.app.state.db.unit_of_work() as uow:
        return user_or_default(uow, user_id)


CurrentUser = Annotated[User, Depends(current_user)]


def remember_user(request: Request, response: Response, user: User) -> None:
    response.set_cookie(
        _cookie_name(request.app.state.settings),
        str(user.id),
        max_age=COOKIE_MAX_AGE,
        httponly=True,
        samesite="lax",
    )
