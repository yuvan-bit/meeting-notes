from __future__ import annotations

from http.client import HTTPConnection
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import io
import json
from pathlib import Path
import shutil
import socket
import subprocess
from threading import Thread
import time
from types import SimpleNamespace
import wave

import pytest

from server.config import Settings
from server.dispatcher import build_providers
from server.db import connect
from server.processing import dispatch_once
from server.providers import deepseek_transcription as module
from server.providers.deepseek_transcription import DeepSeekTranscriptionProvider

from .conftest import auth, complete, create_recording, pair, upload_all_chunks
from .test_deepseek_summary import fake_api
from .test_processing import queued, stages


def wav(path, seconds=0.25):
    path.parent.mkdir(parents=True, exist_ok=True)
    with wave.open(str(path), "wb") as out:
        out.setparams((1, 2, 16000, 0, "NONE", "not compressed"))
        out.writeframes(b"\x00\x00" * round(seconds * 16000))
    return path


@pytest.fixture
def source(settings):
    if not shutil.which("ffmpeg"):
        pytest.skip("ffmpeg is required for real audio decoding regression")
    return wav(settings.audio_dir / "synthetic.wav")


def provider(settings, monkeypatch):
    value = DeepSeekTranscriptionProvider(settings, "synthetic-key")
    calls = []
    def post(audio):
        with wave.open(io.BytesIO(audio), "rb") as handle:
            duration = round(handle.getnframes() * 1000 / handle.getframerate())
        calls.append(audio)
        return 200, json.dumps({"request_id": "synthetic-request", "duration_ms": duration,
                                "text": f"第{len(calls)}片合成转写。"}, ensure_ascii=False).encode(), None
    monkeypatch.setattr(value, "_post_once", post)
    return value, calls, post


def test_preparation_is_separate_from_http_and_completed_result_replays_without_api(settings, source, monkeypatch):
    value, calls, _ = provider(settings, monkeypatch)
    prepared = value.submit("transcribe", source, "safe-operation")
    assert prepared.status == "waiting" and calls == []
    result = value.poll(prepared.task_id)
    assert result.status == "succeeded" and result.text == "第1片合成转写。\n"
    timing = json.loads(result.files["transcript.json"])
    assert timing["timing_status"] == "not_provided" and timing["words"] == []
    assert timing["segment_timing_status"] == "audio_chunk_bounds_only"
    assert timing["segments"] == [{"start_ms": 0, "end_ms": 250, "text": "第1片合成转写。"}]
    source.unlink()  # Published output survives normal audio retention cleanup.
    restarted = DeepSeekTranscriptionProvider(settings, "synthetic-key")
    assert restarted.poll(prepared.task_id).text == result.text
    assert len(calls) == 1
    assert list((value._folder(prepared.task_id) / "parts").iterdir()) == []
    assert "synthetic-key" not in repr(value) + repr(result)


def test_m4a_longer_than_api_limit_every_frame_and_tail_survive_restart(settings, source, monkeypatch):
    wav(source, 142.24)
    m4a = source.with_suffix(".m4a")
    subprocess.run([shutil.which("ffmpeg"), "-nostdin", "-hide_banner", "-loglevel", "error", "-y",
                    "-i", str(source), "-c:a", "aac", str(m4a)], check=True, capture_output=True, timeout=20)
    value, calls, post = provider(settings, monkeypatch)
    prepared = value.submit("transcribe", m4a, "long-operation")
    assert prepared.status == "waiting" and calls == []
    first = value.poll(prepared.task_id)
    assert first.status == "waiting" and len(calls) == 1
    value = DeepSeekTranscriptionProvider(settings, "synthetic-key")
    monkeypatch.setattr(value, "_post_once", post)
    result = value.poll(prepared.task_id)
    assert result.status == "succeeded" and len(calls) == 2
    assert result.text == "第1片合成转写。\n第2片合成转写。\n"
    timing = json.loads(result.files["transcript.json"])
    segments = timing["segments"]
    assert len(segments) == 2 and segments[0]["end_ms"] == segments[1]["start_ms"]
    assert 142200 <= segments[-1]["end_ms"] <= 142400
    assert all(len(audio) < 8 * 1024**2 for audio in calls)
    assert value.poll(prepared.task_id).text == result.text and len(calls) == 2


def test_unknown_second_slice_never_repeats_first_or_unknown_after_restart(settings, source, monkeypatch):
    monkeypatch.setattr(module, "_PART_SECONDS", 0.15)
    value, calls, good_post = provider(settings, monkeypatch)
    prepared = value.submit("transcribe", source, "unknown-operation")
    assert value.poll(prepared.task_id).status == "waiting"
    def unknown(audio):
        calls.append(audio)
        raise TimeoutError("synthetic-private-body")
    monkeypatch.setattr(value, "_post_once", unknown)
    assert value.poll(prepared.task_id).status == "uncertain"
    for _ in range(2):
        value = DeepSeekTranscriptionProvider(settings, "synthetic-key")
        monkeypatch.setattr(value, "_post_once", good_post)
        assert value.lookup("unknown-operation").status == "uncertain"
        assert value.poll(prepared.task_id).status == "uncertain"
        assert value.submit("transcribe", source, "unknown-operation").status == "uncertain"
    assert len(calls) == 2


@pytest.mark.parametrize("status", [429, 503])
def test_definitive_busy_retries_same_slice_and_preserves_success(settings, source, monkeypatch, status):
    monkeypatch.setattr(module, "_PART_SECONDS", 0.15)
    value, calls, good_post = provider(settings, monkeypatch)
    prepared = value.submit("transcribe", source, "busy-operation")
    assert value.poll(prepared.task_id).status == "waiting"
    monkeypatch.setattr(value, "_post_once", lambda _: (status, b"", "33"))
    busy = value.poll(prepared.task_id)
    assert busy.status == "waiting" and busy.retry_after == 33
    monkeypatch.setattr(value, "_post_once", good_post)
    assert value.poll(prepared.task_id).status == "succeeded" and len(calls) == 2


def test_explicit_rejected_slice_retry_preserves_completed_parts(settings, source, monkeypatch):
    monkeypatch.setattr(module, "_PART_SECONDS", 0.15)
    value, calls, good_post = provider(settings, monkeypatch)
    prepared = value.submit("transcribe", source, "rejected-operation")
    assert value.poll(prepared.task_id).status == "waiting"
    monkeypatch.setattr(value, "_post_once", lambda _: (401, b"private-body", None))
    assert value.poll(prepared.task_id).status == "failed"
    monkeypatch.setattr(value, "_post_once", good_post)
    assert value.poll(prepared.task_id).status == "succeeded" and len(calls) == 2


@pytest.mark.parametrize("kind", ["outside", "missing", "empty", "bad-audio", "directory", "too-large", "decoder-missing"])
def test_invalid_source_never_posts(settings, source, monkeypatch, tmp_path, kind):
    value, calls, _ = provider(settings, monkeypatch)
    if kind == "outside":
        source = wav(tmp_path / "outside.wav")
    elif kind == "missing":
        source.unlink()
    elif kind == "empty":
        source.write_bytes(b"")
    elif kind == "bad-audio":
        source.write_bytes(b"not audio")
    elif kind == "directory":
        source = source.parent
    elif kind == "too-large":
        monkeypatch.setattr(module, "_MAX_SOURCE_BYTES", 2)
    elif kind == "decoder-missing":
        value._ffmpeg = None
    assert value.submit("transcribe", source, "invalid-operation").status == "failed"
    assert calls == []


@pytest.mark.parametrize("change", ["source", "slice", "state"])
def test_source_or_durable_state_changes_never_submit_again(settings, source, monkeypatch, change):
    value, calls, _ = provider(settings, monkeypatch)
    prepared = value.submit("transcribe", source, "changed-operation")
    folder = value._folder(prepared.task_id)
    if change == "source":
        source.write_bytes(source.read_bytes() + b"changed")
    elif change == "slice":
        (folder / "parts/00000.wav").write_bytes(b"changed")
    else:
        (folder / "state.json").write_text('{}', encoding="utf-8")
    assert value.poll(prepared.task_id).status in {"failed", "uncertain"}
    assert calls == []


def test_over_duration_rejected_instead_of_returning_truncated_audio(settings, source, monkeypatch):
    monkeypatch.setattr(module, "_MAX_DURATION_SECONDS", 0.1)
    value, calls, _ = provider(settings, monkeypatch)
    assert value.submit("transcribe", source, "duration-operation").status == "failed"
    assert calls == []
    key = value._key("duration-operation")
    assert list((value._folder(key) / "parts").iterdir()) == []


@pytest.mark.parametrize("phase,outputs", [("ready", ["already complete"]),
                                          ("done", []), ("submitting", ["already complete"])])
def test_corrupted_phase_output_count_is_uncertain_without_http(settings, source, monkeypatch, phase, outputs):
    value, calls, _ = provider(settings, monkeypatch)
    prepared = value.submit("transcribe", source, "phase-operation")
    folder = value._folder(prepared.task_id)
    state = value._load(folder)
    state.update(phase=phase, outputs=outputs)
    value._save(folder, state)
    assert value.poll(prepared.task_id).status == "uncertain"
    assert calls == []


def test_crash_after_submitting_journal_before_http_never_blindly_replays(settings, source, monkeypatch):
    value, calls, post = provider(settings, monkeypatch)
    prepared = value.submit("transcribe", source, "crash-operation")
    folder = value._folder(prepared.task_id)
    state = value._load(folder)
    state["phase"] = "submitting"
    value._save(folder, state)
    restarted = DeepSeekTranscriptionProvider(settings, "synthetic-key")
    monkeypatch.setattr(restarted, "_post_once", post)
    assert restarted.lookup("crash-operation").status == "uncertain"
    assert restarted.poll(prepared.task_id).status == "uncertain"
    assert calls == []


@pytest.mark.parametrize("bad", [None, "", "../path", "g" * 64, ["wrong"]])
def test_invalid_task_id_sends_nothing(settings, monkeypatch, bad):
    value, calls, _ = provider(settings, monkeypatch)
    assert value.poll(bad).status == "uncertain"
    assert calls == []


@pytest.fixture
def local_api(monkeypatch):
    state = SimpleNamespace(requests=[], status=200, body=None, headers={}, delay=0,
                            disconnect=False, trickle=0, declared_length=None)
    class Handler(BaseHTTPRequestHandler):
        def do_POST(self):
            raw = self.rfile.read(int(self.headers['Content-Length']))
            state.requests.append((self.path, dict(self.headers), raw))
            body = state.body if state.body is not None else json.dumps({"request_id": "safe-request",
                "text": "完整合成转写。", "duration_ms": 250}, ensure_ascii=False).encode()
            if state.delay:
                time.sleep(state.delay)
            if state.disconnect:
                self.connection.shutdown(socket.SHUT_RDWR)
                self.connection.close()
                return
            try:
                self.send_response(state.status)
                self.send_header("Content-Length", str(len(body) if state.declared_length is None else state.declared_length))
                for key, value in state.headers.items():
                    self.send_header(key, value)
                self.end_headers()
                if state.trickle:
                    for byte in body:
                        self.wfile.write(bytes([byte]))
                        self.wfile.flush()
                        time.sleep(state.trickle)
                else:
                    self.wfile.write(body)
            except OSError:
                pass
        def log_message(self, *args):
            pass
    server = ThreadingHTTPServer(('127.0.0.1', 0), Handler)
    server.daemon_threads = True
    thread = Thread(target=lambda: server.serve_forever(poll_interval=0.01), daemon=True)
    thread.start()
    def connection(host, *, timeout):
        assert host == 'api.deepseek.com'
        return HTTPConnection('127.0.0.1', server.server_port, timeout=timeout)
    monkeypatch.setattr(module, 'HTTPSConnection', connection)
    try:
        yield state
    finally:
        server.shutdown()
        server.server_close()
        thread.join(timeout=1)


def test_real_http_multipart_fixed_endpoint_only_audio_and_no_internal_metadata(settings, source, local_api, monkeypatch):
    monkeypatch.setenv('HTTPS_PROXY', 'http://127.0.0.1:1')
    value = DeepSeekTranscriptionProvider(settings, 'synthetic-key')
    prepared = value.submit('transcribe', source, 'internal-owner-and-operation')
    result = value.poll(prepared.task_id)
    assert result.status == 'succeeded' and result.text == '完整合成转写。\n'
    assert len(local_api.requests) == 1
    path, headers, body = local_api.requests[0]
    assert path == '/v1/tools/asr' and headers['Authorization'] == 'Bearer synthetic-key'
    assert 'multipart/form-data; boundary=' in headers['Content-Type']
    assert b'name="file"; filename="audio.wav"' in body and b'RIFF' in body
    assert b'internal-owner' not in body and source.name.encode() not in body
    assert 'Idempotency-Key' not in headers


@pytest.mark.parametrize('status', [302, 401, 429, 503, 504])
def test_http_error_bodies_not_exposed_and_redirect_not_followed(settings, source, local_api, status):
    local_api.status = status
    local_api.body = b'synthetic-private-error-and-key'
    local_api.headers = {'Location': 'http://127.0.0.1:1/do-not-follow'}
    value = DeepSeekTranscriptionProvider(settings, 'synthetic-key')
    prepared = value.submit('transcribe', source, f'http-{status}')
    result = value.poll(prepared.task_id)
    assert result.status == ('waiting' if status in {429, 503} else 'uncertain' if status == 504 else 'failed')
    assert 'synthetic-private' not in repr(result) and len(local_api.requests) == 1


@pytest.mark.parametrize("mode", ["timeout", "disconnect", "trickle", "incomplete", "invalid-json", "wrong-duration"])
def test_real_http_unknown_outcome_has_absolute_deadline_and_no_restart_replay(settings, source, local_api, mode):
    if mode == "timeout":
        local_api.delay = 0.3
    elif mode == "disconnect":
        local_api.disconnect = True
    elif mode == "trickle":
        local_api.trickle = 0.01
    elif mode == "incomplete":
        local_api.declared_length = 10000
    elif mode == "invalid-json":
        local_api.body = b"not-json-synthetic-private"
    else:
        local_api.body = json.dumps({"request_id": "safe-request", "duration_ms": 7000, "text": "private"}).encode()
    value = DeepSeekTranscriptionProvider(settings, "synthetic-key", request_timeout=0.1)
    prepared = value.submit("transcribe", source, "http-unknown")
    started = time.monotonic()
    result = value.poll(prepared.task_id)
    assert result.status == "uncertain" and time.monotonic() - started < 1
    restarted = DeepSeekTranscriptionProvider(settings, "synthetic-key")
    assert restarted.poll(prepared.task_id).status == "uncertain"
    assert len(local_api.requests) == 1 and "private" not in repr(result)


def test_configured_deepseek_audio_and_summary_publish_one_note_across_restart(client, settings, source, local_api, fake_api):
    # This goes through upload and durable dispatcher publication, while both
    # providers use local HTTP fixtures and no external credentials or calls.
    wav(source, 0.02)
    local_api.body = json.dumps({"request_id": "safe-request", "text": "完整合成转写。", "duration_ms": 20}, ensure_ascii=False).encode()
    raw = source.read_bytes()
    phone = pair(client, settings)
    rec = create_recording(client, phone["token"], raw)
    upload_all_chunks(client, phone["token"], rec, raw)
    job = complete(client, phone["token"], rec["recording_id"])["job_id"]
    configured = Settings.create(settings.data_dir, pairing_pepper=settings.pairing_pepper,
        transcription_provider="deepseek", transcription_api_key="synthetic-key",
        summary_provider="deepseek", summary_api_key="synthetic-key")
    assert dispatch_once(configured, build_providers(configured))
    assert stages(settings, job)["transcribe"]["status"] == "waiting"
    assert local_api.requests == []
    db = connect(settings.db_path)
    with db:
        db.execute("UPDATE processing_stages SET next_poll_at=NULL WHERE job_id=?", (job,))
    db.close()
    assert dispatch_once(configured, build_providers(configured))
    pending = client.get(f"/api/v1/notes/{job}", headers=auth(phone["token"])).json()
    assert pending["summary_status"] == "pending"
    assert dispatch_once(configured, build_providers(configured))
    ready = client.get(f"/api/v1/notes/{job}", headers=auth(phone["token"])).json()
    assert ready["summary_status"] == "ready" and ready["note_id"] == pending["note_id"]
    assert len(local_api.requests) == len(fake_api.requests) == 1
    assert fake_api.requests[0][2]["messages"][1]["content"] == "完整合成转写。\n"
    assert client.get("/api/v1/notes", headers=auth(phone["token"])).json()["total"] == 1


@pytest.mark.parametrize('with_task', [False, True])
@pytest.mark.parametrize('name', ['deepseek-transcribe-chunks-v1', 'deepseek-summary-long-v2'])
def test_durable_expired_retry_preserves_task_and_operation(client, settings, with_task, name):
    phone, rec, job = queued(client, settings)
    db = connect(settings.db_path)
    with db:
        db.execute("UPDATE jobs SET status='failed' WHERE id=?", (job,))
        db.execute("UPDATE processing_stages SET provider=?,status='failed',error='deadline_or_attempt_limit',provider_task_id=? WHERE job_id=? AND stage='transcribe'",
                   (name, 'a' * 64 if with_task else None, job))
    db.close()
    before = stages(settings, job)['transcribe']
    response = client.post(f'/api/v1/recordings/{rec}/processing/retry', headers=auth(phone['token']))
    assert response.status_code == (200 if with_task else 409)
    after = stages(settings, job)['transcribe']
    assert after['idempotency_key'] == before['idempotency_key'] and after['provider_task_id'] == before['provider_task_id']


@pytest.mark.parametrize('error', ['transcription_request_rejected', 'transcription_source_changed'])
def test_durable_retry_only_known_rejected_slice_can_resume(client, settings, error):
    phone, rec, job = queued(client, settings)
    task = 'b' * 64
    folder = settings.data_dir / 'processing-transcription' / task
    folder.mkdir(parents=True)
    (folder / 'state.json').write_text(json.dumps({'phase': 'failed', 'error': error}), encoding='utf-8')
    db = connect(settings.db_path)
    with db:
        db.execute("UPDATE jobs SET status='failed' WHERE id=?", (job,))
        db.execute("UPDATE processing_stages SET provider='deepseek-transcribe-chunks-v1',status='failed',error='provider_failed',provider_task_id=? WHERE job_id=? AND stage='transcribe'", (task, job))
    db.close()
    before = stages(settings, job)['transcribe']
    url = f'/api/v1/recordings/{rec}/processing'
    displayed = client.get(url, headers=auth(phone['token'])).json()
    mode = next(x['retry_mode'] for x in displayed['stages'] if x['stage'] == 'transcribe')
    assert mode == ('resume_existing' if error == 'transcription_request_rejected' else 'reconcile_required')
    response = client.post(url + '/retry', headers=auth(phone['token']))
    assert response.status_code == (200 if error == 'transcription_request_rejected' else 409)
    after = stages(settings, job)['transcribe']
    assert after['idempotency_key'] == before['idempotency_key'] and after['provider_task_id'] == task
