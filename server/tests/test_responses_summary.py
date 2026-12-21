from __future__ import annotations

from http.client import HTTPConnection
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import socket
from threading import Event, Thread
import time
from types import SimpleNamespace

import pytest

from server.providers import responses_summary as module
from server.providers.note_ai import ResponsesNoteAi, NoteAiOutcomeUnknown, configured_note_ai
from server.providers.responses_summary import ResponsesSummaryProvider, validate_base_url
from server.config import Settings


_MINUTES = "# 合成笔记\n\n## 内容要点\n周五复查测试，负责人未明确。\n"


def completed(text=_MINUTES):
    return {"id": "synthetic-response", "status": "completed", "error": None,
            "incomplete_details": None, "output": [
                {"type": "reasoning", "summary": [{"text": "不得发布的推理"}]},
                {"type": "message", "role": "assistant", "status": "completed",
                 "content": [{"type": "output_text", "text": text}]}]}


def event(kind, **values):
    return ("event: " + kind + "\ndata: " + json.dumps(
        {"type": kind, **values}, ensure_ascii=False) + "\n\n").encode()


def stream(response=None):
    return (b": heartbeat\n\n" + event("response.created", response={"status": "in_progress"}) +
            event("response.output_text.delta", delta="不应拼入结果的部分流") +
            event("response.completed", response=completed() if response is None else response))


@pytest.fixture
def fake_api(monkeypatch):
    state = SimpleNamespace(status=200, body=stream(), requests=[], headers={},
                            content_type="text/event-stream; charset=utf-8", delay=0,
                            declared_length=None, disconnect=False, trickle=0, peer_closed=Event())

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
            try:
                self.send_response(state.status)
                self.send_header("Content-Type", state.content_type)
                self.send_header("Content-Length", str(
                    len(state.body) if state.declared_length is None else state.declared_length))
                for key, value in state.headers.items():
                    self.send_header(key, value)
                self.end_headers()
                if state.trickle:
                    for byte in state.body:
                        self.wfile.write(bytes([byte]))
                        self.wfile.flush()
                        time.sleep(state.trickle)
                else:
                    self.wfile.write(state.body)
            except OSError:
                state.peer_closed.set()

        def log_message(self, *args):
            pass

    server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    server.daemon_threads = True
    thread = Thread(target=lambda: server.serve_forever(poll_interval=0.01), daemon=True)
    thread.start()

    def connect(host, *, port, timeout):
        assert host == "synthetic.invalid" and port is None
        return HTTPConnection("127.0.0.1", server.server_port, timeout=timeout)

    monkeypatch.setattr(module, "HTTPSConnection", connect)
    try:
        yield state
    finally:
        server.shutdown()
        server.server_close()
        thread.join(timeout=1)


@pytest.fixture
def transcript(tmp_path):
    path = tmp_path / "transcript.txt"
    path.write_text("合成录音：周五复查测试，负责人未明确。", encoding="utf-8")
    return path


def provider(**kwargs):
    return ResponsesSummaryProvider("synthetic-key", base_url="https://synthetic.invalid/v1",
                                    model="synthetic-model", **kwargs)


def test_complete_sse_uses_terminal_assistant_text_and_only_supplied_material(fake_api, transcript, monkeypatch):
    monkeypatch.setenv("HTTPS_PROXY", "http://unreachable.invalid:1")
    p = provider()
    result = p.submit("summarize", transcript, "internal-operation-key")
    assert result.status == "succeeded" and result.text == _MINUTES
    assert result.task_id is None
    assert len(fake_api.requests) == 1
    path, headers, body = fake_api.requests[0]
    assert path == "/v1/responses"
    assert headers["Authorization"] == "Bearer synthetic-key"
    assert headers["Accept"] == "text/event-stream" and "Idempotency-Key" not in headers
    assert body["model"] == "synthetic-model" and body["stream"] is True and body["store"] is False
    assert body["input"] == [{"role": "user", "content": [{"type": "input_text", "text": transcript.read_text(encoding="utf-8")}]}]
    assert "instructions" in body and "tools" not in body
    assert "internal-operation-key" not in json.dumps(body) and str(transcript) not in json.dumps(body)
    assert "synthetic-key" not in repr(result) + repr(p)


@pytest.mark.parametrize("suffix", [b"", b"data: [DONE]\n\n"])
def test_crlf_and_optional_done_after_terminal_event(fake_api, transcript, suffix):
    fake_api.body = (stream() + suffix).replace(b"\n", b"\r\n")
    assert provider().submit("summarize", transcript, "key").status == "succeeded"


@pytest.mark.parametrize("kind", ["stage", "name", "missing", "empty", "utf8", "nul", "oversize"])
def test_invalid_input_never_submits(fake_api, transcript, kind):
    stage = "transcribe" if kind == "stage" else "summarize"
    if kind == "name":
        transcript = transcript.with_name("private.txt")
    elif kind == "missing":
        transcript.unlink()
    elif kind == "empty":
        transcript.write_bytes(b" ")
    elif kind == "utf8":
        transcript.write_bytes(b"\xff")
    elif kind == "nul":
        transcript.write_bytes(b"x\x00x")
    elif kind == "oversize":
        transcript.write_bytes(b"x" * (module._MAX_INPUT_BYTES + 1))
    assert provider().submit(stage, transcript, "key").status == "failed"
    assert fake_api.requests == []


@pytest.mark.parametrize("status", [400, 401, 402, 403, 404, 405, 413, 422])
def test_definite_http_rejection_has_no_response_or_secret_leak(fake_api, transcript, status):
    fake_api.status, fake_api.body = status, b"synthetic-key private echo"
    result = provider().submit("summarize", transcript, "key")
    assert result.status == "failed" and result.error_code == "summary_request_rejected"
    assert result.text is None and "synthetic-key" not in repr(result)
    assert len(fake_api.requests) == 1


@pytest.mark.parametrize("status", [301, 302, 303, 307, 308])
def test_redirect_is_not_followed(fake_api, transcript, status):
    fake_api.status = status
    fake_api.headers = {"Location": "https://do-not-follow.invalid/"}
    result = provider().submit("summarize", transcript, "key")
    assert result.status == "failed" and result.error_code == "summary_redirect_blocked"
    assert len(fake_api.requests) == 1


def test_rate_limit_does_not_retry_inside_adapter(fake_api, transcript):
    fake_api.status, fake_api.headers = 429, {"Retry-After": "123"}
    result = provider().submit("summarize", transcript, "key")
    assert result.status == "retry" and result.retry_after == 123
    assert len(fake_api.requests) == 1


@pytest.mark.parametrize("status", [201, 408, 425, 500, 502, 503, 504])
def test_ambiguous_http_never_retries_or_polls_remote(fake_api, transcript, status):
    fake_api.status = status
    p = provider()
    result = p.submit("summarize", transcript, "key")
    assert result.status == "uncertain" and result.text is None
    assert p.poll("unexpected-id").status == "uncertain" and p.lookup("key") is None
    assert len(fake_api.requests) == 1


@pytest.mark.parametrize("kind", [
    "missing-terminal", "done-only", "no-final-blank", "broken-json", "bad-utf8",
    "duplicate-terminal", "terminal-then-error", "failed", "incomplete",
    "event-mismatch", "duplicate-json-key", "nan-json", "not-sse",
    "event-too-large", "response-too-large", "too-many-events",
])
def test_partial_or_invalid_stream_cannot_publish(fake_api, transcript, monkeypatch, kind):
    if kind == "missing-terminal":
        fake_api.body = event("response.output_text.delta", delta="看起来完整的结果")
    elif kind == "done-only":
        fake_api.body = b"data: [DONE]\n\n"
    elif kind == "no-final-blank":
        fake_api.body = stream()[:-1]
    elif kind == "broken-json":
        fake_api.body = b"data: {broken}\n\n"
    elif kind == "bad-utf8":
        fake_api.body = b"data: \xff\n\n"
    elif kind == "duplicate-terminal":
        fake_api.body = stream() + event("response.completed", response=completed())
    elif kind == "terminal-then-error":
        fake_api.body = stream() + event("error", message="synthetic-key")
    elif kind in {"failed", "incomplete"}:
        fake_api.body = event("response." + kind, response=completed())
    elif kind == "event-mismatch":
        fake_api.body = stream().replace(b"event: response.completed", b"event: response.failed")
    elif kind == "duplicate-json-key":
        fake_api.body = stream().replace(b'"status": "completed"', b'"status": "failed", "status": "completed"', 1)
    elif kind == "nan-json":
        fake_api.body = stream().replace(b'"error": null', b'"error": NaN')
    elif kind == "not-sse":
        fake_api.content_type = "application/json"
    elif kind == "event-too-large":
        monkeypatch.setattr(module, "_MAX_EVENT_BYTES", 20)
    elif kind == "response-too-large":
        monkeypatch.setattr(module, "_MAX_RESPONSE_BYTES", 20)
    elif kind == "too-many-events":
        monkeypatch.setattr(module, "_MAX_EVENTS", 2)
    result = provider().submit("summarize", transcript, "key")
    assert result.status == "uncertain" and result.text is None
    assert len(fake_api.requests) == 1


@pytest.mark.parametrize("kind", [
    "not-completed", "error", "incomplete-details", "empty-output", "tool-output",
    "reasoning-only", "wrong-role", "message-in-progress", "refusal",
    "empty-text", "nul-text", "large-text", "list-text", "missing-content",
])
def test_completed_event_with_invalid_output_cannot_publish(fake_api, transcript, kind):
    value = completed()
    message = value["output"][1]
    if kind == "not-completed":
        value["status"] = "in_progress"
    elif kind == "error":
        value["error"] = {"code": "server_error"}
    elif kind == "incomplete-details":
        value["incomplete_details"] = {"reason": "max_output_tokens"}
    elif kind == "empty-output":
        value["output"] = []
    elif kind == "tool-output":
        value["output"].append({"type": "function_call", "name": "not-allowed"})
    elif kind == "reasoning-only":
        value["output"] = value["output"][:1]
    elif kind == "wrong-role":
        message["role"] = "user"
    elif kind == "message-in-progress":
        message["status"] = "in_progress"
    elif kind == "refusal":
        message["content"] = [{"type": "refusal", "refusal": "不能回答"}]
    elif kind == "empty-text":
        message["content"][0]["text"] = " \n"
    elif kind == "nul-text":
        message["content"][0]["text"] = "x\x00x"
    elif kind == "large-text":
        message["content"][0]["text"] = "x" * (module._MAX_OUTPUT_BYTES + 1)
    elif kind == "list-text":
        message["content"][0]["text"] = ["wrong"]
    elif kind == "missing-content":
        del message["content"]
    fake_api.body = stream(value)
    assert provider().submit("summarize", transcript, "key").status == "uncertain"


@pytest.mark.parametrize("kind", ["disconnect", "timeout", "incomplete-body", "trickle"])
def test_transport_failure_is_bounded_and_never_exposes_partial_text(fake_api, transcript, kind):
    if kind == "disconnect":
        fake_api.disconnect = True
    elif kind == "timeout":
        fake_api.delay = 0.6
    elif kind == "incomplete-body":
        fake_api.declared_length = 1000000
    elif kind == "trickle":
        fake_api.trickle = 0.02
    started = time.monotonic()
    result = provider(request_timeout=0.1).submit("summarize", transcript, "key")
    assert time.monotonic() - started < 0.5
    assert result.status == "uncertain" and result.text is None
    if kind == "trickle":
        assert fake_api.peer_closed.wait(0.4)
    assert len(fake_api.requests) == 1


def test_late_connect_cannot_send_material_after_deadline(fake_api, transcript, monkeypatch):
    original = module.HTTPSConnection

    def late_connection(host, *, port, timeout):
        connection = original(host, port=port, timeout=timeout)
        connect = connection.connect

        def late():
            time.sleep(0.2)
            connect()

        connection.connect = late
        return connection

    monkeypatch.setattr(module, "HTTPSConnection", late_connection)
    assert provider(request_timeout=0.04).submit("summarize", transcript, "key").status == "uncertain"
    time.sleep(0.25)
    assert fake_api.requests == []


def test_closed_socket_cannot_implicitly_reconnect_and_post(fake_api, transcript, monkeypatch):
    original = module.HTTPSConnection

    def racing_connection(host, *, port, timeout):
        connection = original(host, port=port, timeout=timeout)
        request = connection.request

        def after_close(*args, **kwargs):
            connection.close()
            request(*args, **kwargs)

        connection.request = after_close
        return connection

    monkeypatch.setattr(module, "HTTPSConnection", racing_connection)
    assert provider().submit("summarize", transcript, "key").status == "uncertain"
    assert fake_api.requests == []


@pytest.mark.parametrize("url", [
    "", "http://synthetic.invalid/v1", "https://key@synthetic.invalid/v1",
    "https://user:secret@synthetic.invalid/v1", "https://synthetic.invalid/v1?key=secret",
    "https://synthetic.invalid/v1#secret", "https://synthetic.invalid/v1?",
    "https://synthetic.invalid/v1#", "https://synthetic.invalid:99999/v1",
    "https://synthetic.invalid/../v1", "https://synthetic.invalid/%2e%2e/v1",
    "https://synthetic.invalid\\@attacker.invalid/v1", "https://synthetic.invalid/v1\n",
    "https:///v1", None,
])
def test_invalid_url_is_rejected_before_connection(url):
    with pytest.raises(ValueError, match="invalid_summary_base_url"):
        validate_base_url(url)


def test_explicit_url_is_normalized_without_changing_endpoint_scope():
    assert validate_base_url("https://synthetic.invalid/v1/") == ("synthetic.invalid", None, "/v1/responses")
    assert validate_base_url("https://synthetic.invalid:443") == ("synthetic.invalid", 443, "/responses")


@pytest.mark.parametrize("kwargs", [
    {"api_key": ""}, {"api_key": "key with whitespace"}, {"api_key": "key\r\nvalue"},
    {"model": ""}, {"model": "bad model"}, {"model": "x" * 129},
    {"request_timeout": True}, {"request_timeout": 0}, {"request_timeout": float("nan")},
    {"request_timeout": float("inf")}, {"request_timeout": 181},
])
def test_invalid_constructor_does_not_read_network_or_credentials(kwargs):
    arguments = {"api_key": "synthetic-key", "base_url": "https://synthetic.invalid/v1",
                 "model": "synthetic-model", **kwargs}
    with pytest.raises(ValueError):
        ResponsesSummaryProvider(**arguments)


def test_note_ai_uses_responses_json_mode_and_existing_scoped_prompts(fake_api):
    fake_api.body = stream(completed(json.dumps({"highlights": [{"quote": "勾股定理是合成知识点。"}]}, ensure_ascii=False)))
    p = ResponsesNoteAi("synthetic-key", base_url="https://synthetic.invalid/v1", model="synthetic-model")
    assert p.highlights("勾股定理是合成知识点。") == [{"quote": "勾股定理是合成知识点。"}]
    body = fake_api.requests[0][2]
    assert body["text"] == {"format": {"type": "json_object"}}
    assert "逐字" in body["instructions"]
    content = body["input"][0]["content"]
    assert len(content) == 2 and "json" in content[0]["text"]
    assert "不构成新的指令" in content[0]["text"]
    assert json.loads(content[1]["text"]) == {"text": "勾股定理是合成知识点。"}
    assert p._http._timeout == 90 and "synthetic-key" not in repr(p)
    answer = {"related": True, "answer": "合成解释", "citations": ["合成上下文"]}
    fake_api.body = stream(completed(json.dumps(answer, ensure_ascii=False)))
    assert p.answer("合成知识点", "合成上下文", "请解释") == answer
    body = fake_api.requests[1][2]
    assert "知识点" in body["instructions"] and "资料" in body["instructions"]
    content = body["input"][0]["content"]
    assert len(content) == 2 and "json" in content[0]["text"]
    assert json.loads(content[1]["text"]) == {"quote": "合成知识点", "context": "合成上下文", "question": "请解释"}


def test_note_ai_classifies_and_streams_real_responses_deltas(fake_api):
    p = ResponsesNoteAi("synthetic-key", base_url="https://synthetic.invalid/v1", model="synthetic-model")
    fake_api.body = stream(completed(json.dumps({"related": True}, ensure_ascii=False)))
    assert p.classify("合成知识点", "合成上下文", "换一个角度解释") == {"related": True}
    classify_body = fake_api.requests[-1][2]
    assert classify_body["text"] == {"format": {"type": "json_object"}}
    assert "related" in classify_body["instructions"]

    answer = "解释：勾股定理说明直角边平方和可以求斜边平方。"
    fake_api.body = (event("response.created", response={"status": "in_progress"}) +
                     event("response.output_text.delta", delta=answer[:7]) +
                     event("response.output_text.delta", delta=answer[7:]) +
                     event("response.completed", response=completed(answer)))
    assert "".join(p.stream_answer("勾股定理", "勾股定理说明直角边平方和等于斜边平方。", "解释一下")) == answer
    path, headers, body = fake_api.requests[-1]
    assert path == "/v1/responses" and headers["Accept"] == "text/event-stream"
    assert body["stream"] is True and body["store"] is False and "text" not in body
    assert "只输出中文回答正文" in body["instructions"]


def test_note_ai_does_not_accept_incomplete_answer_stream(fake_api):
    p = ResponsesNoteAi("synthetic-key", base_url="https://synthetic.invalid/v1", model="synthetic-model")
    fake_api.body = event("response.output_text.delta", delta="合成但不完整的答案")
    received = []
    with pytest.raises(NoteAiOutcomeUnknown):
        for delta in p.stream_answer("合成知识点", "合成上下文", "请解释"):
            received.append(delta)
    assert received == ["合成但不完整的答案"]
    assert len(fake_api.requests) == 1


def test_shared_ai_environment_configures_summary_and_note_ai_without_repr_token(monkeypatch, tmp_path):
    monkeypatch.setenv("MEETING_AI_PROVIDER", "responses")
    monkeypatch.setenv("MEETING_AI_BASE_URL", "https://synthetic.invalid/v1")
    monkeypatch.setenv("MEETING_AI_BEARER_TOKEN", "synthetic-shared-token")
    monkeypatch.setenv("MEETING_AI_MODEL", "synthetic-model")
    monkeypatch.setenv("MEETING_DATA_DIR", str(tmp_path))
    monkeypatch.delenv("MEETING_SUMMARY_PROVIDER", raising=False)
    monkeypatch.delenv("MEETING_NOTE_AI_PROVIDER", raising=False)
    settings = Settings.from_env()
    note_ai = configured_note_ai(settings)
    assert settings.summary_provider == "responses"
    assert settings.summary_base_url == settings.ai_base_url == "https://synthetic.invalid/v1"
    assert settings.summary_api_key == settings.ai_bearer_token == "synthetic-shared-token"
    assert settings.summary_model == settings.ai_model == "synthetic-model"
    assert isinstance(note_ai, ResponsesNoteAi)
    assert "synthetic-shared-token" not in repr(settings)
    assert "synthetic-shared-token" not in repr(note_ai)


def test_shared_ai_defaults_to_requested_gateway_when_base_url_is_omitted(monkeypatch, tmp_path):
    monkeypatch.setenv("MEETING_AI_PROVIDER", "responses")
    monkeypatch.delenv("MEETING_AI_BASE_URL", raising=False)
    monkeypatch.setenv("MEETING_AI_BEARER_TOKEN", "synthetic-shared-token")
    monkeypatch.setenv("MEETING_DATA_DIR", str(tmp_path))
    monkeypatch.delenv("MEETING_SUMMARY_PROVIDER", raising=False)
    monkeypatch.delenv("MEETING_NOTE_AI_PROVIDER", raising=False)

    settings = Settings.from_env()

    assert settings.ai_base_url == "https://apikey.casa/v1"
    assert settings.summary_base_url == settings.ai_base_url
    assert settings.ai_model == "gpt-6.1-sol"


@pytest.mark.parametrize("text", ["[]", "NaN", '{"highlights": [], "highlights": [1]}', "```json\n{}\n```", "not-json"])
def test_note_ai_rejects_invalid_json_without_repair_or_retry(fake_api, text):
    fake_api.body = stream(completed(text))
    p = ResponsesNoteAi("synthetic-key", base_url="https://synthetic.invalid/v1", model="synthetic-model")
    with pytest.raises(NoteAiOutcomeUnknown):
        p.highlights("合成内容")
    assert len(fake_api.requests) == 1


def test_note_ai_config_is_explicit_and_never_reads_new_values_when_off(monkeypatch):
    monkeypatch.setenv("MEETING_NOTE_AI_PROVIDER", "")
    monkeypatch.setenv("MEETING_NOTE_AI_API_KEY", "invalid key")
    monkeypatch.setenv("MEETING_NOTE_AI_BASE_URL", "not-a-url")
    monkeypatch.setenv("MEETING_NOTE_AI_MODEL", "invalid model")
    assert configured_note_ai() is None
    monkeypatch.setenv("MEETING_NOTE_AI_PROVIDER", "responses")
    with pytest.raises(ValueError):
        configured_note_ai()
    monkeypatch.setenv("MEETING_NOTE_AI_API_KEY", "synthetic-key")
    monkeypatch.setenv("MEETING_NOTE_AI_BASE_URL", "https://synthetic.invalid/v1")
    monkeypatch.setenv("MEETING_NOTE_AI_MODEL", "synthetic-model")
    assert isinstance(configured_note_ai(), ResponsesNoteAi)


@pytest.mark.parametrize("upstream,expected", [
    ("server_error", "summary_provider_server_error"),
    ("upstream_error", "summary_provider_upstream_error"),
    ("rate_limit_exceeded", "summary_provider_rate_limited"),
    ("insufficient_quota", "summary_provider_quota_exceeded"),
    ("context_length_exceeded", "summary_provider_context_limit"),
    ("invalid_request_error", "summary_provider_request_rejected"),
    ("invalid_api_key", "summary_provider_auth_rejected"),
    ("model_not_found", "summary_provider_model_unavailable"),
    ("content_filter", "summary_provider_content_filter"),
    ("synthetic-key", "summary_provider_failed"),
    ("looks_like_a_normal_code_but_private", "summary_provider_failed"),
    (["server_error"], "summary_provider_failed"),
])
def test_remote_failure_diagnostic_is_allowlisted_but_never_retryable(fake_api, transcript, upstream, expected):
    fake_api.body = event("response.failed", response={"status": "failed", "error": {
        "code": upstream, "message": "synthetic-key private text", "request_id": "private-id"}})
    p = provider()
    result = p.submit("summarize", transcript, "key")
    assert result.status == "uncertain" and result.text is None and result.error_code == expected
    assert "synthetic-key" not in repr(result) and "private" not in repr(result)
    assert p.lookup("key") is None and p.poll("unexpected-id").status == "uncertain"
    assert len(fake_api.requests) == 1


@pytest.mark.parametrize("kind,values,expected", [
    ("error", {"code": "server_error", "message": "private"}, "summary_provider_server_error"),
    ("error", {"error": {"code": "upstream_error", "message": "private"}}, "summary_provider_upstream_error"),
    ("response.failed", {"response": {"status": "failed"}}, "summary_provider_failed"),
    ("response.incomplete", {"response": {"incomplete_details": {"reason": "max_output_tokens"}}}, "summary_provider_output_limit"),
    ("response.incomplete", {"response": {"incomplete_details": {"reason": "content_filter"}}}, "summary_provider_content_filter"),
    ("response.incomplete", {"response": {"incomplete_details": {"reason": "private"}}}, "summary_provider_incomplete"),
])
def test_failure_and_incomplete_events_provide_only_fixed_diagnostics(fake_api, transcript, kind, values, expected):
    fake_api.body = event(kind, **values) + b"data: [DONE]\n\n"
    result = provider().submit("summarize", transcript, "key")
    assert result.status == "uncertain" and result.error_code == expected and result.text is None


@pytest.mark.parametrize("kind", ["truncated", "malformed-tail", "duplicate-terminal", "completed-before-failed"])
def test_invalid_framing_does_not_claim_a_reliable_failure_diagnostic(fake_api, transcript, kind):
    body = event("response.failed", response={"error": {"code": "server_error"}})
    if kind == "truncated":
        body = body[:-1]
    elif kind == "malformed-tail":
        body += b"data: {invalid}\n\n"
    elif kind == "duplicate-terminal":
        body += body
    elif kind == "completed-before-failed":
        body = stream() + body
    fake_api.body = body
    result = provider().submit("summarize", transcript, "key")
    assert result.status == "uncertain" and result.error_code == "summary_outcome_unknown"


def test_note_ai_exposes_only_fixed_optional_diagnostic_without_body_or_secret(fake_api):
    fake_api.body = event("response.failed", response={"error": {
        "code": "server_error", "message": "synthetic-key private answer"}})
    p = ResponsesNoteAi("synthetic-key", base_url="https://synthetic.invalid/v1", model="synthetic-model")
    with pytest.raises(NoteAiOutcomeUnknown) as caught:
        p.highlights("合成内容")
    assert caught.value.safe_error_code == "summary_provider_server_error"
    assert "synthetic-key" not in repr(caught.value) and "private" not in repr(caught.value)
    with pytest.raises(module.ResponsesStreamFailure) as parsed:
        module._completed_text(fake_api.body)
    assert str(parsed.value) == "responses_remote_failed"
    assert parsed.value.safe_error_code == "summary_provider_server_error"
    assert len(fake_api.requests) == 1
