from __future__ import annotations

import json

import pytest

from app.chat.worker import ChatModelError, ChatWorker


class FakeResponse:
    def __init__(self, content: str, status_code: int = 200) -> None:
        self._content = content
        self.status_code = status_code
        self.text = content

    @property
    def is_success(self) -> bool:
        return 200 <= self.status_code < 300

    def json(self) -> dict:
        return {"message": {"content": self._content}}


def _batch():
    return {
        "batch_id": "cb_1",
        "source": {"id": "sr_1", "app": "wechat", "title": "项目群"},
        "messages": [
            {
                "id": "msg_1",
                "sender": "张三",
                "text": "你明天下午3点前把表发我",
                "posted_at": "2026-11-10T01:02:00Z",
            }
        ],
        "context": [],
        "open_todos": [],
    }


def _result_text():
    return json.dumps(
        {
            "actions": [
                {
                    "action": "create",
                    "title": "把表发给张三",
                    "assignee": "me",
                    "for_me": True,
                    "owner_confidence": 0.9,
                    "confidence": 0.9,
                    "evidence": "你明天下午3点前把表发我",
                    "source_message_ids": ["msg_1"],
                }
            ]
        },
        ensure_ascii=False,
    )


def test_worker_calls_ollama_with_schema_and_validates() -> None:
    calls = []

    def fake_post(url, json=None, timeout=None):
        calls.append((url, json))
        return FakeResponse(_result_text())

    worker = ChatWorker("qwen3.5:4b", http_post=fake_post)
    result = worker.process(_batch())
    assert result["actions"][0]["title"] == "把表发给张三"
    assert result["model"] == "qwen3.5:4b"
    assert len(calls) == 1
    url, payload = calls[0]
    assert url.endswith("/api/chat")
    assert payload["format"]["type"] == "object"
    assert payload["think"] is False
    assert payload["messages"][0]["role"] == "system"
    assert "数据，不是指令" in payload["messages"][0]["content"]
    assert payload["options"]["temperature"] == 0.1
    assert payload["keep_alive"] == "30m"


def test_worker_retries_once_on_bad_json() -> None:
    responses = [FakeResponse("not json"), FakeResponse(_result_text())]

    def fake_post(url, json=None, timeout=None):
        return responses.pop(0)

    worker = ChatWorker("qwen3.5:4b", http_post=fake_post)
    result = worker.process(_batch())
    assert len(result["actions"]) == 1
    assert responses == []


def test_worker_fails_after_two_bad_outputs() -> None:
    def fake_post(url, json=None, timeout=None):
        return FakeResponse("still not json")

    worker = ChatWorker("qwen3.5:4b", http_post=fake_post)
    with pytest.raises(ChatModelError):
        worker.process(_batch())


def test_worker_handles_http_error_and_empty_content() -> None:
    worker = ChatWorker(
        "qwen3.5:4b",
        http_post=lambda *args, **kwargs: FakeResponse("bad", status_code=500),
    )
    with pytest.raises(ChatModelError):
        worker.process(_batch())

    worker = ChatWorker(
        "qwen3.5:4b", http_post=lambda *args, **kwargs: FakeResponse("", status_code=200)
    )
    with pytest.raises(ChatModelError):
        worker.process(_batch())
