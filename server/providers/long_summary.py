"""Durable, bounded hierarchical summaries. One HTTP operation per dispatch.

Journals contain derived note material, never credentials. A crash after marking
submitting is ambiguous and cannot automatically repeat a potentially paid call.
"""
from __future__ import annotations

import hashlib
import json
import os
from pathlib import Path
import re

from server.processing import RemoteResult
from server.uploads import UploadBusy, upload_lock, sync_directory


def split_text(text: str, budget: int = 24000) -> list[str]:
    """Lossless UTF-8 byte bound; prefer a nearby paragraph/line boundary."""
    if budget < 4:
        raise ValueError("invalid_chunk_budget")
    chunks, current, size = [], [], 0
    for char in text:
        width = len(char.encode("utf-8"))
        if size + width > budget:
            joined = "".join(current)
            boundary = joined.rfind("\n", len(joined) // 2) + 1
            if boundary:
                chunks.append(joined[:boundary])
                current = list(joined[boundary:])
                size = len("".join(current).encode("utf-8"))
            else:
                chunks.append(joined)
                current, size = [], 0
        current.append(char)
        size += width
    if current:
        chunks.append("".join(current))
    return chunks


class LongSummaryProvider:
    name = "deepseek-summary-long-v2"

    def __init__(self, settings, delegate, *, chunk_bytes: int = 24000):
        self.settings, self.delegate, self.chunk_bytes = settings, delegate, chunk_bytes
        self.root = settings.data_dir / "processing-summary"
        if getattr(delegate, "name", None) == "responses-summary-v1":
            # Provider changes never pick up another endpoint's unknown request.
            self.name = "responses-summary-long-v1"
            self.root = settings.data_dir / "processing-responses-summary"

    def __repr__(self):
        return "LongSummaryProvider(credentials=<redacted>)"

    def _folder(self, key):
        if not isinstance(key, str) or not re.fullmatch(r"[a-f0-9]{64}", key):
            raise ValueError("invalid_summary_operation")
        return self.root / key

    def _save(self, folder, state):
        folder.mkdir(parents=True, exist_ok=True)
        path = folder / "state.json"
        temporary = folder / "state.next"
        with temporary.open("w", encoding="utf-8") as out:
            json.dump(state, out, ensure_ascii=False)
            out.flush()
            os.fsync(out.fileno())
        os.replace(temporary, path)
        sync_directory(folder)

    def _load(self, folder):
        path = folder / "state.json"
        if not path.exists():
            return None
        if path.stat().st_size > self.settings.max_result_total_bytes:
            raise ValueError("summary_journal_too_large")
        state = json.loads(path.read_text(encoding="utf-8"))
        if not isinstance(state, dict) or state.get("version") != 1 or not isinstance(state.get("inputs"), list):
            raise ValueError("summary_journal_invalid")
        if (state.get("phase") not in {"ready", "submitting", "uncertain", "done", "failed"} or
                not state["inputs"] or not all(isinstance(x, str) and x for x in state["inputs"]) or
                not isinstance(state.get("outputs"), list) or
                not all(isinstance(x, str) and x.strip() for x in state["outputs"]) or
                len(state["outputs"]) > len(state["inputs"]) or
                type(state.get("level")) is not int or not 0 <= state["level"] <= 12 or
                not re.fullmatch(r"[a-f0-9]{64}", str(state.get("source_sha256", ""))) or
                (state["phase"] == "done" and not isinstance(state.get("result"), str))):
            raise ValueError("summary_journal_invalid")
        return state

    def submit(self, stage, source, idempotency_key):
        if stage != "summarize":
            return RemoteResult("failed", error_code="unsupported_stage")
        key = hashlib.sha256(idempotency_key.encode()).hexdigest()
        folder = self._folder(key)
        try:
            with upload_lock(self.settings, "long-summary:" + key):
                state = self._load(folder)
                if state is None:
                    if source.name != "transcript.txt" or not 0 < source.stat().st_size <= self.settings.max_result_file_bytes:
                        return RemoteResult("failed", error_code="invalid_summary_source")
                    raw = source.read_bytes()
                    text = raw.decode("utf-8")
                    if not text.strip() or "\x00" in text:
                        raise ValueError("invalid_summary_input")
                    chunks = split_text(text, self.chunk_bytes)
                    state = {"version": 1, "source_sha256": hashlib.sha256(raw).hexdigest(),
                             "inputs": chunks, "outputs": [], "phase": "ready", "level": 0,
                             "original_chunks": len(chunks)}
                    self._save(folder, state)
                return self._step(key, folder, state)
        except UploadBusy:
            return RemoteResult("waiting", task_id=key, retry_after=5)
        except (OSError, ValueError, UnicodeError):
            return RemoteResult("failed", task_id=key, error_code="summary_state_unavailable")

    def poll(self, task_id):
        try:
            folder = self._folder(task_id)
            with upload_lock(self.settings, "long-summary:" + task_id):
                state = self._load(folder)
                if state is None:
                    return RemoteResult("uncertain", task_id=task_id, error_code="summary_state_missing")
                return self._step(task_id, folder, state)
        except UploadBusy:
            return RemoteResult("waiting", task_id=task_id, retry_after=5)
        except (OSError, ValueError, UnicodeError):
            return RemoteResult("uncertain", task_id=task_id, error_code="summary_state_unavailable")

    def lookup(self, idempotency_key):
        key = hashlib.sha256(idempotency_key.encode()).hexdigest()
        try:
            state = self._load(self._folder(key))
            if state is not None:
                if state["phase"] in {"submitting", "uncertain"}:
                    return RemoteResult("uncertain", task_id=key, error_code="summary_outcome_unknown")
                return RemoteResult("waiting", task_id=key, retry_after=5)
        except (OSError, ValueError):
            return RemoteResult("uncertain", task_id=key, error_code="summary_state_unavailable")
        return None

    def _step(self, key, folder, state):
        phase = state["phase"]
        if phase in {"submitting", "uncertain"}:
            return RemoteResult("uncertain", task_id=key, retry_after=300, error_code="summary_outcome_unknown")
        if phase == "done":
            return RemoteResult("succeeded", task_id=key, text=state["result"])
        if phase == "failed":
            return RemoteResult("failed", task_id=key, error_code="summary_part_failed")
        index = len(state["outputs"])
        if index == len(state["inputs"]):
            if len(state["outputs"]) == 1:
                state.update(phase="done", result=state["outputs"][0])
                self._save(folder, state)
                return RemoteResult("succeeded", task_id=key, text=state["result"])
            if state["level"] >= 12:
                state["phase"] = "failed"
                self._save(folder, state)
                return RemoteResult("failed", task_id=key, error_code="summary_reduction_limit")
            combined = "\n\n".join(f"[来源片段 {i+1}]\n{value}" for i,value in enumerate(state["outputs"]))
            # Reduction must fit and shrink. Never silently discard trailing text.
            pieces = split_text(combined, self.chunk_bytes)
            if len(pieces) >= len(state["inputs"]) and len(pieces) > 1:
                state["phase"] = "failed"
                self._save(folder, state)
                return RemoteResult("failed", task_id=key, error_code="summary_did_not_reduce")
            state.update(inputs=pieces, outputs=[], level=state["level"] + 1)
            self._save(folder, state)
            return RemoteResult("waiting", task_id=key, retry_after=1)
        chunk = state["inputs"][index]
        part = folder / "part"
        part.mkdir(exist_ok=True)
        source = part / "transcript.txt"
        source.write_bytes(chunk.encode("utf-8"))
        state["phase"] = "submitting"
        self._save(folder, state)
        try:
            result = self.delegate.submit("summarize", source, f"{key}:{state['level']}:{index}")
        except Exception:
            result = RemoteResult("uncertain")
        if (result.status == "succeeded" and isinstance(result.text, str) and result.text.strip() and
                len(result.text.encode("utf-8")) <= self.settings.max_result_file_bytes):
            state["outputs"].append(result.text)
            state["phase"] = "ready"
        elif result.status == "retry":
            state["phase"] = "ready"  # only a definitive provider rejection is safely retryable
        else:
            state["phase"] = "failed" if result.status == "failed" else "uncertain"
        self._save(folder, state)
        if state["phase"] == "ready" and len(state["inputs"]) == 1 and len(state["outputs"]) == 1:
            return self._step(key, folder, state)
        if state["phase"] == "uncertain":
            return RemoteResult("uncertain", task_id=key, error_code="summary_outcome_unknown", retry_after=300)
        if state["phase"] == "failed":
            return RemoteResult("failed", task_id=key, error_code="summary_part_failed")
        return RemoteResult("waiting", task_id=key, retry_after=result.retry_after if result.status == "retry" else 1)
