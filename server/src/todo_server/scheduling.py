"""When tasks are due: pure functions, with no storage and no clock of their own.

Dates and times of day are local to a timezone, so "09:00" survives clock changes;
the results are UTC. The cases in tests/fixtures/scheduling.json are plain data, so
another implementation of these rules can be checked against them too.
"""

import calendar
import re
from dataclasses import dataclass
from datetime import UTC, date, datetime, time, timedelta
from enum import StrEnum
from typing import Self
from zoneinfo import ZoneInfo

from todo_server.models import Due, Trigger, TriggerKind


class IntervalUnit(StrEnum):
    HOURS = "hours"
    DAYS = "days"
    WEEKS = "weeks"
    MONTHS = "months"
    YEARS = "years"


_DESIGNATORS = {
    "H": IntervalUnit.HOURS,
    "D": IntervalUnit.DAYS,
    "W": IntervalUnit.WEEKS,
    "M": IntervalUnit.MONTHS,
    "Y": IntervalUnit.YEARS,
}


@dataclass(frozen=True)
class Interval:
    """A whole number of one unit, written as an ISO 8601 duration: P3D, P2W, P1M, PT6H."""

    count: int
    unit: IntervalUnit

    @classmethod
    def parse(cls, text: str) -> Self:
        match = re.fullmatch(r"P([1-9][0-9]{0,2})([DWMY])|PT([1-9][0-9]{0,2})(H)", text)
        if not match:
            raise ValueError(f"not a supported interval: {text!r}")
        count, designator = [group for group in match.groups() if group]
        return cls(int(count), _DESIGNATORS[designator])

    def __str__(self) -> str:
        designator = next(d for d, unit in _DESIGNATORS.items() if unit is self.unit)
        return f"P{'T' if designator == 'H' else ''}{self.count}{designator}"

    def after_day(self, day: date) -> date:
        """The day this long after `day`, or the month's last day if the month is too short."""
        match self.unit:
            case IntervalUnit.DAYS:
                return day + timedelta(days=self.count)
            case IntervalUnit.WEEKS:
                return day + timedelta(weeks=self.count)
            case IntervalUnit.MONTHS | IntervalUnit.YEARS:
                months = self.count * (12 if self.unit is IntervalUnit.YEARS else 1)
                year, month = divmod(day.year * 12 + day.month - 1 + months, 12)
                last = calendar.monthrange(year, month + 1)[1]
                return date(year, month + 1, min(day.day, last))
            case IntervalUnit.HOURS:
                raise ValueError("hours can't be added to a day")


def due_after(interval: Interval, moment: datetime, at: time | None, tz: ZoneInfo) -> Due:
    """Due an interval after `moment`: at a time of day, or all day unless counted in hours."""
    if interval.unit is IntervalUnit.HOURS:
        due = moment.astimezone(UTC) + timedelta(hours=interval.count)
        return Due(at=due.replace(second=0, microsecond=0), all_day=False)
    return due_on(interval.after_day(moment.astimezone(tz).date()), at, tz)


def is_stale(
    interval: Interval, last_done_at: datetime | None, now: datetime, tz: ZoneInfo
) -> bool:
    """Is it time to do a habit again? One that has never been done always is."""
    return last_done_at is None or now >= due_after(interval, last_done_at, None, tz).at


def next_due(triggers: tuple[Trigger, ...], *, done_at: datetime) -> Due | None:
    """When a recurring task is next due, having just been done or skipped.

    The soonest of what its triggers ask for; None if none of them can say.
    """
    dues = [_next_for_trigger(trigger, done_at) for trigger in triggers]
    return min((due for due in dues if due), key=lambda due: due.at, default=None)


def _next_for_trigger(trigger: Trigger, done_at: datetime) -> Due | None:
    if trigger.kind is not TriggerKind.AFTER_COMPLETION:
        return None
    at = trigger.config.get("time")
    return due_after(
        Interval.parse(trigger.config["interval"]),
        done_at,
        time.fromisoformat(at) if at else None,
        ZoneInfo(trigger.timezone or "UTC"),
    )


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
