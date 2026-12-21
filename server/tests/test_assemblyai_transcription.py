from __future__ import annotations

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
from server.providers import assemblyai_transcription as provider_module
from server.providers.assemblyai_transcription import AssemblyAITranscriptionProvider

from .conftest import auth
from .test_processing import queued, stages


TASK_ID = "test-task-12345678"
UPLOAD_URL = "https://cdn.assemblyai.com/upload/test-audio-12345678"
TRANSCRIPT = "合成转写：周五复查测试，负责人未明确。"
UPLOAD = ("POST", "/v2/upload")
CREATE = ("POST", "/v2/transcript")
POLL = ("GET", "/v2/transcript/" + TASK_ID)


@pytest.fixture
def fake_assembly(monkeypatch):
    state = SimpleNamespace(requests=[], replies={}, peer_closed=Event(), on_request=None)
    defaults = {UPLOAD: {"upload_url": UPLOAD_URL}, CREATE: {"id": TASK_ID, "status": "queued"},
                POLL: {"id": TASK_ID, "status": "completed", "text": TRANSCRIPT}}

    class Handler(BaseHTTPRequestHandler):
        def handle_request(self):
            raw = self.rfile.read(int(self.headers.get("Content-Length", "0")))
            key = (self.command, self.path)
            state.requests.append((key, dict(self.headers), raw))
            if state.on_request is not None:
                state.on_request(key)
            options = state.replies.get(key, {})
            if options.get("delay"):
                time.sleep(options["delay"])
            if options.get("disconnect"):
                self.connection.shutdown(socket.SHUT_RDWR)
                self.connection.close()
                return
            body = options.get("body", defaults.get(key, {}))
            body = body if isinstance(body, bytes) else json.dumps(body, ensure_ascii=False).encode()
            try:
                self.send_response(options.get("status", 200))
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(options.get("length", len(body))))
                for key, value in options.get("headers", {}).items():
                    self.send_header(key, value)
                self.end_headers()
                if options.get("trickle"):
                    for byte in body:
                        self.wfile.write(bytes([byte]))
                        self.wfile.flush()
                        time.sleep(options["trickle"])
                else:
                    self.wfile.write(body)
            except OSError:
                state.peer_closed.set()

        do_POST = handle_request
        do_GET = handle_request

        def log_message(self, *args):
            pass

    server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    server.daemon_threads = True
    thread = Thread(target=lambda: server.serve_forever(poll_interval=0.01), daemon=True)
    thread.start()

    def local_connection(host, *, timeout):
        assert host == "api.assemblyai.com"
        return HTTPConnection("127.0.0.1", server.server_port, timeout=timeout)

    monkeypatch.setattr(provider_module, "HTTPSConnection", local_connection)
    try:
        yield state
    finally:
        server.shutdown()
        server.server_close()
        thread.join(timeout=1)


@pytest.fixture
def audio(tmp_path):
    path = tmp_path / "synthetic-recording.m4a"
    path.write_bytes(b"synthetic-audio" * 16000)
    return path


def test_submit_streams_audio_and_only_polls_for_completed_text(fake_assembly, audio, monkeypatch):
    monkeypatch.setenv("HTTPS_PROXY", "http://unreachable.invalid:9")
    monkeypatch.setenv("ASSEMBLYAI_API_KEY", "must-not-be-read")
    sizes = []
    real_open = Path.open

    class TrackedFile:
        def __init__(self, handle):
            self.handle = handle
        def __enter__(self):
            return self
        def __exit__(self, *args):
            self.handle.close()
        def fileno(self):
            return self.handle.fileno()
        def read(self, size=-1):
            assert 0 < size <= 64 * 1024
            sizes.append(size)
            return self.handle.read(size)

    def tracked_open(path, *args, **kwargs):
        handle = real_open(path, *args, **kwargs)
        return TrackedFile(handle) if path == audio else handle

    monkeypatch.setattr(Path, "open", tracked_open)
    provider = AssemblyAITranscriptionProvider("synthetic-key")
    submitted = provider.submit("transcribe", audio, "internal-private-idempotency-key")
    assert submitted.status == "waiting" and submitted.task_id == TASK_ID and submitted.text is None
    assert len(sizes) >= 3 and max(sizes) == 64 * 1024
    assert [request[0] for request in fake_assembly.requests] == [UPLOAD, CREATE]
    key, headers, uploaded = fake_assembly.requests[0]
    assert uploaded == b"synthetic-audio" * 16000
    assert headers["Content-Type"] == "application/octet-stream"
    assert headers["Authorization"] == "synthetic-key"
    assert "Content-Disposition" not in headers and "Idempotency-Key" not in headers
    created = json.loads(fake_assembly.requests[1][2])
    assert created == {"audio_url": UPLOAD_URL, "speech_models": ["assemblyai-stt-3-7"],
                       "language_code": "zh", "language_detection": False}
    assert audio.name not in json.dumps(created) and "internal-private" not in json.dumps(created)
    result = provider.poll(TASK_ID)
    assert result.status == "succeeded" and result.text == TRANSCRIPT + "\n"
    assert result.task_id == TASK_ID
    assert [request[0] for request in fake_assembly.requests] == [UPLOAD, CREATE, POLL]
    assert "synthetic-key" not in repr(provider) + repr(submitted) + repr(result)


@pytest.mark.parametrize("kind", ["wrong-stage", "missing", "directory", "empty", "too-large"])
def test_invalid_source_sends_nothing(fake_assembly, audio, monkeypatch, kind):
    stage = "summarize" if kind == "wrong-stage" else "transcribe"
    if kind == "missing":
        audio.unlink()
    elif kind == "directory":
        audio = audio.parent
    elif kind == "empty":
        audio.write_bytes(b"")
    elif kind == "too-large":
        monkeypatch.setattr(provider_module, "_MAX_AUDIO_BYTES", 2)
    result = AssemblyAITranscriptionProvider("synthetic-key").submit(stage, audio, "key")
    assert result.status == "failed" and fake_assembly.requests == []


@pytest.mark.parametrize("target", [UPLOAD, CREATE], ids=["upload", "create"])
@pytest.mark.parametrize("status", [400, 401, 402, 403, 404, 413, 415, 422, 302, 307])
def test_rejection_or_redirect_never_retries_or_echoes_errors(fake_assembly, audio, target, status):
    fake_assembly.replies[target] = {"status": status,
        "body": {"error": "synthetic-secret and private transcript"},
        "headers": {"Location": "http://127.0.0.1:1/do-not-follow"}}
    provider = AssemblyAITranscriptionProvider("synthetic-secret")
    result = provider.submit("transcribe", audio, "key")
    assert result.status == "failed" and result.text is None and result.task_id is None
    assert "synthetic-secret" not in repr(result)
    assert len(fake_assembly.requests) == (1 if target == UPLOAD else 2)


@pytest.mark.parametrize("target", [UPLOAD, CREATE], ids=["upload", "create"])
@pytest.mark.parametrize("status", [201, 408, 429, 500, 503, 504])
def test_ambiguous_submission_stops_without_resubmit(fake_assembly, audio, target, status):
    fake_assembly.replies[target] = {"status": status}
    provider = AssemblyAITranscriptionProvider("synthetic-key")
    result = provider.submit("transcribe", audio, "key")
    assert result.status == "uncertain" and result.task_id is None
    assert provider.lookup("key") is None
    assert len(fake_assembly.requests) == (1 if target == UPLOAD else 2)


@pytest.mark.parametrize("url", [None, "http://cdn.assemblyai.com/upload/test-12345678",
    "https://attacker.invalid/upload/test-12345678", "https://cdn.assemblyai.com.evil/upload/test-12345678",
    "https://key@cdn.assemblyai.com/upload/test-12345678", "https://cdn.assemblyai.com:443/upload/test-12345678",
    "https://cdn.assemblyai.com/upload/test-12345678?token=secret",
    "https://cdn.assemblyai.com/upload/test-12345678#fragment", "https://cdn.assemblyai.com/other/test-12345678",
    "\nhttps://cdn.assemblyai.com/upload/test-12345678"])
def test_invalid_upload_receipt_cannot_create_transcript(fake_assembly, audio, url):
    fake_assembly.replies[UPLOAD] = {"body": {"upload_url": url}}
    result = AssemblyAITranscriptionProvider("synthetic-key").submit("transcribe", audio, "key")
    assert result.status == "uncertain"
    assert [request[0] for request in fake_assembly.requests] == [UPLOAD]


@pytest.mark.parametrize("task_id", [None, "", "short", "../private", "safe-token/other", "safe-token?query",
    "safe-token%2fother", "safe-token\r\nInjected", "x" * 129, ["wrong-type"]])
def test_invalid_create_task_id_is_unknown_and_invalid_poll_sends_nothing(fake_assembly, audio, task_id):
    fake_assembly.replies[CREATE] = {"body": {"id": task_id}}
    provider = AssemblyAITranscriptionProvider("synthetic-key")
    assert provider.submit("transcribe", audio, "key").status == "uncertain"
    count = len(fake_assembly.requests)
    assert provider.poll(task_id).status == "failed"
    assert len(fake_assembly.requests) == count == 2


@pytest.mark.parametrize("status", ["queued", "processing"])
def test_pending_poll_keeps_same_task_id(fake_assembly, status):
    fake_assembly.replies[POLL] = {"body": {"id": TASK_ID, "status": status}}
    result = AssemblyAITranscriptionProvider("synthetic-key").poll(TASK_ID)
    assert result.status == "waiting" and result.task_id == TASK_ID
    assert result.retry_after >= 1 and [request[0] for request in fake_assembly.requests] == [POLL]


def test_remote_task_error_is_fixed_failure_without_raw_response(fake_assembly):
    fake_assembly.replies[POLL] = {"body": {"id": TASK_ID, "status": "error", "error": "synthetic-secret"}}
    result = AssemblyAITranscriptionProvider("synthetic-secret").poll(TASK_ID)
    assert result.status == "failed" and result.task_id == TASK_ID
    assert result.error_code == "transcription_remote_failed" and "synthetic-secret" not in repr(result)


@pytest.mark.parametrize("status", [201, 408, 429, 500, 503, 504])
def test_poll_transport_failure_keeps_get_only_waiting(fake_assembly, status):
    fake_assembly.replies[POLL] = {"status": status, "headers": {"Retry-After": "90"}}
    result = AssemblyAITranscriptionProvider("synthetic-key").poll(TASK_ID)
    assert result.status == "waiting" and result.task_id == TASK_ID
    if status == 429:
        assert result.retry_after == 90
    assert [request[0] for request in fake_assembly.requests] == [POLL]


@pytest.mark.parametrize("status", [401, 403, 404, 302, 307])
def test_poll_rejection_preserves_id_without_other_requests(fake_assembly, status):
    fake_assembly.replies[POLL] = {"status": status, "headers": {"Location": "http://127.0.0.1:1/no"}}
    result = AssemblyAITranscriptionProvider("synthetic-key").poll(TASK_ID)
    assert result.status == "waiting" and result.task_id == TASK_ID
    assert [request[0] for request in fake_assembly.requests] == [POLL]


@pytest.mark.parametrize("body", [b"{broken", b"\xff", {}, [],
    {"id": "different-task-1234", "status": "completed", "text": "wrong recording"},
    {"id": TASK_ID, "status": "completed", "text": ""},
    {"id": TASK_ID, "status": "completed", "text": "x\x00x"},
    {"id": TASK_ID, "status": "completed", "text": ["wrong type"]},
    {"id": TASK_ID, "status": "completed", "text": "result", "error": "contradiction"},
    {"id": TASK_ID, "status": "unknown", "text": "result"},
    {"id": TASK_ID, "status": ["wrong type"], "text": "result"},
], ids=["bad-json", "bad-utf8", "empty", "list", "wrong-id", "empty-text", "nul-text",
        "list-text", "contradiction", "unknown-status", "list-status"])
def test_invalid_poll_result_never_publishes_or_creates(fake_assembly, body):
    fake_assembly.replies[POLL] = {"body": body}
    result = AssemblyAITranscriptionProvider("synthetic-key").poll(TASK_ID)
    assert result.status == "waiting" and result.text is None and result.task_id == TASK_ID
    assert [request[0] for request in fake_assembly.requests] == [POLL]


def test_response_and_text_limits_are_not_silently_truncated(fake_assembly, monkeypatch):
    provider = AssemblyAITranscriptionProvider("synthetic-key")
    monkeypatch.setattr(provider_module, "_MAX_TEXT_BYTES", 2)
    assert provider.poll(TASK_ID).status == "waiting"
    monkeypatch.setattr(provider_module, "_MAX_POLL_BYTES", 2)
    assert provider.poll(TASK_ID).status == "waiting"
    assert [request[0] for request in fake_assembly.requests] == [POLL, POLL]


@pytest.mark.parametrize("target", [UPLOAD, CREATE], ids=["upload", "create"])
@pytest.mark.parametrize("mode", ["disconnect", "deadline", "incomplete-body", "large-receipt"])
def test_submission_transport_ambiguity_is_bounded(fake_assembly, audio, target, mode):
    options = {}
    if mode == "disconnect":
        options["disconnect"] = True
    elif mode == "deadline":
        options["delay"] = 0.4
    elif mode == "incomplete-body":
        options["length"] = 1000000
    else:
        options["body"] = b"x" * (provider_module._MAX_RECEIPT_BYTES + 1)
    fake_assembly.replies[target] = options
    started = time.monotonic()
    result = AssemblyAITranscriptionProvider("synthetic-key", request_timeout=0.1).submit("transcribe", audio, "key")
    assert time.monotonic() - started < 0.5
    assert result.status == "uncertain" and result.task_id is None
    assert len(fake_assembly.requests) == (1 if target == UPLOAD else 2)


def test_upload_and_creation_share_one_total_deadline(fake_assembly, audio):
    fake_assembly.replies[UPLOAD] = {"delay": 0.02}
    create_received = Event()
    release_create = Event()

    def hold_creation_response(key):
        if key == CREATE:
            create_received.set()
            release_create.wait(timeout=2.0)

    fake_assembly.on_request = hold_creation_response
    started = time.monotonic()
    provider = AssemblyAITranscriptionProvider("synthetic-key", request_timeout=0.5)
    result = []
    submitter = Thread(target=lambda: result.append(provider.submit("transcribe", audio, "key")))
    submitter.start()
    try:
        assert create_received.wait(timeout=1.5)
        submitter.join(timeout=1.5)
        assert not submitter.is_alive()
    finally:
        release_create.set()
    assert result and result[0].status == "uncertain"
    assert time.monotonic() - started < 2.0
    assert [request[0] for request in fake_assembly.requests] == [UPLOAD, CREATE]


def test_slow_upload_receipt_closes_socket_and_never_creates(fake_assembly, audio):
    fake_assembly.replies[UPLOAD] = {"trickle": 0.02}
    provider = AssemblyAITranscriptionProvider("synthetic-key", request_timeout=0.08)
    assert provider.submit("transcribe", audio, "key").status == "uncertain"
    assert fake_assembly.peer_closed.wait(0.4)
    assert [request[0] for request in fake_assembly.requests] == [UPLOAD]


def test_late_dns_connection_cannot_send_upload(fake_assembly, audio, monkeypatch):
    local_connection = provider_module.HTTPSConnection

    def late_connection(host, *, timeout):
        connection = local_connection(host, timeout=timeout)
        original_connect = connection.connect
        def connect_late():
            time.sleep(0.15)
            original_connect()
        connection.connect = connect_late
        return connection

    monkeypatch.setattr(provider_module, "HTTPSConnection", late_connection)
    provider = AssemblyAITranscriptionProvider("synthetic-key", request_timeout=0.03)
    assert provider.submit("transcribe", audio, "key").status == "uncertain"
    time.sleep(0.2)
    assert fake_assembly.requests == []


def test_deadline_close_cannot_auto_reconnect_and_send_upload(fake_assembly, audio, monkeypatch):
    local_connection = provider_module.HTTPSConnection

    def racing_connection(host, *, timeout):
        connection = local_connection(host, timeout=timeout)
        original_headers = connection.endheaders
        def headers_after_socket_closed(*args, **kwargs):
            connection.close()
            original_headers(*args, **kwargs)
        connection.endheaders = headers_after_socket_closed
        return connection

    monkeypatch.setattr(provider_module, "HTTPSConnection", racing_connection)
    assert AssemblyAITranscriptionProvider("synthetic-key").submit("transcribe", audio, "key").status == "uncertain"
    assert fake_assembly.requests == []


@pytest.mark.parametrize("kwargs", [{"api_key": ""}, {"api_key": "synthetic\nsecret"},
    *[{"api_key": "synthetic-key", "request_timeout": value} for value in (0, 181, True, float("nan"), 10**1000)]])
def test_invalid_configuration_is_fixed_failure_without_network(monkeypatch, kwargs):
    def forbidden(*args, **kwargs):
        raise AssertionError("constructor must not open HTTP")
    monkeypatch.setattr(provider_module, "HTTPSConnection", forbidden)
    with pytest.raises(ValueError, match="^invalid_transcription_"):
        AssemblyAITranscriptionProvider(**kwargs)
    assert "synthetic-key" not in repr(AssemblyAITranscriptionProvider("synthetic-key"))


@pytest.mark.parametrize("target", [UPLOAD, CREATE], ids=["upload", "create"])
@pytest.mark.parametrize("body", [b"{broken", b"\xff", []], ids=["bad-json", "bad-utf8", "list"])
def test_invalid_receipt_never_causes_automatic_resubmit(fake_assembly, audio, target, body):
    fake_assembly.replies[target] = {"body": body}
    provider = AssemblyAITranscriptionProvider("synthetic-key")
    assert provider.submit("transcribe", audio, "key").status == "uncertain"
    assert provider.lookup("key") is None
    assert len(fake_assembly.requests) == (1 if target == UPLOAD else 2)


def test_source_change_during_upload_prevents_creation(fake_assembly, audio):
    def mutate_after_upload(key):
        if key == UPLOAD:
            with audio.open("ab") as handle:
                handle.write(b"source-changed")
    fake_assembly.on_request = mutate_after_upload
    result = AssemblyAITranscriptionProvider("synthetic-key").submit("transcribe", audio, "key")
    assert result.status == "uncertain"
    assert [request[0] for request in fake_assembly.requests] == [UPLOAD]


def ready_now(settings, job):
    db = connect(settings.db_path)
    with db:
        db.execute("UPDATE processing_stages SET next_poll_at=NULL WHERE job_id=?", (job,))
    db.close()


def test_persisted_task_id_survives_restart_and_only_gets_before_publication(client, settings, fake_assembly):
    phone, _, job = queued(client, settings)
    assert dispatch_once(settings, {"transcribe": AssemblyAITranscriptionProvider("synthetic-key")})
    before = stages(settings, job)["transcribe"]
    assert before["status"] == "waiting" and before["provider_task_id"] == TASK_ID
    assert before["attempts"] == 1
    ready_now(settings, job)
    assert dispatch_once(settings, {"transcribe": AssemblyAITranscriptionProvider("synthetic-key")})
    after = stages(settings, job)
    assert after["transcribe"]["status"] == "succeeded" and after["transcribe"]["attempts"] == 1
    assert after["summarize"]["status"] == "queued"
    note = client.get(f"/api/v1/notes/{job}", headers=auth(phone["token"])).json()
    assert note["summary_status"] == "pending"
    assert [request[0] for request in fake_assembly.requests] == [UPLOAD, CREATE, POLL]


def test_unknown_creation_restart_never_reuploads_or_creates_again(client, settings, fake_assembly):
    _, _, job = queued(client, settings)
    fake_assembly.replies[CREATE] = {"status": 500}
    assert dispatch_once(settings, {"transcribe": AssemblyAITranscriptionProvider("synthetic-key")})
    assert stages(settings, job)["transcribe"]["status"] == "uncertain"
    for _ in range(2):
        ready_now(settings, job)
        assert dispatch_once(settings, {"transcribe": AssemblyAITranscriptionProvider("synthetic-key")})
    assert stages(settings, job)["transcribe"]["status"] == "uncertain"
    assert [request[0] for request in fake_assembly.requests] == [UPLOAD, CREATE]


def test_crash_after_valid_creation_before_task_id_persisted_stays_uncertain(client, settings, fake_assembly):
    from server.processing import _claim, _safe_source
    _, _, job = queued(client, settings)
    provider = AssemblyAITranscriptionProvider("synthetic-key")
    db = connect(settings.db_path)
    try:
        item = _claim(db, {"transcribe": provider})
        result = provider.submit("transcribe", _safe_source(db, settings, item), item["idempotency_key"])
        assert result.task_id == TASK_ID
        # Simulate process death before _record_outcome could persist the ID.
        with db:
            db.execute("UPDATE processing_stages SET lease_expires_at='2000-01-01T00:00:00Z' WHERE id=?", (item["id"],))
    finally:
        db.close()
    assert dispatch_once(settings, {"transcribe": AssemblyAITranscriptionProvider("synthetic-key")})
    after = stages(settings, job)["transcribe"]
    assert after["status"] == "uncertain" and after["provider_task_id"] is None
    assert [request[0] for request in fake_assembly.requests] == [UPLOAD, CREATE]


def test_temporary_poll_failure_keeps_persisted_task_id_without_new_submission(client, settings, fake_assembly):
    _, _, job = queued(client, settings)
    provider = AssemblyAITranscriptionProvider("synthetic-key")
    assert dispatch_once(settings, {"transcribe": provider})
    fake_assembly.replies[POLL] = {"status": 503}
    ready_now(settings, job)
    assert dispatch_once(settings, {"transcribe": provider})
    waiting = stages(settings, job)["transcribe"]
    assert waiting["status"] == "waiting" and waiting["provider_task_id"] == TASK_ID
    fake_assembly.replies[POLL] = {}
    ready_now(settings, job)
    assert dispatch_once(settings, {"transcribe": AssemblyAITranscriptionProvider("synthetic-key")})
    assert stages(settings, job)["transcribe"]["status"] == "succeeded"
    assert [request[0] for request in fake_assembly.requests] == [UPLOAD, CREATE, POLL, POLL]
