from __future__ import annotations

import json
from datetime import datetime, timedelta, timezone

import pytest

from server.accounts import issue_invite
from server.db import connect
from server.recording_tasks import recording_task_candidates, sync_recording_tasks
from server.recording_clock import ClockProbe, issue_receipt
from server.utils import iso

from .conftest import auth, complete, create_recording, pair, request_registration_code, upload_all_chunks


def _note(client, settings, content_type="course"):
    phone = pair(client, settings)
    recording = create_recording(client, phone["token"], b"1234")
    upload_all_chunks(client, phone["token"], recording, b"1234")
    job = complete(client, phone["token"], recording["recording_id"])
    db = connect(settings.db_path)
    with db:
        db.execute(
            "INSERT INTO notes(id,user_id,job_id,content_type,topic,dir_rel,files_json,created_at,updated_at) "
            "VALUES ('note-stable-id',?,?,?,?,?,'[]',?,?)",
            (phone["user_id"], job["job_id"], content_type, "synthetic", "synthetic", iso(), iso()),
        )
        history = {"history": {"profile_id": "p1", "versions": [
            {"version_id": "v1", "names": ["小茗"], "class_names": ["一班"], "course_ids": ["course-1"]}
        ], "source_versions": []}}
        db.execute(
            "INSERT INTO personal_objects(user_id,kind,object_id,revision,payload_json,created_at,updated_at) "
            "VALUES (?,'profile','p1',1,?,?,?)", (phone["user_id"], json.dumps(history), iso(), iso()),
        )
    return phone, db


def test_task_filter_uses_same_clause_and_exact_name():
    cases = [
        ("小茗，请提交实验报告。小张，请整理会议纪要。", 1),
        ("请小茗明天提交实验报告", 1),
        ("小茗同学请完成练习", 1),
        ("小茗丰，请提交实验报告", 0),
        ("小张，请联系小茗提交材料", 0),
        ("小茗是今天的主持人。小张请提交报告", 0),
        ("小茗、王甲、李乙", 0),
        ("小茗已经完成报告", 0),
        ("我负责整理报告", 0),
        ("大家请完成作业", 0),
    ]
    for transcript, expected in cases:
        assert len(recording_task_candidates(transcript, names=["", "小茗"])) == expected, transcript
    assert not recording_task_candidates("大家请完成作业", names=[], confirmed_course=True, content_type="meeting")
    assert recording_task_candidates("大家请完成作业", names=[], confirmed_course=True, content_type="course")[0].confirmed
    assert recording_task_candidates("一班全体同学请完成作业", names=[], class_names=["一班"], content_type="course")[0].confirmed


@pytest.mark.parametrize("transcript", [
    "小张，请整理大家的实验报告",
    "小张，请提醒大家完成作业",
    "请小张通知全班同学提交作业",
    "小张负责指导大家提交报告",
    "小张，请帮助所有同学填写报名表",
    "小张，大家的实验报告请整理",
])
def test_collective_as_another_persons_task_object_does_not_assign_user(transcript):
    assert not recording_task_candidates(transcript, names=["小茗"], confirmed_course=True, content_type="course")


@pytest.mark.parametrize("transcript", [
    "老师：大家请完成作业",
    "请全班同学提交实验报告",
    "一班全体同学请完成练习",
])
def test_collective_recipient_retains_course_evidence(transcript):
    tasks = recording_task_candidates(transcript, names=["小茗"], confirmed_course=True, content_type="course")
    assert len(tasks) == 1 and tasks[0].confirmed


def test_recording_task_requires_owner_and_keeps_first_start_and_cancel(client, settings):
    phone, db = _note(client, settings)
    text = "小茗，请明天15:00前提交实验报告。小张，请整理会议纪要。"
    try:
        with db:
            assert sync_recording_tasks(db, settings, "note-stable-id", user_id="9999", transcript=text) == 0
            assert sync_recording_tasks(db, settings, "note-stable-id", user_id=phone["user_id"], transcript=text) == 1
        item = client.get("/api/v1/todos", headers=auth(phone["token"])).json()["items"][0]
        assert item["source_note_id"] == "note-stable-id"
        assert item["prominence_started_at"] and not item["prominence_cancelled_at"]
        assert item["due_at"] is None and item["due_date"] is None
        path = "/api/v1/todos/" + item["id"]
        # Cancellation commutes with a stale automatic deadline update.
        response = client.patch(path, json={"prominence_cancelled_at": iso(), "client_updated_at": "2020-01-01T00:00:00Z"}, headers=auth(phone["token"]))
        assert response.status_code == 200, response.text
        cancelled = response.json()
        assert cancelled["status"] == "open" and cancelled["prominence_cancelled_at"]
        with db:
            assert sync_recording_tasks(db, settings, "note-stable-id", user_id=phone["user_id"], transcript=text) == 0
            # A time-only correction cannot generate a new task and revive emphasis.
            assert sync_recording_tasks(db, settings, "note-stable-id", user_id=phone["user_id"], transcript=text.replace("15:00", "16:00")) == 0
        current = client.get("/api/v1/todos", headers=auth(phone["token"])).json()["items"]
        assert len(current) == 1
        assert current[0]["prominence_started_at"] == item["prominence_started_at"]
        assert current[0]["prominence_cancelled_at"] == cancelled["prominence_cancelled_at"]
        client.post(path + "/complete", headers=auth(phone["token"]))
        reopened = client.post(path + "/reopen", headers=auth(phone["token"]))
        assert reopened.json()["prominence_cancelled_at"] == cancelled["prominence_cancelled_at"]
    finally:
        db.close()


def test_unknown_profile_version_is_suggested_without_emphasis(client, settings):
    phone, db = _note(client, settings)
    try:
        with db:
            payload = json.loads(db.execute("SELECT payload_json FROM personal_objects").fetchone()[0])
            payload["history"]["versions"][0]["effective_from"] = "2026-12-18T00:00:00Z"
            db.execute("UPDATE personal_objects SET payload_json=?", (json.dumps(payload),))
            assert sync_recording_tasks(db, settings, "note-stable-id", user_id=phone["user_id"], transcript="小茗，请提交实验报告") == 1
        item = client.get("/api/v1/todos", headers=auth(phone["token"])).json()["items"][0]
        assert item["status"] == "suggested" and not item["for_me"]
        assert item["prominence_started_at"] is None
    finally:
        db.close()


def test_client_cannot_attach_foreign_note_or_start_unknown_task(client, settings):
    phone = pair(client, settings)
    headers = auth(phone["token"])
    response = client.post("/api/v1/todos", headers=headers, json={"title": "synthetic", "source_note_id": "not-owned", "prominence_started_at": iso()})
    assert response.status_code == 404
    response = client.post("/api/v1/todos", headers=headers, json={"title": "synthetic", "prominence_started_at": iso()})
    assert response.status_code == 400


def _signed_timeline(db, settings, owner):
    recording = db.execute("SELECT * FROM recordings WHERE user_id=?", (owner,)).fetchone()
    wall = int(datetime(2026, 12, 18, 1, tzinfo=timezone.utc).timestamp() * 1000)
    stamp = lambda offset: iso(datetime.fromtimestamp((wall + offset) / 1000, timezone.utc))
    timeline = {
        "version": 1, "started_at": stamp(200), "ended_at": stamp(60200),
        "device_started_at_ms": wall + 200, "device_ended_at_ms": wall + 60200,
        "clock_status": "device_unverified", "interrupted": False, "timezone": "Asia/Shanghai",
        "clock_anchor": {"receipt": issue_receipt(settings, {"id": recording["device_id"], "user_id": owner},
            ClockProbe(wall_ms=wall, elapsed_ms=1000, boot_id="synthetic"), now_ms=wall),
            "boot_id": "synthetic",
            "received_elapsed_ms": 1100, "recording_started_elapsed_ms": 1200, "recording_ended_elapsed_ms": 61200},
        "segments": [{"started_at": stamp(200), "ended_at": stamp(60200), "audio_start_ms": 0, "audio_end_ms": 60000}],
    }
    db.execute("INSERT INTO recording_timelines(recording_id,user_id,payload_json) VALUES (?,?,?)",
               (recording["id"], owner, json.dumps(timeline)))


def _backfill_fixture(db, settings, owner, transcript="小茗，请提交实验报告"):
    recording = db.execute("SELECT * FROM recordings WHERE user_id=?", (owner,)).fetchone()
    note_dir = settings.notes_dir / "synthetic"
    note_dir.mkdir(parents=True, exist_ok=True)
    (note_dir / "transcript.txt").write_text(transcript, encoding="utf-8")
    return recording["id"]


def _other_registered_phone(client, settings):
    email = "other-backfill@example.test"
    conn = connect(settings.db_path)
    try:
        invite, _ = issue_invite(conn)
    finally:
        conn.close()
    verification_code = request_registration_code(client, invite, email)
    registered = client.post("/api/v1/accounts/register", json={
        "invite_code": invite, "email": email, "verification_code": verification_code,
        "password": "synthetic-password-2026", "display_name": "Synthetic Other",
    })
    assert registered.status_code == 201, registered.text
    pairing = client.post("/api/v1/accounts/pairing-codes", json={"role": "phone"},
                          headers=auth(registered.json()["token"]))
    assert pairing.status_code == 201, pairing.text
    response = client.post("/api/v1/pair", json={
        "code": pairing.json()["code"], "device_name": "synthetic-other-device", "role": "phone",
    })
    assert response.status_code == 201, response.text
    return response.json()


def test_user_triggered_backfill_is_owner_scoped_idempotent_and_preserves_terminal_state(client, settings):
    phone, db = _note(client, settings)
    try:
        with db:
            _signed_timeline(db, settings, phone["user_id"])
            recording_id = _backfill_fixture(db, settings, phone["user_id"])
        path = f"/api/v1/recordings/{recording_id}/tasks/backfill"
        first = client.post(path, headers=auth(phone["token"]))
        assert first.status_code == 200, first.text
        assert first.json()["created"] == 1
        assert first.json()["profile_revision"] == 1
        assert first.json()["idempotent"] is True
        task = client.get("/api/v1/todos", headers=auth(phone["token"])).json()["items"][0]
        assert task["source_note_id"] == "note-stable-id"
        assert task["status"] == "open" and task["prominence_started_at"]

        completed = client.post(f"/api/v1/todos/{task['id']}/complete", headers=auth(phone["token"]))
        assert completed.status_code == 200
        second = client.post(path, headers=auth(phone["token"]))
        assert second.status_code == 200 and second.json()["created"] == 0
        current = client.get("/api/v1/todos?scope=completed", headers=auth(phone["token"])).json()["items"]
        assert len(current) == 1 and current[0]["status"] == "done"

        other = _other_registered_phone(client, settings)
        foreign = client.post(path, headers=auth(other["token"]))
        assert foreign.status_code == 404
    finally:
        db.close()


@pytest.mark.parametrize("blocker", ["missing_profile", "untrusted_timeline"])
def test_user_triggered_backfill_requires_profile_and_trusted_capture_time(client, settings, blocker):
    phone, db = _note(client, settings)
    try:
        recording_id = _backfill_fixture(db, settings, phone["user_id"])
        if blocker == "missing_profile":
            with db:
                db.execute("UPDATE personal_objects SET deleted_at=? WHERE user_id=? AND kind='profile'",
                           (iso(), phone["user_id"]))
                _signed_timeline(db, settings, phone["user_id"])
        response = client.post(f"/api/v1/recordings/{recording_id}/tasks/backfill",
                               headers=auth(phone["token"]))
        assert response.status_code == 409
        assert client.get("/api/v1/todos", headers=auth(phone["token"])).json()["items"] == []
    finally:
        db.close()


def test_user_triggered_backfill_keeps_identity_version_mismatch_as_suggestion(client, settings):
    phone, db = _note(client, settings)
    try:
        with db:
            _signed_timeline(db, settings, phone["user_id"])
            recording_id = _backfill_fixture(db, settings, phone["user_id"])
            payload = json.loads(db.execute("SELECT payload_json FROM personal_objects WHERE user_id=?",
                                            (phone["user_id"],)).fetchone()[0])
            payload["history"]["versions"][0]["effective_from"] = "2026-12-19T00:00:00Z"
            db.execute("UPDATE personal_objects SET revision=revision+1,payload_json=? WHERE user_id=? AND kind='profile'",
                       (json.dumps(payload), phone["user_id"]))
        response = client.post(f"/api/v1/recordings/{recording_id}/tasks/backfill",
                               headers=auth(phone["token"]))
        assert response.status_code == 200, response.text
        assert response.json()["created"] == 1 and response.json()["profile_revision"] == 2
        item = client.get("/api/v1/todos", headers=auth(phone["token"])).json()["items"][0]
        assert item["status"] == "suggested" and not item["for_me"]
        assert item["prominence_started_at"] is None
    finally:
        db.close()


def test_capture_receipt_resolves_historical_identity_and_relative_deadline(client, settings):
    phone, db = _note(client, settings)
    try:
        with db:
            _signed_timeline(db, settings, phone["user_id"])
            history = {"history": {"versions": [{"names": ["旧昵称"], "effective_from": "2026-12-17T00:00:00Z", "effective_until": "2026-12-19T00:00:00Z"}]}}
            db.execute("UPDATE personal_objects SET payload_json=?", (json.dumps(history),))
            assert sync_recording_tasks(db, settings, "note-stable-id", user_id=phone["user_id"],
                                        transcript="旧昵称，请明天下午3点前提交实验报告") == 1
        item = client.get("/api/v1/todos", headers=auth(phone["token"])).json()["items"][0]
        assert item["status"] == "open" and item["prominence_started_at"]
        assert item["due_at"] == "2026-12-19T07:00:00Z"
    finally:
        db.close()


def test_capture_spanning_profile_change_or_error_boundary_cannot_confirm(client, settings):
    phone, db = _note(client, settings)
    try:
        with db:
            _signed_timeline(db, settings, phone["user_id"])
            history = {"history": {"versions": [
                {"names": ["小茗"], "effective_until": "2026-12-18T01:00:30Z"},
                {"names": ["小明"], "effective_from": "2026-12-18T01:00:30Z"},
            ]}}
            db.execute("UPDATE personal_objects SET payload_json=?", (json.dumps(history),))
            assert sync_recording_tasks(db, settings, "note-stable-id", user_id=phone["user_id"], transcript="小茗，请提交实验报告") == 1
        item = client.get("/api/v1/todos", headers=auth(phone["token"])).json()["items"][0]
        assert item["status"] == "suggested" and item["prominence_started_at"] is None
    finally:
        db.close()


@pytest.mark.parametrize("deadline", ["explicit", "unknown"])
def test_schedule_extension_after_elapsed_window_cannot_revive_emphasis(client, settings, deadline):
    phone, db = _note(client, settings)
    headers = auth(phone["token"])
    try:
        with db:
            sync_recording_tasks(db, settings, "note-stable-id", user_id=phone["user_id"],
                                 transcript="小茗，请提交实验报告")
            task_id = db.execute("SELECT id FROM todos").fetchone()[0]
            now = datetime.now(timezone.utc)
            first = iso(now - timedelta(days=2))
            due = iso(now - timedelta(hours=1)) if deadline == "explicit" else None
            db.execute("UPDATE todos SET prominence_started_at=?,due_at=? WHERE id=?", (first, due, task_id))
        path = "/api/v1/todos/" + task_id
        revised = client.patch(path, headers=headers, json={"due_at": iso(now + timedelta(days=1)), "due_precision": "datetime"})
        assert revised.status_code == 200, revised.text
        item = revised.json()
        assert item["status"] == "open" and item["prominence_cancelled_at"]
        assert item["prominence_started_at"] == first
        stop = item["prominence_cancelled_at"]
        stale = client.patch(path, headers=headers, json={"prominence_cancelled_at": iso(now - timedelta(hours=1)), "client_updated_at": "2000-01-01T00:00:00Z"})
        assert stale.status_code == 200 and stale.json()["prominence_cancelled_at"] == stop
        reopened = client.post(path + "/reopen", headers=headers)
        assert reopened.status_code == 200 and reopened.json()["prominence_cancelled_at"] == stop
    finally:
        db.close()


def test_reopen_after_elapsed_window_keeps_task_without_emphasis(client, settings):
    phone, db = _note(client, settings)
    try:
        with db:
            sync_recording_tasks(db, settings, "note-stable-id", user_id=phone["user_id"],
                                 transcript="小茗，请提交实验报告")
            task_id = db.execute("SELECT id FROM todos").fetchone()[0]
            first = iso(datetime.now(timezone.utc) - timedelta(days=2))
            db.execute("UPDATE todos SET status='dismissed',prominence_started_at=? WHERE id=?", (first, task_id))
        response = client.post("/api/v1/todos/" + task_id + "/reopen", headers=auth(phone["token"]))
        assert response.status_code == 200
        assert response.json()["status"] == "open" and response.json()["prominence_cancelled_at"]
    finally:
        db.close()
