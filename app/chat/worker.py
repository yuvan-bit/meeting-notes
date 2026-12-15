from __future__ import annotations

import json
import time
from typing import Callable

import httpx

from .. import config
from .prompt import (
    OUTPUT_SCHEMA,
    SYSTEM_PROMPT,
    build_input,
    dump_input,
    repair_message,
)
from .schema import ChatParseError, parse_result

ChatParse = Callable[[str], dict]


class ChatModelError(RuntimeError):
    pass


class ChatWorker:
    def __init__(
        self,
        model: str,
        *,
        base_url: str | None = None,
        keep_alive: str = "5s",
        num_ctx: int = 8192,
        num_predict: int = 1200,
        timeout: float = 180.0,
        http_post: Callable[..., httpx.Response] | None = None,
        user_names: list[str] | None = None,
        aliases: list[str] | None = None,
    ) -> None:
        self.model = model
        self.user_names = user_names or []
        self.aliases = aliases or []
        self.base_url = (base_url or config.OLLAMA_URL).rstrip("/")
        self.keep_alive = keep_alive
        self.num_ctx = num_ctx
        self.num_predict = num_predict
        self.timeout = timeout
        self.http_post = http_post or httpx.post

    def process(self, batch: dict) -> dict:
        payload = build_input(
            batch, user_names=self.user_names, aliases=self.aliases
        )
        user_text = dump_input(payload)
        started = time.monotonic()
        raw = self._chat(user_text)
        try:
            parsed = parse_result(
                raw,
                open_todo_ids={
                    item.get("id") for item in batch.get("open_todos") or []
                },
                message_ids={
                    item.get("id") for item in batch.get("messages") or []
                },
            )
        except ChatParseError as exc:
            repaired = self._chat(user_text + "\n\n" + repair_message(str(exc)))
            try:
                parsed = parse_result(
                    repaired,
                    open_todo_ids={
                        item.get("id") for item in batch.get("open_todos") or []
                    },
                    message_ids={
                        item.get("id") for item in batch.get("messages") or []
                    },
                )
            except ChatParseError as second:
                raise ChatModelError(f"模型输出无法解析：{second}") from second
            raw = repaired

        parsed.verify_attribution(payload)
        return {
            "model": self.model,
            "latency_ms": int((time.monotonic() - started) * 1000),
            "actions": parsed.payload(),
            "warnings": parsed.warnings[:50],
        }

    def _chat(self, user_text: str) -> str:
        payload = {
            "model": self.model,
            "messages": [
                {"role": "system", "content": SYSTEM_PROMPT},
                {"role": "user", "content": user_text},
            ],
            "stream": False,
            "format": OUTPUT_SCHEMA,
            # qwen3.5 默认把推理写进 message.thinking，content 为空；
            # 关闭 thinking 才能让结构化 JSON 落进 content。
            "think": False,
            "options": {
                "temperature": 0.1,
                "num_ctx": self.num_ctx,
                "num_predict": self.num_predict,
            },
            "keep_alive": self.keep_alive,
        }
        try:
            response = self.http_post(
                f"{self.base_url}/api/chat",
                json=payload,
                timeout=self.timeout,
            )
        except httpx.HTTPError as exc:
            raise ChatModelError(f"无法连接 Ollama：{exc}") from exc
        if not response.is_success:
            # 不记录响应正文，避免模型或代理回显聊天内容。
            raise ChatModelError(f"Ollama 返回 {response.status_code}")
        try:
            data = response.json()
        except ValueError as exc:
            raise ChatModelError("Ollama 返回的不是 JSON") from exc
        content = (data.get("message") or {}).get("content")
        if not isinstance(content, str) or not content.strip():
            raise ChatModelError("Ollama 返回了空内容")
        return content
