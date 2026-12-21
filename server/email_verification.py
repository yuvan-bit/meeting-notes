"""Short-lived, rate-limited email challenges for invitation registration."""
from __future__ import annotations

import hashlib
import hmac
import secrets
import sqlite3
from dataclasses import dataclass
from datetime import timedelta
from typing import Callable

from .config import Settings
from .email_delivery import EmailDeliveryError, send_registration_code
from .db import connect
from .security import hash_token
from .utils import iso, new_id, parse_iso, utcnow

CODE_TTL = timedelta(minutes=10)
EMAIL_COOLDOWN = timedelta(seconds=60)
EMAIL_HOURLY_LIMIT = 5
SOURCE_HOURLY_LIMIT = 20
GLOBAL_ROLLING_DAILY_LIMIT = 150
MAX_CODE_ATTEMPTS = 5
GENERIC_REGISTRATION_MESSAGE = "如果邀请码和邮箱符合注册条件，验证码会发送到该邮箱。"
REGISTRATION_DENIED_MESSAGE = "邀请码、邮箱或验证码无效，或注册条件不满足"

Mailer = Callable[[Settings, str, str], None]


@dataclass(frozen=True)
class RegistrationEmailDelivery:
    """Short-lived data passed to the response background sender."""

    recipient: str
    code: str
    recipient_hash: str
    invite_hash: str
    challenge_hash: str


class EmailVerificationDisabled(RuntimeError):
    pass


def normalize_registration_email(value: str) -> str:
    normalized = value.strip().lower()
    if (len(normalized) < 3 or len(normalized) > 254 or
            normalized.count("@") != 1 or any(ch.isspace() for ch in normalized)):
        raise ValueError("请输入有效邮箱")
    local, domain = normalized.rsplit("@", 1)
    if (not local or len(local) > 64 or not domain or "." not in domain or
            domain.startswith(".") or domain.endswith(".") or
            any(not (ch.isascii() and (ch.isalnum() or ch in ".!#$%&'*+-/=?^_`{|}~")) for ch in local) or
            any(not (ch.isascii() and (ch.isalnum() or ch in ".-")) for ch in domain)):
        raise ValueError("请输入有效邮箱")
    return normalized


def _keyed_hash(settings: Settings, purpose: bytes, value: str) -> str:
    key = settings.pairing_pepper.encode("utf-8")
    return hmac.new(key, purpose + b":" + value.encode("utf-8"), hashlib.sha256).hexdigest()


def email_hash(settings: Settings, email: str) -> str:
    return _keyed_hash(settings, b"registration-email", normalize_registration_email(email))


def code_hash(settings: Settings, email: str, invite_hash: str, code: str) -> str:
    payload = f"{email_hash(settings, email)}:{invite_hash}:{code}"
    return _keyed_hash(settings, b"registration-code", payload)


def request_registration_code(
    conn: sqlite3.Connection,
    settings: Settings,
    *,
    invite_code: str,
    email: str,
    source_ip: str,
) -> RegistrationEmailDelivery | None:
    """Send a one-time code only for an eligible invite, with a generic result.

    The caller always returns the same 202 body whether a message was sent or
    not. Email addresses, client IPs and OTPs are never stored in clear text.
    """
    if not settings.email_verification_enabled:
        raise EmailVerificationDisabled("email_verification_not_configured")
    email = normalize_registration_email(email)
    invite_code = invite_code.strip()
    invite_hash = hash_token(invite_code)
    recipient_hash = email_hash(settings, email)
    source_hash = _keyed_hash(settings, b"registration-source", source_ip or "unknown")
    now = utcnow()
    now_text = iso(now)
    code = f"{secrets.randbelow(1_000_000):06d}"
    challenge_hash = code_hash(settings, email, invite_hash, code)
    cutoff = iso(now - timedelta(hours=24))
    hour_cutoff = iso(now - timedelta(hours=1))
    cooldown_cutoff = iso(now - EMAIL_COOLDOWN)

    conn.execute("BEGIN IMMEDIATE")
    try:
        conn.execute(
            "DELETE FROM registration_email_challenges WHERE expires_at < ? "
            , (now_text,),
        )
        invite = conn.execute(
            "SELECT expires_at, invited_email, used_count, max_uses FROM account_invites "
            "WHERE token_hash=? AND revoked_at IS NULL AND used_count<max_uses",
            (invite_hash,),
        ).fetchone()
        eligible = bool(
            invite is not None
            and parse_iso(invite["expires_at"]) > now
            and (not invite["invited_email"] or invite["invited_email"] == email)
            and not conn.execute(
                "SELECT 1 FROM users WHERE email=? OR username=? LIMIT 1", (email, email)
            ).fetchone()
        )
        if not eligible:
            conn.commit()
            return None

        recipient_count = conn.execute(
            "SELECT COUNT(*) FROM registration_email_send_events "
            "WHERE recipient_hash=? AND created_at>=?",
            (recipient_hash, hour_cutoff),
        ).fetchone()[0]
        source_count = conn.execute(
            "SELECT COUNT(*) FROM registration_email_send_events "
            "WHERE source_hash=? AND created_at>=?",
            (source_hash, hour_cutoff),
        ).fetchone()[0]
        global_count = conn.execute(
            "SELECT COUNT(*) FROM registration_email_send_events WHERE created_at>=?",
            (cutoff,),
        ).fetchone()[0]
        lifetime_count = conn.execute(
            "SELECT COUNT(*) FROM registration_email_send_events"
        ).fetchone()[0]
        recent_recipient = conn.execute(
            "SELECT 1 FROM registration_email_send_events "
            "WHERE recipient_hash=? AND created_at>=? LIMIT 1",
            (recipient_hash, cooldown_cutoff),
        ).fetchone()
        if (recipient_count >= EMAIL_HOURLY_LIMIT or source_count >= SOURCE_HOURLY_LIMIT or
                global_count >= min(settings.email_daily_send_cap, GLOBAL_ROLLING_DAILY_LIMIT) or
                lifetime_count >= settings.email_total_send_cap or
                recent_recipient):
            conn.commit()
            return None

        expires_at = iso(now + CODE_TTL)
        conn.execute(
            "INSERT INTO registration_email_challenges "
            "(email_hash,invite_hash,code_hash,created_at,expires_at,sent_at,status,attempt_count,consumed_at) "
            "VALUES (?,?,?,?,?,NULL,'pending',0,NULL) "
            "ON CONFLICT(email_hash) DO UPDATE SET invite_hash=excluded.invite_hash, "
            "code_hash=excluded.code_hash,created_at=excluded.created_at,expires_at=excluded.expires_at, "
            "sent_at=NULL,status='pending',attempt_count=0,consumed_at=NULL",
            (recipient_hash, invite_hash, challenge_hash, now_text, expires_at),
        )
        conn.execute(
            "INSERT INTO registration_email_send_events(recipient_hash,source_hash,created_at) "
            "VALUES (?,?,?)",
            (recipient_hash, source_hash, now_text),
        )
        conn.commit()
    except Exception:
        conn.rollback()
        raise

    # The API sends its generic 202 response before this task performs SMTP.
    # That keeps valid and invalid invite/email combinations from having an
    # obvious response-time difference. If a process exits during delivery,
    # the challenge remains unusable (status=pending) and can be replaced by
    # a fresh request after the normal cooldown.
    return RegistrationEmailDelivery(
        recipient=email,
        code=code,
        recipient_hash=recipient_hash,
        invite_hash=invite_hash,
        challenge_hash=challenge_hash,
    )


def deliver_registration_code(
    settings: Settings,
    delivery: RegistrationEmailDelivery,
    mailer: Mailer | None = None,
) -> None:
    """Send one queued-in-response OTP and publish its usable state safely."""
    try:
        (mailer or send_registration_code)(settings, delivery.recipient, delivery.code)
    except EmailDeliveryError:
        status = "failed"
    except Exception:
        # Background task errors must not leak SMTP/provider exception details.
        status = "failed"
    else:
        status = "sent"

    conn = connect(settings.db_path)
    try:
        with conn:
            conn.execute(
                "UPDATE registration_email_challenges SET status=?,sent_at=? "
                "WHERE email_hash=? AND invite_hash=? AND code_hash=? AND status='pending'",
                (
                    status,
                    iso() if status == "sent" else None,
                    delivery.recipient_hash,
                    delivery.invite_hash,
                    delivery.challenge_hash,
                ),
            )
    finally:
        conn.close()


def verify_registration_code_in_transaction(
    conn: sqlite3.Connection,
    settings: Settings,
    *,
    email: str,
    invite_hash: str,
    code: str,
) -> bool:
    """Verify a challenge while the caller holds BEGIN IMMEDIATE.

    Wrong values consume one of five attempts. A valid code is consumed by the
    caller only after account and invite updates succeed in the same commit.
    """
    normalized_email = normalize_registration_email(email)
    recipient_hash = email_hash(settings, normalized_email)
    now = utcnow()
    row = conn.execute(
        "SELECT code_hash,expires_at,attempt_count,status,consumed_at "
        "FROM registration_email_challenges WHERE email_hash=? AND invite_hash=?",
        (recipient_hash, invite_hash),
    ).fetchone()
    if (row is None or row["status"] != "sent" or row["consumed_at"] is not None or
            row["attempt_count"] >= MAX_CODE_ATTEMPTS or parse_iso(row["expires_at"]) <= now):
        return False
    expected = code_hash(settings, normalized_email, invite_hash, code)
    if not hmac.compare_digest(row["code_hash"], expected):
        conn.execute(
            "UPDATE registration_email_challenges SET attempt_count=attempt_count+1 "
            "WHERE email_hash=? AND invite_hash=? AND status='sent' AND consumed_at IS NULL "
            "AND attempt_count < ?",
            (recipient_hash, invite_hash, MAX_CODE_ATTEMPTS),
        )
        return False
    return True
