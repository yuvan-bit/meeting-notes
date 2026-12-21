"""Synthetic backup mechanics; this does not inspect a deployed backup job."""
from __future__ import annotations

import hashlib
import json
import shutil
import sqlite3
from pathlib import Path

from server.config import Settings
from server.db import LEGACY_USER_ID, SCHEMA, connect, init_db


def _sha(content: bytes) -> str:
    return hashlib.sha256(content).hexdigest()


def _columns(db: sqlite3.Connection, table: str) -> set[str]:
    return {row["name"] for row in db.execute(f"PRAGMA table_info({table})")}


def _snapshot(db: sqlite3.Connection, tables) -> dict:
    return {table: [dict(row) for row in db.execute(f"SELECT * FROM {table}")] for table in tables}


def _backup(source: sqlite3.Connection, target: Path) -> None:
    target.parent.mkdir(parents=True, exist_ok=True)
    destination = sqlite3.connect(target)
    try:
        source.backup(destination)
    finally:
        destination.close()


def _copy_artifacts(source: Settings, target: Settings) -> None:
    # The synthetic fixture is quiescent: none of these files are being changed
    # while copied. This does not claim atomic snapshots of a live filesystem.
    shutil.copytree(source.audio_dir, target.audio_dir, dirs_exist_ok=True)
    shutil.copytree(source.notes_dir, target.notes_dir, dirs_exist_ok=True)


def _verify_artifacts(settings: Settings, db: sqlite3.Connection, expected: dict[str, str]) -> None:
    audio = db.execute("SELECT audio_path,sha256 FROM recordings WHERE id='rec_legacy'").fetchone()
    assert audio["audio_path"] == "2026/12/rec_legacy.m4a"
    assert _sha((settings.audio_dir / audio["audio_path"]).read_bytes()) == audio["sha256"]
    note = db.execute("SELECT dir_rel,files_json FROM notes WHERE id='note_legacy'").fetchone()
    assert note["dir_rel"] == "2026/12/job_legacy"
    for entry in json.loads(note["files_json"]):
        path = settings.notes_dir / note["dir_rel"] / entry["name"]
        assert path.stat().st_size == entry["size_bytes"]
        assert _sha(path.read_bytes()) == expected[entry["name"]]
    assert db.execute("PRAGMA integrity_check").fetchone()[0] == "ok"
    assert db.execute("PRAGMA foreign_key_check").fetchall() == []


def test_legacy_wal_backup_migrates_copy_and_restores_old_snapshot(tmp_path):
    source = Settings.create(tmp_path / "synthetic-source")
    saved = Settings.create(tmp_path / "synthetic-backup")
    migrated = Settings.create(tmp_path / "isolated-migration")
    restored = Settings.create(tmp_path / "isolated-old-restore")
    for settings in (source, saved, migrated, restored):
        settings.ensure_dirs()
    writer = connect(source.db_path)
    try:
        # SCHEMA is the pre-account schema: no users, owner or assembly columns.
        writer.executescript(SCHEMA)
        writer.execute("PRAGMA user_version=2")
        writer.execute("PRAGMA wal_autocheckpoint=0")
        writer.execute("PRAGMA wal_checkpoint(TRUNCATE)")
        assert "user_id" not in _columns(writer, "devices")
        audio = b"synthetic legacy audio; no personal material"
        files = {"minutes.md": b"# Synthetic minutes\n", "transcript.txt": b"synthetic transcript\n"}
        audio_path = source.audio_dir / "2026/12/rec_legacy.m4a"
        audio_path.parent.mkdir(parents=True)
        audio_path.write_bytes(audio)
        note_dir = source.notes_dir / "2026/12/job_legacy"
        note_dir.mkdir(parents=True)
        for name, content in files.items():
            (note_dir / name).write_bytes(content)
        now = "2026-12-17T00:00:00Z"
        token_hash = _sha(b"synthetic device token")
        rows = {
            "devices": dict(id="device_legacy", name="synthetic phone", role="phone", token_hash=token_hash, created_at=now),
            "recordings": dict(id="rec_legacy", device_id="device_legacy", title="synthetic recording",
                               original_filename="synthetic.m4a", size_bytes=len(audio), sha256=_sha(audio),
                               status="done", audio_path="2026/12/rec_legacy.m4a", chunk_size=len(audio),
                               total_chunks=1, created_at=now, uploaded_at=now),
            "recording_chunks": dict(recording_id="rec_legacy", idx=0, size_bytes=len(audio), sha256=_sha(audio),
                                     path="rec_legacy/0.part", created_at=now),
            "jobs": dict(id="job_legacy", recording_id="rec_legacy", status="done", attempts=1, created_at=now, finished_at=now),
            "notes": dict(id="note_legacy", job_id="job_legacy", content_type="meeting", topic="synthetic",
                          dir_rel="2026/12/job_legacy", files_json=json.dumps([
                              {"name": name, "size_bytes": len(content)} for name, content in files.items()
                          ]), created_at=now, updated_at=now),
            "events": dict(id="event_legacy", job_id="job_legacy", type="done", message="synthetic", created_at=now),
        }
        with writer:
            for table, values in rows.items():
                writer.execute(f"INSERT INTO {table} ({','.join(values)}) VALUES ({','.join('?' for _ in values)})", tuple(values.values()))
        before = _snapshot(writer, rows)
        assert writer.execute("PRAGMA journal_mode").fetchone()[0] == "wal"
        assert Path(str(source.db_path) + "-wal").stat().st_size > 0

        # A bare main-file copy deliberately misses the committed WAL rows.
        # Keep the writer open so a last-connection checkpoint cannot hide this.
        main_only = tmp_path / "incorrect-main-only.db"
        shutil.copy2(source.db_path, main_only)
        stale = sqlite3.connect(main_only.as_uri() + "?immutable=1", uri=True)
        try:
            assert stale.execute("SELECT COUNT(*) FROM recordings").fetchone()[0] == 0
        finally:
            stale.close()

        _backup(writer, saved.db_path)
        _copy_artifacts(source, saved)
        backup = connect(saved.db_path)
        try:
            assert _snapshot(backup, rows) == before
            assert "user_id" not in _columns(backup, "recordings")
            _backup(backup, migrated.db_path)
            _backup(backup, restored.db_path)
        finally:
            backup.close()
        _copy_artifacts(saved, migrated)
        _copy_artifacts(saved, restored)
        init_db(migrated.db_path)
        init_db(migrated.db_path)
        upgraded = connect(migrated.db_path)
        try:
            assert upgraded.execute("PRAGMA user_version").fetchone()[0] == 6
            for table, originals in before.items():
                actual = [dict(row) for row in upgraded.execute(f"SELECT * FROM {table}")]
                assert len(actual) == len(originals)
                assert all(row["user_id"] == LEGACY_USER_ID for row in actual)
                assert [{key: row[key] for key in original} for row, original in zip(actual, originals)] == originals
            assert upgraded.execute("SELECT token_hash FROM devices").fetchone()[0] == token_hash
            assert upgraded.execute("SELECT upload_updated_at FROM recordings").fetchone()[0] == now
            _verify_artifacts(migrated, upgraded, {name: _sha(content) for name, content in files.items()})
        finally:
            upgraded.close()
        # Migrating the isolated copy leaves both the running source and the
        # old backup independently usable with exactly their original schema.
        assert _snapshot(writer, rows) == before
        assert "user_id" not in _columns(writer, "recordings")
        assert writer.execute("PRAGMA user_version").fetchone()[0] == 2
        for settings in (saved, restored):
            old = connect(settings.db_path)
            try:
                assert _snapshot(old, rows) == before
                assert "user_id" not in _columns(old, "recordings")
                assert old.execute("SELECT name FROM sqlite_master WHERE name='users'").fetchone() is None
                assert old.execute("PRAGMA user_version").fetchone()[0] == 2
                _verify_artifacts(settings, old, {name: _sha(content) for name, content in files.items()})
            finally:
                old.close()
    finally:
        writer.close()
