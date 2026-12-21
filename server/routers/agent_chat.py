from __future__ import annotations

import sqlite3
from datetime import timedelta

from fastapi import APIRouter, Depends, HTTPException, Query, Request, Response

from ..chat_common import (
    ensure_device_settings,
    serialize_message,
)
from ..config import Settings
from ..deps import get_db, get_settings, require_pc
from ..schemas import AgentHealthIn, ChatResultIn, FailRequest
from ..todo_actions import apply_chat_actions
from ..utils import iso, parse_iso, utcnow

router = APIRouter(tags=["agent-chat"])

MAX_RESULT_BYTES = 256 * 1024


def _reap_expired(db: sqlite3.Connection, settings: Settings, now: str, user_id: str) -> None:
    db.execute(
        "UPDATE chat_batches SET status='queued', lease_owner=NULL, "
        "lease_expires_at=NULL, error='租约过期' "
        "WHERE user_id=? AND status='processing' AND lease_expires_at < ? AND attempts < ?",
        (user_id, now, settings.chat_max_attempts),
    )
    db.execute(
        "UPDATE chat_batches SET status='failed', lease_owner=NULL, "
        "lease_expires_at=NULL, error='租约过期', finished_at=? "
        "WHERE user_id=? AND status='processing' AND lease_expires_at < ? AND attempts >= ?",
        (now, user_id, now, settings.chat_max_attempts),
    )


def _batch_sources(
    db: sqlite3.Connection, batch_id: str, user_id: str
) -> tuple[list[sqlite3.Row], list[sqlite3.Row], dict[str, str]]:
    messages = db.execute(
        "SELECT * FROM chat_messages WHERE batch_id=? AND user_id=? ORDER BY rowid",
        (batch_id, user_id)
    ).fetchall()
    source_ids = list(dict.fromkeys(row["source_id"] for row in messages))
    sources = []
    if source_ids:
        placeholders = ",".join("?" for _ in source_ids)
        sources = db.execute(
            f"SELECT * FROM chat_sources WHERE user_id=? AND id IN ({placeholders})",
            (user_id, *source_ids)
        ).fetchall()
    return messages, sources, {row["id"]: row["source_id"] for row in messages}


@router.get("/agent/chat/review")
def review_chat(
    response: Response,
    hours: int = Query(default=6, ge=1, le=24),
    device: dict = Depends(require_pc),
    db: sqlite3.Connection = Depends(get_db),
    settings: Settings = Depends(get_settings),
):
    """Read an explicit review window without taking leases or changing any task."""
    response.headers["Cache-Control"] = "no-store"
    if not settings.chat_enabled:
        raise HTTPException(status_code=403, detail="聊天功能已关闭")
    now = utcnow()
    start = iso(now - timedelta(hours=min(hours, settings.chat_raw_retention_hours)))
    rows = db.execute(
        "SELECT s.app, s.title, m.sender, m.text, m.posted_at, m.posted_at_source, "
        "m.captured_at, m.possibly_truncated FROM chat_messages m "
        "JOIN chat_sources s ON s.id=m.source_id AND s.user_id=m.user_id AND s.enabled=1 "
        "JOIN devices d ON d.id=m.device_id AND d.user_id=m.user_id AND d.revoked=0 AND d.role='phone' "
        "JOIN chat_batches b ON b.id=m.batch_id AND b.user_id=m.user_id AND b.status!='expired' "
        "WHERE m.user_id=? AND m.captured_at BETWEEN ? AND ? "
        "ORDER BY m.captured_at DESC, m.rowid DESC LIMIT 201",
        (device["user_id"], start, iso(now)),
    ).fetchall()
    return {"messages": [dict(r) for r in reversed(rows[:200])], "limited": len(rows) > 200}


@router.get("/agent/chat/batches/next")
def next_chat_batch(
    device: dict = Depends(require_pc),
    db: sqlite3.Connection = Depends(get_db),
    settings: Settings = Depends(get_settings),
):
    if not settings.chat_enabled:
        return Response(status_code=204)
    now = iso()
    db.execute("BEGIN IMMEDIATE")
    try:
        _reap_expired(db, settings, now, device["user_id"])
        row = db.execute(
            "SELECT * FROM chat_batches WHERE user_id=? AND status='queued' AND attempts < ? "
            "ORDER BY created_at, id LIMIT 1",
            (device["user_id"], settings.chat_max_attempts),
        ).fetchone()
        if row is None:
            db.commit()
            return Response(status_code=204)
        lease_expires = iso(
            utcnow() + timedelta(seconds=settings.chat_batch_lease_seconds)
        )
        updated = db.execute(
            "UPDATE chat_batches SET status='processing', lease_owner=?, "
            "lease_expires_at=?, attempts=attempts+1, started_at=COALESCE(started_at, ?), "
            "error=NULL WHERE id=? AND user_id=? AND status='queued' AND attempts < ?",
            (
                device["id"],
                lease_expires,
                now,
                row["id"],
                device["user_id"],
                settings.chat_max_attempts,
            ),
        )
        if updated.rowcount != 1:
            db.rollback()
            return Response(status_code=204)
        db.commit()
    except Exception:
        db.rollback()
        raise

    messages, sources, _ = _batch_sources(db, row["id"], device["user_id"])
    source_ids = [source["id"] for source in sources]
    source = sources[0] if sources else None

    context: list[dict] = []
    open_todos: list[dict] = []
    if source_ids:
        placeholders = ",".join("?" for _ in source_ids)
        cutoff = iso(utcnow() - timedelta(hours=24))
        context_rows = db.execute(
            f"SELECT * FROM chat_messages WHERE user_id=? AND source_id IN ({placeholders}) "
            "AND batch_id<>? AND captured_at>=? ORDER BY captured_at DESC LIMIT 20",
            (device["user_id"], *source_ids, row["id"], cutoff),
        ).fetchall()
        context = [
            {
                "sender": item["sender"],
                "text": item["text"],
                "posted_at": item["posted_at"],
            }
            for item in reversed(context_rows)
        ]
        todo_rows = db.execute(
            "SELECT t.*, s.title AS source_title, s.app AS source_app FROM todos t "
            "LEFT JOIN chat_sources s ON s.id=t.source_id AND s.user_id=t.user_id "
            f"WHERE t.user_id=? AND t.source_id IN ({placeholders}) "
            "AND t.status IN ('suggested','open') AND t.deleted_at IS NULL "
            "AND t.created_at>=? ORDER BY t.updated_at DESC LIMIT 20",
            (device["user_id"], *source_ids, iso(utcnow() - timedelta(days=7))),
        ).fetchall()
        open_todos = [
            {
                "id": item["id"],
                "title": item["title"],
                "status": item["status"],
                "due_at": item["due_at"],
                "due_date": item["due_date"],
                "due_text": item["due_text"],
            }
            for item in todo_rows
        ]

    return {
        "batch_id": row["id"],
        "source": (
            {"id": source["id"], "app": source["app"], "title": source["title"]}
            if source is not None
            else None
        ),
        "messages": [serialize_message(item) for item in messages],
        "context": context,
        "open_todos": open_todos,
        "lease_expires_at": lease_expires,
    }


@router.post("/agent/chat/batches/{batch_id}/heartbeat")
def heartbeat(
    batch_id: str,
    device: dict = Depends(require_pc),
    db: sqlite3.Connection = Depends(get_db),
    settings: Settings = Depends(get_settings),
):
    now = iso()
    expires = iso(
        utcnow() + timedelta(seconds=settings.chat_batch_lease_seconds)
    )
    with db:
        changed = db.execute(
            "UPDATE chat_batches SET lease_expires_at=? WHERE id=? AND status='processing' "
            "AND user_id=? AND lease_owner=? AND lease_expires_at > ?",
            (expires, batch_id, device["user_id"], device["id"], now),
        )
    if changed.rowcount != 1:
        raise HTTPException(status_code=409, detail="批次租约已失效")
    return {"batch_id": batch_id, "lease_expires_at": expires}


@router.post("/agent/chat/batches/{batch_id}/result")
def submit_result(
    batch_id: str,
    request: Request,
    payload: ChatResultIn,
    device: dict = Depends(require_pc),
    db: sqlite3.Connection = Depends(get_db),
    settings: Settings = Depends(get_settings),
):
    declared = request.headers.get("content-length")
    if declared and declared.isdigit() and int(declared) > MAX_RESULT_BYTES:
        raise HTTPException(status_code=413, detail="结果超过大小上限")
    if len(payload.model_dump_json().encode("utf-8")) > MAX_RESULT_BYTES:
        raise HTTPException(status_code=413, detail="结果超过大小上限")

    # Serialize lease validation and result application with phone task writes.
    db.execute("BEGIN IMMEDIATE")
    batch = db.execute("SELECT * FROM chat_batches WHERE id=? AND user_id=?",
                       (batch_id, device["user_id"])).fetchone()
    if batch is None:
        raise HTTPException(status_code=404, detail="批次不存在")
    if batch["status"] == "done":
        return {
            "batch_id": batch_id,
            "status": "done",
            "todos_created": batch["todos_created"],
            "duplicate": True,
            "warnings": [],
        }
    if batch["status"] != "processing" or batch["lease_owner"] != device["id"]:
        raise HTTPException(status_code=409, detail="批次租约不属于当前设备")
    if not batch["lease_expires_at"] or parse_iso(batch["lease_expires_at"]) <= utcnow():
        raise HTTPException(status_code=409, detail="批次租约已过期")

    messages, sources, message_sources = _batch_sources(db, batch_id, device["user_id"])
    dominant = sources[0]["id"] if sources else None
    allowed_sources = {source["id"] for source in sources}
    now = iso()
    with db:
        created, changed, warnings = apply_chat_actions(
            db,
            settings,
            user_id=device["user_id"],
            batch_id=batch_id,
            device_id=device["id"],
            dominant_source_id=dominant,
            message_sources=message_sources,
            messages=messages,
            actions=payload.actions,
            allowed_source_ids=allowed_sources,
        )
        db.execute(
            "UPDATE chat_batches SET status='done', todos_created=?, finished_at=?, "
            "lease_owner=NULL, lease_expires_at=NULL, error=NULL WHERE id=? AND user_id=?",
            (created, now, batch_id, device["user_id"]),
        )
    if changed:
        from .. import notify

        notify.bump("todos")
    return {
        "batch_id": batch_id,
        "status": "done",
        "todos_created": created,
        "duplicate": False,
        "warnings": [*payload.warnings, *warnings],
    }


@router.post("/agent/chat/batches/{batch_id}/fail")
def fail_batch(
    batch_id: str,
    payload: FailRequest,
    device: dict = Depends(require_pc),
    db: sqlite3.Connection = Depends(get_db),
    settings: Settings = Depends(get_settings),
):
    # Keep lease validation and state transition atomic against another claimant.
    db.execute("BEGIN IMMEDIATE")
    batch = db.execute("SELECT * FROM chat_batches WHERE id=? AND user_id=?",
                       (batch_id, device["user_id"])).fetchone()
    if batch is None:
        raise HTTPException(status_code=404, detail="批次不存在")
    if batch["status"] == "done":
        return {"batch_id": batch_id, "status": "done"}
    if batch["status"] != "processing" or batch["lease_owner"] != device["id"]:
        raise HTTPException(status_code=409, detail="批次租约不属于当前设备")
    if not batch["lease_expires_at"] or parse_iso(batch["lease_expires_at"]) <= utcnow():
        raise HTTPException(status_code=409, detail="批次租约已过期")
    failed = batch["attempts"] >= settings.chat_max_attempts
    now = iso()
    with db:
        if failed:
            db.execute(
                "UPDATE chat_batches SET status='failed', lease_owner=NULL, "
                "lease_expires_at=NULL, error=?, finished_at=? WHERE id=? AND user_id=?",
                (payload.error[:2000], now, batch_id, device["user_id"]),
            )
        else:
            db.execute(
                "UPDATE chat_batches SET status='queued', lease_owner=NULL, "
                "lease_expires_at=NULL, error=? WHERE id=? AND user_id=?",
                (payload.error[:2000], batch_id, device["user_id"]),
            )
    return {
        "batch_id": batch_id,
        "status": "failed" if failed else "queued",
    }


@router.get("/agent/chat/notifications")
async def chat_notifications(
    since: int = Query(default=0, ge=0),
    wait: int = Query(default=30, ge=0, le=30),
    device: dict = Depends(require_pc),
    settings: Settings = Depends(get_settings),
):
    from .. import sync_events

    return await sync_events.poll(settings.db_path, device["user_id"], "inbox", since, float(wait))


@router.post("/agent/health")
def agent_health(
    payload: AgentHealthIn,
    device: dict = Depends(require_pc),
    db: sqlite3.Connection = Depends(get_db),
    settings: Settings = Depends(get_settings),
):
    ensure_device_settings(db, device)
    now = iso()
    queue_depth = db.execute(
        "SELECT COUNT(*) AS n FROM chat_batches WHERE user_id=? AND status='queued'",
        (device["user_id"],)
    ).fetchone()["n"]
    with db:
        db.execute(
            "INSERT INTO device_health(device_id, last_seen_at, pc_online, ollama_ok, "
            "model, queue_depth, note, user_id) VALUES (?, ?, 1, ?, ?, ?, ?, ?) "
            "ON CONFLICT(device_id) DO UPDATE SET last_seen_at=excluded.last_seen_at, "
            "pc_online=1, ollama_ok=excluded.ollama_ok, model=excluded.model, "
            "queue_depth=excluded.queue_depth, note=excluded.note",
            (
                device["id"],
                now,
                None if payload.ollama_ok is None else int(bool(payload.ollama_ok)),
                payload.model,
                queue_depth,
                payload.note,
                device["user_id"],
            ),
        )
    return {"ok": True, "server_time": now}
