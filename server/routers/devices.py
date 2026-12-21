from __future__ import annotations

import sqlite3

from fastapi import APIRouter, Depends, HTTPException

from ..chat_common import canonical_time, ensure_device_settings
from ..config import Settings
from ..deps import get_db, get_settings, require_phone
from ..schemas import DeviceHealthIn
from ..utils import iso, parse_iso, utcnow

router = APIRouter(tags=["devices"])


@router.post("/devices/health")
def report_health(
    payload: DeviceHealthIn,
    device: dict = Depends(require_phone),
    db: sqlite3.Connection = Depends(get_db),
    settings: Settings = Depends(get_settings),
):
    ensure_device_settings(db, device)
    now = iso()
    try:
        last_capture = (
            canonical_time(payload.last_capture_at) if payload.last_capture_at else None
        )
    except ValueError as exc:
        raise HTTPException(status_code=400, detail="last_capture_at 格式无效") from exc
    with db:
        db.execute(
            "INSERT INTO device_health(device_id, last_seen_at, notification_access, "
            "accessibility_enabled, battery_optimized, tailscale_connected, "
            "pending_uploads, last_capture_at, note, user_id) "
            "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?) "
            "ON CONFLICT(device_id) DO UPDATE SET last_seen_at=excluded.last_seen_at, "
            "notification_access=excluded.notification_access, "
            "accessibility_enabled=excluded.accessibility_enabled, "
            "battery_optimized=excluded.battery_optimized, "
            "tailscale_connected=excluded.tailscale_connected, "
            "pending_uploads=excluded.pending_uploads, "
            "last_capture_at=COALESCE(excluded.last_capture_at, device_health.last_capture_at), "
            "note=excluded.note",
            (
                device["id"],
                now,
                _int_or_none(payload.notification_access),
                _int_or_none(payload.accessibility_enabled),
                _int_or_none(payload.battery_optimized),
                _int_or_none(payload.tailscale_connected),
                payload.pending_uploads,
                last_capture,
                payload.note,
                device["user_id"],
            ),
        )
    return {"ok": True, "server_time": now}


def _int_or_none(value: bool | None) -> int | None:
    return None if value is None else int(bool(value))


def _online(device: dict, seen: str | None, now) -> tuple[bool, int | None]:
    if not seen:
        return False, None
    age = int((now - parse_iso(seen)).total_seconds())
    threshold = 180 if device["role"] == "pc" else 20 * 60
    return age <= threshold, max(age, 0)


@router.get("/devices/health")
def list_health(
    device: dict = Depends(require_phone),
    db: sqlite3.Connection = Depends(get_db),
    settings: Settings = Depends(get_settings),
):
    now = utcnow()
    rows = db.execute(
        "SELECT d.id, d.name, d.role, d.created_at, d.last_seen_at AS device_seen, "
        "s.kind, s.digest_enabled, s.capture_enabled, "
        "h.last_seen_at AS health_seen, h.notification_access, h.accessibility_enabled, "
        "h.battery_optimized, h.tailscale_connected, h.pending_uploads, "
        "h.last_capture_at, h.pc_online, h.ollama_ok, h.model, h.queue_depth, h.note "
        "FROM devices d "
        "LEFT JOIN device_settings s ON s.device_id=d.id "
        "LEFT JOIN device_health h ON h.device_id=d.id "
        "WHERE d.revoked=0 AND d.user_id=? ORDER BY d.role DESC, d.created_at",
        (device["user_id"],),
    ).fetchall()
    items = []
    for row in rows:
        seen = row["health_seen"] or row["device_seen"]
        online, age = _online(dict(row), seen, now)
        if row["role"] == "pc":
            online = bool(row["pc_online"]) and online
        items.append(
            {
                "device_id": row["id"],
                "name": row["name"],
                "role": row["role"],
                "kind": row["kind"] or ("pc" if row["role"] == "pc" else "main"),
                "digest_enabled": (
                    bool(row["digest_enabled"]) if row["digest_enabled"] is not None else True
                ),
                "capture_enabled": (
                    bool(row["capture_enabled"]) if row["capture_enabled"] is not None else True
                ),
                "last_seen_at": seen,
                "age_seconds": age,
                "online": online,
                "health": {
                    "notification_access": _bool_or_none(row["notification_access"]),
                    "accessibility_enabled": _bool_or_none(row["accessibility_enabled"]),
                    "battery_optimized": _bool_or_none(row["battery_optimized"]),
                    "tailscale_connected": _bool_or_none(row["tailscale_connected"]),
                    "pending_uploads": row["pending_uploads"] or 0,
                    "last_capture_at": row["last_capture_at"],
                    "pc_online": _bool_or_none(row["pc_online"]),
                    "ollama_ok": _bool_or_none(row["ollama_ok"]),
                    "model": row["model"],
                    "queue_depth": row["queue_depth"],
                    "note": row["note"],
                },
            }
        )
    return {"items": items, "server_time": iso(now)}


def _bool_or_none(value) -> bool | None:
    return None if value is None else bool(value)
