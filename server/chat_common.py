from __future__ import annotations

import hashlib
import json
import sqlite3
import unicodedata
from datetime import datetime

from .config import Settings
from .db import LEGACY_USER_ID
from .todo_deadlines import prominence_elapsed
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
    user_id: str = LEGACY_USER_ID,
) -> sqlite3.Row:
    title = normalize_text(title)
    key = normalized_key(title)
    now = iso()
    aliases = [normalize_text(item)[:200] for item in (aliases or []) if normalize_text(item)]
    row = db.execute(
        "SELECT * FROM chat_sources WHERE user_id=? AND provider=? AND app=? AND normalized_title=?",
        (user_id, provider, app, key),
    ).fetchone()
    if row is None:
        source_id = new_id("sr")
        db.execute(
            "INSERT INTO chat_sources(id, provider, app, external_id, title, "
            "normalized_title, aliases_json, enabled, created_at, updated_at, user_id) "
            "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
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
                user_id,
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
    device_id: str,
    source_id: str,
    client_msg_id: str | None,
    text: str,
    sender: str | None,
    posted_at: str,
) -> sqlite3.Row | None:
    # A legacy sender without event IDs must match the posting instant too.
    if client_msg_id:
        return db.execute(
            "SELECT * FROM chat_messages WHERE device_id=? AND source_id=? "
            "AND client_msg_id=? AND text=? AND sender IS ? LIMIT 1",
            (device_id, source_id, client_msg_id, text, sender),
        ).fetchone()
    return db.execute(
        "SELECT * FROM chat_messages WHERE device_id=? AND source_id=? "
        "AND (client_msg_id IS NULL OR client_msg_id='') AND posted_at=? "
        "AND sender IS ? AND text=? LIMIT 1",
        (device_id, source_id, posted_at, sender, text),
    ).fetchone()


def merge_duplicate_message(
    db: sqlite3.Connection,
    row: sqlite3.Row,
    *,
    fidelity: str,
    possibly_truncated: bool,
) -> None:
    old_rank = FIDELITY_RANK.get(row["fidelity"], 0)
    new_rank = FIDELITY_RANK.get(fidelity, 0)
    db.execute(
        "UPDATE chat_messages SET fidelity=?, possibly_truncated=? WHERE id=?",
        (
            fidelity if new_rank > old_rank else row["fidelity"],
            int(possibly_truncated and bool(row["possibly_truncated"])),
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


def manually_edited(db: sqlite3.Connection, todo_id: str) -> bool:
    return db.execute(
        "SELECT 1 FROM todo_events WHERE todo_id=? AND batch_id IS NULL "
        "AND type NOT IN ('create','auto_schedule','phone_confirm') LIMIT 1",
        (todo_id,),
    ).fetchone() is not None


def newer_task_message(db: sqlite3.Connection, todo_id: str, posted_at: str) -> bool:
    return db.execute(
        "SELECT 1 FROM todo_message_refs r JOIN chat_messages m "
        "ON m.device_id=r.device_id AND m.client_msg_id=r.client_msg_id "
        "WHERE r.todo_id=? AND julianday(m.posted_at)>julianday(?) LIMIT 1",
        (todo_id, posted_at),
    ).fetchone() is not None


def serialize_todo(row: sqlite3.Row) -> dict:
    keys = set(row.keys())
    return {
        "id": row["id"],
        "source_id": row["source_id"],
        "source_title": row["source_title"] if "source_title" in keys else None,
        "source_client_msg_ids": (
            json.loads(row["client_msg_ids"]) if "client_msg_ids" in keys else []
        ),
        "app": row["source_app"] if "source_app" in keys else None,
        "title": row["title"],
        "detail": row["detail"],
        "assignee": row["assignee"],
        "assignee_name": row["assignee_name"],
        "for_me": bool(row["for_me"]),
        "owner_confidence": row["owner_confidence"],
        "due_at": row["due_at"],
        "due_date": row["due_date"],
        "due_timezone": row["due_timezone"] if "due_timezone" in keys else None,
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
        "source_note_id": row["source_note_id"] if "source_note_id" in keys else None,
        "prominence_started_at": row["prominence_started_at"] if "prominence_started_at" in keys else None,
        "prominence_cancelled_at": row["prominence_cancelled_at"] if "prominence_cancelled_at" in keys else None,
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
        "INSERT INTO todo_events(id, todo_id, batch_id, type, message, created_at, user_id) "
        "SELECT ?, ?, ?, ?, ?, ?, user_id FROM todos WHERE id=?",
        (new_id("evt"), todo_id, batch_id, event_type, (message or "")[:200], iso(), todo_id),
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
        "updated_at, user_id) SELECT ?, ?, ?, ?, ?, user_id FROM devices WHERE id=?",
        (device["id"], kind, digest, capture, now, device["id"]),
    )
    return db.execute(
        "SELECT * FROM device_settings WHERE device_id=?", (device["id"],)
    ).fetchone()


def apply_todo_create(
    db: sqlite3.Connection,
    settings: Settings,
    *,
    device_id: str | None,
    source_id: str | None,
    batch_id: str | None,
    action,
    user_id: str | None = None,
) -> tuple[str | None, str | None]:
    """返回 (todo_id, warning)。None 表示跳过。"""

    # Resolve every reference before writing, including the local relay that has
    # a source but no device. Mismatched references never acquire a new owner.
    owners = set()
    for table, resource_id in (("devices", device_id), ("chat_sources", source_id),
                               ("chat_batches", batch_id)):
        if resource_id is not None:
            parent = db.execute(f"SELECT user_id FROM {table} WHERE id=?", (resource_id,)).fetchone()
            if parent is None:
                return None, "待办来源不存在，已跳过"
            owners.add(parent["user_id"])
    if user_id is not None:
        owners.add(user_id)
    if len(owners) != 1:
        return None, "待办来源不属于同一用户，已跳过"
    user_id = owners.pop()
    title, _ = truncate_text(normalize_text(action.title), settings.todo_title_max_chars)
    if not title:
        return None, "待办标题为空，已跳过"
    key = todo_dedupe_key(source_id, title)
    # Similar titles can represent separate deadlines or different tasks.
    existing = db.execute(
        "SELECT id FROM todos WHERE user_id=? AND batch_id=? AND source_id IS ? AND dedupe_key=? "
        "AND due_at IS ? AND due_date IS ? AND due_text=? AND evidence=? LIMIT 1",
        (user_id, batch_id, source_id, key, action.due_at, action.due_date, action.due_text,
         action.evidence),
    ).fetchone()
    if existing is not None:
        return None, "同批次重复待办，已跳过"

    client_id = (action.client_todo_id or "").strip()
    if client_id:
        seed = f"{device_id}:{batch_id}:{client_id}:{key}:{action.due_at}:{action.due_date}"
        todo_id = "todo_" + hashlib.sha256(seed.encode()).hexdigest()[:24]
        duplicate = db.execute("SELECT id FROM todos WHERE id=?", (todo_id,)).fetchone()
        if duplicate is not None:
            return None, "重复的 client_todo_id，已跳过"
    else:
        todo_id = new_id("todo")

    status = "open"
    if (
        not action.for_me or action.assignee != "me" or action.owner_confidence < 0.6
        or action.confidence < 0.6 or not action.evidence.strip()
    ):
        status = "suggested"
    detail, _ = truncate_text(action.detail or "", settings.todo_detail_max_chars)
    evidence, _ = truncate_text(action.evidence or "", settings.todo_evidence_max_chars)
    now = iso()
    db.execute(
        "INSERT INTO todos(id, source_id, batch_id, created_by_device_id, title, detail, "
        "assignee, assignee_name, for_me, owner_confidence, due_at, due_date, due_text, "
        "due_precision, due_inferred, recurrence, priority, status, suggested_done, "
        "confidence, evidence, dedupe_key, created_at, updated_at, user_id) "
        "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NULL, ?, ?, 0, ?, ?, ?, ?, ?, ?)",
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
            user_id,
        ),
    )
    source_zone = getattr(action, "due_timezone", None)
    if action.due_date and not action.due_at and source_zone:
        db.execute("UPDATE todos SET due_timezone=? WHERE id=?", (source_zone, todo_id))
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
    user_id: str,
) -> str | None:
    row = db.execute(
        "SELECT * FROM todos WHERE id=? AND user_id=? AND deleted_at IS NULL",
        (action.todo_id, user_id)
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
        updates["due_timezone"] = (getattr(action, "due_timezone", None) or row["due_timezone"]) if due_date and not due_at else None
        updates["due_precision"] = precision
        updates["due_text"] = (
            action.due_text if action.due_text is not None else row["due_text"]
        )[:200]
        updates["due_inferred"] = int(
            bool(action.due_inferred)
            if action.due_inferred is not None
            else bool(row["due_inferred"])
        )
    elif "due_timezone" in action.model_fields_set:
        updates["due_timezone"] = action.due_timezone if row["due_date"] and not row["due_at"] else None

    if not updates:
        return "更新没有有效字段，已跳过"
    updates["updated_at"] = iso()
    if prominence_elapsed(row, parse_iso(updates["updated_at"])):
        updates["prominence_cancelled_at"] = row["prominence_cancelled_at"] or updates["updated_at"]
    assignments = ", ".join(f"{name}=?" for name in updates)
    db.execute(
        f"UPDATE todos SET {assignments} WHERE id=? AND user_id=?",
        (*updates.values(), row["id"], user_id),
    )
    write_todo_event(
        db,
        todo_id=row["id"],
        event_type="update",
        message=action.evidence or "聊天消息更新",
        batch_id=batch_id,
    )
    return None
