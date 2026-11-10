from __future__ import annotations

import inspect
from pathlib import Path

import pytest

from app import pipeline
from app.pipeline import (
    PipelineError,
    PipelinePaused,
    _prepare_transcription,
    load_pause_state,
    run_pipeline,
    save_pause_state,
)
from app.transcriber import Segment


def _segments() -> list[Segment]:
    return [
        Segment(0, 1200, "speaker0", "第一句话"),
        Segment(1200, 2600, "speaker0", "第二句话"),
    ]


def test_pause_state_roundtrip(tmp_path: Path) -> None:
    path = tmp_path / "state.json"
    save_pause_state(
        path,
        {
            "job_id": "job_1",
            "duration_s": 2.6,
            "segments": [item.to_dict() for item in _segments()],
        },
    )
    data = load_pause_state(path)
    assert data["version"] == 1
    assert data["segments"][1]["text"] == "第二句话"
    assert data["updated_at"]


def test_invalid_pause_state_raises(tmp_path: Path) -> None:
    path = tmp_path / "bad.json"
    path.write_text("{}", encoding="utf-8")
    with pytest.raises(PipelineError):
        load_pause_state(path)


def test_stage_pause_writes_state_without_duplicating_asr(
    monkeypatch, tmp_path: Path
) -> None:
    source = tmp_path / "input.m4a"
    source.write_bytes(b"fake")
    work_dir = tmp_path / "work"
    work_dir.mkdir()
    state_path = tmp_path / "prefetch" / "pause_state.json"
    calls = []

    monkeypatch.setattr(pipeline, "probe_duration", lambda path: 2.6)
    monkeypatch.setattr(
        pipeline, "convert_to_wav", lambda src, dst: calls.append("convert")
    )

    def fake_transcribe(wav, hotwords, device, work, report, chunks=None):
        calls.append("asr")
        return _segments(), "cuda", 1, "funasr"

    monkeypatch.setattr(pipeline, "_transcribe_in_worker", fake_transcribe)

    with pytest.raises(PipelinePaused) as caught:
        _prepare_transcription(
            source,
            work_dir,
            "job_1",
            "",
            "auto",
            "auto",
            lambda fraction, message: None,
            yield_check=lambda: True,
            resume_state=None,
            pause_state_path=state_path,
        )
    assert caught.value.state_path == state_path
    assert calls == ["convert", "asr"]
    state = load_pause_state(state_path)
    assert state["job_id"] == "job_1"
    assert state["duration_s"] == 2.6
    assert state["segments"][0]["text"] == "第一句话"


def test_resume_skips_probe_convert_and_asr(monkeypatch, tmp_path: Path) -> None:
    source = tmp_path / "input.m4a"
    source.write_bytes(b"fake")
    work_dir = tmp_path / "work"
    work_dir.mkdir()
    state_path = tmp_path / "pause_state.json"
    save_pause_state(
        state_path,
        {
            "job_id": "job_1",
            "duration_s": 2.6,
            "asr_device": "cuda",
            "asr_chunks": 1,
            "asr_engine": "funasr",
            "content_type": "meeting",
            "warnings": ["原警告"],
            "segments": [item.to_dict() for item in _segments()],
        },
    )

    def fail(*args, **kwargs):
        raise AssertionError("恢复时不应重新转写")

    monkeypatch.setattr(pipeline, "probe_duration", fail)
    monkeypatch.setattr(pipeline, "convert_to_wav", fail)
    monkeypatch.setattr(pipeline, "_transcribe_in_worker", fail)

    segments, device, chunks, engine, duration, warnings, content_type = (
        _prepare_transcription(
            source,
            work_dir,
            "job_1",
            "",
            "auto",
            "auto",
            lambda fraction, message: None,
            yield_check=None,
            resume_state=state_path,
            pause_state_path=state_path,
        )
    )
    assert [item.text for item in segments] == ["第一句话", "第二句话"]
    assert device == "cuda"
    assert chunks == 1
    assert engine == "funasr"
    assert duration == 2.6
    assert content_type == "meeting"
    assert "原警告" in warnings
    assert any("恢复" in item for item in warnings)


def test_default_pipeline_behavior_has_no_yield() -> None:
    signature = inspect.signature(run_pipeline)
    assert signature.parameters["yield_check"].default is None
    assert signature.parameters["resume_state"].default is None
    assert signature.parameters["pause_state_path"].default is None
