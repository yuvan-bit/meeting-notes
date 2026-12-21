from __future__ import annotations

import hashlib
import json
import os
import sqlite3
import subprocess
import sys

import pytest
from fastapi.testclient import TestClient

from server import uploads
from server.db import connect
from server.routers.notes import SummaryUpdate, sync_imported_summary

from .conftest import auth, claim_headers
from .test_agent_prefetch import _queued_job


def _sha(content):
    return hashlib.sha256(content).hexdigest()


def _pending(client, settings):
    phone, pc, job, _ = _queued_job(client, settings)
    original = {
        "minutes.md": b"# Pending synthetic summary\n",
        "transcript.txt": b"synthetic transcript\n",
        "transcript.md": b"# Synthetic transcript\n",
        "transcript.srt": b"1\n00:00:00,000 --> 00:00:01,000\nsynthetic\n",
        "transcript.json": b"[]",
        "meta.json": json.dumps({"summary_status": "pending", "source_custom": "preserved"}).encode(),
    }
    response = client.post(f"/api/v1/agent/jobs/{job}/result", headers=claim_headers(client, pc, job),
                           files=[("files", (name, content)) for name, content in original.items()])
    assert response.status_code == 200, response.text
    payload = {"topic": "Synthetic final", "summary": "Synthetic summary", "provider": "Synthetic provider",
               "minutes": "# Synthetic final\n\nUpdated summary.", "transcript_sha256": _sha(original["transcript.txt"]),
               "parents": [_sha(original["minutes.md"])]}
    db = connect(settings.db_path)
    try:
        before = dict(db.execute("SELECT * FROM notes WHERE job_id=?", (job,)).fetchone())
    finally:
        db.close()
    return phone, pc, job, payload, before, original


def _unchanged(settings, before, original):
    db = connect(settings.db_path)
    try:
        current = dict(db.execute("SELECT * FROM notes WHERE id=?", (before["id"],)).fetchone())
        assert current == before
    finally:
        db.close()
    folder = settings.notes_dir / before["dir_rel"]
    assert {path.name: path.read_bytes() for path in folder.iterdir()} == original


def test_summary_revision_keeps_sources_and_same_ready_result_is_idempotent(client, settings):
    phone, pc, job, payload, before, original = _pending(client, settings)
    endpoint = f"/api/v1/notes/{job}/summary"
    assert client.post(endpoint, headers=auth(pc), json=payload).json()["duplicate"] is False
    db = connect(settings.db_path)
    try:
        first = dict(db.execute("SELECT * FROM notes WHERE job_id=?", (job,)).fetchone())
        assert first["id"] == before["id"] and first["dir_rel"] != before["dir_rel"]
        revised = settings.notes_dir / first["dir_rel"]
        assert revised.name.startswith("summary_")
        assert (revised / "minutes.md").read_bytes() == payload["minutes"].encode()
        for name in ("transcript.txt", "transcript.md", "transcript.srt", "transcript.json"):
            assert (revised / name).read_bytes() == original[name]
        meta = json.loads((revised / "meta.json").read_bytes())
        assert meta["source_custom"] == "preserved"
        assert meta["summary_status"] == "ready" and meta["summary_mode"] == "web"
        assert meta["summary_model"] == payload["provider"]
        assert meta["summary"] == payload["summary"] and meta["topic"] == payload["topic"]
        for entry in json.loads(first["files_json"]):
            assert entry["size_bytes"] == (revised / entry["name"]).stat().st_size
        duplicate = client.post(endpoint, headers=auth(pc), json=payload)
        assert duplicate.json()["duplicate"] is True
        assert dict(db.execute("SELECT * FROM notes WHERE job_id=?", (job,)).fetchone()) == first
        assert len(list(settings.notes_dir.rglob("summary_*"))) == 1
        # Every old revision remains byte-for-byte available.
        folder = settings.notes_dir / before["dir_rel"]
        assert {path.name: path.read_bytes() for path in folder.iterdir()} == original
        assert db.execute("PRAGMA foreign_key_check").fetchall() == []
    finally:
        db.close()
    detail = client.get(f"/api/v1/notes/{job}", headers=auth(phone)).json()
    assert detail["minutes_markdown"] == payload["minutes"]


def test_failed_summary_pointer_publish_preserves_original(client, settings):
    _, pc, job, payload, before, original = _pending(client, settings)
    db = connect(settings.db_path)
    try:
        with db:
            db.execute("CREATE TRIGGER synthetic_summary_failure BEFORE UPDATE OF dir_rel ON notes "
                       "WHEN NEW.dir_rel != OLD.dir_rel BEGIN SELECT RAISE(ABORT,'synthetic publish failure'); END")
    finally:
        db.close()
    with pytest.raises(sqlite3.IntegrityError, match="synthetic publish failure"):
        client.post(f"/api/v1/notes/{job}/summary", headers=auth(pc), json=payload)
    _unchanged(settings, before, original)
    assert not list(settings.notes_dir.rglob("summary_*"))


def test_summary_file_failure_only_cleans_own_revision(client, settings, monkeypatch):
    _, pc, job, payload, before, original = _pending(client, settings)

    def failed_fsync(_):
        raise OSError("synthetic write failure")

    monkeypatch.setattr(os, "fsync", failed_fsync)
    with pytest.raises(OSError, match="synthetic write failure"):
        client.post(f"/api/v1/notes/{job}/summary", headers=auth(pc), json=payload)
    _unchanged(settings, before, original)
    assert not list(settings.notes_dir.rglob("summary_*"))


def test_manual_edit_during_staging_rejects_summary_publish(client, settings, monkeypatch):
    _, pc, job, payload, before, original = _pending(client, settings)
    sync = uploads.sync_directory
    edited = False

    def edit_after_files(path):
        nonlocal edited
        sync(path)
        if path.name.startswith("summary_") and not edited:
            edited = True
            separate = TestClient(client.app)
            response = separate.patch(f"/api/v1/notes/{job}", headers=auth(pc),
                                      json={"topic": "Manual title", "summary": "Keep manual edit"})
            assert response.status_code == 200

    monkeypatch.setattr(uploads, "sync_directory", edit_after_files)
    response = client.post(f"/api/v1/notes/{job}/summary", headers=auth(pc), json=payload)
    assert response.status_code == 409
    db = connect(settings.db_path)
    try:
        current = db.execute("SELECT * FROM notes WHERE job_id=?", (job,)).fetchone()
        assert current["manual_revision"] == 1
        assert current["dir_rel"] != before["dir_rel"] and current["summary_status"] == "pending"
        manual_folder = settings.notes_dir / current["dir_rel"]
        assert manual_folder.name.startswith("metadata_")
        assert (manual_folder / "minutes.md").read_bytes() == original["minutes.md"]
        assert current["topic"] == "Manual title" and current["summary"] == "Keep manual edit"
    finally:
        db.close()
    assert (settings.notes_dir / before["dir_rel"] / "minutes.md").read_bytes() == original["minutes.md"]
    assert not list(settings.notes_dir.rglob("summary_*"))


def test_summary_hashes_and_staging_run_outside_write_transaction(client, settings, monkeypatch):
    _, _, job, payload, _, _ = _pending(client, settings)
    from server import utils

    db = connect(settings.db_path)
    sha = utils.sha256_file
    sync = uploads.sync_directory
    checked = []

    def outside_hash(path, *args):
        assert not db.in_transaction
        checked.append(path.name)
        return sha(path, *args)

    def outside_sync(path):
        assert not db.in_transaction
        return sync(path)

    monkeypatch.setattr(utils, "sha256_file", outside_hash)
    monkeypatch.setattr(uploads, "sync_directory", outside_sync)
    try:
        result = sync_imported_summary(job, SummaryUpdate(**payload), {"user_id": "legacy-owner"}, db, settings)
        assert result["duplicate"] is False
        assert checked == ["transcript.txt", "transcript.txt"]
    finally:
        db.close()


def test_competing_summary_pointer_wins_without_stale_overwrite(client, settings, monkeypatch):
    _, pc, job, payload, before, original = _pending(client, settings)
    endpoint = f"/api/v1/notes/{job}/summary"
    sync = uploads.sync_directory
    competing = {**payload, "minutes": "# Accepted competing summary", "topic": "Competing title"}
    submitted = False

    def publish_other(path):
        nonlocal submitted
        sync(path)
        if path.name.startswith("summary_") and not submitted:
            submitted = True
            response = TestClient(client.app).post(endpoint, headers=auth(pc), json=competing)
            assert response.status_code == 200

    monkeypatch.setattr(uploads, "sync_directory", publish_other)
    assert client.post(endpoint, headers=auth(pc), json=payload).status_code == 409
    current = client.get(f"/api/v1/notes/{job}", headers=auth(pc)).json()
    assert current["minutes_markdown"] == competing["minutes"]
    assert current["topic"] == competing["topic"]
    assert len(list(settings.notes_dir.rglob("summary_*"))) == 1
    assert (settings.notes_dir / before["dir_rel"] / "minutes.md").read_bytes() == original["minutes.md"]


def test_process_death_before_summary_pointer_commit_keeps_old_revision(client, settings):
    _, pc, job, payload, before, original = _pending(client, settings)
    code = (
        "import os;from server import uploads;from server.config import Settings;"
        "from server.db import connect;from server.routers.notes import SummaryUpdate,sync_imported_summary;"
        f"settings=Settings.create({str(settings.data_dir)!r});db=connect(settings.db_path);"
        "original_sync=uploads.sync_directory;"
        "uploads.sync_directory=lambda path: os._exit(73) if path.name.startswith('summary_') else original_sync(path);"
        f"sync_imported_summary({job!r},SummaryUpdate(**{payload!r}),{{'user_id':'legacy-owner'}},db,settings)"
    )
    result = subprocess.run([sys.executable, "-B", "-c", code], timeout=20, check=False)
    assert result.returncode == 73
    _unchanged(settings, before, original)
    abandoned = list(settings.notes_dir.rglob("summary_*"))
    assert len(abandoned) == 1
    # A dead process can leave an unreferenced revision; it never changes the
    # published pointer, and a new attempt can safely use a different directory.
    assert client.post(f"/api/v1/notes/{job}/summary", headers=auth(pc), json=payload).json()["duplicate"] is False
    assert abandoned[0].is_dir()


def test_committed_revision_survives_lost_commit_acknowledgement(client, settings):
    _, pc, job, payload, before, original = _pending(client, settings)

    class LostAcknowledgement(sqlite3.Connection):
        def __exit__(self, *args):
            result = super().__exit__(*args)
            if args[0] is None:
                raise RuntimeError("synthetic lost commit acknowledgement")
            return result

    db = sqlite3.connect(settings.db_path, factory=LostAcknowledgement)
    db.row_factory = sqlite3.Row
    try:
        with pytest.raises(RuntimeError, match="lost commit acknowledgement"):
            sync_imported_summary(job, SummaryUpdate(**payload), {"user_id": "legacy-owner"}, db, settings)
        current = db.execute("SELECT * FROM notes WHERE job_id=?", (job,)).fetchone()
        assert current["dir_rel"] != before["dir_rel"]
        assert (settings.notes_dir / current["dir_rel"] / "minutes.md").read_bytes() == payload["minutes"].encode()
        assert (settings.notes_dir / before["dir_rel"] / "minutes.md").read_bytes() == original["minutes.md"]
    finally:
        db.close()
    assert client.post(f"/api/v1/notes/{job}/summary", headers=auth(pc), json=payload).json()["duplicate"] is True
