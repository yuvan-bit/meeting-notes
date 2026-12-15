"""Local, paired ASR evaluation. The CLI prints metrics only, never source text."""

from __future__ import annotations

import argparse
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import time
import unicodedata
import wave

from . import config
from .transcriber import silent_pcm16


def normalize(text: str) -> str:
    # Keep digits, Chinese numerals and simplified/traditional distinctions observable.
    folded = unicodedata.normalize("NFKC", text).casefold()
    return "".join(c for c in folded if c.isalnum())


def _distance(a: str, b: str) -> int:
    try:
        from rapidfuzz.distance.Levenshtein import distance
    except ImportError:
        previous = list(range(len(b) + 1))
        for i, x in enumerate(a, 1):
            row = [i]
            for j, y in enumerate(b, 1):
                row.append(min(row[-1] + 1, previous[j] + 1, previous[j - 1] + (x != y)))
            previous = row
        return previous[-1]
    return distance(a, b)


def compare(funasr: str, whisper: str, reference: str | None = None) -> dict:
    a, b = normalize(funasr), normalize(whisper)
    size = max(len(a), len(b))
    result = {"disagreement": _distance(a, b) / size if size else None}
    if reference is not None:
        gold = normalize(reference)
        if not gold:
            raise ValueError("人工稿不能为空")
        result["reference_chars"] = len(gold)
        result["cer"] = {"funasr": _distance(gold, a) / len(gold),
                         "whisper": _distance(gold, b) / len(gold)}
    return result


def _clip(source: Path, destination: Path, start: int, seconds: int) -> float:
    if not source.is_file():
        raise FileNotFoundError
    subprocess.run([
        "ffmpeg", "-nostdin", "-n", "-v", "error", "-protocol_whitelist", "file",
        "-ss", str(start), "-i", str(source.resolve()), "-t", str(seconds),
        "-vn", "-ac", "1", "-ar", "16000", "-c:a", "pcm_s16le", str(destination),
    ], check=True, capture_output=True, timeout=120)
    with wave.open(str(destination), "rb") as wav:
        duration = wav.getnframes() / wav.getframerate()
    if duration <= 0:
        raise ValueError("截取片段为空")
    if silent_pcm16(destination):
        raise ValueError("截取片段全程静音，请改用其他时间段或录音")
    return duration


def _worker(engine: str, clips: list[Path]) -> dict:
    from .models import asr_model_names, resolve_model_dir
    from .transcriber import create_transcriber

    # Whisper can silently fall back to FunASR. Never score the same model twice.
    if any(not Path(resolve_model_dir(name)).is_dir() for name in asr_model_names()):
        raise FileNotFoundError("缺少离线快照")
    start = time.perf_counter()
    transcriber = create_transcriber(config.ASR_DEVICE)
    try:
        transcriber.load()
        if transcriber.engine_name != engine:
            raise RuntimeError("引擎已回退")
        result = {"load_s": round(time.perf_counter() - start, 3), "samples": []}
        for clip in clips:
            start = time.perf_counter()
            segments = transcriber.transcribe(clip)
            result["samples"].append({
                "seconds": round(time.perf_counter() - start, 3),
                "device": transcriber.device,
                "text": "".join(s.text for s in segments),
            })
        return result
    finally:
        transcriber.release()


def _run(engine: str, clips: list[Path]) -> dict:
    env = dict(os.environ, MEETING_ASR_ENGINE=engine, HF_HUB_OFFLINE="1",
               MODELSCOPE_OFFLINE="1", PYTHONIOENCODING="utf-8")
    # Only anonymous clip names enter the worker. Its stdout/stderr stays in memory.
    command = (
        "import json,sys; from pathlib import Path; from app.asr_eval import _worker; "
        "result=_worker(sys.argv[1], list(map(Path,sys.argv[2:]))); "
        "print('\\nASR_RESULT=' + json.dumps(result), flush=True)"
    )
    proc = subprocess.run(
        [sys.executable, "-B", "-c", command, engine, *map(str, clips)],
        capture_output=True, env=env, cwd=config.BASE_DIR, timeout=180 + 600 * len(clips),
    )
    if proc.returncode:
        raise RuntimeError(f"{engine} 无法完成离线推理，请检查缓存、模型依赖及设备")
    _, marker, payload = proc.stdout.rpartition(b"\nASR_RESULT=")
    if not marker or not payload:
        raise RuntimeError(f"{engine} 子进程未返回结果")
    return json.loads(payload.splitlines()[0])


def evaluate(sources: list[Path], start: int, seconds: int, references: list[Path]) -> dict:
    if not sources or start < 0 or not 1 <= seconds <= 180:
        raise ValueError("起点不能为负，片段需为 1 至 180 秒")
    if references and len(references) != len(sources):
        raise ValueError("每个样本需要对应一份人工稿")
    gold = [p.read_text(encoding="utf-8-sig") for p in references]
    if any(not normalize(text) for text in gold):
        raise ValueError("人工稿不能为空")
    with tempfile.TemporaryDirectory(dir=config.WORK_DIR, prefix="eval-") as folder:
        clips = [Path(folder) / f"{i}.wav" for i in range(len(sources))]
        durations = [_clip(source, clip, start, seconds) for source, clip in zip(sources, clips)]
        runs = {engine: _run(engine, clips) for engine in ("funasr", "whisper")}
    report = {"load_s": {k: v["load_s"] for k, v in runs.items()}, "samples": []}
    for i, duration in enumerate(durations):
        samples = {k: run["samples"][i] for k, run in runs.items()}
        scores = compare(samples["funasr"]["text"], samples["whisper"]["text"],
                         gold[i] if gold else None)
        report["samples"].append({
            "index": i + 1, "start_s": start, "duration_s": duration, **scores,
            "inference_s": {k: s["seconds"] for k, s in samples.items()},
            "device": {k: s["device"] for k, s in samples.items()},
        })
    return report


def main() -> int:
    parser = argparse.ArgumentParser(description="本地双引擎短录音评测，仅输出匿名指标")
    parser.add_argument("audio", type=Path, nargs="+")
    parser.add_argument("--start", type=int, default=0, help="起始秒数")
    parser.add_argument("--seconds", type=int, default=90, help="每段时长，最长 180 秒")
    parser.add_argument("--human-reference", type=Path, action="append", default=[],
                        help="同一时间窗的人工校对纯文本，按录音顺序逐份指定")
    args = parser.parse_args()
    try:
        report = evaluate(args.audio, args.start, args.seconds, args.human_reference)
    except (OSError, subprocess.SubprocessError, ValueError, RuntimeError) as exc:
        detail = str(exc) if type(exc) in (RuntimeError, ValueError) else type(exc).__name__
        parser.error(f"本地评测失败，{detail}")
    print(json.dumps(report, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
