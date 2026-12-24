"""Tasks that repeat on a fixed schedule, through the API and the task form."""

from datetime import date, timedelta
from typing import Any

import pytest
from fastapi.testclient import TestClient

from todo_server.clock import utc_now
from todo_server.scheduling import Interval
from todo_server.web.repeats import build_rule, describe_rule, fill_rule

TASKS = "/api/v1/tasks"
FAR = "2030-01-31"  # a Thursday


def _create(client: TestClient, **body: Any) -> dict[str, Any]:
    response = client.post(TASKS, json={"title": "Bins", "behaviour": "recurring"} | body)
    assert response.status_code == 201, response.text
    return response.json()


def _rule(task: dict[str, Any]) -> str:
    return task["triggers"][0]["config"]["rrule"]


# --- API -------------------------------------------------------------------------


def test_time_can_be_given_either_way(client: TestClient) -> None:
    rule = "FREQ=WEEKLY;BYDAY=FR"
    a = _create(client, repeat_rule=rule, due_date=FAR, due_time="09:30")
    b = _create(client, repeat_rule=f"{rule};BYHOUR=9;BYMINUTE=30", due_date=FAR)
    assert _rule(a) == _rule(b) == f"{rule};BYHOUR=9;BYMINUTE=30"
    assert a["next_due"] == b["next_due"] == "2030-02-01T09:30:00Z"


def test_patching(client: TestClient) -> None:
    task = _create(client, repeat_rule="FREQ=DAILY;BYHOUR=8,21", due_date=FAR)
    url = f"{TASKS}/{task['id']}"
    renamed = client.patch(url, json={"title": "Teeth"}).json()
    assert (renamed["triggers"], renamed["next_due"]) == (task["triggers"], task["next_due"])
    timed = client.patch(url, json={"repeat_rule": "FREQ=DAILY", "due_time": "07:00"}).json()
    assert timed["next_due"] == "2030-01-31T07:00:00Z"
    after = client.patch(url, json={"repeat_rule": None, "repeat_after": "P1D"}).json()
    assert [t["kind"] for t in after["triggers"]] == ["after_completion"]


def test_a_schedule_that_ends_closes_the_task_and_undo_reopens_it(client: TestClient) -> None:
    task = _create(client, repeat_rule="FREQ=DAILY;COUNT=1", due_date=FAR)
    url = f"{TASKS}/{task['id']}"
    assert client.post(f"{url}/complete").json()["status"] == "done"
    [entry] = client.get(f"{url}/completions").json()
    undone = client.post(f"{url}/completions/{entry['id']}/undo").json()
    assert (undone["status"], undone["next_due"]) == ("active", task["next_due"])


@pytest.mark.parametrize(
    "rule",
    [
        "nonsense",
        "FREQ=HOURLY",
        "FREQ=DAILY;INTERVAL=0",
        "FREQ=DAILY;COUNT=0",
        "FREQ=DAILY;COUNT=2;UNTIL=20300101",
        "FREQ=DAILY;UNTIL=20200101",
        "FREQ=DAILY;UNTIL=20300101T000000Z",
        "FREQ=DAILY;BYMINUTE=5",
        "FREQ=DAILY;BYHOUR=25",
        "FREQ=WEEKLY;BYDAY=XX",
        "FREQ=DAILY\nDTSTART:20200101",
    ],
)
def test_bad_rules_are_rejected(client: TestClient, rule: str) -> None:
    body = {"title": "x", "behaviour": "recurring", "repeat_rule": rule}
    assert client.post(TASKS, json=body).status_code == 422


def test_rules_need_a_recurring_task_and_no_interval(client: TestClient) -> None:
    for body in (
        {"behaviour": "once", "repeat_rule": "FREQ=DAILY"},
        {"behaviour": "recurring", "repeat_rule": "FREQ=DAILY", "repeat_after": "P1D"},
    ):
        assert client.post(TASKS, json={"title": "x"} | body).status_code == 422


# --- the form's rules ------------------------------------------------------------


@pytest.mark.parametrize(
    ("interval", "form", "start", "rule", "words"),
    [
        ("P1D", {}, FAR, "FREQ=DAILY", "every day"),
        ("P3D", {}, FAR, "FREQ=DAILY;INTERVAL=3", "every 3 days"),
        ("P1W", {}, FAR, "FREQ=WEEKLY;BYDAY=TH", "every week on Thu"),
        (
            "P2W",
            {"day_WE": "on", "day_MO": "on"},
            FAR,
            "FREQ=WEEKLY;INTERVAL=2;BYDAY=MO,WE",
            "every 2 weeks on Mon, Wed",
        ),
        ("P1M", {}, "2030-01-14", "FREQ=MONTHLY;BYMONTHDAY=14", "every month on day 14"),
        (
            "P1M",
            {},
            FAR,
            "FREQ=MONTHLY;BYMONTHDAY=28,29,30,31;BYSETPOS=-1",
            "every month on day 31",
        ),
        (
            "P1M",
            {"month_by": "weekday"},
            "2030-01-08",
            "FREQ=MONTHLY;BYDAY=2TU",
            "every month on the second Tue",
        ),
        (
            "P1M",
            {"month_by": "weekday"},
            FAR,
            "FREQ=MONTHLY;BYDAY=-1TH",
            "every month on the last Thu",
        ),
        (
            "P1Y",
            {},
            "2028-02-29",
            "FREQ=YEARLY;BYMONTH=2;BYMONTHDAY=28,29;BYSETPOS=-1",
            "every year on 29 Feb",
        ),
    ],
)
def test_form_rules(interval: str, form: dict[str, str], start: str, rule: str, words: str) -> None:
    every, day = Interval.parse(interval), date.fromisoformat(start)
    assert build_rule(every, form, day) == rule
    fields = fill_rule(rule)
    assert fields is not None
    again = Interval(int(fields["repeat_count"]), every.unit)
    assert build_rule(again, fields, day) == rule
    assert describe_rule(rule) == f"repeats {words}"


def _form(**fields: str) -> dict[str, str]:
    defaults = {"title": "Bins", "behaviour": "recurring", "repeat_mode": "schedule"}
    return defaults | {"repeat_count": "1", "repeat_unit": "weeks"} | fields


def test_add_and_complete_through_the_pages(client: TestClient) -> None:
    tomorrow = utc_now().date() + timedelta(days=1)
    day = ["MO", "TU", "WE", "TH", "FR", "SA", "SU"][tomorrow.weekday()]
    form = _form(due_date=tomorrow.isoformat(), **{f"day_{day}": "on"})
    assert "repeats every week on" in client.post("/tasks/new", data=form).text
    [task] = client.get(TASKS).json()
    assert f'name="day_{day}" checked' in client.get(f"/tasks/{task['id']}").text
    client.post(f"/tasks/{task['id']}/complete")
    [moved] = client.get(TASKS).json()
    assert moved["next_due"][:10] >= (tomorrow + timedelta(days=6)).isoformat()


def test_saving_the_form_in_a_short_month_keeps_the_31st(client: TestClient) -> None:
    client.post("/tasks/new", data=_form(repeat_unit="months", due_date=FAR))
    [task] = client.get(TASKS).json()
    client.post(f"/tasks/{task['id']}/complete")
    [task] = client.get(TASKS).json()
    assert task["next_due"] == "2030-02-28T00:00:00Z"

    form = _form(title="New", repeat_unit="months", due_date="2030-02-28", month_by="date")
    client.post(f"/tasks/{task['id']}", data=form)
    [saved] = client.get(TASKS).json()
    assert (saved["title"], saved["triggers"]) == ("New", task["triggers"])


def test_the_form_keeps_a_custom_rule(client: TestClient) -> None:
    task = _create(client, repeat_rule="FREQ=DAILY;BYHOUR=8,21", due_date=FAR)
    html = client.get(f"/tasks/{task['id']}").text
    assert 'name="custom_rule" value="FREQ=DAILY;BYHOUR=8,21"' in html
    form = _form(
        title="Teeth",
        repeat_mode="custom",
        custom_rule="FREQ=DAILY;BYHOUR=8,21",
        due_date=FAR,
        due_time="08:00",
    )
    client.post(f"/tasks/{task['id']}", data=form)
    [saved] = client.get(TASKS).json()
    assert (saved["title"], _rule(saved)) == ("Teeth", _rule(task))
    assert saved["next_due"] == task["next_due"]


def test_hourly_schedules_are_explained(client: TestClient) -> None:
    response = client.post("/tasks/new", data=_form(repeat_unit="hours"))
    assert response.status_code == 422
    assert "A fixed schedule repeats in days" in response.text
