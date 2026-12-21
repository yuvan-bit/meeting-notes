"""Durable CPU SenseVoice transcription, one bounded local slice per dispatch.

The optional sherpa-onnx runtime is loaded only in an isolated child process.
An interrupted child has no external effect: only its current slice is repeated.
Previously fsynced text is retained, and complete audio is never silently cut.
"""
from __future__ import annotations

from array import array
import hashlib
import json
import math
import os
from pathlib import Path
import re
import shutil
import stat
import subprocess
import sys
import wave

from server.processing import RemoteResult
from server.uploads import UploadBusy, sync_directory, upload_lock

_SAMPLE_RATE = 16000
_PART_SECONDS = 30
_MAX_DURATION_SECONDS = 6 * 3600
_MAX_SOURCE_BYTES = 512 * 1024**2
_MAX_PART_BYTES = _PART_SECONDS * _SAMPLE_RATE * 2 + 65536
_MAX_PARTS = math.ceil(_MAX_DURATION_SECONDS / _PART_SECONDS) + 1
_MAX_TEXT_BYTES = 20 * 1024**2
_MAX_PART_TEXT_BYTES = 256 * 1024
_DECODE_TIMEOUT = 180
_RECOGNIZE_TIMEOUT = 210
_MAX_LOCAL_FAILURES = 3
_KEY = re.compile(r"[a-f0-9]{64}\Z")
_GENERATED = re.compile(r"\d{5}\.wav\Z")
_ERRORS = {"local_transcription_source_changed", "local_transcription_model_changed",
           "local_transcription_part_unavailable", "local_transcription_inference_failed"}


def _identity(path: Path) -> list[int]:
    value = path.stat()
    return [value.st_dev, value.st_ino, value.st_size, value.st_mtime_ns]


def _sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as handle:
        for block in iter(lambda: handle.read(1024 * 1024), b""):
            digest.update(block)
    return digest.hexdigest()


def _without_symlinks(path: Path, root: Path) -> Path:
    """Reject symlinks in every component, not just the final filename."""
    absolute, base = Path(os.path.abspath(path)), Path(os.path.abspath(root))
    if absolute != base and base not in absolute.parents:
        raise ValueError("local_transcription_path_invalid")
    current = absolute
    while True:
        if current.is_symlink():
            raise ValueError("local_transcription_path_invalid")
        if current == base:
            break
        current = current.parent
    if absolute.resolve() != absolute:
        raise ValueError("local_transcription_path_invalid")
    return absolute


def _valid_text(text) -> bool:
    return (isinstance(text, str) and "\x00" not in text and
            len(text.encode("utf-8")) <= _MAX_PART_TEXT_BYTES)


def _read_pcm(path: Path) -> array:
    with wave.open(str(path), "rb") as audio:
        if ((audio.getnchannels(), audio.getsampwidth(), audio.getframerate(), audio.getcomptype()) !=
                (1, 2, _SAMPLE_RATE, "NONE") or
                not 0 < audio.getnframes() <= _PART_SECONDS * _SAMPLE_RATE + 4096):
            raise ValueError("local_transcription_decode_invalid")
        count = audio.getnframes()
        raw = audio.readframes(count)
        if len(raw) != count * 2:
            raise ValueError("local_transcription_decode_invalid")
    samples = array("h")
    samples.frombytes(raw)
    if sys.byteorder != "little":
        samples.byteswap()
    return samples


class LocalTranscriptionProvider:
    name = "local-sensevoice-chunks-v1"

    def __init__(self, settings, model_dir: Path, *, request_timeout: float = 120.0):
        if (isinstance(request_timeout, bool) or not isinstance(request_timeout, (int, float)) or
                not math.isfinite(request_timeout) or not 0 < request_timeout <= _RECOGNIZE_TIMEOUT):
            raise ValueError("invalid_local_transcription_timeout")
        self.settings = settings
        self.model_dir = Path(model_dir).absolute()
        self._timeout = float(request_timeout)
        self.root = settings.data_dir / "processing-local-transcription"
        self._ffmpeg = shutil.which("ffmpeg")
        self._model_cache = None

    @staticmethod
    def _key(idempotency_key):
        if not isinstance(idempotency_key, str) or not 0 < len(idempotency_key) <= 512:
            raise ValueError("invalid_local_transcription_operation")
        return hashlib.sha256(idempotency_key.encode("utf-8")).hexdigest()

    def _folder(self, key):
        if not isinstance(key, str) or not _KEY.fullmatch(key):
            raise ValueError("invalid_local_transcription_task_id")
        return _without_symlinks(self.root / key, self.settings.data_dir)

    def _source_path(self, relative):
        if (not isinstance(relative, str) or not relative or Path(relative).is_absolute() or
                ".." in Path(relative).parts):
            raise ValueError("invalid_local_transcription_source")
        path = _without_symlinks(self.settings.audio_dir / relative, self.settings.audio_dir)
        if path == self.settings.audio_dir.absolute():
            raise ValueError("invalid_local_transcription_source")
        return path

    def _models(self):
        paths = [self.model_dir / "model.int8.onnx", self.model_dir / "tokens.txt"]
        identities = []
        for path, maximum in zip(paths, [512 * 1024**2, 8 * 1024**2]):
            _without_symlinks(path, self.model_dir.parent)
            if not stat.S_ISREG(path.stat().st_mode) or not 0 < path.stat().st_size <= maximum:
                raise ValueError("local_transcription_model_unavailable")
            identities.append(_identity(path))
        if self._model_cache is None or self._model_cache[0] != identities:
            signatures = [_sha256(path) for path in paths]
            if identities != [_identity(path) for path in paths]:
                raise ValueError("local_transcription_model_changed")
            self._model_cache = identities, signatures
        return paths, self._model_cache[1]

    def _save(self, folder, state):
        _without_symlinks(folder, self.settings.data_dir)
        folder.mkdir(parents=True, exist_ok=True, mode=0o700)
        path, temporary = folder / "state.json", folder / "state.next"
        _without_symlinks(path, self.settings.data_dir)
        _without_symlinks(temporary, self.settings.data_dir)
        with temporary.open("w", encoding="utf-8") as output:
            json.dump(state, output, ensure_ascii=False, separators=(",", ":"))
            output.flush()
            os.fsync(output.fileno())
        os.replace(temporary, path)
        sync_directory(folder)

    def _load(self, folder):
        path = _without_symlinks(folder / "state.json", self.settings.data_dir)
        if not path.exists():
            return None
        if not stat.S_ISREG(path.stat().st_mode) or path.stat().st_size > _MAX_TEXT_BYTES + 1024**2:
            raise ValueError("invalid_local_transcription_state")
        state = json.loads(path.read_text(encoding="utf-8"))
        if (not isinstance(state, dict) or state.get("version") != 1 or
                state.get("operation_sha256") != folder.name or
                state.get("phase") not in {"preparing", "ready", "recognizing", "done", "failed"} or
                not _KEY.fullmatch(str(state.get("source_sha256", ""))) or
                not isinstance(state.get("source_identity"), list) or len(state["source_identity"]) != 4 or
                not all(type(x) is int and x >= 0 for x in state["source_identity"]) or
                not isinstance(state.get("model_sha256"), list) or len(state["model_sha256"]) != 2 or
                not all(isinstance(x, str) and _KEY.fullmatch(x) for x in state["model_sha256"]) or
                not isinstance(state.get("parts"), list) or len(state["parts"]) > _MAX_PARTS or
                not isinstance(state.get("outputs"), list) or len(state["outputs"]) > len(state["parts"]) or
                not all(_valid_text(x) for x in state["outputs"]) or
                type(state.get("failures")) is not int or not 0 <= state["failures"] <= _MAX_LOCAL_FAILURES):
            raise ValueError("invalid_local_transcription_state")
        frames = 0
        for index, part in enumerate(state["parts"]):
            if (not isinstance(part, dict) or part.get("name") != f"{index:05d}.wav" or
                    type(part.get("frames")) is not int or
                    not 0 < part["frames"] <= _PART_SECONDS * _SAMPLE_RATE + 4096 or
                    not _KEY.fullmatch(str(part.get("sha256", "")))):
                raise ValueError("invalid_local_transcription_state")
            frames += part["frames"]
        preparing = state["phase"] == "preparing"
        if (frames > _MAX_DURATION_SECONDS * _SAMPLE_RATE or
                (preparing and (state["parts"] or state["outputs"])) or
                (not preparing and not state["parts"]) or
                sum(len(x.encode("utf-8")) for x in state["outputs"]) > _MAX_TEXT_BYTES or
                (not preparing and ((state["phase"] == "done") != (len(state["outputs"]) == len(state["parts"])))) or
                (state["phase"] == "failed" and state.get("error") not in _ERRORS)):
            raise ValueError("invalid_local_transcription_state")
        self._source_path(state.get("source"))
        return state

    def _clean_preparation(self, folder):
        parts = _without_symlinks(folder / "parts", self.settings.data_dir)
        if parts.is_dir():
            for path in parts.iterdir():
                if path.is_symlink() or not path.is_file() or not _GENERATED.fullmatch(path.name):
                    raise ValueError("invalid_local_transcription_state")
                path.unlink()
            sync_directory(parts)

    def _prepare(self, folder, source):
        try:
            return self._prepare_audio(folder, source)
        except Exception:
            try:
                self._clean_preparation(folder)
            except (OSError, ValueError):
                pass
            raise

    def _prepare_audio(self, folder, source):
        path = _without_symlinks(Path(source), self.settings.audio_dir)
        if not stat.S_ISREG(path.stat().st_mode):
            raise ValueError("invalid_local_transcription_source")
        before = _identity(path)
        if not 0 < before[2] <= _MAX_SOURCE_BYTES or not self._ffmpeg:
            raise ValueError("invalid_local_transcription_source")
        _, models = self._models()
        if shutil.disk_usage(self.settings.data_dir).free < 2 * _MAX_DURATION_SECONDS * _SAMPLE_RATE + 64 * 1024**2:
            raise ValueError("local_transcription_disk_space_low")
        digest = _sha256(path)
        folder.mkdir(parents=True, exist_ok=True, mode=0o700)
        # Preparation has no external effect. Persist enough source information
        # before decoding so a process death can safely restart local decoding.
        state = {"version": 1, "operation_sha256": folder.name,
                 "source": path.relative_to(self.settings.audio_dir.absolute()).as_posix(),
                 "source_identity": before, "source_sha256": digest, "model_sha256": models,
                 "parts": [], "outputs": [], "phase": "preparing", "failures": 0}
        self._save(folder, state)
        parts = _without_symlinks(folder / "parts", self.settings.data_dir)
        parts.mkdir(exist_ok=True, mode=0o700)
        self._clean_preparation(folder)
        try:
            subprocess.run([self._ffmpeg, "-nostdin", "-hide_banner", "-loglevel", "error", "-y",
                "-protocol_whitelist", "file,pipe",
                "-format_whitelist", "mov,mp3,wav,ogg,flac,aac,matroska,webm",
                "-threads", "1", "-filter_threads", "1",
                "-i", str(path), "-map", "0:a:0", "-vn", "-sn", "-dn",
                "-t", str(_MAX_DURATION_SECONDS + 1), "-threads", "1",
                "-ac", "1", "-ar", str(_SAMPLE_RATE), "-c:a", "pcm_s16le",
                "-f", "segment", "-segment_time", str(_PART_SECONDS), "-segment_format", "wav",
                "-reset_timestamps", "1", str(parts / "%05d.wav")],
                stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                timeout=_DECODE_TIMEOUT, check=True)
        except (OSError, subprocess.SubprocessError):
            raise ValueError("local_transcription_decode_failed") from None
        if before != _identity(path) or digest != _sha256(path):
            raise ValueError("local_transcription_source_changed")
        values, frames = [], 0
        for index, part in enumerate(sorted(parts.iterdir())):
            _without_symlinks(part, self.settings.data_dir)
            if (part.name != f"{index:05d}.wav" or not stat.S_ISREG(part.stat().st_mode) or
                    not 0 < part.stat().st_size <= _MAX_PART_BYTES or index >= _MAX_PARTS):
                raise ValueError("local_transcription_decode_invalid")
            samples = _read_pcm(part)
            count = len(samples)
            frames += count
            with part.open("r+b") as handle:
                os.fsync(handle.fileno())
            values.append({"name": part.name, "frames": count, "sha256": _sha256(part)})
        if not values or frames > _MAX_DURATION_SECONDS * _SAMPLE_RATE:
            raise ValueError("local_transcription_duration_limit")
        sync_directory(parts)
        state.update(parts=values, phase="ready")
        self._save(folder, state)
        return state

    def submit(self, stage, source, idempotency_key):
        if stage != "transcribe":
            return RemoteResult("failed", error_code="unsupported_stage")
        key = None
        try:
            key = self._key(idempotency_key)
            folder = self._folder(key)
            with upload_lock(self.settings, "local-transcribe:" + key):
                state = self._load(folder)
                if state is None:
                    self._prepare(folder, source)
                    # Decode and recognition use separate dispatcher leases.
                    return RemoteResult("waiting", task_id=key, retry_after=1)
                if _without_symlinks(Path(source), self.settings.audio_dir) != self._source_path(state["source"]):
                    return RemoteResult("failed", task_id=key, error_code="local_transcription_source_changed")
                return self._step(key, folder, state)
        except UploadBusy:
            return RemoteResult("waiting", task_id=key, retry_after=5)
        except (OSError, ValueError, UnicodeError, wave.Error, RecursionError):
            return RemoteResult("failed", task_id=key, error_code="local_transcription_state_unavailable")

    def poll(self, task_id):
        try:
            folder = self._folder(task_id)
            with upload_lock(self.settings, "local-transcribe:" + task_id):
                state = self._load(folder)
                if state is None:
                    return RemoteResult("failed", task_id=task_id, error_code="local_transcription_state_missing")
                return self._step(task_id, folder, state)
        except UploadBusy:
            return RemoteResult("waiting", task_id=task_id, retry_after=5)
        except (OSError, ValueError, UnicodeError, wave.Error, RecursionError):
            return RemoteResult("failed", task_id=task_id if isinstance(task_id, str) and _KEY.fullmatch(task_id) else None,
                                error_code="local_transcription_state_unavailable")

    def lookup(self, idempotency_key):
        key = None
        try:
            key = self._key(idempotency_key)
            state = self._load(self._folder(key))
            if state is not None:
                if state["phase"] == "done":
                    return self._completed(key, state)
                return RemoteResult("waiting", task_id=key, retry_after=1)
        except (OSError, ValueError, UnicodeError, RecursionError):
            return RemoteResult("failed", task_id=key, error_code="local_transcription_state_unavailable")
        # No state means preparation had not reached its first durable write.
        # A retry can safely enter submit again: no remote billing is involved.
        return RemoteResult("retry", retry_after=1)

    def _permanent_failure(self, key, folder, state, error):
        state.update(phase="failed", error=error)
        self._save(folder, state)
        return RemoteResult("failed", task_id=key, error_code=error)

    def _step(self, key, folder, state):
        if state["phase"] == "done":
            return self._completed(key, state)
        if state["phase"] == "preparing":
            source = self._source_path(state["source"])
            if (not source.is_file() or _identity(source) != state["source_identity"] or
                    _sha256(source) != state["source_sha256"]):
                # Preparing states have no parts, so leave the valid resumable
                # journal intact and fail rather than invent a completed slice.
                return RemoteResult("failed", task_id=key, error_code="local_transcription_source_changed")
            if self._models()[1] != state["model_sha256"]:
                return RemoteResult("failed", task_id=key, error_code="local_transcription_model_changed")
            self._prepare(folder, source)
            return RemoteResult("waiting", task_id=key, retry_after=1)
        if state["phase"] == "failed":
            if state["error"] != "local_transcription_inference_failed":
                return RemoteResult("failed", task_id=key, error_code=state["error"])
            # The failed stage is only polled again after an explicit retry.
            state.update(phase="ready", failures=0)
        source = self._source_path(state["source"])
        if (not source.is_file() or _identity(source) != state["source_identity"] or
                _sha256(source) != state["source_sha256"]):
            return self._permanent_failure(key, folder, state, "local_transcription_source_changed")
        try:
            _, models = self._models()
            if models != state["model_sha256"]:
                raise ValueError()
        except (OSError, ValueError):
            return self._permanent_failure(key, folder, state, "local_transcription_model_changed")
        index = len(state["outputs"])
        part = _without_symlinks(folder / "parts" / state["parts"][index]["name"], self.settings.data_dir)
        if (not part.is_file() or not 0 < part.stat().st_size <= _MAX_PART_BYTES or
                _sha256(part) != state["parts"][index]["sha256"]):
            return self._permanent_failure(key, folder, state, "local_transcription_part_unavailable")
        state["phase"] = "recognizing"
        self._save(folder, state)
        try:
            # Signals whose peak is <=2 PCM16 steps are near digital silence.
            # Skip inference to avoid turning silence hallucinations into notes.
            samples = _read_pcm(part)
            if max(abs(x) for x in samples) <= 2:
                text = ""
            else:
                # Limit model memory and CPU across all dispatcher processes
                # and recordings, not only across repeated calls for one task.
                with upload_lock(self.settings, "local-sensevoice-engine"):
                    text = self._recognize(part)
            if not _valid_text(text):
                raise ValueError("local_transcription_invalid_result")
            text = re.sub(r"<\|[^<>|]{1,80}\|>", "", text).strip()
            if not any(char.isalnum() for char in text):
                text = ""
            if sum(len(x.encode("utf-8")) for x in state["outputs"]) + len(text.encode("utf-8")) > _MAX_TEXT_BYTES:
                raise ValueError("local_transcription_result_too_large")
        except UploadBusy:
            state["phase"] = "ready"
            self._save(folder, state)
            return RemoteResult("waiting", task_id=key, retry_after=5)
        except Exception:
            state["failures"] += 1
            state["phase"] = "failed" if state["failures"] >= _MAX_LOCAL_FAILURES else "ready"
            state["error"] = "local_transcription_inference_failed"
            self._save(folder, state)
            return RemoteResult("failed" if state["phase"] == "failed" else "waiting", task_id=key,
                                error_code=state["error"], retry_after=15)
        # The final slice must receive the same mutation checks as later slices.
        # A source or derived file changed while native inference was running
        # must not be blessed as a successful completed transcript.
        source = self._source_path(state["source"])
        if (not source.is_file() or _identity(source) != state["source_identity"] or
                _sha256(source) != state["source_sha256"]):
            return self._permanent_failure(key, folder, state, "local_transcription_source_changed")
        _without_symlinks(part, self.settings.data_dir)
        if not part.is_file() or _sha256(part) != state["parts"][index]["sha256"]:
            return self._permanent_failure(key, folder, state, "local_transcription_part_unavailable")
        if self._models()[1] != state["model_sha256"]:
            return self._permanent_failure(key, folder, state, "local_transcription_model_changed")
        state["outputs"].append(text)
        state.update(phase="done" if len(state["outputs"]) == len(state["parts"]) else "ready", failures=0)
        state.pop("error", None)
        self._save(folder, state)
        # Text is durable before derived PCM is removed. A crash before this
        # unlink cannot make a completed slice run again.
        part.unlink(missing_ok=True)
        sync_directory(part.parent)
        return self._completed(key, state) if state["phase"] == "done" else RemoteResult("waiting", task_id=key, retry_after=1)

    def _recognize(self, part):
        paths, _ = self._models()
        result = _without_symlinks(part.parent.parent / "recognition.json", self.settings.data_dir)
        result.unlink(missing_ok=True)
        environment = os.environ.copy()
        environment.update(OMP_NUM_THREADS="1", OPENBLAS_NUM_THREADS="1", MKL_NUM_THREADS="1",
                           NUMEXPR_NUM_THREADS="1", OMP_WAIT_POLICY="PASSIVE")
        # Fresh child releases all model memory after every slice and allows a
        # native-runtime hang to be killed within the processing lease.
        try:
            subprocess.run([sys.executable, "-m", "server.providers.local_transcription", "--worker",
                            str(paths[0]), str(paths[1]), str(part), str(result), str(os.getpid())],
                           cwd=str(Path(__file__).resolve().parents[2]), env=environment,
                           stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                           timeout=self._timeout, check=True)
            _without_symlinks(result, self.settings.data_dir)
            if not result.is_file() or not 0 < result.stat().st_size <= _MAX_PART_TEXT_BYTES + 128:
                raise ValueError("local_transcription_invalid_result")
            data = json.loads(result.read_text(encoding="utf-8"))
            if not isinstance(data, dict) or not _valid_text(data.get("text")):
                raise ValueError("local_transcription_invalid_result")
            return data["text"]
        finally:
            if not result.is_symlink():
                result.unlink(missing_ok=True)

    def _completed(self, key, state):
        text = "\n".join(value for value in state["outputs"] if value)
        if not text.strip():
            return RemoteResult("failed", task_id=key, error_code="transcription_no_speech")
        segments, offset = [], 0
        for part, value in zip(state["parts"], state["outputs"]):
            end = offset + part["frames"]
            segments.append({"start_ms": round(offset * 1000 / _SAMPLE_RATE),
                             "end_ms": round(end * 1000 / _SAMPLE_RATE), "text": value})
            offset = end
        timing = {"version": 1, "timing_status": "not_provided", "time_unit": "milliseconds",
                  "offset_origin": "uploaded_audio_start", "words": [],
                  "segment_timing_status": "audio_chunk_bounds_only", "segments": segments}
        return RemoteResult("succeeded", task_id=key, text=text + "\n",
                            files={"transcript.json": json.dumps(timing, ensure_ascii=False).encode("utf-8")})


def _worker(model: Path, tokens: Path, part: Path, result: Path, *, parent_pid=None):
    """Private subprocess entry point. Never downloads anything or logs audio."""
    if sys.platform.startswith("linux") and parent_pid is not None:
        import ctypes
        import signal
        # A killed dispatcher must not leave an orphan model using scarce RAM.
        # Check PPID after prctl as well, covering death before this hook ran.
        if ctypes.CDLL(None, use_errno=True).prctl(1, signal.SIGKILL, 0, 0, 0) != 0 or os.getppid() != parent_pid:
            raise RuntimeError("local_transcription_worker_parent_changed")
    import sherpa_onnx

    samples = _read_pcm(part)
    waveform = array("f", (sample / 32768.0 for sample in samples))
    recognizer = sherpa_onnx.OfflineRecognizer.from_sense_voice(
        model=str(model), tokens=str(tokens), num_threads=1, sample_rate=_SAMPLE_RATE,
        provider="cpu", language="auto", use_itn=True, debug=False)
    stream = recognizer.create_stream()
    stream.accept_waveform(_SAMPLE_RATE, waveform)
    recognizer.decode_stream(stream)
    text = stream.result.text
    if not _valid_text(text) or result.is_symlink():
        raise ValueError("local_transcription_invalid_result")
    with result.open("x", encoding="utf-8") as output:
        json.dump({"text": text}, output, ensure_ascii=False)
        output.flush()
        os.fsync(output.fileno())


if __name__ == "__main__":
    if len(sys.argv) != 7 or sys.argv[1] != "--worker":
        raise SystemExit(2)
    try:
        _worker(*(Path(value) for value in sys.argv[2:6]), parent_pid=int(sys.argv[6]))
    except Exception:
        # No model/runtime traceback or transcript enters the service log.
        raise SystemExit(1) from None
