"""Upload durability and cross-process coordination, independent of HTTP requests."""
from __future__ import annotations

import errno
import hashlib
import os
import sqlite3
import time
from contextlib import contextmanager
from pathlib import Path

from .config import Settings
from .storage import audio_rel_path, audio_suffix
from .utils import iso, new_id, parse_iso


class UploadBusy(Exception):
    pass


def replace_published_directory(source: Path, target: Path) -> None:
    """Windows indexers may briefly hold closed result files after a flush.

    Retry only native transient access/sharing errors; never copy over an existing
    publication or turn a failed rename into a successful database pointer.
    """
    for attempt in range(6):
        try:
            os.replace(source, target)
            return
        except PermissionError as exc:
            if (os.name != "nt" or getattr(exc, "winerror", None) not in (5, 32, 33) or
                    attempt == 5 or target.exists() or not source.is_dir()):
                raise
            time.sleep(0.03 * 2**attempt)


@contextmanager
def upload_lock(settings: Settings, name: str):
    """Nonblocking advisory lock; the OS releases it after process death.

    Locks live outside each recording's removable chunk directory. Never unlink
    a lock file: a second process could otherwise lock a different inode.
    """
    directory = settings.tmp_dir / ".upload-locks"
    directory.mkdir(parents=True, exist_ok=True)
    path = directory / (hashlib.sha256(name.encode()).hexdigest() + ".lock")
    handle = path.open("a+b")
    locked = False
    try:
        if os.name == "nt":
            import msvcrt
            if path.stat().st_size == 0:
                handle.write(b"0")
                handle.flush()
            handle.seek(0)
            try:
                msvcrt.locking(handle.fileno(), msvcrt.LK_NBLCK, 1)
            except OSError as exc:
                raise UploadBusy from exc
        else:
            import fcntl
            try:
                fcntl.flock(handle, fcntl.LOCK_EX | fcntl.LOCK_NB)
            except BlockingIOError as exc:
                raise UploadBusy from exc
        locked = True
        yield
    finally:
        if locked:
            if os.name == "nt":
                import msvcrt
                handle.seek(0)
                msvcrt.locking(handle.fileno(), msvcrt.LK_UNLCK, 1)
            else:
                import fcntl
                fcntl.flock(handle, fcntl.LOCK_UN)
        handle.close()


def sync_directory(path: Path) -> None:
    """Persist renamed directory entries where directory fsync is supported."""
    if os.name == "nt":
        return
    fd = os.open(path, os.O_RDONLY | getattr(os, "O_DIRECTORY", 0))
    try:
        os.fsync(fd)
    finally:
        os.close(fd)


def verified_file(path: Path, size: int, sha256: str) -> bool:
    try:
        if not path.is_file() or path.stat().st_size != size:
            return False
        digest = hashlib.sha256()
        with path.open("rb") as handle:
            for block in iter(lambda: handle.read(1024 * 1024), b""):
                digest.update(block)
        return digest.hexdigest() == sha256
    except OSError:
        return False


def reconcile_chunks(db: sqlite3.Connection, settings: Settings, recording_id: str):
    """Return only resume receipts whose actual bytes still match. Lock first."""
    rows = db.execute(
        "SELECT * FROM recording_chunks WHERE recording_id=? ORDER BY idx",
        (recording_id,),
    ).fetchall()
    valid = []
    invalid = []
    root = settings.tmp_dir.resolve()
    for row in rows:
        path = (settings.tmp_dir / row["path"]).resolve()
        if root in path.parents and verified_file(path, row["size_bytes"], row["sha256"]):
            valid.append(row)
        else:
            invalid.append(row["idx"])
    if invalid:
        with db:
            db.executemany(
                "DELETE FROM recording_chunks WHERE recording_id=? AND idx=?",
                [(recording_id, index) for index in invalid],
            )
    return valid


def final_audio(settings: Settings, recording) -> tuple[Path, Path]:
    rel = audio_rel_path(parse_iso(recording["created_at"]), recording["id"],
                         audio_suffix(recording["original_filename"]))
    return rel, settings.audio_dir / rel


def register_completed_upload(db: sqlite3.Connection, recording, rel_path: Path) -> str:
    """Commit an already durable audio file, its job and event together.

    The caller holds this recording's OS lock. A repeat returns the original job.
    This is also the integration point for dependent processing stages.
    """
    job = db.execute(
        "SELECT id FROM jobs WHERE recording_id=?", (recording["id"],),
    ).fetchone()
    if job is not None:
        return job["id"]
    job_id, now = new_id("job"), iso()
    user_id = recording["user_id"]
    with db:
        db.execute(
            "UPDATE recordings SET status='uploaded', audio_path=?, uploaded_at=?, "
            "upload_updated_at=?, assembly_token=NULL, assembly_started_at=NULL WHERE id=?",
            (rel_path.as_posix(), now, now, recording["id"]),
        )
        db.execute(
            "INSERT INTO jobs(id, user_id, recording_id, status, attempts, created_at) "
            "VALUES (?, ?, ?, 'queued', 0, ?)",
            (job_id, user_id, recording["id"], now),
        )
        db.execute(
            "INSERT INTO events(id, user_id, job_id, type, message, created_at) "
            "VALUES (?, ?, ?, 'queued', ?, ?)",
            (new_id("evt"), user_id, job_id, "音频上传完成", now),
        )
        from .processing import enqueue
        enqueue(db, job_id, recording)
    return job_id


def reset_assembly(db: sqlite3.Connection, recording_id: str) -> None:
    with db:
        db.execute(
            "UPDATE recordings SET status='uploading', assembly_token=NULL, "
            "assembly_started_at=NULL WHERE id=? AND status='assembling'",
            (recording_id,),
        )


def recover_assemblies(db: sqlite3.Connection, settings: Settings) -> dict[str, int]:
    """Repair interrupted merges; an active process's lock prevents interference."""
    result = {"uploads_recovered": 0, "uploads_reset": 0}
    try:
        with upload_lock(settings, "global-assembly"):
            ids = db.execute("SELECT id FROM recordings WHERE status='assembling'").fetchall()
            for item in ids:
                try:
                    with upload_lock(settings, item["id"]):
                        row = db.execute("SELECT * FROM recordings WHERE id=?", (item["id"],)).fetchone()
                        if row is None or row["status"] != "assembling":
                            continue
                        rel, path = final_audio(settings, row)
                        if verified_file(path, row["size_bytes"], row["sha256"]):
                            register_completed_upload(db, row, rel)
                            result["uploads_recovered"] += 1
                        else:
                            reset_assembly(db, row["id"])
                            result["uploads_reset"] += 1
                except UploadBusy:
                    continue
    except UploadBusy:
        pass
    return result


def storage_status(exc: OSError) -> int:
    return 507 if exc.errno in {errno.ENOSPC, errno.EDQUOT} else 500
