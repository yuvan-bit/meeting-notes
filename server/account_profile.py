"""Account profile validation shared by registration and profile editing."""
from __future__ import annotations

import os
import unicodedata

from pydantic import Field, field_validator

from .schemas import AccountProfilePatch as LegacyProfilePatch
from .schemas import AccountRegister as LegacyAccountRegister

NICKNAME_MAX_CODEPOINTS = 32
# A deliberately small, reviewable baseline. Operators can extend it without
# shipping a new app. This is a content filter, not an assertion of perfect moderation.
DEFAULT_BLOCKED_TERMS = (
    "傻逼", "傻屄", "操你妈", "草你妈", "去你妈", "fuck", "nigger",
)


def validate_nickname(value: str) -> str:
    value = unicodedata.normalize("NFKC", value).strip()
    if not value:
        raise ValueError("请填写昵称")
    if len(value) > NICKNAME_MAX_CODEPOINTS:
        raise ValueError("昵称最多 32 个字符")
    if any(unicodedata.category(ch) in {"Cc", "Cs"} or ch in "\u202a\u202b\u202c\u202d\u202e\u2066\u2067\u2068\u2069\u200b\ufeff" for ch in value):
        raise ValueError("昵称不能包含控制字符")
    compact = "".join(ch for ch in value.casefold() if not ch.isspace() and not unicodedata.category(ch).startswith("P"))
    extra = tuple(term.strip().casefold() for term in os.environ.get("MEETING_NICKNAME_BLOCKED_TERMS", "").split(",") if term.strip())
    if any(term in compact for term in (*DEFAULT_BLOCKED_TERMS, *extra)):
        raise ValueError("昵称包含不适宜内容，请换一个昵称")
    return value


def optional_school(value: str | None) -> str | None:
    if value is None:
        return None
    if any(unicodedata.category(ch) in {"Cc", "Cs"} for ch in value):
        raise ValueError("学校不能包含控制字符")
    value = unicodedata.normalize("NFKC", value).strip()
    if len(value) > 100:
        raise ValueError("学校最多 100 个字符")
    return value or None


class AccountRegister(LegacyAccountRegister):
    # Missing names from older clients retain the validated email-local fallback.
    # Current Android registration always sends an explicit nickname.
    display_name: str | None = Field(default=None, max_length=128)

    @field_validator("display_name", mode="before")
    @classmethod
    def validate_display_name(cls, value: str | None) -> str | None:
        return validate_nickname(value) if value is not None else None


class AccountProfilePatch(LegacyProfilePatch):
    nickname: str = Field(min_length=1, max_length=128)
    school: str | None = Field(default=None, max_length=200)
    # Read-only ID fields are ignored by Pydantic. Images are changed through
    # the authenticated image upload route, never by accepting arbitrary IDs.

    @field_validator("nickname", mode="before")
    @classmethod
    def validate_profile_nickname(cls, value: str) -> str:
        return validate_nickname(value)

    @field_validator("school", mode="before")
    @classmethod
    def validate_school(cls, value: str | None) -> str | None:
        return optional_school(value)
