"""The task form's fixed schedules: from form fields to a repeat rule, and into words.

Rules that the form can't express (made through the API) are "custom": the form
keeps them as they are.
"""

from collections.abc import Mapping
from datetime import date

from todo_server.scheduling import Interval, IntervalUnit, join_rule, split_rule

WEEKDAYS = {
    "MO": "Mon",
    "TU": "Tue",
    "WE": "Wed",
    "TH": "Thu",
    "FR": "Fri",
    "SA": "Sat",
    "SU": "Sun",
}
_NTH = {"1": "first", "2": "second", "3": "third", "4": "fourth", "-1": "last"}
_FREQUENCIES = {
    "DAILY": IntervalUnit.DAYS,
    "WEEKLY": IntervalUnit.WEEKS,
    "MONTHLY": IntervalUnit.MONTHS,
    "YEARLY": IntervalUnit.YEARS,
}


def build_rule(every: Interval, form: Mapping[str, str], start: date) -> str:
    """A rule for the form's fields. Monthly and yearly ones follow the start date."""
    if every.unit is IntervalUnit.HOURS:
        raise ValueError("a fixed schedule can't count in hours")
    parts = {"FREQ": next(f for f, unit in _FREQUENCIES.items() if unit is every.unit)}
    if every.count > 1:
        parts["INTERVAL"] = str(every.count)
    match every.unit:
        case IntervalUnit.WEEKS:
            days = [day for day in WEEKDAYS if form.get(f"day_{day}")]
            parts["BYDAY"] = ",".join(days or [_weekday(start)])
        case IntervalUnit.MONTHS if form.get("month_by") == "weekday":
            nth = (start.day - 1) // 7 + 1
            parts["BYDAY"] = f"{nth if nth < 5 else -1}{_weekday(start)}"
        case IntervalUnit.MONTHS:
            parts |= _day_of_month(start)
        case IntervalUnit.YEARS:
            parts |= {"BYMONTH": str(start.month)} | _day_of_month(start)
    return join_rule(parts)


def _weekday(day: date) -> str:
    return list(WEEKDAYS)[day.weekday()]


def _day_of_month(day: date) -> dict[str, str]:
    """That day, or the last day of months that don't have it."""
    if day.day <= 28:
        return {"BYMONTHDAY": str(day.day)}
    days = ",".join(str(number) for number in range(28, day.day + 1))
    return {"BYMONTHDAY": days, "BYSETPOS": "-1"}


def fill_rule(rule: str) -> dict[str, str] | None:
    """The form fields that would make this rule, or None if they can't."""
    parts = split_rule(rule)
    unit, count = _FREQUENCIES[parts.pop("FREQ")], parts.pop("INTERVAL", "1")
    fields = {"repeat_count": count, "repeat_unit": str(unit)}
    by_day, month_day = parts.get("BYDAY", ""), parts.get("BYMONTHDAY", "")
    is_month_day = parts.keys() <= {"BYMONTHDAY", "BYSETPOS", "BYMONTH"} and (
        (month_day.isdecimal() and "BYSETPOS" not in parts)
        or (month_day in ("28,29", "28,29,30", "28,29,30,31") and parts.get("BYSETPOS") == "-1")
    )
    match unit:
        case IntervalUnit.DAYS if not parts:
            return fields
        case IntervalUnit.WEEKS if parts.keys() == {"BYDAY"}:
            days = by_day.split(",")
            if all(day in WEEKDAYS for day in days):
                return fields | {f"day_{day}": "on" for day in days}
        case IntervalUnit.MONTHS if parts.keys() == {"BYDAY"}:
            if by_day[:-2] in _NTH and by_day[-2:] in WEEKDAYS:
                return fields | {"month_by": "weekday"}
        case IntervalUnit.MONTHS if is_month_day and "BYMONTH" not in parts:
            return fields | {"month_by": "date"}
        case IntervalUnit.YEARS if is_month_day and parts.get("BYMONTH", "").isdecimal():
            return fields
    return None


def _ordinal(day: int) -> str:
    ending = {1: "st", 2: "nd", 3: "rd"}.get(day % 10, "th") if day not in (11, 12, 13) else "th"
    return f"{day}{ending}"


def describe_rule(rule: str) -> str:
    fields = fill_rule(rule)
    if fields is None:
        return "Custom schedule"
    parts = split_rule(rule)
    unit = fields["repeat_unit"]
    count = fields["repeat_count"]
    text = f"Every {unit.removesuffix('s') if count == '1' else f'{count} {unit}'}"
    by_day, month_day = parts.get("BYDAY", ""), parts.get("BYMONTHDAY", "").split(",")[-1]
    match unit:
        case "weeks":
            return f"{text} on {', '.join(WEEKDAYS[day] for day in by_day.split(','))}"
        case "months" if by_day:
            return f"{text} on the {_NTH[by_day[:-2]]} {WEEKDAYS[by_day[-2:]]}"
        case "months":
            return f"{text} on the {_ordinal(int(month_day))}"
        case "years":
            return f"{text} on {month_day} {date(2000, int(parts['BYMONTH']), 1):%b}"
    return text
