from __future__ import annotations

from server.accounts import issue_invite, register_account
from server.db import connect
from server.email_verification import email_hash
from server.security import hash_token
from server.utils import iso, utcnow

from .conftest import request_registration_code


PASSWORD = "synthetic-email-verification-password"


def make_invite(settings, email: str | None = None) -> str:
    conn = connect(settings.db_path)
    try:
        invite, _ = issue_invite(conn, invited_email=email)
        return invite
    finally:
        conn.close()


def test_code_request_has_one_generic_response_for_ineligible_combinations(client, settings):
    from .test_accounts import register_user

    register_user(client, settings, "registered")
    existing_email_invite = make_invite(settings)
    bound_invite = make_invite(settings, "bound@example.test")
    baseline_mail_count = len(client.app.state.registration_test_mailbox)

    responses = [
        client.post("/api/v1/accounts/registration-codes", json={
            "invite_code": "not-a-real-invitation-code", "email": "unknown@example.test",
        }),
        client.post("/api/v1/accounts/registration-codes", json={
            "invite_code": bound_invite, "email": "wrong@example.test",
        }),
        client.post("/api/v1/accounts/registration-codes", json={
            "invite_code": existing_email_invite, "email": "registered@example.test",
        }),
    ]

    assert all(response.status_code == 202 for response in responses)
    assert all(response.json() == responses[0].json() for response in responses)
    assert len(client.app.state.registration_test_mailbox) == baseline_mail_count


def test_sent_code_is_hashed_limited_to_five_attempts_and_consumed_once(client, settings):
    email = "otp@example.test"
    invite = make_invite(settings, email)
    code = request_registration_code(client, invite, email)
    assert len(code) == 6 and code.isascii() and code.isdigit()

    conn = connect(settings.db_path)
    try:
        row = conn.execute(
            "SELECT * FROM registration_email_challenges WHERE email_hash=?",
            (email_hash(settings, email),),
        ).fetchone()
        assert row["status"] == "sent"
        assert row["code_hash"] != code
        assert code not in str(dict(row))
        assert email not in str(dict(row))
    finally:
        conn.close()

    wrong_code = "000000" if code != "000000" else "999999"
    payload = {
        "invite_code": invite,
        "email": email,
        "verification_code": wrong_code,
        "password": PASSWORD,
        "display_name": "OTP 用户",
    }
    for _ in range(5):
        assert client.post("/api/v1/accounts/register", json=payload).status_code == 400

    payload["verification_code"] = code
    assert client.post("/api/v1/accounts/register", json=payload).status_code == 400
    conn = connect(settings.db_path)
    try:
        challenge = conn.execute(
            "SELECT attempt_count,consumed_at FROM registration_email_challenges WHERE email_hash=?",
            (email_hash(settings, email),),
        ).fetchone()
        invitation = conn.execute(
            "SELECT used_at FROM account_invites WHERE token_hash=?", (hash_token(invite),)
        ).fetchone()
        assert challenge["attempt_count"] == 5 and challenge["consumed_at"] is None
        assert invitation["used_at"] is None
    finally:
        conn.close()


def test_successful_registration_consumes_code_and_expired_challenges_are_cleaned(client, settings):
    email = "one-use@example.test"
    invite = make_invite(settings, email)
    code = request_registration_code(client, invite, email)
    payload = {
        "invite_code": invite,
        "email": email,
        "verification_code": code,
        "password": PASSWORD,
        "display_name": "一次性验证码",
    }
    response = client.post("/api/v1/accounts/register", json=payload)
    assert response.status_code == 201, response.text
    assert response.json()["user"]["id"].isdigit()
    assert client.post("/api/v1/accounts/register", json=payload).status_code == 400

    expired_email = "expired-otp@example.test"
    expired_invite = make_invite(settings, expired_email)
    request_registration_code(client, expired_invite, expired_email)
    conn = connect(settings.db_path)
    try:
        with conn:
            conn.execute(
                "UPDATE registration_email_challenges SET expires_at=? WHERE email_hash=?",
                (iso(utcnow()), email_hash(settings, expired_email)),
            )
    finally:
        conn.close()

    replacement_email = "replacement@example.test"
    replacement_invite = make_invite(settings, replacement_email)
    request_registration_code(client, replacement_invite, replacement_email)
    conn = connect(settings.db_path)
    try:
        assert conn.execute(
            "SELECT 1 FROM registration_email_challenges WHERE email_hash=?",
            (email_hash(settings, expired_email),),
        ).fetchone() is None
    finally:
        conn.close()


def test_failed_delivery_returns_generic_response_and_never_enables_code(client, settings):
    email = "delivery-failure@example.test"
    invite = make_invite(settings, email)

    def failing_mailer(_settings, _recipient, _code):
        raise RuntimeError("synthetic-provider-secret")

    client.app.state.registration_mailer = failing_mailer
    response = client.post("/api/v1/accounts/registration-codes", json={
        "invite_code": invite, "email": email,
    })
    assert response.status_code == 202
    assert "synthetic-provider-secret" not in response.text
    conn = connect(settings.db_path)
    try:
        row = conn.execute(
            "SELECT status FROM registration_email_challenges WHERE email_hash=?",
            (email_hash(settings, email),),
        ).fetchone()
        assert row["status"] == "failed"
    finally:
        conn.close()


def test_resend_cooldown_keeps_the_generic_response_without_sending_again(client, settings):
    email = "cooldown@example.test"
    invite = make_invite(settings, email)
    first = client.post("/api/v1/accounts/registration-codes", json={
        "invite_code": invite, "email": email,
    })
    count_after_first = len(client.app.state.registration_test_mailbox)
    second = client.post("/api/v1/accounts/registration-codes", json={
        "invite_code": invite, "email": email,
    })
    assert first.status_code == second.status_code == 202
    assert first.json() == second.json()
    assert count_after_first == 1
    assert len(client.app.state.registration_test_mailbox) == count_after_first
