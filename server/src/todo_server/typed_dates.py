"""Dates as people type them: "tomorrow 4pm", "next Tue", "28 Dec", "in 2 weeks".

Pure functions, like scheduling.py. Numbers are day first, as in the UK. The cases in
tests/fixtures/typed_dates.json are plain data, so the Android app can be checked with them.
"""

import re
from datetime import UTC, date, datetime, time, timedelta

from todo_server.scheduling import Interval, IntervalUnit

_WEEKDAYS = ("monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday")
_MONTHS = (
    *("january", "february", "march", "april", "may", "june"),
    *("july", "august", "september", "october", "november", "december"),
)
_NUMBERS = ("one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten")
_PARTS_OF_DAY = {
    "morning": time(9),
    "afternoon": time(14),
    "evening": time(18),
    "night": time(20),
}

_WEEKDAY = r"(mon|tues?|wed(?:nes)?|thu(?:rs?)?|fri|sat(?:ur)?|sun)(?:day)?"
_MONTH = (
    r"(jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|june?|july?|aug(?:ust)?"
    r"|sept?(?:ember)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)"
)
_DAY = r"(\d{1,2})(?:st|nd|rd|th)?"
_COUNT = rf"(\d{{1,3}}|an?|{'|'.join(_NUMBERS)})"


def read_typed_date(text: str, now: datetime) -> tuple[date, time | None]:
    """The day, and the time if there is one. `now` is local. Raises ValueError if unclear.

    A date without a year is the next one, counting today; a weekday is always after today.
    A time on its own is the next time the clock says so.
    """
    words = " ".join(re.sub(r"[,\s]+", " ", text.lower()).split())
    if match := re.fullmatch(rf"in (?:{_COUNT}|(half an)) (min(?:ute)?|hour|hr)s?", words):
        minutes = 30 if match[2] else _count(match[1]) * (1 if match[3][0] == "m" else 60)
        then = (now.astimezone(UTC) + timedelta(minutes=minutes)).astimezone(now.tzinfo)
        return then.date(), then.time().replace(second=0, microsecond=0)

    part, words = _take_part_of_day(words)
    at, words = _take_time(words, part)
    if words:
        return _read_day(words, now.date()), at
    if at is None:
        raise ValueError("no date")
    passed = at <= now.time()
    return now.date() + timedelta(days=1 if passed else 0), at


def write_typed_date(day: date, at: time | None) -> str:
    """Text that `read_typed_date` reads back as the same date, on any day."""
    text = f"{day:%a} {day.day} {day:%b} {day.year:04}"
    return f"{text}, {at:%H:%M}" if at else text


def _take_part_of_day(words: str) -> tuple[str | None, str]:
    words = re.sub(r"\btonight\b", "this night", words)
    match = re.search(r"(\bin the |\bat |\bthis )?\b(morning|afternoon|evening|night)\b", words)
    if not match:
        return None, words
    today = " today " if match[1] == "this " else " "
    return match[2], _without(words, match, today)


def _take_time(words: str, part: str | None) -> tuple[time | None, str]:
    if match := re.search(r"(?:\bat )?\b(\d{1,2})(?:[:.](\d{2}))? ?([ap])m\b", words):
        hour = int(match[1])
        if not 1 <= hour <= 12:
            raise ValueError("not a 12-hour time")
        hour = hour % 12 + (12 if match[3] == "p" else 0)
        return time(hour, int(match[2] or 0)), _without(words, match)
    if match := re.search(r"(?:\bat )?\b(?:noon|midday)\b", words):
        return time(12), _without(words, match)
    match = re.search(r"(?:\bat )?\b(\d{1,2}):(\d{2})\b", words)
    bare = None if match else re.search(r"\bat (\d{1,2})(?: o'?clock)?(?= |$)", words)
    if not (match or bare):
        return _PARTS_OF_DAY[part] if part else None, words
    found = match or bare
    hour, minute = int(found[1]), int(found[2]) if match else 0
    if part == "night" and (hour < 6 or hour == 12):
        raise ValueError("not clear which day that is")
    if hour < 12 and (part in ("afternoon", "evening", "night") or (bare and not part)):
        # Without am or pm, "at 4" is in the afternoon but "at 9" is in the morning.
        hour += 12 if part or 1 <= hour <= 7 else 0
    return time(hour, minute), _without(words, found)


def _without(words: str, match: re.Match[str], instead: str = " ") -> str:
    return " ".join(f"{words[: match.start()]}{instead}{words[match.end() :]}".split())


def _read_day(words: str, today: date) -> date:
    words = re.sub(r"\b(on|the|of) ", "", words)
    week = timedelta(weeks=1)
    if match := re.fullmatch(r"a week (.+)|(.+) week", words):
        base = match[1] or match[2]
        if base in ("today", "tomorrow") or re.fullmatch(_WEEKDAY, base):
            return _read_day(base, today) + week
    if words in ("today", "tomorrow", "day after tomorrow"):
        return today + timedelta(days=("today", "tomorrow", "day after tomorrow").index(words))
    if words in ("end month", "month end"):
        return Interval(1, IntervalUnit.MONTHS).after_day(today).replace(day=1) - timedelta(days=1)
    if match := re.fullmatch(r"next (week|month|year)", words):
        return Interval(1, IntervalUnit(f"{match[1]}s")).after_day(today)
    if match := re.fullmatch(rf"in {_COUNT} (day|week|month|year)s?", words):
        return Interval(_count(match[1]), IntervalUnit(f"{match[2]}s")).after_day(today)
    if match := re.fullmatch(r"(this |next )?weekend", words):
        saturday = today + timedelta(days=(5 - today.weekday()) % 7)
        return _in_next_week(5, today) if match[1] == "next " else saturday
    if match := re.fullmatch(rf"(this |next )?{_WEEKDAY}( next week)?", words):
        weekday = _position(match[2], _WEEKDAYS)
        if match[1] == "next " or match[3]:
            return _in_next_week(weekday, today)
        return today + timedelta(days=(weekday - today.weekday() - 1) % 7 + 1)
    if match := re.fullmatch(rf"{_WEEKDAY} (.+)", words):
        day = _read_date(match[2], today)
        if day.weekday() != _position(match[1], _WEEKDAYS):
            raise ValueError("that date is another day of the week")
        return day
    return _read_date(words, today)


def _read_date(words: str, today: date) -> date:
    if match := re.fullmatch(r"(\d{4})-(\d{2})-(\d{2})", words):
        return date(int(match[1]), int(match[2]), int(match[3]))
    if match := re.fullmatch(r"(\d{1,2})[/.-](\d{1,2})(?:[/.-](\d{4}|\d{2}))?", words):
        return _dated(int(match[1]), int(match[2]), match[3], today)
    if match := re.fullmatch(rf"{_DAY} ?{_MONTH}(?: (\d{{4}}))?", words):
        return _dated(int(match[1]), _position(match[2], _MONTHS) + 1, match[3], today)
    if match := re.fullmatch(rf"{_MONTH} {_DAY}(?: (\d{{4}}))?", words):
        return _dated(int(match[2]), _position(match[1], _MONTHS) + 1, match[3], today)
    if match := re.fullmatch(r"(\d{1,2})(?:st|nd|rd|th)", words):
        months = [
            (today.year + (today.month - 1 + n) // 12, (today.month - 1 + n) % 12 + 1)
            for n in range(3)
        ]
        return _soonest(int(match[1]), months, today)
    raise ValueError("not a date")


def _dated(day: int, month: int, year: str | None, today: date) -> date:
    if year:
        return date(int(year) + (2000 if len(year) == 2 else 0), month, day)
    # Up to 8 years on, for 29 February.
    return _soonest(day, [(today.year + n, month) for n in range(9)], today)


def _soonest(day: int, months: list[tuple[int, int]], today: date) -> date:
    """The first of these months that has the day, leaving out days already gone."""
    for year, month in months:
        try:
            found = date(year, month, day)
        except ValueError:
            continue
        if found >= today:
            return found
    raise ValueError("no such date")


def _in_next_week(weekday: int, today: date) -> date:
    """That day in the week that starts next Monday."""
    return today + timedelta(days=7 - today.weekday() + weekday)


def _position(name: str, names: tuple[str, ...]) -> int:
    return next(n for n, full in enumerate(names) if full.startswith(name[:3]))


def _count(text: str) -> int:
    if text.isdecimal():
        return int(text)
    return _NUMBERS.index(text) + 1 if text in _NUMBERS else 1
