from datetime import datetime, timezone

import pytest

from server.chat_common import apply_todo_update
from server.db import SCHEMA, connect, init_db
from server.schemas import ChatActionUpdate
from server.todo_deadlines import date_deadline_end, prominence_elapsed
from server.utils import iso

from .conftest import auth, pair
from .test_recording_tasks import _note, _signed_timeline
from server.recording_tasks import sync_recording_tasks


@pytest.mark.parametrize(("day", "zone", "expected"), [
    ("2026-03-08", "America/New_York", "2026-03-09T04:00:00+00:00"),
    ("2026-11-01", "America/New_York", "2026-11-02T05:00:00+00:00"),
    ("2026-09-05", "America/Santiago", "2026-09-06T04:00:00+00:00"),
    ("2026-10-31", "America/Havana", "2026-11-01T04:00:00+00:00"),
    ("2011-12-29", "Pacific/Apia", "2011-12-30T10:00:00+00:00"),
])
def test_source_calendar_day_keeps_dst_length(day, zone, expected):
    assert date_deadline_end(day, zone).isoformat() == expected


def test_legacy_timezone_is_not_invented_and_cancelled_window_stays_terminal():
    row = dict(due_at=None, due_date="2026-03-08", due_timezone=None,
               prominence_started_at="2026-03-08T05:00:00Z", prominence_cancelled_at=None)
    now = datetime(2026, 3, 10, tzinfo=timezone.utc)
    assert date_deadline_end(row["due_date"], None) is None
    assert not prominence_elapsed(row, now)
    row["due_timezone"] = "America/New_York"
    assert prominence_elapsed(row, now)
    row["prominence_cancelled_at"] = "2026-03-08T06:00:00Z"
    assert not prominence_elapsed(row, now)


def test_timezone_migration_preserves_legacy_dates_and_existing_stop(tmp_path):
    path = tmp_path / "old-todos.db"
    db = connect(path)
    try:
        db.executescript(SCHEMA)
        with db:
            db.execute("INSERT INTO todos(id,title,due_date,due_precision,created_at,updated_at) "
                       "VALUES ('legacy-date','synthetic','2026-12-20','date','2026-12-18T00:00:00Z','2026-12-18T00:00:00Z')")
    finally:
        db.close()
    init_db(path)
    db = connect(path)
    try:
        row = db.execute("SELECT * FROM todos WHERE id='legacy-date'").fetchone()
        assert row["due_date"] == "2026-12-20" and row["due_timezone"] is None
        with db:
            db.execute("UPDATE todos SET due_timezone='Asia/Shanghai',prominence_started_at='2026-12-18T00:00:00Z',"
                       "prominence_cancelled_at='2026-12-18T01:00:00Z' WHERE id='legacy-date'")
    finally:
        db.close()
    init_db(path)
    db = connect(path)
    try:
        row = db.execute("SELECT * FROM todos WHERE id='legacy-date'").fetchone()
        assert row["due_timezone"] == "Asia/Shanghai"
        assert row["prominence_cancelled_at"] == "2026-12-18T01:00:00Z"
    finally:
        db.close()


def test_date_timezone_roundtrip_patch_and_clear(client, settings):
    phone = pair(client, settings)
    headers = auth(phone["token"])
    response = client.post("/api/v1/todos", headers=headers, json={
        "title": "synthetic task", "due_date": "2026-12-20", "due_timezone": "Asia/Shanghai"})
    assert response.status_code == 201, response.text
    item = response.json()
    assert item["due_timezone"] == "Asia/Shanghai"
    assert client.get("/api/v1/todos", headers=headers).json()["items"][0]["due_timezone"] == "Asia/Shanghai"
    path = "/api/v1/todos/" + item["id"]
    # An older client may change the date without a timezone; retain the source.
    revised = client.patch(path, headers=headers, json={"due_date": "2026-12-21"}).json()
    assert revised["due_timezone"] == "Asia/Shanghai"
    revised = client.patch(path, headers=headers, json={"due_at": "2026-12-21T13:00:00Z"}).json()
    assert revised["due_timezone"] is None
    assert client.patch(path, headers=headers, json={"due_date": "2026-12-21", "due_timezone": "+08:00"}).status_code == 422
    legacy = client.post("/api/v1/todos", headers=headers, json={"title": "legacy date", "due_date": "2026-12-20"})
    assert legacy.status_code == 201 and legacy.json()["due_timezone"] is None


@pytest.mark.parametrize("channel", ["phone", "agent", "reopen"])
def test_source_date_expiry_prevents_extension_or_reopen_from_reviving(client, settings, monkeypatch, channel):
    phone, db = _note(client, settings)
    try:
        first = "2026-03-08T05:00:00Z"
        now = datetime(2026, 3, 9, 4, tzinfo=timezone.utc)
        with db:
            sync_recording_tasks(db, settings, "note-stable-id", user_id=phone["user_id"], transcript="小茗，请提交实验报告")
            task_id = db.execute("SELECT id FROM todos").fetchone()[0]
            db.execute("UPDATE todos SET prominence_started_at=?,due_date='2026-03-08',due_timezone='America/New_York' WHERE id=?", (first, task_id))
            if channel == "reopen":
                db.execute("UPDATE todos SET status='dismissed' WHERE id=?", (task_id,))
        if channel == "agent":
            monkeypatch.setattr("server.chat_common.iso", lambda *args: iso(now))
            with db:
                assert apply_todo_update(db, settings, batch_id=None, user_id=phone["user_id"], action=ChatActionUpdate(
                    action="update", todo_id=task_id, due_date="2026-03-12")) is None
            item = client.get("/api/v1/todos", headers=auth(phone["token"])).json()["items"][0]
        else:
            monkeypatch.setattr("server.routers.todos.iso", lambda *args: iso(now))
            path = "/api/v1/todos/" + task_id
            response = client.post(path + "/reopen", headers=auth(phone["token"])) if channel == "reopen" else client.patch(
                path, headers=auth(phone["token"]), json={"due_date": "2026-03-12"})
            assert response.status_code == 200, response.text
            item = response.json()
        assert item["prominence_cancelled_at"] == iso(now)
        assert item["prominence_started_at"] == first
        assert item["due_timezone"] == "America/New_York"
        assert item["status"] == "open"
    finally:
        db.close()


def test_recording_date_task_uses_verified_recording_zone(client, settings):
    phone, db = _note(client, settings)
    try:
        with db:
            _signed_timeline(db, settings, phone["user_id"])
            assert sync_recording_tasks(db, settings, "note-stable-id", user_id=phone["user_id"],
                                        transcript="小茗，请明天提交实验报告") == 1
        item = client.get("/api/v1/todos", headers=auth(phone["token"])).json()["items"][0]
        assert item["due_date"] == "2026-12-19"
        assert item["due_timezone"] == "Asia/Shanghai"
    finally:
        db.close()
