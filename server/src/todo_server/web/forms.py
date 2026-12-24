"""Turn the task form's text fields into task details, and back."""

from collections.abc import Mapping
from datetime import date, time

from todo_server.models import Behaviour
from todo_server.scheduling import Interval, IntervalUnit
from todo_server.services.tasks import InvalidTask, TaskDetails


def read_task_form(form: Mapping[str, str]) -> TaskDetails:
    """Fields that the chosen kind of task doesn't use are hidden on the form, so ignore them."""
    try:
        behaviour = Behaviour(form.get("behaviour", Behaviour.ONCE))
    except ValueError as error:
        raise InvalidTask("Choose a kind of task.") from error
    due_date = due_time = None
    if behaviour in (Behaviour.ONCE, Behaviour.RECURRING):
        due_date = read_date(form, "due_date")
        due_time = _parse(time, form.get("due_time"), "Enter the time as hours:minutes.")
    return TaskDetails(
        title=form.get("title", ""),
        notes=form.get("notes"),
        behaviour=behaviour,
        due_date=due_date,
        due_time=due_time,
        repeat_after=_interval(form, "repeat") if behaviour is Behaviour.RECURRING else None,
        target_interval=_interval(form, "target") if behaviour is Behaviour.HABIT else None,
    )


def read_date(form: Mapping[str, str], name: str) -> date | None:
    return _parse(date, form.get(name), "Enter the date as year-month-day.")


def fill_task_form(details: TaskDetails) -> dict[str, str]:
    repeat = Interval.parse(details.repeat_after or "P1W")
    target = Interval.parse(details.target_interval or "P1D")
    return {
        "title": details.title,
        "notes": details.notes or "",
        "behaviour": details.behaviour,
        "due_date": details.due_date.isoformat() if details.due_date else "",
        "due_time": details.due_time.isoformat("minutes") if details.due_time else "",
        "repeat_count": str(repeat.count),
        "repeat_unit": repeat.unit,
        "target_count": str(target.count),
        "target_unit": target.unit,
    }


def _interval(form: Mapping[str, str], prefix: str) -> str:
    try:
        count = int(form.get(f"{prefix}_count", ""))
        return str(Interval(count, IntervalUnit(form.get(f"{prefix}_unit", ""))))
    except ValueError as error:
        raise InvalidTask("Choose how often: a whole number from 1 to 999.") from error


def _parse[T: (date, time)](kind: type[T], text: str | None, problem: str) -> T | None:
    if not text:
        return None
    try:
        return kind.fromisoformat(text)
    except ValueError as error:
        raise InvalidTask(problem) from error
