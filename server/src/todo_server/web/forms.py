"""Turn the task form's text fields into task details, and back."""

from collections.abc import Mapping
from datetime import date, time

from todo_server.services.tasks import InvalidTask, TaskDetails


def read_task_form(form: Mapping[str, str]) -> TaskDetails:
    return TaskDetails(
        title=form.get("title", ""),
        notes=form.get("notes"),
        due_date=_parse(date, form.get("due_date"), "Enter the date as year-month-day."),
        due_time=_parse(time, form.get("due_time"), "Enter the time as hours:minutes."),
    )


def fill_task_form(details: TaskDetails) -> dict[str, str]:
    return {
        "title": details.title,
        "notes": details.notes or "",
        "due_date": details.due_date.isoformat() if details.due_date else "",
        "due_time": details.due_time.isoformat("minutes") if details.due_time else "",
    }


def _parse[T: (date, time)](kind: type[T], text: str | None, problem: str) -> T | None:
    if not text:
        return None
    try:
        return kind.fromisoformat(text)
    except ValueError as error:
        raise InvalidTask(problem) from error
