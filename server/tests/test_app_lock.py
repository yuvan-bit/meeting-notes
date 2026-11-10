from __future__ import annotations

import pytest

from app import locks
from app.locks import ProcessingBusy, is_processing, processing_lock


def test_processing_lock_is_exclusive(monkeypatch, tmp_path) -> None:
    # 本机计划任务可能正在转写会议；测试使用独立锁文件，避免互相干扰。
    monkeypatch.setattr(locks, "LOCK_PATH", tmp_path / "processing.lock")
    assert not is_processing()
    with processing_lock():
        assert is_processing()
        with pytest.raises(ProcessingBusy):
            with processing_lock(blocking=False):
                pass
    assert not is_processing()


def test_run_pipeline_wrapper_holds_lock(monkeypatch, tmp_path) -> None:
    from app import pipeline

    monkeypatch.setattr(locks, "LOCK_PATH", tmp_path / "processing.lock")
    seen: dict[str, bool] = {}

    def fake_pipeline(input_path, **kwargs):
        seen["busy"] = is_processing()
        return "done"

    monkeypatch.setattr(pipeline, "_run_pipeline", fake_pipeline)
    assert pipeline.run_pipeline("ignored.wav") == "done"
    assert seen["busy"] is True
    assert not is_processing()
