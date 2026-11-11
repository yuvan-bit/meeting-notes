from __future__ import annotations

from pathlib import Path
from types import SimpleNamespace

import pytest

from app.chat.scheduler import yield_requested
from app.chat_agent import ChatAgent, ChatAgentSettings
from app.cloud.idle import PROCESSING_REASON, IdleStatus
from app.locks import processing_lock


class FakeClient:
    def __init__(self, batches=None):
        self.batches = list(batches or [])
        self.next_calls = 0
        self.submitted = []
        self.failed = []
        self.health = []

    def next_chat_batch(self):
        self.next_calls += 1
        return self.batches.pop(0) if self.batches else None

    def chat_heartbeat(self, batch_id):
        return {"batch_id": batch_id}

    def submit_chat_result(self, batch_id, payload):
        self.submitted.append((batch_id, payload))
        return {"batch_id": batch_id, "status": "done", "todos_created": 1, "warnings": []}

    def fail_chat_batch(self, batch_id, error):
        self.failed.append((batch_id, error))
        return {"batch_id": batch_id, "status": "queued"}

    def agent_health(self, payload):
        self.health.append(payload)
        return {"ok": True}

    def close(self):
        pass


class FakeWorker:
    def __init__(self, error=None):
        self.calls = []
        self.error = error

    def process(self, batch):
        self.calls.append(batch)
        if self.error is not None:
            raise self.error
        return {
            "model": "qwen3.5:4b",
            "latency_ms": 12,
            "actions": [],
            "warnings": [],
        }


def _credentials():
    return SimpleNamespace(
        server_url="http://127.0.0.1:1",
        token="token",
        device_name="测试电脑",
        device_id="dev_pc",
        role="pc",
    )


def _batch(index: int):
    return {
        "batch_id": f"cb_{index}",
        "source": {"id": "sr_1", "app": "wechat", "title": "项目群"},
        "messages": [],
        "context": [],
        "open_todos": [],
    }


def _idle_ready(monkeypatch) -> None:
    monkeypatch.setattr("app.chat_agent.evaluate_idle", lambda settings: IdleStatus())


def test_tick_drains_up_to_limit(monkeypatch, tmp_path: Path) -> None:
    client = FakeClient([_batch(1), _batch(2), _batch(3), _batch(4)])
    worker = FakeWorker()
    started = []
    stopped = []
    _idle_ready(monkeypatch)
    monkeypatch.setattr("app.chat_agent.ollama_running", lambda: False)
    monkeypatch.setattr("app.chat_agent.ensure_ollama", lambda: started.append(True) or True)
    monkeypatch.setattr("app.chat_agent.stop_ollama", lambda: stopped.append(True) or True)
    agent = ChatAgent(
        _credentials(),
        ChatAgentSettings(drain_max=3),
        client=client,
        worker=worker,
        yield_path=tmp_path / "yield.request",
    )
    assert agent.tick() == "processed"
    assert len(worker.calls) == 3
    assert len(client.submitted) == 3
    assert client.next_calls == 3
    assert started == [True]
    assert stopped == [True]


def test_tick_empty_when_no_batch(monkeypatch, tmp_path: Path) -> None:
    client = FakeClient([])
    _idle_ready(monkeypatch)
    monkeypatch.setattr("app.chat_agent.ollama_running", lambda: False)
    monkeypatch.setattr("app.chat_agent.ensure_ollama", lambda: True)
    agent = ChatAgent(
        _credentials(),
        ChatAgentSettings(),
        client=client,
        worker=FakeWorker(),
        yield_path=tmp_path / "yield.request",
    )
    assert agent.tick() == "empty"
    assert client.next_calls == 1


def test_tick_writes_yield_when_meeting_running(
    monkeypatch, tmp_path: Path
) -> None:
    client = FakeClient([_batch(1)])
    monkeypatch.setattr(
        "app.chat_agent.evaluate_idle",
        lambda settings: IdleStatus(
            processing=True,
            reasons=[PROCESSING_REASON],
        ),
    )
    monkeypatch.setattr("app.chat_agent.ollama_running", lambda: False)
    agent = ChatAgent(
        _credentials(),
        ChatAgentSettings(),
        client=client,
        worker=FakeWorker(),
        yield_path=tmp_path / "yield.request",
        lock_timeout=0,
    )
    with processing_lock(blocking=False):
        assert agent.tick() == "busy"
        assert yield_requested(tmp_path / "yield.request") is True
    assert client.next_calls == 0


def test_worker_failure_is_reported_to_server(monkeypatch, tmp_path: Path) -> None:
    _idle_ready(monkeypatch)
    monkeypatch.setattr("app.chat_agent.ollama_running", lambda: True)
    monkeypatch.setattr("app.chat_agent.ensure_ollama", lambda: True)
    client = FakeClient([_batch(1)])
    agent = ChatAgent(
        _credentials(),
        ChatAgentSettings(),
        client=client,
        worker=FakeWorker(error=RuntimeError("模型坏了")),
        yield_path=tmp_path / "yield.request",
    )
    assert agent.tick() == "processed"
    assert client.failed
    assert client.failed[0][0] == "cb_1"
    assert client.submitted == []


def test_user_busy_does_not_claim_or_start_model(
    monkeypatch, tmp_path: Path
) -> None:
    client = FakeClient([_batch(1)])
    started = []
    monkeypatch.setattr(
        "app.chat_agent.evaluate_idle",
        lambda settings: IdleStatus(
            idle_seconds=5,
            reasons=["用户仍在操作（已空闲 5 秒，需 120 秒）"],
        ),
    )
    monkeypatch.setattr("app.chat_agent.ensure_ollama", lambda: started.append(True) or True)
    agent = ChatAgent(
        _credentials(),
        ChatAgentSettings(),
        client=client,
        worker=FakeWorker(),
        yield_path=tmp_path / "yield.request",
    )
    assert agent.tick() == "user_busy"
    assert client.next_calls == 0
    assert started == []


def test_user_activity_stops_drain_between_batches(
    monkeypatch, tmp_path: Path
) -> None:
    statuses = [
        IdleStatus(),
        IdleStatus(),
        IdleStatus(idle_seconds=1, reasons=["用户仍在操作"]),
    ]
    client = FakeClient([_batch(1), _batch(2)])
    monkeypatch.setattr(
        "app.chat_agent.evaluate_idle", lambda settings: statuses.pop(0)
    )
    monkeypatch.setattr("app.chat_agent.ollama_running", lambda: False)
    monkeypatch.setattr("app.chat_agent.ensure_ollama", lambda: True)
    monkeypatch.setattr("app.chat_agent.stop_ollama", lambda: True)
    agent = ChatAgent(
        _credentials(),
        ChatAgentSettings(drain_max=3),
        client=client,
        worker=FakeWorker(),
        yield_path=tmp_path / "yield.request",
    )
    assert agent.tick() == "processed"
    assert client.next_calls == 1
    assert len(client.submitted) == 1


def test_send_health(monkeypatch, tmp_path: Path) -> None:
    monkeypatch.setattr("app.chat_agent.ollama_running", lambda: True)
    client = FakeClient()
    agent = ChatAgent(
        _credentials(),
        ChatAgentSettings(model="qwen3.5:4b"),
        client=client,
        worker=FakeWorker(),
        yield_path=tmp_path / "yield.request",
    )
    agent.send_health(queue_depth=2)
    assert client.health == [
        {"ollama_ok": True, "model": "qwen3.5:4b", "queue_depth": 2}
    ]
