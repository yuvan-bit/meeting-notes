from __future__ import annotations

import inspect
import json
import logging
import os
import re
import shutil
import time
from datetime import datetime
from pathlib import Path
from typing import Callable

from ..chat.scheduler import yield_requested
from ..locks import ProcessingBusy
from ..models import unresolved_models
from ..pipeline import (
    JobResult,
    PipelineError,
    PipelinePaused,
    load_pause_state,
    run_pipeline,
)
from .client import CloudClient, CloudError
from .config import (
    INBOX_DIR,
    ORPHAN_DIR,
    OUTBOX_DIR,
    PREFETCH_DIR,
    YIELD_FILE,
    AgentSettings,
)
from .idle import IdleStatus, evaluate_idle
from .ollama import ensure_ollama, ollama_running, stop_ollama
from .store import AgentCredentials

logger = logging.getLogger("cloud_agent")

AUDIO_SUFFIXES = {
    ".m4a", ".aac", ".mp3", ".wav", ".flac", ".ogg", ".opus",
    ".amr", ".wma", ".mp4", ".mkv", ".mov", ".webm",
}
RESULT_FILE_NAMES = (
    "minutes.md",
    "transcript.md",
    "transcript.txt",
    "transcript.srt",
    "transcript.json",
    "meta.json",
)
PREFETCH_MANIFEST = "manifest.json"
MAX_LOCAL_FAILURES = 3
PIPELINE_FILE_KEYS = {
    "minutes.md": "minutes",
    "transcript.md": "transcript_md",
    "transcript.txt": "transcript_txt",
    "transcript.srt": "transcript_srt",
    "transcript.json": "transcript_json",
    "meta.json": "job_json",
}


class AgentError(RuntimeError):
    pass


# 断网或模型站点不可达时 FunASR/Ollama 会抛出这些字样，属于环境问题，
# 不应该消耗本地任务的 3 次重试机会。
_NETWORK_HINTS = (
    "getaddrinfo",
    "name resolution",
    "name or service not known",
    "temporary failure in name resolution",
    "nodename nor servname",
    "network is unreachable",
    "connection aborted",
    "connection refused",
    "connection reset",
    "connection error",
    "max retries exceeded",
    "timed out",
    "timeout",
    "ssl:",
    "proxy",
)


def _is_network_error(exc: BaseException) -> bool:
    seen: set[int] = set()
    current: BaseException | None = exc
    while current is not None and id(current) not in seen:
        seen.add(id(current))
        text = str(current).lower()
        if any(hint in text for hint in _NETWORK_HINTS):
            return True
        current = current.__cause__ or current.__context__
    return False


def _is_environment_failure(exc: BaseException, missing_models: list[str]) -> bool:
    """模型没缓存 + 加载失败，或明确的网络错误：保留音频、不计数。"""

    if missing_models and "FunASR 模型加载失败" in str(exc):
        return True
    return _is_network_error(exc)


def _audio_suffix(filename: str) -> str:
    suffix = Path(filename or "").suffix.lower()
    return suffix if suffix in AUDIO_SUFFIXES else ".m4a"


def _move_to_orphan(folder: Path, reason: str) -> Path:
    ORPHAN_DIR.mkdir(parents=True, exist_ok=True)
    stamp = datetime.now().strftime("%Y%m%d_%H%M%S")
    target = ORPHAN_DIR / f"{folder.name}_{stamp}"
    suffix = 2
    while target.exists():
        target = ORPHAN_DIR / f"{folder.name}_{stamp}_{suffix}"
        suffix += 1
    shutil.move(str(folder), str(target))
    logger.warning("结果已移入待人工处理目录（%s）：%s", reason, target)
    return target


def _replace_dir_with_retry(source: Path, target: Path, attempts: int = 5) -> None:
    # Windows 索引或杀毒软件可能短暂占用刚写入的目录。
    for attempt in range(attempts):
        try:
            source.replace(target)
            return
        except PermissionError:
            if attempt == attempts - 1:
                raise
            time.sleep(0.1)


def save_outbox(job_id: str, recording_id: str, result: JobResult) -> Path:
    final_dir = OUTBOX_DIR / job_id
    if final_dir.exists():
        _move_to_orphan(final_dir, "同一任务存在旧的待上传结果")
    tmp_dir = OUTBOX_DIR / f".tmp-{job_id}-{int(time.time())}"
    shutil.rmtree(tmp_dir, ignore_errors=True)
    tmp_dir.mkdir(parents=True, exist_ok=False)
    try:
        copied = []
        for name in RESULT_FILE_NAMES:
            source = result.files.get(PIPELINE_FILE_KEYS[name])
            if not source:
                continue
            source_path = Path(source)
            if not source_path.is_file():
                continue
            shutil.copy2(source_path, tmp_dir / name)
            copied.append(name)
        if "minutes.md" not in copied:
            raise AgentError("流水线没有产出 minutes.md")
        manifest = {
            "job_id": job_id,
            "recording_id": recording_id,
            "created_at": datetime.now().replace(microsecond=0).isoformat(),
            "files": copied,
        }
        (tmp_dir / "manifest.json").write_text(
            json.dumps(manifest, ensure_ascii=False, indent=2), encoding="utf-8"
        )
        final_dir.parent.mkdir(parents=True, exist_ok=True)
        _replace_dir_with_retry(tmp_dir, final_dir)
        return final_dir
    except Exception:
        shutil.rmtree(tmp_dir, ignore_errors=True)
        raise


def _load_manifest(folder: Path) -> dict:
    try:
        data = json.loads((folder / "manifest.json").read_text(encoding="utf-8"))
    except (OSError, ValueError) as exc:
        raise AgentError(f"待上传结果缺少有效清单：{folder.name}") from exc
    if not isinstance(data, dict) or not data.get("job_id"):
        raise AgentError(f"待上传结果清单无效：{folder.name}")
    return data


class CloudAgent:
    def __init__(
        self,
        credentials: AgentCredentials,
        settings: AgentSettings,
        client: CloudClient | None = None,
        pipeline: Callable[..., JobResult] = run_pipeline,
        yield_path: Path = YIELD_FILE,
    ) -> None:
        self.credentials = credentials
        self.settings = settings
        self.client = client or CloudClient(credentials.server_url, credentials.token)
        self.pipeline = pipeline
        self.yield_path = yield_path

    def close(self) -> None:
        self.client.close()

    def tick(self, force: bool = False) -> str:
        self.flush_outbox()
        self.prefetch_jobs()
        status = evaluate_idle(self.settings, force=force)
        if not status.ready:
            logger.info("暂不领取任务：%s", "；".join(status.reasons))
            return "idle"
        folder = self.next_local_job()
        if folder is None:
            logger.info("本地没有待转写音频")
            return "empty"
        local = self.settings.summary_mode == "local"
        started_here = False
        if local and not ollama_running():
            started_here = ensure_ollama()
            if not started_here:
                logger.warning("Ollama 未运行，仍将归档逐字稿")
        try:
            self.process_local_job(folder)
        finally:
            if started_here:
                stop_ollama()
        return "processed"

    def flush_outbox(self) -> int:
        pending = 0
        for folder in sorted(OUTBOX_DIR.iterdir()):
            if not folder.is_dir() or folder.name.startswith(".tmp-"):
                continue
            try:
                outcome = self._upload_folder(folder)
            except AgentError as exc:
                logger.warning("%s", exc)
                _move_to_orphan(folder, str(exc))
                continue
            except Exception:
                logger.exception("刷新待上传结果失败：%s", folder)
                pending += 1
                continue
            if outcome == "pending":
                pending += 1
        if pending:
            logger.info("仍有 %d 份结果等待上传", pending)
        return pending

    def _upload_folder(self, folder: Path) -> str:
        manifest = _load_manifest(folder)
        job_id = str(manifest["job_id"])
        paths = [
            folder / name for name in RESULT_FILE_NAMES if (folder / name).is_file()
        ]
        if not any(path.name == "minutes.md" for path in paths):
            raise AgentError("待上传结果缺少 minutes.md")
        try:
            lease = self.client.claim_job(job_id)
            if lease.get("status") == "done":
                response = lease
            else:
                response = self.client.upload_result(job_id, paths, attempt=int(lease["attempts"]))
        except CloudError as exc:
            if exc.status_code in {404, 410}:
                _move_to_orphan(folder, f"服务器拒绝：{exc}")
                return "orphaned"
            if exc.status_code == 409:
                logger.info("任务暂不可上传，稍后重试：%s", exc)
                return "pending"
            logger.warning("上传结果失败，稍后重试：%s", exc)
            return "pending"
        shutil.rmtree(folder, ignore_errors=True)
        logger.info(
            "结果已同步：job=%s note=%s duplicate=%s",
            job_id,
            response.get("note_id"),
            response.get("duplicate", False),
        )
        return "uploaded"

    def prefetch_jobs(self) -> int:
        PREFETCH_DIR.mkdir(parents=True, exist_ok=True)
        local = self._local_jobs()
        if len(local) >= self.settings.prefetch_limit:
            return 0
        try:
            items = self.client.queued_jobs(
                limit=max(3, self.settings.prefetch_limit + 2)
            )
        except CloudError as exc:
            logger.warning("暂时无法预取音频：%s", exc)
            return 0

        for item in items:
            job_id = str(item.get("job_id") or "")
            if not job_id:
                continue
            if (
                job_id in local
                or (OUTBOX_DIR / job_id).exists()
                or self._is_orphaned(job_id)
            ):
                continue
            try:
                self._prefetch_job(item)
                logger.info("已预取音频：job=%s", job_id)
                return 1
            except (CloudError, AgentError, OSError, ValueError) as exc:
                logger.warning("预取音频失败：job=%s %s", job_id, exc)
        return 0

    def _prefetch_job(self, item: dict) -> None:
        job_id = str(item["job_id"])
        recording_id = str(item["recording_id"])
        recording = item.get("recording") or {}
        if not isinstance(recording, dict):
            raise AgentError("任务缺少录音信息")
        suffix = _audio_suffix(str(recording.get("original_filename") or ""))
        target = PREFETCH_DIR / job_id
        temp = PREFETCH_DIR / f".tmp-{job_id}-{int(time.time())}"
        shutil.rmtree(temp, ignore_errors=True)
        temp.mkdir(parents=True, exist_ok=False)
        audio = temp / f"audio{suffix}"
        try:
            size, digest = self.client.download_audio(recording_id, audio)
            expected_size = int(recording.get("size_bytes") or 0)
            expected_hash = str(recording.get("sha256") or "").lower()
            if expected_size and size != expected_size:
                raise AgentError(f"音频大小不一致：{size}/{expected_size}")
            if expected_hash and digest != expected_hash:
                raise AgentError("音频完整性校验失败（SHA-256 不一致）")
            manifest = {
                "job_id": job_id,
                "recording_id": recording_id,
                "recording": recording,
                "audio_file": audio.name,
                "downloaded_at": datetime.now().replace(microsecond=0).isoformat(),
                "failures": 0,
            }
            (temp / PREFETCH_MANIFEST).write_text(
                json.dumps(manifest, ensure_ascii=False, indent=2),
                encoding="utf-8",
            )
            if target.exists():
                shutil.rmtree(target, ignore_errors=True)
            _replace_dir_with_retry(temp, target)
        except Exception:
            shutil.rmtree(temp, ignore_errors=True)
            raise

    def _local_jobs(self) -> set[str]:
        if not PREFETCH_DIR.is_dir():
            return set()
        return {
            folder.name
            for folder in PREFETCH_DIR.iterdir()
            if folder.is_dir() and not folder.name.startswith(".tmp-")
        }

    def next_local_job(self) -> Path | None:
        if not PREFETCH_DIR.is_dir():
            return None
        folders = [
            folder
            for folder in PREFETCH_DIR.iterdir()
            if folder.is_dir() and not folder.name.startswith(".tmp-")
        ]
        folders.sort(
            key=lambda folder: (
                0 if (folder / "pause_state.json").is_file() else 1,
                folder.stat().st_mtime,
            )
        )
        for folder in folders:
            manifest_path = folder / PREFETCH_MANIFEST
            if not manifest_path.is_file():
                _move_to_orphan(folder, "预取目录缺少清单")
                continue
            try:
                manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
            except (OSError, ValueError):
                _move_to_orphan(folder, "预取清单无法读取")
                continue
            if not isinstance(manifest, dict):
                _move_to_orphan(folder, "预取清单格式无效")
                continue
            audio_name = str(manifest.get("audio_file") or "")
            if not audio_name or not (folder / audio_name).is_file():
                _move_to_orphan(folder, "预取音频缺失")
                continue
            return folder
        return None

    def process_local_job(self, folder: Path) -> None:
        try:
            manifest = json.loads(
                (folder / PREFETCH_MANIFEST).read_text(encoding="utf-8")
            )
        except (OSError, ValueError) as exc:
            _move_to_orphan(folder, f"预取清单无法读取：{exc}")
            return
        if not isinstance(manifest, dict):
            _move_to_orphan(folder, "预取清单格式无效")
            return
        job_id = str(manifest.get("job_id") or folder.name)
        recording_id = str(manifest.get("recording_id") or "")
        recording = manifest.get("recording") or {}
        if not isinstance(recording, dict):
            recording = {}
        audio = folder / str(manifest.get("audio_file") or "")
        pause_state = folder / "pause_state.json"
        resume_state = None
        if pause_state.is_file():
            try:
                load_pause_state(pause_state)
                resume_state = pause_state
            except PipelineError as exc:
                logger.warning("断点文件无效，重新转写：job=%s %s", job_id, exc)
                pause_state.unlink(missing_ok=True)
        missing_tools = [
            name for name in ("ffmpeg", "ffprobe") if shutil.which(name) is None
        ]
        if missing_tools:
            logger.warning(
                "缺少 %s，暂不转写，保留本地音频：%s",
                "、".join(missing_tools),
                job_id,
            )
            return
        logger.info(
            "开始本地转写 job=%s 标题=%s 大小=%s 时长=%s",
            job_id,
            recording.get("title", ""),
            recording.get("size_bytes", 0),
            recording.get("duration_s"),
        )
        missing_models = unresolved_models()
        if missing_models:
            logger.info(
                "ASR 模型尚未缓存，首次使用需要联网下载：%s", "、".join(missing_models)
            )
        try:
            options = {
                "content_type": str(recording.get("content_type") or "auto"),
                "model": self.settings.model,
                "summary_mode": self.settings.summary_mode,
                "hotwords": self.settings.hotwords,
                "cloud_job_id": job_id,
                "recording_title": str(recording.get("title") or ""),
                "asr_device": self.settings.asr_device,
                "lock_wait": False,
                "yield_check": lambda: yield_requested(self.yield_path),
                "resume_state": resume_state,
                "pause_state_path": pause_state,
            }
            supported = inspect.signature(self.pipeline).parameters
            if not any(
                param.kind == inspect.Parameter.VAR_KEYWORD
                for param in supported.values()
            ):
                options = {
                    name: value
                    for name, value in options.items()
                    if name in supported
                }
            result = self.pipeline(audio, **options)
            outbox = save_outbox(job_id, recording_id, result)
            pause_state.unlink(missing_ok=True)
            logger.info("本地转写完成：%s（%s）", result.topic, result.output_dir)
            try:
                self._upload_folder(outbox)
            except AgentError as exc:
                logger.warning("结果上传失败，保留待重试：%s", exc)
            shutil.rmtree(folder, ignore_errors=True)
            logger.info("本地任务完成：job=%s", job_id)
        except PipelinePaused:
            logger.info("会议任务已暂停，等待聊天批次处理：job=%s", job_id)
        except ProcessingBusy:
            logger.warning("本机算力正被其他任务占用，稍后重试：%s", job_id)
        except Exception as exc:
            logger.exception("本地转写失败：%s", job_id)
            if _is_environment_failure(exc, missing_models):
                logger.warning(
                    "ASR 模型或网络暂不可用，保留本地音频、不计失败次数：%s", job_id
                )
                return
            self._record_local_failure(folder, manifest, exc)

    def _record_local_failure(self, folder: Path, manifest: dict, exc: Exception) -> None:
        failures = int(manifest.get("failures") or 0) + 1
        manifest["failures"] = failures
        manifest["last_error"] = str(exc)[:500]
        try:
            (folder / PREFETCH_MANIFEST).write_text(
                json.dumps(manifest, ensure_ascii=False, indent=2),
                encoding="utf-8",
            )
        except OSError:
            pass
        if failures >= MAX_LOCAL_FAILURES:
            _move_to_orphan(folder, f"本地转写失败 {failures} 次：{exc}")
        else:
            logger.warning(
                "本地转写失败 %d/%d，保留待重试：%s",
                failures,
                MAX_LOCAL_FAILURES,
                folder.name,
            )

    def _is_orphaned(self, job_id: str) -> bool:
        if not ORPHAN_DIR.is_dir():
            return False
        prefix = f"{job_id}_"
        return any(
            path.is_dir() and path.name.startswith(prefix)
            for path in ORPHAN_DIR.iterdir()
        )


def collect_status(
    settings: AgentSettings, client: CloudClient
) -> tuple[IdleStatus, dict | None, str]:
    status = evaluate_idle(settings)
    health = None
    error = ""
    try:
        health = client.health()
    except CloudError as exc:
        error = str(exc)
    return status, health, error


def _orphan_job_id(folder: Path) -> str:
    try:
        data = json.loads((folder / PREFETCH_MANIFEST).read_text(encoding="utf-8"))
        if isinstance(data, dict) and data.get("job_id"):
            return str(data["job_id"])
    except (OSError, ValueError):
        pass
    match = re.match(r"(job_[0-9a-fA-F]+)", folder.name)
    return match.group(1) if match else folder.name


def requeue_orphans(
    only: str = "",
    queued_ids: set[str] | None = None,
    orphan_dir: Path | None = None,
    prefetch_dir: Path | None = None,
    dry_run: bool = False,
) -> list[dict]:
    """把 `orphaned/` 里的音频放回预取队列。

    只搬移服务器队列里还在的任务；`failures` 归零，避免下一次失败就直接进 orphan。
    按音频时长从短到长搬移，`next_local_job()` 按目录 mtime 取任务，于是短任务先跑。
    """

    orphan_dir = orphan_dir or ORPHAN_DIR
    prefetch_dir = prefetch_dir or PREFETCH_DIR
    if not orphan_dir.is_dir():
        return []

    candidates: list[tuple[float, Path, dict]] = []
    results: list[dict] = []
    for folder in sorted(orphan_dir.iterdir()):
        if not folder.is_dir():
            continue
        manifest_path = folder / PREFETCH_MANIFEST
        try:
            manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
        except (OSError, ValueError):
            results.append({"path": str(folder), "status": "清单无法读取"})
            continue
        if not isinstance(manifest, dict):
            results.append({"path": str(folder), "status": "清单格式无效"})
            continue
        job_id = _orphan_job_id(folder)
        if only and only != job_id:
            continue
        if queued_ids is not None and job_id not in queued_ids:
            results.append({"job_id": job_id, "status": "服务器队列已无此任务，跳过"})
            continue
        if (prefetch_dir / job_id).exists():
            results.append({"job_id": job_id, "status": "预取队列里已有同名任务，跳过"})
            continue
        audio_name = str(manifest.get("audio_file") or "")
        if not audio_name or not (folder / audio_name).is_file():
            results.append({"job_id": job_id, "status": "音频文件缺失，跳过"})
            continue
        recording = manifest.get("recording") or {}
        duration = float(recording.get("duration_s") or 0.0)
        candidates.append((duration, folder, manifest))

    candidates.sort(key=lambda item: item[0])
    if dry_run:
        return [
            {
                "job_id": _orphan_job_id(folder),
                "status": "可放回预取队列（演练，未搬移）",
                "duration_s": duration,
            }
            for duration, folder, _ in candidates
        ]
    if not candidates:
        return results
    prefetch_dir.mkdir(parents=True, exist_ok=True)
    for duration, folder, manifest in candidates:
        job_id = _orphan_job_id(folder)
        target = prefetch_dir / job_id
        try:
            shutil.move(str(folder), str(target))
        except OSError as exc:
            results.append({"job_id": job_id, "status": f"搬移失败：{exc}"})
            continue
        manifest["failures"] = 0
        manifest.pop("last_error", None)
        manifest["requeued_at"] = datetime.now().replace(microsecond=0).isoformat()
        try:
            (target / PREFETCH_MANIFEST).write_text(
                json.dumps(manifest, ensure_ascii=False, indent=2), encoding="utf-8"
            )
        except OSError as exc:
            results.append({"job_id": job_id, "status": f"已搬移但清单写入失败：{exc}"})
            continue
        # shutil.move 会保留旧 mtime；重置成当前时间，保证 next_local_job() 按
        # “短任务先跑”的顺序取队列
        try:
            os.utime(target, None)
        except OSError:
            pass
        results.append(
            {"job_id": job_id, "status": "已放回预取队列", "duration_s": duration}
        )
    return results


def cleanup_inbox(max_age_hours: int = 48) -> int:
    removed = 0
    cutoff = time.time() - max_age_hours * 3600
    for path in INBOX_DIR.iterdir():
        if not path.is_file():
            continue
        try:
            if path.stat().st_mtime < cutoff:
                path.unlink()
                removed += 1
        except OSError:
            continue
    return removed
