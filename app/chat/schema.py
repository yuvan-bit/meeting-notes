from __future__ import annotations

import json
import re
from datetime import date, datetime
from typing import Annotated, Literal

from pydantic import BaseModel, Field, TypeAdapter, ValidationError, field_validator

MAX_ACTIONS = 20


class ChatParseError(RuntimeError):
    pass


class ChatActionBase(BaseModel):
    evidence: str = Field(default="", max_length=200)


class ChatActionCreate(ChatActionBase):
    action: Literal["create"]
    client_todo_id: str = Field(default="", max_length=80)
    title: str = Field(min_length=1, max_length=200)
    detail: str = Field(default="", max_length=1000)
    assignee: Literal["me", "other", "unknown"] = "unknown"
    assignee_name: str | None = Field(default=None, max_length=100)
    for_me: bool = False
    owner_confidence: float = Field(default=0.0, ge=0, le=1)
    due_text: str = Field(default="", max_length=200)
    due_at: str | None = None
    due_date: str | None = None
    due_precision: Literal["datetime", "date", "none"] = "none"
    due_inferred: bool = False
    priority: Literal["low", "normal", "high"] = "normal"
    confidence: float = Field(default=0.0, ge=0, le=1)
    source_message_ids: list[str] = Field(default_factory=list, max_length=50)

    @field_validator("title")
    @classmethod
    def strip_title(cls, value: str) -> str:
        value = " ".join(value.split())
        if not value:
            raise ValueError("标题不能为空")
        return value

    @field_validator("due_at")
    @classmethod
    def check_due_at(cls, value: str | None) -> str | None:
        if value is None or not str(value).strip():
            return None
        parsed = datetime.fromisoformat(str(value).replace("Z", "+00:00"))
        if parsed.tzinfo is None:
            raise ValueError("due_at 必须包含时区")
        return str(value)

    @field_validator("due_date")
    @classmethod
    def check_due_date(cls, value: str | None) -> str | None:
        if value is None or not str(value).strip():
            return None
        date.fromisoformat(str(value))
        return str(value)


class ChatActionUpdate(ChatActionBase):
    action: Literal["update"]
    todo_id: str = Field(min_length=1, max_length=80)
    title: str | None = Field(default=None, max_length=200)
    detail: str | None = Field(default=None, max_length=1000)
    assignee: Literal["me", "other", "unknown"] | None = None
    assignee_name: str | None = Field(default=None, max_length=100)
    for_me: bool | None = None
    owner_confidence: float | None = Field(default=None, ge=0, le=1)
    due_text: str | None = Field(default=None, max_length=200)
    due_at: str | None = None
    due_date: str | None = None
    due_precision: Literal["datetime", "date", "none"] | None = None
    due_inferred: bool | None = None
    priority: Literal["low", "normal", "high"] | None = None

    @field_validator("due_at")
    @classmethod
    def check_due_at(cls, value: str | None) -> str | None:
        if value is None or not str(value).strip():
            return None
        parsed = datetime.fromisoformat(str(value).replace("Z", "+00:00"))
        if parsed.tzinfo is None:
            raise ValueError("due_at 必须包含时区")
        return str(value)

    @field_validator("due_date")
    @classmethod
    def check_due_date(cls, value: str | None) -> str | None:
        if value is None or not str(value).strip():
            return None
        date.fromisoformat(str(value))
        return str(value)


class ChatActionCancel(ChatActionBase):
    action: Literal["cancel"]
    todo_id: str = Field(min_length=1, max_length=80)
    reason: str = Field(default="", max_length=200)


class ChatActionCompleteSuggested(ChatActionBase):
    action: Literal["complete_suggested"]
    todo_id: str = Field(min_length=1, max_length=80)
    reason: str = Field(default="", max_length=200)


ChatAction = Annotated[
    ChatActionCreate | ChatActionUpdate | ChatActionCancel | ChatActionCompleteSuggested,
    Field(discriminator="action"),
]
ACTION_ADAPTER = TypeAdapter(ChatAction)


class ParsedResult(BaseModel):
    actions: list[ChatAction]
    warnings: list[str] = Field(default_factory=list)

    def payload(self) -> list[dict]:
        return [action.model_dump(exclude_unset=True) for action in self.actions]

    def verify_attribution(self, payload: dict) -> None:
        """Constrain model claims using the quoted message and known identities."""
        messages = {m["id"]: m for m in payload["messages"]}
        profile = payload["user"]
        names = {
            n.strip().casefold() for n in profile["names"] + profile["aliases"]
            if n.strip() not in {"", "我", "你", "您"}
        }
        source = payload.get("source") or {}
        private = source.get("kind") == "private"
        checked: list[ChatAction] = []
        for item in self.actions:
            quote = item.evidence.strip()
            cited = getattr(item, "source_message_ids", [])
            matches = [
                m for mid, m in messages.items()
                if quote and quote in m["text"] and (not cited or mid in cited)
            ]
            if not isinstance(item, ChatActionCreate):
                if not matches:
                    self.warnings.append("变更没有可核对的原文，已跳过")
                    continue
                if item.action == "complete_suggested" and quote.startswith("我") and not any(
                    (m.get("sender") or "").strip().casefold() in names for m in matches
                ):
                    self.warnings.append("完成消息的作者不是已确认的本人，已跳过")
                    continue
                checked.append(item)
                continue
            if len(matches) == 1 and not cited:
                item.source_message_ids = [matches[0]["id"]]
            if not matches:
                item.evidence = ""
                item.confidence = 0.0
            if item.due_inferred and any(
                m.get("posted_at_source") == "approx" or not m.get("posted_at") for m in matches
            ):
                item.due_date = item.due_at = None
                item.due_precision = "none"
            def unclear_recipient(message: dict) -> bool:
                text = message["text"].strip().casefold()
                own = (message.get("sender") or "").strip().casefold() in names
                named = any(
                    re.search(r"(?:^|[@＠])" + re.escape(name) + r"(?=$|[ ，。？！,:：、请麻烦])", text)
                    for name in names
                )
                if text.startswith(("我来", "我会", "我负责", "我去", "我明天")):
                    return not own
                if named:
                    return False
                if "@" in text or "＠" in text:
                    return not any(token in text for token in ("所有人", "全体成员"))
                if "你" in text or "您" in text:
                    return own or not private
                return text.startswith(("我们", "咱们"))

            if not matches or (item.assignee == "me" and any(map(unclear_recipient, matches))):
                self.warnings.append("未核实原文或本人身份，已转为待确认")
                item.assignee = "unknown"
                item.owner_confidence = 0.0
            if item.assignee != "me":
                item.for_me = False
            checked.append(item)
        self.actions = checked


def extract_json(text: str) -> dict:
    value = (text or "").strip()
    value = re.sub(r"^```(?:json)?\s*", "", value, flags=re.IGNORECASE)
    value = re.sub(r"\s*```$", "", value)
    start = value.find("{")
    end = value.rfind("}")
    if start < 0 or end <= start:
        raise ChatParseError("模型输出不是 JSON 对象")
    try:
        data = json.loads(value[start : end + 1])
    except ValueError as exc:
        raise ChatParseError(f"模型输出不是有效 JSON：{exc}") from exc
    if not isinstance(data, dict):
        raise ChatParseError("模型输出必须是 JSON 对象")
    return data


def parse_result(
    text: str,
    *,
    open_todo_ids: set[str] | None = None,
    message_ids: set[str] | None = None,
) -> ParsedResult:
    data = extract_json(text)
    raw_actions = data.get("actions")
    if raw_actions is None:
        raw_actions = []
    if not isinstance(raw_actions, list):
        raise ChatParseError("actions 必须是数组")
    warnings: list[str] = []
    if len(raw_actions) > MAX_ACTIONS:
        warnings.append(f"动作超过 {MAX_ACTIONS} 个，已截断")
        raw_actions = raw_actions[:MAX_ACTIONS]

    valid: list[ChatAction] = []
    for index, raw in enumerate(raw_actions, start=1):
        if not isinstance(raw, dict):
            warnings.append(f"第 {index} 个动作不是对象，已丢弃")
            continue
        try:
            action = ACTION_ADAPTER.validate_python(raw)
        except ValidationError as exc:
            reason = "; ".join(
                f"{'.'.join(str(part) for part in item['loc'])}: {item['msg']}"
                for item in exc.errors()[:3]
            )
            warnings.append(f"第 {index} 个动作无效，已丢弃：{reason}")
            continue

        if isinstance(action, ChatActionCreate):
            if message_ids is not None and action.source_message_ids:
                kept = [item for item in action.source_message_ids if item in message_ids]
                if not kept:
                    warnings.append(f"第 {index} 个动作的消息引用不属于当前批次，已丢弃")
                    continue
                if len(kept) != len(action.source_message_ids):
                    warnings.append(f"第 {index} 个动作含无效消息引用，已过滤")
                action = action.model_copy(update={"source_message_ids": kept})
        else:
            if open_todo_ids is not None and action.todo_id not in open_todo_ids:
                warnings.append(f"第 {index} 个动作引用了未知待办，已丢弃")
                continue

        if isinstance(action, ChatActionUpdate):
            changed = {
                key
                for key in action.model_fields_set
                if key not in {"action", "todo_id", "evidence"}
            }
            if not changed:
                warnings.append(f"第 {index} 个更新动作没有修改字段，已丢弃")
                continue

        valid.append(action)

    if raw_actions and not valid:
        raise ChatParseError("模型返回的动作全部无效")
    return ParsedResult(actions=valid, warnings=warnings)
