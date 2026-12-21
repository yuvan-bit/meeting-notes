from __future__ import annotations

import unicodedata
from datetime import date
from typing import Annotated, Literal

from pydantic import AfterValidator, BaseModel, Field, field_validator, model_validator

from .todo_deadlines import validate_due_timezone

ContentType = Literal["auto", "meeting", "course"]
ChatProvider = Literal["android_notifications", "manual", "wecom_archive"]
ChatApp = Literal["wechat", "wecom"]
TodoAssignee = Literal["me", "other", "unknown"]
DuePrecision = Literal["datetime", "date", "none"]
TodoPriority = Literal["low", "normal", "high"]
TodoStatus = Literal["suggested", "open", "done", "dismissed", "cancelled"]
DueTimezone = Annotated[str, Field(min_length=1, max_length=100), AfterValidator(validate_due_timezone)]


def normalize_text(value: str) -> str:
    return " ".join(unicodedata.normalize("NFKC", value).split())


def normalized_key(value: str) -> str:
    return normalize_text(value).casefold()


class PairRequest(BaseModel):
    code: str = Field(min_length=4, max_length=32)
    device_name: str = Field(min_length=1, max_length=80)
    role: Literal["phone", "pc"]
    device_kind: Literal["main", "capture"] | None = None

    @field_validator("code")
    @classmethod
    def normalize_code(cls, value: str) -> str:
        return value.strip().upper()

    @field_validator("device_name")
    @classmethod
    def strip_name(cls, value: str) -> str:
        value = " ".join(value.split())
        if not value:
            raise ValueError("设备名不能为空")
        return value


class AccountRegister(BaseModel):
    invite_code: str = Field(min_length=16, max_length=128)
    email: str = Field(min_length=3, max_length=254)
    verification_code: str = Field(min_length=6, max_length=6)
    # No MFA is required at this stage, so use the current password-only
    # baseline: a long passphrase is easier to remember and harder to guess
    # than composition rules. Password managers may still paste up to 256 chars.
    password: str = Field(min_length=15, max_length=256)
    display_name: str | None = Field(default=None, min_length=1, max_length=80)

    @field_validator("email")
    @classmethod
    def normalized_email(cls, value: str) -> str:
        value = value.strip().lower()
        if (
            not value
            or "@" not in value
            or value.startswith("@")
            or value.endswith("@")
            or value.count("@") != 1
            or any(ch.isspace() for ch in value)
        ):
            raise ValueError("请输入有效邮箱")
        local, domain = value.rsplit("@", 1)
        if not local or "." not in domain or domain.startswith(".") or domain.endswith("."):
            raise ValueError("请输入有效邮箱")
        return value

    @field_validator("verification_code")
    @classmethod
    def numeric_verification_code(cls, value: str) -> str:
        if len(value) != 6 or not value.isascii() or not value.isdigit():
            raise ValueError("请输入 6 位邮箱验证码")
        return value

    @field_validator("invite_code")
    @classmethod
    def trimmed_value(cls, value: str) -> str:
        result = value.strip()
        if not result:
            raise ValueError("不能为空")
        return result

    @field_validator("display_name")
    @classmethod
    def clean_display_name(cls, value: str | None) -> str | None:
        if value is None:
            return None
        value = normalize_text(value)
        if not value:
            raise ValueError("昵称不能为空")
        return value


class RegistrationCodeRequest(BaseModel):
    invite_code: str = Field(min_length=16, max_length=128)
    email: str = Field(min_length=3, max_length=254)

    @field_validator("email")
    @classmethod
    def normalized_email(cls, value: str) -> str:
        value = value.strip().lower()
        if (not value or "@" not in value or value.startswith("@") or
                value.endswith("@") or value.count("@") != 1 or
                any(ch.isspace() for ch in value)):
            raise ValueError("请输入有效邮箱")
        local, domain = value.rsplit("@", 1)
        if (not local or len(local) > 64 or not domain or "." not in domain or
                domain.startswith(".") or domain.endswith(".") or
                any(not (ch.isascii() and (ch.isalnum() or ch in ".!#$%&'*+-/=?^_`{|}~")) for ch in local) or
                any(not (ch.isascii() and (ch.isalnum() or ch in ".-")) for ch in domain)):
            raise ValueError("请输入有效邮箱")
        return value

    @field_validator("invite_code")
    @classmethod
    def trimmed_invite_code(cls, value: str) -> str:
        result = value.strip()
        if not result:
            raise ValueError("邀请码不能为空")
        return result


class AccountLogin(BaseModel):
    email: str | None = Field(default=None, min_length=3, max_length=254)
    # Username is accepted solely for accounts created before email login was
    # introduced. The auth service only resolves this for rows without email.
    username: str | None = Field(default=None, min_length=1, max_length=64)
    password: str = Field(min_length=1, max_length=256)

    @field_validator("email")
    @classmethod
    def normalized_email(cls, value: str | None) -> str | None:
        if value is None:
            return None
        value = value.strip().lower()
        if (
            "@" not in value or value.startswith("@") or value.endswith("@")
            or value.count("@") != 1 or any(ch.isspace() for ch in value)
        ):
            raise ValueError("请输入有效邮箱")
        local, domain = value.rsplit("@", 1)
        if not local or "." not in domain or domain.startswith(".") or domain.endswith("."):
            raise ValueError("请输入有效邮箱")
        return value

    @field_validator("username")
    @classmethod
    def normalized_username(cls, value: str | None) -> str | None:
        return value.strip().lower() if value is not None else None

    @model_validator(mode="after")
    def require_login_identifier(self):
        if not self.email and not self.username:
            raise ValueError("请输入邮箱")
        if self.email and self.username:
            raise ValueError("请只填写邮箱")
        return self


class AccountProfilePatch(BaseModel):
    nickname: str = Field(min_length=1, max_length=80)
    avatar_id: str | None = Field(default=None, pattern=r"^avatar-(0[1-8])$|^default$", max_length=16)
    grade: str | None = Field(default=None, max_length=40)

    @field_validator("nickname")
    @classmethod
    def clean_nickname(cls, value: str) -> str:
        value = normalize_text(value)
        if not value:
            raise ValueError("昵称不能为空")
        return value

    @field_validator("grade")
    @classmethod
    def clean_optional_text(cls, value: str | None) -> str | None:
        if value is None:
            return None
        value = normalize_text(value)
        return value or None


class AccountPairingCode(BaseModel):
    role: Literal["phone", "pc"] = "phone"
    ttl_seconds: int = Field(default=600, ge=60, le=3600)


class RecordingCreate(BaseModel):
    title: str = Field(min_length=1, max_length=200)
    content_type: ContentType = "auto"
    filename: str = Field(min_length=1, max_length=255)
    size_bytes: int = Field(gt=0)
    sha256: str = Field(pattern=r"^[0-9a-fA-F]{64}$")
    duration_s: float | None = Field(default=None, ge=0, le=7 * 24 * 3600)
    client_upload_id: str | None = Field(default=None, max_length=80)
    recording_timeline: dict | None = None

    @field_validator("title")
    @classmethod
    def strip_title(cls, value: str) -> str:
        value = " ".join(value.split())
        if not value:
            raise ValueError("标题不能为空")
        return value

    @field_validator("sha256")
    @classmethod
    def lower_sha(cls, value: str) -> str:
        return value.lower()


class PinRequest(BaseModel):
    pinned: bool


class NoteUpdate(BaseModel):
    topic: str = Field(min_length=1, max_length=200)
    summary: str = Field(default="", max_length=500)

    @field_validator("topic")
    @classmethod
    def strip_topic(cls, value: str) -> str:
        value = " ".join(value.split())
        if not value:
            raise ValueError("主题不能为空")
        return value

    @field_validator("summary")
    @classmethod
    def strip_summary(cls, value: str) -> str:
        return " ".join(value.split())


class FailRequest(BaseModel):
    error: str = Field(default="", max_length=2000)


class DeviceHealthIn(BaseModel):
    notification_access: bool | None = None
    accessibility_enabled: bool | None = None
    battery_optimized: bool | None = None
    tailscale_connected: bool | None = None
    pending_uploads: int = Field(default=0, ge=0, le=100000)
    last_capture_at: str | None = None
    note: str = Field(default="", max_length=200)


class ChatSourceIn(BaseModel):
    provider: ChatProvider = "android_notifications"
    app: ChatApp
    title: str = Field(min_length=1, max_length=200)
    aliases: list[str] = Field(default_factory=list, max_length=20)
    external_id: str | None = Field(default=None, max_length=200)
    enabled: bool = True

    @field_validator("title")
    @classmethod
    def strip_title(cls, value: str) -> str:
        value = normalize_text(value)
        if not value:
            raise ValueError("会话标题不能为空")
        return value

    @field_validator("aliases")
    @classmethod
    def clean_aliases(cls, value: list[str]) -> list[str]:
        cleaned = []
        for item in value:
            text = normalize_text(item)[:200]
            if text and text not in cleaned:
                cleaned.append(text)
        return cleaned


class ChatSourcePatch(BaseModel):
    title: str | None = Field(default=None, min_length=1, max_length=200)
    aliases: list[str] | None = Field(default=None, max_length=20)
    enabled: bool | None = None

    @field_validator("title")
    @classmethod
    def strip_title(cls, value: str | None) -> str | None:
        if value is None:
            return None
        value = normalize_text(value)
        if not value:
            raise ValueError("会话标题不能为空")
        return value

    @field_validator("aliases")
    @classmethod
    def clean_aliases(cls, value: list[str] | None) -> list[str] | None:
        if value is None:
            return None
        cleaned = []
        for item in value:
            text = normalize_text(item)[:200]
            if text and text not in cleaned:
                cleaned.append(text)
        return cleaned


class ChatSourceRef(BaseModel):
    app: ChatApp
    title: str = Field(min_length=1, max_length=200)
    aliases: list[str] = Field(default_factory=list, max_length=20)

    @field_validator("title")
    @classmethod
    def strip_title(cls, value: str) -> str:
        value = normalize_text(value)
        if not value:
            raise ValueError("会话标题不能为空")
        return value


class ChatMessageIn(BaseModel):
    client_msg_id: str | None = Field(default=None, max_length=80)
    source: ChatSourceRef
    sender: str | None = Field(default=None, max_length=200)
    text: str = Field(min_length=1, max_length=20000)
    posted_at: str | None = None
    posted_at_source: Literal["notification", "ocr", "approx", "manual"] = "notification"
    captured_at: str | None = None
    capture_method: Literal["notification", "ocr", "manual", "archive"] = "notification"
    fidelity: Literal["high", "medium", "low"] = "medium"
    possibly_truncated: bool = False


class ChatBatchCreate(BaseModel):
    client_batch_id: str = Field(min_length=1, max_length=80)
    provider: ChatProvider = "android_notifications"
    captured_from: str | None = None
    captured_to: str | None = None
    messages: list[ChatMessageIn] = Field(min_length=1, max_length=200)


class TodoCreate(BaseModel):
    source_note_id: str | None = Field(default=None, min_length=1, max_length=100)
    prominence_started_at: str | None = None
    client_todo_id: str | None = Field(default=None, max_length=80)
    source_client_msg_id: str | None = Field(default=None, min_length=1, max_length=80)
    status: Literal["open", "suggested"] = "open"
    title: str = Field(min_length=1, max_length=200)
    detail: str = Field(default="", max_length=1000)
    assignee: TodoAssignee = "me"
    assignee_name: str | None = Field(default=None, max_length=100)
    for_me: bool = True
    owner_confidence: float = Field(default=1.0, ge=0, le=1)
    due_at: str | None = None
    due_date: str | None = None
    due_timezone: DueTimezone | None = None
    due_text: str = Field(default="", max_length=200)
    due_precision: DuePrecision = "none"
    due_inferred: bool = False
    priority: TodoPriority = "normal"
    evidence: str = Field(default="", max_length=200)

    @field_validator("title")
    @classmethod
    def strip_title(cls, value: str) -> str:
        value = normalize_text(value)
        if not value:
            raise ValueError("待办标题不能为空")
        return value

    @field_validator("due_at", "prominence_started_at")
    @classmethod
    def check_due_at(cls, value: str | None) -> str | None:
        if value is None or not value.strip():
            return None
        from datetime import datetime

        parsed = datetime.fromisoformat(value.replace("Z", "+00:00"))
        if parsed.tzinfo is None:
            raise ValueError("due_at 必须包含时区")
        return value

    @field_validator("due_date")
    @classmethod
    def check_due_date(cls, value: str | None) -> str | None:
        if value is None or not value.strip():
            return None
        date.fromisoformat(value)
        return value


class TodoUpdate(BaseModel):
    prominence_cancelled_at: str | None = None
    source_client_msg_id: str | None = Field(default=None, min_length=1, max_length=80)
    title: str | None = Field(default=None, min_length=1, max_length=200)
    detail: str | None = Field(default=None, max_length=1000)
    assignee: TodoAssignee | None = None
    assignee_name: str | None = Field(default=None, max_length=100)
    for_me: bool | None = None
    owner_confidence: float | None = Field(default=None, ge=0, le=1)
    due_at: str | None = None
    due_date: str | None = None
    due_timezone: DueTimezone | None = None
    due_text: str | None = Field(default=None, max_length=200)
    due_precision: DuePrecision | None = None
    due_inferred: bool | None = None
    priority: TodoPriority | None = None
    status: TodoStatus | None = None
    evidence: str | None = Field(default=None, max_length=200)
    client_updated_at: str | None = None

    @field_validator("title")
    @classmethod
    def strip_title(cls, value: str | None) -> str | None:
        if value is None:
            return None
        value = normalize_text(value)
        if not value:
            raise ValueError("待办标题不能为空")
        return value

    @field_validator("due_at", "prominence_cancelled_at")
    @classmethod
    def check_due_at(cls, value: str | None) -> str | None:
        if value is None or not str(value).strip():
            return None
        from datetime import datetime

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

    @model_validator(mode="after")
    def require_change(self) -> "TodoUpdate":
        if not self.model_fields_set - {"client_updated_at"}:
            raise ValueError("没有需要更新的字段")
        return self


class PurgeRequest(BaseModel):
    confirm: bool = False


class ChatActionBase(BaseModel):
    evidence: str = Field(default="", max_length=200)


class ChatActionCreate(ChatActionBase):
    action: Literal["create"]
    client_todo_id: str = Field(default="", max_length=80)
    title: str = Field(min_length=1, max_length=200)
    detail: str = Field(default="", max_length=1000)
    assignee: TodoAssignee = "unknown"
    assignee_name: str | None = Field(default=None, max_length=100)
    for_me: bool = False
    owner_confidence: float = Field(default=0.0, ge=0, le=1)
    due_text: str = Field(default="", max_length=200)
    due_at: str | None = None
    due_date: str | None = None
    due_timezone: DueTimezone | None = None
    due_precision: DuePrecision = "none"
    due_inferred: bool = False
    priority: TodoPriority = "normal"
    confidence: float = Field(default=0.0, ge=0, le=1)
    source_message_ids: list[str] = Field(default_factory=list, max_length=50)

    @field_validator("title")
    @classmethod
    def strip_title(cls, value: str) -> str:
        value = normalize_text(value)
        if not value:
            raise ValueError("待办标题不能为空")
        return value

    @field_validator("due_at")
    @classmethod
    def check_due_at(cls, value: str | None) -> str | None:
        if value is None or not str(value).strip():
            return None
        from datetime import datetime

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
    assignee: TodoAssignee | None = None
    assignee_name: str | None = Field(default=None, max_length=100)
    for_me: bool | None = None
    owner_confidence: float | None = Field(default=None, ge=0, le=1)
    due_text: str | None = Field(default=None, max_length=200)
    due_at: str | None = None
    due_date: str | None = None
    due_timezone: DueTimezone | None = None
    due_precision: DuePrecision | None = None
    due_inferred: bool | None = None
    priority: TodoPriority | None = None

    @field_validator("due_at")
    @classmethod
    def check_due_at(cls, value: str | None) -> str | None:
        if value is None or not str(value).strip():
            return None
        from datetime import datetime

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


class ChatResultIn(BaseModel):
    model: str = Field(default="", max_length=100)
    latency_ms: int = Field(default=0, ge=0, le=24 * 3600 * 1000)
    warnings: list[str] = Field(default_factory=list, max_length=50)
    actions: list[ChatAction] = Field(default_factory=list, max_length=20)


class AgentHealthIn(BaseModel):
    ollama_ok: bool | None = None
    model: str = Field(default="", max_length=100)
    queue_depth: int = Field(default=0, ge=0, le=100000)
    last_processed_at: str | None = None
    latency_ms: int = Field(default=0, ge=0, le=24 * 3600 * 1000)
    note: str = Field(default="", max_length=200)
