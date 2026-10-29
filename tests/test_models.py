from __future__ import annotations

from pathlib import Path

import pytest

from app import models
from app.cloud import agent as cloud_agent


def _make_model(root: Path, repo: str, marker: str = "config.yaml") -> Path:
    """root 是 modelscope 缓存根目录，其下直接是 models/。"""

    snapshot = root / "models" / repo.replace("/", "--") / "snapshots" / "master"
    snapshot.mkdir(parents=True)
    (snapshot / marker).write_text("model: Paraformer\n", encoding="utf-8")
    return snapshot


@pytest.fixture()
def isolated_cache(tmp_path: Path, monkeypatch) -> Path:
    """把模型缓存指到临时目录，避免读到本机真实缓存。"""

    cache_root = tmp_path / "modelscope"
    monkeypatch.setattr(models.config, "MODEL_DIR", tmp_path / "models")
    monkeypatch.setenv("MODELSCOPE_CACHE", str(cache_root))
    return cache_root


def test_resolve_model_dir_uses_local_snapshot(isolated_cache: Path) -> None:
    snapshot = _make_model(isolated_cache, models._FALLBACK_ALIASES["fsmn-vad"])
    assert models.resolve_model_dir("fsmn-vad") == str(snapshot)


def test_resolve_model_dir_falls_back_to_alias(isolated_cache: Path) -> None:
    assert models.resolve_model_dir("ct-punc") == "ct-punc"


def test_resolve_model_dir_accepts_direct_path(tmp_path: Path) -> None:
    target = tmp_path / "custom-model"
    target.mkdir()
    (target / "configuration.json").write_text("{}", encoding="utf-8")
    assert models.resolve_model_dir(str(target)) == str(target)


def test_resolve_model_dir_requires_model_marker(isolated_cache: Path) -> None:
    empty = (
        isolated_cache
        / "models"
        / models._FALLBACK_ALIASES["cam++"].replace("/", "--")
        / "snapshots"
        / "master"
    )
    empty.mkdir(parents=True)
    assert models.resolve_model_dir("cam++") == "cam++"


def test_unresolved_models_reports_missing_cache_entries(
    isolated_cache: Path, monkeypatch
) -> None:
    _make_model(isolated_cache, models._FALLBACK_ALIASES["paraformer-zh"])
    monkeypatch.setattr(models.config, "ASR_MODEL", "paraformer-zh")
    monkeypatch.setattr(models.config, "VAD_MODEL", "fsmn-vad")
    monkeypatch.setattr(models.config, "PUNC_MODEL", "ct-punc")
    monkeypatch.setattr(models.config, "SPK_MODEL", "cam++")
    assert models.unresolved_models() == ["fsmn-vad", "ct-punc", "cam++"]


def test_network_error_detection() -> None:
    assert cloud_agent._is_network_error(OSError("[Errno 11001] getaddrinfo failed"))
    wrapped = RuntimeError("模型加载失败")
    wrapped.__cause__ = ConnectionResetError("connection reset by peer")
    assert cloud_agent._is_network_error(wrapped)
    assert not cloud_agent._is_network_error(RuntimeError("没有识别到任何语音内容。"))


def test_environment_failure_keeps_audio_when_models_uncached() -> None:
    exc = RuntimeError("FunASR 模型加载失败：model 'paraformer-zh' is not registered.")
    assert cloud_agent._is_environment_failure(exc, ["paraformer-zh"])
    assert not cloud_agent._is_environment_failure(exc, [])
