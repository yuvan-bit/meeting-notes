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


MAX_INVITE_USES = 20
MAX_INVITE_BATCH = 50
USER_INVITE_ACTIVE_LIMIT = 3
USER_INVITE_DAILY_LIMIT = 5
USER_INVITE_TTL_SECONDS = 7 * 24 * 3600


class InviteQuotaExceeded(ValueError):
    """Raised when an account has used up its self-service invite allowance."""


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


def normalize_invite_note(value: str | None) -> str | None:
    if value is None:
        return None
    note = " ".join(value.split())
    if len(note) > 80 or any(ord(ch) < 32 for ch in note):
        raise ValueError("邀请备注最多 80 个字符")
    return note or None


def invite_status(row: sqlite3.Row | dict, now=None) -> str:
    """Derive a public status without ever exposing the bearer code or its hash."""
    revoked_at = row["revoked_at"]
    if revoked_at is not None:
        return "revoked"
    if int(row["used_count"]) >= int(row["max_uses"]):
        return "used"
    if parse_iso(row["expires_at"]) <= (now or utcnow()):
        return "expired"
    return "active"


def _insert_invite_row(
    conn: sqlite3.Connection,
    *,
    ttl_seconds: int,
    user_id: str | None,
    invited_email: str | None,
    max_uses: int,
    creator_user_id: str | None,
    note: str | None,
) -> tuple[str, str, str, str]:
    if isinstance(max_uses, bool) or not isinstance(max_uses, int) or not 1 <= max_uses <= MAX_INVITE_USES:
        raise ValueError(f"邀请码可用次数必须为 1 至 {MAX_INVITE_USES}")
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
        if max_uses != 1:
            raise ValueError("认领已有用户的邀请码只能使用一次")
    invited_email = normalize_invited_email(invited_email)
    if invited_email is not None and max_uses != 1:
        raise ValueError("绑定邮箱的邀请码只能使用一次")
    if creator_user_id is not None:
        validate_user_id(creator_user_id)
        creator = conn.execute(
            "SELECT id FROM users WHERE id=? AND disabled=0", (creator_user_id,)
        ).fetchone()
        if creator is None:
            raise ValueError("创建邀请码的账号不存在")
    note = normalize_invite_note(note)
    invite_id = new_id("inv")
    code = "lx_inv_" + secrets.token_urlsafe(24)
    now = utcnow()
    expires = iso(now + timedelta(seconds=ttl_seconds))
    conn.execute(
        "INSERT INTO account_invites(id, token_hash, expires_at, created_at, invited_email, "
        "user_id, max_uses, used_count, note, creator_user_id) VALUES (?,?,?,?,?,?,?,0,?,?)",
        (invite_id, hash_token(code), expires, iso(now), invited_email, user_id,
         max_uses, note, creator_user_id),
    )
    return invite_id, code, iso(now), expires


def issue_invite(
    conn: sqlite3.Connection, *, ttl_seconds: int = 24 * 3600, user_id: str | None = None,
    invited_email: str | None = None, max_uses: int = 1,
    creator_user_id: str | None = None, note: str | None = None,
) -> tuple[str, str]:
    with conn:
        _invite_id, code, _created_at, expires = _insert_invite_row(
            conn, ttl_seconds=ttl_seconds, user_id=user_id, invited_email=invited_email,
            max_uses=max_uses, creator_user_id=creator_user_id, note=note,
        )
    return code, expires


def issue_invites(
    conn: sqlite3.Connection, *, count: int = 1, ttl_seconds: int = 24 * 3600,
    user_id: str | None = None, invited_email: str | None = None, max_uses: int = 1,
    creator_user_id: str | None = None, note: str | None = None,
) -> list[tuple[str, str]]:
    """Issue an admin batch atomically; no raw code is shown if any row fails."""
    if isinstance(count, bool) or not isinstance(count, int) or not 1 <= count <= MAX_INVITE_BATCH:
        raise ValueError(f"批量数量必须为 1 至 {MAX_INVITE_BATCH}")
    if (invited_email or user_id) and (count != 1 or max_uses != 1):
        raise ValueError("绑定邮箱或认领用户的邀请只能生成 1 个且只能使用 1 次")
    conn.execute("BEGIN IMMEDIATE")
    issued: list[tuple[str, str]] = []
    try:
        for _ in range(count):
            _id, code, _created_at, expires = _insert_invite_row(
                conn, ttl_seconds=ttl_seconds, user_id=user_id, invited_email=invited_email,
                max_uses=max_uses, creator_user_id=creator_user_id, note=note,
            )
            issued.append((code, expires))
        conn.commit()
    except Exception:
        conn.rollback()
        raise
    return issued


def _invite_public(row: sqlite3.Row, now=None) -> dict:
    return {
        "id": row["id"],
        "created_at": row["created_at"],
        "expires_at": row["expires_at"],
        "revoked_at": row["revoked_at"],
        "used_at": row["used_at"],
        "max_uses": int(row["max_uses"]),
        "used_count": int(row["used_count"]),
        "status": invite_status(row, now),
    }


def creator_invite_summary(conn: sqlite3.Connection, creator_user_id: str) -> dict:
    validate_user_id(creator_user_id)
    now = utcnow()
    now_text = iso(now)
    cutoff = iso(now - timedelta(hours=24))
    active = conn.execute(
        "SELECT COUNT(*) FROM account_invites WHERE creator_user_id=? AND revoked_at IS NULL "
        "AND used_count<max_uses AND expires_at>?",
        (creator_user_id, now_text),
    ).fetchone()[0]
    daily = conn.execute(
        "SELECT COUNT(*) FROM account_invites WHERE creator_user_id=? AND created_at>=?",
        (creator_user_id, cutoff),
    ).fetchone()[0]
    return {
        "active": int(active),
        "daily": int(daily),
        "active_limit": USER_INVITE_ACTIVE_LIMIT,
        "daily_limit": USER_INVITE_DAILY_LIMIT,
        "remaining_active": max(0, USER_INVITE_ACTIVE_LIMIT - int(active)),
        "remaining_daily": max(0, USER_INVITE_DAILY_LIMIT - int(daily)),
    }


def list_creator_invites(conn: sqlite3.Connection, creator_user_id: str) -> list[dict]:
    validate_user_id(creator_user_id)
    now = utcnow()
    rows = conn.execute(
        "SELECT id, created_at, expires_at, revoked_at, used_at, max_uses, used_count "
        "FROM account_invites WHERE creator_user_id=? ORDER BY created_at DESC, id DESC LIMIT 50",
        (creator_user_id,),
    ).fetchall()
    return [_invite_public(row, now) for row in rows]


def list_all_invites(conn: sqlite3.Connection, limit: int = 50) -> list[dict]:
    """Operator view: metadata only, never the raw code, hash or bound email."""
    limit = max(1, min(int(limit), 200))
    now = utcnow()
    rows = conn.execute(
        "SELECT id, created_at, expires_at, revoked_at, used_at, max_uses, used_count, "
        "note, creator_user_id, invited_email, user_id FROM account_invites "
        "ORDER BY created_at DESC, id DESC LIMIT ?",
        (limit,),
    ).fetchall()
    result = []
    for row in rows:
        item = _invite_public(row, now)
        item.update({
            "note": row["note"],
            "creator_user_id": row["creator_user_id"],
            "email_bound": bool(row["invited_email"]),
            "claim_user_id": row["user_id"] if row["used_count"] == 0 else None,
        })
        result.append(item)
    return result


def create_user_invite(conn: sqlite3.Connection, creator_user_id: str) -> dict:
    """Issue one single-use seven-day invite within the account's allowance."""
    validate_user_id(creator_user_id)
    now = utcnow()
    now_text = iso(now)
    cutoff = iso(now - timedelta(hours=24))
    conn.execute("BEGIN IMMEDIATE")
    try:
        user = conn.execute(
            "SELECT id FROM users WHERE id=? AND disabled=0", (creator_user_id,)
        ).fetchone()
        if user is None:
            raise ValueError("账号不存在或已停用")
        active = conn.execute(
            "SELECT COUNT(*) FROM account_invites WHERE creator_user_id=? AND revoked_at IS NULL "
            "AND used_count<max_uses AND expires_at>?",
            (creator_user_id, now_text),
        ).fetchone()[0]
        daily = conn.execute(
            "SELECT COUNT(*) FROM account_invites WHERE creator_user_id=? AND created_at>=?",
            (creator_user_id, cutoff),
        ).fetchone()[0]
        if daily >= USER_INVITE_DAILY_LIMIT:
            raise InviteQuotaExceeded("今日邀请码额度已用完，请明天再试")
        if active >= USER_INVITE_ACTIVE_LIMIT:
            raise InviteQuotaExceeded("已有可用邀请码，请使用或撤销后再生成")
        invite_id, code, created_at, expires = _insert_invite_row(
            conn, ttl_seconds=USER_INVITE_TTL_SECONDS, user_id=None, invited_email=None,
            max_uses=1, creator_user_id=creator_user_id, note=None,
        )
        conn.commit()
    except Exception:
        conn.rollback()
        raise
    return {
        "id": invite_id,
        "code": code,
        "created_at": created_at,
        "expires_at": expires,
        "revoked_at": None,
        "used_at": None,
        "max_uses": 1,
        "used_count": 0,
        "status": "active",
    }


def revoke_invite(conn: sqlite3.Connection, invite_code: str) -> bool:
    """Revoke an invite that still has unused capacity using its bearer code."""
    with conn:
        changed = conn.execute(
            "UPDATE account_invites SET revoked_at=? WHERE token_hash=? "
            "AND revoked_at IS NULL AND used_count<max_uses",
            (iso(), hash_token(invite_code.strip())),
        )
    return changed.rowcount == 1


def revoke_invite_for_creator(conn: sqlite3.Connection, creator_user_id: str, invite_id: str) -> bool:
    validate_user_id(creator_user_id)
    if not isinstance(invite_id, str) or len(invite_id) > 80:
        return False
    with conn:
        changed = conn.execute(
            "UPDATE account_invites SET revoked_at=? WHERE id=? AND creator_user_id=? "
            "AND revoked_at IS NULL AND used_count<max_uses",
            (iso(), invite_id, creator_user_id),
        )
    return changed.rowcount == 1


def revoke_invite_by_id(conn: sqlite3.Connection, invite_id: str) -> bool:
    with conn:
        changed = conn.execute(
            "UPDATE account_invites SET revoked_at=? WHERE id=? "
            "AND revoked_at IS NULL AND used_count<max_uses",
            (iso(), invite_id),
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
        "SELECT expires_at, invited_email, used_count, max_uses FROM account_invites "
        "WHERE token_hash=? AND revoked_at IS NULL AND used_count<max_uses",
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
            "SELECT * FROM account_invites WHERE token_hash=? "
            "AND revoked_at IS NULL AND used_count<max_uses",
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
        consumed_invite = conn.execute(
            "UPDATE account_invites SET used_count=used_count+1, used_at=?, "
            "user_id=CASE WHEN max_uses=1 THEN ? ELSE user_id END "
            "WHERE id=? AND revoked_at IS NULL AND used_count<max_uses",
            (now, user_id, invite["id"]),
        )
        if consumed_invite.rowcount != 1:
            raise ValueError(REGISTRATION_DENIED_MESSAGE)
        conn.execute(
            "INSERT INTO account_invite_uses(id, invite_id, user_id, email_hash, used_at) "
            "VALUES (?,?,?,?,?)",
            (new_id("use"), invite["id"], user_id, email_hash(settings, email), now),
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
