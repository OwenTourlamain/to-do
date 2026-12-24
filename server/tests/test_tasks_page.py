"""One-off tasks through the web page, as plain form posts (what htmx sends too)."""

import re
from uuid import UUID

from fastapi.testclient import TestClient

from todo_server.models import CompletionSource


def _section(html: str, element_id: str) -> str:
    return re.search(rf'<ul class="tasks" id="{element_id}">(.*?)</ul>', html, re.S)[1]


def _titles(html: str, element_id: str) -> list[str]:
    return re.findall(r'<span class="title">(.*?)</span>', _section(html, element_id))


def _add(client: TestClient, title: str) -> str:
    """Add a task through the page and return its id."""
    assert client.post("/tasks", data={"title": title}).status_code == 200
    return client.get("/api/v1/tasks").json()[-1]["id"]


def test_empty_page(client: TestClient) -> None:
    html = client.get("/").text
    assert "Nothing to do." in html
    assert "Nothing done yet." in html


def test_add_complete_reopen_delete(client: TestClient) -> None:
    task_id = _add(client, "Post letter")
    assert _titles(client.get("/").text, "open-tasks") == ["Post letter"]

    html = client.post(f"/tasks/{task_id}/complete").text
    assert _titles(html, "open-tasks") == []
    assert _titles(html, "done-tasks") == ["Post letter"]
    assert '<span id="done-count">1</span>' in html
    with client.app.state.db.unit_of_work() as uow:
        [entry] = uow.completions.list_for_task(UUID(task_id))
    assert entry.source is CompletionSource.WEB

    html = client.post(f"/tasks/{task_id}/reopen").text
    assert _titles(html, "open-tasks") == ["Post letter"]
    assert _titles(html, "done-tasks") == []

    html = client.post(f"/tasks/{task_id}/delete").text
    assert _titles(html, "open-tasks") == []


def test_acting_on_a_deleted_task_just_shows_the_list(client: TestClient) -> None:
    task_id = _add(client, "Post letter")
    client.post(f"/tasks/{task_id}/delete")
    for action in ("complete", "reopen", "delete"):
        response = client.post(f"/tasks/{task_id}/{action}")
        assert response.status_code == 200
        assert "Nothing to do." in response.text


def test_unknown_action_is_rejected(client: TestClient) -> None:
    assert client.post(f"/tasks/{_add(client, 'a')}/explode").status_code == 422


def test_rejected_title_is_explained_and_kept(client: TestClient) -> None:
    title = "x" * 501
    response = client.post("/tasks", data={"title": title})
    assert response.status_code == 422
    assert "Titles can be up to 500 characters." in response.text
    assert f'value="{title}"' in response.text


def test_titles_are_escaped(client: TestClient) -> None:
    _add(client, '<b>"Zoë"</b> & co')
    html = client.get("/").text
    assert "&lt;b&gt;&#34;Zoë&#34;&lt;/b&gt; &amp; co" in html
    assert "<b>" not in html


def test_tasks_follow_the_picked_user(client: TestClient) -> None:
    _add(client, "Owner's")
    client.post("/users", data={"name": "Sam"})
    with client.app.state.db.unit_of_work() as uow:
        sam = str(uow.users.list()[1].id)
    html = client.post("/users/current", data={"user_id": sam}).text
    assert _titles(html, "open-tasks") == []
