from __future__ import annotations

from datetime import datetime, timedelta, timezone
from email.utils import format_datetime
from http.client import HTTPConnection
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
from pathlib import Path
import socket
from threading import Event, Thread
import time
from types import SimpleNamespace

import pytest

from server.db import connect
from server.processing import dispatch_once
from server.providers import deepseek_summary as provider_module
from server.providers.deepseek_summary import DeepSeekSummaryProvider, _retry_delay

from .conftest import auth
from .test_processing import SyntheticProvider, queued, stages


_MINUTES = "# 合成发布讨论\n\n## 一句话概括\n仅用于本地假 HTTP 服务测试。\n"


def completion(text=_MINUTES, *, reason="stop"):
    return {"id": "fake-remote-id", "choices": [{"index": 0, "finish_reason": reason,
             "message": {"role": "assistant", "content": text}}]}


@pytest.fixture
def fake_api(monkeypatch):
    state = SimpleNamespace(status=200, body=completion(), headers={}, requests=[],
                            delay=0.0, disconnect=False, declared_length=None,
                            trickle=0.0, peer_closed=Event())

    class Handler(BaseHTTPRequestHandler):
        def do_POST(self):
            raw = self.rfile.read(int(self.headers["Content-Length"]))
            state.requests.append((self.path, dict(self.headers), json.loads(raw)))
            if state.delay:
                time.sleep(state.delay)
            if state.disconnect:
                self.connection.shutdown(socket.SHUT_RDWR)
                self.connection.close()
                return
            raw_response = (state.body if isinstance(state.body, bytes) else
                            json.dumps(state.body, ensure_ascii=False).encode())
            try:
                self.send_response(state.status)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(
                    len(raw_response) if state.declared_length is None else state.declared_length))
                for key, value in state.headers.items():
                    self.send_header(key, value)
                self.end_headers()
                if state.trickle:
                    for byte in raw_response:
                        self.wfile.write(bytes([byte]))
                        self.wfile.flush()
                        time.sleep(state.trickle)
                else:
                    self.wfile.write(raw_response)
            except OSError:
                state.peer_closed.set()

        def log_message(self, *args):
            pass

    server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    server.daemon_threads = True
    thread = Thread(target=lambda: server.serve_forever(poll_interval=0.01), daemon=True)
    thread.start()

    def local_connection(host, *, timeout):
        assert host == "api.deepseek.com"
        return HTTPConnection("127.0.0.1", server.server_port, timeout=timeout)

    monkeypatch.setattr(provider_module, "HTTPSConnection", local_connection)
    try:
        yield state
    finally:
        server.shutdown()
        server.server_close()
        thread.join(timeout=1)


@pytest.fixture
def transcript(tmp_path):
    path = tmp_path / "transcript.txt"
    path.write_text("合成会议：周五复查测试，负责人未明确。", encoding="utf-8")
    return path


def test_summary_uses_only_supplied_transcript_and_official_request(fake_api, transcript, monkeypatch):
    monkeypatch.setenv("HTTPS_PROXY", "http://unreachable.invalid:9")
    monkeypatch.setenv("DEEPSEEK_API_KEY", "must-not-be-read")
    provider = DeepSeekSummaryProvider("synthetic-key")
    result = provider.submit("summarize", transcript, "internal-idempotency-key")
    assert result.status == "succeeded" and result.text == _MINUTES
    assert result.task_id is None  # Synchronous result must never enter poll mode.
    assert len(fake_api.requests) == 1
    path, headers, body = fake_api.requests[0]
    assert path == "/chat/completions"
    assert headers["Authorization"] == "Bearer synthetic-key"
    assert "Idempotency-Key" not in headers
    assert body["model"] == "deepseek-flash"
    assert body["thinking"] == {"type": "disabled"}
    assert body["stream"] is False and body["max_tokens"] == 8192
    assert [item["role"] for item in body["messages"]] == ["system", "user"]
    assert body["messages"][1]["content"] == transcript.read_text(encoding="utf-8")
    assert "internal-idempotency-key" not in json.dumps(body)
    assert str(transcript) not in json.dumps(body)
    assert "synthetic-key" not in repr(provider) + repr(result)


@pytest.mark.parametrize("kind", ["wrong_stage", "wrong_source", "missing", "empty",
                                   "invalid_utf8", "nul", "too_large"])
def test_invalid_input_never_connects(fake_api, transcript, kind):
    stage = "transcribe" if kind == "wrong_stage" else "summarize"
    if kind == "wrong_source":
        transcript = transcript.with_name("private-chat.txt")
    elif kind == "missing":
        transcript.unlink()
    elif kind == "empty":
        transcript.write_bytes(b" \n")
    elif kind == "invalid_utf8":
        transcript.write_bytes(b"\xff")
    elif kind == "nul":
        transcript.write_bytes(b"data\x00data")
    elif kind == "too_large":
        transcript.write_bytes(b"x" * (provider_module._MAX_INPUT_BYTES + 1))
    result = DeepSeekSummaryProvider("synthetic-key").submit(stage, transcript, "key")
    assert result.status == "failed"
    assert fake_api.requests == []


@pytest.mark.parametrize("status", [400, 401, 402, 403, 404, 405, 413, 422])
def test_rejected_request_fails_without_retry_or_response_leak(fake_api, transcript, status):
    fake_api.status = status
    fake_api.body = {"error": "synthetic-secret echoed by service"}
    result = DeepSeekSummaryProvider("synthetic-secret").submit("summarize", transcript, "key")
    assert result.status == "failed" and result.text is None
    assert "synthetic-secret" not in repr(result)
    assert len(fake_api.requests) == 1


@pytest.mark.parametrize("status", [301, 302, 303, 307, 308])
def test_redirect_is_not_followed(fake_api, transcript, status):
    fake_api.status = status
    fake_api.headers = {"Location": "http://127.0.0.1:1/do-not-follow"}
    result = DeepSeekSummaryProvider("synthetic-key").submit("summarize", transcript, "key")
    assert result.status == "failed" and result.error_code == "summary_redirect_blocked"
    assert len(fake_api.requests) == 1


def test_rate_limit_is_the_only_resubmittable_response(fake_api, transcript):
    fake_api.status = 429
    fake_api.headers = {"Retry-After": "123"}
    provider = DeepSeekSummaryProvider("synthetic-key")
    result = provider.submit("summarize", transcript, "key")
    assert result.status == "retry" and result.retry_after == 123
    assert len(fake_api.requests) == 1  # Adapter itself never retries.
    assert 1 <= _retry_delay(format_datetime(datetime.now(timezone.utc) + timedelta(seconds=80))) <= 80
    assert _retry_delay("-2") == 1 and _retry_delay("999999") == 3600
    assert _retry_delay("bad") == 60 and _retry_delay("nan") == 60


@pytest.mark.parametrize("status", [201, 408, 500, 502, 503, 504, 520])
def test_ambiguous_http_outcome_never_resubmits(fake_api, transcript, status):
    fake_api.status = status
    provider = DeepSeekSummaryProvider("synthetic-key")
    result = provider.submit("summarize", transcript, "key")
    assert result.status == "uncertain" and result.task_id is None and result.text is None
    assert provider.lookup("key") is None
    assert provider.poll("unexpected-id").status == "uncertain"
    assert len(fake_api.requests) == 1


@pytest.mark.parametrize("body", [
    b"{broken-json", b"\xff", {}, {"choices": []}, {"choices": [None]},
    completion("partial", reason="length"), completion("", reason="stop"),
    completion("blocked", reason="content_filter"), completion("tool", reason="tool_calls"),
    completion(None), completion(["not text"]), completion("x\x00x"),
    completion("x" * (provider_module._MAX_OUTPUT_BYTES + 1)),
    b"x" * (provider_module._MAX_RESPONSE_BYTES + 1),
], ids=["bad-json", "bad-utf8", "missing-choices", "empty-choices", "invalid-choice",
        "length", "empty-text", "filtered", "tool-call", "null-text", "list-text",
        "nul-text", "large-output", "large-response"])
def test_invalid_or_truncated_result_cannot_publish_or_retry(fake_api, transcript, body):
    fake_api.body = body
    result = DeepSeekSummaryProvider("synthetic-key").submit("summarize", transcript, "key")
    assert result.status == "uncertain" and result.text is None
    assert len(fake_api.requests) == 1


@pytest.mark.parametrize("mode", ["disconnect", "deadline", "incomplete_body"])
def test_transport_ambiguity_is_bounded_and_does_not_leak(fake_api, transcript, mode):
    if mode == "disconnect":
        fake_api.disconnect = True
    elif mode == "deadline":
        fake_api.delay = 0.6
    else:
        fake_api.declared_length = 1000000
    provider = DeepSeekSummaryProvider("synthetic-secret", request_timeout=0.12)
    started = time.monotonic()
    result = provider.submit("summarize", transcript, "key")
    assert time.monotonic() - started < 0.5
    assert result.status == "uncertain" and "synthetic-secret" not in repr(result)
    assert provider.lookup("key") is None
    assert len(fake_api.requests) == 1


def test_deferred_connection_cannot_post_after_deadline(fake_api, transcript, monkeypatch):
    local_connection = provider_module.HTTPSConnection

    def delayed_connection(host, *, timeout):
        connection = local_connection(host, timeout=timeout)
        original_connect = connection.connect

        def connect_late():
            time.sleep(0.2)
            original_connect()

        connection.connect = connect_late
        return connection

    monkeypatch.setattr(provider_module, "HTTPSConnection", delayed_connection)
    provider = DeepSeekSummaryProvider("synthetic-key", request_timeout=0.04)
    assert provider.submit("summarize", transcript, "key").status == "uncertain"
    time.sleep(0.25)
    assert fake_api.requests == []


def test_slow_trickle_body_socket_closes_at_total_deadline(fake_api, transcript):
    fake_api.trickle = 0.02
    provider = DeepSeekSummaryProvider("synthetic-key", request_timeout=0.09)
    started = time.monotonic()
    assert provider.submit("summarize", transcript, "key").status == "uncertain"
    assert time.monotonic() - started < 0.4
    assert fake_api.peer_closed.wait(0.4)
    assert len(fake_api.requests) == 1


def test_http_connection_cannot_reconnect_between_deadline_and_post(fake_api, transcript, monkeypatch):
    local_connection = provider_module.HTTPSConnection

    def racing_connection(host, *, timeout):
        connection = local_connection(host, timeout=timeout)
        original_request = connection.request

        def request_after_socket_closed(*args, **kwargs):
            # Model deadline cleanup after the explicit connect/check and just
            # before HTTPConnection.send() would otherwise auto-open again.
            connection.close()
            original_request(*args, **kwargs)

        connection.request = request_after_socket_closed
        return connection

    monkeypatch.setattr(provider_module, "HTTPSConnection", racing_connection)
    provider = DeepSeekSummaryProvider("synthetic-key")
    assert provider.submit("summarize", transcript, "key").status == "uncertain"
    assert fake_api.requests == []


@pytest.mark.parametrize("kwargs", [{"api_key": ""}, {"api_key": "a\r\nb"},
    {"api_key": "synthetic", "model": "deepseek-chat"},
    {"api_key": "synthetic", "request_timeout": 181},
    {"api_key": "synthetic", "request_timeout": float("nan")},
    {"api_key": "synthetic", "request_timeout": True}])
def test_invalid_configuration_has_fixed_errors(kwargs):
    with pytest.raises(ValueError, match="^(invalid_summary_|unsupported_summary_model)"):
        DeepSeekSummaryProvider(**kwargs)


def test_dispatcher_publishes_summary_against_current_immutable_transcript(client, settings, fake_api):
    phone, _, job = queued(client, settings)
    assert dispatch_once(settings, {"transcribe": SyntheticProvider()})
    provider = DeepSeekSummaryProvider("synthetic-key")
    assert dispatch_once(settings, {"summarize": provider})
    assert stages(settings, job)["summarize"]["status"] == "succeeded"
    note = client.get(f"/api/v1/notes/{job}", headers=auth(phone["token"])).json()
    assert note["summary_status"] == "ready" and note["topic"] == "合成发布讨论"
    assert fake_api.requests[0][2]["messages"][1]["content"] == "synthetic transcript"


def test_restart_and_uncertain_reconciliation_never_repeat_billable_post(client, settings, fake_api):
    _, _, job = queued(client, settings)
    assert dispatch_once(settings, {"transcribe": SyntheticProvider()})
    fake_api.status = 500
    assert dispatch_once(settings, {"summarize": DeepSeekSummaryProvider("synthetic-key")})
    assert stages(settings, job)["summarize"]["status"] == "uncertain"
    for _ in range(2):
        db = connect(settings.db_path)
        with db:
            db.execute("UPDATE processing_stages SET next_poll_at=NULL WHERE job_id=?", (job,))
        db.close()
        assert dispatch_once(settings, {"summarize": DeepSeekSummaryProvider("synthetic-key")})
    assert len(fake_api.requests) == 1
    assert stages(settings, job)["summarize"]["status"] == "uncertain"
