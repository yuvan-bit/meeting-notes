"""Observed recording intervals; wall-clock timestamps are never inferred."""
from __future__ import annotations

import json
import sqlite3
from datetime import datetime, timezone
from pathlib import Path
from typing import Literal
from zoneinfo import ZoneInfo, ZoneInfoNotFoundError

from fastapi import HTTPException
from pydantic import BaseModel, ConfigDict, Field, StrictBool, StrictInt, ValidationError, model_validator

from .db import connect


def _instant(value: str) -> datetime:
    parsed = datetime.fromisoformat(value.replace("Z", "+00:00"))
    if parsed.tzinfo is None or parsed.utcoffset().total_seconds() != 0:
        raise ValueError("timestamp must have an explicit UTC offset")
    return parsed.astimezone(timezone.utc)


class Segment(BaseModel):
    model_config = ConfigDict(extra="forbid")
    started_at: str = Field(max_length=40)
    ended_at: str | None = Field(default=None, max_length=40)
    audio_start_ms: StrictInt = Field(ge=0)
    audio_end_ms: StrictInt | None = Field(default=None, ge=0)


class ClockAnchor(BaseModel):
    model_config = ConfigDict(extra="forbid")
    receipt: str = Field(min_length=10, max_length=4096)
    boot_id: str | None = Field(default=None, pattern=r"^[A-Za-z0-9._:-]{1,100}$")
    received_elapsed_ms: StrictInt = Field(ge=0, le=9007199254740991)
    recording_started_elapsed_ms: StrictInt = Field(ge=0, le=9007199254740991)
    recording_ended_elapsed_ms: StrictInt | None = Field(default=None, ge=0, le=9007199254740991)


class Timeline(BaseModel):
    model_config = ConfigDict(extra="forbid")
    version: Literal[1]
    started_at: str = Field(max_length=40)
    ended_at: str | None = Field(default=None, max_length=40)
    device_started_at_ms: StrictInt = Field(ge=0)
    device_ended_at_ms: StrictInt | None = Field(default=None, ge=0)
    timezone: str = Field(min_length=1, max_length=100)
    clock_status: Literal["device_unverified", "device_clock_changed"]
    interrupted: StrictBool
    segments: list[Segment] = Field(min_length=1, max_length=5000)
    clock_anchor: ClockAnchor | None = None

    @model_validator(mode="after")
    def validate_intervals(self):
        try:
            ZoneInfo(self.timezone)
        except (ValueError, ZoneInfoNotFoundError) as exc:
            raise ValueError("unknown IANA timezone") from exc
        started = _instant(self.started_at)
        if abs(started.timestamp()*1000 - self.device_started_at_ms) > 1:
            raise ValueError("start timestamp differs from device observation")
        if (self.ended_at is None) != (self.device_ended_at_ms is None):
            raise ValueError("end observations must be present together")
        ended = _instant(self.ended_at) if self.ended_at else None
        if ended and abs(ended.timestamp()*1000 - self.device_ended_at_ms) > 1:
            raise ValueError("end timestamp differs from device observation")
        if not self.interrupted and ended is None:
            raise ValueError("complete recordings require an observed end")
        last_audio = 0
        last_wall = started
        for index, segment in enumerate(self.segments):
            begin = _instant(segment.started_at)
            finish = _instant(segment.ended_at) if segment.ended_at else None
            if (finish is None) != (segment.audio_end_ms is None):
                raise ValueError("segment end observations must be present together")
            if segment.audio_start_ms != last_audio:
                raise ValueError("audio offsets must be contiguous")
            if finish is None:
                if not self.interrupted or index != len(self.segments)-1 or ended is not None:
                    raise ValueError("only an interrupted final segment may have an unknown end")
            else:
                if segment.audio_end_ms < segment.audio_start_ms:
                    raise ValueError("audio offsets cannot move backwards")
                last_audio = segment.audio_end_ms
            if self.clock_status != "device_clock_changed":
                if begin < last_wall or (finish and finish < begin):
                    raise ValueError("wall clock moved backwards without a clock-change marker")
                if ended and (begin > ended or (finish and finish > ended)):
                    raise ValueError("segment extends beyond observed recording end")
            last_wall = finish or begin
        return self


def init_timeline(path: str | Path) -> None:
    db = connect(path)
    try:
        with db:
            db.execute("""CREATE TABLE IF NOT EXISTS recording_timelines (
                recording_id TEXT PRIMARY KEY REFERENCES recordings(id) ON DELETE CASCADE,
                user_id TEXT NOT NULL, payload_json TEXT NOT NULL)""")
            db.execute("CREATE INDEX IF NOT EXISTS idx_recording_timelines_user ON recording_timelines(user_id)")
    finally:
        db.close()


def save_timeline(db: sqlite3.Connection, recording_id: str, user_id: str, payload: dict | None,
                  *, existing_recording: bool = False) -> None:
    encoded = None
    if payload is not None:
        try:
            parsed = Timeline.model_validate(payload)
            normalized = parsed.model_dump()
            if normalized["clock_anchor"] is None:
                del normalized["clock_anchor"]
            encoded = json.dumps(normalized, sort_keys=True, separators=(",", ":"))
        except (ValidationError, ValueError, OverflowError) as exc:
            raise HTTPException(status_code=422, detail="录音时间轨迹无效，请核对实际区间与时区") from exc
    row = db.execute("SELECT * FROM recording_timelines WHERE recording_id=? AND user_id=?",
                     (recording_id, user_id)).fetchone()
    if existing_recording or row:
        if (row["payload_json"] if row else None) != encoded:
            raise HTTPException(status_code=409, detail="重复上传的录音时间轨迹不同，未覆盖")
        return
    if encoded is not None:
        db.execute("INSERT INTO recording_timelines(recording_id,user_id,payload_json) VALUES (?,?,?)",
                   (recording_id, user_id, encoded))
