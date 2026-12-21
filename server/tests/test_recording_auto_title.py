from __future__ import annotations

from server.db import connect

from .conftest import (
    auth,
    complete,
    create_recording,
    pair,
    submit_result,
    upload_all_chunks,
)


def _completed_job(client, settings, title: str):
    phone = pair(client, settings, "phone")
    data = b"synthetic auto title audio"
    recording = create_recording(
        client, phone["token"], data,
        title=title, content_type="auto", client_upload_id=f"upload-{title[:8]}",
    )
    upload_all_chunks(client, phone["token"], recording, data)
    completed = complete(client, phone["token"], recording["recording_id"])
    return phone["token"], recording["recording_id"], completed["job_id"]


def _note(client, settings, token: str, job_id: str, pc_token: str):
    assert client.post(f"/api/v1/agent/jobs/{job_id}/claim", headers=auth(pc_token)).status_code == 200
    result = submit_result(client, pc_token, job_id)
    assert result["status"] == "done"
    return client.get(f"/api/v1/notes/{job_id}", headers=auth(token)).json()


def _db_note(settings, job_id: str):
    db = connect(settings.db_path)
    try:
        return dict(db.execute("SELECT * FROM notes WHERE job_id=?", (job_id,)).fetchone())
    finally:
        db.close()


def test_auto_title_updates_untitled_recording_and_pending_note_topic(client, settings):
    old_title = "未命名录音 12-20 19:35"
    phone, recording_id, job_id = _completed_job(client, settings, old_title)
    pc = pair(client, settings, "pc", "书桌电脑")
    assert _note(client, settings, phone, job_id, pc["token"])["topic"] == "勾股定理"
    db = connect(settings.db_path)
    try:
        with db:
            db.execute("UPDATE notes SET topic=?, updated_at=? WHERE job_id=?",
                       (old_title, "2026-12-20T12:42:00+00:00", job_id))
    finally:
        db.close()
    before = _db_note(settings, job_id)

    title = "2026-12-20 19:35 高等数学"
    response = client.patch(
        f"/api/v1/recordings/{recording_id}/auto-title",
        headers=auth(phone), json={"title": title},
    )
    assert response.status_code == 200, response.text
    assert response.json() == {
        "recording_id": recording_id, "title": title, "updated": True, "notes_updated": 1,
    }
    db = connect(settings.db_path)
    try:
        recording = db.execute("SELECT title FROM recordings WHERE id=?", (recording_id,)).fetchone()
        assert recording["title"] == title
    finally:
        db.close()
    after = _db_note(settings, job_id)
    assert after["topic"] == title
    # Pending summarize baselines reference these fields and must stay untouched.
    assert after["updated_at"] == before["updated_at"]
    assert after["manual_revision"] == before["manual_revision"]
    assert after["dir_rel"] == before["dir_rel"]
    detail = client.get(f"/api/v1/notes/{job_id}", headers=auth(phone)).json()
    assert detail["title"] == title and detail["topic"] == title

    repeated = client.patch(
        f"/api/v1/recordings/{recording_id}/auto-title",
        headers=auth(phone), json={"title": title},
    )
    assert repeated.json()["updated"] is False and repeated.json()["notes_updated"] == 0


def test_auto_title_never_overwrites_manual_titles_or_ai_topics(client, settings):
    phone, recording_id, job_id = _completed_job(client, settings, "手写标题")
    response = client.patch(
        f"/api/v1/recordings/{recording_id}/auto-title",
        headers=auth(phone), json={"title": "2026-12-20 19:35 高等数学"},
    )
    assert response.status_code == 200
    assert response.json() == {
        "recording_id": recording_id, "title": "手写标题", "updated": False, "notes_updated": 0,
    }

    legacy = "未命名录音 12-21 08:00"
    phone2, recording2, job2 = _completed_job(client, settings, legacy)
    pc = pair(client, settings, "pc", "书桌电脑")
    assert _note(client, settings, phone2, job2, pc["token"])["topic"] == "勾股定理"
    changed = client.patch(
        f"/api/v1/recordings/{recording2}/auto-title",
        headers=auth(phone2), json={"title": "2026-12-21 08:00 线性代数"},
    )
    assert changed.status_code == 200
    assert changed.json()["updated"] is True and changed.json()["notes_updated"] == 0
    assert _db_note(settings, job2)["topic"] == "勾股定理"

    second = client.patch(
        f"/api/v1/recordings/{recording2}/auto-title",
        headers=auth(phone2), json={"title": "2026-12-21 08:00 概率论"},
    )
    assert second.status_code == 200 and second.json()["updated"] is True


def test_auto_title_validates_format_and_ownership(client, settings):
    phone, recording_id, _ = _completed_job(client, settings, "未命名录音 12-20 19:35")
    for bad in ("未命名录音", "2026-12-20 19:35 ", "2026/12/20 19:35", "今天 19:35 高等数学",
                "2026-12-20 19:35 高等数学\n第二行", "2026-12-20 19:35 " + "课" * 184):
        response = client.patch(
            f"/api/v1/recordings/{recording_id}/auto-title",
            headers=auth(phone), json={"title": bad},
        )
        assert response.status_code == 422, (bad, response.text)
    assert client.patch(
        "/api/v1/recordings/rec_missing/auto-title",
        headers=auth(phone), json={"title": "2026-12-20 19:35 高等数学"},
    ).status_code == 404
    assert client.patch(
        f"/api/v1/recordings/{recording_id}/auto-title",
        json={"title": "2026-12-20 19:35 高等数学"},
    ).status_code == 401
