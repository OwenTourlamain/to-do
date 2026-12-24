"""One-off tasks through the web page, as plain form posts (what htmx sends too)."""

from datetime import timedelta
from uuid import UUID

from fastapi.testclient import TestClient
from pages import group, open_tasks, titles

from todo_server.clock import utc_now
from todo_server.models import CompletionSource


def _add(client: TestClient, title: str) -> str:
    """Add a task through the page and return its id."""
    assert client.post("/tasks/new", data={"title": title}).status_code == 200
    return client.get("/api/v1/tasks").json()[-1]["id"]


def test_empty_page(client: TestClient) -> None:
    html = client.get("/").text
    assert "Nothing to do." in html
    assert "Nothing to do." in html


def test_add_complete_reopen_delete(client: TestClient) -> None:
    task_id = _add(client, "Post letter")
    assert titles(open_tasks(client.get("/").text)) == ["Post letter"]

    html = client.post(f"/tasks/{task_id}/complete").text
    assert titles(open_tasks(html)) == []
    assert titles(group(html, "done")) == ["Post letter"]
    assert '<span id="done-count">1</span>' in html
    with client.app.state.db.unit_of_work() as uow:
        [entry] = uow.completions.list_for_task(UUID(task_id))
    assert entry.source is CompletionSource.WEB

    html = client.post(f"/tasks/{task_id}/reopen").text
    assert titles(open_tasks(html)) == ["Post letter"]
    assert titles(group(html, "done")) == []

    html = client.post(f"/tasks/{task_id}/delete").text
    assert titles(open_tasks(html)) == []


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
    response = client.post("/tasks/new", data={"title": title})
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
    assert titles(open_tasks(html)) == []


def _undo_url(html: str) -> str:
    return html.split('id="notice"')[1].split('action="')[1].split('"')[0]


def test_done_can_be_undone_from_the_list(client: TestClient) -> None:
    task_id = _add(client, "Post letter")
    html = client.post(f"/tasks/{task_id}/complete").text
    assert "Done: Post letter" in html
    assert titles(group(html, "done-today")) == ["Post letter"]

    html = client.post(_undo_url(html), data={"back": "list"}).text
    assert "Put back: Post letter" in html
    assert titles(open_tasks(html)) == ["Post letter"]
    assert titles(group(html, "done-today")) == []


def test_undo_puts_a_repeating_task_back(client: TestClient) -> None:
    form = {"title": "Bins", "behaviour": "recurring", "repeat_count": "1", "repeat_unit": "weeks"}
    html = client.post("/tasks/new", data=form).text
    due = html.split('name="due" value="')[1].split('"')[0]
    [task] = client.get("/api/v1/tasks").json()
    for _ in range(2):  # the second is a double click, which keeps the way back
        html = client.post(f"/tasks/{task['id']}/complete", data={"due": due}).text
        assert "Done: Bins. Next: " in html
    client.post(_undo_url(html), data={"back": "list"})
    assert client.get("/api/v1/tasks").json()[0]["next_due"] == task["next_due"]


def test_adding_says_where_it_went(client: TestClient) -> None:
    assert (
        "Added: Post letter. No due date"
        in client.post("/tasks/new", data={"title": "Post letter"}).text
    )
    assert (
        "Added: Shelving"
        in client.post("/tasks/new", data={"title": "Shelving", "behaviour": "someday"}).text
    )


def test_the_message_ignores_nonsense(client: TestClient) -> None:
    task_id = _add(client, "Post letter")
    for query in (
        "did=done",
        "did=done&task=x",
        f"did=<b>&task={task_id}",
        f"did=done&task={UUID(int=0)}",
    ):
        response = client.get(f"/?{query}")
        assert response.status_code == 200 and 'class="notice"' not in response.text


def test_routines_and_repeats_done_today_are_listed(client: TestClient) -> None:
    client.post(
        "/tasks/new",
        data={
            "title": "Litter",
            "behaviour": "habit",
            "target_count": "24",
            "target_unit": "hours",
        },
    )
    [task] = client.get("/api/v1/tasks").json()
    html = client.get("/").text
    assert titles(group(html, "routines-stale")) == ["Litter"]
    html = client.post(f"/tasks/{task['id']}/complete").text
    assert titles(group(html, "routines")) == ["Litter"]
    assert titles(group(html, "done-today")) == ["Litter"]


def test_done_some_hours_ago(client: TestClient) -> None:
    client.post(
        "/tasks/new",
        data={
            "title": "Litter",
            "behaviour": "habit",
            "target_count": "24",
            "target_unit": "hours",
        },
    )
    [task] = client.get("/api/v1/tasks").json()
    url = f"/tasks/{task['id']}/complete"
    for _ in range(2):  # the second is a double click
        assert ">3 hours ago</span>" in client.post(url, data={"hours_ago": "3"}).text
    assert len(client.get(f"/api/v1/tasks/{task['id']}/completions").json()) == 1
    assert client.post(url, data={"hours_ago": "2000000000000"}).status_code == 422


def test_a_monthly_bill_needs_its_first_date(client: TestClient) -> None:
    form = {
        "title": "Gas",
        "behaviour": "recurring",
        "repeat_mode": "schedule",
        "repeat_count": "1",
    }
    response = client.post("/tasks/new", data=form | {"repeat_unit": "months", "due_date": ""})
    assert response.status_code == 422 and "Choose the first date" in response.text
    assert (
        client.post("/tasks/new", data=form | {"repeat_unit": "weeks", "due_date": ""}).status_code
        == 200
    )


def test_long_history_is_folded(client: TestClient) -> None:
    body = {"title": "Litter", "behaviour": "habit", "target_interval": "PT24H"}
    task = client.post("/api/v1/tasks", json=body).json()
    for days in range(12, 0, -1):
        at = (utc_now() - timedelta(days=days)).isoformat()
        client.post(f"/api/v1/tasks/{task['id']}/complete", json={"done_at": at})
    html = client.get(f"/tasks/{task['id']}").text
    assert "Earlier (4)" in html
    assert html.count("/undo") == 1
