from __future__ import annotations

import hashlib
import json
from pathlib import Path

import pytest

from .conftest import auth, claim_headers
from .test_agent_prefetch import _queued_job


def test_pending_note_replaced_in_place_and_version_guarded(client, settings):
    phone, pc, job_id, _ = _queued_job(client, settings)
    transcript = b"first version\r\n"
    files = [
        ("files", ("transcript.txt", transcript)),
        ("files", ("meta.json", json.dumps({"summary_status": "pending"}).encode())),
    ]
    upload = client.post(f"/api/v1/agent/jobs/{job_id}/result", files=files, headers=claim_headers(client, pc, job_id))
    assert upload.status_code == 200
    path = f"/api/v1/notes/{job_id}"
    before = client.get(path, headers=auth(phone)).json()
    assert before["summary_status"] == "pending" and "待总结" in before["minutes_markdown"]
    old = client.get(path + "/files/minutes.md", headers=auth(phone)).content
    update = {
        "topic": "课程作业", "summary": "提交作业", "provider": "Kimi",
        "minutes": "# 课程作业\n\n题目 [S1]", "transcript_sha256": hashlib.sha256(transcript).hexdigest(),
        "parents": [hashlib.sha256(old).hexdigest()],
    }
    url = path + "/summary"
    assert client.post(url, json=update, headers=auth(phone)).status_code == 403
    assert client.post(url, json={**update, "transcript_sha256": "0" * 64}, headers=auth(pc)).status_code == 409
    assert client.post(url, json=update, headers=auth(pc)).json()["duplicate"] is False
    assert client.post(url, json=update, headers=auth(pc)).json()["duplicate"] is True
    assert client.post(url, json={**update, "minutes": "another"}, headers=auth(pc)).status_code == 409
    after = client.get(path, headers=auth(phone)).json()
    assert after["summary_status"] == "ready" and after["note_id"] == before["note_id"]
    assert after["meta"]["summary_model"] == "Kimi"
    assert after["minutes_markdown"] == update["minutes"]
    assert after["updated_at"] != before["updated_at"]
    listing = client.get("/api/v1/notes", headers=auth(phone)).json()
    assert listing["total"] == 1 and listing["items"][0]["summary_status"] == "ready"


def test_cloud_recording_to_workbench_and_back(client, settings, tmp_path, monkeypatch):
    from types import SimpleNamespace

    from app import library, pipeline, web_summary
    from app.cloud import importer
    from app.transcriber import Segment

    phone, pc, job_id, _ = _queued_job(client, settings)
    root = tmp_path / "library"
    monkeypatch.setattr(library, "LIBRARY_DIR", root)
    monkeypatch.setattr(library, "INDEX_PATH", root / "index.json")
    monkeypatch.setattr(pipeline.config, "WORK_DIR", tmp_path / "work")
    monkeypatch.setattr(pipeline, "_prepare_transcription", lambda *a, **kw: (
        [Segment(0, 1200, "1", "周三开会。")], "cpu", 1, "funasr", 1.2, [], "meeting",
    ))
    audio = tmp_path / "audio.m4a"
    audio.write_bytes(b"mock")
    result = pipeline._run_pipeline(audio, summary_mode="web", cloud_job_id=job_id)
    files = [("files", (path.name, path.read_bytes())) for path in library.entry_path(library.list_entries()[0]).iterdir()]
    upload = client.post(f"/api/v1/agent/jobs/{job_id}/result", files=files, headers=claim_headers(client, pc, job_id))
    assert upload.status_code == 200 and result.summary_status == "pending"
    entry = library.list_entries()[0]
    state, _, _ = web_summary.prepare(entry)
    answer = "# 项目周会\n\n周三开会。 [S1]"
    web_summary.save_answer(entry, state, "Kimi", answer, confirmed=True)
    monkeypatch.setattr(importer, "load_agent", lambda: object())

    def sync(job, payload):
        return client.post(f"/api/v1/notes/{job}/summary", json=payload, headers=auth(pc))

    updated = importer.push_entry(library.list_entries()[0], SimpleNamespace(sync_summary=sync))
    assert updated.status_code == 200, updated.text
    note = client.get(f"/api/v1/notes/{job_id}", headers=auth(phone)).json()
    assert note["minutes_markdown"].strip() == answer and note["audio_available"] is True
    assert note["note_id"] == upload.json()["note_id"]


def test_observed_deepseek_answer_import_roundtrip(client, settings, tmp_path, monkeypatch):
    """Replay the observed fictional web answer; this test never calls a provider."""
    from types import SimpleNamespace

    from app import library, pipeline, web_summary
    from app.cloud import importer
    from app.transcriber import Segment

    fixture = Path(__file__).resolve().parents[2] / "tests/fixtures/web_summary"
    source = (fixture / "deepseek-2026-12-17-input.txt").read_text(encoding="utf-8")
    answer = (fixture / "deepseek-2026-12-17-answer.md").read_text(encoding="utf-8").strip()
    phone, pc, job_id, _ = _queued_job(client, settings)
    root = tmp_path / "isolated-fictional-library"
    monkeypatch.setattr(library, "LIBRARY_DIR", root)
    monkeypatch.setattr(library, "INDEX_PATH", root / "index.json")
    monkeypatch.setattr(pipeline.config, "WORK_DIR", tmp_path / "work")
    monkeypatch.setattr(pipeline, "_prepare_transcription", lambda *a, **kw: (
        [Segment(0, 1000, "fictional", source)], "cpu", 1, "fixture", 0, [], "meeting",
    ))
    audio = tmp_path / "fictional.m4a"
    audio.write_bytes(b"not-real-audio")
    pipeline._run_pipeline(audio, summary_mode="web", cloud_job_id=job_id)
    entry = library.list_entries()[0]
    files = [("files", (p.name, p.read_bytes())) for p in library.entry_path(entry).iterdir()]
    uploaded = client.post(
        f"/api/v1/agent/jobs/{job_id}/result", files=files, headers=claim_headers(client, pc, job_id),
    )
    assert uploaded.status_code == 200
    state, _, _ = web_summary.prepare(entry)
    # The observed answer predates this local preview and has P references, not a
    # local marker. The existing explicit human-verification gate must still apply.
    with pytest.raises(ValueError, match="确认"):
        web_summary.save_answer(entry, state, "DeepSeek", answer)
    web_summary.save_answer(entry, state, "DeepSeek", answer, confirmed=True)
    monkeypatch.setattr(importer, "load_agent", lambda: object())
    transport = SimpleNamespace(sync_summary=lambda job, payload: client.post(
        f"/api/v1/notes/{job}/summary", json=payload, headers=auth(pc),
    ))
    for duplicate in (False, True):
        response = importer.push_entry(library.list_entries()[0], transport)
        assert response.status_code == 200, response.text
        assert response.json()["duplicate"] is duplicate
    note = client.get(f"/api/v1/notes/{job_id}", headers=auth(phone)).json()
    assert note["minutes_markdown"].strip() == answer
    assert note["note_id"] == uploaded.json()["note_id"]
    assert note["meta"]["summary_model"] == "DeepSeek"
    assert note["audio_available"] is True
    assert client.get("/api/v1/notes", headers=auth(phone)).json()["total"] == 1
