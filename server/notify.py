from __future__ import annotations

import threading
import time
from dataclasses import dataclass

LANES = ("notes", "inbox", "todos")

_guard = threading.Lock()


@dataclass
class _Lane:
    condition: threading.Condition
    version: int


_lanes: dict[str, _Lane] = {}


def _lane(name: str) -> _Lane:
    with _guard:
        lane = _lanes.get(name)
        if lane is None:
            lane = _Lane(threading.Condition(), time.time_ns())
            _lanes[name] = lane
        return lane


def current_version(lane: str = "notes") -> int:
    with _lane(lane).condition:
        return _lane(lane).version


def bump(lane: str = "notes") -> int:
    state = _lane(lane)
    with state.condition:
        state.version = max(time.time_ns(), state.version + 1)
        state.condition.notify_all()
        return state.version


def wait_for_change(since: int, timeout: float, lane: str = "notes") -> int:
    state = _lane(lane)
    deadline = time.monotonic() + max(0.0, timeout)
    with state.condition:
        while state.version <= since:
            remaining = deadline - time.monotonic()
            if remaining <= 0:
                break
            state.condition.wait(remaining)
        return state.version
