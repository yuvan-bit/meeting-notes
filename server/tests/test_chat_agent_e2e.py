from __future__ import annotations

import json as jsonlib
import socket
import threading
import time
from pathlib import Path
from types import SimpleNamespace

import httpx
import pytest
import uvicorn

from app.chat.worker import ChatWorker
from app.chat_agent import ChatAgent, ChatAgentSettings
from app.cloud.idle import IdleStatus
from server.config import Settings
from server.db import connect, init_db
from server.main import create_app
from server.pairing import create_device


class FakeResponse:
    def __init__(self, content: str) -> None:
        self._content = content
        self.status_code = 200
        self.text = content

    @property
    def is_success(self) -> bool:
        return True

    def json(self) -> dict:
        return {"message": {"content": self._content}}


def _free_port() -> int:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as sock:
        sock.bind(("127.0.0.1", 0))
        return sock.getsockname()[1]


@pytest.fixture
def live_server(tmp_path: Path):
    settings = Settings.create(tmp_path / "server-data", pairing_pepper="test-pepper")
    settings.ensure_dirs()
    init_db(settings.db_path)
    app = create_app(settings)
    port = _free_port()
    server = uvicorn.Server(
        uvicorn.Config(app, host="127.0.0.1", port=port, log_level="warning")
    )
    thread = threading.Thread(target=server.run, daemon=True)
    thread.start()
    deadline = time.time() + 15
    while not server.started:
        if time.time() > deadline:
            raise RuntimeError("测试服务器启动超时")
        time.sleep(0.05)
    try:
        yield settings, f"http://127.0.0.1:{port}"
    finally:
        server.should_exit = True
        thread.join(timeout=10)


def _tokens(settings: Settings):
    conn = connect(settings.db_path)
    try:
        _, phone_token = create_device(conn, "phone", "phone")
        _, pc_token = create_device(conn, "pc", "pc")
    finally:
        conn.close()
    return phone_token, pc_token


def _auth(token: str) -> dict[str, str]:
    return {"Authorization": f"Bearer {token}"}


def test_chat_agent_full_roundtrip(
    live_server, monkeypatch, tmp_path: Path
) -> None:
    settings, base_url = live_server
    phone_token, pc_token = _tokens(settings)
    response = httpx.post(
        f"{base_url}/api/v1/chat/batches",
        json={
            "client_batch_id": "e2e-batch",
            "messages": [
                {
                    "source": {"app": "wechat", "title": "项目群"},
                    "sender": "张三",
                    "text": "你明天下午3点前把表发我",
                    "posted_at": "2026-11-10T01:02:00Z",
                    "captured_at": "2026-11-10T01:02:01Z",
                }
            ],
        },
        headers=_auth(phone_token),
        timeout=10,
    )
    assert response.status_code == 201, response.text

    def fake_post(url, json=None, timeout=None):
        payload = json
        user = jsonlib.loads(payload["messages"][1]["content"])
        message_id = user["messages"][0]["id"]
        result = {
            "actions": [
                {
                    "action": "create",
                    "title": "把表发给张三",
                    "assignee": "me",
                    "for_me": True,
                    "owner_confidence": 0.9,
                    "confidence": 0.9,
                    "evidence": "你明天下午3点前把表发我",
                    "source_message_ids": [message_id],
                }
            ]
        }
        return FakeResponse(jsonlib.dumps(result, ensure_ascii=False))

    monkeypatch.setattr(
        "app.chat_agent.evaluate_idle", lambda settings: IdleStatus()
    )
    monkeypatch.setattr("app.chat_agent.ollama_running", lambda: False)
    monkeypatch.setattr("app.chat_agent.ensure_ollama", lambda: True)
    monkeypatch.setattr("app.chat_agent.stop_ollama", lambda: True)
    from app.cloud.client import CloudClient

    client = CloudClient(base_url, pc_token)
    agent = ChatAgent(
        SimpleNamespace(
            server_url=base_url,
            token=pc_token,
            device_name="测试电脑",
            device_id="dev_pc",
            role="pc",
        ),
        ChatAgentSettings(model="qwen3.5:4b", drain_max=1),
        client=client,
        worker=ChatWorker("qwen3.5:4b", http_post=fake_post),
        yield_path=tmp_path / "yield.request",
    )
    try:
        assert agent.tick() == "processed"
    finally:
        agent.close()

    todos = httpx.get(
        f"{base_url}/api/v1/todos", headers=_auth(phone_token), timeout=10
    )
    assert todos.status_code == 200, todos.text
    items = todos.json()["items"]
    assert len(items) == 1
    assert items[0]["title"] == "把表发给张三"
    # The model's unqualified group-chat “你” must not become an urgent personal task.
    assert items[0]["status"] == "suggested"
    assert items[0]["assignee"] == "unknown"
    assert not items[0]["for_me"]
