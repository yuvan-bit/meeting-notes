from __future__ import annotations

import hashlib
import json
import sqlite3
import unicodedata
from datetime import datetime, timedelta
from difflib import SequenceMatcher

from .config import Settings
from .utils import iso, new_id, parse_iso, utcnow

FIDELITY_RANK = {"low": 0, "medium": 1, "high": 2}


def normalize_text(value: str) -> str:
    return " ".join(unicodedata.normalize("NFKC", value or "").split())


def normalized_key(value: str) -> str:
    return normalize_text(value).casefold()


def text_hash(value: str) -> str:
    return hashlib.sha256(normalized_key(value).encode("utf-8")).hexdigest()


def truncate_text(value: str, limit: int) -> tuple[str, bool]:
    value = value or ""
    if len(value) <= limit:
        return value, False
    return value[:limit], True


def canonical_time(value: str | None, default: datetime | None = None) -> str:
    if value is None or not str(value).strip():
        return iso(default or utcnow())
    return iso(parse_iso(str(value)))


def optional_time(value: str | None) -> str | None:
    if value is None or not str(value).strip():
        return None
    return iso(parse_iso(str(value)))


def similarity(left: str, right: str) -> float:
    left_key = normalized_key(left)
    right_key = normalized_key(right)
    if not left_key or not right_key:
        return 0.0
    if left_key == right_key:
        return 1.0
    return SequenceMatcher(None, left_key, right_key).ratio()


def serialize_source(row: sqlite3.Row) -> dict:
    return {
        "id": row["id"],
        "provider": row["provider"],
        "app": row["app"],
        "external_id": row["external_id"],
        "title": row["title"],
        "aliases": json.loads(row["aliases_json"] or "[]"),
        "enabled": bool(row["enabled"]),
        "created_at": row["created_at"],
        "updated_at": row["updated_at"],
    }


def upsert_source(
    db: sqlite3.Connection,
    *,
    app: str,
    title: str,
    aliases: list[str] | None = None,
    provider: str = "android_notifications",
    external_id: str | None = None,
    enabled: bool | None = None,
) -> sqlite3.Row:
    title = normalize_text(title)
    key = normalized_key(title)
    now = iso()
    aliases = [normalize_text(item)[:200] for item in (aliases or []) if normalize_text(item)]
    row = db.execute(
        "SELECT * FROM chat_sources WHERE provider=? AND app=? AND normalized_title=?",
        (provider, app, key),
    ).fetchone()
    if row is None:
        source_id = new_id("sr")
        db.execute(
            "INSERT INTO chat_sources(id, provider, app, external_id, title, "
            "normalized_title, aliases_json, enabled, created_at, updated_at) "
            "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            (
                source_id,
                provider,
                app,
                external_id,
                title,
                key,
                json.dumps(aliases, ensure_ascii=False),
                1 if (enabled is None or enabled) else 0,
                now,
                now,
            ),
        )
        return db.execute("SELECT * FROM chat_sources WHERE id=?", (source_id,)).fetchone()

    merged = json.loads(row["aliases_json"] or "[]")
    for item in aliases:
        if item not in merged:
            merged.append(item)
    new_enabled = row["enabled"] if enabled is None else (1 if enabled else 0)
    db.execute(
        "UPDATE chat_sources SET external_id=COALESCE(?, external_id), "
        "aliases_json=?, enabled=?, updated_at=? WHERE id=?",
        (
            external_id,
            json.dumps(merged, ensure_ascii=False),
            new_enabled,
            now,
            row["id"],
        ),
    )
    return db.execute("SELECT * FROM chat_sources WHERE id=?", (row["id"],)).fetchone()


def find_duplicate_message(
    db: sqlite3.Connection,
    *,
    source_id: str,
    text: str,
    captured_at: str,
) -> sqlite3.Row | None:
    digest = text_hash(text)
    exact = db.execute(
        "SELECT * FROM chat_messages WHERE source_id=? AND content_hash=? "
        "ORDER BY captured_at DESC LIMIT 1",
        (source_id, digest),
    ).fetchone()
    if exact is not None:
        return exact

    anchor = parse_iso(captured_at)
    lower = iso(anchor - timedelta(minutes=5))
    upper = iso(anchor + timedelta(minutes=5))
    rows = db.execute(
        "SELECT * FROM chat_messages WHERE source_id=? AND captured_at BETWEEN ? AND ? "
        "ORDER BY captured_at DESC LIMIT 200",
        (source_id, lower, upper),
    ).fetchall()
    for row in rows:
        if similarity(text, row["text"]) >= 0.9:
            return row
    return None


def merge_duplicate_message(
    db: sqlite3.Connection,
    row: sqlite3.Row,
    *,
    text: str,
    sender: str | None,
    fidelity: str,
    possibly_truncated: bool,
) -> None:
    old_rank = FIDELITY_RANK.get(row["fidelity"], 0)
    new_rank = FIDELITY_RANK.get(fidelity, 0)
    use_new_text = new_rank > old_rank or (
        new_rank == old_rank and len(text) > len(row["text"])
    )
    now = iso()
    db.execute(
        "UPDATE chat_messages SET text=?, sender=COALESCE(?, sender), "
        "fidelity=?, possibly_truncated=?, created_at=? WHERE id=?",
        (
            text if use_new_text else row["text"],
            sender,
            fidelity if new_rank > old_rank else row["fidelity"],
            min(
                int(bool(possibly_truncated)),
                int(bool(row["possibly_truncated"])),
            ),
            now,
            row["id"],
        ),
    )


def serialize_message(row: sqlite3.Row) -> dict:
    return {
        "id": row["id"],
        "sender": row["sender"],
        "text": row["text"],
        "posted_at": row["posted_at"],
        "posted_at_source": row["posted_at_source"],
        "fidelity": row["fidelity"],
        "possibly_truncated": bool(row["possibly_truncated"]),
    }


def serialize_todo(row: sqlite3.Row) -> dict:
    keys = set(row.keys())
    return {
        "id": row["id"],
        "source_id": row["source_id"],
        "source_title": row["source_title"] if "source_title" in keys else None,
        "app": row["source_app"] if "source_app" in keys else None,
        "title": row["title"],
        "detail": row["detail"],
        "assignee": row["assignee"],
        "assignee_name": row["assignee_name"],
        "for_me": bool(row["for_me"]),
        "owner_confidence": row["owner_confidence"],
        "due_at": row["due_at"],
        "due_date": row["due_date"],
        "due_text": row["due_text"],
        "due_precision": row["due_precision"],
        "due_inferred": bool(row["due_inferred"]),
        "recurrence": row["recurrence"],
        "priority": row["priority"],
        "status": row["status"],
        "suggested_done": bool(row["suggested_done"]),
        "confidence": row["confidence"],
        "evidence": row["evidence"],
        "created_at": row["created_at"],
        "updated_at": row["updated_at"],
        "completed_at": row["completed_at"],
        "deleted_at": row["deleted_at"],
    }


def write_todo_event(
    db: sqlite3.Connection,
    *,
    todo_id: str,
    event_type: str,
    message: str = "",
    batch_id: str | None = None,
) -> None:
    db.execute(
        "INSERT INTO todo_events(id, todo_id, batch_id, type, message, created_at) "
        "VALUES (?, ?, ?, ?, ?, ?)",
        (new_id("evt"), todo_id, batch_id, event_type, (message or "")[:200], iso()),
    )


def todo_dedupe_key(source_id: str | None, title: str) -> str:
    return text_hash(f"{source_id or ''}|{normalized_key(title)}")


def ensure_device_settings(db: sqlite3.Connection, device: dict) -> sqlite3.Row:
    row = db.execute(
        "SELECT * FROM device_settings WHERE device_id=?", (device["id"],)
    ).fetchone()
    if row is not None:
        return row
    if device["role"] == "pc":
        kind, digest, capture = "pc", 0, 0
    else:
        kind, digest, capture = "main", 1, 1
    now = iso()
    db.execute(
        "INSERT INTO device_settings(device_id, kind, digest_enabled, capture_enabled, "
        "updated_at) VALUES (?, ?, ?, ?, ?)",
        (device["id"], kind, digest, capture, now),
    )
    return db.execute(
        "SELECT * FROM device_settings WHERE device_id=?", (device["id"],)
    ).fetchone()


def apply_todo_create(
    db: sqlite3.Connection,
    settings: Settings,
    *,
    device_id: str,
    source_id: str | None,
    batch_id: str | None,
    action,
) -> tuple[str | None, str | None]:
    """返回 (todo_id, warning)。None 表示跳过。"""

    title, _ = truncate_text(normalize_text(action.title), settings.todo_title_max_chars)
    if not title:
        return None, "待办标题为空，已跳过"
    key = todo_dedupe_key(source_id, title)
    existing = db.execute(
        "SELECT id, title FROM todos WHERE source_id IS ? AND status IN ('suggested','open') "
        "AND deleted_at IS NULL AND (dedupe_key=? OR title=?) LIMIT 1",
        (source_id, key, title),
    ).fetchone()
    if existing is not None:
        return None, f"与现有待办重复，已跳过：{title[:40]}"
    candidates = db.execute(
        "SELECT id, title FROM todos WHERE source_id IS ? AND status IN ('suggested','open') "
        "AND deleted_at IS NULL ORDER BY updated_at DESC LIMIT 50",
        (source_id,),
    ).fetchall()
    for candidate in candidates:
        if similarity(title, candidate["title"]) >= 0.85:
            return None, f"与现有待办相似，已跳过：{candidate['title'][:40]}"

    client_id = (action.client_todo_id or "").strip()
    if client_id:
        todo_id = "todo_" + hashlib.sha256(f"{device_id}:{client_id}".encode()).hexdigest()[:24]
        duplicate = db.execute("SELECT id FROM todos WHERE id=?", (todo_id,)).fetchone()
        if duplicate is not None:
            return None, "重复的 client_todo_id，已跳过"
    else:
        todo_id = new_id("todo")

    status = "open"
    if (not action.for_me) or action.owner_confidence < 0.6 or action.confidence < 0.6:
        status = "suggested"
    detail, _ = truncate_text(action.detail or "", settings.todo_detail_max_chars)
    evidence, _ = truncate_text(action.evidence or "", settings.todo_evidence_max_chars)
    now = iso()
    db.execute(
        "INSERT INTO todos(id, source_id, batch_id, created_by_device_id, title, detail, "
        "assignee, assignee_name, for_me, owner_confidence, due_at, due_date, due_text, "
        "due_precision, due_inferred, recurrence, priority, status, suggested_done, "
        "confidence, evidence, dedupe_key, created_at, updated_at) "
        "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NULL, ?, ?, 0, ?, ?, ?, ?, ?)",
        (
            todo_id,
            source_id,
            batch_id,
            device_id,
            title,
            detail,
            action.assignee,
            action.assignee_name,
            int(bool(action.for_me)),
            float(action.owner_confidence),
            action.due_at,
            action.due_date,
            (action.due_text or "")[:200],
            action.due_precision,
            int(bool(action.due_inferred)),
            action.priority,
            status,
            float(action.confidence),
            evidence,
            key,
            now,
            now,
        ),
    )
    write_todo_event(
        db,
        todo_id=todo_id,
        event_type="create",
        message=evidence,
        batch_id=batch_id,
    )
    return todo_id, None


def apply_todo_update(
    db: sqlite3.Connection,
    settings: Settings,
    *,
    batch_id: str | None,
    action,
) -> str | None:
    row = db.execute(
        "SELECT * FROM todos WHERE id=? AND deleted_at IS NULL", (action.todo_id,)
    ).fetchone()
    if row is None:
        return "待办不存在，已跳过"
    if row["status"] not in {"open", "suggested"}:
        return "待办已关闭，已跳过"

    updates: dict[str, object] = {}
    if action.title is not None:
        title, _ = truncate_text(
            normalize_text(action.title), settings.todo_title_max_chars
        )
        if title:
            updates["title"] = title
            updates["dedupe_key"] = todo_dedupe_key(row["source_id"], title)
    if action.detail is not None:
        updates["detail"], _ = truncate_text(
            action.detail, settings.todo_detail_max_chars
        )
    if action.assignee is not None:
        updates["assignee"] = action.assignee
    if action.assignee_name is not None:
        updates["assignee_name"] = action.assignee_name
    if action.for_me is not None:
        updates["for_me"] = int(bool(action.for_me))
    if action.owner_confidence is not None:
        updates["owner_confidence"] = float(action.owner_confidence)
    if action.priority is not None:
        updates["priority"] = action.priority
    if action.evidence is not None:
        updates["evidence"], _ = truncate_text(
            action.evidence, settings.todo_evidence_max_chars
        )
    due_fields = {"due_at", "due_date", "due_text", "due_precision", "due_inferred"}
    if any(name in action.model_fields_set for name in due_fields):
        due_at = action.due_at
        due_date = action.due_date
        precision = action.due_precision
        if precision is None:
            precision = "datetime" if due_at else "date" if due_date else "none"
        updates["due_at"] = due_at
        updates["due_date"] = due_date
        updates["due_precision"] = precision
        updates["due_text"] = (
            action.due_text if action.due_text is not None else row["due_text"]
        )[:200]
        updates["due_inferred"] = int(
            bool(action.due_inferred)
            if action.due_inferred is not None
            else bool(row["due_inferred"])
        )

    if not updates:
        return "更新没有有效字段，已跳过"
    updates["updated_at"] = iso()
    assignments = ", ".join(f"{name}=?" for name in updates)
    db.execute(
        f"UPDATE todos SET {assignments} WHERE id=?",
        (*updates.values(), row["id"]),
    )
    write_todo_event(
        db,
        todo_id=row["id"],
        event_type="update",
        message=action.evidence or "聊天消息更新",
        batch_id=batch_id,
    )
    return None
