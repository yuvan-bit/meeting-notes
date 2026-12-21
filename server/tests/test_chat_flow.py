from __future__ import annotations

from datetime import timedelta
from pathlib import Path

from fastapi.testclient import TestClient

from server import notify
from server.config import Settings
from server.db import connect, init_db
from server.main import create_app
from server.utils import iso, utcnow

from .conftest import (
    auth,
    complete,
    create_recording,
    pair,
    upload_all_chunks,
)


def test_db_migration_is_idempotent(settings: Settings) -> None:
    init_db(settings.db_path)
    init_db(settings.db_path)
    conn = connect(settings.db_path)
    try:
        assert conn.execute("PRAGMA user_version").fetchone()[0] == 6
        tables = {
            row["name"]
            for row in conn.execute(
                "SELECT name FROM sqlite_master WHERE type='table'"
            ).fetchall()
        }
        assert {
            "device_settings",
            "device_health",
            "chat_sources",
            "chat_batches",
            "chat_messages",
            "todos",
            "todo_events",
        } <= tables
    finally:
        conn.close()


def _at(seconds_ago: int) -> str:
    return iso(utcnow() - timedelta(seconds=seconds_ago))


def _devices(client: TestClient, settings: Settings):
    phone = pair(client, settings, "phone", "主手机")
    pc = pair(client, settings, "pc", "书桌电脑")
    return phone, pc


def _message(
    text: str = "你明天下午3点前把表发我",
    title: str = "项目群",
    app: str = "wechat",
    **overrides,
):
    payload = {
        "source": {"app": app, "title": title, "aliases": []},
        "sender": "张三",
        "text": text,
        "posted_at": _at(35),
        "posted_at_source": "notification",
        "captured_at": _at(34),
        "capture_method": "notification",
        "fidelity": "medium",
        "possibly_truncated": False,
    }
    payload.update(overrides)
    return payload


def _upload(
    client: TestClient,
    token: str,
    messages: list[dict],
    client_batch_id: str = "batch-1",
    **overrides,
):
    payload = {
        "client_batch_id": client_batch_id,
        "provider": "android_notifications",
        "captured_from": "2026-11-10T01:00:00Z",
        "captured_to": "2026-11-10T01:05:00Z",
        "messages": messages,
    }
    payload.update(overrides)
    return client.post("/api/v1/chat/batches", json=payload, headers=auth(token))


def _next(client: TestClient, pc_token: str):
    return client.get("/api/v1/agent/chat/batches/next", headers=auth(pc_token))


def _result(client: TestClient, pc_token: str, batch_id: str, actions: list[dict]):
    return client.post(
        f"/api/v1/agent/chat/batches/{batch_id}/result",
        json={"model": "qwen3.5:4b", "latency_ms": 1200, "actions": actions},
        headers=auth(pc_token),
    )


def _create_action(message_id: str, **overrides):
    action = {
        "action": "create",
        "client_todo_id": "todo-client-1",
        "title": "把表发给张三",
        "detail": "明天下午3点前",
        "assignee": "me",
        "for_me": True,
        "owner_confidence": 0.92,
        "due_text": "明天下午3点前",
        "due_at": "2026-11-11T07:00:00Z",
        "due_date": "2026-11-11",
        "due_precision": "datetime",
        "due_inferred": True,
        "priority": "normal",
        "confidence": 0.88,
        "evidence": "你明天下午3点前把表发我",
        "source_message_ids": [message_id],
    }
    action.update(overrides)
    return action


def test_pair_kind_and_me(client: TestClient, settings: Settings) -> None:
    capture = pair(client, settings, "phone", "采集旧机", device_kind="capture")
    assert capture["device_kind"] == "capture"
    assert capture["digest_enabled"] is False
    me = client.get("/api/v1/me", headers=auth(capture["token"]))
    assert me.status_code == 200
    assert me.json()["device_kind"] == "capture"
    assert me.json()["digest_enabled"] is False


def test_batch_upload_idempotent_and_dedup(
    client: TestClient, settings: Settings
) -> None:
    phone = pair(client, settings, "phone")
    inbox_before = notify.current_version("inbox")
    notes_before = notify.current_version("notes")

    replay = _message()
    response = _upload(client, phone["token"], [replay])
    assert response.status_code == 201, response.text
    body = response.json()
    assert body["status"] == "queued"
    assert body["duplicate"] is False
    assert notify.current_version("inbox") > inbox_before
    assert notify.current_version("notes") == notes_before

    duplicate = _upload(client, phone["token"], [_message()])
    assert duplicate.status_code == 201
    assert duplicate.json()["duplicate"] is True
    assert duplicate.json()["batch_id"] == body["batch_id"]

    after_first = notify.current_version("inbox")
    merged = _upload(
        client, phone["token"], [replay], client_batch_id="batch-2"
    )
    assert merged.status_code == 201
    assert merged.json()["deduplicated"] is True
    assert merged.json()["status"] == "done"
    assert notify.current_version("inbox") == after_first

    conn = connect(settings.db_path)
    try:
        assert conn.execute("SELECT COUNT(*) AS n FROM chat_messages").fetchone()["n"] == 1
        assert conn.execute("SELECT COUNT(*) AS n FROM chat_sources").fetchone()["n"] == 1
        assert conn.execute("SELECT COUNT(*) AS n FROM chat_batches").fetchone()["n"] == 2
    finally:
        conn.close()


def test_preserve_different_senders_times_and_corrections(client, settings):
    phone, pc = _devices(client, settings)
    text = "请在今天15:00前交实验报告到教务处"
    msg = _message(text, client_msg_id="original")
    changed = _message(text.replace("15", "16"), client_msg_id="corrected")
    other = dict(msg, sender="李四", client_msg_id="second-author")
    next_day = dict(msg, client_msg_id="tomorrow", posted_at="2030-01-02T00:00:00Z")
    old = _message(text)
    older = dict(old, posted_at="2026-01-02T01:00:00Z")
    messages = [msg, changed, other, next_day, old, older]
    _upload(client, phone["token"], messages)
    retry = _upload(client, phone["token"], [dict(msg, captured_at=_at(1))], "retry")
    assert retry.json()["deduplicated"]
    batch = _next(client, pc["token"]).json()
    assert [(m["sender"], m["text"]) for m in batch["messages"]] == [
        (m["sender"], m["text"]) for m in messages
    ]


def test_phone_first_todo_keeps_manual_change_and_late_batch_link(client, settings):
    phone, pc = _devices(client, settings)
    headers = auth(phone["token"])
    body = {"title": "发表格", "source_client_msg_id": "local-msg"}
    assert client.get("/api/v1/todos", headers=headers).json()["supports_phone_actions"] is True
    original = client.post("/api/v1/todos", json=body, headers=headers).json()
    assert original["source_id"] is None
    assert original["source_client_msg_ids"] == ["local-msg"]
    url = f"/api/v1/todos/{original['id']}"
    client.patch(url, json={"due_date": "2027-01-06"}, headers=headers)
    _upload(client, phone["token"], [_message(client_msg_id="local-msg")])
    batch = _next(client, pc["token"]).json()
    result = _result(client, pc["token"], batch["batch_id"], [
        _create_action(batch["messages"][0]["id"]),
        {"action": "update", "todo_id": original["id"], "due_date": "2026-01-01",
         "evidence": "明天下午3点"},
        {"action": "cancel", "todo_id": original["id"], "reason": "过时的模型结果"},
    ])
    assert result.json()["todos_created"] == 0
    items = client.get("/api/v1/todos", headers=headers).json()["items"]
    assert len(items) == 1
    assert items[0]["source_title"] == "项目群"
    assert items[0]["title"] == original["title"]
    assert items[0]["due_date"] == "2027-01-06"
    client.post(url + "/complete", headers=headers)
    retry = client.post("/api/v1/todos", json=body, headers=headers).json()
    assert retry["duplicate"] and retry["status"] == "done"


def test_ai_first_suggestion_merges_with_phone_then_schedule_idempotent(client, settings):
    phone, pc = _devices(client, settings)
    headers = auth(phone["token"])
    _upload(client, phone["token"], [_message(client_msg_id="origin")])
    batch = _next(client, pc["token"]).json()
    result = _result(client, pc["token"], batch["batch_id"], [
        _create_action(batch["messages"][0]["id"], evidence="编造的证据"),
    ])
    assert result.json()["warnings"]
    first = client.get("/api/v1/todos", headers=headers).json()["items"][0]
    assert first["status"] == "suggested" and first["evidence"] == ""
    assert first["source_client_msg_ids"] == ["origin"]
    body = {"title": "发表格", "source_client_msg_id": "origin", "status": "open"}
    confirmed = client.post("/api/v1/todos", json=body, headers=headers).json()
    assert confirmed["duplicate"] and confirmed["status"] == "open"
    assert first["id"] == confirmed["id"]
    url = f"/api/v1/todos/{first['id']}"
    for mid, day in [("change1", 6), ("change2", 7), ("change1", 6)]:
        body = {"due_date": f"2027-01-0{day}", "source_client_msg_id": mid}
        changed = client.patch(url, json=body, headers=headers).json()
    assert changed["due_date"] == "2027-01-07"
    assert set(changed["source_client_msg_ids"]) == {"origin", "change1", "change2"}
    client.patch(url, json={"due_date": "2027-01-09"}, headers=headers)
    changed = client.patch(url, json={**body, "source_client_msg_id": "change3"}, headers=headers)
    assert changed.json()["due_date"] == "2027-01-09"


def test_phone_suggestions_and_separate_devices(client, settings):
    body = {"title": "确定负责对象", "status": "suggested", "source_client_msg_id": "id-1",
            "assignee": "unknown", "for_me": False}
    ids = set()
    for name in ["a", "b"]:
        phone = pair(client, settings, "phone", name)
        item = client.post("/api/v1/todos", json=body, headers=auth(phone["token"])).json()
        assert item["status"] == "suggested" and not item["for_me"]
        ids.add(item["id"])
    assert len(ids) == 2


def test_agent_create_update_cancel_and_complete(
    client: TestClient, settings: Settings
) -> None:
    phone, pc = _devices(client, settings)

    first = _upload(client, phone["token"], [_message()])
    batch = _next(client, pc["token"]).json()
    assert batch["source"]["title"] == "项目群"
    assert batch["messages"][0]["text"] == "你明天下午3点前把表发我"
    message_id = batch["messages"][0]["id"]

    created = _result(
        client, pc["token"], batch["batch_id"], [_create_action(message_id)]
    )
    assert created.status_code == 200, created.text
    assert created.json()["todos_created"] == 1
    todos = client.get("/api/v1/todos", headers=auth(phone["token"])).json()["items"]
    assert len(todos) == 1
    todo = todos[0]
    assert todo["title"] == "把表发给张三"
    assert todo["status"] == "open"
    assert todo["source_title"] == "项目群"
    assert todo["due_date"] == "2026-11-11"

    again = _result(
        client, pc["token"], batch["batch_id"], [_create_action(message_id)]
    )
    assert again.status_code == 200
    assert again.json()["duplicate"] is True
    assert len(client.get("/api/v1/todos", headers=auth(phone["token"])).json()["items"]) == 1

    second = _upload(
        client,
        phone["token"],
        [_message("改成周五前", captured_at=_at(120), posted_at=_at(121))],
        client_batch_id="batch-2",
    )
    assert second.status_code == 201
    batch2 = _next(client, pc["token"]).json()
    assert batch2["context"][0]["text"] == "你明天下午3点前把表发我"
    assert batch2["open_todos"][0]["id"] == todo["id"]
    updated = _result(
        client,
        pc["token"],
        batch2["batch_id"],
        [
            {
                "action": "update",
                "todo_id": todo["id"],
                "due_text": "周五前",
                "due_date": "2026-11-13",
                "due_precision": "date",
                "due_inferred": False,
                "evidence": "改成周五前",
            }
        ],
    )
    assert updated.status_code == 200, updated.text
    changed = client.get("/api/v1/todos", headers=auth(phone["token"])).json()["items"][0]
    assert changed["due_date"] == "2026-11-13"
    assert changed["due_at"] is None
    assert changed["due_precision"] == "date"

    _upload(
        client,
        phone["token"],
        [_message("我交了", captured_at=_at(60), posted_at=_at(61))],
        client_batch_id="batch-3",
    )
    batch3 = _next(client, pc["token"]).json()
    suggested = _result(
        client,
        pc["token"],
        batch3["batch_id"],
        [{"action": "complete_suggested", "todo_id": todo["id"], "reason": "我交了"}],
    )
    assert suggested.status_code == 200
    mid = client.get("/api/v1/todos", headers=auth(phone["token"])).json()["items"][0]
    assert mid["suggested_done"] is True
    assert mid["status"] == "open"

    _upload(
        client,
        phone["token"],
        [_message("这个不用做了", captured_at=_at(30), posted_at=_at(31))],
        client_batch_id="batch-4",
    )
    batch4 = _next(client, pc["token"]).json()
    cancelled = _result(
        client,
        pc["token"],
        batch4["batch_id"],
        [{"action": "cancel", "todo_id": todo["id"], "reason": "不用了", "evidence": "这个不用做了"}],
    )
    assert cancelled.status_code == 200
    final = client.get(
        "/api/v1/todos?scope=all", headers=auth(phone["token"])
    ).json()["items"][0]
    assert final["status"] == "cancelled"


def test_agent_rejects_cross_source_update(
    client: TestClient, settings: Settings
) -> None:
    phone, pc = _devices(client, settings)
    _upload(client, phone["token"], [_message(title="项目群")])
    batch = _next(client, pc["token"]).json()
    todo_id = _result(
        client,
        pc["token"],
        batch["batch_id"],
        [_create_action(batch["messages"][0]["id"])],
    ).json()
    assert todo_id["todos_created"] == 1
    todo = client.get("/api/v1/todos", headers=auth(phone["token"])).json()["items"][0]

    _upload(
        client,
        phone["token"],
        [_message("另一个群的消息", title="另一个群", captured_at=_at(120), posted_at=_at(121))],
        client_batch_id="batch-other",
    )
    other = _next(client, pc["token"]).json()
    response = _result(
        client,
        pc["token"],
        other["batch_id"],
        [{"action": "cancel", "todo_id": todo["id"], "reason": "不该生效"}],
    )
    assert response.status_code == 200
    assert response.json()["warnings"]
    unchanged = client.get("/api/v1/todos", headers=auth(phone["token"])).json()["items"][0]
    assert unchanged["status"] == "open"


def test_lease_heartbeat_fail_and_reap(client: TestClient, settings: Settings) -> None:
    phone, pc = _devices(client, settings)
    _upload(client, phone["token"], [_message()])
    batch = _next(client, pc["token"]).json()
    beat = client.post(
        f"/api/v1/agent/chat/batches/{batch['batch_id']}/heartbeat",
        headers=auth(pc["token"]),
    )
    assert beat.status_code == 200
    assert beat.json()["lease_expires_at"]

    fail = client.post(
        f"/api/v1/agent/chat/batches/{batch['batch_id']}/fail",
        json={"error": "模型失败"},
        headers=auth(pc["token"]),
    )
    assert fail.status_code == 200
    assert fail.json()["status"] == "queued"

    second = _next(client, pc["token"])
    assert second.status_code == 200
    assert second.json()["batch_id"] == batch["batch_id"]

    from server.cleanup import cleanup_chat

    conn = connect(settings.db_path)
    try:
        conn.execute(
            "UPDATE chat_batches SET lease_expires_at='2000-01-01T00:00:00Z' WHERE id=?",
            (batch["batch_id"],),
        )
        conn.commit()
    finally:
        conn.close()
    stats = cleanup_chat(settings)
    assert stats["chat_batches_reaped"] == 1
    third = _next(client, pc["token"])
    assert third.status_code == 200

    conn = connect(settings.db_path)
    try:
        row = conn.execute(
            "SELECT attempts FROM chat_batches WHERE id=?", (batch["batch_id"],)
        ).fetchone()
        assert row["attempts"] == 3
    finally:
        conn.close()
    failed = client.post(
        f"/api/v1/agent/chat/batches/{batch['batch_id']}/fail",
        json={"error": "第三次失败"},
        headers=auth(pc["token"]),
    )
    assert failed.json()["status"] == "failed"
    assert _next(client, pc["token"]).status_code == 204


def test_agent_health_and_devices(client: TestClient, settings: Settings) -> None:
    phone, pc = _devices(client, settings)
    response = client.post(
        "/api/v1/devices/health",
        json={
            "notification_access": True,
            "accessibility_enabled": False,
            "battery_optimized": False,
            "tailscale_connected": True,
            "pending_uploads": 2,
            "note": "",
        },
        headers=auth(phone["token"]),
    )
    assert response.status_code == 200
    agent = client.post(
        "/api/v1/agent/health",
        json={"ollama_ok": True, "model": "qwen3.5:4b", "queue_depth": 1},
        headers=auth(pc["token"]),
    )
    assert agent.status_code == 200
    listing = client.get("/api/v1/devices/health", headers=auth(phone["token"]))
    assert listing.status_code == 200
    items = {item["role"]: item for item in listing.json()["items"]}
    assert items["phone"]["health"]["pending_uploads"] == 2
    assert items["pc"]["health"]["ollama_ok"] is True
    assert items["pc"]["online"] is True


def test_purge_removes_chat_but_keeps_todos(
    client: TestClient, settings: Settings
) -> None:
    phone, pc = _devices(client, settings)
    _upload(client, phone["token"], [_message()])
    batch = _next(client, pc["token"]).json()
    _result(
        client,
        pc["token"],
        batch["batch_id"],
        [_create_action(batch["messages"][0]["id"])],
    )
    response = client.post(
        "/api/v1/chat/purge", json={"confirm": True}, headers=auth(phone["token"])
    )
    assert response.status_code == 200
    assert response.json()["messages_deleted"] == 1
    assert response.json()["batches_deleted"] == 1
    conn = connect(settings.db_path)
    try:
        assert conn.execute("SELECT COUNT(*) AS n FROM chat_batches").fetchone()["n"] == 0
        assert conn.execute("SELECT COUNT(*) AS n FROM chat_messages").fetchone()["n"] == 0
        assert conn.execute("SELECT COUNT(*) AS n FROM todos").fetchone()["n"] == 1
    finally:
        conn.close()


def test_source_management(client: TestClient, settings: Settings) -> None:
    phone = pair(client, settings, "phone")
    created = client.post(
        "/api/v1/chat/sources",
        json={"app": "wechat", "title": "项目群", "aliases": ["项目组"]},
        headers=auth(phone["token"]),
    )
    assert created.status_code == 201, created.text
    source = created.json()
    assert source["aliases"] == ["项目组"]
    listing = client.get("/api/v1/chat/sources", headers=auth(phone["token"]))
    assert [item["id"] for item in listing.json()["items"]] == [source["id"]]

    patched = client.patch(
        f"/api/v1/chat/sources/{source['id']}",
        json={"aliases": ["项目群2"], "enabled": False},
        headers=auth(phone["token"]),
    )
    assert patched.status_code == 200
    assert patched.json()["enabled"] is False
    assert patched.json()["aliases"] == ["项目群2"]

    deleted = client.delete(
        f"/api/v1/chat/sources/{source['id']}", headers=auth(phone["token"])
    )
    assert deleted.status_code == 200
    assert deleted.json()["deleted"] is True

    _upload(client, phone["token"], [_message()])
    used = client.get("/api/v1/chat/sources", headers=auth(phone["token"])).json()["items"][0]
    disabled = client.delete(
        f"/api/v1/chat/sources/{used['id']}", headers=auth(phone["token"])
    )
    assert disabled.json()["deleted"] is False
    assert disabled.json()["disabled"] is True


def test_invalid_times_are_rejected(client: TestClient, settings: Settings) -> None:
    phone = pair(client, settings, "phone")
    response = _upload(
        client,
        phone["token"],
        [_message(captured_at="not-a-time")],
    )
    assert response.status_code == 400
    response = _upload(
        client,
        phone["token"],
        [_message(posted_at="not-a-time")],
        client_batch_id="batch-bad-posted",
    )
    assert response.status_code == 400


def test_todo_push_lane_is_separate_from_notes(
    client: TestClient, settings: Settings
) -> None:
    phone, pc = _devices(client, settings)
    _upload(client, phone["token"], [_message()])
    batch = _next(client, pc["token"]).json()
    notes_before = notify.current_version("notes")
    todos_before = notify.current_version("todos")
    _result(
        client,
        pc["token"],
        batch["batch_id"],
        [_create_action(batch["messages"][0]["id"])],
    )
    assert notify.current_version("todos") > todos_before
    assert notify.current_version("notes") == notes_before

    data = b"meeting audio bytes"
    recording = create_recording(client, phone["token"], data)
    upload_all_chunks(client, phone["token"], recording, data)
    todos_before_recording = notify.current_version("todos")
    complete(client, phone["token"], recording["recording_id"])
    assert notify.current_version("todos") == todos_before_recording
    assert notify.current_version("notes") > notes_before


def test_permissions_limits_and_disabled(tmp_path: Path) -> None:
    settings = Settings.create(
        tmp_path / "limits",
        pairing_pepper="x",
        chat_batch_max_bytes=1024,
        chat_rate_limit_per_hour=1,
    )
    settings.ensure_dirs()
    init_db(settings.db_path)
    with TestClient(create_app(settings)) as client:
        phone, pc = _devices(client, settings)
        denied = client.get("/api/v1/todos", headers=auth(pc["token"]))
        assert denied.status_code == 403
        big = _upload(client, phone["token"], [_message("长" * 900)])
        assert big.status_code == 413
        first = _upload(
            client, phone["token"], [_message("第一条")], client_batch_id="rate-1"
        )
        assert first.status_code == 201
        second = _upload(
            client, phone["token"], [_message("第二条")], client_batch_id="rate-2"
        )
        assert second.status_code == 429

    disabled = Settings.create(tmp_path / "disabled", pairing_pepper="x", chat_enabled=False)
    disabled.ensure_dirs()
    init_db(disabled.db_path)
    with TestClient(create_app(disabled)) as client:
        phone = pair(client, disabled, "phone")
        response = _upload(client, phone["token"], [_message()])
        assert response.status_code == 404
