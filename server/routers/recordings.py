from __future__ import annotations

import hashlib
import mimetypes
import os
import shutil
import sqlite3
from pathlib import Path
from contextlib import contextmanager

from fastapi import APIRouter, Depends, HTTPException, Request
from fastapi.responses import FileResponse

from ..config import Settings
from ..deps import get_db, get_settings, require_device, require_phone
from ..recording_tasks import sync_recording_tasks, trusted_recording_range
from ..schemas import RecordingCreate
from ..timeline import save_timeline
from ..storage import audio_suffix, note_file_path, remove_tree
from ..utils import iso, new_id
from ..uploads import (UploadBusy, upload_lock, sync_directory, verified_file,
                       reconcile_chunks, final_audio, register_completed_upload,
                       reset_assembly, storage_status)
from .. import notify
from .common import get_job, serialize_recording

router = APIRouter(tags=["recordings"])


@contextmanager
def _lock(settings: Settings, name: str):
    try:
        with upload_lock(settings, name):
            yield
    except UploadBusy as exc:
        raise HTTPException(status_code=429, detail="上传操作正在进行，请稍后重试",
                            headers={"Retry-After": "1"}) from exc


def _owned_upload(db, recording_id, device):
    row = db.execute(
        "SELECT * FROM recordings WHERE id=? AND device_id=? AND user_id=?",
        (recording_id, device["id"], device["user_id"]),
    ).fetchone()
    if row is None:
        raise HTTPException(status_code=404, detail="录音不存在")
    return row


def _created_response(db, row, payload=None):
    if payload is not None and (row["sha256"] != payload.sha256 or row["size_bytes"] != payload.size_bytes
                                or row["original_filename"] != payload.filename):
        raise HTTPException(status_code=409, detail="上传编号已用于不同文件")
    if payload is not None:
        save_timeline(db, row["id"], row["user_id"], payload.recording_timeline, existing_recording=True)
    return {"recording_id": row["id"], "chunk_size": row["chunk_size"],
            "total_chunks": row["total_chunks"], "status": row["status"], "created": False}


def _completed_response(db, recording_id, job, *, created=False):
    note = db.execute("SELECT id FROM notes WHERE job_id=?", (job["id"],)).fetchone()
    return {"recording_id": recording_id, "job_id": job["id"], "status": job["status"],
            "note_id": note["id"] if note else None, "created": created}


@router.post("/recordings", status_code=201)
def create_recording(
    payload: RecordingCreate,
    device: dict = Depends(require_phone),
    db: sqlite3.Connection = Depends(get_db),
    settings: Settings = Depends(get_settings),
):
    if payload.size_bytes > settings.max_upload_bytes:
        raise HTTPException(status_code=413, detail="文件超过上传大小上限")

    if payload.client_upload_id:
        existing = db.execute(
            "SELECT * FROM recordings WHERE device_id=? AND client_upload_id=? AND user_id=?",
            (device["id"], payload.client_upload_id, device["user_id"]),
        ).fetchone()
        if existing is not None:
            return _created_response(db, existing, payload)

    try:
        suffix = audio_suffix(payload.filename)
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc)) from exc

    total_chunks = (payload.size_bytes + settings.chunk_size - 1) // settings.chunk_size
    if total_chunks > 10000:
        raise HTTPException(status_code=413, detail="分片数量过多")

    recording_id = new_id("rec")
    now = iso()
    with _lock(settings, "space-reservations"):
        # Reserve outstanding bytes of current sessions, rather than letting
        # simultaneous creates all promise the same currently free disk space.
        pending = db.execute(
            "SELECT COALESCE(SUM(MAX(0, r.size_bytes * 2 - COALESCE(c.received, 0))), 0) "
            "FROM recordings r LEFT JOIN (SELECT recording_id, SUM(size_bytes) AS received "
            "FROM recording_chunks GROUP BY recording_id) c ON c.recording_id=r.id "
            "WHERE r.status IN ('uploading','assembling')"
        ).fetchone()[0]
        if shutil.disk_usage(settings.data_dir).free < pending + payload.size_bytes * 2 + 200 * 1024 * 1024:
            raise HTTPException(status_code=507, detail="服务器磁盘空间不足")
        try:
            with db:
                db.execute(
                    "INSERT INTO recordings("
                    "id, device_id, title, content_type, original_filename, client_upload_id, "
                    "size_bytes, sha256, duration_s, status, chunk_size, total_chunks, "
                    "created_at, user_id, upload_updated_at"
                    ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'uploading', ?, ?, ?, ?, ?)",
                    (recording_id, device["id"], payload.title, payload.content_type,
                     payload.filename, payload.client_upload_id, payload.size_bytes,
                     payload.sha256, payload.duration_s, settings.chunk_size, total_chunks,
                     now, device["user_id"], now),
                )
                save_timeline(db, recording_id, device["user_id"], payload.recording_timeline)
        except sqlite3.IntegrityError:
            existing = db.execute(
                "SELECT * FROM recordings WHERE device_id=? AND client_upload_id=? AND user_id=?",
                (device["id"], payload.client_upload_id, device["user_id"]),
            ).fetchone()
            if existing is None:
                raise
            return _created_response(db, existing, payload)
    return {
        "recording_id": recording_id,
        "chunk_size": settings.chunk_size,
        "total_chunks": total_chunks,
        "status": "uploading",
        "created": True,
    }


@router.get("/recordings/{recording_id}/chunks")
def recording_chunks(
    recording_id: str,
    device: dict = Depends(require_phone),
    db: sqlite3.Connection = Depends(get_db),
    settings: Settings = Depends(get_settings),
):
    recording = _owned_upload(db, recording_id, device)
    with _lock(settings, recording_id):
        if recording["status"] == "uploading":
            uploaded = [row["idx"] for row in reconcile_chunks(db, settings, recording_id)]
        else:
            uploaded = [row["idx"] for row in db.execute(
                "SELECT idx FROM recording_chunks WHERE recording_id=? ORDER BY idx", (recording_id,),
            )]
    missing = sorted(set(range(recording["total_chunks"])) - set(uploaded))
    return {
        "recording_id": recording_id,
        "status": recording["status"],
        "chunk_size": recording["chunk_size"],
        "total_chunks": recording["total_chunks"],
        "uploaded": uploaded,
        "missing": missing,
    }


@router.put("/recordings/{recording_id}/chunks/{idx}")
async def upload_chunk(
    recording_id: str,
    idx: int,
    request: Request,
    device: dict = Depends(require_phone),
    db: sqlite3.Connection = Depends(get_db),
    settings: Settings = Depends(get_settings),
):
    recording = _owned_upload(db, recording_id, device)
    if recording["status"] != "uploading":
        raise HTTPException(status_code=409, detail="该录音已上传完成")
    if idx < 0 or idx >= recording["total_chunks"]:
        raise HTTPException(status_code=400, detail="分片序号越界")

    header_hash = (request.headers.get("x-chunk-sha256") or "").strip().lower()
    content_length = request.headers.get("content-length")
    if content_length:
        try:
            declared = int(content_length)
        except ValueError:
            raise HTTPException(status_code=400, detail="Content-Length 无效")
        if declared < 0:
            raise HTTPException(status_code=400, detail="Content-Length 无效")
        if declared > settings.max_chunk_bytes or declared > recording["chunk_size"]:
            raise HTTPException(status_code=413, detail="分片过大")

    free = shutil.disk_usage(settings.tmp_dir).free
    if free < recording["chunk_size"] + 64 * 1024 * 1024:
        raise HTTPException(status_code=507, detail="服务器磁盘空间不足")

    chunk_dir = settings.tmp_dir / recording_id
    chunk_dir.mkdir(parents=True, exist_ok=True)
    sync_directory(settings.tmp_dir)
    temp_path = chunk_dir / f"{idx}.{new_id('part')}.new"
    final_path = chunk_dir / f"{idx}.part"
    with _lock(settings, recording_id):
        recording = _owned_upload(db, recording_id, device)
        if recording["status"] != "uploading":
            raise HTTPException(status_code=409, detail="录音状态不允许接收分片")
        with db:
            db.execute("UPDATE recordings SET upload_updated_at=? WHERE id=?", (iso(), recording_id))

    digest = hashlib.sha256()
    size = 0
    try:
        with temp_path.open("xb") as handle:
            async for part in request.stream():
                if not part:
                    continue
                size += len(part)
                if size > settings.max_chunk_bytes or size > recording["chunk_size"]:
                    raise HTTPException(status_code=413, detail="分片过大")
                digest.update(part)
                handle.write(part)
            handle.flush()
            os.fsync(handle.fileno())
        if size == 0:
            raise HTTPException(status_code=400, detail="分片为空")
        actual_hash = digest.hexdigest()
        if header_hash and header_hash != actual_hash:
            raise HTTPException(status_code=400, detail="分片校验失败")
        expected_size = min(recording["chunk_size"], recording["size_bytes"] - idx * recording["chunk_size"])
        if size != expected_size:
            raise HTTPException(status_code=400, detail="分片长度与声明不一致")
        with _lock(settings, recording_id):
            current = _owned_upload(db, recording_id, device)
            if current["status"] != "uploading":
                raise HTTPException(status_code=409, detail="录音状态不允许接收分片")
            existing = db.execute(
                "SELECT * FROM recording_chunks WHERE recording_id=? AND idx=?",
                (recording_id, idx),
            ).fetchone()
            if existing is not None and verified_file(final_path, existing["size_bytes"], existing["sha256"]):
                if existing["sha256"] != actual_hash or existing["size_bytes"] != size:
                    raise HTTPException(status_code=409, detail="该分片已存在且内容不同")
                return {"ok": True, "duplicate": True, "idx": idx, "size_bytes": size, "sha256": actual_hash}
            os.replace(temp_path, final_path)
            sync_directory(chunk_dir)
            with db:
                db.execute(
                    "INSERT INTO recording_chunks(recording_id, idx, size_bytes, sha256, path, created_at, user_id) "
                    "VALUES (?, ?, ?, ?, ?, ?, ?) ON CONFLICT(recording_id, idx) DO UPDATE SET "
                    "size_bytes=excluded.size_bytes, sha256=excluded.sha256, path=excluded.path, "
                    "created_at=excluded.created_at, user_id=excluded.user_id",
                    (recording_id, idx, size, actual_hash, f"{recording_id}/{idx}.part", iso(), device["user_id"]),
                )
                db.execute("UPDATE recordings SET upload_updated_at=? WHERE id=?", (iso(), recording_id))
    except OSError as exc:
        raise HTTPException(status_code=storage_status(exc), detail="分片存储失败，请稍后重试") from exc
    finally:
        temp_path.unlink(missing_ok=True)
    return {
        "ok": True,
        "duplicate": False,
        "idx": idx,
        "size_bytes": size,
        "sha256": actual_hash,
    }


@router.post("/recordings/{recording_id}/complete")
def complete_recording(
    recording_id: str,
    device: dict = Depends(require_phone),
    db: sqlite3.Connection = Depends(get_db),
    settings: Settings = Depends(get_settings),
):
    _owned_upload(db, recording_id, device)
    existing = get_job(db, recording_id)
    if existing is not None:
        return _completed_response(db, recording_id, existing)
    # One merge per server, and one state-changing operation per recording.
    # These OS locks survive neither process death nor restart; the durable
    # assembling state below deliberately does, so a later request can resume.
    with _lock(settings, "global-assembly"), _lock(settings, recording_id):
        recording = _owned_upload(db, recording_id, device)
        existing = get_job(db, recording_id)
        if existing is not None:
            return _completed_response(db, recording_id, existing)
        if recording["status"] not in {"uploading", "assembling"}:
            raise HTTPException(status_code=409, detail="录音状态不允许提交")
        rel_path, final_path = final_audio(settings, recording)
        if recording["status"] == "assembling" and verified_file(
            final_path, recording["size_bytes"], recording["sha256"]
        ):
            # Rename reached disk, but the previous process died before commit.
            job_id = register_completed_upload(db, recording, rel_path)
        else:
            reset_assembly(db, recording_id)
            chunks = reconcile_chunks(db, settings, recording_id)
            if len(chunks) != recording["total_chunks"]:
                raise HTTPException(status_code=400, detail=f"分片不完整：已有 {len(chunks)}/{recording['total_chunks']}")
            if sum(row["size_bytes"] for row in chunks) != recording["size_bytes"]:
                raise HTTPException(status_code=400, detail="分片总大小与声明不一致")
            if shutil.disk_usage(settings.tmp_dir).free < recording["size_bytes"] + 64 * 1024 * 1024:
                raise HTTPException(status_code=507, detail="服务器磁盘空间不足")
            token, now = new_id("assembly"), iso()
            with db:
                claimed = db.execute(
                    "UPDATE recordings SET status='assembling', assembly_token=?, "
                    "assembly_started_at=?, upload_updated_at=? WHERE id=? AND status='uploading'",
                    (token, now, now, recording_id),
                ).rowcount
                if claimed != 1:
                    raise HTTPException(status_code=429, detail="录音正在合并，请稍后重试", headers={"Retry-After": "1"})
            final_path.parent.mkdir(parents=True, exist_ok=True)
            assembling = settings.tmp_dir / f"{recording_id}.{token}.assembling"
            digest = hashlib.sha256()
            renamed = False
            try:
                with assembling.open("xb") as out:
                    for row in chunks:
                        with (settings.tmp_dir / row["path"]).open("rb") as src:
                            for block in iter(lambda: src.read(1024 * 1024), b""):
                                digest.update(block)
                                out.write(block)
                    out.flush()
                    os.fsync(out.fileno())
                if digest.hexdigest() != recording["sha256"]:
                    raise HTTPException(status_code=400, detail="整文件校验失败，请重新上传")
                os.replace(assembling, final_path)
                renamed = True
                sync_directory(final_path.parent)
                job_id = register_completed_upload(db, recording, rel_path)
            except OSError as exc:
                raise HTTPException(status_code=storage_status(exc), detail="合并音频失败，请稍后重试") from exc
            finally:
                assembling.unlink(missing_ok=True)
                # After rename, retain the recovery marker if DB commit failed.
                if not renamed:
                    reset_assembly(db, recording_id)
        remove_tree(settings.tmp_dir / recording_id)
        sync_directory(settings.tmp_dir)
        notify.bump()
        job = db.execute("SELECT * FROM jobs WHERE id=?", (job_id,)).fetchone()
        return _completed_response(db, recording_id, job, created=True)


@router.get("/recordings")
def list_recordings(
    device: dict = Depends(require_device),
    db: sqlite3.Connection = Depends(get_db),
    settings: Settings = Depends(get_settings),
):
    rows = db.execute(
        "SELECT r.*, j.id AS job_id, j.status AS job_status, j.attempts AS job_attempts, "
        "j.error AS job_error, j.finished_at AS job_finished_at, n.id AS note_id "
        "FROM recordings r "
        "LEFT JOIN jobs j ON j.recording_id=r.id "
        "LEFT JOIN notes n ON n.job_id=j.id "
        "WHERE r.user_id=? ORDER BY r.created_at DESC LIMIT 100",
        (device["user_id"],),
    ).fetchall()
    return {"items": [serialize_recording(row, settings) for row in rows]}


@router.get("/recordings/{recording_id}")
def get_recording_detail(
    recording_id: str,
    device: dict = Depends(require_device),
    db: sqlite3.Connection = Depends(get_db),
    settings: Settings = Depends(get_settings),
):
    row = db.execute(
        "SELECT r.*, j.id AS job_id, j.status AS job_status, j.attempts AS job_attempts, "
        "j.error AS job_error, j.finished_at AS job_finished_at, n.id AS note_id "
        "FROM recordings r "
        "LEFT JOIN jobs j ON j.recording_id=r.id "
        "LEFT JOIN notes n ON n.job_id=j.id "
        "WHERE r.id=? AND r.user_id=?",
        (recording_id, device["user_id"]),
    ).fetchone()
    if row is None:
        raise HTTPException(status_code=404, detail="录音不存在")
    return serialize_recording(row, settings)


@router.post("/recordings/{recording_id}/tasks/backfill")
def backfill_recording_tasks(
    recording_id: str,
    device: dict = Depends(require_phone),
    db: sqlite3.Connection = Depends(get_db),
    settings: Settings = Depends(get_settings),
):
    """Recheck one published recording after its owner configures their identity profile.

    The client supplies only an opaque recording ID. Transcript, identity and
    recording time are read from owner-scoped server records; no caller-provided
    text or timestamp can make a task appear confirmed.
    """
    owner = device["user_id"]
    row = db.execute(
        "SELECT n.id AS note_id, n.job_id, n.dir_rel "
        "FROM recordings r JOIN jobs j ON j.recording_id=r.id AND j.user_id=r.user_id "
        "JOIN notes n ON n.job_id=j.id AND n.user_id=j.user_id "
        "WHERE r.id=? AND r.user_id=?",
        (recording_id, owner),
    ).fetchone()
    if row is None:
        raise HTTPException(status_code=404, detail="录音或已发布笔记不存在")

    try:
        transcript_path = note_file_path(settings, row["dir_rel"], "transcript.txt")
        if not transcript_path.is_file():
            raise HTTPException(status_code=409, detail="该笔记没有可回填的逐字稿")
        if transcript_path.stat().st_size > settings.max_result_file_bytes:
            raise HTTPException(status_code=413, detail="逐字稿超过回填处理上限")
        transcript = transcript_path.read_text(encoding="utf-8")
    except HTTPException:
        raise
    except (OSError, UnicodeError, ValueError) as exc:
        raise HTTPException(status_code=409, detail="逐字稿暂时无法读取，未修改待办") from exc
    if not transcript.strip():
        raise HTTPException(status_code=409, detail="逐字稿为空，未修改待办")

    # Pin the latest stored profile revision and the signed capture timeline
    # within one SQLite write transaction, so concurrent profile edits cannot
    # produce a partially evaluated backfill.
    with db:
        db.execute("BEGIN IMMEDIATE")
        current = db.execute(
            "SELECT n.id AS note_id, n.job_id, n.dir_rel "
            "FROM recordings r JOIN jobs j ON j.recording_id=r.id AND j.user_id=r.user_id "
            "JOIN notes n ON n.job_id=j.id AND n.user_id=j.user_id "
            "WHERE r.id=? AND r.user_id=?",
            (recording_id, owner),
        ).fetchone()
        if current is None:
            raise HTTPException(status_code=404, detail="录音或已发布笔记不存在")
        if current["note_id"] != row["note_id"] or current["dir_rel"] != row["dir_rel"]:
            raise HTTPException(status_code=409, detail="笔记版本已变化，请刷新后重试")

        profiles = db.execute(
            "SELECT revision FROM personal_objects "
            "WHERE user_id=? AND kind='profile' AND deleted_at IS NULL",
            (owner,),
        ).fetchall()
        if len(profiles) != 1:
            raise HTTPException(status_code=409, detail="请先完善并同步本人档案")
        profile_revision = profiles[0]["revision"]
        try:
            if trusted_recording_range(db, settings, current, owner) is None:
                raise HTTPException(status_code=409, detail="录音时间尚未验证，无法安全回填")
            created = sync_recording_tasks(
                db, settings, current["note_id"], user_id=owner, transcript=transcript,
            )
        except HTTPException:
            raise
        except (TypeError, ValueError, KeyError, OSError) as exc:
            raise HTTPException(status_code=409, detail="身份档案或录音时间无法核实，未修改待办") from exc

    return {
        "recording_id": recording_id,
        "note_id": current["note_id"],
        "created": created,
        "profile_revision": profile_revision,
        "idempotent": True,
    }


@router.get("/recordings/{recording_id}/audio")
def download_audio(
    recording_id: str,
    device: dict = Depends(require_device),
    db: sqlite3.Connection = Depends(get_db),
    settings: Settings = Depends(get_settings),
):
    row = db.execute("SELECT * FROM recordings WHERE id=? AND user_id=?", (recording_id, device["user_id"])).fetchone()
    if row is None:
        raise HTTPException(status_code=404, detail="录音不存在")
    if not row["audio_path"] or row["audio_deleted_at"]:
        raise HTTPException(status_code=410, detail="音频已按保留策略清理")
    path = settings.audio_dir / row["audio_path"]
    if not path.is_file():
        raise HTTPException(status_code=410, detail="音频文件不存在")
    filename = Path(row["original_filename"]).name or f"{recording_id}.m4a"
    media_type = mimetypes.guess_type(filename)[0] or "application/octet-stream"
    return FileResponse(path, filename=filename, media_type=media_type)
