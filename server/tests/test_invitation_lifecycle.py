from __future__ import annotations

from server.accounts import issue_invite, revoke_invite
from server.db import connect

from .conftest import auth, request_registration_code


PASSWORD = "commercial-grade-password-2026"


def test_bound_invite_requires_matching_email_and_remains_retryable(client, settings):
    conn = connect(settings.db_path)
    try:
        invite, _ = issue_invite(conn, invited_email="Alice@Example.Test")
        row = conn.execute(
            "SELECT token_hash, invited_email, used_at, revoked_at FROM account_invites"
        ).fetchone()
        assert invite not in row["token_hash"]
        assert row["invited_email"] == "alice@example.test"
        assert row["used_at"] is None and row["revoked_at"] is None
    finally:
        conn.close()

    mismatch = client.post("/api/v1/accounts/register", json={
        "invite_code": invite, "email": "wrong@example.test", "verification_code": "000000",
        "password": PASSWORD,
        "display_name": "Alice",
    })
    assert mismatch.status_code == 400
    assert "邮箱" in mismatch.json()["detail"]
    conn = connect(settings.db_path)
    try:
        assert conn.execute("SELECT used_at FROM account_invites").fetchone()[0] is None
    finally:
        conn.close()

    accepted_email = "ALICE@example.test"
    accepted = client.post("/api/v1/accounts/register", json={
        "invite_code": invite, "email": accepted_email,
        "verification_code": request_registration_code(client, invite, accepted_email), "password": PASSWORD,
        "display_name": "Alice",
    })
    assert accepted.status_code == 201, accepted.text
    assert accepted.json()["user"]["id"].isdigit()
    conn = connect(settings.db_path)
    try:
        assert conn.execute("SELECT used_at FROM account_invites").fetchone()[0] is not None
    finally:
        conn.close()


def test_revoked_invite_cannot_be_used(client, settings):
    conn = connect(settings.db_path)
    try:
        invite, _ = issue_invite(conn, invited_email="revoked@example.test")
        assert revoke_invite(conn, invite) is True
        assert revoke_invite(conn, invite) is False
    finally:
        conn.close()
    response = client.post("/api/v1/accounts/register", json={
        "invite_code": invite, "email": "revoked@example.test", "verification_code": "000000",
        "password": PASSWORD,
        "display_name": "Revoked",
    })
    assert response.status_code == 400


def test_normal_invite_registration_then_login_is_a_complete_user_flow(client, settings):
    conn = connect(settings.db_path)
    try:
        invite, _ = issue_invite(conn, invited_email="ordinary@example.test")
    finally:
        conn.close()
    registered_email = "ordinary@example.test"
    registered = client.post("/api/v1/accounts/register", json={
        "invite_code": invite, "email": registered_email,
        "verification_code": request_registration_code(client, invite, registered_email), "password": PASSWORD,
        "display_name": "普通用户",
    })
    assert registered.status_code == 201, registered.text
    body = registered.json()
    assert body["user"]["id"].isdigit()
    assert body["token_type"] == "Bearer"
    logged_in = client.post("/api/v1/accounts/login", json={
        "email": "ordinary@example.test", "password": PASSWORD,
    })
    assert logged_in.status_code == 200, logged_in.text
    assert logged_in.json()["user"]["id"] == body["user"]["id"]
    pairing = client.post(
        "/api/v1/accounts/pairing-codes", json={"role": "phone"},
        headers=auth(logged_in.json()["token"]),
    )
    assert pairing.status_code == 201, pairing.text
    paired = client.post("/api/v1/pair", json={
        "code": pairing.json()["code"], "device_name": "普通用户手机", "role": "phone",
    })
    assert paired.status_code == 201, paired.text
    assert paired.json()["user_id"] == body["user"]["id"]
