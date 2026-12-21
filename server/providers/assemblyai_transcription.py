"""Opt-in AssemblyAI candidate: one binary upload, one creation, GET-only polls.

The configured provider registry enables this only through an explicit opt-in.
The processing protocol persists a task ID, but cannot persist an upload receipt
before creation. Unknown submissions therefore stop at uncertain.
"""
from __future__ import annotations

from dataclasses import dataclass
from http.client import HTTPSConnection
import json
import math
import os
from pathlib import Path
from queue import Empty, Queue
import re
import socket
import stat
from threading import Event, Thread
import time
from typing import BinaryIO, Callable
from urllib.parse import urlsplit

from server.processing import RemoteResult


_HOST = "api.assemblyai.com"
_MODEL = "assemblyai-stt-3-7"
_CHUNK_BYTES = 64 * 1024
_MAX_AUDIO_BYTES = 512 * 1024 * 1024
_MAX_RECEIPT_BYTES = 64 * 1024
_MAX_POLL_BYTES = 16 * 1024 * 1024
_MAX_TEXT_BYTES = 2 * 1024 * 1024
_ID = re.compile(r"[A-Za-z0-9][A-Za-z0-9_-]{7,127}\Z")
_REJECTED = {400, 401, 402, 403, 404, 405, 413, 415, 422}


@dataclass(frozen=True)
class _Reply:
    status: int | None = None
    body: bytes = b""
    retry_after: str | None = None


def _json(reply: _Reply) -> dict | None:
    try:
        data = json.loads(reply.body.decode("utf-8"))
        return data if isinstance(data, dict) else None
    except (ValueError, UnicodeError, RecursionError):
        return None


def _safe_id(value) -> bool:
    return isinstance(value, str) and _ID.fullmatch(value) is not None


def _upload_url(data: dict | None) -> str | None:
    value = data.get("upload_url") if data else None
    if (not isinstance(value, str) or len(value) > 2048 or
            any(ord(char) < 33 or ord(char) > 126 for char in value)):
        return None
    try:
        url = urlsplit(value)
        if (url.scheme == "https" and url.netloc == "cdn.assemblyai.com" and
                re.fullmatch(r"/upload/[A-Za-z0-9_-]{8,256}", url.path) and
                not url.query and not url.fragment):
            return value
    except ValueError:
        pass
    return None


def _unchanged(before: os.stat_result, after: os.stat_result) -> bool:
    return all(getattr(before, name) == getattr(after, name)
               for name in ("st_dev", "st_ino", "st_size", "st_mtime_ns"))


class _Budget:
    def __init__(self, key: str, seconds: float) -> None:
        self.key = key
        self.deadline = time.monotonic() + seconds
        self.stopped = Event()
        self.connection = None
        self.live_socket = None

    def remaining(self) -> float:
        remaining = self.deadline - time.monotonic()
        if self.stopped.is_set() or remaining <= 0:
            raise TimeoutError()
        return remaining

    def close(self) -> None:
        self.stopped.set()
        # HTTPConnection may transfer this socket to a Connection: close
        # response, so keep its reference until the response itself is closed.
        active_socket = self.live_socket
        if active_socket is not None:
            try:
                active_socket.shutdown(socket.SHUT_RDWR)
            except OSError:
                pass
        if self.connection is not None:
            self.connection.close()

    def request(self, method: str, path: str, *, body: bytes | BinaryIO = b"",
                size: int = 0, binary: bool = False,
                response_limit: int = _MAX_RECEIPT_BYTES) -> _Reply:
        connection = HTTPSConnection(_HOST, timeout=min(20.0, self.remaining()))
        # Explicit connect only; deadline cleanup must never trigger a new
        # implicit connection when sending on the just-closed socket.
        connection.auto_open = 0
        self.connection = connection
        self.live_socket = None
        response = None
        try:
            connection.connect()
            self.live_socket = connection.sock
            connection.sock.settimeout(self.remaining())
            connection.putrequest(method, path, skip_accept_encoding=True)
            connection.putheader("Authorization", self.key)
            connection.putheader("Accept", "application/json")
            connection.putheader("Accept-Encoding", "identity")
            connection.putheader("Connection", "close")
            connection.putheader("Content-Length", str(size))
            if method == "POST":
                connection.putheader("Content-Type", "application/octet-stream" if binary else "application/json")
            connection.endheaders()
            if binary:
                remaining_bytes = size
                while remaining_bytes:
                    self.remaining()
                    chunk = body.read(min(_CHUNK_BYTES, remaining_bytes))
                    if not chunk:
                        raise OSError()
                    connection.sock.settimeout(self.remaining())
                    connection.send(chunk)
                    remaining_bytes -= len(chunk)
            elif body:
                connection.sock.settimeout(self.remaining())
                connection.send(body)
            connection.sock.settimeout(self.remaining())
            response = connection.getresponse()
            # Never retain/read rejection bodies, which can echo private data.
            raw = response.read(response_limit + 1) if response.status == 200 else b""
            self.remaining()
            if (len(raw) > response_limit or
                    (response.status == 200 and response.length not in (None, 0))):
                return _Reply()
            return _Reply(response.status, raw, response.getheader("Retry-After"))
        finally:
            if response is not None:
                response.close()
            connection.close()


class AssemblyAITranscriptionProvider:
    """Candidate for explicit registration, with no environment/account access."""

    name = "assemblyai-transcribe-v1"

    def __init__(self, api_key: str, *, request_timeout: float = 120.0) -> None:
        if (not isinstance(api_key, str) or not api_key or
                any(ord(char) < 33 or ord(char) > 126 for char in api_key)):
            raise ValueError("invalid_transcription_api_key")
        if (isinstance(request_timeout, bool) or not isinstance(request_timeout, (int, float)) or
                not 0 < request_timeout <= 180 or not math.isfinite(request_timeout)):
            raise ValueError("invalid_transcription_timeout")
        self._api_key = api_key
        self._timeout = float(request_timeout)

    def __repr__(self) -> str:
        return "AssemblyAITranscriptionProvider(api_key=<redacted>)"

    @staticmethod
    def _unknown() -> RemoteResult:
        return RemoteResult("uncertain", retry_after=300, error_code="transcription_outcome_unknown")

    @staticmethod
    def _waiting(task_id: str, delay: float = 15) -> RemoteResult:
        return RemoteResult("waiting", task_id=task_id, retry_after=delay)

    def _run(self, work: Callable[[_Budget], RemoteResult], fallback: RemoteResult) -> RemoteResult:
        budget = _Budget(self._api_key, self._timeout)
        results: Queue[RemoteResult] = Queue(maxsize=1)

        def perform() -> None:
            result = fallback
            try:
                result = work(budget)
            except Exception:
                # Even a failed response read may follow an accepted creation.
                # Do not expose exception text, URLs, credentials or documents.
                pass
            finally:
                if not budget.stopped.is_set():
                    results.put_nowait(result)

        Thread(target=perform, name="transcription-http", daemon=True).start()
        try:
            result = results.get(timeout=max(0.0, budget.deadline - time.monotonic()))
            return result if time.monotonic() < budget.deadline else fallback
        except Empty:
            return fallback
        finally:
            budget.close()

    def submit(self, stage: str, source: Path, idempotency_key: str) -> RemoteResult:
        if stage != "transcribe":
            return RemoteResult("failed", error_code="unsupported_stage")
        try:
            before = source.stat()
            if not stat.S_ISREG(before.st_mode) or not 0 < before.st_size <= _MAX_AUDIO_BYTES:
                return RemoteResult("failed", error_code="invalid_transcription_input")
        except OSError:
            return RemoteResult("failed", error_code="invalid_transcription_input")

        def create(budget: _Budget) -> RemoteResult:
            budget.remaining()
            with source.open("rb") as audio:
                if not _unchanged(before, os.fstat(audio.fileno())):
                    return RemoteResult("failed", error_code="invalid_transcription_input")
                uploaded = budget.request("POST", "/v2/upload", body=audio,
                                          size=before.st_size, binary=True)
                if not _unchanged(before, os.fstat(audio.fileno())):
                    return self._unknown()
            if uploaded.status in _REJECTED or (uploaded.status is not None and 300 <= uploaded.status < 400):
                return RemoteResult("failed", error_code="transcription_upload_rejected")
            url = _upload_url(_json(uploaded)) if uploaded.status == 200 else None
            if url is None:
                return self._unknown()
            # The URL is sent only to the fixed API host, never fetched locally.
            # No filename, user metadata, internal key or optional paid AI task.
            raw = json.dumps({"audio_url": url, "speech_models": [_MODEL],
                              "language_code": "zh", "language_detection": False},
                             separators=(",", ":")).encode("utf-8")
            submitted = budget.request("POST", "/v2/transcript", body=raw, size=len(raw))
            if submitted.status in _REJECTED or (submitted.status is not None and 300 <= submitted.status < 400):
                return RemoteResult("failed", error_code="transcription_creation_rejected")
            data = _json(submitted) if submitted.status == 200 else None
            task_id = data.get("id") if data else None
            # Persist every valid task ID first; any terminal status/text is
            # retrieved later by GET, allowing restart-safe polling.
            return self._waiting(task_id) if _safe_id(task_id) else self._unknown()

        # There is no documented creation idempotency contract. The internal
        # key is intentionally neither sent nor represented as a retry promise.
        return self._run(create, self._unknown())

    def poll(self, task_id: str) -> RemoteResult:
        if not _safe_id(task_id):
            return RemoteResult("failed", error_code="invalid_transcription_task_id")

        def fetch(budget: _Budget) -> RemoteResult:
            reply = budget.request("GET", "/v2/transcript/" + task_id,
                                   response_limit=_MAX_POLL_BYTES)
            # HTTP rejection is not proof that an existing paid task failed.
            # Preserve its ID so corrected credentials resume GET rather than
            # exposing the framework's clear-ID-and-create manual retry path.
            if reply.status == 429:
                try:
                    delay = float(reply.retry_after)
                    if math.isfinite(delay):
                        return self._waiting(task_id, min(3600, max(1, delay)))
                except (TypeError, ValueError, OverflowError):
                    pass
                return self._waiting(task_id, 60)
            data = _json(reply) if reply.status == 200 else None
            if not data or data.get("id") != task_id:
                return self._waiting(task_id, 60)
            if data.get("status") == "error":
                return RemoteResult("failed", task_id=task_id, error_code="transcription_remote_failed")
            if data.get("status") in {"queued", "processing"}:
                return self._waiting(task_id)
            text = data.get("text")
            if (data.get("status") != "completed" or data.get("error") or not isinstance(text, str) or
                    not text.strip() or "\x00" in text or len(text.encode("utf-8")) > _MAX_TEXT_BYTES):
                return self._waiting(task_id, 60)
            from .transcript_timing import timing_files
            return RemoteResult("succeeded", task_id=task_id, text=text.strip() + "\n", files=timing_files(data))

        # GET retries retain the same ID and cannot create another paid job.
        return self._run(fetch, self._waiting(task_id, 30))

    def lookup(self, idempotency_key: str) -> RemoteResult | None:
        # Unknown creation outcomes have no documented lookup-by-key endpoint.
        # Returning None leaves the existing stage uncertain without any POST.
        return None
