from __future__ import annotations

from server.db import connect

from .conftest import auth
from .test_accounts import pair_user, register_user
from .test_chat_flow import _create_action, _message, _next, _result, _upload


def _two_users(client, settings):
    account_a = register_user(client, settings, "tenant.a")
    account_b = register_user(client, settings, "tenant.b")
    phone_a, phone_b = pair_user(client, account_a), pair_user(client, account_b)
    pc_a, pc_b = pair_user(client, account_a, "pc"), pair_user(client, account_b, "pc")
    return phone_a, phone_b, pc_a, pc_b


def test_sources_with_same_title_are_private(client, settings):
    phone_a, phone_b, _, _ = _two_users(client, settings)
    payload = {"app": "wechat", "title": "synthetic same title", "aliases": ["synthetic alias"]}
    created = []
    for phone in (phone_a, phone_b):
        response = client.post("/api/v1/chat/sources", json=payload, headers=auth(phone["token"]))
        assert response.status_code == 201, response.text
        created.append(response.json())
    assert created[0]["id"] != created[1]["id"]
    for index, phone in enumerate((phone_a, phone_b)):
        listed = client.get("/api/v1/chat/sources", headers=auth(phone["token"])).json()["items"]
        assert [row["id"] for row in listed] == [created[index]["id"]]
    foreign = f"/api/v1/chat/sources/{created[0]['id']}"
    assert client.patch(foreign, json={"title": "intrusion"}, headers=auth(phone_b["token"])).status_code == 404
    assert client.delete(foreign, headers=auth(phone_b["token"])).status_code == 404
    assert client.patch(foreign, json={"title": "own rename"}, headers=auth(phone_a["token"])).status_code == 200


def test_pc_review_claim_health_and_result_are_owner_scoped(client, settings):
    phone_a, phone_b, pc_a, pc_b = _two_users(client, settings)
    first = _upload(client, phone_a["token"], [_message(client_msg_id="same-client-message")]).json()
    review = client.get("/api/v1/agent/chat/review", headers=auth(pc_b["token"])).json()
    assert review["messages"] == []
    assert _next(client, pc_b["token"]).status_code == 204
    assert client.post("/api/v1/agent/health", json={}, headers=auth(pc_b["token"])).status_code == 200
    db = connect(settings.db_path)
    try:
        assert db.execute("SELECT queue_depth,user_id FROM device_health WHERE device_id=?",
                          (pc_b["device_id"],)).fetchone()["queue_depth"] == 0
    finally:
        db.close()
    assert client.get(f"/api/v1/chat/batches/{first['batch_id']}", headers=auth(phone_b["token"])).status_code == 404
    second = _upload(client, phone_b["token"], [_message(client_msg_id="same-client-message")]).json()
    claimed_a = _next(client, pc_a["token"]).json()
    claimed_b = _next(client, pc_b["token"]).json()
    assert claimed_a["batch_id"] == first["batch_id"]
    assert claimed_b["batch_id"] == second["batch_id"]
    assert claimed_a["source"]["id"] != claimed_b["source"]["id"]
    assert claimed_a["context"] == claimed_b["context"] == []
    assert claimed_a["open_todos"] == claimed_b["open_todos"] == []
    assert len(client.get("/api/v1/agent/chat/review", headers=auth(pc_b["token"])).json()["messages"]) == 1
    for batch in (first, second):
        other_pc = pc_b if batch is first else pc_a
        assert _result(client, other_pc["token"], batch["batch_id"], []).status_code == 404
        assert client.post(f"/api/v1/agent/chat/batches/{batch['batch_id']}/fail",
                           json={"error": "intrusion"}, headers=auth(other_pc["token"])).status_code == 404
        assert client.post(f"/api/v1/agent/chat/batches/{batch['batch_id']}/heartbeat",
                           headers=auth(other_pc["token"])).status_code == 409
    own_result = _result(client, pc_a["token"], first["batch_id"],
                         [_create_action(claimed_a["messages"][0]["id"])])
    assert own_result.status_code == 200, own_result.text
    assert own_result.json()["todos_created"] == 1
    assert _result(client, pc_b["token"], first["batch_id"], []).status_code == 404
    todo_id = client.get("/api/v1/todos", headers=auth(phone_a["token"])).json()["items"][0]["id"]
    # A model output is untrusted even when the caller legitimately owns its lease.
    attacks = [
        {"action": "update", "todo_id": todo_id, "title": "intrusion", "evidence": "你明天下午3点前把表发我"},
        {"action": "cancel", "todo_id": todo_id, "evidence": "你明天下午3点前把表发我"},
        {"action": "complete_suggested", "todo_id": todo_id, "evidence": "你明天下午3点前把表发我"},
    ]
    malicious = _result(client, pc_b["token"], second["batch_id"], attacks)
    assert malicious.status_code == 200, malicious.text
    assert len(malicious.json()["warnings"]) == 3
    assert client.get("/api/v1/todos", headers=auth(phone_b["token"])).json()["items"] == []
    db = connect(settings.db_path)
    try:
        todo = db.execute("SELECT * FROM todos WHERE id=?", (todo_id,)).fetchone()
        assert todo["title"] == "把表发给张三" and todo["status"] == "open"
        assert not todo["suggested_done"]
        for table in ("todos", "todo_events", "todo_message_refs"):
            rows = db.execute(f"SELECT user_id FROM {table}").fetchall()
            assert rows and all(row["user_id"] == phone_a["user_id"] for row in rows)
    finally:
        db.close()
    # Purging B's messages also leaves A's conversation and task intact.
    purged = client.post("/api/v1/chat/purge", json={"confirm": True}, headers=auth(phone_b["token"]))
    assert purged.status_code == 200, purged.text
    assert len(client.get("/api/v1/chat/sources", headers=auth(phone_a["token"])).json()["items"]) == 1


def test_expired_leases_are_reaped_only_within_owner(client, settings):
    phone_a, _, pc_a, pc_b = _two_users(client, settings)
    batch = _upload(client, phone_a["token"], [_message()]).json()
    assert _next(client, pc_a["token"]).status_code == 200
    db = connect(settings.db_path)
    try:
        with db:
            db.execute("UPDATE chat_batches SET lease_expires_at='2000-01-01T00:00:00Z' WHERE id=?", (batch["batch_id"],))
        assert _next(client, pc_b["token"]).status_code == 204
        assert db.execute("SELECT status FROM chat_batches WHERE id=?", (batch["batch_id"],)).fetchone()[0] == "processing"
        assert client.post(f"/api/v1/agent/chat/batches/{batch['batch_id']}/fail", json={"error": "late"},
                           headers=auth(pc_a["token"])).status_code == 409
        assert _result(client, pc_a["token"], batch["batch_id"], []).status_code == 409
        assert _next(client, pc_a["token"]).json()["batch_id"] == batch["batch_id"]
    finally:
        db.close()


def test_chat_notification_watermarks_are_durable_and_owner_scoped(client, settings):
    phone_a, phone_b, pc_a, pc_b = _two_users(client, settings)
    path = "/api/v1/agent/chat/notifications?wait=0"
    before_a = client.get(path, headers=auth(pc_a["token"])).json()["version"]
    before_b = client.get(path, headers=auth(pc_b["token"])).json()["version"]
    _upload(client, phone_a["token"], [_message()])
    changed_a = client.get(f"{path}&since={before_a}", headers=auth(pc_a["token"])).json()
    changed_b = client.get(f"{path}&since={before_b}", headers=auth(pc_b["token"])).json()
    assert changed_a["changed"] and changed_a["version"] > before_a
    assert not changed_b["changed"] and changed_b["version"] == before_b
    _upload(client, phone_b["token"], [_message()])
    assert client.get(f"{path}&since={before_b}", headers=auth(pc_b["token"])).json()["changed"]
    unchanged_a = client.get(f"{path}&since={changed_a['version']}", headers=auth(pc_a["token"])).json()
    assert not unchanged_a["changed"]
