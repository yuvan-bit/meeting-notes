from __future__ import annotations

import json
import mimetypes
import os
import shutil
import sqlite3
from datetime import timedelta
from pathlib import Path

from fastapi import APIRouter, Depends, HTTPException, Query, Request, Response
from fastapi.responses import FileResponse
from starlette.datastructures import UploadFile

from ..config import Settings
from ..deps import get_db, get_settings, require_pc
from ..schemas import FailRequest
from .. import sync_events
from ..storage import (
    RESULT_FILE_NAMES,
    extract_summary,
    extract_topic,
    notes_rel_dir,
)
from ..utils import iso, new_id, parse_iso, utcnow
from ..uploads import sync_directory

router = APIRouter(prefix="/agent", tags=["agent"])


def _reap_expired(db: sqlite3.Connection, settings: Settings, now: str, user_id: str) -> None:
    db.execute(
        "UPDATE jobs SET status='queued', lease_owner=NULL, lease_expires_at=NULL "
        "WHERE user_id=? AND status='leased' AND lease_expires_at < ? AND attempts < ?",
        (user_id, now, settings.max_attempts),
    )
    db.execute(
        "UPDATE jobs SET status='failed', lease_owner=NULL, lease_expires_at=NULL, "
        "finished_at=? WHERE user_id=? AND status='leased' AND lease_expires_at < ? AND attempts >= ?",
        (now, user_id, now, settings.max_attempts),
    )
    db.execute(
        "UPDATE recordings SET status='failed' WHERE user_id=? AND id IN ("
        "SELECT recording_id FROM jobs WHERE user_id=? AND status='failed' AND finished_at=?)",
        (user_id, user_id, now),
    )


def _attempt(request: Request) -> int:
    try:
        value = int(request.headers.get("X-Job-Attempt", ""))
        if value > 0:
            return value
    except ValueError:
        pass
    raise HTTPException(status_code=409, detail="请升级 PC 客户端并携带当前任务尝试号")


def _owned_job(db, job_id, device):
    job = db.execute("SELECT * FROM jobs WHERE id=? AND user_id=?",
                     (job_id, device["user_id"])).fetchone()
    if job is None:
        raise HTTPException(status_code=404, detail="任务不存在")
    return job


def _valid_lease(job, device, attempt):
    if (job["status"] != "leased" or job["lease_owner"] != device["id"]
            or job["attempts"] != attempt):
        raise HTTPException(status_code=409, detail="任务租约或尝试号不属于当前设备")
    if not job["lease_expires_at"] or parse_iso(job["lease_expires_at"]) <= utcnow():
        raise HTTPException(status_code=409, detail="任务租约已过期")


def _done_response(db, job):
    note = db.execute("SELECT id FROM notes WHERE job_id=? AND user_id=?",
                      (job["id"], job["user_id"])).fetchone()
    if note is None:
        raise HTTPException(status_code=409, detail="任务已结束但笔记不可用")
    return {"job_id": job["id"], "note_id": note["id"],
            "recording_id": job["recording_id"], "status": "done", "duplicate": True}


@router.get("/jobs/next")
def next_job(
    device: dict = Depends(require_pc),
    db: sqlite3.Connection = Depends(get_db),
    settings: Settings = Depends(get_settings),
):
    now = iso()
    db.execute("BEGIN IMMEDIATE")
    try:
        _reap_expired(db, settings, now, device["user_id"])
        row = db.execute(
            "SELECT j.id AS job_id, j.attempts AS job_attempts, j.created_at AS job_created_at, "
            "r.* FROM jobs j JOIN recordings r ON r.id=j.recording_id "
            "WHERE j.user_id=? AND r.user_id=? AND j.status='queued' AND j.attempts < ? "
            "ORDER BY j.created_at LIMIT 1",
            (device["user_id"], device["user_id"], settings.max_attempts),
        ).fetchone()
        if row is None:
            db.commit()
            return Response(status_code=204)

        lease_expires = iso(utcnow() + timedelta(seconds=settings.lease_seconds))
        updated = db.execute(
            "UPDATE jobs SET status='leased', lease_owner=?, lease_expires_at=?, "
            "last_heartbeat_at=?, started_at=COALESCE(started_at, ?), attempts=attempts+1, error=NULL "
            "WHERE id=? AND user_id=? AND status='queued' AND attempts < ?",
            (
                device["id"],
                lease_expires,
                now,
                now,
                row["job_id"],
                device["user_id"],
                settings.max_attempts,
            ),
        )
        if updated.rowcount != 1:
            db.rollback()
            return Response(status_code=204)
        db.execute("UPDATE recordings SET status='processing' WHERE id=? AND user_id=?",
                   (row["id"], device["user_id"]))
        db.execute(
            "INSERT INTO events(id, user_id, job_id, type, message, created_at) "
            "VALUES (?, ?, ?, 'leased', ?, ?)",
            (new_id("evt"), device["user_id"], row["job_id"], f"领取任务：{device['name']}", now),
        )
        db.commit()
    except Exception:
        db.rollback()
        raise

    attempts = row["job_attempts"] + 1
    return {
        "job_id": row["job_id"],
        "recording_id": row["id"],
        "attempts": attempts,
        "lease_seconds": settings.lease_seconds,
        "lease_expires_at": lease_expires,
        "recording": {
            "title": row["title"],
            "content_type": row["content_type"],
            "original_filename": row["original_filename"],
            "size_bytes": row["size_bytes"],
            "sha256": row["sha256"],
            "duration_s": row["duration_s"],
            "audio_url": f"/api/v1/agent/recordings/{row['id']}/audio",
        },
    }


@router.get("/jobs/queued")
def queued_jobs(
    limit: int = Query(default=3, ge=1, le=10),
    device: dict = Depends(require_pc),
    db: sqlite3.Connection = Depends(get_db),
    settings: Settings = Depends(get_settings),
):
    now = iso()
    with db:
        _reap_expired(db, settings, now, device["user_id"])
    rows = db.execute(
        "SELECT j.id AS job_id, j.attempts AS job_attempts, j.created_at AS job_created_at, "
        "r.* FROM jobs j JOIN recordings r ON r.id=j.recording_id "
        "WHERE j.user_id=? AND r.user_id=? AND j.status='queued' AND j.attempts < ? "
        "ORDER BY j.created_at LIMIT ?",
        (device["user_id"], device["user_id"], settings.max_attempts, limit),
    ).fetchall()
    return {
        "items": [
            {
                "job_id": row["job_id"],
                "recording_id": row["id"],
                "attempts": row["job_attempts"],
                "created_at": row["job_created_at"],
                "recording": {
                    "title": row["title"],
                    "content_type": row["content_type"],
                    "original_filename": row["original_filename"],
                    "size_bytes": row["size_bytes"],
                    "sha256": row["sha256"],
                    "duration_s": row["duration_s"],
                    "audio_url": f"/api/v1/agent/recordings/{row['id']}/audio",
                },
            }
            for row in rows
        ]
    }


@router.get("/notifications")
async def notifications(
    since: int = Query(default=0, ge=0),
    wait: int = Query(default=300, ge=0, le=300),
    device: dict = Depends(require_pc),
    settings: Settings = Depends(get_settings),
):
    return await sync_events.poll(settings.db_path, device["user_id"], "notes", since, float(wait))


@router.post("/jobs/{job_id}/heartbeat")
def heartbeat(
    job_id: str,
    request: Request,
    device: dict = Depends(require_pc),
    db: sqlite3.Connection = Depends(get_db),
    settings: Settings = Depends(get_settings),
):
    job = _owned_job(db, job_id, device)
    attempt = _attempt(request)
    _valid_lease(job, device, attempt)
    now = iso()
    expires = iso(utcnow() + timedelta(seconds=settings.lease_seconds))
    with db:
        changed = db.execute(
            "UPDATE jobs SET lease_expires_at=?, last_heartbeat_at=? "
            "WHERE id=? AND user_id=? AND status='leased' AND lease_owner=? "
            "AND attempts=? AND lease_expires_at > ?",
            (expires, now, job_id, device["user_id"], device["id"], attempt, now),
        )
    if changed.rowcount != 1:
        raise HTTPException(status_code=409, detail="任务租约已失效")
    return {"job_id": job_id, "lease_expires_at": expires}


@router.post("/jobs/{job_id}/claim")
def claim_job(
    job_id: str,
    device: dict = Depends(require_pc),
    db: sqlite3.Connection = Depends(get_db),
    settings: Settings = Depends(get_settings),
):
    """Claim a prefetched result immediately before its online publication."""
    db.execute("BEGIN IMMEDIATE")
    try:
        _reap_expired(db, settings, iso(), device["user_id"])
        job = _owned_job(db, job_id, device)
        if job["status"] == "done":
            response = _done_response(db, job)
            db.commit()
            return response
        expires, now = iso(utcnow() + timedelta(seconds=settings.lease_seconds)), iso()
        if job["status"] == "leased" and job["lease_owner"] == device["id"]:
            _valid_lease(job, device, job["attempts"])
            db.execute("UPDATE jobs SET lease_expires_at=?, last_heartbeat_at=? WHERE id=? AND user_id=?",
                       (expires, now, job_id, device["user_id"]))
            attempt = job["attempts"]
        elif job["status"] == "queued" and job["attempts"] < settings.max_attempts:
            db.execute(
                "UPDATE jobs SET status='leased', lease_owner=?, lease_expires_at=?, "
                "last_heartbeat_at=?, started_at=COALESCE(started_at,?), attempts=attempts+1, error=NULL "
                "WHERE id=? AND user_id=? AND status='queued'",
                (device["id"], expires, now, now, job_id, device["user_id"]),
            )
            db.execute("UPDATE recordings SET status='processing' WHERE id=? AND user_id=?",
                       (job["recording_id"], device["user_id"]))
            db.execute(
                "INSERT INTO events(id,user_id,job_id,type,message,created_at) VALUES (?,?,?,'leased',?,?)",
                (new_id("evt"), device["user_id"], job_id, f"领取结果发布租约：{device['name']}", now),
            )
            attempt = job["attempts"] + 1
        else:
            raise HTTPException(status_code=409, detail="任务已有其他租约或已结束")
        db.commit()
        return {"job_id": job_id, "recording_id": job["recording_id"], "status": "leased",
                "attempts": attempt, "lease_expires_at": expires, "lease_seconds": settings.lease_seconds}
    except Exception:
        db.rollback()
        raise


@router.get("/recordings/{recording_id}/audio")
def agent_download_audio(
    recording_id: str,
    device: dict = Depends(require_pc),
    db: sqlite3.Connection = Depends(get_db),
    settings: Settings = Depends(get_settings),
):
    row = db.execute("SELECT * FROM recordings WHERE id=? AND user_id=?",
                     (recording_id, device["user_id"])).fetchone()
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


@router.post("/jobs/{job_id}/result")
async def upload_result(
    job_id: str,
    request: Request,
    device: dict = Depends(require_pc),
    db: sqlite3.Connection = Depends(get_db),
    settings: Settings = Depends(get_settings),
):
    job = _owned_job(db, job_id, device)
    recording = db.execute(
        "SELECT * FROM recordings WHERE id=? AND user_id=?", (job["recording_id"], device["user_id"])
    ).fetchone()
    if recording is None:
        raise HTTPException(status_code=404, detail="录音不存在")

    if job["status"] == "done":
        return _done_response(db, job)
    attempt = _attempt(request)
    _valid_lease(job, device, attempt)

    form = await request.form()
    uploads = form.getlist("files")
    if not uploads:
        raise HTTPException(status_code=400, detail="没有结果文件")

    temp_dir = settings.tmp_dir / new_id("result")
    temp_dir.mkdir(parents=True, exist_ok=False)
    total = 0
    seen: set[str] = set()
    final_dir = None
    committed = False
    try:
        for item in uploads:
            if not isinstance(item, UploadFile):
                raise HTTPException(status_code=400, detail="结果字段必须是文件")
            name = Path(item.filename or "").name
            if name not in RESULT_FILE_NAMES:
                raise HTTPException(status_code=400, detail=f"不允许的结果文件：{name}")
            if name in seen:
                raise HTTPException(status_code=400, detail=f"重复的结果文件：{name}")
            seen.add(name)
            target = temp_dir / name
            size = 0
            with target.open("wb") as handle:
                while True:
                    block = await item.read(1024 * 1024)
                    if not block:
                        break
                    size += len(block)
                    total += len(block)
                    if size > settings.max_result_file_bytes:
                        raise HTTPException(status_code=413, detail=f"{name} 超过单文件上限")
                    if total > settings.max_result_total_bytes:
                        raise HTTPException(status_code=413, detail="结果文件总大小超限")
                    handle.write(block)
                handle.flush()
                os.fsync(handle.fileno())
            await item.close()
            if size == 0:
                raise HTTPException(status_code=400, detail=f"{name} 为空")

        minutes_path = temp_dir / "minutes.md"
        meta = {}
        meta_path = temp_dir / "meta.json"
        if meta_path.is_file():
            try:
                meta = json.loads(meta_path.read_text(encoding="utf-8"))
            except (OSError, ValueError) as exc:
                raise HTTPException(status_code=400, detail="meta.json 不是有效 JSON") from exc
            if not isinstance(meta, dict):
                raise HTTPException(status_code=400, detail="meta.json 必须是对象")

        summary_status = meta.get("summary_status", "ready")
        if summary_status not in ("pending", "transcript_only", "ready"):
            raise HTTPException(status_code=400, detail="未知的总结状态")
        if summary_status != "ready" and not (temp_dir / "transcript.txt").is_file():
            raise HTTPException(status_code=400, detail="缺少逐字稿")
        if not minutes_path.is_file():
            if summary_status == "ready":
                raise HTTPException(status_code=400, detail="缺少 minutes.md")
            label = "待总结" if summary_status == "pending" else "仅转写"
            with minutes_path.open("w", encoding="utf-8") as handle:
                handle.write(f"# {label} · 逐字稿已就绪")
                handle.flush()
                os.fsync(handle.fileno())
        minutes = minutes_path.read_text(encoding="utf-8")
        content_type = meta.get("content_type") or meta.get("type") or recording["content_type"]
        if content_type not in {"meeting", "course"}:
            content_type = "meeting"
        topic = str(meta.get("topic") or "").strip() or extract_topic(
            minutes, recording["title"]
        )
        summary = str(meta.get("summary") or "").strip() or extract_summary(minutes)

        now = utcnow()
        note_id = new_id("note")
        rel_dir = notes_rel_dir(now, job_id) / note_id
        final_dir = settings.notes_dir / rel_dir
        final_dir.parent.mkdir(parents=True, exist_ok=True)
        sync_directory(temp_dir)
        from ..uploads import replace_published_directory
        replace_published_directory(temp_dir, final_dir)
        sync_directory(final_dir.parent)

        files = []
        for path in sorted(final_dir.iterdir()):
            if path.is_file() and path.name in RESULT_FILE_NAMES:
                files.append({"name": path.name, "size_bytes": path.stat().st_size})

        # Receive/write bytes outside the transaction; recheck the fence only
        # when publishing. Every attempt has its own directory, so a stale
        # upload cannot alter files referenced by a newer successful result.
        db.execute("BEGIN IMMEDIATE")
        try:
            current = _owned_job(db, job_id, device)
            if current["status"] == "done":
                response = _done_response(db, current)
                db.commit()
                return response
            _valid_lease(current, device, attempt)
            changed = db.execute(
                "UPDATE jobs SET status='done', finished_at=?, lease_owner=NULL, "
                "lease_expires_at=NULL, error=NULL WHERE id=? AND user_id=? "
                "AND status='leased' AND lease_owner=? AND attempts=? AND lease_expires_at > ?",
                (iso(now), job_id, device["user_id"], device["id"], attempt, iso()),
            ).rowcount
            if changed != 1:
                raise HTTPException(status_code=409, detail="任务租约已失效")
            db.execute(
                "UPDATE recordings SET status='done' WHERE id=? AND user_id=?",
                (job["recording_id"], device["user_id"]),
            )
            db.execute(
                "INSERT INTO notes(id, user_id, job_id, content_type, topic, summary, dir_rel, "
                "files_json, created_at, updated_at, summary_status) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                (
                    note_id,
                    device["user_id"],
                    job_id,
                    content_type,
                    topic,
                    summary[:500],
                    rel_dir.as_posix(),
                    json.dumps(files, ensure_ascii=False),
                    iso(now),
                    iso(now),
                    summary_status,
                ),
            )
            db.execute(
                "INSERT INTO events(id, user_id, job_id, type, message, created_at) "
                "VALUES (?, ?, ?, 'done', ?, ?)",
                (new_id("evt"), device["user_id"], job_id, "笔记回传完成", iso(now)),
            )
            transcript_path = final_dir / "transcript.txt"
            if transcript_path.is_file():
                transcript_text = transcript_path.read_text(encoding="utf-8")
                from ..organization import refresh_recording_classification
                refresh_recording_classification(db,settings,job["recording_id"],device["user_id"],transcript_text)
                from ..recording_tasks import sync_recording_tasks
                sync_recording_tasks(db,settings,note_id,user_id=device["user_id"],transcript=transcript_text)
            db.commit()
            committed = True
        except Exception:
            db.rollback()
            raise
        return {
            "job_id": job_id,
            "note_id": note_id,
            "recording_id": job["recording_id"],
            "status": "done",
            "duplicate": False,
        }
    finally:
        if temp_dir.exists():
            shutil.rmtree(temp_dir, ignore_errors=True)
        if final_dir is not None and not committed:
            shutil.rmtree(final_dir, ignore_errors=True)


@router.post("/jobs/{job_id}/fail")
def fail_job(
    job_id: str,
    payload: FailRequest,
    request: Request,
    device: dict = Depends(require_pc),
    db: sqlite3.Connection = Depends(get_db),
    settings: Settings = Depends(get_settings),
):
    job = _owned_job(db, job_id, device)
    if job["status"] == "done":
        return {"job_id": job_id, "status": "done"}
    attempt = _attempt(request)
    _valid_lease(job, device, attempt)

    now = iso()
    failed = job["attempts"] >= settings.max_attempts
    with db:
        changed = db.execute(
            "UPDATE jobs SET status=?, lease_owner=NULL, lease_expires_at=NULL, error=?, finished_at=? "
            "WHERE id=? AND user_id=? AND status='leased' AND lease_owner=? "
            "AND attempts=? AND lease_expires_at > ?",
            ("failed" if failed else "queued", payload.error[:2000], now if failed else None,
             job_id, device["user_id"], device["id"], attempt, now),
        ).rowcount
        if changed != 1:
            raise HTTPException(status_code=409, detail="任务租约已失效")
        db.execute("UPDATE recordings SET status=? WHERE id=? AND user_id=?",
                   ("failed" if failed else "uploaded", job["recording_id"], device["user_id"]))
        db.execute(
            "INSERT INTO events(id, user_id, job_id, type, message, created_at) "
            "VALUES (?, ?, ?, 'failed', ?, ?)",
            (new_id("evt"), device["user_id"], job_id, payload.error[:2000], now),
        )
    return {
        "job_id": job_id,
        "status": "failed" if failed else "queued",
    }
