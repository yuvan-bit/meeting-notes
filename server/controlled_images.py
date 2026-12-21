"""Private, decoded image assets; unrelated to published result-file paths."""
from __future__ import annotations

import io
import os
from pathlib import Path
import re
import sqlite3
import warnings
import time
from datetime import timedelta

from fastapi import APIRouter, Depends, HTTPException, Query
from fastapi.responses import FileResponse
from PIL import Image, ImageOps, UnidentifiedImageError

from .config import Settings
from .db import connect
from .deps import get_db, get_settings, require_device
from .utils import iso, new_id, utcnow

MAX_IMAGE_BYTES = 8 * 1024 * 1024
MAX_IMAGE_PIXELS = 20_000_000
router = APIRouter(tags=["private-images"])


def init_controlled_images(db_path: Path) -> None:
    db = connect(db_path)
    try:
        with db:
            db.execute("""CREATE TABLE IF NOT EXISTS controlled_images (
                id TEXT PRIMARY KEY, user_id TEXT NOT NULL, purpose TEXT NOT NULL,
                width INTEGER NOT NULL, height INTEGER NOT NULL, size_bytes INTEGER NOT NULL,
                created_at TEXT NOT NULL, deleted_at TEXT
            )""")
            db.execute("CREATE INDEX IF NOT EXISTS controlled_images_owner ON controlled_images(user_id,purpose)")
    finally:
        db.close()


def image_path(settings: Settings, row: sqlite3.Row | dict, thumbnail: bool = False) -> Path:
    image_id = row["id"]
    if not re.fullmatch(r"img_[a-zA-Z0-9_-]{8,80}", image_id):
        raise HTTPException(404, "图片不存在")
    return settings.data_dir / "private-images" / image_id / ("thumbnail.jpg" if thumbnail else "image.jpg")


def get_image(db: sqlite3.Connection, user_id: str, image_id: str, purpose: str | None = None):
    row = db.execute(
        "SELECT * FROM controlled_images WHERE id=? AND user_id=? AND deleted_at IS NULL",
        (image_id, user_id),
    ).fetchone()
    if row is None or (purpose is not None and row["purpose"] != purpose):
        raise HTTPException(404, "图片不存在")
    return row


def serialize_image(row: sqlite3.Row | dict) -> dict:
    return {
        "image_id": row["id"], "purpose": row["purpose"],
        "width": row["width"], "height": row["height"], "size_bytes": row["size_bytes"],
        "url": f"/api/v1/images/{row['id']}",
        "thumbnail_url": f"/api/v1/images/{row['id']}?thumbnail=true",
    }


def cleanup_images(settings: Settings) -> dict:
    """Collect only detached assets after a 24h grace period; never notes.

    Upload and reference publication are separate short transactions. The
    grace period protects in-flight uploads; current profile/photo references
    are rechecked under the SQLite write lock before any file is removed.
    """
    db = connect(settings.db_path)
    removed = 0
    cutoff = iso(utcnow() - timedelta(hours=24))
    try:
        tables = {row[0] for row in db.execute("SELECT name FROM sqlite_master WHERE type='table'")}
        if not {"controlled_images", "note_photo_links", "user_profiles"} <= tables:
            return {"images_purged": 0}
        if "avatar_asset_id" not in {row[1] for row in db.execute("PRAGMA table_info(user_profiles)")}:
            return {"images_purged": 0}
        candidates = db.execute("SELECT * FROM controlled_images WHERE COALESCE(deleted_at,created_at) < ?", (cutoff,)).fetchall()
        for row in candidates:
            with db:
                db.execute("BEGIN IMMEDIATE")
                referenced = db.execute(
                    "SELECT 1 FROM note_photo_links WHERE image_id=? AND user_id=? AND deleted_at IS NULL UNION ALL "
                    "SELECT 1 FROM user_profiles WHERE avatar_asset_id=? AND user_id=? LIMIT 1",
                    (row["id"], row["user_id"], row["id"], row["user_id"]),
                ).fetchone()
                if referenced:
                    continue
                db.execute("UPDATE controlled_images SET deleted_at=COALESCE(deleted_at,?) WHERE id=? AND user_id=?",
                           (iso(), row["id"], row["user_id"]))
            # Tombstone remains as a durable denial/idempotency record. A file
            # deletion failure is retried by the next housekeeping pass.
            target = image_path(settings, row)
            if target.is_file() or image_path(settings, row, True).is_file():
                try:
                    target.unlink(missing_ok=True)
                    image_path(settings, row, True).unlink(missing_ok=True)
                    target.parent.rmdir()
                    removed += 1
                except OSError:
                    pass
        # A process can die after files have been fsynced but before the asset
        # row is committed. Recover only our two fixed filenames in old, plain
        # directories; never follow links or recurse into unknown content.
        root = settings.data_dir / "private-images"
        if root.is_dir():
            for folder in root.iterdir():
                if (folder.is_symlink() or not folder.is_dir() or
                        not re.fullmatch(r"img_[a-zA-Z0-9_-]{8,80}", folder.name)):
                    continue
                try:
                    if folder.stat().st_mtime > time.time() - 24 * 3600:
                        continue
                    with db:
                        db.execute("BEGIN IMMEDIATE")
                        if db.execute("SELECT 1 FROM controlled_images WHERE id=?", (folder.name,)).fetchone():
                            continue
                        files = list(folder.iterdir())
                        if any(p.is_symlink() or not p.is_file() or p.name not in {"image.jpg", "thumbnail.jpg"} for p in files):
                            continue
                        for path in files:
                            path.unlink(missing_ok=True)
                        folder.rmdir()
                        removed += 1
                except OSError:
                    pass
        return {"images_purged": removed}
    finally:
        db.close()


def store_image(db: sqlite3.Connection, settings: Settings, user_id: str, purpose: str, raw: bytes) -> dict:
    if purpose not in {"avatar", "note_photo"}:
        raise ValueError("invalid_image_purpose")
    if not raw or len(raw) > MAX_IMAGE_BYTES:
        raise HTTPException(413, "图片须为 8 MiB 以内的 JPEG、PNG 或 WebP")
    try:
        with warnings.catch_warnings():
            warnings.simplefilter("error", Image.DecompressionBombWarning)
            with Image.open(io.BytesIO(raw)) as source:
                if source.format not in {"JPEG", "PNG", "WEBP"} or getattr(source, "n_frames", 1) != 1:
                    raise ValueError("unsupported_image")
                if source.width * source.height > MAX_IMAGE_PIXELS or min(source.size) < 1:
                    raise ValueError("image_dimensions")
                source.load()
                image = ImageOps.exif_transpose(source).convert("RGB")
                image.thumbnail((2560, 2560))
                normal = io.BytesIO()
                image.save(normal, "JPEG", quality=88, optimize=True)
                thumbnail = image.copy()
                thumbnail.thumbnail((480, 480))
                small = io.BytesIO()
                thumbnail.save(small, "JPEG", quality=82, optimize=True)
    except (UnidentifiedImageError, OSError, ValueError, Image.DecompressionBombError, Image.DecompressionBombWarning):
        raise HTTPException(422, "图片无法解码、尺寸过大或格式不支持") from None
    image_id = new_id("img")
    row = {"id": image_id, "user_id": user_id, "purpose": purpose,
           "width": image.width, "height": image.height,
           "size_bytes": len(normal.getvalue()), "created_at": iso()}
    target = image_path(settings, row)
    target.parent.mkdir(parents=True, exist_ok=False)
    try:
        for path, content in [(target, normal.getvalue()), (image_path(settings, row, True), small.getvalue())]:
            with path.open("xb") as stream:
                stream.write(content)
                stream.flush()
                os.fsync(stream.fileno())
        from .uploads import sync_directory
        sync_directory(target.parent)
        sync_directory(target.parent.parent)
        with db:
            db.execute(
                "INSERT INTO controlled_images(id,user_id,purpose,width,height,size_bytes,created_at) VALUES(?,?,?,?,?,?,?)",
                tuple(row[key] for key in ("id", "user_id", "purpose", "width", "height", "size_bytes", "created_at")),
            )
    except BaseException:
        # A failed commit can be ambiguous. Keep files whenever ownership cannot
        # be rechecked; orphan collection must never remove a published image.
        try:
            published = db.execute("SELECT 1 FROM controlled_images WHERE id=?", (image_id,)).fetchone()
        except sqlite3.Error:
            published = True
        if not published:
            for path in (target, image_path(settings, row, True)):
                path.unlink(missing_ok=True)
            target.parent.rmdir()
        raise
    return serialize_image(row)


@router.get("/images/{image_id}")
def download_image(
    image_id: str, thumbnail: bool = Query(False),
    device: dict = Depends(require_device), db: sqlite3.Connection = Depends(get_db),
    settings: Settings = Depends(get_settings),
):
    row = get_image(db, device["user_id"], image_id)
    path = image_path(settings, row, thumbnail)
    if not path.is_file():
        raise HTTPException(404, "图片暂不可用")
    return FileResponse(path, media_type="image/jpeg", headers={
        "Cache-Control": "private, no-store", "X-Content-Type-Options": "nosniff",
    })
