"""Wording for the web UI: dates as people say them."""

from dataclasses import dataclass
from datetime import date, datetime, timedelta
from zoneinfo import ZoneInfo

from todo_server.models import Behaviour, Completion, CompletionKind, Due, Task, TriggerKind
from todo_server.scheduling import Interval, IntervalUnit, is_overdue, split_rule_time
from todo_server.web.repeats import describe_rule


@dataclass(frozen=True, kw_only=True)
class TaskView:
    """A task plus the words that describe it at the moment."""

    task: Task
    due: str | None
    overdue: bool
    today: bool  # due today, or before
    later: bool  # not due yet, nor soon enough to show early
    repeats: str | None
    last_done: str | None  # for habits: how long ago
    target: str | None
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
    return TaskView(
        task=task,
        due=_describe_when(task, days_left, now, tz),
        overdue=task.due is not None and is_overdue(task.due, now, tz),
        today=task.due is not None and days_left <= 0,
        later=days_left > (task.show_days_before or 0),
        repeats=_describe_repeat(task),
        last_done=_describe_last_done(task, now, tz),
        target=_describe_target(task),
        stale=stale,
        waiting=_describe_waiting(task, today, tz),
        latest=view_history(latest, now, tz) if latest else None,
    )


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
    return f"Aim for every {interval}".replace("every 1 ", "every ")


def _describe_last_done(task: Task, now: datetime, tz: ZoneInfo) -> str | None:
    if task.target_interval is None:
        return None
    if task.last_done_at is None:
        return "Not done yet"
    in_hours = Interval.parse(task.target_interval).unit is IntervalUnit.HOURS
    return describe_elapsed(task.last_done_at, now, tz, in_hours=in_hours)


def describe_elapsed(then: datetime, now: datetime, tz: ZoneInfo, *, in_hours: bool) -> str:
    """How long ago: real hours for the first two days, then days by the calendar.

    With `in_hours` the hours still count after that, as in "2 days 3 hours ago".
    """
    minutes = max(0, int((now - then).total_seconds() // 60))
    hours = minutes // 60
    if minutes < 1:
        return "Just now"
    if hours < 1:
        return f"{_count(minutes, 'minute')} ago"
    if hours < 48:
        return f"{_count(hours, 'hour')} ago"
    if in_hours:
        rest = f" {_count(hours % 24, 'hour')}" if hours % 24 else ""
        return f"{_count(hours // 24, 'day')}{rest} ago"
    return f"{(now.astimezone(tz).date() - then.astimezone(tz).date()).days} days ago"


def _count(number: int, unit: str) -> str:
    return f"{number} {unit}" if number == 1 else f"{number} {unit}s"


def _describe_repeat(task: Task) -> str | None:
    for trigger in task.triggers:
        if trigger.kind is TriggerKind.SCHEDULE:
            return describe_rule(split_rule_time(trigger.config["rrule"])[0])
        if trigger.kind is TriggerKind.AFTER_COMPLETION:
            interval = Interval.parse(trigger.config["interval"])
            return f"repeats {describe_interval(interval)} after it's done"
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


def _describe_when(task: Task, days_left: int, now: datetime, tz: ZoneInfo) -> str | None:
    """When it is due, with a countdown if it is only being shown early."""
    if task.due is None:
        return None
    text = describe_due(task.due, now, tz)
    if not 1 <= days_left <= (task.show_days_before or 0):
        return text
    return f"Due in {days_left} days, {text}" if days_left > 1 else f"Due {text.lower()}"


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
