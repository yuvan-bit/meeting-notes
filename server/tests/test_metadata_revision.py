from __future__ import annotations

import json
import os
import sqlite3

import pytest
from fastapi.testclient import TestClient

from server import uploads
from server.db import connect

from .conftest import auth
from .test_agent_isolation import _other_devices
from .test_summary_revision import _pending, _unchanged

MANUAL = {"topic": "Manual synthetic title", "summary": "Keep this manual description"}


def _current(settings, job):
    db = connect(settings.db_path)
    try:
        return dict(db.execute("SELECT * FROM notes WHERE job_id=?", (job,)).fetchone())
    finally:
        db.close()


def _assert_metadata_matches_db(settings, row):
    folder = settings.notes_dir / row["dir_rel"]
    meta = json.loads((folder / "meta.json").read_bytes())
    assert meta["topic"] == row["topic"]
    assert meta["summary"] == row["summary"]
    for entry in json.loads(row["files_json"]):
        assert (folder / entry["name"]).stat().st_size == entry["size_bytes"]
    return folder, meta


def test_manual_metadata_creates_revision_preserves_material_and_counts_edits(client, settings):
    _, pc, job, _, before, original = _pending(client, settings)
    response = client.patch(f"/api/v1/notes/{job}", headers=auth(pc), json=MANUAL)
    assert response.status_code == 200
    row = _current(settings, job)
    assert response.json() == {"job_id": job, **MANUAL, "updated_at": row["updated_at"]}
    assert row["id"] == before["id"] and row["dir_rel"] != before["dir_rel"]
    assert row["manual_revision"] == 1 and row["summary_status"] == before["summary_status"]
    folder, meta = _assert_metadata_matches_db(settings, row)
    assert folder.name.startswith("metadata_") and meta["source_custom"] == "preserved"
    for name, content in original.items():
        if name != "meta.json":
            assert (folder / name).read_bytes() == content
    old_folder = settings.notes_dir / before["dir_rel"]
    assert {path.name: path.read_bytes() for path in old_folder.iterdir()} == original
    assert client.patch(f"/api/v1/notes/{job}", headers=auth(pc), json={**MANUAL, "topic": "Next edit"}).status_code == 200
    second = _current(settings, job)
    assert second["manual_revision"] == 2 and second["dir_rel"] != row["dir_rel"]
    _assert_metadata_matches_db(settings, second)
    assert folder.is_dir()


@pytest.mark.parametrize("winner", ["summary", "manual", "second_manual"])
def test_concurrent_publications_reject_stale_metadata_or_summary(client, settings, monkeypatch, winner):
    _, pc, job, payload, before, original = _pending(client, settings)
    endpoint = f"/api/v1/notes/{job}"
    sync = uploads.sync_directory
    callback_done = False
    outer_prefix = "summary_" if winner == "manual" else "metadata_"
    winning_manual = MANUAL if winner == "manual" else {**MANUAL, "topic": "Winning human edit"}

    def accept_other_revision(path):
        nonlocal callback_done
        sync(path)
        if path.name.startswith(outer_prefix) and not callback_done:
            callback_done = True
            other = TestClient(client.app)
            if winner == "summary":
                result = other.post(endpoint + "/summary", headers=auth(pc), json=payload)
            else:
                result = other.patch(endpoint, headers=auth(pc), json=winning_manual)
            assert result.status_code == 200

    monkeypatch.setattr(uploads, "sync_directory", accept_other_revision)
    if winner == "manual":
        stale = client.post(endpoint + "/summary", headers=auth(pc), json=payload)
    else:
        stale = client.patch(endpoint, headers=auth(pc), json=MANUAL)
    assert stale.status_code == 409
    row = _current(settings, job)
    folder, _ = _assert_metadata_matches_db(settings, row)
    if winner == "summary":
        assert row["manual_revision"] == 0 and row["summary_status"] == "ready"
        assert (folder / "minutes.md").read_bytes() == payload["minutes"].encode()
        assert row["topic"] == payload["topic"]
        assert not list(settings.notes_dir.rglob("metadata_*"))
    else:
        assert row["manual_revision"] == 1 and row["summary_status"] == "pending"
        assert row["topic"] == winning_manual["topic"]
        assert (folder / "minutes.md").read_bytes() == original["minutes.md"]
        assert len(list(settings.notes_dir.rglob("metadata_*"))) == 1
    assert (settings.notes_dir / before["dir_rel"] / "minutes.md").read_bytes() == original["minutes.md"]


def test_manual_metadata_write_failure_preserves_old_pointer_and_files(client, settings, monkeypatch):
    _, pc, job, _, before, original = _pending(client, settings)

    def failed_write(_):
        raise OSError("synthetic metadata disk failure")

    monkeypatch.setattr(os, "fsync", failed_write)
    with pytest.raises(OSError, match="synthetic metadata disk failure"):
        client.patch(f"/api/v1/notes/{job}", headers=auth(pc), json=MANUAL)
    _unchanged(settings, before, original)
    assert not list(settings.notes_dir.rglob("metadata_*"))


def test_manual_metadata_commit_failure_preserves_old_revision(client, settings):
    _, pc, job, _, before, original = _pending(client, settings)
    db = connect(settings.db_path)
    try:
        with db:
            db.execute("CREATE TRIGGER synthetic_metadata_failure BEFORE UPDATE OF dir_rel ON notes "
                       "WHEN NEW.dir_rel != OLD.dir_rel BEGIN SELECT RAISE(ABORT,'synthetic metadata publish failure'); END")
    finally:
        db.close()
    with pytest.raises(sqlite3.IntegrityError, match="synthetic metadata publish failure"):
        client.patch(f"/api/v1/notes/{job}", headers=auth(pc), json=MANUAL)
    _unchanged(settings, before, original)
    assert not list(settings.notes_dir.rglob("metadata_*"))


@pytest.mark.parametrize("legacy_meta", [None, b"[]", b"not JSON"])
def test_legacy_note_without_metadata_object_remains_editable(client, settings, legacy_meta):
    _, pc, job, _, before, original = _pending(client, settings)
    folder = settings.notes_dir / before["dir_rel"]
    if legacy_meta is None:
        (folder / "meta.json").unlink()
    else:
        (folder / "meta.json").write_bytes(legacy_meta)
    db = connect(settings.db_path)
    try:
        files = [{"name": path.name, "size_bytes": path.stat().st_size} for path in folder.iterdir()]
        with db:
            db.execute("UPDATE notes SET files_json=? WHERE job_id=?", (json.dumps(files), job))
    finally:
        db.close()
    assert client.patch(f"/api/v1/notes/{job}", headers=auth(pc), json=MANUAL).status_code == 200
    row = _current(settings, job)
    new_folder = settings.notes_dir / row["dir_rel"]
    assert row["topic"] == MANUAL["topic"] and row["manual_revision"] == 1
    assert (new_folder / "minutes.md").read_bytes() == original["minutes.md"]
    if legacy_meta is None:
        assert not (new_folder / "meta.json").exists()
    else:
        assert (new_folder / "meta.json").read_bytes() == legacy_meta


def test_metadata_patch_enforces_owner_before_creating_revision(client, settings):
    phone, _, job, _, before, original = _pending(client, settings)
    _, other_pc = _other_devices(settings)
    endpoint = f"/api/v1/notes/{job}"
    assert client.patch(endpoint, headers=auth(other_pc), json=MANUAL).status_code == 404
    assert client.patch(endpoint, headers=auth(phone), json=MANUAL).status_code == 403
    _unchanged(settings, before, original)
    assert not list(settings.notes_dir.rglob("metadata_*"))
