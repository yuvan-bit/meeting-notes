from __future__ import annotations

import json
import os
import time
from contextlib import contextmanager
from datetime import datetime
from pathlib import Path
from typing import Callable, Iterator

from ..cloud.config import YIELD_FILE
from ..locks import ProcessingBusy, processing_lock

YIELD_MAX_AGE_SECONDS = 600


def request_yield(path: Path = YIELD_FILE, reason: str = "chat") -> Path:
    path.parent.mkdir(parents=True, exist_ok=True)
    payload = {
        "requested_at": datetime.now().astimezone().isoformat(timespec="seconds"),
        "pid": os.getpid(),
        "reason": reason[:100],
    }
    tmp = path.with_suffix(".tmp")
    tmp.write_text(json.dumps(payload, ensure_ascii=False), encoding="utf-8")
    os.replace(tmp, path)
    return path


def clear_yield(path: Path = YIELD_FILE) -> None:
    try:
        path.unlink(missing_ok=True)
    except OSError:
        pass


def yield_requested(
    path: Path = YIELD_FILE, max_age_seconds: int = YIELD_MAX_AGE_SECONDS
) -> bool:
    if not path.is_file():
        return False
    try:
        data = json.loads(path.read_text(encoding="utf-8"))
        requested = datetime.fromisoformat(str(data["requested_at"]))
        age = (datetime.now().astimezone() - requested).total_seconds()
        if age > max_age_seconds:
            clear_yield(path)
            return False
        return True
    except (OSError, ValueError, KeyError, TypeError):
        clear_yield(path)
        return False


@contextmanager
def acquire_chat_lock(
    *,
    timeout_seconds: float,
    poll_seconds: float = 2.0,
    on_wait: Callable[[], None] | None = None,
) -> Iterator[None]:
    deadline = time.monotonic() + max(0.0, timeout_seconds)
    while True:
        try:
            with processing_lock(blocking=False):
                yield
                return
        except ProcessingBusy:
            if time.monotonic() >= deadline:
                raise
            if on_wait is not None:
                on_wait()
            time.sleep(poll_seconds)
