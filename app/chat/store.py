from __future__ import annotations

import json
import os
from dataclasses import dataclass, field
from pathlib import Path

from ..cloud.config import CHAT_PROFILE_FILE


@dataclass
class ChatProfile:
    user_names: list[str] = field(default_factory=list)
    aliases: list[str] = field(default_factory=list)


def _split_env(name: str) -> list[str]:
    raw = os.environ.get(name, "")
    return [item.strip() for item in raw.replace("，", ",").split(",") if item.strip()]


def load_profile(path: Path = CHAT_PROFILE_FILE) -> ChatProfile:
    profile = ChatProfile(
        user_names=_split_env("MEETING_CHAT_USER_NAMES"),
        aliases=_split_env("MEETING_CHAT_USER_ALIASES"),
    )
    if not path.is_file():
        return profile
    try:
        data = json.loads(path.read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return profile
    if not isinstance(data, dict):
        return profile
    for key in ("user_names", "aliases"):
        values = data.get(key)
        if isinstance(values, list):
            for item in values:
                text = str(item).strip()
                target = profile.user_names if key == "user_names" else profile.aliases
                if text and text not in target:
                    target.append(text)
    return profile
