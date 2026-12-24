"""Turn the task form's text fields into task details, and back."""

from collections.abc import Mapping
from datetime import date, datetime
from zoneinfo import ZoneInfo

from todo_server.models import Behaviour
from todo_server.scheduling import Interval, IntervalUnit
from todo_server.services.tasks import InvalidTask, TaskDetails
from todo_server.typed_dates import read_typed_date, write_typed_date
from todo_server.web.repeats import WEEKDAYS, build_rule, fill_rule

_RULE_FIELDS = (
    *("repeat_mode", "repeat_count", "repeat_unit", "month_by"),
    *(f"day_{day}" for day in WEEKDAYS),
)
UNCLEAR_DATE = 'Enter a due date like "tomorrow 4pm", "Fri" or "28 Dec".'


def read_task_form(
    form: Mapping[str, str], *, now: datetime, current: TaskDetails | None = None
) -> TaskDetails:
    """Fields that the chosen kind of task doesn't use are hidden on the form, so ignore them.

    `now` is the user's local time. `current` is what the form was filled in from, when editing.
    """
    try:
        behaviour = Behaviour(form.get("behaviour", Behaviour.ONCE))
    except ValueError as error:
        raise InvalidTask("Choose a kind of task.") from error
    due_date = due_time = show_days_before = None
    fixed_date = False
    if behaviour in (Behaviour.ONCE, Behaviour.RECURRING):
        if when := form.get("when", "").strip():
            try:
                due_date, due_time = read_typed_date(when, now)
            except ValueError as error:
                raise InvalidTask(UNCLEAR_DATE) from error
        show_days_before = _days(form.get("show_days_before"))
        fixed_date = bool(form.get("fixed_date"))
    repeat_after = repeat_rule = None
    if behaviour is Behaviour.RECURRING:
        if form.get("repeat_mode", "after") == "after":
            repeat_after = _interval(form, "repeat")
        else:
            if due_date is None and form.get("repeat_unit") in ("months", "years"):
                raise InvalidTask("Choose the first date, so it repeats on the right day.")
            repeat_rule = _rule(form, due_date or now.date(), current)
    return TaskDetails(
        title=form.get("title", ""),
        notes=form.get("notes"),
        behaviour=behaviour,
        due_date=due_date,
        due_time=due_time,
        show_days_before=show_days_before,
        repeat_after=repeat_after,
        repeat_rule=repeat_rule,
        next_step=form.get("next_step") if behaviour is Behaviour.SOMEDAY else None,
        target_interval=_interval(form, "target") if behaviour is Behaviour.HABIT else None,
        important=bool(form.get("important")) and behaviour is not Behaviour.SOMEDAY,
        fixed_date=fixed_date,
    )


def _days(text: str | None) -> int | None:
    if not text:
        return None
    try:
        return int(text)
    except ValueError as error:
        raise InvalidTask("Enter how many days before it's due as a number.") from error


def _rule(form: Mapping[str, str], start: date, current: TaskDetails | None) -> str:
    if form.get("repeat_mode") == "custom":
        return form.get("custom_rule", "")
    # A rule for the 31st shows its next date, which may be the 30th, so making the rule
    # again from an untouched form could change it.
    if current and current.repeat_rule:
        shown = fill_task_form(current)
        same = all(form.get(name, "") == shown.get(name, "") for name in _RULE_FIELDS)
        if same and start == current.due_date:
            return current.repeat_rule
    every = Interval.parse(_interval(form, "repeat"))
    try:
        return build_rule(every, form, start)
    except ValueError as error:
        raise InvalidTask("A fixed schedule repeats in days, weeks, months or years.") from error


def read_date(form: Mapping[str, str], name: str) -> date | None:
    return _parse(date, form.get(name), "Enter the date as year-month-day.")


def read_moment(form: Mapping[str, str], name: str, tz: ZoneInfo) -> datetime | None:
    moment = _parse(datetime, form.get(name), "Enter the day and time it was done.")
    return moment.replace(tzinfo=tz) if moment else None


def fill_task_form(details: TaskDetails) -> dict[str, str]:
    repeat = Interval.parse(details.repeat_after or "P1W")
    fields = {
        "repeat_mode": "after",
        "repeat_count": str(repeat.count),
        "repeat_unit": str(repeat.unit),
    }
    if details.repeat_rule:
        known = fill_rule(details.repeat_rule)
        fields |= {"repeat_mode": "schedule"} | known if known else {"repeat_mode": "custom"}
        fields["custom_rule"] = details.repeat_rule
    target = Interval.parse(details.target_interval or "P1D")
    return fields | {
        "title": details.title,
        "notes": details.notes or "",
        "behaviour": details.behaviour,
        "when": write_typed_date(details.due_date, details.due_time) if details.due_date else "",
        "next_step": details.next_step or "",
        "show_days_before": str(details.show_days_before or ""),
        "important": "on" if details.important else "",
        "fixed_date": "on" if details.fixed_date else "",
        "target_count": str(target.count),
        "target_unit": target.unit,
    }


def _interval(form: Mapping[str, str], prefix: str) -> str:
    try:
        count = int(form.get(f"{prefix}_count", ""))
        return str(Interval(count, IntervalUnit(form.get(f"{prefix}_unit", ""))))
    except ValueError as error:
        raise InvalidTask("Choose how often: a whole number from 1 to 999.") from error


def _parse[T: (date, datetime)](kind: type[T], text: str | None, problem: str) -> T | None:
    if not text:
        return None
    try:
        return kind.fromisoformat(text)
    except ValueError as error:
        raise InvalidTask(problem) from error
