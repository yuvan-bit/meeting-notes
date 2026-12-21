from __future__ import annotations

import hashlib
import os
import subprocess
import sys
import threading
import time
from concurrent.futures import ThreadPoolExecutor
from datetime import timedelta

import pytest
from fastapi.testclient import TestClient

from server.cleanup import cleanup
from server.db import connect
from server.uploads import final_audio, upload_lock
from server.utils import iso, utcnow

from .conftest import auth, complete, create_recording, pair, upload_all_chunks


def test_concurrent_identical_chunks_keep_one_receipt_and_no_temp(client, settings, monkeypatch):
    phone = pair(client, settings)
    recording = create_recording(client, phone["token"], b"abcdefgh")
    entered, release = threading.Event(), threading.Event()
    first_sync = True
    sync_mutex = threading.Lock()
    fsync = os.fsync

    def synchronized_fsync(fd):
        fsync(fd)
        # Pause only the first stream; the second can commit while it waits.
        import stat
        nonlocal first_sync
        with sync_mutex:
            pause = first_sync and stat.S_ISREG(os.fstat(fd).st_mode)
            if pause:
                first_sync = False
        if pause:
            entered.set()
            assert release.wait(timeout=10)

    monkeypatch.setattr("server.routers.recordings.os.fsync", synchronized_fsync)

    def put(request_client=client):
        return request_client.put(
            f"/api/v1/recordings/{recording['recording_id']}/chunks/0",
            content=b"abcd", headers=auth(phone["token"]),
        )

    with ThreadPoolExecutor(max_workers=2) as pool:
        first = pool.submit(put)
        assert entered.wait(timeout=10)
        try:
            # Separate portals model separate workers; a paused fsync blocks
            # its own event loop, as the actual synchronous disk call does.
            second = put(TestClient(client.app))
        finally:
            release.set()
        responses = [first.result(timeout=10), second]
    assert all(response.status_code in {200, 429} for response in responses)
    assert any(response.status_code == 200 for response in responses)
    monkeypatch.undo()
    duplicate = put()
    assert duplicate.status_code == 200
    assert duplicate.json()["duplicate"] is True
    conn = connect(settings.db_path)
    try:
        assert conn.execute("SELECT COUNT(*) FROM recording_chunks").fetchone()[0] == 1
    finally:
        conn.close()
    assert not list((settings.tmp_dir / recording["recording_id"]).glob("*.new"))


def test_duplicate_without_hash_still_checks_actual_body(client, settings):
    phone = pair(client, settings)
    recording = create_recording(client, phone["token"], b"abcdefgh")
    endpoint = f"/api/v1/recordings/{recording['recording_id']}/chunks/0"
    assert client.put(endpoint, content=b"abcd", headers=auth(phone["token"])).status_code == 200
    conflict = client.put(endpoint, content=b"WXYZ", headers=auth(phone["token"]))
    assert conflict.status_code == 409
    dishonest = client.put(endpoint, content=b"WXYZ", headers={
        **auth(phone["token"]), "X-Chunk-SHA256": hashlib.sha256(b"abcd").hexdigest(),
    })
    assert dishonest.status_code == 400
    assert (settings.tmp_dir / recording["recording_id"] / "0.part").read_bytes() == b"abcd"


def test_concurrent_complete_returns_one_job(client, settings, monkeypatch):
    phone = pair(client, settings)
    recording = create_recording(client, phone["token"], b"abcdefgh")
    upload_all_chunks(client, phone["token"], recording, b"abcdefgh")
    entered, release = threading.Event(), threading.Event()
    replace = os.replace

    def paused_replace(source, target):
        if str(source).endswith(".assembling"):
            entered.set()
            assert release.wait(timeout=10)
        return replace(source, target)

    monkeypatch.setattr("server.routers.recordings.os.replace", paused_replace)
    endpoint = f"/api/v1/recordings/{recording['recording_id']}/complete"
    with ThreadPoolExecutor(max_workers=2) as pool:
        first = pool.submit(client.post, endpoint, headers=auth(phone["token"]))
        assert entered.wait(timeout=10)
        try:
            second = client.post(endpoint, headers=auth(phone["token"]))
            assert second.status_code == 429
            assert second.headers["Retry-After"] == "1"
        finally:
            release.set()
        completed = first.result(timeout=10)
    assert completed.status_code == 200
    repeat = client.post(endpoint, headers=auth(phone["token"]))
    assert repeat.status_code == 200
    assert repeat.json()["job_id"] == completed.json()["job_id"]
    conn = connect(settings.db_path)
    try:
        assert conn.execute("SELECT COUNT(*) FROM jobs").fetchone()[0] == 1
        assert conn.execute("SELECT COUNT(*) FROM events WHERE type='queued'").fetchone()[0] == 1
    finally:
        conn.close()


def test_failed_metadata_commit_after_rename_recovers_without_chunks(client, settings, monkeypatch):
    phone = pair(client, settings)
    recording = create_recording(client, phone["token"], b"abcdefgh")
    upload_all_chunks(client, phone["token"], recording, b"abcdefgh")

    def failed_commit(*_):
        raise RuntimeError("synthetic crash after durable rename")

    monkeypatch.setattr("server.routers.recordings.register_completed_upload", failed_commit)
    with pytest.raises(RuntimeError, match="synthetic crash"):
        complete(client, phone["token"], recording["recording_id"])
    conn = connect(settings.db_path)
    try:
        row = conn.execute("SELECT * FROM recordings WHERE id=?", (recording["recording_id"],)).fetchone()
        assert row["status"] == "assembling"
        _, final = final_audio(settings, row)
        assert final.read_bytes() == b"abcdefgh"
        assert conn.execute("SELECT COUNT(*) FROM jobs").fetchone()[0] == 0
    finally:
        conn.close()
    # Recovery must use the verified final file, not depend on leftover chunks.
    for part in (settings.tmp_dir / recording["recording_id"]).glob("*.part"):
        part.unlink()
    monkeypatch.undo()
    result = complete(client, phone["token"], recording["recording_id"])
    assert result["status"] == "queued"
    assert complete(client, phone["token"], recording["recording_id"])["job_id"] == result["job_id"]


def test_resume_rejects_missing_or_corrupt_chunk_receipts(client, settings):
    phone = pair(client, settings)
    recording = create_recording(client, phone["token"], b"abcdefgh")
    upload_all_chunks(client, phone["token"], recording, b"abcdefgh")
    directory = settings.tmp_dir / recording["recording_id"]
    (directory / "0.part").unlink()
    (directory / "1.part").write_bytes(b"WXYZ")
    resume = client.get(f"/api/v1/recordings/{recording['recording_id']}/chunks", headers=auth(phone["token"]))
    assert resume.json()["uploaded"] == []
    assert resume.json()["missing"] == [0, 1]
    upload_all_chunks(client, phone["token"], recording, b"abcdefgh")
    assert complete(client, phone["token"], recording["recording_id"])["status"] == "queued"


def test_cleanup_keeps_active_upload_with_old_directory_mtime(client, settings):
    phone = pair(client, settings)
    recording = create_recording(client, phone["token"], b"abcdefgh")
    upload_all_chunks(client, phone["token"], recording, b"abcdefgh")
    directory = settings.tmp_dir / recording["recording_id"]
    old_mtime = time.time() - 8 * 86400
    os.utime(directory, (old_mtime, old_mtime))
    conn = connect(settings.db_path)
    try:
        with conn:
            conn.execute("UPDATE recordings SET created_at=? WHERE id=?",
                         (iso(utcnow() - timedelta(days=8)), recording["recording_id"]))
    finally:
        conn.close()
    stats = cleanup(settings)
    assert stats["stale_uploads_deleted"] == 0
    assert directory.is_dir()
    assert complete(client, phone["token"], recording["recording_id"])["status"] == "queued"


def test_cleanup_recovers_rename_before_commit_and_resets_partial_merge(client, settings):
    phone = pair(client, settings)
    recording = create_recording(client, phone["token"], b"abcdefgh")
    conn = connect(settings.db_path)
    try:
        with conn:
            conn.execute("UPDATE recordings SET status='assembling', assembly_token='old' WHERE id=?", (recording["recording_id"],))
        row = conn.execute("SELECT * FROM recordings WHERE id=?", (recording["recording_id"],)).fetchone()
        _, final = final_audio(settings, row)
        final.parent.mkdir(parents=True, exist_ok=True)
        final.write_bytes(b"abcdefgh")
        stats = cleanup(settings, conn)
        assert stats["uploads_recovered"] == 1
        assert conn.execute("SELECT status FROM recordings WHERE id=?", (recording["recording_id"],)).fetchone()[0] == "uploaded"
        assert conn.execute("SELECT COUNT(*) FROM jobs").fetchone()[0] == 1
        partial = create_recording(client, phone["token"], b"ABCDEFGH", client_upload_id="partial")
        with conn:
            conn.execute("UPDATE recordings SET status='assembling', assembly_token='partial' WHERE id=?",
                         (partial["recording_id"],))
        (settings.tmp_dir / f"{partial['recording_id']}.partial.assembling").write_bytes(b"ABCD")
        stats = cleanup(settings, conn)
        assert stats["uploads_reset"] == 1
        row = conn.execute("SELECT * FROM recordings WHERE id=?", (partial["recording_id"],)).fetchone()
        assert row["status"] == "uploading"
        assert row["assembly_token"] is None
    finally:
        conn.close()


def test_os_lock_released_when_process_dies(settings):
    code = ("import os;from server.config import Settings;from server.uploads import upload_lock;"
            f"s=Settings.create({str(settings.data_dir)!r});"
            "lock=upload_lock(s,'dead-process');lock.__enter__();os._exit(0)")
    subprocess.run([sys.executable, "-B", "-c", code], check=True, timeout=15)
    with upload_lock(settings, "dead-process"):
        pass


def test_reused_upload_id_with_other_bytes_is_rejected(client, settings):
    phone = pair(client, settings)
    create_recording(client, phone["token"], b"abcdefgh")
    result = client.post("/api/v1/recordings", json={
        "title": "synthetic", "filename": "demo.m4a", "size_bytes": 8,
        "sha256": hashlib.sha256(b"ABCDEFGH").hexdigest(), "client_upload_id": "upload-1",
    }, headers=auth(phone["token"]))
    assert result.status_code == 409


def test_chunk_disk_failure_leaves_no_receipt_or_temp(client, settings, monkeypatch):
    import errno
    phone = pair(client, settings)
    recording = create_recording(client, phone["token"], b"abcdefgh")

    def full_disk(_):
        raise OSError(errno.ENOSPC, "synthetic disk full")

    monkeypatch.setattr("server.routers.recordings.os.fsync", full_disk)
    response = client.put(f"/api/v1/recordings/{recording['recording_id']}/chunks/0",
                          content=b"abcd", headers=auth(phone["token"]))
    assert response.status_code == 507
    assert not list((settings.tmp_dir / recording["recording_id"]).iterdir())
    conn = connect(settings.db_path)
    try:
        assert conn.execute("SELECT COUNT(*) FROM recording_chunks").fetchone()[0] == 0
        assert conn.execute("SELECT status FROM recordings").fetchone()[0] == "uploading"
    finally:
        conn.close()


def test_expired_upload_respects_active_lock_then_releases_storage(client, settings):
    phone = pair(client, settings)
    recording = create_recording(client, phone["token"], b"abcdefgh")
    upload_all_chunks(client, phone["token"], recording, b"abcdefgh")
    conn = connect(settings.db_path)
    try:
        with conn:
            conn.execute("UPDATE recordings SET upload_updated_at=? WHERE id=?",
                         (iso(utcnow() - timedelta(days=8)), recording["recording_id"]))
        with upload_lock(settings, recording["recording_id"]):
            assert cleanup(settings, conn)["stale_uploads_deleted"] == 0
        assert cleanup(settings, conn)["stale_uploads_deleted"] == 1
        assert conn.execute("SELECT COUNT(*) FROM recordings").fetchone()[0] == 0
        assert conn.execute("SELECT COUNT(*) FROM recording_chunks").fetchone()[0] == 0
        assert not (settings.tmp_dir / recording["recording_id"]).exists()
    finally:
        conn.close()
