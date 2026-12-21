from __future__ import annotations

import json
from pathlib import Path
from types import SimpleNamespace

from app.cloud import agent as agent_module
from app.cloud.agent import CloudAgent
from app.cloud.config import AgentSettings
from app.pipeline import JobResult, PipelinePaused, save_pause_state


class FakeClient:
    def __init__(self) -> None:
        self.uploaded = []

    def claim_job(self, job_id):
        return {"job_id": job_id, "status": "leased", "attempts": 1}

    def upload_result(self, job_id, paths, attempt):
        assert attempt == 1
        self.uploaded.append((job_id, [path.name for path in paths]))
        return {"note_id": "note_1", "duplicate": False}

    def close(self):
        pass


def _manifest(folder: Path) -> dict:
    audio = folder / "audio.m4a"
    audio.write_bytes(b"audio")
    manifest = {
        "job_id": "job_1",
        "recording_id": "rec_1",
        "recording": {"title": "测试会议", "content_type": "meeting"},
        "audio_file": audio.name,
        "failures": 0,
    }
    (folder / "manifest.json").write_text(
        json.dumps(manifest, ensure_ascii=False), encoding="utf-8"
    )
    return manifest


def test_cloud_agent_pauses_then_resumes_without_repeating_asr(
    monkeypatch, tmp_path: Path
) -> None:
    prefetch = tmp_path / "prefetch"
    outbox = tmp_path / "outbox"
    orphan = tmp_path / "orphaned"
    for path in (prefetch, outbox, orphan):
        path.mkdir()
    monkeypatch.setattr(agent_module, "PREFETCH_DIR", prefetch)
    monkeypatch.setattr(agent_module, "OUTBOX_DIR", outbox)
    monkeypatch.setattr(agent_module, "ORPHAN_DIR", orphan)
    monkeypatch.setattr(agent_module.shutil, "which", lambda name: f"/{name}")
    folder = prefetch / "job_1"
    folder.mkdir()
    _manifest(folder)

    output = tmp_path / "output"
    output.mkdir()
    minutes = output / "minutes.md"
    minutes.write_text("# 纪要\n", encoding="utf-8")

    calls = []

    def fake_pipeline(audio, **options):
        calls.append(options.copy())
        if len(calls) == 1:
            state_path = Path(options["pause_state_path"])
            save_pause_state(
                state_path,
                {
                    "job_id": "job_1",
                    "duration_s": 3.0,
                    "asr_device": "cpu",
                    "asr_chunks": 1,
                    "asr_engine": "funasr",
                    "content_type": "meeting",
                    "warnings": [],
                    "segments": [
                        {
                            "start_ms": 0,
                            "end_ms": 3000,
                            "speaker": "speaker0",
                            "text": "原始转写",
                        }
                    ],
                },
            )
            raise PipelinePaused(state_path)
        return JobResult(
            job_id="job_1",
            input_name="audio.m4a",
            duration_s=3.0,
            asr_device="cpu",
            summary_model="test",
            summary_num_gpu=None,
            summary_chunks=1,
            elapsed_s=1.0,
            output_dir=str(output),
            content_type="meeting",
            topic="测试会议",
            files={"minutes": str(minutes)},
        )

    client = FakeClient()
    agent = CloudAgent(
        SimpleNamespace(server_url="http://127.0.0.1:1", token="token"),
        AgentSettings(model="test", asr_device="cpu"),
        client=client,
        pipeline=fake_pipeline,
    )

    agent.process_local_job(folder)
    assert folder.is_dir()
    assert (folder / "pause_state.json").is_file()
    assert calls[0]["resume_state"] is None

    agent.process_local_job(folder)
    assert calls[1]["resume_state"] == folder / "pause_state.json"
    assert not (folder / "pause_state.json").exists()
    assert not folder.exists()
    assert client.uploaded
