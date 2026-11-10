from __future__ import annotations

from fastapi.testclient import TestClient

from server import notify
from server.config import Settings

from .conftest import auth, pair


def _create(client: TestClient, token: str, **overrides):
    payload = {
        "title": "交周报",
        "detail": "周五前",
        "due_date": "2026-11-13",
        "due_precision": "date",
    }
    payload.update(overrides)
    return client.post("/api/v1/todos", json=payload, headers=auth(token))


def test_manual_todo_crud_and_lww(client: TestClient, settings: Settings) -> None:
    phone = pair(client, settings, "phone")
    created = _create(client, phone["token"], client_todo_id="manual-1")
    assert created.status_code == 201, created.text
    todo = created.json()
    assert todo["status"] == "open"
    assert todo["due_date"] == "2026-11-13"
    assert todo["duplicate"] is False

    duplicate = _create(
        client, phone["token"], client_todo_id="manual-1", title="不该覆盖"
    )
    assert duplicate.status_code == 201
    assert duplicate.json()["id"] == todo["id"]
    assert duplicate.json()["duplicate"] is True

    patched = client.patch(
        f"/api/v1/todos/{todo['id']}",
        json={"title": "交周报给组长", "priority": "high"},
        headers=auth(phone["token"]),
    )
    assert patched.status_code == 200, patched.text
    assert patched.json()["title"] == "交周报给组长"
    assert patched.json()["priority"] == "high"

    stale = client.patch(
        f"/api/v1/todos/{todo['id']}",
        json={
            "title": "客户端旧修改",
            "client_updated_at": todo["updated_at"],
        },
        headers=auth(phone["token"]),
    )
    assert stale.status_code == 409
    assert stale.json()["code"] == "conflict"
    assert stale.json()["item"]["title"] == "交周报给组长"

    completed = client.post(
        f"/api/v1/todos/{todo['id']}/complete", headers=auth(phone["token"])
    )
    assert completed.status_code == 200
    assert completed.json()["status"] == "done"
    assert completed.json()["completed_at"]
    assert (
        client.get("/api/v1/todos?scope=active", headers=auth(phone["token"]))
        .json()["items"]
        == []
    )
    completed_list = client.get(
        "/api/v1/todos?scope=completed", headers=auth(phone["token"])
    ).json()["items"]
    assert [item["id"] for item in completed_list] == [todo["id"]]

    reopened = client.post(
        f"/api/v1/todos/{todo['id']}/reopen", headers=auth(phone["token"])
    )
    assert reopened.json()["status"] == "open"
    assert reopened.json()["completed_at"] is None

    dismissed = client.post(
        f"/api/v1/todos/{todo['id']}/dismiss", headers=auth(phone["token"])
    )
    assert dismissed.json()["status"] == "dismissed"

    deleted = client.delete(
        f"/api/v1/todos/{todo['id']}", headers=auth(phone["token"])
    )
    assert deleted.status_code == 200
    since = todo["updated_at"]
    listing = client.get(
        "/api/v1/todos", params={"scope": "all", "since": since}, headers=auth(phone["token"])
    ).json()
    assert todo["id"] in listing["deleted_ids"]
    assert listing["items"] == []


def test_todo_cursor_pagination_and_delete_all(
    client: TestClient, settings: Settings
) -> None:
    phone = pair(client, settings, "phone")
    ids = []
    for index in range(5):
        response = _create(
            client,
            phone["token"],
            title=f"任务{index}",
            client_todo_id=f"manual-{index}",
        )
        assert response.status_code == 201
        ids.append(response.json()["id"])

    seen: list[str] = []
    cursor = None
    while True:
        params = {"scope": "active", "limit": 2}
        if cursor:
            params["cursor"] = cursor
        page = client.get(
            "/api/v1/todos", params=params, headers=auth(phone["token"])
        ).json()
        seen.extend(item["id"] for item in page["items"])
        cursor = page["next_cursor"]
        if not cursor:
            break
    assert set(seen) == set(ids)
    assert len(seen) == 5

    bad = client.get(
        "/api/v1/todos", params={"cursor": "not-a-cursor"}, headers=auth(phone["token"])
    )
    assert bad.status_code == 400

    removed = client.delete(
        "/api/v1/todos", params={"all": "true"}, headers=auth(phone["token"])
    )
    assert removed.status_code == 200
    assert removed.json()["deleted"] == 5
    assert (
        client.get("/api/v1/todos?scope=all", headers=auth(phone["token"]))
        .json()["items"]
        == []
    )


def test_todo_notification_lane(client: TestClient, settings: Settings) -> None:
    phone = pair(client, settings, "phone")
    todo_since = notify.current_version("todos")
    notes_since = notify.current_version("notes")
    _create(client, phone["token"])
    assert notify.current_version("todos") > todo_since
    assert notify.current_version("notes") == notes_since
    response = client.get(
        "/api/v1/todos/notifications",
        params={"since": todo_since, "wait": 0},
        headers=auth(phone["token"]),
    )
    assert response.status_code == 200
    assert response.json()["changed"] is True
