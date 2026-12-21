"""Synthetic timing metadata and publication regressions; no external calls."""
from __future__ import annotations

from dataclasses import replace
import json

import pytest

from server.db import connect
from server.processing import RemoteResult, dispatch_once
from server.providers.assemblyai_transcription import AssemblyAITranscriptionProvider
from server.providers.transcript_timing import timing_files

from .conftest import auth
from .test_assemblyai_transcription import (
    CREATE, POLL, TASK_ID, TRANSCRIPT, UPLOAD, fake_assembly, ready_now,
)
from .test_processing import SyntheticProvider, queued, stages


WORDS = [
    {"start": 120, "end": 560, "text": "合成", "confidence": 0.97, "speaker": "A"},
    {"start": 500, "end": 910, "text": "测试", "confidence": 1, "speaker": "B"},
    {"start": 1200, "end": 1400, "text": "完成。"},
]


def metadata(payload):
    files = timing_files(payload)
    assert set(files) == {"transcript.json"}
    return json.loads(files["transcript.json"].decode("utf-8"))


def test_real_offsets_confidence_and_only_provided_speaker_labels_are_preserved():
    result = metadata({"words": WORDS})
    assert result == {
        "version": 1, "timing_status": "provided", "time_unit": "milliseconds",
        "offset_origin": "uploaded_audio_start", "words": [
            {"start_ms": 120, "end_ms": 560, "text": "合成", "confidence": 0.97, "speaker": "A"},
            {"start_ms": 500, "end_ms": 910, "text": "测试", "confidence": 1, "speaker": "B"},
            {"start_ms": 1200, "end_ms": 1400, "text": "完成。"},
        ],
    }
    # Genuine overlap is kept; no invented identity is attached to the last word.
    assert result["words"][1]["start_ms"] < result["words"][0]["end_ms"]
    assert "speaker" not in result["words"][2]


@pytest.mark.parametrize("payload", [{}, {"words": None}, {"words": []}])
def test_missing_word_offsets_are_explicit_and_never_synthesized_from_text(payload):
    result = metadata({"text": TRANSCRIPT, "utterances": [{"speaker": "A", "text": TRANSCRIPT}], **payload})
    assert result["timing_status"] == "not_provided" and result["words"] == []


@pytest.mark.parametrize("word", [
    None, [], "wrong", {},
    {"start": True, "end": 50, "text": "字"},
    {"start": 0, "end": False, "text": "字"},
    {"start": 0.0, "end": 50, "text": "字"},
    {"start": -1, "end": 50, "text": "字"},
    {"start": 51, "end": 50, "text": "字"},
    {"start": 0, "end": 7 * 86400000 + 1, "text": "字"},
    {"start": 0, "end": 50, "text": None},
    {"start": 0, "end": 50, "text": " \t"},
    {"start": 0, "end": 50, "text": "x" * 4001},
    {"start": 0, "end": 50, "text": "nul\x00word"},
    {"start": 0, "end": 50, "text": "\ud800"},
])
def test_malformed_word_drops_entire_alignment_instead_of_publishing_a_partial_timeline(word):
    result = metadata({"words": [WORDS[0], word]})
    assert result["timing_status"] == "invalid" and result["words"] == []


@pytest.mark.parametrize("words", [False, 1, {}, "invalid", [None] * 200001])
def test_wrong_word_container_and_excessive_count_are_invalid_rather_than_absent(words):
    result = metadata({"words": words})
    assert result["timing_status"] == "invalid" and result["words"] == []


def test_backwards_word_start_invalidates_alignment_without_sorting_it():
    result = metadata({"words": [WORDS[1], WORDS[0]]})
    assert result["timing_status"] == "invalid" and result["words"] == []


@pytest.mark.parametrize("confidence", [True, "0.9", -0.1, 1.1, float("nan"), float("inf"), 10**1000])
@pytest.mark.parametrize("speaker", [None, 1, "", " ", "A\nB", "x" * 101, "\ud800"])
def test_bad_optional_fields_do_not_discard_valid_word_timing(confidence, speaker):
    word = {**WORDS[0], "confidence": confidence, "speaker": speaker}
    result = metadata({"words": [word]})
    assert result["timing_status"] == "provided"
    assert result["words"] == [{"start_ms": 120, "end_ms": 560, "text": "合成"}]


@pytest.mark.parametrize("payload, expected_status", [
    ({"words": WORDS}, "provided"),
    ({}, "not_provided"),
    ({"words": [{"start": 3, "end": 2, "text": "错误"}]}, "invalid"),
    ({"words": [{"start": 1, "end": 2, "text": "\ud800"}]}, "invalid"),
    ({"words": [{**WORDS[0], "confidence": 10**1000, "speaker": "\ud800"}]}, "provided"),
])
def test_assemblyai_completed_text_always_carries_honest_metadata(fake_assembly, payload, expected_status):
    # ASCII JSON also transports deliberately malformed Unicode to the adapter.
    body = {"id": TASK_ID, "status": "completed", "text": TRANSCRIPT, **payload}
    fake_assembly.replies[POLL] = {"body": json.dumps(body).encode("ascii")}
    result = AssemblyAITranscriptionProvider("synthetic-key").poll(TASK_ID)
    assert result.status == "succeeded" and result.text == TRANSCRIPT + "\n"
    data = json.loads(result.files["transcript.json"])
    assert data["timing_status"] == expected_status
    if expected_status != "provided":
        assert data["words"] == []
    assert [request[0] for request in fake_assembly.requests] == [POLL]


@pytest.mark.parametrize("payload, expected_status", [
    ({"words": WORDS}, "provided"), ({}, "not_provided"),
    ({"words": "not-an-alignment"}, "invalid"),
])
def test_remote_files_publish_and_survive_summary_without_retranscription(client, settings, fake_assembly, payload, expected_status):
    phone, _, job = queued(client, settings)
    fake_assembly.replies[POLL] = {"body": {"id": TASK_ID, "status": "completed", "text": TRANSCRIPT, **payload}}
    provider = AssemblyAITranscriptionProvider("synthetic-key")
    assert dispatch_once(settings, {"transcribe": provider})
    ready_now(settings, job)
    assert dispatch_once(settings, {"transcribe": provider})
    headers = auth(phone["token"])
    note_url = f"/api/v1/notes/{job}"
    pending = client.get(note_url, headers=headers).json()
    assert pending["summary_status"] == "pending"
    listing = {item["name"]: item for item in pending["files"]}
    assert "transcript.json" in listing
    raw = client.get(listing["transcript.json"]["url"], headers=headers).content
    assert len(raw) == listing["transcript.json"]["size_bytes"]
    assert json.loads(raw)["timing_status"] == expected_status
    assert client.get(listing["transcript.txt"]["url"], headers=headers).text == TRANSCRIPT + "\n"
    db = connect(settings.db_path)
    try:
        original_dir = db.execute("SELECT dir_rel FROM notes WHERE job_id=?", (job,)).fetchone()["dir_rel"]
    finally:
        db.close()
    summary = SyntheticProvider()
    assert dispatch_once(settings, {"summarize": summary})
    ready = client.get(note_url, headers=headers).json()
    assert ready["note_id"] == pending["note_id"] and ready["summary_status"] == "ready"
    assert client.get(note_url + "/files/transcript.json", headers=headers).content == raw
    db = connect(settings.db_path)
    try:
        current_dir = db.execute("SELECT dir_rel FROM notes WHERE job_id=?", (job,)).fetchone()["dir_rel"]
    finally:
        db.close()
    assert current_dir != original_dir
    assert (settings.notes_dir / original_dir / "transcript.json").read_bytes() == raw
    assert (settings.notes_dir / current_dir / "transcript.json").read_bytes() == raw
    assert [request[0] for request in fake_assembly.requests] == [UPLOAD, CREATE, POLL]
    assert [stage for stage, _ in summary.calls] == ["summarize"]


@pytest.mark.parametrize("artifacts", [
    {"../outside.json": b"{}"}, {"minutes.md": b"replacement"},
    {"transcript.json": "not-bytes"}, {"transcript.json": b"x" * 1025},
])
def test_invalid_remote_artifact_is_not_published_or_left_on_disk(client, settings, artifacts):
    phone, _, job = queued(client, settings)
    class BadArtifacts(SyntheticProvider):
        def submit(self, stage, source, key):
            return RemoteResult("succeeded", text=TRANSCRIPT, files=artifacts)
    assert dispatch_once(replace(settings, max_result_file_bytes=1024), {"transcribe": BadArtifacts()})
    assert stages(settings, job)["transcribe"]["status"] == "failed"
    assert stages(settings, job)["summarize"]["status"] == "blocked"
    assert client.get(f"/api/v1/notes/{job}", headers=auth(phone["token"])).status_code == 404
    assert not list(settings.notes_dir.rglob("transcript*"))
    assert not list(settings.notes_dir.rglob("outside.json"))
