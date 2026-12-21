from __future__ import annotations

import sqlite3

from .chat_common import (
    apply_todo_create,
    apply_todo_update,
    manually_edited,
    newer_task_message,
    normalize_text,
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
    messages: list[sqlite3.Row],
    actions: list,
    user_id: str,
    allowed_source_ids: set[str] | None = None,
) -> tuple[int, int, list[str]]:
    created = 0
    changed = 0
    warnings: list[str] = []
    by_id = {m["id"]: m for m in messages}

    for action in actions:
        kind = action.action
        if kind != "create":
            if not _source_allowed(db, action.todo_id, allowed_source_ids, user_id):
                warnings.append("待办不属于当前会话，已跳过变更")
                continue
            # Phone edits have priority over late model results, including
            # cancellation and assignments inferred from ambiguous messages.
            if manually_edited(db, action.todo_id):
                warnings.append("待办已有手动修改，已保留用户版本")
                continue
            evidence = normalize_text(action.evidence or getattr(action, "reason", ""))
            cited = [m for m in messages if evidence and evidence in normalize_text(m["text"])]
            if not cited:
                warnings.append("变更证据与原文不符，已跳过")
                continue
            source_ids = {m["source_id"] for m in cited}
            if len(source_ids) != 1 or not _source_allowed(db, action.todo_id, source_ids, user_id):
                warnings.append("变更证据不属于目标会话，已跳过")
                continue
            if all(
                m["client_msg_id"] and (
                    newer_task_message(db, action.todo_id, m["posted_at"])
                    or db.execute(
                        "SELECT 1 FROM todo_message_refs WHERE todo_id=? AND device_id=? "
                        "AND client_msg_id=? AND user_id=?",
                        (action.todo_id, m["device_id"], m["client_msg_id"], user_id),
                    ).fetchone()
                ) for m in cited
            ):
                warnings.append("变更已处理或早于当前记录，已跳过")
                continue
        if kind == "create":
            source_id = dominant_source_id
            valid_ids = [
                message_id
                for message_id in action.source_message_ids
                if message_id in message_sources
            ]
            if action.source_message_ids and not valid_ids:
                warnings.append("消息引用不属于当前批次，已跳过新建待办")
                continue
            evidence = normalize_text(action.evidence)
            if not valid_ids and evidence:
                matches = [m["id"] for m in messages if evidence in normalize_text(m["text"])]
                if len(matches) == 1:
                    valid_ids = matches
            if valid_ids:
                source_id = message_sources[valid_ids[0]]
            if len({message_sources[mid] for mid in valid_ids}) > 1:
                warnings.append("待办引用跨会话消息，已跳过")
                continue
            if source_id is None:
                warnings.append("批次没有可用来源，已跳过新建待办")
                continue
            if (allowed_source_ids is not None and source_id not in allowed_source_ids) or not db.execute(
                "SELECT 1 FROM chat_sources WHERE id=? AND user_id=?", (source_id, user_id)
            ).fetchone():
                warnings.append("来源不属于当前会话，已跳过新建待办")
                continue
            if not evidence or not any(
                evidence in normalize_text(by_id[mid]["text"]) for mid in valid_ids
            ):
                warnings.append("新建待办缺少可核对的原文，已降为待确认")
                action = action.model_copy(update={
                    "assignee": "unknown", "for_me": False, "owner_confidence": 0.0,
                    "confidence": 0.0, "evidence": "",
                })
            refs = [
                (by_id[mid]["device_id"], by_id[mid]["client_msg_id"])
                for mid in valid_ids if by_id[mid]["client_msg_id"]
            ]
            if any(
                db.execute(
                    "SELECT 1 FROM todo_message_refs r JOIN todos t ON t.id=r.todo_id "
                    "WHERE r.device_id=? AND r.client_msg_id=? AND t.batch_id IS NOT ? "
                    "AND r.user_id=? AND t.user_id=? "
                    "AND (t.source_id IS NULL OR t.source_id=?) LIMIT 1",
                    (*ref, batch_id, user_id, user_id, source_id),
                ).fetchone() for ref in refs
            ):
                warnings.append("该消息已有手机待办，保留已有状态")
                continue
            todo_id, warning = apply_todo_create(
                db,
                settings,
                device_id=device_id,
                source_id=source_id,
                batch_id=batch_id,
                action=action,
                user_id=user_id,
            )
            if todo_id is not None:
                db.executemany(
                    "INSERT OR IGNORE INTO todo_message_refs(device_id, client_msg_id, todo_id, user_id) "
                    "VALUES (?,?,?,?)", [(*ref, todo_id, user_id) for ref in refs],
                )
                created += 1
                changed += 1
            if warning:
                warnings.append(warning)
        elif kind == "update":
            if not _source_allowed(db, action.todo_id, allowed_source_ids, user_id):
                warnings.append("待办不属于当前会话，已跳过更新")
                continue
            warning = apply_todo_update(
                db, settings, batch_id=batch_id, action=action, user_id=user_id
            )
            if warning is None:
                _attach_cited_messages(db, action.todo_id, cited, user_id)
                changed += 1
            else:
                warnings.append(warning)
        elif kind == "cancel":
            if not _source_allowed(db, action.todo_id, allowed_source_ids, user_id):
                warnings.append("待办不属于当前会话，已跳过取消")
                continue
            row = db.execute(
                "SELECT id, status FROM todos WHERE id=? AND user_id=? AND deleted_at IS NULL",
                (action.todo_id, user_id),
            ).fetchone()
            if row is None:
                warnings.append("待办不存在，已跳过取消")
                continue
            if row["status"] not in {"open", "suggested"}:
                warnings.append("待办已关闭，已跳过取消")
                continue
            now = iso()
            db.execute(
                "UPDATE todos SET status='cancelled', updated_at=? WHERE id=? AND user_id=?",
                (now, row["id"], user_id),
            )
            write_todo_event(
                db,
                todo_id=row["id"],
                event_type="cancel",
                message=action.reason or action.evidence or "聊天消息取消",
                batch_id=batch_id,
            )
            _attach_cited_messages(db, action.todo_id, cited, user_id)
            changed += 1
        elif kind == "complete_suggested":
            if not _source_allowed(db, action.todo_id, allowed_source_ids, user_id):
                warnings.append("待办不属于当前会话，已跳过完成建议")
                continue
            row = db.execute(
                "SELECT id, status FROM todos WHERE id=? AND user_id=? AND deleted_at IS NULL",
                (action.todo_id, user_id),
            ).fetchone()
            if row is None:
                warnings.append("待办不存在，已跳过完成建议")
                continue
            if row["status"] not in {"open", "suggested"}:
                warnings.append("待办已关闭，已跳过完成建议")
                continue
            now = iso()
            db.execute(
                "UPDATE todos SET suggested_done=1, updated_at=? WHERE id=? AND user_id=?",
                (now, row["id"], user_id),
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


def _attach_cited_messages(
    db: sqlite3.Connection, todo_id: str, cited: list[sqlite3.Row], user_id: str
) -> None:
    if len(cited) == 1 and cited[0]["client_msg_id"]:
        db.execute(
            "INSERT OR IGNORE INTO todo_message_refs(device_id, client_msg_id, todo_id, user_id) "
            "VALUES (?,?,?,?)", (cited[0]["device_id"], cited[0]["client_msg_id"], todo_id, user_id),
        )


def _source_allowed(
    db: sqlite3.Connection,
    todo_id: str,
    allowed_source_ids: set[str] | None,
    user_id: str,
) -> bool:
    row = db.execute("SELECT source_id FROM todos WHERE id=? AND user_id=?",
                     (todo_id, user_id)).fetchone()
    if row is None:
        return False
    return allowed_source_ids is None or row["source_id"] in allowed_source_ids
