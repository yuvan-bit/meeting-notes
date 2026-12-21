from __future__ import annotations

import sqlite3
import hmac
from typing import Iterator

from fastapi import Depends, HTTPException, Request

from .config import Settings
from .db import connect, validate_user_id
from .security import extract_bearer, hash_token
from .utils import iso, parse_iso, utcnow


def get_settings(request: Request) -> Settings:
    return request.app.state.settings


def get_db(request: Request) -> Iterator[sqlite3.Connection]:
    settings: Settings = request.app.state.settings
    conn = connect(settings.db_path)
    try:
        yield conn
    finally:
        conn.close()


def get_current_device(
    request: Request,
    db: sqlite3.Connection = Depends(get_db),
) -> dict:
    token = extract_bearer(request.headers.get("authorization"))
    if not token:
        raise HTTPException(
            status_code=401,
            detail="缺少认证令牌",
            headers={"WWW-Authenticate": "Bearer"},
        )
    row = db.execute(
        "SELECT d.id, d.name, d.role, d.created_at, d.last_seen_at, d.revoked, d.user_id "
        "FROM devices d JOIN users u ON u.id=d.user_id WHERE d.token_hash=? AND u.disabled=0",
        (hash_token(token),),
    ).fetchone()
    if row is None or row["revoked"]:
        raise HTTPException(
            status_code=401,
            detail="认证令牌无效",
            headers={"WWW-Authenticate": "Bearer"},
        )
    try:
        validate_user_id(row["user_id"])
    except ValueError as exc:
        raise HTTPException(status_code=401, detail="账号身份无效") from exc
    device = dict(row)
    last_seen = device.get("last_seen_at")
    if not last_seen or (utcnow() - parse_iso(last_seen)).total_seconds() > 60:
        with db:
            db.execute(
                "UPDATE devices SET last_seen_at=? WHERE id=?",
                (iso(), device["id"]),
            )
    return device


def require_phone(device: dict = Depends(get_current_device)) -> dict:
    if device["role"] != "phone":
        raise HTTPException(status_code=403, detail="需要手机端权限")
    return device


def require_pc(device: dict = Depends(get_current_device)) -> dict:
    if device["role"] != "pc":
        raise HTTPException(status_code=403, detail="需要电脑端权限")
    return device


def require_device(device: dict = Depends(get_current_device)) -> dict:
    return device


def require_account(
    request: Request, db: sqlite3.Connection = Depends(get_db),
) -> dict:
    token = extract_bearer(request.headers.get("authorization"))
    row = db.execute(
        "SELECT u.id, u.username, u.email, u.display_name, s.id AS session_id, s.expires_at "
        "FROM user_sessions s JOIN users u ON u.id=s.user_id "
        "WHERE s.token_hash=? AND s.revoked=0 AND u.disabled=0",
        (hash_token(token),),
    ).fetchone() if token else None
    if row is None or parse_iso(row["expires_at"]) <= utcnow():
        raise HTTPException(status_code=401, detail="登录会话无效或已过期", headers={"WWW-Authenticate": "Bearer"})
    try:
        validate_user_id(row["id"])
    except ValueError as exc:
        raise HTTPException(status_code=401, detail="账号身份无效", headers={"WWW-Authenticate": "Bearer"}) from exc
    return dict(row)


def require_worker(
    request: Request, settings: Settings = Depends(get_settings),
) -> dict:
    token = extract_bearer(request.headers.get("authorization"))
    if not settings.worker_token or not token or not hmac.compare_digest(
        token.encode("utf-8"), settings.worker_token.encode("utf-8")
    ):
        raise HTTPException(status_code=401, detail="需要独立服务身份", headers={"WWW-Authenticate": "Bearer"})
    return {"id": "server-worker", "role": "worker"}
