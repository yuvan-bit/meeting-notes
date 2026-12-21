"""Capture-time UTC estimates backed by an owner/device-bound signed receipt.

The bound is an operational policy (NTP synchronized + 2 s base error), not a
claim of metrological UTC. No post-capture probe can correct older recordings.
"""
from __future__ import annotations

import base64
import hashlib
import hmac
import json
import os
import subprocess
import time
from datetime import datetime, timezone, timedelta
from functools import lru_cache
from typing import Literal

from fastapi import APIRouter, Depends, HTTPException
from pydantic import BaseModel, ConfigDict, Field, StrictInt
from .config import Settings
from .deps import get_settings, require_phone

router = APIRouter(tags=["recording-clock"])
MAX_AGE_MS = 6 * 3600000


@lru_cache(maxsize=2)
def _ntp_window(bucket: int) -> bool:
    if os.name == "nt":
        return False
    try:
        result = subprocess.run(["timedatectl", "show", "-p", "NTPSynchronized", "--value"],
                                capture_output=True, text=True, timeout=2, check=True)
        return result.stdout.strip() == "yes"
    except (OSError, subprocess.SubprocessError):
        return False


def synchronized_clock() -> bool:
    return _ntp_window(int(time.monotonic() // 60))


class ClockProbe(BaseModel):
    model_config = ConfigDict(extra="forbid")
    wall_ms: StrictInt = Field(gt=0, lt=253402300800000)
    elapsed_ms: StrictInt = Field(ge=0, le=9007199254740991)
    boot_id: str = Field(pattern=r"^[A-Za-z0-9._:-]{1,100}$")


def _encode(value: bytes) -> str:
    return base64.urlsafe_b64encode(value).decode().rstrip("=")


def issue_receipt(settings, device, probe: ClockProbe, *, now_ms=None) -> str:
    payload = {"v": 1, "owner": device["user_id"], "device": device["id"],
               "wall": probe.wall_ms, "elapsed": probe.elapsed_ms, "boot": probe.boot_id,
               "server": now_ms if now_ms is not None else int(time.time()*1000), "error": 2000}
    encoded = _encode(json.dumps(payload, sort_keys=True, separators=(",", ":")).encode())
    signature = _encode(hmac.new(settings.pairing_pepper.encode(), encoded.encode(), hashlib.sha256).digest())
    return encoded + "." + signature


@router.post("/recording-clock")
def probe_clock(payload: ClockProbe, device=Depends(require_phone), settings: Settings=Depends(get_settings)):
    if not synchronized_clock() or not settings.pairing_pepper:
        raise HTTPException(503, "当前授时状态尚未确认，录音仍可保存并手工归类")
    return {"receipt": issue_receipt(settings, device, payload), "policy": "ntp-synchronized-2s-v1",
            "max_age_ms": MAX_AGE_MS}


def corrected_segments(settings, recording, timeline: dict):
    """Return corrected intervals and error, or a fixed reason; never use upload time."""
    from .timeline import Timeline
    if not settings.pairing_pepper:
        return None, "time_unverified"
    try:
        timeline = Timeline.model_validate(timeline).model_dump()
    except (ValueError, TypeError, OverflowError):
        return None, "invalid_time_receipt"
    anchor = timeline.get("clock_anchor")
    if not anchor or timeline.get("clock_status") != "device_unverified" or timeline.get("interrupted"):
        return None, "time_unverified"
    try:
        encoded, signature = anchor["receipt"].split(".")
        expected = _encode(hmac.new(settings.pairing_pepper.encode(), encoded.encode(), hashlib.sha256).digest())
        if not hmac.compare_digest(signature, expected):
            return None, "invalid_time_receipt"
        receipt = json.loads(base64.urlsafe_b64decode(encoded + "=" * (-len(encoded) % 4)))
        if not isinstance(receipt, dict) or not all(type(receipt.get(key)) is int for key in ("v", "wall", "elapsed", "server", "error")):
            return None, "invalid_time_receipt"
        if receipt["v"] != 1 or receipt["owner"] != recording["user_id"] or receipt["device"] != recording["device_id"]:
            return None, "time_receipt_owner_mismatch"
        if anchor.get("boot_id") != receipt.get("boot"):
            return None, "time_receipt_boot_mismatch"
        received = anchor["received_elapsed_ms"]
        started, ended = anchor["recording_started_elapsed_ms"], anchor["recording_ended_elapsed_ms"]
        rtt = received - receipt["elapsed"]
        age, duration = started - received, ended - started
        if not 0 <= rtt <= 3000 or not 0 <= age <= MAX_AGE_MS or not 0 < duration <= MAX_AGE_MS:
            return None, "time_receipt_expired"
        wall_start = timeline["device_started_at_ms"]
        wall_end = timeline["device_ended_at_ms"]
        if abs(wall_start - receipt["wall"] - (started - receipt["elapsed"])) > 2000 or abs(wall_end-wall_start-duration) > 2000:
            return None, "device_clock_changed"
        center = receipt["server"] + started - (receipt["elapsed"] + received)/2
        error = receipt["error"] + rtt/2 + (age+duration)/1000 + 2000
        intervals = []
        for segment in timeline["segments"]:
            begin = datetime.fromisoformat(segment["started_at"].replace("Z", "+00:00"))
            finish = datetime.fromisoformat(segment["ended_at"].replace("Z", "+00:00"))
            if abs((finish-begin).total_seconds()*1000 - (segment["audio_end_ms"]-segment["audio_start_ms"])) > 2000:
                return None, "segment_clock_changed"
            offset = center - wall_start
            intervals.append((begin + timedelta(milliseconds=offset), finish + timedelta(milliseconds=offset)))
        return (intervals, error), "ntp_bound"
    except (KeyError, ValueError, TypeError, OverflowError):
        return None, "invalid_time_receipt"
