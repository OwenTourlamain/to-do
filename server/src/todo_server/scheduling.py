"""When tasks are due: pure functions, with no storage and no clock of their own.

Dates and times of day are local to a timezone, so "09:00" survives clock changes;
the results are UTC. The cases in tests/fixtures/scheduling.json are plain data, so
another implementation of these rules can be checked against them too.
"""

from datetime import UTC, date, datetime, time
from zoneinfo import ZoneInfo

from todo_server.models import Due


def due_on(day: date, at: time | None, tz: ZoneInfo) -> Due:
    """Due on a day, or at a time on that day. All-day dues are stored as local midnight."""
    local = datetime.combine(day, at or time(), tzinfo=tz)
    return Due(at=local.astimezone(UTC), all_day=at is None)


def local_parts(due: Due, tz: ZoneInfo) -> tuple[date, time | None]:
    """The day and time of day that `due_on` would turn back into `due`."""
    local = due.at.astimezone(tz)
    return local.date(), None if due.all_day else local.time()


def is_overdue(due: Due, now: datetime, tz: ZoneInfo) -> bool:
    """A timed task is overdue once its time passes; an all-day one when its day is over."""
    if due.all_day:
        return now.astimezone(tz).date() > due.at.astimezone(tz).date()
    return now > due.at
