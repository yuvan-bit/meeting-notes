from __future__ import annotations

from datetime import timedelta

from fastapi.testclient import TestClient

from server.cleanup import cleanup, cleanup_chat
from server.config import Settings
from server.db import connect
from server.utils import iso, utcnow

from .conftest import pair


def _insert_chat_data(settings: Settings) -> None:
    now = utcnow()
    conn = connect(settings.db_path)
    try:
        conn.execute(
            "INSERT INTO chat_sources(id, provider, app, title, normalized_title, "
            "aliases_json, enabled, created_at, updated_at) "
            "VALUES ('sr_old', 'android_notifications', 'wechat', '旧群', '旧群', '[]', 1, ?, ?)",
            (iso(now - timedelta(days=40)), iso(now - timedelta(days=40))),
        )
        conn.execute(
            "INSERT INTO chat_batches(id, device_id, client_batch_id, provider, status, "
            "message_count, created_at) "
            "SELECT 'cb_expired', id, 'old-1', 'android_notifications', 'queued', 1, ? "
            "FROM devices WHERE role='phone' LIMIT 1",
            (iso(now - timedelta(hours=25)),),
        )
        conn.execute(
            "INSERT INTO chat_batches(id, device_id, client_batch_id, provider, status, "
            "message_count, created_at) "
            "SELECT 'cb_metadata', id, 'old-2', 'android_notifications', 'done', 1, ? "
            "FROM devices WHERE role='phone' LIMIT 1",
            (iso(now - timedelta(days=31)),),
        )
        conn.execute(
            "INSERT INTO chat_messages(id, batch_id, source_id, device_id, app, "
            "conversation_title, text, captured_at, content_hash, created_at) "
            "SELECT 'msg_expired', 'cb_expired', 'sr_old', id, 'wechat', '旧群', '旧消息', ?, "
            "'hash1', ? FROM devices WHERE role='phone' LIMIT 1",
            (iso(now - timedelta(hours=25)), iso(now - timedelta(hours=25))),
        )
        conn.execute(
            "INSERT INTO chat_messages(id, batch_id, source_id, device_id, app, "
            "conversation_title, text, captured_at, content_hash, created_at) "
            "SELECT 'msg_metadata', 'cb_metadata', 'sr_old', id, 'wechat', '旧群', '更旧的完成消息', ?, "
            "'hash2', ? FROM devices WHERE role='phone' LIMIT 1",
            (iso(now - timedelta(days=31)), iso(now - timedelta(days=31))),
        )
        conn.execute(
            "INSERT INTO todos(id, source_id, batch_id, created_by_device_id, title, "
            "status, created_at, updated_at, deleted_at) VALUES "
            "('todo_batch', 'sr_old', 'cb_metadata', NULL, '旧待办', 'open', ?, ?, NULL)",
            (iso(now - timedelta(days=31)), iso(now - timedelta(days=31))),
        )
        conn.execute(
            "INSERT INTO todos(id, source_id, batch_id, created_by_device_id, title, "
            "status, created_at, updated_at, deleted_at) VALUES "
            "('todo_tombstone', 'sr_old', NULL, NULL, '已删待办', 'done', ?, ?, ?)",
            (
                iso(now - timedelta(days=100)),
                iso(now - timedelta(days=100)),
                iso(now - timedelta(days=91)),
            ),
        )
        conn.execute(
            "INSERT INTO todo_events(id, todo_id, type, created_at) "
            "VALUES ('evt_old', 'todo_batch', 'update', ?)",
            (iso(now - timedelta(days=181)),),
        )
        conn.execute(
            "INSERT INTO device_health(device_id, last_seen_at) "
            "SELECT id, ? FROM devices WHERE role='phone' LIMIT 1",
            (iso(now - timedelta(days=31)),),
        )
        conn.commit()
    finally:
        conn.close()


def test_cleanup_chat_retention(client: TestClient, settings: Settings) -> None:
    pair(client, settings, "phone")
    _insert_chat_data(settings)
    stats = cleanup_chat(settings)
    assert stats["chat_batches_expired"] == 1
    assert stats["chat_messages_deleted"] == 2
    assert stats["chat_batches_deleted"] == 1
    assert stats["todo_events_deleted"] == 1
    assert stats["todos_purged"] == 1
    assert stats["device_health_deleted"] == 1

    conn = connect(settings.db_path)
    try:
        batches = {
            row["id"]: row["status"]
            for row in conn.execute("SELECT id, status FROM chat_batches").fetchall()
        }
        assert batches == {"cb_expired": "expired"}
        assert conn.execute("SELECT COUNT(*) AS n FROM chat_messages").fetchone()["n"] == 0
        todo = conn.execute("SELECT batch_id FROM todos WHERE id='todo_batch'").fetchone()
        assert todo["batch_id"] is None
        assert (
            conn.execute("SELECT COUNT(*) AS n FROM todos WHERE id='todo_tombstone'").fetchone()["n"]
            == 0
        )
    finally:
        conn.close()

    overall = cleanup(settings)
    assert overall["chat"]["chat_batches_deleted"] == 0
    assert overall["chat"]["chat_messages_deleted"] == 0
