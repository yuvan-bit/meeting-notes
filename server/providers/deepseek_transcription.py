"""Durable DeepSeek speech-to-text; one bounded audio POST per dispatch.

The API has no documented idempotency or lookup operation. A journal is marked
submitting before every POST; unknown outcomes stay uncertain across restarts.
Audio is fully decoded locally before submission, never silently truncated.
"""
from __future__ import annotations

import hashlib
from http.client import HTTPSConnection
import json
import math
import os
from pathlib import Path
from queue import Empty, Queue
import re
import shutil
import socket
import subprocess
from threading import Event, Thread
import time
import wave

from server.processing import RemoteResult
from server.uploads import UploadBusy, sync_directory, upload_lock
from .deepseek_summary import _retry_delay

_HOST = "api.deepseek.com"
_PATH = "/v1/tools/asr"
_MAX_SOURCE_BYTES = 512 * 1024 * 1024
_MAX_PART_BYTES = 8 * 1024 * 1024
_MAX_DURATION_SECONDS = 6 * 3600
_PART_SECONDS = 110
_SAMPLE_RATE = 16000
_MAX_PARTS = math.ceil(_MAX_DURATION_SECONDS / _PART_SECONDS) + 1
_MAX_TEXT_BYTES = 20 * 1024 * 1024
_MAX_RESPONSE_BYTES = 512 * 1024
_DECODE_TIMEOUT = 180
_KEY = re.compile(r"[a-f0-9]{64}\Z")
_REJECTED = {400, 401, 402, 403, 404, 405, 413, 415, 422}


def _identity(path: Path) -> list[int]:
    value = path.stat()
    return [value.st_dev, value.st_ino, value.st_size, value.st_mtime_ns]


def _sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as handle:
        for chunk in iter(lambda: handle.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


class DeepSeekTranscriptionProvider:
    name = "deepseek-transcribe-chunks-v1"

    def __init__(self, settings, api_key: str, *, request_timeout: float = 120.0):
        if (not isinstance(api_key, str) or not api_key or
                any(ord(char) < 33 or ord(char) > 126 for char in api_key)):
            raise ValueError("invalid_transcription_api_key")
        if (isinstance(request_timeout, bool) or not isinstance(request_timeout, (int, float)) or
                not 0 < request_timeout <= 180 or not math.isfinite(request_timeout)):
            raise ValueError("invalid_transcription_timeout")
        self.settings, self._api_key, self._timeout = settings, api_key, float(request_timeout)
        self.root = settings.data_dir / "processing-transcription"
        # The executable is resolved once, never supplied by uploaded metadata.
        self._ffmpeg = shutil.which("ffmpeg")

    def __repr__(self):
        return "DeepSeekTranscriptionProvider(credentials=<redacted>)"

    def _folder(self, key):
        if not isinstance(key, str) or not _KEY.fullmatch(key):
            raise ValueError("invalid_transcription_task_id")
        folder = self.root / key
        if folder.is_symlink() or (self.root.exists() and self.root.is_symlink()):
            raise ValueError("invalid_transcription_state")
        return folder

    def _save(self, folder, state):
        folder.mkdir(parents=True, exist_ok=True, mode=0o700)
        path, temporary = folder / "state.json", folder / "state.next"
        if folder.is_symlink() or path.is_symlink() or temporary.is_symlink():
            raise ValueError("invalid_transcription_state")
        with temporary.open("w", encoding="utf-8") as output:
            json.dump(state, output, ensure_ascii=False, separators=(",", ":"))
            output.flush()
            os.fsync(output.fileno())
        os.replace(temporary, path)
        sync_directory(folder)

    def _load(self, folder):
        path = folder / "state.json"
        if not path.exists():
            return None
        if path.is_symlink() or path.stat().st_size > _MAX_TEXT_BYTES + 512 * 1024:
            raise ValueError("invalid_transcription_state")
        state = json.loads(path.read_text(encoding="utf-8"))
        if (not isinstance(state, dict) or state.get("version") != 1 or
                state.get("phase") not in {"ready", "submitting", "uncertain", "done", "failed"} or
                not isinstance(state.get("source"), str) or
                not _KEY.fullmatch(str(state.get("source_sha256", ""))) or
                not isinstance(state.get("source_identity"), list) or
                len(state["source_identity"]) != 4 or
                not all(type(x) is int and x >= 0 for x in state["source_identity"]) or
                not isinstance(state.get("parts"), list) or not 0 < len(state["parts"]) <= _MAX_PARTS or
                not isinstance(state.get("outputs"), list) or
                len(state["outputs"]) > len(state["parts"]) or
                not all(isinstance(x, str) and "\x00" not in x for x in state["outputs"])):
            raise ValueError("invalid_transcription_state")
        total_frames = 0
        for index, part in enumerate(state["parts"]):
            if (not isinstance(part, dict) or part.get("name") != f"{index:05d}.wav" or
                    type(part.get("frames")) is not int or
                    not 0 < part["frames"] <= 120 * _SAMPLE_RATE or
                    not _KEY.fullmatch(str(part.get("sha256", "")))):
                raise ValueError("invalid_transcription_state")
            total_frames += part["frames"]
        if (total_frames > _MAX_DURATION_SECONDS * _SAMPLE_RATE or
                sum(len(x.encode("utf-8")) for x in state["outputs"]) > _MAX_TEXT_BYTES or
                ((state["phase"] == "done") != (len(state["outputs"]) == len(state["parts"]))) or
                (state["phase"] == "failed" and state.get("error") not in {
                    "transcription_source_changed", "transcription_request_rejected"})):
            raise ValueError("invalid_transcription_state")
        self._source_path(state["source"])
        return state

    def _source_path(self, relative):
        path = self.settings.audio_dir / relative
        root = self.settings.audio_dir.resolve()
        resolved = path.resolve()
        if path.is_symlink() or resolved == root or root not in resolved.parents:
            raise ValueError("invalid_transcription_source")
        return resolved

    def _prepare(self, folder, source):
        try:
            return self._prepare_audio(folder, source)
        except Exception:
            # No remote request is made during preparation. Reclaim only our
            # known decoded filenames, never source files or arbitrary entries.
            parts = folder / "parts"
            try:
                if not folder.is_symlink() and not parts.is_symlink() and parts.is_dir():
                    for part in parts.iterdir():
                        if (not part.is_symlink() and part.is_file() and
                                re.fullmatch(r"\d{5}\.wav", part.name)):
                            part.unlink()
                    sync_directory(parts)
            except OSError:
                pass
            raise

    def _prepare_audio(self, folder, source):
        source = Path(source)
        root = self.settings.audio_dir.resolve()
        resolved = source.resolve()
        if source.is_symlink() or root not in resolved.parents or not resolved.is_file():
            raise ValueError("invalid_transcription_source")
        before = _identity(resolved)
        if not 0 < before[2] <= _MAX_SOURCE_BYTES:
            raise ValueError("invalid_transcription_source")
        if not self._ffmpeg:
            raise ValueError("transcription_decoder_unavailable")
        # Reserve the worst case before decoding. This is an upper bound, not a
        # licence to truncate audio when disk space or a decoder deadline fails.
        if shutil.disk_usage(self.settings.data_dir).free < 2 * _MAX_DURATION_SECONDS * _SAMPLE_RATE + 64 * 1024**2:
            raise ValueError("transcription_disk_space_low")
        digest = _sha256(resolved)
        folder.mkdir(parents=True, exist_ok=True, mode=0o700)
        parts = folder / "parts"
        if parts.is_symlink():
            raise ValueError("invalid_transcription_state")
        # No state means no request could have been sent. Only known preparation
        # filenames may be removed after an interrupted local decode.
        parts.mkdir(exist_ok=True, mode=0o700)
        for old in parts.iterdir():
            if old.is_symlink() or not old.is_file() or not re.fullmatch(r"\d{5}\.wav", old.name):
                raise ValueError("invalid_transcription_state")
            old.unlink()
        try:
            subprocess.run([self._ffmpeg, "-nostdin", "-hide_banner", "-loglevel", "error", "-y",
                "-protocol_whitelist", "file,pipe",
                "-format_whitelist", "mov,mp3,wav,ogg,flac,aac,matroska,webm",
                "-i", str(resolved), "-map", "0:a:0", "-vn", "-sn", "-dn",
                "-t", str(_MAX_DURATION_SECONDS + 1),
                "-ac", "1", "-ar", str(_SAMPLE_RATE), "-c:a", "pcm_s16le",
                "-f", "segment", "-segment_time", str(_PART_SECONDS),
                "-segment_format", "wav", "-reset_timestamps", "1", str(parts / "%05d.wav")],
                stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                timeout=_DECODE_TIMEOUT, check=True)
        except (OSError, subprocess.SubprocessError):
            raise ValueError("transcription_decode_failed") from None
        if before != _identity(resolved) or digest != _sha256(resolved):
            raise ValueError("transcription_source_changed")
        values, frames = [], 0
        for index, part in enumerate(sorted(parts.iterdir())):
            if (part.is_symlink() or part.name != f"{index:05d}.wav" or
                    not 0 < part.stat().st_size <= _MAX_PART_BYTES or index >= _MAX_PARTS):
                raise ValueError("transcription_decode_invalid")
            with wave.open(str(part), "rb") as audio:
                count = audio.getnframes()
                if (audio.getnchannels(), audio.getsampwidth(), audio.getframerate(), audio.getcomptype()) != (1, 2, _SAMPLE_RATE, "NONE"):
                    raise ValueError("transcription_decode_invalid")
                if not 0 < count <= 120 * _SAMPLE_RATE:
                    raise ValueError("transcription_decode_invalid")
                # A partial WAV header/body must not be billed as a valid slice.
                if len(audio.readframes(count)) != count * 2:
                    raise ValueError("transcription_decode_invalid")
            frames += count
            # Windows FlushFileBuffers requires a writable file handle.
            with part.open("r+b") as handle:
                os.fsync(handle.fileno())
            values.append({"name": part.name, "frames": count, "sha256": _sha256(part)})
        if not values or frames > _MAX_DURATION_SECONDS * _SAMPLE_RATE:
            raise ValueError("transcription_duration_limit")
        sync_directory(parts)
        state = {"version": 1, "source": resolved.relative_to(root).as_posix(),
                 "source_identity": before, "source_sha256": digest,
                 "parts": values, "outputs": [], "phase": "ready"}
        self._save(folder, state)
        return state

    @staticmethod
    def _key(idempotency_key):
        if not isinstance(idempotency_key, str) or not 0 < len(idempotency_key) <= 512:
            raise ValueError("invalid_transcription_operation")
        return hashlib.sha256(idempotency_key.encode("utf-8")).hexdigest()

    def submit(self, stage, source, idempotency_key):
        if stage != "transcribe":
            return RemoteResult("failed", error_code="unsupported_stage")
        key = None
        try:
            key = self._key(idempotency_key)
            folder = self._folder(key)
            with upload_lock(self.settings, "deepseek-transcribe:" + key):
                state = self._load(folder)
                if state is None:
                    state = self._prepare(folder, source)
                    # Decode and HTTP each receive their own dispatcher lease.
                    return RemoteResult("waiting", task_id=key, retry_after=1)
                elif Path(source).resolve() != self._source_path(state["source"]):
                    return RemoteResult("failed", task_id=key, error_code="transcription_source_changed")
                return self._step(key, folder, state)
        except UploadBusy:
            return RemoteResult("waiting", task_id=key, retry_after=5)
        except (OSError, ValueError, UnicodeError, wave.Error, RecursionError):
            return RemoteResult("failed", task_id=key, error_code="transcription_state_unavailable")

    def poll(self, task_id):
        try:
            folder = self._folder(task_id)
            with upload_lock(self.settings, "deepseek-transcribe:" + task_id):
                state = self._load(folder)
                if state is None:
                    return RemoteResult("uncertain", task_id=task_id, error_code="transcription_state_missing")
                return self._step(task_id, folder, state)
        except UploadBusy:
            return RemoteResult("waiting", task_id=task_id, retry_after=5)
        except (OSError, ValueError, UnicodeError, wave.Error, RecursionError):
            return RemoteResult("uncertain", task_id=task_id if isinstance(task_id, str) and _KEY.fullmatch(task_id) else None,
                                error_code="transcription_state_unavailable")

    def lookup(self, idempotency_key):
        key = None
        try:
            key = self._key(idempotency_key)
            state = self._load(self._folder(key))
            if state is not None:
                status = "uncertain" if state["phase"] in {"submitting", "uncertain"} else "waiting"
                return RemoteResult(status, task_id=key, retry_after=5)
        except (OSError, ValueError, UnicodeError, RecursionError):
            return RemoteResult("uncertain", task_id=key, error_code="transcription_state_unavailable")
        return None

    def _step(self, key, folder, state):
        phase = state["phase"]
        if phase in {"submitting", "uncertain"}:
            return RemoteResult("uncertain", task_id=key, error_code="transcription_outcome_unknown", retry_after=300)
        if phase == "failed":
            if state.get("error") != "transcription_request_rejected":
                return RemoteResult("failed", task_id=key, error_code=state.get("error", "transcription_part_failed"))
            # Dispatcher stops polling failed stages. A subsequent poll is only
            # scheduled by an explicit retry preserving this task and its parts.
            state.update(phase="ready")
        if phase == "done":
            return self._completed(key, state)
        source = self._source_path(state["source"])
        if _identity(source) != state["source_identity"] or _sha256(source) != state["source_sha256"]:
            state.update(phase="failed", error="transcription_source_changed")
            self._save(folder, state)
            return RemoteResult("failed", task_id=key, error_code=state["error"])
        index = len(state["outputs"])
        part = folder / "parts" / state["parts"][index]["name"]
        if (part.is_symlink() or part.parent.is_symlink() or not 0 < part.stat().st_size <= _MAX_PART_BYTES or
                _sha256(part) != state["parts"][index]["sha256"]):
            return RemoteResult("uncertain", task_id=key, error_code="transcription_part_unavailable")
        raw = part.read_bytes()
        state["phase"] = "submitting"
        self._save(folder, state)
        try:
            status, body, retry_after = self._post_once(raw)
        except Exception:
            status, body, retry_after = None, b"", None
        if status in {429, 503}:
            state["phase"] = "ready"
            self._save(folder, state)
            return RemoteResult("waiting", task_id=key, retry_after=_retry_delay(retry_after),
                                error_code="transcription_rate_limited" if status == 429 else "transcription_busy")
        if status in _REJECTED or (isinstance(status, int) and 300 <= status < 400):
            state.update(phase="failed", error="transcription_request_rejected")
        elif status == 200:
            try:
                data = json.loads(body)
                text, duration = data["text"], data["duration_ms"]
                request = data["request_id"]
                if (not isinstance(text, str) or "\x00" in text or len(text.encode("utf-8")) > 256 * 1024 or
                        type(duration) is not int or not 0 < duration <= 120000 or
                        abs(duration - state["parts"][index]["frames"] * 1000 / _SAMPLE_RATE) > 2000 or
                        not isinstance(request, str) or not 0 < len(request) <= 128 or
                        any(ord(char) < 33 or ord(char) > 126 for char in request)):
                    raise ValueError()
                if sum(len(x.encode("utf-8")) for x in state["outputs"]) + len(text.encode("utf-8")) > _MAX_TEXT_BYTES:
                    raise ValueError()
                state["outputs"].append(text.strip())
                state["phase"] = "done" if len(state["outputs"]) == len(state["parts"]) else "ready"
            except (ValueError, UnicodeError, KeyError, TypeError, RecursionError):
                state["phase"] = "uncertain"
        else:
            state["phase"] = "uncertain"
        self._save(folder, state)
        if len(state["outputs"]) > index:
            # The transcript was fsynced before reclaiming derived audio.
            part.unlink(missing_ok=True)
            sync_directory(part.parent)
        if state["phase"] == "done":
            return self._completed(key, state)
        if state["phase"] == "failed":
            return RemoteResult("failed", task_id=key, error_code=state["error"])
        if state["phase"] == "uncertain":
            return RemoteResult("uncertain", task_id=key, error_code="transcription_outcome_unknown", retry_after=300)
        return RemoteResult("waiting", task_id=key, retry_after=1)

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
        # These are audio slice bounds, NOT word alignment or speaker labels.
        timing = {"version": 1, "timing_status": "not_provided", "time_unit": "milliseconds",
                  "offset_origin": "uploaded_audio_start", "words": [],
                  "segment_timing_status": "audio_chunk_bounds_only", "segments": segments}
        return RemoteResult("succeeded", task_id=key, text=text + "\n",
                            files={"transcript.json": json.dumps(timing, ensure_ascii=False).encode("utf-8")})

    def _post_once(self, audio):
        boundary = "meeting-asr-" + os.urandom(12).hex()
        body = (("--" + boundary + '\r\nContent-Disposition: form-data; name="file"; filename="audio.wav"\r\n'
                 'Content-Type: audio/wav\r\n\r\n').encode("ascii") + audio +
                ("\r\n--" + boundary + "--\r\n").encode("ascii"))
        deadline, stopped, result = time.monotonic() + self._timeout, Event(), Queue(maxsize=1)
        connection = HTTPSConnection(_HOST, timeout=min(20.0, self._timeout))
        connection.auto_open = 0
        live_socket = [None]

        def work():
            reply, response = (None, b"", None), None
            try:
                connection.connect()
                live_socket[0] = connection.sock
                remaining = deadline - time.monotonic()
                if stopped.is_set() or remaining <= 0:
                    return
                connection.sock.settimeout(remaining)
                connection.request("POST", _PATH, body, {
                    "Authorization": "Bearer " + self._api_key,
                    "Content-Type": "multipart/form-data; boundary=" + boundary,
                    "Accept": "application/json", "Accept-Encoding": "identity", "Connection": "close"})
                response = connection.getresponse()
                raw = response.read(_MAX_RESPONSE_BYTES + 1) if response.status == 200 else b""
                if len(raw) <= _MAX_RESPONSE_BYTES and (response.status != 200 or response.length in (None, 0)):
                    reply = response.status, raw, response.getheader("Retry-After")
            except Exception:
                pass
            finally:
                if response is not None:
                    response.close()
                connection.close()
                if not stopped.is_set():
                    result.put_nowait(reply)

        Thread(target=work, name="deepseek-asr-http", daemon=True).start()
        try:
            value = result.get(timeout=max(0, deadline - time.monotonic()))
            return value if time.monotonic() < deadline else (None, b"", None)
        except Empty:
            return None, b"", None
        finally:
            stopped.set()
            if live_socket[0] is not None:
                try:
                    live_socket[0].shutdown(socket.SHUT_RDWR)
                except OSError:
                    pass
            connection.close()
