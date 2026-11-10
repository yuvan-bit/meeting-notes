from __future__ import annotations

import sqlite3

from .chat_common import (
    apply_todo_create,
    apply_todo_update,
    write_todo_event,
)
from .config import Settings
from .utils import iso


def apply_chat_actions(
    db: sqlite3.Connection,
    settings: Settings,
    *,
    batch_id: str,
    device_id: str,
    dominant_source_id: str | None,
    message_sources: dict[str, str],
    actions: list,
    allowed_source_ids: set[str] | None = None,
) -> tuple[int, int, list[str]]:
    created = 0
    changed = 0
    warnings: list[str] = []

    for action in actions:
        kind = action.action
        if kind == "create":
            source_id = dominant_source_id
            valid_ids = [
                message_id
                for message_id in action.source_message_ids
                if message_id in message_sources
            ]
            if action.source_message_ids and not valid_ids:
                warnings.append("source_message_ids 不属于当前批次，已忽略")
            if valid_ids:
                source_id = message_sources[valid_ids[0]]
            if source_id is None:
                warnings.append("批次没有可用来源，已跳过新建待办")
                continue
            todo_id, warning = apply_todo_create(
                db,
                settings,
                device_id=device_id,
                source_id=source_id,
                batch_id=batch_id,
                action=action,
            )
            if todo_id is not None:
                created += 1
                changed += 1
            if warning:
                warnings.append(warning)
        elif kind == "update":
            if not _source_allowed(db, action.todo_id, allowed_source_ids):
                warnings.append("待办不属于当前会话，已跳过更新")
                continue
            warning = apply_todo_update(
                db, settings, batch_id=batch_id, action=action
            )
            if warning is None:
                changed += 1
            else:
                warnings.append(warning)
        elif kind == "cancel":
            if not _source_allowed(db, action.todo_id, allowed_source_ids):
                warnings.append("待办不属于当前会话，已跳过取消")
                continue
            row = db.execute(
                "SELECT id, status FROM todos WHERE id=? AND deleted_at IS NULL",
                (action.todo_id,),
            ).fetchone()
            if row is None:
                warnings.append("待办不存在，已跳过取消")
                continue
            if row["status"] not in {"open", "suggested"}:
                warnings.append("待办已关闭，已跳过取消")
                continue
            now = iso()
            db.execute(
                "UPDATE todos SET status='cancelled', updated_at=? WHERE id=?",
                (now, row["id"]),
            )
            write_todo_event(
                db,
                todo_id=row["id"],
                event_type="cancel",
                message=action.reason or action.evidence or "聊天消息取消",
                batch_id=batch_id,
            )
            changed += 1
        elif kind == "complete_suggested":
            if not _source_allowed(db, action.todo_id, allowed_source_ids):
                warnings.append("待办不属于当前会话，已跳过完成建议")
                continue
            row = db.execute(
                "SELECT id, status FROM todos WHERE id=? AND deleted_at IS NULL",
                (action.todo_id,),
            ).fetchone()
            if row is None:
                warnings.append("待办不存在，已跳过完成建议")
                continue
            if row["status"] not in {"open", "suggested"}:
                warnings.append("待办已关闭，已跳过完成建议")
                continue
            now = iso()
            db.execute(
                "UPDATE todos SET suggested_done=1, updated_at=? WHERE id=?",
                (now, row["id"]),
            )
            write_todo_event(
                db,
                todo_id=row["id"],
                event_type="complete_suggested",
                message=action.reason or action.evidence or "聊天消息提示已完成",
                batch_id=batch_id,
            )
            changed += 1
        else:
            warnings.append(f"未知动作，已跳过：{kind}")

    return created, changed, warnings


def _source_allowed(
    db: sqlite3.Connection,
    todo_id: str,
    allowed_source_ids: set[str] | None,
) -> bool:
    if allowed_source_ids is None:
        return True
    row = db.execute("SELECT source_id FROM todos WHERE id=?", (todo_id,)).fetchone()
    if row is None:
        return False
    return row["source_id"] in allowed_source_ids
