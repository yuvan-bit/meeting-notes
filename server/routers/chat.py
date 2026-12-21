from __future__ import annotations

import json
import sqlite3
from datetime import timedelta

from fastapi import APIRouter, Depends, HTTPException, Query

from ..chat_common import (
    canonical_time,
    find_duplicate_message,
    merge_duplicate_message,
    normalize_text,
    normalized_key,
    optional_time,
    serialize_source,
    text_hash,
    todo_dedupe_key,
    truncate_text,
    upsert_source,
)
from ..config import Settings
from ..deps import get_db, get_settings, require_phone
from ..schemas import (
    ChatBatchCreate,
    ChatSourceIn,
    ChatSourcePatch,
    PurgeRequest,
)
from ..utils import iso, new_id, utcnow

router = APIRouter(tags=["chat"])


def _ensure_enabled(settings: Settings) -> None:
    if not settings.chat_enabled:
        raise HTTPException(status_code=404, detail="聊天待办功能未启用")


@router.get("/chat/sources")
def list_sources(
    enabled_only: bool = Query(default=False),
    device: dict = Depends(require_phone),
    db: sqlite3.Connection = Depends(get_db),
    settings: Settings = Depends(get_settings),
):
    _ensure_enabled(settings)
    sql = "SELECT * FROM chat_sources WHERE user_id=?"
    params: list[object] = [device["user_id"]]
    if enabled_only:
        sql += " AND enabled=1"
    sql += " ORDER BY updated_at DESC, id"
    rows = db.execute(sql, params).fetchall()
    return {"items": [serialize_source(row) for row in rows]}


@router.post("/chat/sources", status_code=201)
def create_source(
    payload: ChatSourceIn,
    device: dict = Depends(require_phone),
    db: sqlite3.Connection = Depends(get_db),
    settings: Settings = Depends(get_settings),
):
    _ensure_enabled(settings)
    key = normalized_key(payload.title)
    existing = db.execute(
        "SELECT id FROM chat_sources WHERE user_id=? AND provider=? AND app=? AND normalized_title=?",
        (device["user_id"], payload.provider, payload.app, key),
    ).fetchone()
    if existing is None:
        count = db.execute("SELECT COUNT(*) AS n FROM chat_sources WHERE user_id=?",
                           (device["user_id"],)).fetchone()["n"]
        if count >= 100:
            raise HTTPException(status_code=400, detail="来源数量已达到上限")
    with db:
        row = upsert_source(
            db,
            app=payload.app,
            title=payload.title,
            aliases=payload.aliases,
            provider=payload.provider,
            external_id=payload.external_id,
            enabled=payload.enabled,
            user_id=device["user_id"],
        )
    return serialize_source(row)


@router.patch("/chat/sources/{source_id}")
def update_source(
    source_id: str,
    payload: ChatSourcePatch,
    device: dict = Depends(require_phone),
    db: sqlite3.Connection = Depends(get_db),
    settings: Settings = Depends(get_settings),
):
    _ensure_enabled(settings)
    row = db.execute("SELECT * FROM chat_sources WHERE id=? AND user_id=?",
                     (source_id, device["user_id"])).fetchone()
    if row is None:
        raise HTTPException(status_code=404, detail="来源不存在")

    updates: dict[str, object] = {}
    if payload.title is not None:
        title = normalize_text(payload.title)
        key = normalized_key(title)
        conflict = db.execute(
            "SELECT id FROM chat_sources WHERE user_id=? AND provider=? AND app=? AND normalized_title=? "
            "AND id<>?",
            (device["user_id"], row["provider"], row["app"], key, source_id),
        ).fetchone()
        if conflict is not None:
            raise HTTPException(status_code=409, detail="同名来源已存在")
        updates["title"] = title
        updates["normalized_title"] = key
    if payload.aliases is not None:
        updates["aliases_json"] = json.dumps(payload.aliases, ensure_ascii=False)
    if payload.enabled is not None:
        updates["enabled"] = 1 if payload.enabled else 0
    if not updates:
        raise HTTPException(status_code=400, detail="没有需要更新的字段")
    updates["updated_at"] = iso()
    assignments = ", ".join(f"{name}=?" for name in updates)
    with db:
        db.execute(
            f"UPDATE chat_sources SET {assignments} WHERE id=? AND user_id=?",
            (*updates.values(), source_id, device["user_id"]),
        )
    return serialize_source(
        db.execute("SELECT * FROM chat_sources WHERE id=?", (source_id,)).fetchone()
    )


@router.delete("/chat/sources/{source_id}")
def delete_source(
    source_id: str,
    device: dict = Depends(require_phone),
    db: sqlite3.Connection = Depends(get_db),
    settings: Settings = Depends(get_settings),
):
    _ensure_enabled(settings)
    row = db.execute("SELECT * FROM chat_sources WHERE id=? AND user_id=?",
                     (source_id, device["user_id"])).fetchone()
    if row is None:
        raise HTTPException(status_code=404, detail="来源不存在")
    messages = db.execute(
        "SELECT COUNT(*) AS n FROM chat_messages WHERE source_id=?", (source_id,)
    ).fetchone()["n"]
    todos = db.execute(
        "SELECT COUNT(*) AS n FROM todos WHERE source_id=?", (source_id,)
    ).fetchone()["n"]
    if messages or todos:
        with db:
            db.execute(
                "UPDATE chat_sources SET enabled=0, updated_at=? WHERE id=? AND user_id=?",
                (iso(), source_id, device["user_id"]),
            )
        return {"id": source_id, "deleted": False, "disabled": True}
    with db:
        db.execute("DELETE FROM chat_sources WHERE id=? AND user_id=?",
                   (source_id, device["user_id"]))
    return {"id": source_id, "deleted": True, "disabled": False}


@router.post("/chat/batches", status_code=201)
def upload_batch(
    payload: ChatBatchCreate,
    device: dict = Depends(require_phone),
    db: sqlite3.Connection = Depends(get_db),
    settings: Settings = Depends(get_settings),
):
    _ensure_enabled(settings)
    if len(payload.messages) > settings.chat_batch_max_messages:
        raise HTTPException(status_code=400, detail="消息数量超过上限")
    size = len(payload.model_dump_json().encode("utf-8"))
    if size > settings.chat_batch_max_bytes:
        raise HTTPException(status_code=413, detail="批次超过大小上限")

    # Serialize the lookup and insert, including simultaneous retries after a timeout.
    db.execute("BEGIN IMMEDIATE")
    existing = db.execute(
        "SELECT * FROM chat_batches WHERE device_id=? AND user_id=? AND client_batch_id=?",
        (device["id"], device["user_id"], payload.client_batch_id),
    ).fetchone()
    if existing is not None:
        return {
            "batch_id": existing["id"],
            "status": existing["status"],
            "duplicate": True,
        }

    cutoff = iso(utcnow() - timedelta(hours=1))
    recent = db.execute(
        "SELECT COUNT(*) AS n FROM chat_batches WHERE device_id=? AND created_at>?",
        (device["id"], cutoff),
    ).fetchone()["n"]
    if recent >= settings.chat_rate_limit_per_hour:
        raise HTTPException(status_code=429, detail="上传过于频繁，请稍后再试")

    now = iso()
    batch_id = new_id("cb")
    try:
        captured_from = optional_time(payload.captured_from)
        captured_to = optional_time(payload.captured_to)
        for item in payload.messages:
            canonical_time(item.captured_at)
            optional_time(item.posted_at)
    except ValueError as exc:
        raise HTTPException(status_code=400, detail="批次时间格式无效") from exc
    inserted = 0
    char_count = 0
    attached = 0

    with db:
        db.execute(
            "INSERT INTO chat_batches(id, device_id, client_batch_id, provider, status, "
            "captured_from, captured_to, created_at, user_id) VALUES (?, ?, ?, ?, 'queued', ?, ?, ?, ?)",
            (
                batch_id,
                device["id"],
                payload.client_batch_id,
                payload.provider,
                captured_from,
                captured_to,
                now,
                device["user_id"],
            ),
        )
        for item in payload.messages:
            source = upsert_source(
                db,
                app=item.source.app,
                title=item.source.title,
                aliases=item.source.aliases,
                provider=payload.provider,
                user_id=device["user_id"],
            )
            captured_at = canonical_time(item.captured_at)
            posted_at = optional_time(item.posted_at)
            posted_source = item.posted_at_source
            if posted_at is None:
                posted_at = captured_at
                posted_source = "approx"
            text, truncated = truncate_text(
                item.text, settings.chat_message_max_chars
            )
            duplicate = find_duplicate_message(
                db,
                device_id=device["id"],
                source_id=source["id"],
                client_msg_id=item.client_msg_id,
                sender=item.sender,
                text=text,
                posted_at=posted_at,
            )
            if duplicate is not None:
                merge_duplicate_message(
                    db,
                    duplicate,
                    fidelity=item.fidelity,
                    possibly_truncated=item.possibly_truncated or truncated,
                )
                continue
            if item.client_msg_id:
                # An offline phone may have synced its local task before the chat batch.
                pending = db.execute(
                    "SELECT t.id, t.title FROM todo_message_refs r JOIN todos t ON t.id=r.todo_id "
                    "WHERE r.device_id=? AND r.client_msg_id=? AND t.user_id=? AND r.user_id=? "
                    "AND t.source_id IS NULL "
                    "AND t.deleted_at IS NULL",
                    (device["id"], item.client_msg_id, device["user_id"], device["user_id"]),
                ).fetchall()
                for task in pending:
                    db.execute(
                        "UPDATE todos SET source_id=?, dedupe_key=?, updated_at=? WHERE id=?",
                        (source["id"], todo_dedupe_key(source["id"], task["title"]),
                         iso(), task["id"]),
                    )
                    attached += 1
            inserted += 1
            char_count += len(text)
            db.execute(
                "INSERT INTO chat_messages(id, batch_id, source_id, device_id, app, "
                "conversation_title, sender, text, posted_at, posted_at_source, "
                "captured_at, client_msg_id, content_hash, capture_method, fidelity, "
                "possibly_truncated, created_at, user_id) "
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                (
                    new_id("msg"),
                    batch_id,
                    source["id"],
                    device["id"],
                    item.source.app,
                    source["title"],
                    item.sender,
                    text,
                    posted_at,
                    posted_source,
                    captured_at,
                    item.client_msg_id,
                    text_hash(text),
                    item.capture_method,
                    item.fidelity,
                    int(bool(item.possibly_truncated or truncated)),
                    now,
                    device["user_id"],
                ),
            )

        if inserted == 0:
            db.execute(
                "UPDATE chat_batches SET status='done', message_count=0, char_count=0, "
                "finished_at=? WHERE id=?",
                (now, batch_id),
            )
        else:
            db.execute(
                "UPDATE chat_batches SET message_count=?, char_count=? WHERE id=?",
                (inserted, char_count, batch_id),
            )

    if inserted:
        from .. import notify

        notify.bump("inbox")
        if attached:
            notify.bump("todos")
    return {
        "batch_id": batch_id,
        "status": "queued" if inserted else "done",
        "duplicate": False,
        "deduplicated": inserted == 0,
    }


@router.get("/chat/batches/{batch_id}")
def batch_status(
    batch_id: str,
    device: dict = Depends(require_phone),
    db: sqlite3.Connection = Depends(get_db),
    settings: Settings = Depends(get_settings),
):
    _ensure_enabled(settings)
    row = db.execute(
        "SELECT * FROM chat_batches WHERE id=? AND device_id=? AND user_id=?",
        (batch_id, device["id"], device["user_id"]),
    ).fetchone()
    if row is None:
        raise HTTPException(status_code=404, detail="批次不存在")
    return {
        "batch_id": row["id"],
        "status": row["status"],
        "error": row["error"],
        "todos_created": row["todos_created"],
        "message_count": row["message_count"],
        "created_at": row["created_at"],
        "finished_at": row["finished_at"],
    }


@router.post("/chat/purge")
def purge_chat_data(
    payload: PurgeRequest,
    device: dict = Depends(require_phone),
    db: sqlite3.Connection = Depends(get_db),
    settings: Settings = Depends(get_settings),
):
    _ensure_enabled(settings)
    if not payload.confirm:
        raise HTTPException(status_code=400, detail="需要确认后才能清除")
    batch_ids = [
        row["id"]
        for row in db.execute(
            "SELECT id FROM chat_batches WHERE device_id=? AND user_id=?",
            (device["id"], device["user_id"])
        ).fetchall()
    ]
    source_ids = {
        row["source_id"]
        for row in db.execute(
            "SELECT DISTINCT source_id FROM chat_messages WHERE device_id=? AND user_id=?",
            (device["id"], device["user_id"]),
        ).fetchall()
    }
    messages_deleted = 0
    batches_deleted = 0
    sources_deleted = 0
    with db:
        messages_deleted = db.execute(
            "DELETE FROM chat_messages WHERE device_id=? AND user_id=?",
            (device["id"], device["user_id"])
        ).rowcount
        if batch_ids:
            placeholders = ",".join("?" for _ in batch_ids)
            db.execute(
                f"UPDATE todos SET batch_id=NULL WHERE user_id=? AND batch_id IN ({placeholders})",
                (device["user_id"], *batch_ids),
            )
            batches_deleted = db.execute(
                f"DELETE FROM chat_batches WHERE user_id=? AND id IN ({placeholders})",
                (device["user_id"], *batch_ids)
            ).rowcount
        for source_id in source_ids:
            remaining = db.execute(
                "SELECT COUNT(*) AS n FROM chat_messages WHERE source_id=?", (source_id,)
            ).fetchone()["n"]
            used = db.execute(
                "SELECT COUNT(*) AS n FROM todos WHERE source_id=?", (source_id,)
            ).fetchone()["n"]
            if remaining == 0 and used == 0:
                sources_deleted += db.execute(
                    "DELETE FROM chat_sources WHERE id=? AND user_id=?",
                    (source_id, device["user_id"])
                ).rowcount
    return {
        "messages_deleted": messages_deleted,
        "batches_deleted": batches_deleted,
        "sources_deleted": sources_deleted,
    }
