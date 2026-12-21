"""Invitation-only accounts and opaque, revocable sessions."""
from __future__ import annotations

import secrets
import sqlite3
from datetime import timedelta

from .config import Settings
from .account_profile import validate_nickname
from .db import LEGACY_USER_ID, next_user_id, reassign_user_owner, validate_user_id
from .email_verification import (
    REGISTRATION_DENIED_MESSAGE,
    email_hash,
    normalize_registration_email,
    verify_registration_code_in_transaction,
)
from .security import hash_password, hash_token, verify_password
from .utils import iso, new_id, parse_iso, utcnow


def normalize_invited_email(value: str | None) -> str | None:
    if value is None:
        return None
    normalized = value.strip().lower()
    if (
        len(normalized) < 3 or len(normalized) > 254 or any(ch.isspace() for ch in normalized)
        or normalized.count("@") != 1
    ):
        raise ValueError("邀请邮箱格式无效")
    local, domain = normalized.rsplit("@", 1)
    if not local or "." not in domain or domain.startswith(".") or domain.endswith("."):
        raise ValueError("邀请邮箱格式无效")
    return normalized


def issue_invite(
    conn: sqlite3.Connection, *, ttl_seconds: int = 24 * 3600, user_id: str | None = None,
    invited_email: str | None = None,
) -> tuple[str, str]:
    if not 60 <= ttl_seconds <= 7 * 24 * 3600:
        raise ValueError("邀请有效期必须为 60 秒至 7 天")
    if user_id is not None:
        validate_user_id(user_id)
        owner = conn.execute(
            "SELECT id FROM users WHERE id=? AND username IS NULL AND password_hash IS NULL AND disabled=0",
            (user_id,),
        ).fetchone()
        if owner is None:
            raise ValueError("只能为尚未建立登录身份的已有用户生成认领邀请")
    invited_email = normalize_invited_email(invited_email)
    code = "lx_inv_" + secrets.token_urlsafe(24)
    now = utcnow()
    expires = iso(now + timedelta(seconds=ttl_seconds))
    with conn:
        conn.execute(
            "INSERT INTO account_invites(id, token_hash, expires_at, created_at, invited_email, user_id) "
            "VALUES (?,?,?,?,?,?)",
            (new_id("inv"), hash_token(code), expires, iso(now), invited_email, user_id),
        )
    return code, expires


def revoke_invite(conn: sqlite3.Connection, invite_code: str) -> bool:
    """Revoke an unused invitation using the bearer code without storing it."""
    with conn:
        changed = conn.execute(
            "UPDATE account_invites SET revoked_at=? WHERE token_hash=? AND used_at IS NULL "
            "AND revoked_at IS NULL",
            (iso(), hash_token(invite_code.strip())),
        )
    return changed.rowcount == 1


def register_account(
    conn: sqlite3.Connection, settings: Settings, *, invite_code: str, email: str,
    verification_code: str, password: str,
    display_name: str | None = None,
) -> dict:
    email = normalize_registration_email(email)
    username = email
    display_name = validate_nickname(display_name if display_name is not None else email.split("@", 1)[0])
    invite_hash = hash_token(invite_code)
    # Reject invalid/revoked/expired/bound-to-another-email invitations before
    # doing expensive password work. The write transaction below rechecks all
    # conditions before consuming the invitation.
    preview = conn.execute(
        "SELECT expires_at, invited_email FROM account_invites "
        "WHERE token_hash=? AND used_at IS NULL AND revoked_at IS NULL",
        (invite_hash,),
    ).fetchone()
    if preview is None or parse_iso(preview["expires_at"]) <= utcnow():
        raise ValueError(REGISTRATION_DENIED_MESSAGE)
    if preview["invited_email"] and preview["invited_email"] != email:
        raise ValueError(REGISTRATION_DENIED_MESSAGE)
    # Reject a wrong code before spending CPU on password hashing, while
    # persisting the attempt count under a short write lock.
    conn.execute("BEGIN IMMEDIATE")
    try:
        verified = verify_registration_code_in_transaction(
            conn, settings, email=email, invite_hash=invite_hash, code=verification_code,
        )
        if not verified:
            conn.commit()
            raise ValueError(REGISTRATION_DENIED_MESSAGE)
        conn.rollback()
    except ValueError:
        if conn.in_transaction:
            conn.rollback()
        raise
    except Exception:
        conn.rollback()
        raise
    # Slow password work is intentionally outside the short write transaction.
    password_hash = hash_password(password)
    conn.execute("BEGIN IMMEDIATE")
    try:
        verified = verify_registration_code_in_transaction(
            conn, settings, email=email, invite_hash=invite_hash, code=verification_code,
        )
        if not verified:
            conn.commit()
            raise ValueError(REGISTRATION_DENIED_MESSAGE)
        invite = conn.execute(
            "SELECT * FROM account_invites WHERE token_hash=? AND used_at IS NULL "
            "AND revoked_at IS NULL",
            (invite_hash,),
        ).fetchone()
        if invite is None or parse_iso(invite["expires_at"]) <= utcnow():
            raise ValueError(REGISTRATION_DENIED_MESSAGE)
        if conn.execute(
            "SELECT 1 FROM users WHERE email=? OR username=? LIMIT 1", (email, email)
        ).fetchone():
            raise ValueError(REGISTRATION_DENIED_MESSAGE)
        invited_user_id = invite["user_id"]
        if invited_user_id:
            validate_user_id(invited_user_id)
        if invite["invited_email"] and invite["invited_email"] != email:
            raise ValueError(REGISTRATION_DENIED_MESSAGE)
        if invited_user_id == LEGACY_USER_ID:
            # Once claimed, the historical owner is now an ordinary account
            # and must receive a numeric ID. Move its existing data and device
            # ownership with it, then restore an empty sentinel for old
            # single-user compatibility paths.
            user_id = next_user_id(conn)
            reassign_user_owner(conn, LEGACY_USER_ID, user_id)
            conn.execute(
                "INSERT INTO users(id,display_name,created_at,email_verified_at) VALUES (?,?,?,NULL)",
                (LEGACY_USER_ID, "原用户", iso()),
            )
            conn.execute(
                "INSERT INTO user_profiles(user_id,nickname,avatar_id,grade,updated_at) "
                "VALUES (?,?,NULL,NULL,?)",
                (LEGACY_USER_ID, "原用户", iso()),
            )
        elif invited_user_id:
            user_id = invited_user_id
        else:
            user_id = next_user_id(conn)
        now = iso()
        if invite["user_id"]:
            changed = conn.execute(
                "UPDATE users SET username=?, email=?, email_verified_at=?, password_hash=?, display_name=? "
                "WHERE id=? AND username IS NULL AND password_hash IS NULL AND disabled=0",
                (username, email, iso(), password_hash, display_name, user_id),
            )
            if changed.rowcount != 1:
                raise ValueError(REGISTRATION_DENIED_MESSAGE)
        else:
            conn.execute(
                "INSERT INTO users(id, username, email, password_hash, display_name, created_at,email_verified_at) "
                "VALUES (?,?,?,?,?,?,?)",
                (user_id, username, email, password_hash, display_name, now, now),
            )
        conn.execute(
            "INSERT INTO user_profiles(user_id,nickname,avatar_id,grade,updated_at) "
            "VALUES (?,?,NULL,NULL,?) ON CONFLICT(user_id) DO UPDATE SET "
            "nickname=excluded.nickname, updated_at=excluded.updated_at",
            (user_id, display_name, now),
        )
        conn.execute(
            "UPDATE account_invites SET used_at=?, user_id=? WHERE id=? AND used_at IS NULL",
            (now, user_id, invite["id"]),
        )
        consumed = conn.execute(
            "UPDATE registration_email_challenges SET consumed_at=? "
            "WHERE email_hash=? AND invite_hash=? AND status='sent' "
            "AND consumed_at IS NULL AND expires_at>? AND attempt_count<?",
            (now, email_hash(settings, email), invite_hash, now, 5),
        )
        if consumed.rowcount != 1:
            raise ValueError(REGISTRATION_DENIED_MESSAGE)
        conn.commit()
        return {
            "id": user_id, "email": email, "username": username,
            "display_name": display_name,
            "migrated_from_user_id": LEGACY_USER_ID if invited_user_id == LEGACY_USER_ID else None,
        }
    except sqlite3.IntegrityError as exc:
        conn.rollback()
        raise ValueError(REGISTRATION_DENIED_MESSAGE) from exc
    except Exception:
        conn.rollback()
        raise


def authenticate_account(
    conn: sqlite3.Connection, *, email: str | None = None, username: str | None = None,
    password: str,
) -> dict | None:
    if email is not None:
        user = conn.execute("SELECT * FROM users WHERE email=?", (email.strip().lower(),)).fetchone()
    else:
        # Pre-email accounts remain usable. New accounts always have an email
        # and are never resolved through the legacy username field.
        user = conn.execute(
            "SELECT * FROM users WHERE username=? AND email IS NULL", (username or "",)
        ).fetchone()
    valid = verify_password(password, user["password_hash"] if user is not None else None)
    if not valid or user is None or user["disabled"]:
        return None
    try:
        validate_user_id(user["id"])
    except ValueError:
        # Do not mint a session for a malformed owner row.  A startup
        # migration normally repairs historical IDs before this path runs.
        return None
    return {
        "id": user["id"], "email": user["email"], "username": user["username"],
        "display_name": user["display_name"],
    }


def create_session(conn: sqlite3.Connection, settings: Settings, user_id: str) -> tuple[str, str]:
    validate_user_id(user_id)
    token = "lx_usr_" + secrets.token_urlsafe(32)
    now = utcnow()
    expires = iso(now + timedelta(seconds=settings.account_session_seconds))
    with conn:
        conn.execute(
            "INSERT INTO user_sessions(id, user_id, token_hash, created_at, expires_at) VALUES (?,?,?,?,?)",
            (new_id("ses"), user_id, hash_token(token), iso(now), expires),
        )
    return token, expires
