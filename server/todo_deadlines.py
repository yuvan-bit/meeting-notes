"""Stable interpretation of calendar deadlines, independent of the viewing device."""
from __future__ import annotations

from datetime import date, datetime, time, timedelta, timezone
from zoneinfo import ZoneInfo, available_timezones

from .utils import parse_iso


def validate_due_timezone(value: str) -> str:
    if value not in available_timezones() or value in {"localtime", "posixrules"}:
        raise ValueError("due_timezone 必须是明确的 IANA 时区")
    return value


def date_deadline_end(day: str, source_timezone: str | None) -> datetime | None:
    # Legacy rows have no source zone. Do not guess one from the server.
    if source_timezone is None:
        return None
    zone = ZoneInfo(validate_due_timezone(source_timezone))
    following = date.fromisoformat(day) + timedelta(days=1)
    # fold=0 selects the first midnight in an overlap and the pre-gap offset
    # in a gap, matching java.time.LocalDate.atStartOfDay used by Android.
    return datetime.combine(following, time.min, zone).astimezone(timezone.utc)


def prominence_elapsed(row, now: datetime) -> bool:
    if not row["prominence_started_at"] or row["prominence_cancelled_at"]:
        return False
    try:
        end = (parse_iso(row["due_at"]) if row["due_at"] else
               date_deadline_end(row["due_date"], row["due_timezone"]) if row["due_date"] else
               parse_iso(row["prominence_started_at"]) + timedelta(hours=24))
        return end is not None and now >= end
    except (TypeError, ValueError, KeyError):
        return False
