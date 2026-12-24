"""One-off tasks through the JSON API."""

from uuid import UUID

import pytest
from fastapi.testclient import TestClient

from todo_server.models import CompletionKind, CompletionSource

TASKS = "/api/v1/tasks"
UNKNOWN = "00000000-0000-0000-0000-000000000000"


def _create(client: TestClient, title: str = "Post letter") -> dict[str, str]:
    response = client.post(TASKS, json={"title": title})
    assert response.status_code == 201
    return response.json()


def _titles(client: TestClient, status: str | None = None) -> list[str]:
    params = {"status": status} if status else {}
    return [task["title"] for task in client.get(TASKS, params=params).json()]


def _switch_to_new_user(client: TestClient, name: str) -> None:
    client.post("/users", data={"name": name})
    with client.app.state.db.unit_of_work() as uow:
        user_id = next(str(u.id) for u in uow.users.list() if u.name == name)
    client.post("/users/current", data={"user_id": user_id})


def test_create_and_get(client: TestClient) -> None:
    task = _create(client, "  Post   letter ")
    assert (task["title"], task["behaviour"], task["status"]) == ("Post letter", "once", "active")
    assert client.get(f"{TASKS}/{task['id']}").json() == task


@pytest.mark.parametrize("body", [{}, {"title": ""}, {"title": "  "}, {"title": "x" * 501}])
def test_bad_titles_are_rejected(client: TestClient, body: dict[str, str]) -> None:
    assert client.post(TASKS, json=body).status_code == 422
    assert _titles(client) == []


def test_unsupported_fields_are_rejected_not_ignored(client: TestClient) -> None:
    response = client.post(TASKS, json={"title": "Bins", "next_due": "2027-01-01T09:00:00Z"})
    assert response.status_code == 422


def test_list_open_oldest_first_and_done_latest_first(client: TestClient) -> None:
    a, b, _ = (_create(client, title) for title in "abc")
    client.post(f"{TASKS}/{b['id']}/complete")
    client.post(f"{TASKS}/{a['id']}/complete")
    _create(client, "d")
    assert _titles(client, "active") == ["c", "d"]
    assert _titles(client, "done") == ["a", "b"]
    assert _titles(client) == ["a", "b", "c", "d"]


def test_complete_is_logged_once_and_can_be_reopened(client: TestClient) -> None:
    task = _create(client)
    url = f"{TASKS}/{task['id']}"

    assert client.post(f"{url}/complete").json()["status"] == "done"
    assert client.post(f"{url}/complete").json()["status"] == "done"
    with client.app.state.db.unit_of_work() as uow:
        [entry] = uow.completions.list_for_task(UUID(task["id"]))
    assert str(entry.user_id) == task["created_by"]
    assert (entry.kind, entry.source) == (CompletionKind.DONE, CompletionSource.API)

    assert client.post(f"{url}/reopen").json()["status"] == "active"
    assert client.post(f"{url}/reopen").json()["status"] == "active"
    assert _titles(client, "active") == ["Post letter"]


def test_delete(client: TestClient) -> None:
    url = f"{TASKS}/{_create(client)['id']}"
    assert client.delete(url).status_code == 204
    assert client.delete(url).status_code == 404
    assert _titles(client) == []


def _assert_not_found(client: TestClient, task_id: str) -> None:
    url = f"{TASKS}/{task_id}"
    responses = [
        client.get(url),
        client.post(f"{url}/complete"),
        client.post(f"{url}/reopen"),
        client.delete(url),
    ]
    assert [r.status_code for r in responses] == [404] * 4


def test_unknown_task(client: TestClient) -> None:
    _assert_not_found(client, UNKNOWN)


def test_users_only_reach_their_own_tasks(client: TestClient) -> None:
    owners = _create(client, "Owner's")
    _switch_to_new_user(client, "Sam")
    _create(client, "Sam's")
    assert _titles(client) == ["Sam's"]
    _assert_not_found(client, owners["id"])
