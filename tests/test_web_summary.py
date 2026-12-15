from __future__ import annotations

from pathlib import Path
from types import SimpleNamespace

import pytest

from app import library, pipeline, web_summary
from app.cloud import agent, importer
from app.cloud.config import AgentSettings
from app.transcriber import Segment


@pytest.fixture
def transcribe(tmp_path, monkeypatch):
    source = tmp_path / "课程录音.m4a"
    source.write_bytes(b"sample")
    root = tmp_path / "library"
    monkeypatch.setattr(library, "LIBRARY_DIR", root)
    monkeypatch.setattr(library, "INDEX_PATH", root / "index.json")
    monkeypatch.setattr(pipeline.config, "WORK_DIR", tmp_path / "work")
    segments = [Segment(0, 4000, "A", "李老师：作业交给我，电话 13800000000。")]
    monkeypatch.setattr(pipeline, "_prepare_transcription", lambda *a, **kw: (
        segments, "cpu", 1, "funasr", 4, [], "course",
    ))
    monkeypatch.setattr(pipeline, "Summarizer", lambda *a: pytest.fail("意外访问本地总结模型"))

    def run(mode="web"):
        return pipeline._run_pipeline(source, summary_mode=mode, cloud_job_id="job_test", recording_title="第九课实验安排")
    return run


@pytest.mark.parametrize("mode,status", [("web", "pending"), ("transcript_only", "transcript_only")])
def test_transcript_saved_without_ollama(transcribe, mode, status):
    result = transcribe(mode)
    entry = library.list_entries()[0]
    assert entry["topic"] == "第九课实验安排"
    assert result.summary_status == entry["summary_status"] == status
    assert result.summary_chunks == 0 and result.summary_model == ""
    root = library.entry_path(entry)
    assert "逐字稿" in (root / "minutes.md").read_text(encoding="utf8")
    assert "作业" in (root / "transcript.txt").read_text(encoding="utf8")


def test_local_model_failure_still_archives(transcribe, monkeypatch):
    def fail(*a, **kw):
        raise RuntimeError("offline")
    monkeypatch.setattr(pipeline, "Summarizer", lambda *a: SimpleNamespace(summarize=fail, unload=lambda: None))
    result = transcribe("local")
    assert result.summary_status == "pending" and result.warnings
    assert library.list_entries()[0]["summary_mode"] == "local"


def test_preview_revision_and_phone_sync(transcribe, monkeypatch):
    transcribe()
    entry = library.list_entries()[0]
    root = library.entry_path(entry)
    state, prompt, material = web_summary.prepare(entry, "李老师")
    assert "李老师" not in material and "13800000000" not in material
    assert "[S1]" in material and "作业" in prompt
    path = web_summary.export_material(entry, state, material)
    assert root in Path(path).parents
    with pytest.raises(ValueError, match="不匹配"):
        web_summary.save_answer(entry, state, "Kimi", "【稿件 1234】答案", True)
    with pytest.raises(ValueError, match="确认"):
        web_summary.save_answer(entry, state, "Kimi", "无标识")
    with pytest.raises(ValueError, match="段号"):
        web_summary.save_answer(entry, state, "Kimi", "无效引用 [S2]", True)
    answer = f"【稿件 {state['marker']}】\n# 周末作业安排\n\n按时交给老师 [S1]"
    for _ in range(2):
        web_summary.save_answer(entry, state, "Kimi", answer)
    with pytest.raises(ValueError, match="已有更新"):
        web_summary.save_answer(entry, state, "Kimi", "另一个版本", True)
    assert len(list((root / "versions").glob("*.md"))) == 1
    updated = library.list_entries()[0]
    assert updated["summary_status"] == "ready" and updated["summary_model"] == "Kimi"
    monkeypatch.setattr(importer, "load_agent", lambda: object())
    client = SimpleNamespace(sync_summary=lambda job, payload: (job, payload))
    job, payload = importer.push_entry(updated, client)
    assert job == "job_test" and payload["parents"] == [state["minutes"]]
    assert "周末作业" in payload["minutes"]
    (root / "transcript.txt").write_text("修订", encoding="utf8")
    with pytest.raises(ValueError, match="逐字稿已变更"):
        web_summary.save_answer(entry, state, "Kimi", answer)


def test_web_agent_tick_does_not_probe_ollama(monkeypatch):
    def fail():
        pytest.fail("不应检查 Ollama")
    monkeypatch.setattr(agent, "ollama_running", fail)
    monkeypatch.setattr(agent, "ensure_ollama", fail)
    monkeypatch.setattr(agent, "evaluate_idle", lambda *a, **kw: SimpleNamespace(ready=True))
    instance = agent.CloudAgent(object(), AgentSettings(summary_mode="web"), client=object())
    instance.flush_outbox = lambda: 0
    instance.prefetch_jobs = lambda: 0
    instance.next_local_job = lambda: "job"
    jobs = []
    instance.process_local_job = jobs.append
    assert instance.tick() == "processed" and jobs == ["job"]


def test_mask_before_numbering_and_reject_old_preview(transcribe):
    transcribe()
    entry = library.list_entries()[0]
    transcript = library.entry_path(entry) / "transcript.txt"
    source = "李老师：S1 小组联系 +86 138-0000-0000，13800000000@test.org。\n证件 110000 20000101 000X"
    transcript.write_text(source, encoding="utf-8")
    state, _, material = web_summary.prepare(entry, "李老师、S1")
    assert material.startswith("[S1] [代称1]：[代称2]")
    assert "[S2]" in material and "李老师" not in material
    assert "[手机号]" in material and "[邮箱]" in material and "[证件号]" in material
    assert all(secret not in material for secret in ("138", "test.org", "000X"))
    assert transcript.read_text(encoding="utf-8") == source
    assert web_summary.prepare(entry, "S1,李老师")[0] == state
    other, _, _ = web_summary.prepare(entry, "李老师", mask=False)
    with pytest.raises(ValueError, match="不匹配"):
        web_summary.save_answer(entry, state, "Kimi", f"【稿件：{other['marker']}】内容", confirmed=True)
    web_summary.save_answer(entry, state, "Kimi", "第一次回答", confirmed=True)
    refreshed, _, _ = web_summary.prepare(entry, "李老师、S1")
    with pytest.raises(ValueError, match="不匹配"):
        web_summary.save_answer(entry, refreshed, "Kimi", f"【稿件 {state['marker']}】迟到的回答")
