"""Domain entities: plain, immutable dataclasses with no knowledge of storage.

Change one with `dataclasses.replace(entity, field=value)`. All datetimes are
timezone-aware and in UTC.
"""

from dataclasses import dataclass, field
from datetime import datetime
from typing import Any
from uuid import UUID

from todo_server.models.enums import (
    Behaviour,
    CompletionKind,
    CompletionSource,
    TaskStatus,
    TriggerKind,
    UserRole,
)


@dataclass(frozen=True, kw_only=True)
class User:
    id: UUID
    name: str
    role: UserRole
    timezone: str
    created_at: datetime
    updated_at: datetime


@dataclass(frozen=True, kw_only=True)
class Due:
    """When something is due: a moment, or a whole day (`at` is then that day's local midnight)."""

    at: datetime
    all_day: bool


@dataclass(frozen=True, kw_only=True)
class Waiting:
    """What a waiting task waits for. When `until` passes, it goes back to being active."""

    reason: str | None = None
    until: datetime | None = None


@dataclass(frozen=True, kw_only=True)
class Trigger:
    """One thing that can make a task due. `config` depends on `kind`."""

    id: UUID
    kind: TriggerKind
    config: dict[str, Any] = field(default_factory=dict)
    timezone: str | None = None


@dataclass(frozen=True, kw_only=True)
class Task:
    id: UUID
    title: str
    notes: str | None
    behaviour: Behaviour
    status: TaskStatus
    created_by: UUID
    created_at: datetime
    updated_at: datetime
    triggers: tuple[Trigger, ...] = ()
    next_due: datetime | None = None
    next_due_all_day: bool = False
    last_done_at: datetime | None = None
    target_interval: str | None = None  # how often a habit should be done, such as P2D
    show_days_before: int | None = None  # bring it to attention this long before it is due
    important: bool = False
    fixed_date: bool = False  # its date can't be moved, as with a bill or a bin day
    next_step: str | None = None  # what to do next on a long-term project
    waiting: Waiting | None = None  # set while the status is waiting

    @property
    def due(self) -> Due | None:
        if self.next_due is None:
            return None
        return Due(at=self.next_due, all_day=self.next_due_all_day)


@dataclass(frozen=True, kw_only=True)
class Completion:
    id: UUID
    task_id: UUID
    user_id: UUID
    kind: CompletionKind
    source: CompletionSource
    at: datetime
    note: str | None = None
    due: Due | None = None  # the due time this was for
