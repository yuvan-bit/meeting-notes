from __future__ import annotations

import asyncio
import base64
import hashlib
import json
import sqlite3
from datetime import timedelta
from typing import Literal

from fastapi import APIRouter, Depends, HTTPException, Query
from fastapi.responses import JSONResponse

from ..chat_common import (
    serialize_todo,
    todo_dedupe_key,
    truncate_text,
    write_todo_event,
)
from ..config import Settings
from ..deps import get_db, get_settings, require_phone
from ..schemas import TodoCreate, TodoUpdate
from ..utils import iso, new_id, parse_iso, utcnow

router = APIRouter(tags=["todos"])

TODO_SELECT = (
    "SELECT t.*, s.title AS source_title, s.app AS source_app FROM todos t "
    "LEFT JOIN chat_sources s ON s.id=t.source_id"
)


def _encode_cursor(row: sqlite3.Row) -> str:
    payload = json.dumps(
        {"u": row["updated_at"], "id": row["id"]}, ensure_ascii=False
    ).encode("utf-8")
    return base64.urlsafe_b64encode(payload).decode("ascii").rstrip("=")


def _decode_cursor(value: str) -> tuple[str, str]:
    padding = "=" * (-len(value) % 4)
    try:
        data = json.loads(base64.urlsafe_b64decode(value + padding).decode("utf-8"))
        return str(data["u"]), str(data["id"])
    except (ValueError, KeyError, TypeError) as exc:
        raise HTTPException(status_code=400, detail="无效的同步游标") from exc


def _get_todo(db: sqlite3.Connection, todo_id: str, include_deleted: bool = False):
    sql = TODO_SELECT + " WHERE t.id=?"
    if not include_deleted:
        sql += " AND t.deleted_at IS NULL"
    return db.execute(sql, (todo_id,)).fetchone()


@router.get("/todos")
def list_todos(
    scope: Literal["active", "completed", "all"] = Query(default="active"),
    since: str | None = Query(default=None),
    limit: int = Query(default=200, ge=1, le=200),
    cursor: str | None = Query(default=None),
    device: dict = Depends(require_phone),
    db: sqlite3.Connection = Depends(get_db),
    settings: Settings = Depends(get_settings),
):
    now = utcnow()
    since_value = None
    if since:
        try:
            since_value = iso(parse_iso(since))
        except ValueError as exc:
            raise HTTPException(status_code=400, detail="since 不是有效时间") from exc

    conditions = ["t.deleted_at IS NULL"]
    params: list[object] = []
    if scope == "active":
        conditions.append("t.status IN ('suggested','open')")
    elif scope == "completed":
        conditions.append("t.status='done'")
        conditions.append("t.completed_at >= ?")
        params.append(iso(now - timedelta(days=30)))
    if since_value:
        conditions.append("t.updated_at > ?")
        params.append(since_value)
    if cursor:
        cursor_time, cursor_id = _decode_cursor(cursor)
        conditions.append("(t.updated_at > ? OR (t.updated_at = ? AND t.id > ?))")
        params.extend([cursor_time, cursor_time, cursor_id])

    sql = (
        TODO_SELECT
        + " WHERE "
        + " AND ".join(conditions)
        + " ORDER BY t.updated_at, t.id LIMIT ?"
    )
    params.append(limit + 1)
    rows = db.execute(sql, params).fetchall()
    has_more = len(rows) > limit
    page = rows[:limit]
    next_cursor = _encode_cursor(page[-1]) if has_more and page else None

    tombstone_sql = "SELECT id FROM todos WHERE deleted_at IS NOT NULL"
    tombstone_params: list[object] = []
    if since_value:
        tombstone_sql += " AND deleted_at > ?"
        tombstone_params.append(since_value)
    else:
        tombstone_sql += " AND deleted_at >= ?"
        tombstone_params.append(iso(now - timedelta(days=90)))
    tombstone_sql += " ORDER BY deleted_at LIMIT 1000"
    deleted_ids = [
        row["id"] for row in db.execute(tombstone_sql, tombstone_params).fetchall()
    ]

    return {
        "items": [serialize_todo(row) for row in page],
        "deleted_ids": deleted_ids,
        "server_time": iso(now),
        "next_cursor": next_cursor,
    }


@router.post("/todos", status_code=201)
def create_todo(
    payload: TodoCreate,
    device: dict = Depends(require_phone),
    db: sqlite3.Connection = Depends(get_db),
    settings: Settings = Depends(get_settings),
):
    title, _ = truncate_text(payload.title, settings.todo_title_max_chars)
    detail, _ = truncate_text(payload.detail, settings.todo_detail_max_chars)
    evidence, _ = truncate_text(payload.evidence, settings.todo_evidence_max_chars)
    client_id = (payload.client_todo_id or "").strip()
    if client_id:
        todo_id = (
            "todo_"
            + hashlib.sha256(f"{device['id']}:{client_id}".encode()).hexdigest()[:24]
        )
        existing = _get_todo(db, todo_id)
        if existing is not None:
            body = serialize_todo(existing)
            body["duplicate"] = True
            return body
    else:
        todo_id = new_id("todo")

    due_at = payload.due_at
    due_date = payload.due_date
    precision = payload.due_precision
    if precision == "none":
        precision = "datetime" if due_at else "date" if due_date else "none"
    now = iso()
    with db:
        db.execute(
            "INSERT INTO todos(id, source_id, batch_id, created_by_device_id, title, "
            "detail, assignee, assignee_name, for_me, owner_confidence, due_at, due_date, "
            "due_text, due_precision, due_inferred, recurrence, priority, status, "
            "suggested_done, confidence, evidence, dedupe_key, created_at, updated_at) "
            "VALUES (?, NULL, NULL, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NULL, ?, 'open', "
            "0, 1.0, ?, ?, ?, ?)",
            (
                todo_id,
                device["id"],
                title,
                detail,
                payload.assignee,
                payload.assignee_name,
                int(bool(payload.for_me)),
                float(payload.owner_confidence),
                due_at,
                due_date,
                payload.due_text,
                precision,
                int(bool(payload.due_inferred)),
                payload.priority,
                evidence,
                todo_dedupe_key(None, title),
                now,
                now,
            ),
        )
        write_todo_event(db, todo_id=todo_id, event_type="create", message=evidence)
    from .. import notify

    notify.bump("todos")
    body = serialize_todo(_get_todo(db, todo_id))
    body["duplicate"] = False
    return body


@router.patch("/todos/{todo_id}")
def update_todo(
    todo_id: str,
    payload: TodoUpdate,
    device: dict = Depends(require_phone),
    db: sqlite3.Connection = Depends(get_db),
    settings: Settings = Depends(get_settings),
):
    row = _get_todo(db, todo_id)
    if row is None:
        raise HTTPException(status_code=404, detail="待办不存在")
    if payload.client_updated_at:
        try:
            client_time = parse_iso(payload.client_updated_at)
        except ValueError as exc:
            raise HTTPException(status_code=400, detail="client_updated_at 无效") from exc
        if parse_iso(row["updated_at"]) > client_time:
            return JSONResponse(status_code=409, content=_conflict(row))

    updates: dict[str, object] = {}
    if payload.title is not None:
        updates["title"] = truncate_text(
            payload.title, settings.todo_title_max_chars
        )[0]
        updates["dedupe_key"] = todo_dedupe_key(row["source_id"], updates["title"])
    if payload.detail is not None:
        updates["detail"] = truncate_text(
            payload.detail, settings.todo_detail_max_chars
        )[0]
    if payload.assignee is not None:
        updates["assignee"] = payload.assignee
    if payload.assignee_name is not None:
        updates["assignee_name"] = payload.assignee_name
    if payload.for_me is not None:
        updates["for_me"] = int(bool(payload.for_me))
    if payload.owner_confidence is not None:
        updates["owner_confidence"] = float(payload.owner_confidence)
    if payload.priority is not None:
        updates["priority"] = payload.priority
    if payload.evidence is not None:
        updates["evidence"] = truncate_text(
            payload.evidence, settings.todo_evidence_max_chars
        )[0]

    due_fields = {"due_at", "due_date", "due_text", "due_precision", "due_inferred"}
    if payload.model_fields_set & due_fields:
        due_at = payload.due_at
        due_date = payload.due_date
        precision = payload.due_precision
        if precision is None:
            precision = "datetime" if due_at else "date" if due_date else "none"
        updates["due_at"] = due_at
        updates["due_date"] = due_date
        updates["due_precision"] = precision
        updates["due_text"] = (
            payload.due_text if payload.due_text is not None else row["due_text"]
        )[:200]
        updates["due_inferred"] = int(
            bool(payload.due_inferred)
            if payload.due_inferred is not None
            else bool(row["due_inferred"])
        )

    now = iso()
    event_type = "update"
    if payload.status is not None:
        updates["status"] = payload.status
        updates["completed_at"] = now if payload.status == "done" else None
        event_type = "status"
    updates["updated_at"] = now

    with db:
        assignments = ", ".join(f"{name}=?" for name in updates)
        db.execute(
            f"UPDATE todos SET {assignments} WHERE id=?",
            (*updates.values(), todo_id),
        )
        write_todo_event(
            db,
            todo_id=todo_id,
            event_type=event_type,
            message=payload.status or "",
        )
    from .. import notify

    notify.bump("todos")
    return serialize_todo(_get_todo(db, todo_id))


def _conflict(row: sqlite3.Row) -> dict:
    return {
        "detail": "服务器版本更新，请以服务器版本为准",
        "code": "conflict",
        "item": serialize_todo(row),
    }


def _change_status(
    db: sqlite3.Connection,
    todo_id: str,
    *,
    event_type: str,
    status: str,
    completed: bool,
) -> dict:
    row = _get_todo(db, todo_id)
    if row is None:
        raise HTTPException(status_code=404, detail="待办不存在")
    if row["status"] == status and (
        (status == "done" and row["completed_at"]) or status != "done"
    ):
        return serialize_todo(row)
    now = iso()
    with db:
        db.execute(
            "UPDATE todos SET status=?, completed_at=?, updated_at=? WHERE id=?",
            (status, now if completed else None, now, todo_id),
        )
        write_todo_event(db, todo_id=todo_id, event_type=event_type)
    from .. import notify

    notify.bump("todos")
    return serialize_todo(_get_todo(db, todo_id))


@router.post("/todos/{todo_id}/complete")
def complete_todo(
    todo_id: str,
    device: dict = Depends(require_phone),
    db: sqlite3.Connection = Depends(get_db),
    settings: Settings = Depends(get_settings),
):
    return _change_status(
        db, todo_id, event_type="complete", status="done", completed=True
    )


@router.post("/todos/{todo_id}/reopen")
def reopen_todo(
    todo_id: str,
    device: dict = Depends(require_phone),
    db: sqlite3.Connection = Depends(get_db),
    settings: Settings = Depends(get_settings),
):
    return _change_status(
        db, todo_id, event_type="reopen", status="open", completed=False
    )


@router.post("/todos/{todo_id}/dismiss")
def dismiss_todo(
    todo_id: str,
    device: dict = Depends(require_phone),
    db: sqlite3.Connection = Depends(get_db),
    settings: Settings = Depends(get_settings),
):
    return _change_status(
        db, todo_id, event_type="dismiss", status="dismissed", completed=False
    )


@router.delete("/todos/{todo_id}")
def delete_todo(
    todo_id: str,
    device: dict = Depends(require_phone),
    db: sqlite3.Connection = Depends(get_db),
    settings: Settings = Depends(get_settings),
):
    row = _get_todo(db, todo_id, include_deleted=True)
    if row is None:
        raise HTTPException(status_code=404, detail="待办不存在")
    if row["deleted_at"] is None:
        now = iso()
        with db:
            db.execute(
                "UPDATE todos SET deleted_at=?, updated_at=? WHERE id=?",
                (now, now, todo_id),
            )
            write_todo_event(db, todo_id=todo_id, event_type="delete")
        from .. import notify

        notify.bump("todos")
    return {"id": todo_id, "deleted": True}


@router.delete("/todos")
def delete_all_todos(
    all: bool = Query(default=False),
    device: dict = Depends(require_phone),
    db: sqlite3.Connection = Depends(get_db),
    settings: Settings = Depends(get_settings),
):
    if not all:
        raise HTTPException(status_code=400, detail="需要 all=true 才能删除全部待办")
    rows = db.execute("SELECT id FROM todos WHERE deleted_at IS NULL").fetchall()
    now = iso()
    with db:
        for row in rows:
            db.execute(
                "UPDATE todos SET deleted_at=?, updated_at=? WHERE id=?",
                (now, now, row["id"]),
            )
            write_todo_event(db, todo_id=row["id"], event_type="delete")
    if rows:
        from .. import notify

        notify.bump("todos")
    return {"deleted": len(rows)}


@router.get("/todos/notifications")
async def todo_notifications(
    since: int = Query(default=0, ge=0),
    wait: int = Query(default=0, ge=0, le=30),
    device: dict = Depends(require_phone),
):
    from .. import notify

    version = notify.current_version("todos")
    if wait and version <= since:
        await asyncio.to_thread(notify.wait_for_change, since, float(wait), "todos")
        version = notify.current_version("todos")
    return {"version": version, "changed": version > since}
