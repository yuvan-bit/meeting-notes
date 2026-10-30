from __future__ import annotations

import gc
import logging
import os
from pathlib import Path
from typing import Callable

from . import config
from .transcriber import Segment, Transcriber, TranscriptionError, free_vram, gpu_info

logger = logging.getLogger(__name__)


def _prepare_cuda_dlls() -> None:
    # CTranslate2 在 Windows 上不会自动从 torch/lib 找 cuBLAS/cuDNN。
    if os.name != "nt":
        return
    try:
        import torch

        lib = Path(torch.__file__).parent / "lib"
        if lib.is_dir():
            os.add_dll_directory(str(lib))
            os.environ["PATH"] = str(lib) + os.pathsep + os.environ.get("PATH", "")
    except Exception:
        pass


_prepare_cuda_dlls()

from faster_whisper import WhisperModel  # noqa: E402


def _looks_like_oom(exc: BaseException) -> bool:
    message = str(exc).lower()
    return any(
        part in message
        for part in (
            "out of memory",
            "cuda error",
            "cublas",
            "cudnn",
            "allocation",
            "failed to allocate",
        )
    )


class WhisperTranscriber:
    engine_name = "whisper"
    supports_speakers = False

    def __init__(self, device: str = "auto"):
        self.requested_device = device
        self.device: str | None = None
        self.compute_type: str | None = None
        self.model: WhisperModel | None = None
        self.fallback: Transcriber | None = None
        self.min_free_gb = config.WHISPER_VRAM_MIN_GB

    def _choose_device(self) -> tuple[str, str]:
        requested = (self.requested_device or "auto").lower()
        if requested == "cpu":
            return "cpu", "int8"
        info = gpu_info()
        if not info.get("available") or info.get("free_gb", 0) < self.min_free_gb:
            return "cpu", "int8"
        return "cuda", "float16"

    def _build(self, device: str, compute_type: str) -> WhisperModel:
        model_dir = Path(config.WHISPER_MODEL)
        if not (model_dir / "model.bin").is_file():
            raise FileNotFoundError(f"找不到 Whisper 模型：{model_dir}")
        return WhisperModel(
            str(model_dir),
            device=device,
            compute_type=compute_type,
            cpu_threads=min(8, max(1, os.cpu_count() or 1)),
            num_workers=1,
        )

    def _fallback_to_funasr(
        self, progress: Callable[[str], None] | None, exc: BaseException
    ) -> str:
        if progress:
            progress(f"Whisper 不可用，改用 FunASR：{exc}")
        self.engine_name = "funasr"
        self.fallback = Transcriber(self.requested_device)
        self.device = self.fallback.load(progress)
        self.compute_type = None
        return self.device

    def load(self, progress: Callable[[str], None] | None = None) -> str:
        free_vram()
        device, compute_type = self._choose_device()
        if progress:
            progress(f"加载 Whisper 模型（{device}/{compute_type}）…")
        try:
            self.model = self._build(device, compute_type)
            self.device = device
            self.compute_type = compute_type
        except Exception as exc:
            if device != "cpu":
                if progress:
                    progress(f"Whisper GPU 装载失败，改用 CPU：{exc}")
                try:
                    self.model = self._build("cpu", "int8")
                    self.device = "cpu"
                    self.compute_type = "int8"
                except Exception as cpu_exc:
                    return self._fallback_to_funasr(progress, cpu_exc)
            else:
                return self._fallback_to_funasr(progress, exc)
        return self.device

    def _switch_cpu(self, progress: Callable[[str], None] | None) -> None:
        if progress:
            progress("Whisper 显存不足，切换到 CPU 继续…")
        self.model = None
        gc.collect()
        free_vram()
        self.model = self._build("cpu", "int8")
        self.device = "cpu"
        self.compute_type = "int8"

    def transcribe(
        self,
        wav_path: Path,
        hotwords: str = "",
        progress: Callable[[str], None] | None = None,
    ) -> list[Segment]:
        if self.fallback is not None:
            return self.fallback.transcribe(wav_path, hotwords, progress)
        if self.model is None:
            self.load(progress)
        assert self.model is not None
        if self.device == "cuda":
            gpu = gpu_info()
            if gpu.get("available") and gpu.get("free_gb", 0) < 0.8:
                self._switch_cpu(progress)
        assert self.model is not None
        if progress:
            progress(f"Whisper 转写中（{self.device}/{self.compute_type}）…")

        language = config.WHISPER_LANGUAGE
        if language in {"", "auto"}:
            language = None
        kwargs: dict = {
            "language": language,
            "beam_size": config.WHISPER_BEAM_SIZE,
            "vad_filter": True,
            "condition_on_previous_text": False,
        }
        prompt = hotwords.strip()
        if prompt:
            kwargs["initial_prompt"] = prompt

        try:
            raw_segments, info = self.model.transcribe(str(wav_path), **kwargs)
            raw_segments = list(raw_segments)
        except Exception as exc:
            if self.device != "cpu" and _looks_like_oom(exc):
                self._switch_cpu(progress)
                raw_segments, info = self.model.transcribe(str(wav_path), **kwargs)
                raw_segments = list(raw_segments)
            else:
                raise TranscriptionError(f"Whisper 转写失败：{exc}") from exc

        segments: list[Segment] = []
        for item in raw_segments:
            text = (item.text or "").strip()
            if not text:
                continue
            segments.append(
                Segment(
                    start_ms=int(round(item.start * 1000)),
                    end_ms=int(round(item.end * 1000)),
                    speaker="发言人0",
                    text=text,
                )
            )
        if not segments:
            raise TranscriptionError("Whisper 没有识别到语音内容。")
        if info is not None:
            logger.info(
                "Whisper 完成：language=%s p=%.2f device=%s",
                info.language,
                info.language_probability,
                self.device,
            )
        return segments

    def release(self) -> None:
        if self.fallback is not None:
            self.fallback.release()
            self.fallback = None
        self.model = None
        gc.collect()
        free_vram()
