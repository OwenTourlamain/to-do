"""The timeline: everything with a day, in order."""

import re
from datetime import timedelta
from typing import Any
from zoneinfo import ZoneInfo

from fastapi.testclient import TestClient
from pages import titles

from todo_server.clock import utc_now

TASKS = "/api/v1/tasks"
LONDON = ZoneInfo("Europe/London")


def _create(client: TestClient, title: str, **body: Any) -> dict[str, Any]:
    response = client.post(TASKS, json={"title": title} | body)
    assert response.status_code == 201, response.text
    return response.json()


def _day(ahead: int) -> str:
    return str(utc_now().astimezone(LONDON).date() + timedelta(days=ahead))


def _stops(html: str) -> list[tuple[str, list[str]]]:
    found = re.findall(r'<section class="stop.*?<h2>(.*?)</h2>(.*?)</section>', html, re.S)
    return [(name, titles(rows)) for name, rows in found]


def test_everything_with_a_day_in_order(client: TestClient) -> None:
    _create(client, "Evening", due_date=_day(1), due_time="19:00")
    _create(client, "Early", due_date=_day(1), due_time="08:00")
    _create(client, "All day", due_date=_day(1))
    _create(client, "Now", due_date=_day(0))
    _create(client, "Later than", due_date=_day(-1))
    _create(client, "Latest", due_date=_day(-9))
    _create(client, "Never done", behaviour="habit", target_interval="P1W")
    fresh = _create(client, "Just done", behaviour="habit", target_interval="P1D")
    client.post(f"{TASKS}/{fresh['id']}/complete")
    held = _create(client, "Held", due_date=_day(1))
    client.post(f"{TASKS}/{held['id']}/wait", json={})
    _create(client, "No date")
    _create(client, "Project", behaviour="someday")
    html = client.get("/timeline").text
    late, today, tomorrow = _stops(html)
    assert late == ("Late", ["Latest", "Later than"])
    assert (today[0], sorted(today[1])) == ("Today", ["Never done", "Now"])
    assert (tomorrow[0], sorted(tomorrow[1][:2])) == ("Tomorrow", ["All day", "Just done"])
    assert tomorrow[1][2:] == ["Early", "Evening"]
    assert ">08:00</span>" in html and ">9 days late</span>" in html
    assert '<a class="to-timeline" href="/timeline" aria-current="page">' in html


def test_empty(client: TestClient) -> None:
    assert "Nothing with a date." in client.get("/timeline").text


def test_buttons_come_back_to_the_timeline(client: TestClient) -> None:
    task = _create(client, "Bins", due_date=_day(0))
    url = f"/tasks/{task['id']}"
    assert 'name="back" value="timeline"' in client.get("/timeline").text
    back = {"back": "timeline"}
    response = client.post(f"{url}/move", data=back | {"day": _day(2)})
    assert response.url.path == "/timeline" and "Moved: Bins" in response.text
    response = client.post(f"{url}/complete", data=back)
    assert response.url.path == "/timeline" and "Done: Bins" in response.text
    [entry] = client.get(f"{TASKS}/{task['id']}/completions").json()
    response = client.post(f"{url}/completions/{entry['id']}/undo", data=back)
    assert response.url.path == "/timeline" and "Put back: Bins" in response.text
    assert client.post(f"{url}/complete", data={"back": "//evil.example"}).url.path == "/"
