"""Listing, adding and picking users."""

from datetime import datetime
from uuid import UUID

from todo_server.db import UnitOfWork
from todo_server.ids import uuid7
from todo_server.models import User, UserRole

MAX_NAME_LENGTH = 200


class InvalidUserName(ValueError):
    """The name can't be used. The message is suitable for showing to the user."""


def add_user(uow: UnitOfWork, name: str, *, now: datetime, timezone: str) -> User:
    name = " ".join(name.split())
    if not name:
        raise InvalidUserName("Enter a name.")
    if len(name) > MAX_NAME_LENGTH:
        raise InvalidUserName(f"Names can be up to {MAX_NAME_LENGTH} characters.")
    if any(name.casefold() == user.name.casefold() for user in uow.users.list()):
        raise InvalidUserName(f"There is already a user called {name}.")
    user = User(
        id=uuid7(),
        name=name,
        role=UserRole.MEMBER,
        timezone=timezone,
        created_at=now,
        updated_at=now,
    )
    uow.users.add(user)
    return user


def user_or_default(uow: UnitOfWork, user_id: UUID | None) -> User:
    """The user with this id, or the first user if it is missing or unknown."""
    user = uow.users.get(user_id) if user_id else None
    return user or uow.users.list()[0]
