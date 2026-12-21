from __future__ import annotations

import os
import threading
from concurrent.futures import ThreadPoolExecutor

from fastapi.testclient import TestClient

from server.db import connect
from server.pairing import create_device
from server.sync_events import current_version
from server.utils import iso

from .conftest import auth, claim_headers, complete, create_recording, pair, upload_all_chunks


def _seed(client, settings):
    phone = pair(client, settings)
    pc = pair(client, settings, "pc")
    recording = create_recording(client, phone["token"], b"abcdefgh")
    upload_all_chunks(client, phone["token"], recording, b"abcdefgh")
    job = complete(client, phone["token"], recording["recording_id"])
    return phone, pc, recording["recording_id"], job["job_id"]


def _other_devices(settings):
    db = connect(settings.db_path)
    try:
        with db:
            db.execute("INSERT INTO users(id,display_name,created_at) VALUES ('2','synthetic B',?)", (iso(),))
        _, phone = create_device(db, "synthetic B phone", "phone", user_id="2")
        _, pc = create_device(db, "synthetic B PC", "pc", user_id="2")
        return phone, pc
    finally:
        db.close()


def test_other_owner_cannot_list_guess_download_or_mutate(client, settings):
    phone, pc, recording_id, job_id = _seed(client, settings)
    other_phone, other_pc = _other_devices(settings)
    assert client.get("/api/v1/recordings", headers=auth(other_pc)).json()["items"] == []
    assert client.get("/api/v1/agent/jobs/queued", headers=auth(other_pc)).json()["items"] == []
    assert client.get("/api/v1/agent/jobs/next", headers=auth(other_pc)).status_code == 204
    for path in (f"/api/v1/recordings/{recording_id}", f"/api/v1/recordings/{recording_id}/audio",
                 f"/api/v1/agent/recordings/{recording_id}/audio"):
        assert client.get(path, headers=auth(other_pc)).status_code == 404
    for suffix in ("claim", "heartbeat", "result", "fail"):
        response = client.post(f"/api/v1/agent/jobs/{job_id}/{suffix}",
                               headers={**auth(other_pc), "X-Job-Attempt": "1"},
                               json={"error": "synthetic"})
        assert response.status_code == 404
    assert client.get(f"/api/v1/recordings/{recording_id}/chunks", headers=auth(other_phone)).status_code == 404
    assert client.put(f"/api/v1/recordings/{recording_id}/chunks/0", content=b"abcd",
                      headers=auth(other_phone)).status_code == 404
    assert client.post(f"/api/v1/recordings/{recording_id}/complete", headers=auth(other_phone)).status_code == 404
    # A valid result also writes its authenticated owner into notes/events.
    headers = claim_headers(client, pc["token"], job_id)
    result = client.post(f"/api/v1/agent/jobs/{job_id}/result", headers=headers,
                         files=[("files", ("minutes.md", b"# synthetic"))])
    assert result.status_code == 200
    db = connect(settings.db_path)
    try:
        assert {row[0] for row in db.execute("SELECT user_id FROM events WHERE job_id=?", (job_id,))} == {"legacy-owner"}
        assert db.execute("SELECT user_id FROM notes WHERE job_id=?", (job_id,)).fetchone()[0] == "legacy-owner"
    finally:
        db.close()


def test_attempt_fences_same_device_and_missing_header(client, settings):
    _, pc, _, job_id = _seed(client, settings)
    endpoint = f"/api/v1/agent/jobs/{job_id}"
    first = client.post(endpoint + "/claim", headers=auth(pc["token"])).json()
    db = connect(settings.db_path)
    try:
        with db:
            db.execute("UPDATE jobs SET lease_expires_at='2000-01-01T00:00:00Z' WHERE id=?", (job_id,))
    finally:
        db.close()
    expired = {**auth(pc["token"]), "X-Job-Attempt": str(first["attempts"])}
    assert client.post(endpoint + "/result", headers=expired,
                       files=[("files", ("minutes.md", b"# expired"))]).status_code == 409
    second = client.post(endpoint + "/claim", headers=auth(pc["token"])).json()
    assert second["attempts"] == first["attempts"] + 1
    for supplied in ({}, {"X-Job-Attempt": str(first["attempts"])}):
        headers = {**auth(pc["token"]), **supplied}
        assert client.post(endpoint + "/heartbeat", headers=headers).status_code == 409
        assert client.post(endpoint + "/fail", headers=headers, json={"error": "stale"}).status_code == 409
        assert client.post(endpoint + "/result", headers=headers,
                           files=[("files", ("minutes.md", b"# stale"))]).status_code == 409
    headers = {**auth(pc["token"]), "X-Job-Attempt": str(second["attempts"])}
    assert client.post(endpoint + "/heartbeat", headers=headers).status_code == 200
    assert client.post(endpoint + "/result", headers=headers,
                       files=[("files", ("minutes.md", b"# current"))]).status_code == 200
    # An already-completed job permits only an idempotent read response.
    duplicate = client.post(endpoint + "/result", headers=auth(pc["token"]),
                            files=[("files", ("minutes.md", b"# overwrite"))])
    assert duplicate.json()["duplicate"] is True
    assert client.get(f"/api/v1/notes/{job_id}/files/minutes.md", headers=auth(pc["token"])).content == b"# current"


def test_late_result_is_revalidated_after_file_write(client, settings, monkeypatch):
    _, pc, _, job_id = _seed(client, settings)
    endpoint = f"/api/v1/agent/jobs/{job_id}"
    headers = claim_headers(client, pc["token"], job_id)
    entered, release = threading.Event(), threading.Event()
    replace = os.replace

    def paused_replace(source, target):
        if str(source).split(os.sep)[-1].startswith("result_"):
            entered.set()
            assert release.wait(timeout=10)
        return replace(source, target)

    monkeypatch.setattr("server.routers.agent.os.replace", paused_replace)
    with ThreadPoolExecutor(max_workers=1) as pool:
        old = pool.submit(client.post, endpoint + "/result", headers=headers,
                          files=[("files", ("minutes.md", b"# late"))])
        assert entered.wait(timeout=10)
        db = connect(settings.db_path)
        try:
            with db:
                db.execute("UPDATE jobs SET lease_expires_at='2000-01-01T00:00:00Z' WHERE id=?", (job_id,))
            # A different API worker replaces the lease during slow upload.
            separate = TestClient(client.app)
            new = separate.post(endpoint + "/claim", headers=auth(pc["token"]))
            assert new.status_code == 200
            assert new.json()["attempts"] == 2
        finally:
            db.close()
            release.set()
        assert old.result(timeout=10).status_code == 409
    assert not list(settings.notes_dir.rglob("minutes.md"))
    assert client.get(f"/api/v1/notes/{job_id}", headers=auth(pc["token"])).status_code == 404


def test_notification_cursor_is_owned_and_old_nanoseconds_reset(client, settings):
    _, pc, _, _ = _seed(client, settings)
    _, other_pc = _other_devices(settings)
    before = current_version(settings.db_path, "2", "notes")
    response = client.get("/api/v1/agent/notifications", headers=auth(other_pc),
                           params={"since": before, "wait": 0})
    assert response.json() == {"version": before, "changed": False}
    reset = client.get("/api/v1/agent/notifications", headers=auth(pc["token"]),
                       params={"since": 2**60, "wait": 0}).json()
    assert reset["changed"] is True
    assert reset["version"] <= 2**53 - 1


def test_nonlegacy_owner_is_written_through_upload_and_result(client, settings):
    phone, pc = _other_devices(settings)
    recording = create_recording(client, phone, b"abcdefgh")
    upload_all_chunks(client, phone, recording, b"abcdefgh")
    result = complete(client, phone, recording["recording_id"])
    job_id = result["job_id"]
    headers = claim_headers(client, pc, job_id)
    assert client.post(f"/api/v1/agent/jobs/{job_id}/result", headers=headers,
                       files=[("files", ("minutes.md", b"# owner B"))]).status_code == 200
    db = connect(settings.db_path)
    try:
        for table in ("recordings", "recording_chunks", "jobs", "notes", "events"):
            assert {row[0] for row in db.execute(f"SELECT user_id FROM {table}")} == {"2"}
    finally:
        db.close()
    legacy = pair(client, settings, "pc")
    assert client.get("/api/v1/recordings", headers=auth(legacy["token"])).json()["items"] == []
    assert client.get(f"/api/v1/notes/{job_id}", headers=auth(legacy["token"])).status_code == 404
