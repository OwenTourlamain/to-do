"""Picking and adding users."""

import re
from collections.abc import Callable

import pytest
from fastapi.testclient import TestClient

from todo_server.clock import utc_now
from todo_server.db import Database
from todo_server.models import UserRole
from todo_server.services.users import InvalidUserName, add_user


def _add(client: TestClient, name: str) -> str:
    """Add a user through the web UI and return their id."""
    assert client.post("/users", data={"name": name}).status_code == 200
    with client.app.state.db.unit_of_work() as uow:
        return next(str(u.id) for u in uow.users.list() if u.name == name)


def _selected(html: str) -> list[str]:
    return re.findall(r"<option [^>]*selected>([^<]*)</option>", html)


def test_first_user_is_picked_by_default(client: TestClient) -> None:
    assert _selected(client.get("/").text) == ["Owner"]


def test_adding_a_user_does_not_switch_to_them(client: TestClient) -> None:
    _add(client, "Sam")
    html = client.get("/").text
    assert ">Sam</option>" in html
    assert _selected(html) == ["Owner"]


def test_picked_user_is_remembered(client: TestClient) -> None:
    sam = _add(client, "Sam")
    response = client.post("/users/current", data={"user_id": sam})
    assert _selected(response.text) == ["Sam"]
    assert _selected(client.get("/").text) == ["Sam"]
    assert "Hello Sam," in client.get("/hello").text


@pytest.mark.parametrize("user_id", ["", "nonsense", "00000000-0000-0000-0000-000000000000"])
def test_picking_an_unknown_user_changes_nothing(client: TestClient, user_id: str) -> None:
    client.post("/users/current", data={"user_id": _add(client, "Sam")})
    response = client.post("/users/current", data={"user_id": user_id})
    assert _selected(response.text) == ["Sam"]


@pytest.mark.parametrize("value", ["nonsense", "00000000-0000-0000-0000-000000000000"])
def test_bad_cookie_falls_back_to_first_user(client: TestClient, value: str) -> None:
    client.cookies.set("todo_user_edge", value)
    assert _selected(client.get("/").text) == ["Owner"]


def test_each_channel_has_its_own_cookie(make_client: Callable[..., TestClient]) -> None:
    names = set()
    for channel in ("edge", "stable"):
        client = make_client(channel)
        with client.app.state.db.unit_of_work() as uow:
            owner = str(uow.users.list()[0].id)
        client.post("/users/current", data={"user_id": owner})
        names.update(client.cookies.keys())
    assert names == {"todo_user_edge", "todo_user_stable"}


def test_rejected_name_is_explained_and_kept(client: TestClient) -> None:
    response = client.post("/users", data={"name": "owner"})
    assert response.status_code == 422
    assert "There is already a user called owner." in response.text
    assert 'value="owner"' in response.text


def test_names_are_escaped(client: TestClient) -> None:
    client.post("/users", data={"name": "<b>Zoë</b> & co"})
    html = client.get("/").text
    assert "&lt;b&gt;Zoë&lt;/b&gt; &amp; co" in html
    assert "<b>" not in html


def test_add_user_tidies_the_name_and_makes_a_member(database: Database) -> None:
    with database.unit_of_work() as uow:
        user = add_user(uow, "  Sam   Smith ", now=utc_now(), timezone="Europe/London")
    assert (user.name, user.role) == ("Sam Smith", UserRole.MEMBER)
    with database.unit_of_work() as uow:
        assert uow.users.list() == [user]


@pytest.mark.parametrize("name", ["", "   ", "x" * 201])
def test_add_user_rejects_bad_names(database: Database, name: str) -> None:
    with database.unit_of_work() as uow, pytest.raises(InvalidUserName):
        add_user(uow, name, now=utc_now(), timezone="Europe/London")
