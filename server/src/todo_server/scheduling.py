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

from dateutil.rrule import rrule, rrulestr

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


# Not hourly or faster: those are intervals after completion, or a daily rule with BYHOUR.
_RULE_FREQUENCIES = {"DAILY", "WEEKLY", "MONTHLY", "YEARLY"}
_RULE_PARTS = {
    *("FREQ", "INTERVAL", "COUNT", "UNTIL", "WKST"),
    *("BYDAY", "BYMONTHDAY", "BYYEARDAY", "BYWEEKNO", "BYMONTH", "BYSETPOS", "BYHOUR", "BYMINUTE"),
}
MAX_RULE_LENGTH = 200


def split_rule(rule: str) -> dict[str, str]:
    """An iCalendar recurrence rule (RRULE) as its parts, in order. Only checks its shape."""
    parts: dict[str, str] = {}
    for part in rule.strip().upper().removeprefix("RRULE:").split(";"):
        name, _, value = part.partition("=")
        if name not in _RULE_PARTS or name in parts or not value or len(rule) > MAX_RULE_LENGTH:
            raise ValueError(f"not a supported repeat rule: {rule!r}")
        parts[name] = value
    if parts.get("FREQ") not in _RULE_FREQUENCIES:
        raise ValueError("a repeat rule needs FREQ to be daily, weekly, monthly or yearly")
    return parts


def join_rule(parts: dict[str, str]) -> str:
    return ";".join(f"{name}={value}" for name, value in parts.items())


def split_rule_time(rule: str) -> tuple[str, time | None]:
    """Take the time of day out of a rule, if it has exactly one."""
    parts = split_rule(rule)
    hour, minute = parts.get("BYHOUR", ""), parts.get("BYMINUTE", "0")
    if not (hour.isdecimal() and minute.isdecimal()):
        return join_rule(parts), None
    at = time(int(hour), int(minute))
    return join_rule({k: v for k, v in parts.items() if k not in ("BYHOUR", "BYMINUTE")}), at


def add_rule_time(rule: str, at: time | None) -> str:
    """The opposite of `split_rule_time`."""
    if at is None:
        return rule
    return join_rule(split_rule(rule) | {"BYHOUR": str(at.hour), "BYMINUTE": str(at.minute)})


def _occurrences(rule: str, start: date) -> rrule:
    """The rule in local wall-clock time. Raises ValueError if it makes no sense."""
    parts = split_rule(rule)
    if any(not parts.get(name, "1").strip("0").isdecimal() for name in ("INTERVAL", "COUNT")):
        raise ValueError("INTERVAL and COUNT must be at least 1")
    if "COUNT" in parts and "UNTIL" in parts:
        raise ValueError("use COUNT or UNTIL, not both")
    if "BYMINUTE" in parts and "BYHOUR" not in parts:
        raise ValueError("BYMINUTE needs BYHOUR")
    if not re.fullmatch(r"(\d{8}(T\d{6})?)?", parts.get("UNTIL", "")):
        raise ValueError("write UNTIL as a local date, such as 20271231")
    return rrulestr(join_rule(parts), dtstart=datetime.combine(start, time()))


def next_occurrence(rule: str, start: date, after: datetime, tz: ZoneInfo) -> Due | None:
    """The first time the rule asks for later than `after`, or None if it has ended.

    `start` anchors rules such as "every 2 weeks". Rules without BYHOUR are for whole days.
    """
    all_day = "BYHOUR" not in split_rule(rule)
    # Start looking a little early, as local times can repeat or be skipped when clocks change.
    earliest = after.astimezone(tz).replace(tzinfo=None) - timedelta(hours=3)
    for local in _occurrences(rule, start).xafter(earliest, inc=True):
        due = due_on(local.date(), None if all_day else local.time(), tz)
        if due.at > after:
            return due
    return None


def first_occurrence(rule: str, start: date, now: datetime, tz: ZoneInfo) -> Due | None:
    """When a new schedule is first due: from `start` on, leaving out times already gone."""
    begin = due_on(start, None, tz).at
    if "BYHOUR" in split_rule(rule):
        begin = max(begin, now)
    else:
        begin = max(begin, due_on(now.astimezone(tz).date(), None, tz).at)
    return next_occurrence(rule, start, begin - timedelta(microseconds=1), tz)


def first_occurrences(rule: str, start: date, now: datetime, tz: ZoneInfo, count: int) -> list[Due]:
    """The first few times a new schedule is due. Fewer if it ends."""
    found = []
    due = first_occurrence(rule, start, now, tz)
    while due and len(found) < count:
        found.append(due)
        due = next_occurrence(rule, start, due.at, tz)
    return found


def next_due(
    triggers: tuple[Trigger, ...], *, done_at: datetime, due: Due | None = None
) -> Due | None:
    """When a recurring task is next due, having just been done or skipped.

    `due` is the turn that this was for, which may still be in the future.

    The soonest of what its triggers ask for; None if none of them can say.
    """
    dues = [_next_for_trigger(trigger, done_at, due) for trigger in triggers]
    return min((found for found in dues if found), key=lambda found: found.at, default=None)


def _next_for_trigger(trigger: Trigger, done_at: datetime, due: Due | None) -> Due | None:
    if trigger.kind is TriggerKind.SCHEDULE:
        return next_occurrence(
            trigger.config["rrule"],
            date.fromisoformat(trigger.config["start"]),
            max(done_at, due.at) if due else done_at,
            ZoneInfo(trigger.timezone or "UTC"),
        )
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
