from __future__ import annotations

import pytest

from app import summarizer as summary_module


class _FakeSummarizer(summary_module.Summarizer):
    def __init__(self, model: str) -> None:
        super().__init__(model, "meeting")
        self.calls: list[tuple[str, int | None]] = []

    def _chat(self, model, messages, num_predict, num_gpu):  # noqa: ANN001
        self.calls.append((model, num_gpu))
        return f"{model} 的结果"


@pytest.fixture()
def fast_gpu(monkeypatch):
    monkeypatch.setattr(
        summary_module, "gpu_info", lambda: {"available": True, "free_gb": 8.0}
    )


def test_run_only_retries_models_that_can_load(monkeypatch, fast_gpu) -> None:
    monkeypatch.setattr(
        summary_module, "usable_models", lambda timeout=5: {"qwen3.5:4b"}
    )
    bot = _FakeSummarizer("qwen3.5:9b")

    assert bot._run([{"role": "user", "content": "x"}], 64) == "qwen3.5:4b 的结果"
    assert bot.calls == [("qwen3.5:4b", None)]
    assert bot.active == ("qwen3.5:4b", None)


def test_run_reports_clearly_when_no_model_loads(monkeypatch, fast_gpu) -> None:
    monkeypatch.setattr(summary_module, "usable_models", lambda timeout=5: set())
    bot = _FakeSummarizer("qwen3.5:9b")

    with pytest.raises(summary_module.SummaryError) as excinfo:
        bot._run([{"role": "user", "content": "x"}], 64)

    assert "没有可加载的摘要模型" in str(excinfo.value)
    assert bot.calls == []


def test_run_keeps_all_candidates_when_ollama_unreachable(
    monkeypatch, fast_gpu
) -> None:
    monkeypatch.setattr(summary_module, "usable_models", lambda timeout=5: None)
    bot = _FakeSummarizer("qwen3.5:9b")

    assert bot._run([{"role": "user", "content": "x"}], 64) == "qwen3.5:9b 的结果"
    assert bot.calls == [("qwen3.5:9b", None)]


def test_availability_is_checked_once(monkeypatch, fast_gpu) -> None:
    calls = {"count": 0}

    def fake_usable(timeout: float = 5) -> set[str]:
        calls["count"] += 1
        return {"qwen3.5:9b", "qwen3.5:4b"}

    monkeypatch.setattr(summary_module, "usable_models", fake_usable)
    bot = _FakeSummarizer("qwen3.5:9b")

    bot._run([{"role": "user", "content": "x"}], 8)
    bot._run([{"role": "user", "content": "y"}], 8)

    assert calls["count"] == 1
