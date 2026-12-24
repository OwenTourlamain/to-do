"""Wording for the web UI: dates as people say them."""

from collections import Counter
from collections.abc import Iterable
from dataclasses import dataclass, replace
from datetime import date, datetime, timedelta
from zoneinfo import ZoneInfo

from todo_server.models import Behaviour, Completion, CompletionKind, Due, Task, TriggerKind
from todo_server.scheduling import (
    Interval,
    IntervalUnit,
    due_after,
    due_on,
    is_overdue,
    next_due,
    split_rule_time,
)
from todo_server.web.repeats import describe_rule


@dataclass(frozen=True, kw_only=True)
class TaskView:
    """A task plus the words that describe it at the moment."""

    task: Task
    label: str | None  # the few words at the end of its row: how late, when due, or last done
    due: str | None
    due_day: date | None
    overdue: bool
    today: bool  # due today, or before
    later: bool  # not due yet, nor soon enough to show early
    repeats: str | None
    last_done: str | None  # for habits: how long ago
    target: str | None  # for habits: how often
    skip_to: str | None  # for repeating tasks: the day of the turn after this one
    movable: bool  # to another day
    stale: bool
    waiting: str | None
    latest: "HistoryView | None" = None  # the last entry in a project's log


def view_task(
    task: Task,
    now: datetime,
    tz: ZoneInfo,
    *,
    stale: bool = False,
    latest: Completion | None = None,
) -> TaskView:
    today = now.astimezone(tz).date()
    days_left = (task.due.at.astimezone(tz).date() - today).days if task.due else 0
    due = describe_due(task.due, now, tz) if task.due else None
    overdue = task.due is not None and is_overdue(task.due, now, tz)
    last_done = _describe_last_done(task, now, tz)
    return TaskView(
        task=task,
        label=_describe_lateness(-days_left, task.due, tz) if overdue else due or last_done,
        due=due,
        due_day=task.due.at.astimezone(tz).date() if task.due else None,
        overdue=overdue,
        today=task.due is not None and days_left <= 0,
        later=days_left > (task.show_days_before or 0),
        repeats=_describe_repeat(task),
        last_done=last_done,
        target=_describe_target(task),
        skip_to=_describe_turn_after(task, now, tz),
        movable=task.behaviour in (Behaviour.ONCE, Behaviour.RECURRING) and not task.fixed_date,
        stale=stale,
        waiting=_describe_waiting(task, today, tz),
        latest=view_history(latest, now, tz) if latest else None,
    )


def _describe_lateness(days: int, due: Due, tz: ZoneInfo) -> str:
    return f"{_count(days, 'day')} late" if days else f"Late, {due.at.astimezone(tz):%H:%M}"


def _describe_turn_after(task: Task, now: datetime, tz: ZoneInfo) -> str | None:
    if task.behaviour is not Behaviour.RECURRING:
        return None
    due = next_due(task.triggers, done_at=now, due=task.due)
    return describe_due(due, now, tz) if due else None


def _describe_waiting(task: Task, today: date, tz: ZoneInfo) -> str | None:
    if task.waiting is None:
        return None
    text = f"Waiting: {task.waiting.reason}" if task.waiting.reason else "On hold"
    if task.waiting.until is None:
        return text
    return f"{text}, until {describe_day(task.waiting.until.astimezone(tz).date(), today)}"


def _describe_target(task: Task) -> str | None:
    if task.target_interval is None:
        return None
    interval = describe_interval(Interval.parse(task.target_interval))
    return f"Every {interval}".replace("Every 1 ", "Every ")


def _describe_last_done(task: Task, now: datetime, tz: ZoneInfo) -> str | None:
    if task.target_interval is None:
        return None
    if task.last_done_at is None:
        return "Not done yet"
    in_hours = Interval.parse(task.target_interval).unit is IntervalUnit.HOURS
    return describe_elapsed(task.last_done_at, now, tz, in_hours=in_hours)


def describe_elapsed(then: datetime, now: datetime, tz: ZoneInfo, *, in_hours: bool) -> str:
    """How long ago. Days go by the calendar, so late last night is "Yesterday".

    With `in_hours` it counts real hours instead, as in "26 hours ago" or "2 days 3 hours ago".
    """
    minutes = max(0, int((now - then).total_seconds() // 60))
    hours = minutes // 60
    if minutes < 1:
        return "Just now"
    if hours < 1:
        return f"{_count(minutes, 'minute')} ago"
    days = (now.astimezone(tz).date() - then.astimezone(tz).date()).days
    if hours < 48 and (in_hours or days < 1):
        return f"{_count(hours, 'hour')} ago"
    if in_hours:
        rest = f" {_count(hours % 24, 'hour')}" if hours % 24 else ""
        return f"{_count(hours // 24, 'day')}{rest} ago"
    return "Yesterday" if days == 1 else f"{days} days ago"


def _count(number: int, unit: str) -> str:
    return f"{number} {unit}" if number == 1 else f"{number} {unit}s"


def _describe_repeat(task: Task) -> str | None:
    for trigger in task.triggers:
        if trigger.kind is TriggerKind.SCHEDULE:
            return describe_rule(split_rule_time(trigger.config["rrule"])[0])
        if trigger.kind is TriggerKind.AFTER_COMPLETION:
            interval = Interval.parse(trigger.config["interval"])
            return f"{describe_interval(interval)} after last done"
    return None


def describe_interval(interval: Interval) -> str:
    unit = str(interval.unit)
    return f"{interval.count} {unit}" if interval.count != 1 else f"1 {unit.removesuffix('s')}"


def describe_notice(did: str, view: TaskView) -> str:
    """Say what just happened to a task, for the message at the bottom of the page."""
    title = view.task.title
    match did:
        case "done" | "skipped" if view.task.behaviour is Behaviour.RECURRING and view.due:
            due = view.due[0].lower() + view.due[1:] if view.today else view.due
            return f"{did.capitalize()}: {title}. Next: {due}"
        case "done" | "skipped" | "saved":
            return f"{did.capitalize()}: {title}"
        case "added" if view.task.behaviour in (Behaviour.ONCE, Behaviour.RECURRING):
            return f"Added: {title}. {view.due or 'No due date'}"
        case "added":
            return f"Added: {title}"
        case "moved":
            return f"Moved: {title}. {view.due or 'No date'}"
        case "logged":
            return "Progress saved"
        case "undone":
            return f"Put back: {title}"
    return ""


@dataclass(frozen=True, kw_only=True)
class HistoryView:
    """A line of a task's history."""

    entry: Completion
    what: str
    when: str


def view_history(entry: Completion, now: datetime, tz: ZoneInfo) -> HistoryView:
    what = {
        CompletionKind.DONE: "Done",
        CompletionKind.SKIPPED: "Skipped",
        CompletionKind.MISSED: "Missed",
        CompletionKind.PROGRESS: "Progress",
    }[entry.kind]
    return HistoryView(
        entry=entry, what=what, when=describe_due(Due(at=entry.at, all_day=False), now, tz)
    )


@dataclass(frozen=True, kw_only=True)
class DayView:
    """A day that a task can be moved to, and how many tasks it already has."""

    day: date
    name: str
    tasks: int


def next_days(tasks: Iterable[Task], now: datetime, tz: ZoneInfo) -> list[DayView]:
    """The week from tomorrow on."""
    busy = Counter(task.due.at.astimezone(tz).date() for task in tasks if task.due)
    today = now.astimezone(tz).date()
    days = [today + timedelta(days=ahead) for ahead in range(1, 8)]
    return [DayView(day=day, name=f"{day:%a}", tasks=busy[day]) for day in days]


@dataclass(frozen=True, kw_only=True)
class Stop:
    """A day on the timeline, or everything that is late."""

    name: str
    views: list[TaskView]
    late: bool = False
    day: date | None = None


def lay_out_timeline(views: Iterable[TaskView], now: datetime, tz: ZoneInfo) -> list[Stop]:
    """Late tasks, then day by day: whole-day ones first, then by time.

    A routine goes on the day it comes round again, or today if that has passed. Tasks
    with no day at all are left out.
    """
    today = now.astimezone(tz).date()
    late: list[TaskView] = []
    days: dict[date, list[tuple[Due, TaskView]]] = {}
    for view in views:
        due = view.task.due or _next_time(view, now, tz)
        if due is None:
            continue
        if view.overdue:
            late.append(view)
            continue
        local = due.at.astimezone(tz)
        if not view.stale:  # one that is says how long it has been
            view = replace(view, label=None if due.all_day else f"{local:%H:%M}")
        days.setdefault(local.date(), []).append((due, view))
    late.sort(key=lambda view: view.task.due.at)
    stops = [Stop(name="Late", views=late, late=True)] if late else []
    for day, found in sorted(days.items()):
        found.sort(key=lambda pair: (not pair[0].all_day, pair[0].at))
        stops.append(
            Stop(name=describe_day(day, today), views=[view for _, view in found], day=day)
        )
    return stops


@dataclass(frozen=True, kw_only=True)
class WeekView:
    """Seven days of the timeline side by side, and the weeks to either side of them."""

    name: str
    days: list[Stop]
    before: date | None  # none, as nothing is due before today: it is late instead
    after: date


def lay_out_week(stops: Iterable[Stop], start: date, today: date) -> WeekView:
    start = max(start, today)
    found = {stop.day: stop.views for stop in stops}
    days = [start + timedelta(days=ahead) for ahead in range(7)]
    first = f"{start.day}" if start.month == days[-1].month else f"{start.day} {start:%B}"
    return WeekView(
        name=f"{first} to {days[-1].day} {days[-1]:%B}",
        days=[
            Stop(
                name="Today" if day == today else f"{day:%a} {day.day}",
                views=found.get(day, []),
                day=day,
            )
            for day in days
        ],
        before=max(start - timedelta(days=7), today) if start > today else None,
        after=start + timedelta(days=7),
    )


def _next_time(view: TaskView, now: datetime, tz: ZoneInfo) -> Due | None:
    task = view.task
    if task.target_interval is None:
        return None
    if view.stale or task.last_done_at is None:
        return due_on(now.astimezone(tz).date(), None, tz)
    return due_after(Interval.parse(task.target_interval), task.last_done_at, None, tz)


def describe_due(due: Due, now: datetime, tz: ZoneInfo) -> str:
    local = due.at.astimezone(tz)
    day = describe_day(local.date(), now.astimezone(tz).date())
    return day if due.all_day else f"{day}, {local:%H:%M}"


def describe_day(day: date, today: date) -> str:
    names = {-1: "Yesterday", 0: "Today", 1: "Tomorrow"}
    if name := names.get((day - today) // timedelta(days=1)):
        return name
    text = f"{day:%a} {day.day} {day:%b}"
    return text if day.year == today.year else f"{text} {day.year}"
