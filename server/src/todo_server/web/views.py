"""Wording for the web UI: dates as people say them."""

from dataclasses import dataclass
from datetime import date, datetime, timedelta
from zoneinfo import ZoneInfo

from todo_server.models import Due, Task
from todo_server.scheduling import is_overdue


@dataclass(frozen=True, kw_only=True)
class TaskView:
    """A task plus the words that describe it at the moment."""

    task: Task
    due: str | None
    overdue: bool


def view_task(task: Task, now: datetime, tz: ZoneInfo) -> TaskView:
    return TaskView(
        task=task,
        due=describe_due(task.due, now, tz) if task.due else None,
        overdue=task.due is not None and is_overdue(task.due, now, tz),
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
