import json
from pathlib import Path
import sys
import wave

import pytest

from app import asr_eval, asr_worker, transcriber


def test_cer_ignores_punctuation_spacing_and_case_but_counts_digits():
    result = asr_eval.compare("第１组，ＡB！", "第2组 ab。", "第1组ab")
    assert result["cer"] == {"funasr": 0, "whisper": .2}
    assert result["reference_chars"] == 5
    assert asr_eval.compare("课程取消", "课", "课")["cer"]["funasr"] == 3


def test_no_cer_without_a_human_reference():
    assert asr_eval.compare("甲乙", "乙") == {"disagreement": .5}
    assert asr_eval.compare("乙", "甲乙") == {"disagreement": .5}
    assert asr_eval.compare("", "") == {"disagreement": None}
    with pytest.raises(ValueError):
        asr_eval.compare("甲", "甲", " 。")


def test_worker_stdout_with_library_progress_is_captured(monkeypatch):
    def fake_worker(engine, clips):
        print("进度")
        assert clips == [Path("1.wav")]
        return {"samples": [{"text": "匿名测试"}]}

    def fake_run(command, **options):
        import contextlib
        import io
        from types import SimpleNamespace

        assert options["capture_output"] and options["env"]["MEETING_ASR_ENGINE"] == "funasr"
        monkeypatch.setattr(sys, "argv", ["-c", *command[4:]])
        buffer = io.StringIO()
        with contextlib.redirect_stdout(buffer):
            exec(command[3], {})
        return SimpleNamespace(returncode=0, stdout=buffer.getvalue().encode())

    monkeypatch.setattr(asr_eval, "_worker", fake_worker)
    monkeypatch.setattr(asr_eval.subprocess, "run", fake_run)
    assert asr_eval._run("funasr", [Path("1.wav")])["samples"][0]["text"] == "匿名测试"


def test_report_is_anonymous_and_engines_use_identical_clips(tmp_path, monkeypatch):
    paths = []

    def run(engine, clips):
        paths.append((engine, list(clips)))
        return {"load_s": 0, "samples": [{"text": "测试文本", "device": "cpu", "seconds": 1}]}

    monkeypatch.setattr(asr_eval, "_run", run)
    monkeypatch.setattr(asr_eval, "_clip", lambda *args: 90)
    report = asr_eval.evaluate([tmp_path / "录音.m4a"], 0, 90, [])
    assert paths[0][1] == paths[1][1]
    assert [pair[0] for pair in paths] == ["funasr", "whisper"]
    assert "测试文本" not in str(report) and "录音" not in str(report)
    assert "cer" not in report["samples"][0]
    assert not paths[0][1][0].parent.exists()


def write_wav(path, data):
    with wave.open(str(path), "wb") as stream:
        stream.setparams((1, 2, 16000, 0, "NONE", ""))
        stream.writeframes(data)


def test_digital_silence_aborts_before_loading(tmp_path, monkeypatch):
    path = tmp_path / "empty.wav"
    write_wav(path, bytes(320000))
    monkeypatch.setattr(asr_worker, "create_transcriber", lambda *_: pytest.fail("模型不应加载"))
    monkeypatch.setattr(sys, "argv", ["worker", "--input", str(path), "--output", "unused"])
    with pytest.raises(transcriber.TranscriptionError, match="全程静音"):
        asr_worker.main()


def test_silent_first_chunk_preserves_offset_of_quiet_speech(tmp_path, monkeypatch):
    quiet, voice = tmp_path / "a.wav", tmp_path / "b.wav"
    write_wav(quiet, bytes(320000))
    write_wav(voice, bytes(320000) + bytes((1, 0)))
    manifest, output = tmp_path / "m.json", tmp_path / "out.json"
    manifest.write_text(json.dumps({"chunks": [{"path": str(quiet)},
                      {"path": str(voice), "offset_ms": 10000}]}))

    class Fake:
        engine_name = "funasr"
        device = "cpu"

        def load(self, progress):
            return "cuda"

        def transcribe(self, path, hotwords):
            assert path == voice
            return [transcriber.Segment(1, 2, "甲", "测试")]

        def release(self):
            pass

    monkeypatch.setattr(asr_worker, "create_transcriber", lambda *_: Fake())
    monkeypatch.setattr(sys, "argv", ["worker", "--manifest", str(manifest), "--output", str(output)])
    assert asr_worker.main() == 0
    payload = json.loads(output.read_text(encoding="utf-8"))
    assert payload["device"] == "cpu"
    assert payload["segments"] == [dict(start_ms=10001, end_ms=10002, speaker="第2段甲", text="测试")]


def test_retry_releases_gpu_outside_exception_handler(monkeypatch):
    instance = transcriber.Transcriber()
    instance.device = "cuda:0"
    instance.model = object()
    calls = []

    def infer(path, hotwords):
        calls.append(instance.device)
        if instance.device != "cpu":
            raise RuntimeError("CUDA out of memory")
        return [{"text": "恢复"}]

    def release():
        assert sys.exc_info()[1] is None
        calls.append("release")

    monkeypatch.setattr(instance, "_generate", infer)
    monkeypatch.setattr(instance, "_build", lambda *_: object())
    monkeypatch.setattr(instance, "release", release)
    assert instance.transcribe(Path("audio.wav"))[0].text == "恢复"
    assert calls == ["cuda:0", "release", "cpu"]
