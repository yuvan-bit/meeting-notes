from __future__ import annotations

import hashlib
import json
import mimetypes
import re
import shutil
import sqlite3
from datetime import datetime, timezone
from pathlib import Path

from fastapi import APIRouter, Depends, HTTPException, Query, Request
from fastapi.responses import FileResponse
from pydantic import BaseModel, ConfigDict, Field, field_validator
from starlette.datastructures import UploadFile as StarletteUploadFile

from ..config import Settings
from ..deps import get_db, get_settings, require_device, require_pc
from ..schemas import NoteUpdate, PinRequest
from ..storage import RESULT_FILE_NAMES, note_file_path, notes_rel_dir
from ..utils import iso, json_loads, new_id, parse_iso, utcnow

router = APIRouter(tags=["notes"])


def _like_term(value: str) -> str:
    escaped = value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
    return f"%{escaped}%"


def _serialize_note(row: sqlite3.Row, settings: Settings) -> dict:
    audio_available = False
    if row["audio_path"] and not row["audio_deleted_at"]:
        audio_available = (settings.audio_dir / row["audio_path"]).is_file()
    files = json_loads(row["files_json"], [])
    if not isinstance(files, list):
        files = []
    return {
        "job_id": row["job_id"],
        "summary_status": row["summary_status"],
        "updated_at": row["updated_at"],
        "note_id": row["id"],
        "recording_id": row["recording_id"],
        "title": row["title"],
        "content_type": row["content_type"],
        "topic": row["topic"],
        "summary": row["summary"] or "",
        "created_at": row["created_at"],
        "duration_s": row["duration_s"],
        "pinned": bool(row["pinned"]),
        "audio_available": audio_available,
        "files": files,
    }


@router.get("/notes")
def list_notes(
    content_type: str = Query(default="", max_length=20),
    q: str = Query(default="", max_length=100),
    limit: int = Query(default=50, ge=1, le=200),
    offset: int = Query(default=0, ge=0),
    device: dict = Depends(require_device),
    db: sqlite3.Connection = Depends(get_db),
    settings: Settings = Depends(get_settings),
):
    where: list[str] = ["n.user_id=?"]
    params: list[object] = [device["user_id"]]
    if content_type in {"meeting", "course", "auto"}:
        where.append("n.content_type=?")
        params.append(content_type)
    term = q.strip()
    if term:
        like = _like_term(term)
        where.append(
            "(n.topic LIKE ? ESCAPE '\\' OR n.summary LIKE ? ESCAPE '\\' "
            "OR r.title LIKE ? ESCAPE '\\')"
        )
        params.extend([like, like, like])
    clause = (" WHERE " + " AND ".join(where)) if where else ""

    base = (
        "FROM notes n JOIN jobs j ON j.id=n.job_id "
        "JOIN recordings r ON r.id=j.recording_id"
    )
    total = db.execute(f"SELECT COUNT(*) AS count {base}{clause}", params).fetchone()["count"]
    rows = db.execute(
        "SELECT n.*, r.title, r.duration_s, r.audio_path, r.audio_deleted_at, "
        f"r.pinned, r.id AS recording_id, j.id AS job_id {base}{clause} "
        "ORDER BY n.created_at DESC LIMIT ? OFFSET ?",
        [*params, limit, offset],
    ).fetchall()
    return {
        "items": [_serialize_note(row, settings) for row in rows],
        "total": total,
        "limit": limit,
        "offset": offset,
    }


@router.get("/notes/{job_id}")
def note_detail(
    job_id: str,
    device: dict = Depends(require_device),
    db: sqlite3.Connection = Depends(get_db),
    settings: Settings = Depends(get_settings),
):
    row = db.execute(
        "SELECT n.*, r.title, r.duration_s, r.audio_path, r.audio_deleted_at, "
        "r.pinned, r.id AS recording_id, j.id AS job_id "
        "FROM notes n JOIN jobs j ON j.id=n.job_id "
        "JOIN recordings r ON r.id=j.recording_id WHERE n.job_id=? AND n.user_id=?",
        (job_id, device["user_id"]),
    ).fetchone()
    if row is None:
        raise HTTPException(status_code=404, detail="笔记不存在")

    note_dir = settings.notes_dir / row["dir_rel"]
    minutes_path = note_dir / "minutes.md"
    minutes = minutes_path.read_bytes().decode("utf-8") if minutes_path.is_file() else ""

    meta: dict = {}
    meta_path = note_dir / "meta.json"
    if meta_path.is_file():
        try:
            loaded = json.loads(meta_path.read_text(encoding="utf-8"))
            if isinstance(loaded, dict):
                meta = loaded
        except (OSError, ValueError):
            meta = {}

    files = json_loads(row["files_json"], [])
    if not isinstance(files, list):
        files = []
    file_items = []
    for item in files:
        if not isinstance(item, dict):
            continue
        name = str(item.get("name") or "")
        if name not in RESULT_FILE_NAMES:
            continue
        path = note_dir / name
        if not path.is_file():
            continue
        file_items.append(
            {
                "name": name,
                "size_bytes": path.stat().st_size,
                "url": f"/api/v1/notes/{job_id}/files/{name}",
            }
        )

    detail = _serialize_note(row, settings)
    detail["minutes_markdown"] = minutes
    detail["meta"] = meta
    detail["files"] = file_items
    return detail


class SummaryUpdate(BaseModel):
    topic: str = Field(min_length=1, max_length=200)
    summary: str = Field(max_length=500)
    provider: str = Field(max_length=80)
    minutes: str = Field(min_length=1, max_length=300_010)
    transcript_sha256: str = Field(pattern=r"^[a-f0-9]{64}$")
    parents: list[str] = Field(min_length=1, max_length=100)


@router.post("/notes/{job_id}/summary")
def sync_imported_summary(
    job_id: str,
    payload: SummaryUpdate,
    device: dict = Depends(require_pc),
    db: sqlite3.Connection = Depends(get_db),
    settings: Settings = Depends(get_settings),
):
    """Publish a new immutable revision for an unchanged transcript and base."""
    import os

    from ..uploads import sync_directory
    from ..utils import sha256_file

    new = payload.minutes.encode("utf-8")
    if not payload.minutes.strip() or len(new) > settings.max_result_file_bytes:
        raise HTTPException(status_code=400, detail="总结为空或过长")
    row = db.execute("SELECT * FROM notes WHERE job_id=? AND user_id=?", (job_id, device["user_id"])).fetchone()
    if row is None:
        raise HTTPException(status_code=404, detail="逐字稿尚未同步或服务器需要升级")
    folder = note_file_path(settings, row["dir_rel"], "transcript.txt").parent

    def signatures():
        result = {}
        for name in sorted(RESULT_FILE_NAMES):
            path = folder / name
            if path.is_file():
                stat = path.stat()
                result[name] = (stat.st_dev, stat.st_ino, stat.st_size, stat.st_mtime_ns, stat.st_ctime_ns)
        return result

    before_files = signatures()
    source, current = folder / "transcript.txt", folder / "minutes.md"
    if not source.is_file() or sha256_file(source) != payload.transcript_sha256:
        raise HTTPException(status_code=409, detail="云端逐字稿已变更，未覆盖")
    old = current.read_bytes()
    response = {"note_id": row["id"], "job_id": job_id, "summary_status": "ready"}
    if old == new and row["summary_status"] == "ready":
        return {**response, "duplicate": True}
    if row["manual_revision"]:
        raise HTTPException(status_code=409, detail="笔记已有手工修改，未覆盖")
    if hashlib.sha256(old).hexdigest() not in payload.parents:
        raise HTTPException(status_code=409, detail="云端总结已变更，未覆盖")
    meta_path = folder / "meta.json"
    old_meta = meta_path.read_bytes() if meta_path.is_file() else None
    new_meta = old_meta
    files = json_loads(row["files_json"], [])
    now = iso()
    if old_meta:
        meta = json.loads(old_meta)
        meta.update(summary_status="ready", summary_mode="web", summary_model=payload.provider,
                    summary_num_gpu=None, summary_chunks=1, summary_elapsed_s=None,
                    summary_imported_at=now, topic=payload.topic, summary=payload.summary)
        new_meta = json.dumps(meta, ensure_ascii=False, indent=2).encode("utf-8")
    for item in files:
        if item["name"] == "minutes.md":
            item["size_bytes"] = len(new)
        if old_meta and item["name"] == "meta.json":
            item["size_bytes"] = len(new_meta)

    revision_rel = notes_rel_dir(utcnow(), job_id) / new_id("summary")
    revision = settings.notes_dir / revision_rel
    created = published = False
    try:
        revision.parent.mkdir(parents=True, exist_ok=True)
        revision.mkdir(exist_ok=False)
        created = True
        for name in sorted(before_files):
            with (revision / name).open("xb") as target:
                if name == "minutes.md":
                    target.write(new)
                elif name == "meta.json" and new_meta is not None:
                    target.write(new_meta)
                else:
                    with (folder / name).open("rb") as original:
                        shutil.copyfileobj(original, target, length=1024 * 1024)
                target.flush()
                os.fsync(target.fileno())
        # Hashes and file I/O happen outside the write transaction. The checked
        # immutable source directory is bound to the DB revision by the CAS.
        if signatures() != before_files or sha256_file(revision / "transcript.txt") != payload.transcript_sha256:
            raise HTTPException(status_code=409, detail="云端文件在发布期间变更，未覆盖")
        directory = revision
        while directory != settings.notes_dir:
            sync_directory(directory)
            directory = directory.parent
        sync_directory(settings.notes_dir)

        revision_fields = ("id", "dir_rel", "updated_at", "manual_revision", "files_json", "summary_status")
        with db:
            db.execute("BEGIN IMMEDIATE")
            latest = db.execute("SELECT * FROM notes WHERE job_id=? AND user_id=?",
                                (job_id, device["user_id"])).fetchone()
            if latest is None or any(latest[key] != row[key] for key in revision_fields) or latest["manual_revision"]:
                raise HTTPException(status_code=409, detail="云端笔记已变更或已有手工修改，未覆盖")
            changed = db.execute(
                "UPDATE notes SET summary_status='ready', topic=?, summary=?, files_json=?, updated_at=?, dir_rel=? "
                "WHERE id=? AND user_id=? AND dir_rel=? AND updated_at=? AND manual_revision=0",
                (payload.topic, payload.summary, json.dumps(files), now, revision_rel.as_posix(),
                 row["id"], device["user_id"], row["dir_rel"], row["updated_at"]),
            ).rowcount
            if changed != 1:
                raise HTTPException(status_code=409, detail="云端笔记已变更，未覆盖")
        published = True
    finally:
        if created and not published:
            # A commit error may have an uncertain outcome. Never delete files
            # if the DB references them, or if that check itself is unavailable.
            try:
                referenced = db.execute("SELECT 1 FROM notes WHERE dir_rel=? LIMIT 1",
                                        (revision_rel.as_posix(),)).fetchone()
            except sqlite3.Error:
                referenced = True
            if not referenced:
                shutil.rmtree(revision, ignore_errors=True)
    return {**response, "duplicate": False}


@router.patch("/notes/{job_id}")
def update_note_metadata(
    job_id: str,
    payload: NoteUpdate,
    device: dict = Depends(require_pc),
    db: sqlite3.Connection = Depends(get_db),
    settings: Settings = Depends(get_settings),
):
    import os

    from ..uploads import sync_directory

    row = db.execute(
        "SELECT * FROM notes WHERE job_id=? AND user_id=?", (job_id, device["user_id"])
    ).fetchone()
    if row is None:
        raise HTTPException(status_code=404, detail="笔记不存在")
    folder = note_file_path(settings, row["dir_rel"], "meta.json").parent

    def signatures():
        result = {}
        for name in sorted(RESULT_FILE_NAMES):
            path = folder / name
            if path.is_file():
                stat = path.stat()
                result[name] = (stat.st_dev, stat.st_ino, stat.st_size, stat.st_mtime_ns, stat.st_ctime_ns)
        return result

    before_files = signatures()
    meta_path = folder / "meta.json"
    new_meta = None
    if "meta.json" in before_files:
        # Old imports without a JSON object remain editable. Preserve their
        # original file; only an existing object has editable metadata fields.
        try:
            meta = json.loads(meta_path.read_text(encoding="utf-8"))
            if isinstance(meta, dict):
                meta.update(topic=payload.topic, summary=payload.summary[:500])
                new_meta = (json.dumps(meta, ensure_ascii=False, indent=2) + "\n").encode("utf-8")
        except (ValueError, UnicodeError):
            pass
    files = json_loads(row["files_json"], [])
    if new_meta is not None:
        for item in files:
            if item["name"] == "meta.json":
                item["size_bytes"] = len(new_meta)
    now = iso()
    revision_rel = notes_rel_dir(utcnow(), job_id) / new_id("metadata")
    revision = settings.notes_dir / revision_rel
    created = published = False
    try:
        revision.parent.mkdir(parents=True, exist_ok=True)
        revision.mkdir(exist_ok=False)
        created = True
        for name in sorted(before_files):
            with (revision / name).open("xb") as target:
                if name == "meta.json" and new_meta is not None:
                    target.write(new_meta)
                else:
                    with (folder / name).open("rb") as original:
                        shutil.copyfileobj(original, target, length=1024 * 1024)
                target.flush()
                os.fsync(target.fileno())
        if signatures() != before_files:
            raise HTTPException(status_code=409, detail="云端文件在修改期间变更，请重新读取后编辑")
        directory = revision
        while directory != settings.notes_dir:
            sync_directory(directory)
            directory = directory.parent
        sync_directory(settings.notes_dir)

        revision_fields = ("id", "dir_rel", "updated_at", "manual_revision", "files_json", "summary_status", "topic", "summary")
        with db:
            db.execute("BEGIN IMMEDIATE")
            latest = db.execute("SELECT * FROM notes WHERE job_id=? AND user_id=?",
                                (job_id, device["user_id"])).fetchone()
            if latest is None or any(latest[key] != row[key] for key in revision_fields):
                raise HTTPException(status_code=409, detail="云端笔记已有新修订，请重新读取后编辑")
            changed = db.execute(
                "UPDATE notes SET topic=?, summary=?, updated_at=?, manual_revision=manual_revision+1, "
                "dir_rel=?, files_json=? WHERE id=? AND user_id=? AND dir_rel=? AND updated_at=? AND manual_revision=?",
                (payload.topic, payload.summary[:500], now, revision_rel.as_posix(), json.dumps(files),
                 row["id"], device["user_id"], row["dir_rel"], row["updated_at"], row["manual_revision"]),
            ).rowcount
            if changed != 1:
                raise HTTPException(status_code=409, detail="云端笔记已有新修订，请重新读取后编辑")
        published = True
    finally:
        if created and not published:
            try:
                referenced = db.execute("SELECT 1 FROM notes WHERE dir_rel=? LIMIT 1",
                                        (revision_rel.as_posix(),)).fetchone()
            except sqlite3.Error:
                referenced = True
            if not referenced:
                shutil.rmtree(revision, ignore_errors=True)

    return {
        "job_id": job_id,
        "topic": payload.topic,
        "summary": payload.summary[:500],
        "updated_at": now,
    }



_AUTO_RECORDING_TITLE = re.compile(r"^[0-9]{4}-[0-9]{2}-[0-9]{2} [0-2][0-9]:[0-5][0-9](?: \S(?:.*\S)?)?$")


def _untitled_recording_title(value: str | None) -> bool:
    text = (value or "").strip()
    return not text or text.startswith("未命名录音")


def _auto_recording_title(value: str | None) -> bool:
    return bool(isinstance(value, str) and len(value) <= 200 and _AUTO_RECORDING_TITLE.fullmatch(value))


class RecordingAutoTitle(BaseModel):
    model_config = ConfigDict(extra="forbid")
    title: str = Field(min_length=1, max_length=200)

    @field_validator("title")
    @classmethod
    def valid_auto_title(cls, value: str) -> str:
        if value != value.strip() or any(ord(char) < 32 or ord(char) == 127 for char in value):
            raise ValueError("自动命名格式无效")
        if not _auto_recording_title(value):
            raise ValueError("自动命名格式无效")
        return value


@router.patch("/recordings/{recording_id}/auto-title")
def set_recording_auto_title(
    recording_id: str,
    payload: RecordingAutoTitle,
    device: dict = Depends(require_device),
    db: sqlite3.Connection = Depends(get_db),
):
    """Name only untitled or previously auto-named recordings; manual titles always win."""
    title = payload.title
    with db:
        db.execute("BEGIN IMMEDIATE")
        recording = db.execute(
            "SELECT id, title FROM recordings WHERE id=? AND user_id=?",
            (recording_id, device["user_id"]),
        ).fetchone()
        if recording is None:
            raise HTTPException(status_code=404, detail="录音不存在")
        current = recording["title"] or ""
        managed = (_untitled_recording_title(current) or _auto_recording_title(current))
        if not managed:
            return {"recording_id": recording_id, "title": current, "updated": False, "notes_updated": 0}
        if current == title:
            return {"recording_id": recording_id, "title": current, "updated": False, "notes_updated": 0}
        db.execute(
            "UPDATE recordings SET title=? WHERE id=? AND user_id=?",
            (title, recording_id, device["user_id"]),
        )
        notes_updated = 0
        # A pending summarize stage validates dir_rel/manual_revision/updated_at against
        # its baseline. Renaming only the display topic keeps that baseline intact.
        for note in db.execute(
            "SELECT n.id, n.topic FROM notes n JOIN jobs j ON j.id=n.job_id "
            "WHERE j.recording_id=? AND n.user_id=?",
            (recording_id, device["user_id"]),
        ).fetchall():
            topic = (note["topic"] or "").strip()
            if _untitled_recording_title(topic) or topic == current.strip() or _auto_recording_title(topic):
                db.execute(
                    "UPDATE notes SET topic=? WHERE id=? AND user_id=?",
                    (title, note["id"], device["user_id"]),
                )
                notes_updated += 1
    return {"recording_id": recording_id, "title": title, "updated": True, "notes_updated": notes_updated}


@router.get("/notes/{job_id}/files/{name}")
def download_note_file(
    job_id: str,
    name: str,
    device: dict = Depends(require_device),
    db: sqlite3.Connection = Depends(get_db),
    settings: Settings = Depends(get_settings),
):
    if name not in RESULT_FILE_NAMES:
        raise HTTPException(status_code=404, detail="文件不存在")
    row = db.execute("SELECT dir_rel FROM notes WHERE job_id=? AND user_id=?", (job_id, device["user_id"])).fetchone()
    if row is None:
        raise HTTPException(status_code=404, detail="笔记不存在")
    path = note_file_path(settings, row["dir_rel"], name)
    if not path.is_file():
        raise HTTPException(status_code=404, detail="文件不存在")
    media_type = mimetypes.guess_type(name)[0] or "application/octet-stream"
    return FileResponse(path, filename=name, media_type=media_type)


@router.post("/notes/{job_id}/pin")
def pin_note(
    job_id: str,
    payload: PinRequest,
    device: dict = Depends(require_device),
    db: sqlite3.Connection = Depends(get_db),
):
    row = db.execute(
        "SELECT r.id FROM notes n JOIN jobs j ON j.id=n.job_id "
        "JOIN recordings r ON r.id=j.recording_id WHERE n.job_id=? AND n.user_id=?",
        (job_id, device["user_id"]),
    ).fetchone()
    if row is None:
        raise HTTPException(status_code=404, detail="笔记不存在")
    with db:
        db.execute("UPDATE recordings SET pinned=? WHERE id=?", (1 if payload.pinned else 0, row["id"]))
    return {"job_id": job_id, "pinned": payload.pinned}


def _import_created_at(value: str) -> datetime:
    try:
        parsed = parse_iso(value)
    except (TypeError, ValueError):
        return utcnow()
    if parsed.tzinfo is None:
        parsed = parsed.replace(tzinfo=timezone.utc)
    parsed = parsed.astimezone(timezone.utc).replace(microsecond=0)
    now = utcnow()
    if parsed > now:
        return now
    if parsed.year < 2000:
        return now
    return parsed


@router.post("/notes/import", status_code=201)
async def import_local_note(
    request: Request,
    device: dict = Depends(require_pc),
    db: sqlite3.Connection = Depends(get_db),
    settings: Settings = Depends(get_settings),
):
    form = await request.form()
    local_id = str(form.get("local_id") or "").strip()
    if not local_id or len(local_id) > 180:
        raise HTTPException(status_code=400, detail="缺少有效的本地记录标识")
    key = hashlib.sha256(f"{device['id']}:{local_id}".encode("utf-8")).hexdigest()[:32]
    recording_id = f"rec_local_{key}"
    job_id = f"job_local_{key}"
    note_id = f"note_local_{key}"

    title = " ".join(str(form.get("title") or "").split())[:200]
    if not title:
        title = "本地导入纪要"
    topic = " ".join(str(form.get("topic") or "").split())[:200] or title
    summary = str(form.get("summary") or "").strip()[:500]
    summary_status = str(form.get("summary_status") or "ready")
    if summary_status not in ("pending", "transcript_only", "ready"):
        raise HTTPException(status_code=400, detail="未知的总结状态")
    content_type = str(form.get("content_type") or "meeting")
    if content_type not in {"meeting", "course"}:
        content_type = "meeting"
    try:
        duration_s = max(0.0, float(form.get("duration_s") or 0))
    except (TypeError, ValueError):
        duration_s = 0.0
    created = _import_created_at(str(form.get("created_at") or ""))

    uploads = form.getlist("files")
    if not uploads:
        raise HTTPException(status_code=400, detail="没有结果文件")

    temp_dir = settings.tmp_dir / new_id("import")
    temp_dir.mkdir(parents=True, exist_ok=False)
    total = 0
    seen: set[str] = set()
    final_dir: Path | None = None
    published = False
    try:
        for item in uploads:
            if not isinstance(item, StarletteUploadFile):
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
            await item.close()
            if size == 0:
                raise HTTPException(status_code=400, detail=f"{name} 为空")

        if summary_status != "ready" and not (temp_dir / "transcript.txt").is_file():
            raise HTTPException(status_code=400, detail="缺少逐字稿")
        if not (temp_dir / "minutes.md").is_file():
            raise HTTPException(status_code=400, detail="缺少 minutes.md")

        existing = db.execute("SELECT * FROM notes WHERE job_id=? AND user_id=?", (job_id, device["user_id"])).fetchone()
        duplicate = existing is not None
        if existing and existing["manual_revision"]:
            raise HTTPException(status_code=409, detail="云端笔记已有手工修改，未覆盖")
        revision_rel = notes_rel_dir(created, job_id) / new_id("import")
        final_dir = settings.notes_dir / revision_rel
        final_dir.parent.mkdir(parents=True, exist_ok=True)
        shutil.move(str(temp_dir), str(final_dir))

        files = []
        for path in sorted(final_dir.iterdir()):
            if path.is_file() and path.name in RESULT_FILE_NAMES:
                files.append({"name": path.name, "size_bytes": path.stat().st_size})

        now = utcnow()
        local_filename = f"{Path(local_id).name[:60] or 'local'}.local"
        digest = hashlib.sha256(local_id.encode("utf-8")).hexdigest()
        with db:
            db.execute("BEGIN IMMEDIATE")
            current = db.execute("SELECT updated_at,manual_revision FROM notes WHERE job_id=? AND user_id=?",
                                 (job_id,device["user_id"])).fetchone()
            if (current is not None) != (existing is not None) or (current and
                    (current["manual_revision"] or current["updated_at"]!=existing["updated_at"])):
                raise HTTPException(status_code=409,detail="云端笔记已变更，未覆盖")
            db.execute(
                "INSERT INTO recordings(user_id, id, device_id, title, content_type, original_filename, "
                "client_upload_id, size_bytes, sha256, duration_s, status, audio_path, chunk_size, "
                "total_chunks, created_at, uploaded_at, pinned, audio_deleted_at) "
                "VALUES (?, ?, ?, ?, ?, ?, ?, 0, ?, ?, 'done', NULL, 0, 0, ?, ?, 0, ?) "
                "ON CONFLICT(id) DO UPDATE SET title=excluded.title, "
                "content_type=excluded.content_type, duration_s=excluded.duration_s, "
                "uploaded_at=excluded.uploaded_at",
                (
                    device["user_id"],
                    recording_id,
                    device["id"],
                    title,
                    content_type,
                    local_filename,
                    local_id[:80],
                    digest,
                    duration_s,
                    iso(created),
                    iso(now),
                    iso(now),
                ),
            )
            db.execute(
                "INSERT INTO jobs(user_id, id, recording_id, status, attempts, created_at, started_at, finished_at) "
                "VALUES (?, ?, ?, 'done', 0, ?, ?, ?) "
                "ON CONFLICT(id) DO UPDATE SET status='done', finished_at=excluded.finished_at, error=NULL",
                (device["user_id"], job_id, recording_id, iso(created), iso(created), iso(now)),
            )
            db.execute(
                "INSERT INTO notes(user_id, id, job_id, content_type, topic, summary, dir_rel, files_json, "
                "created_at, updated_at, summary_status) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) "
                "ON CONFLICT(job_id) DO UPDATE SET content_type=excluded.content_type, "
                "summary_status=excluded.summary_status, "
                "topic=excluded.topic, summary=excluded.summary, dir_rel=excluded.dir_rel, "
                "files_json=excluded.files_json, updated_at=excluded.updated_at",
                (
                    device["user_id"],
                    note_id,
                    job_id,
                    content_type,
                    topic,
                    summary,
                    revision_rel.as_posix(),
                    json.dumps(files, ensure_ascii=False),
                    iso(created),
                    iso(now),
                    summary_status,
                ),
            )
            if not duplicate:
                db.execute(
                    "INSERT INTO events(user_id, id, job_id, type, message, created_at) "
                    "VALUES (?, ?, ?, 'imported', '本地纪要已同步', ?)",
                    (device["user_id"], new_id("evt"), job_id, iso(now)),
                )
        published = True
        return {
            "job_id": job_id,
            "note_id": note_id,
            "recording_id": recording_id,
            "status": "done",
            "duplicate": duplicate,
            "files": files,
        }
    finally:
        if temp_dir.exists():
            shutil.rmtree(temp_dir, ignore_errors=True)
        if final_dir is not None and not published:
            shutil.rmtree(final_dir,ignore_errors=True)
