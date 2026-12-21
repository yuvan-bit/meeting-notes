from __future__ import annotations

from array import array
import json
import math
import os
from pathlib import Path
import shutil
import subprocess
import sys
from types import SimpleNamespace
import wave

import pytest

from server.db import connect
from server.processing import RemoteResult, dispatch_once
from server.providers import local_transcription as module
from server.providers.local_transcription import LocalTranscriptionProvider
from server.uploads import upload_lock

from .conftest import auth, complete, create_recording, pair, upload_all_chunks
from .test_processing import stages


def wav(path, seconds=0.25, amplitude=1000):
    path.parent.mkdir(parents=True, exist_ok=True)
    samples = array("h", (round(amplitude * math.sin(index * 0.23))
                          for index in range(round(seconds * 16000))))
    if sys.byteorder != "little":
        samples.byteswap()
    with wave.open(str(path), "wb") as output:
        output.setparams((1, 2, 16000, 0, "NONE", "not compressed"))
        output.writeframes(samples.tobytes())
    return path


@pytest.fixture
def model_dir(tmp_path):
    path = tmp_path / "local-model"
    path.mkdir()
    (path / "model.int8.onnx").write_bytes(b"synthetic-model-not-used")
    (path / "tokens.txt").write_text("synthetic 0\n", encoding="utf-8")
    return path


@pytest.fixture
def source(settings):
    if not shutil.which("ffmpeg"):
        pytest.skip("ffmpeg required for actual full-audio decode regression")
    return wav(settings.audio_dir / "synthetic-local.wav")


def provider(settings, model_dir, monkeypatch):
    value = LocalTranscriptionProvider(settings, model_dir=model_dir)
    calls = []
    def recognize(path):
        calls.append(path.name)
        assert 0 < len(module._read_pcm(path)) <= module._PART_SECONDS * 16000 + 4096
        return f"第{len(calls)}片合成转写。"
    monkeypatch.setattr(value, "_recognize", recognize)
    return value, calls, recognize


def test_prepare_is_separate_and_success_replays_after_source_and_model_retention(settings, source, model_dir, monkeypatch):
    value, calls, _ = provider(settings, model_dir, monkeypatch)
    prepared = value.submit("transcribe", source, "local-operation")
    assert prepared.status == "waiting" and calls == []
    result = value.poll(prepared.task_id)
    assert result.status == "succeeded" and result.text == "第1片合成转写。\n"
    timing = json.loads(result.files["transcript.json"])
    assert timing["timing_status"] == "not_provided" and timing["words"] == []
    assert timing["segment_timing_status"] == "audio_chunk_bounds_only"
    assert timing["segments"] == [{"start_ms": 0, "end_ms": 250, "text": "第1片合成转写。"}]
    source.unlink()
    shutil.rmtree(model_dir)
    restarted = LocalTranscriptionProvider(settings, model_dir)
    assert restarted.poll(prepared.task_id).text == result.text
    assert restarted.lookup("local-operation").text == result.text
    assert calls == ["00000.wav"]
    assert list((value._folder(prepared.task_id) / "parts").iterdir()) == []


def test_real_long_m4a_every_frame_tail_and_completed_slices_survive_restarts(settings, source, model_dir, monkeypatch):
    wav(source, 142.24)
    m4a = source.with_suffix(".m4a")
    subprocess.run([shutil.which("ffmpeg"), "-nostdin", "-hide_banner", "-loglevel", "error", "-y",
                    "-i", str(source), "-c:a", "aac", str(m4a)], check=True, capture_output=True, timeout=20)
    value, calls, recognize = provider(settings, model_dir, monkeypatch)
    prepared = value.submit("transcribe", m4a, "long-local-operation")
    assert prepared.status == "waiting" and not calls
    result = prepared
    for index in range(5):
        value = LocalTranscriptionProvider(settings, model_dir)
        monkeypatch.setattr(value, "_recognize", recognize)
        assert value.lookup("long-local-operation").status == "waiting"
        result = value.poll(prepared.task_id)
        assert len(calls) == index + 1
        assert result.status == ("succeeded" if index == 4 else "waiting")
    assert calls == [f"{index:05d}.wav" for index in range(5)]
    assert result.text.endswith("第5片合成转写。\n")
    segments = json.loads(result.files["transcript.json"])["segments"]
    assert len(segments) == 5
    assert all(left["end_ms"] == right["start_ms"] for left, right in zip(segments, segments[1:]))
    assert 142200 <= segments[-1]["end_ms"] <= 142400
    assert value.poll(prepared.task_id).text == result.text and len(calls) == 5


def test_interrupted_native_compute_retries_only_current_slice(settings, source, model_dir, monkeypatch):
    # Older FFmpeg versions keep a 0.25s WAV in one packet. Give their
    # segmenter enough packets to exercise an actual two-slice recovery.
    wav(source, 1.5)
    monkeypatch.setattr(module, "_PART_SECONDS", 1)
    value, calls, recognize = provider(settings, model_dir, monkeypatch)
    prepared = value.submit("transcribe", source, "interrupted-local-operation")
    assert len(value._load(value._folder(prepared.task_id))["parts"]) == 2
    assert value.poll(prepared.task_id).status == "waiting" and len(calls) == 1
    def crash(path):
        raise KeyboardInterrupt("synthetic interruption")
    monkeypatch.setattr(value, "_recognize", crash)
    with pytest.raises(KeyboardInterrupt):
        value.poll(prepared.task_id)
    assert value._load(value._folder(prepared.task_id))["phase"] == "recognizing"
    restarted = LocalTranscriptionProvider(settings, model_dir)
    monkeypatch.setattr(restarted, "_recognize", recognize)
    assert restarted.lookup("interrupted-local-operation").status == "waiting"
    result = restarted.poll(prepared.task_id)
    assert result.status == "succeeded"
    assert calls == ["00000.wav", "00001.wav"]
    assert result.text == "第1片合成转写。\n第2片合成转写。\n"


def test_crash_after_durable_output_does_not_repeat_successful_slice(settings, source, model_dir, monkeypatch):
    wav(source, 1.5)
    monkeypatch.setattr(module, "_PART_SECONDS", 1)
    value, calls, recognize = provider(settings, model_dir, monkeypatch)
    prepared = value.submit("transcribe", source, "durable-local-operation")
    assert len(value._load(value._folder(prepared.task_id))["parts"]) == 2
    original_save = value._save
    def save_then_crash(folder, state):
        original_save(folder, state)
        if len(state["outputs"]) == 1:
            raise KeyboardInterrupt()
    monkeypatch.setattr(value, "_save", save_then_crash)
    with pytest.raises(KeyboardInterrupt):
        value.poll(prepared.task_id)
    restarted = LocalTranscriptionProvider(settings, model_dir)
    monkeypatch.setattr(restarted, "_recognize", recognize)
    assert restarted.poll(prepared.task_id).status == "succeeded"
    assert calls == ["00000.wav", "00001.wav"]


def test_bounded_compute_failures_and_explicit_retry_keep_successes(settings, source, model_dir, monkeypatch, capsys):
    wav(source, 1.5)
    monkeypatch.setattr(module, "_PART_SECONDS", 1)
    value, calls, recognize = provider(settings, model_dir, monkeypatch)
    prepared = value.submit("transcribe", source, "failed-local-operation")
    assert len(value._load(value._folder(prepared.task_id))["parts"]) == 2
    assert value.poll(prepared.task_id).status == "waiting"
    def fail(path):
        raise subprocess.TimeoutExpired("synthetic-private-path", 120, stderr=b"synthetic-private-body")
    monkeypatch.setattr(value, "_recognize", fail)
    for expected in ["waiting", "waiting", "failed"]:
        result = value.poll(prepared.task_id)
        assert result.status == expected and result.error_code == "local_transcription_inference_failed"
    restarted = LocalTranscriptionProvider(settings, model_dir)
    monkeypatch.setattr(restarted, "_recognize", recognize)
    assert restarted.poll(prepared.task_id).status == "succeeded"
    assert calls == ["00000.wav", "00001.wav"]
    assert "synthetic-private" not in repr(result) + capsys.readouterr().out + capsys.readouterr().err


@pytest.mark.parametrize("amplitude", [0, 1, 2])
def test_digital_or_near_digital_silence_never_runs_model_or_publishes_note(settings, source, model_dir, monkeypatch, amplitude):
    wav(source, amplitude=amplitude)
    value, calls, _ = provider(settings, model_dir, monkeypatch)
    prepared = value.submit("transcribe", source, "silent-local-operation")
    result = value.poll(prepared.task_id)
    assert result.status == "failed" and result.error_code == "transcription_no_speech"
    assert calls == [] and result.text is None and result.files is None
    assert value.poll(prepared.task_id).error_code == "transcription_no_speech"


@pytest.mark.parametrize("text", ["", "  ", "<|zh|><|NEUTRAL|><|Speech|>", "...，。"])
def test_empty_and_event_only_recognition_is_not_success(settings, source, model_dir, monkeypatch, text):
    value = LocalTranscriptionProvider(settings, model_dir)
    monkeypatch.setattr(value, "_recognize", lambda _: text)
    prepared = value.submit("transcribe", source, "empty-local-operation")
    result = value.poll(prepared.task_id)
    assert result.status == "failed" and result.error_code == "transcription_no_speech"


def test_empty_middle_slice_keeps_real_time_range_and_tail(settings, source, model_dir, monkeypatch):
    wav(source, 0.5)
    monkeypatch.setattr(module, "_PART_SECONDS", 0.15)
    value = LocalTranscriptionProvider(settings, model_dir)
    output = iter(["开始", "", "结尾"])
    monkeypatch.setattr(value, "_recognize", lambda _: next(output))
    result = value.submit("transcribe", source, "middle-local-operation")
    task = result.task_id
    for _ in range(3):
        result = value.poll(task)
    assert result.status == "succeeded" and result.text == "开始\n结尾\n"
    segments = json.loads(result.files["transcript.json"])["segments"]
    assert len(segments) == 3 and segments[1]["text"] == "" and segments[-1]["end_ms"] == 500


@pytest.mark.parametrize("kind", ["outside", "missing", "empty", "bad-audio", "directory",
                                  "too-large", "decoder-missing", "model-missing"])
def test_invalid_source_never_recognizes(settings, source, model_dir, monkeypatch, tmp_path, kind):
    value, calls, _ = provider(settings, model_dir, monkeypatch)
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
    elif kind == "model-missing":
        (model_dir / "model.int8.onnx").unlink()
    assert value.submit("transcribe", source, "bad-local-operation").status == "failed"
    assert calls == []


@pytest.mark.parametrize("kind", ["source", "source-same-identity", "part", "model"])
def test_source_model_or_slice_change_stops_remaining_work(settings, source, model_dir, monkeypatch, kind):
    value, calls, _ = provider(settings, model_dir, monkeypatch)
    prepared = value.submit("transcribe", source, "changed-local-operation")
    target = source if kind.startswith("source") else (model_dir / "model.int8.onnx" if kind == "model"
             else value._folder(prepared.task_id) / "parts/00000.wav")
    before = target.stat()
    raw = bytearray(target.read_bytes())
    raw[-1] ^= 1
    target.write_bytes(raw)
    if kind == "source-same-identity":
        os.utime(target, ns=(before.st_atime_ns, before.st_mtime_ns))
    result = value.poll(prepared.task_id)
    assert result.status == "failed" and calls == []
    assert value.poll(prepared.task_id).status == "failed" and calls == []


@pytest.mark.parametrize("change", ["json", "operation", "ready-complete", "done-incomplete", "recognizing-complete",
                                    "path", "parts", "hash", "failures"])
def test_corrupt_journal_fails_without_computing_or_index_error(settings, source, model_dir, monkeypatch, change):
    value, calls, _ = provider(settings, model_dir, monkeypatch)
    prepared = value.submit("transcribe", source, "journal-local-operation")
    folder = value._folder(prepared.task_id)
    state = value._load(folder)
    if change == "json":
        (folder / "state.json").write_text("{", encoding="utf-8")
    else:
        if change.endswith("complete"):
            state["phase"] = change.split("-")[0]
            state["outputs"] = [] if change == "done-incomplete" else ["already complete"]
        elif change == "operation":
            state["operation_sha256"] = "0" * 64
        elif change == "path":
            state["source"] = "../outside.wav"
        elif change == "parts":
            state["parts"][0]["name"] = "../elsewhere.wav"
        elif change == "hash":
            state["model_sha256"] = ["bad", "bad"]
        elif change == "failures":
            state["failures"] = True
        value._save(folder, state)
    assert value.poll(prepared.task_id).status == "failed" and calls == []
    assert value.lookup("journal-local-operation").status == "failed"


@pytest.mark.parametrize("target_kind", ["source", "audio-parent", "journal", "parts", "model"])
def test_symlink_source_parent_journal_parts_or_model_are_rejected(settings, source, model_dir, monkeypatch, target_kind):
    value, calls, _ = provider(settings, model_dir, monkeypatch)
    prepared = value.submit("transcribe", source, "symlink-local-operation")
    folder = value._folder(prepared.task_id)
    if target_kind == "source":
        target = source
    elif target_kind == "audio-parent":
        target = settings.audio_dir
    elif target_kind == "journal":
        target = folder / "state.json"
    elif target_kind == "parts":
        target = folder / "parts"
    else:
        target = model_dir / "model.int8.onnx"
    moved = target.with_name(target.name + "-actual")
    target.rename(moved)
    try:
        target.symlink_to(moved, target_is_directory=moved.is_dir())
    except OSError:
        moved.rename(target)
        pytest.skip("OS does not permit symlink creation")
    assert value.poll(prepared.task_id).status == "failed" and calls == []


def test_duration_limit_rejects_instead_of_succeeding_with_truncation(settings, source, model_dir, monkeypatch):
    monkeypatch.setattr(module, "_MAX_DURATION_SECONDS", 0.1)
    value, calls, _ = provider(settings, model_dir, monkeypatch)
    assert value.submit("transcribe", source, "overlong-local-operation").status == "failed"
    assert calls == []
    folder = value._folder(value._key("overlong-local-operation"))
    assert list((folder / "parts").iterdir()) == []
    assert value._load(folder)["phase"] == "preparing"


def test_same_operation_cannot_switch_source_and_busy_lock_does_not_run_model(settings, source, model_dir, monkeypatch):
    value, calls, _ = provider(settings, model_dir, monkeypatch)
    prepared = value.submit("transcribe", source, "locked-local-operation")
    another = wav(source.with_name("another.wav"))
    assert value.submit("transcribe", another, "locked-local-operation").status == "failed"
    with upload_lock(settings, "local-transcribe:" + prepared.task_id):
        assert value.poll(prepared.task_id).status == "waiting"
    assert calls == [] and value.poll(prepared.task_id).status == "succeeded"


@pytest.mark.parametrize("bad", [None, "", "../path", "g" * 64, ["wrong"]])
def test_invalid_task_and_missing_journal_do_not_compute(settings, model_dir, monkeypatch, bad):
    value, calls, _ = provider(settings, model_dir, monkeypatch)
    assert value.poll(bad).status == "failed" and calls == []
    assert value.poll("a" * 64).error_code == "local_transcription_state_missing"
    missing = value.lookup("no-local-operation")
    assert missing.status == "retry" and missing.task_id is None


def test_real_subprocess_command_is_fixed_bounded_and_thread_limited(settings, source, model_dir, monkeypatch):
    value = LocalTranscriptionProvider(settings, model_dir, request_timeout=99)
    prepared = value.submit("transcribe", source, "worker-local-operation")
    part = value._folder(prepared.task_id) / "parts/00000.wav"
    calls = []
    def run(arguments, **kwargs):
        calls.append((arguments, kwargs))
        assert arguments[:4] == [sys.executable, "-m", "server.providers.local_transcription", "--worker"]
        assert arguments[4:7] == [str(model_dir / "model.int8.onnx"), str(model_dir / "tokens.txt"), str(part)]
        assert kwargs["timeout"] == 99 and kwargs["check"] is True
        assert kwargs["env"]["OMP_NUM_THREADS"] == kwargs["env"]["OPENBLAS_NUM_THREADS"] == "1"
        assert kwargs["stdout"] == kwargs["stderr"] == subprocess.DEVNULL
        assert arguments[-1] == str(os.getpid())
        Path(arguments[-2]).write_text(json.dumps({"text": "合成识别结果"}), encoding="utf-8")
    monkeypatch.setattr(module.subprocess, "run", run)
    assert value._recognize(part) == "合成识别结果" and len(calls) == 1
    assert not (part.parent.parent / "recognition.json").exists()


def test_worker_calls_official_cpu_api_with_normalized_float_array(source, model_dir, monkeypatch, tmp_path):
    received = {}
    stream = SimpleNamespace(result=SimpleNamespace(text="合成识别结果"))
    def accept(rate, samples):
        assert rate == 16000 and isinstance(samples, array) and samples.typecode == "f"
        assert len(samples) == 4000 and 0 < max(samples) < 1 and min(samples) > -1
        received["waveform"] = True
    stream.accept_waveform = accept
    def create(**kwargs):
        assert kwargs == {"model": str(model_dir / "model.int8.onnx"), "tokens": str(model_dir / "tokens.txt"),
                          "num_threads": 1, "sample_rate": 16000, "provider": "cpu",
                          "language": "auto", "use_itn": True, "debug": False}
        return SimpleNamespace(create_stream=lambda: stream, decode_stream=lambda actual: received.update(decoded=actual is stream))
    monkeypatch.setitem(sys.modules, "sherpa_onnx", SimpleNamespace(OfflineRecognizer=SimpleNamespace(from_sense_voice=create)))
    result = tmp_path / "worker-result.json"
    module._worker(model_dir / "model.int8.onnx", model_dir / "tokens.txt", source, result)
    assert received == {"waveform": True, "decoded": True}
    assert json.loads(result.read_text(encoding="utf-8")) == {"text": "合成识别结果"}


def test_interrupted_preparation_journal_recovers_full_audio_before_recognizing(settings, source, model_dir, monkeypatch):
    value, calls, recognize = provider(settings, model_dir, monkeypatch)
    real_run = module.subprocess.run
    def interrupted_decode(arguments, **kwargs):
        # A partial derived WAV exists when the process disappears.
        partial = value._folder(value._key("preparing-local-operation")) / "parts/00000.wav"
        partial.write_bytes(b"partial-derived-audio")
        raise KeyboardInterrupt()
    monkeypatch.setattr(module.subprocess, "run", interrupted_decode)
    with pytest.raises(KeyboardInterrupt):
        value.submit("transcribe", source, "preparing-local-operation")
    folder = value._folder(value._key("preparing-local-operation"))
    assert value._load(folder)["phase"] == "preparing"
    monkeypatch.setattr(module.subprocess, "run", real_run)
    restarted = LocalTranscriptionProvider(settings, model_dir)
    monkeypatch.setattr(restarted, "_recognize", recognize)
    lookup = restarted.lookup("preparing-local-operation")
    assert lookup.status == "waiting"
    assert restarted.poll(lookup.task_id).status == "waiting" and calls == []
    result = restarted.poll(lookup.task_id)
    assert result.status == "succeeded" and calls == ["00000.wav"]
    assert json.loads(result.files["transcript.json"])["segments"][-1]["end_ms"] == 250


def test_global_engine_lock_limits_different_recordings_without_consuming_retry(settings, source, model_dir, monkeypatch):
    value, calls, _ = provider(settings, model_dir, monkeypatch)
    prepared = value.submit("transcribe", source, "engine-busy-local-operation")
    with upload_lock(settings, "local-sensevoice-engine"):
        busy = value.poll(prepared.task_id)
        assert busy.status == "waiting" and calls == []
        state = value._load(value._folder(prepared.task_id))
        assert state["phase"] == "ready" and state["failures"] == 0
    assert value.poll(prepared.task_id).status == "succeeded" and len(calls) == 1


@pytest.mark.parametrize("kind", ["timeout", "crash", "bad-json", "oversize", "null-text"])
def test_worker_failure_does_not_accept_partial_or_invalid_result(settings, source, model_dir, monkeypatch, kind):
    value = LocalTranscriptionProvider(settings, model_dir)
    prepared = value.submit("transcribe", source, "bad-worker-local-operation")
    def run(arguments, **kwargs):
        result = Path(arguments[-2])
        if kind in {"timeout", "crash"}:
            result.write_text('{"text":"partial"}', encoding="utf-8")
            if kind == "timeout":
                raise subprocess.TimeoutExpired("safe-worker", 120)
            raise subprocess.CalledProcessError(1, "safe-worker")
        if kind == "bad-json":
            result.write_bytes(b"{")
        elif kind == "oversize":
            result.write_bytes(b"x" * (module._MAX_PART_TEXT_BYTES + 129))
        else:
            result.write_bytes(b'{"text":null}')
    monkeypatch.setattr(module.subprocess, "run", run)
    result = value.poll(prepared.task_id)
    assert result.status == "waiting" and result.error_code == "local_transcription_inference_failed"
    folder = value._folder(prepared.task_id)
    assert value._load(folder)["outputs"] == [] and not (folder / "recognition.json").exists()


@pytest.mark.parametrize("kind", ["source", "part", "model"])
def test_change_during_last_slice_cannot_be_published_as_complete(settings, source, model_dir, monkeypatch, kind):
    value = LocalTranscriptionProvider(settings, model_dir)
    prepared = value.submit("transcribe", source, "during-local-operation")
    def recognize(part):
        target = source if kind == "source" else model_dir / "model.int8.onnx" if kind == "model" else part
        target.write_bytes(target.read_bytes() + b"changed-during-local-inference")
        return "不得发布的合成结果"
    monkeypatch.setattr(value, "_recognize", recognize)
    result = value.poll(prepared.task_id)
    assert result.status == "failed" and result.text is None
    assert value._load(value._folder(prepared.task_id))["outputs"] == []


def test_dispatch_recovery_without_initial_journal_then_local_transcript_summary_publish_one_note(client, settings, source, model_dir, monkeypatch):
    # Shared upload fixtures intentionally cap recordings at 1KiB.
    wav(source, 0.02)
    phone = pair(client, settings)
    raw = source.read_bytes()
    rec = create_recording(client, phone["token"], raw)
    upload_all_chunks(client, phone["token"], rec, raw)
    job = complete(client, phone["token"], rec["recording_id"])["job_id"]
    value, calls, recognize = provider(settings, model_dir, monkeypatch)
    db = connect(settings.db_path)
    try:
        with db:
            db.execute("UPDATE processing_stages SET provider=?,status='uncertain',attempts=1,attempt_id='synthetic-interrupted-attempt' "
                       "WHERE job_id=? AND stage='transcribe'",
                       (value.name, job))
        providers = {"transcribe": value}
        assert dispatch_once(settings, providers)
        assert stages(settings, job)["transcribe"]["status"] == "retry"
        with db:
            db.execute("UPDATE processing_stages SET next_poll_at=NULL WHERE job_id=?", (job,))
        assert dispatch_once(settings, providers)
        assert stages(settings, job)["transcribe"]["status"] == "waiting" and calls == []
        with db:
            db.execute("UPDATE processing_stages SET next_poll_at=NULL WHERE job_id=?", (job,))
        restarted = LocalTranscriptionProvider(settings, model_dir)
        monkeypatch.setattr(restarted, "_recognize", recognize)
        assert dispatch_once(settings, {"transcribe": restarted})
        pending = client.get(f"/api/v1/notes/{job}", headers=auth(phone["token"])).json()
        assert pending["summary_status"] == "pending"
        assert stages(settings, job)["summarize"]["status"] == "queued"
        class Summary:
            name = "synthetic-local-summary"
            def submit(self, stage, path, operation):
                assert stage == "summarize"
                assert path.read_text(encoding="utf-8") == "第1片合成转写。\n"
                return RemoteResult("succeeded", text="# 合成纪要\n\n## 一句话概括\n仅测试材料。\n")
        assert dispatch_once(settings, {"summarize": Summary()})
        ready = client.get(f"/api/v1/notes/{job}", headers=auth(phone["token"])).json()
        assert ready["summary_status"] == "ready" and ready["note_id"] == pending["note_id"]
        assert client.get("/api/v1/notes", headers=auth(phone["token"])).json()["total"] == 1
        assert all(row["status"] == "succeeded" for row in stages(settings, job).values())
        assert calls == ["00000.wav"]
    finally:
        db.close()


@pytest.mark.parametrize("timeout", [0, -1, 211, True, float("nan"), float("inf"), "120"])
def test_timeout_configuration_is_bounded(settings, model_dir, timeout):
    with pytest.raises(ValueError, match="invalid_local_transcription_timeout"):
        LocalTranscriptionProvider(settings, model_dir, request_timeout=timeout)
