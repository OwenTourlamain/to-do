"""Wording for the web UI: dates as people say them."""

from dataclasses import dataclass
from datetime import date, datetime, timedelta
from zoneinfo import ZoneInfo

from todo_server.models import Completion, CompletionKind, Due, Task, TriggerKind
from todo_server.scheduling import Interval, is_overdue, split_rule_time
from todo_server.web.repeats import describe_rule


@dataclass(frozen=True, kw_only=True)
class TaskView:
    """A task plus the words that describe it at the moment."""

    task: Task
    due: str | None
    overdue: bool
    later: bool  # not due until after today
    repeats: str | None
    habit: str | None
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
    return TaskView(
        task=task,
        due=describe_due(task.due, now, tz) if task.due else None,
        overdue=task.due is not None and is_overdue(task.due, now, tz),
        later=task.due is not None and task.due.at.astimezone(tz).date() > today,
        repeats=_describe_repeat(task),
        habit=_describe_habit(task, today, tz),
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


def _describe_habit(task: Task, today: date, tz: ZoneInfo) -> str | None:
    if task.target_interval is None:
        return None
    aim = f"aim for every {describe_interval(Interval.parse(task.target_interval))}"
    aim = aim.replace("every 1 ", "every ")
    if task.last_done_at is None:
        return f"Not done yet, {aim}"
    days = (today - task.last_done_at.astimezone(tz).date()).days
    ago = {0: "today", 1: "yesterday"}.get(days, f"{days} days ago")
    return f"Last done {ago}, {aim}"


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
