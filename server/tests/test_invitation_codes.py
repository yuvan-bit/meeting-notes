from __future__ import annotations

import json
import sqlite3
import threading

import pytest

from server.accounts import (
    InviteQuotaExceeded,
    create_user_invite,
    issue_invite,
    issue_invites,
    list_all_invites,
    list_creator_invites,
    register_account,
    revoke_invite,
    revoke_invite_by_id,
    revoke_invite_for_creator,
)
from server.db import LEGACY_USER_ID, connect, init_db
from server.email_verification import REGISTRATION_DENIED_MESSAGE
from server.security import hash_token

from .conftest import auth, request_registration_code

PASSWORD = "invite-mechanism-password-2026"


def _register(client, settings, email: str, name: str = "邀请测试", *, invite_code: str | None = None) -> dict:
    if invite_code is None:
        conn = connect(settings.db_path)
        try:
            invite_code, _ = issue_invite(conn)
        finally:
            conn.close()
    invite = invite_code
    code = request_registration_code(client, invite, email)
    response = client.post("/api/v1/accounts/register", json={
        "invite_code": invite, "email": email, "verification_code": code,
        "password": PASSWORD, "display_name": name,
    })
    assert response.status_code == 201, response.text
    return response.json()


def _pair_phone(client, account: dict) -> dict:
    response = client.post(
        "/api/v1/accounts/pairing-codes", json={"role": "phone"}, headers=auth(account["token"]),
    )
    assert response.status_code == 201, response.text
    paired = client.post("/api/v1/pair", json={
        "code": response.json()["code"], "device_name": "邀请测试手机", "role": "phone",
    })
    assert paired.status_code == 201, paired.text
    return paired.json()


def test_multi_use_invite_records_each_use_and_inviter(client, settings):
    owner = _register(client, settings, "inviter@example.test", "邀请人")
    conn = connect(settings.db_path)
    try:
        invite, expires_at = issue_invite(
            conn, max_uses=2, creator_user_id=owner["user"]["id"], note=" 社团   招新 ",
        )
        row = conn.execute(
            "SELECT id, token_hash, max_uses, used_count, note, created_at, expires_at "
            "FROM account_invites WHERE token_hash=?", (hash_token(invite),),
        ).fetchone()
        assert row["token_hash"] == hash_token(invite)
        assert invite not in row["token_hash"]
        assert row["max_uses"] == 2 and row["used_count"] == 0
        assert row["note"] == "社团 招新"
        assert row["expires_at"] == expires_at
        invite_id = row["id"]
    finally:
        conn.close()

    first = _register(client, settings, "first@example.test", "第一位", invite_code=invite)
    second = _register(client, settings, "second@example.test", "第二位", invite_code=invite)
    assert first["user"]["id"] != second["user"]["id"]

    conn = connect(settings.db_path)
    try:
        row = conn.execute(
            "SELECT used_count, max_uses, used_at, revoked_at FROM account_invites WHERE id=?",
            (invite_id,),
        ).fetchone()
        assert int(row["used_count"]) == 2 and row["used_at"] is not None
        uses = conn.execute(
            "SELECT invite_id, user_id, email_hash FROM account_invite_uses "
            "WHERE invite_id=? ORDER BY used_at", (invite_id,),
        ).fetchall()
        assert [use["user_id"] for use in uses] == [first["user"]["id"], second["user"]["id"]]
        assert all(use["invite_id"] == invite_id for use in uses)
        assert all("@" not in use["email_hash"] for use in uses)
        inviter = conn.execute(
            "SELECT creator_user_id FROM account_invites WHERE id=?", (invite_id,),
        ).fetchone()["creator_user_id"]
        assert inviter == owner["user"]["id"]
        public = list_creator_invites(conn, owner["user"]["id"])
        assert public[0]["id"] == invite_id and public[0]["status"] == "used"
        assert "token_hash" not in public[0] and "code" not in public[0]
    finally:
        conn.close()


def test_partial_multi_use_invite_can_be_revoked_and_remaining_slots_stop(client, settings):
    conn = connect(settings.db_path)
    try:
        invite, _ = issue_invite(conn, max_uses=2)
    finally:
        conn.close()
    _register(client, settings, "used-slot@example.test", invite_code=invite)

    # The second user may request a code, then the administrator revokes the invite.
    second_email = "revoked-slot@example.test"
    second_code = request_registration_code(client, invite, second_email)
    conn = connect(settings.db_path)
    try:
        assert revoke_invite(conn, invite) is True
        assert revoke_invite(conn, invite) is False
        row = conn.execute(
            "SELECT used_count, revoked_at FROM account_invites WHERE token_hash=?",
            (hash_token(invite),),
        ).fetchone()
        assert int(row["used_count"]) == 1 and row["revoked_at"] is not None
    finally:
        conn.close()
    response = client.post("/api/v1/accounts/register", json={
        "invite_code": invite, "email": second_email, "verification_code": second_code,
        "password": PASSWORD, "display_name": "被撤销",
    })
    assert response.status_code == 400
    assert response.json()["detail"] == REGISTRATION_DENIED_MESSAGE

    before = len(client.app.state.registration_test_mailbox)
    requested = client.post("/api/v1/accounts/registration-codes", json={
        "invite_code": invite, "email": "after-revoke@example.test",
    })
    assert requested.status_code == 202
    assert len(client.app.state.registration_test_mailbox) == before


def test_bound_email_and_claim_invites_must_be_single_use(settings):
    conn = connect(settings.db_path)
    try:
        with pytest.raises(ValueError, match="绑定邮箱"):
            issue_invite(conn, invited_email="bound@example.test", max_uses=2)
        with pytest.raises(ValueError, match="认领"):
            issue_invite(conn, user_id=LEGACY_USER_ID, max_uses=2)
        with pytest.raises(ValueError, match="可用次数"):
            issue_invite(conn, max_uses=0)
        with pytest.raises(ValueError, match="可用次数"):
            issue_invite(conn, max_uses=21)
        with pytest.raises(ValueError, match="有效期"):
            issue_invite(conn, ttl_seconds=30)
        with pytest.raises(ValueError, match="备注"):
            issue_invite(conn, note="x" * 81)
        with pytest.raises(ValueError, match="账号不存在"):
            issue_invite(conn, creator_user_id="000000000000000")
        invite, _ = issue_invite(conn, max_uses=20, ttl_seconds=60, note=" "
                                 )
        row = conn.execute(
            "SELECT max_uses, note FROM account_invites WHERE token_hash=?",
            (hash_token(invite),),
        ).fetchone()
        assert row["max_uses"] == 20 and row["note"] is None
    finally:
        conn.close()


def test_exhausted_multi_use_invite_cannot_send_more_codes_or_register(client, settings):
    conn = connect(settings.db_path)
    try:
        invite, _ = issue_invite(conn, max_uses=1)
    finally:
        conn.close()
    _register(client, settings, "only-slot@example.test", invite_code=invite)
    before = len(client.app.state.registration_test_mailbox)
    response = client.post("/api/v1/accounts/registration-codes", json={
        "invite_code": invite, "email": "exhausted@example.test",
    })
    assert response.status_code == 202
    assert len(client.app.state.registration_test_mailbox) == before
    registration = client.post("/api/v1/accounts/register", json={
        "invite_code": invite, "email": "exhausted@example.test",
        "verification_code": "000000", "password": PASSWORD, "display_name": "无席位",
    })
    assert registration.status_code == 400
    assert registration.json()["detail"] == REGISTRATION_DENIED_MESSAGE


def test_self_service_invites_respect_quotas_and_owner_isolation(client, settings):
    owner = _register(client, settings, "self-owner@example.test", "邀请同学")
    device = _pair_phone(client, owner)
    headers = auth(device["token"])

    empty = client.get("/api/v1/accounts/invites", headers=headers)
    assert empty.status_code == 200, empty.text
    body = empty.json()
    assert body["invites"] == [] and body["active_limit"] == 3 and body["daily_limit"] == 5
    assert body["remaining_active"] == 3 and body["remaining_daily"] == 5
    assert client.get("/api/v1/accounts/invites").status_code == 401

    created = []
    for _ in range(3):
        response = client.post("/api/v1/accounts/invites", headers=headers)
        assert response.status_code == 201, response.text
        item = response.json()["invite"]
        assert item["status"] == "active" and item["max_uses"] == 1
        assert item["used_count"] == 0 and item["used_at"] is None
        assert len(item["code"]) >= 32
        created.append(item)
    assert len({item["code"] for item in created}) == 3

    quota = client.post("/api/v1/accounts/invites", headers=headers)
    assert quota.status_code == 429
    assert "已有可用" in quota.json()["detail"]

    listed = client.get("/api/v1/accounts/invites", headers=headers)
    assert listed.status_code == 200
    payload = listed.json()
    assert len(payload["invites"]) == 3 and payload["remaining_active"] == 0
    assert all(item["status"] == "active" for item in payload["invites"])
    text = json.dumps(payload, ensure_ascii=False)
    for item in created:
        assert item["code"] not in text
        assert "token_hash" not in text

    conn = connect(settings.db_path)
    try:
        rows = conn.execute(
            "SELECT token_hash, max_uses, used_count, creator_user_id FROM account_invites "
            "WHERE creator_user_id=?", (owner["user"]["id"],),
        ).fetchall()
        assert len(rows) == 3
        assert {row["token_hash"] for row in rows} == {hash_token(item["code"]) for item in created}
        assert all(item["code"] not in row["token_hash"] for item in created for row in rows)
        assert all(row["creator_user_id"] == owner["user"]["id"] for row in rows)
    finally:
        conn.close()

    # Another account cannot see or revoke the owner's invites.
    other = _register(client, settings, "other-owner@example.test", "另一位")
    other_headers = auth(_pair_phone(client, other)["token"])
    other_list = client.get("/api/v1/accounts/invites", headers=other_headers).json()
    assert other_list["invites"] == []
    assert client.delete(
        f"/api/v1/accounts/invites/{created[0]['id']}", headers=other_headers,
    ).status_code == 404

    revoked = client.delete(f"/api/v1/accounts/invites/{created[0]['id']}", headers=headers)
    assert revoked.status_code == 204
    assert client.delete(
        f"/api/v1/accounts/invites/{created[0]['id']}", headers=headers,
    ).status_code == 404
    after_revoke = client.get("/api/v1/accounts/invites", headers=headers).json()
    statuses = {item["id"]: item["status"] for item in after_revoke["invites"]}
    assert statuses[created[0]["id"]] == "revoked"
    assert after_revoke["remaining_active"] == 1

    fourth = client.post("/api/v1/accounts/invites", headers=headers)
    assert fourth.status_code == 201, fourth.text
    fourth_invite = fourth.json()["invite"]

    # A fifth creation is allowed after freeing another active slot, then the
    # rolling 24-hour creation cap blocks the sixth.
    assert client.delete(
        f"/api/v1/accounts/invites/{created[1]['id']}", headers=headers,
    ).status_code == 204
    fifth = client.post("/api/v1/accounts/invites", headers=headers)
    assert fifth.status_code == 201, fifth.text
    fifth_invite = fifth.json()["invite"]

    assert client.delete(
        f"/api/v1/accounts/invites/{created[2]['id']}", headers=headers,
    ).status_code == 204
    sixth = client.post("/api/v1/accounts/invites", headers=headers)
    assert sixth.status_code == 429
    assert "今日" in sixth.json()["detail"]

    # The freshly created code still works for a real registration after all
    # quota checks, and the list then reports it as used.
    newcomer = _register(client, settings, "newcomer@example.test", "新同学", invite_code=fourth_invite["code"])
    assert newcomer["user"]["id"].isdigit()
    listed_after = client.get("/api/v1/accounts/invites", headers=headers).json()
    by_id = {item["id"]: item for item in listed_after["invites"]}
    assert by_id[fourth_invite["id"]]["status"] == "used"
    assert by_id[fourth_invite["id"]]["used_count"] == 1
    assert by_id[fifth_invite["id"]]["status"] == "active"


def test_self_service_invite_code_registers_classmate_and_cannot_be_reused(client, settings):
    owner = _register(client, settings, "class-owner@example.test", "班长")
    headers = auth(_pair_phone(client, owner)["token"])
    created = client.post("/api/v1/accounts/invites", headers=headers).json()["invite"]
    invite_code = created["code"]

    classmate = _register(client, settings, "classmate@example.test", "同学", invite_code=invite_code)
    assert classmate["user"]["id"] != owner["user"]["id"]

    conn = connect(settings.db_path)
    try:
        use = conn.execute(
            "SELECT i.creator_user_id, u.user_id FROM account_invite_uses u "
            "JOIN account_invites i ON i.id=u.invite_id WHERE u.user_id=?",
            (classmate["user"]["id"],),
        ).fetchone()
        assert use["creator_user_id"] == owner["user"]["id"]
    finally:
        conn.close()

    before = len(client.app.state.registration_test_mailbox)
    requested = client.post("/api/v1/accounts/registration-codes", json={
        "invite_code": invite_code, "email": "reuse@example.test",
    })
    assert requested.status_code == 202
    assert len(client.app.state.registration_test_mailbox) == before
    reuse = client.post("/api/v1/accounts/register", json={
        "invite_code": invite_code, "email": "reuse@example.test",
        "verification_code": "000000", "password": PASSWORD, "display_name": "重复",
    })
    assert reuse.status_code == 400


def test_concurrent_registrations_cannot_overdraw_a_single_use_invite(client, settings):
    conn = connect(settings.db_path)
    try:
        invite, _ = issue_invite(conn, max_uses=1)
    finally:
        conn.close()
    emails = ["race-a@example.test", "race-b@example.test"]
    codes = [request_registration_code(client, invite, email) for email in emails]
    barrier = threading.Barrier(2)
    results: list[tuple[str, str]] = []
    lock = threading.Lock()

    def attempt(email: str, code: str) -> None:
        local = connect(settings.db_path)
        try:
            barrier.wait(timeout=10)
            try:
                user = register_account(
                    local, settings, invite_code=invite, email=email,
                    verification_code=code, password=PASSWORD, display_name="并发",
                )
                outcome = ("ok", user["id"])
            except ValueError as exc:
                outcome = ("denied", str(exc))
        finally:
            local.close()
        with lock:
            results.append(outcome)

    threads = [
        threading.Thread(target=attempt, args=(email, code))
        for email, code in zip(emails, codes)
    ]
    for thread in threads:
        thread.start()
    for thread in threads:
        thread.join(timeout=30)
        assert not thread.is_alive()

    assert sorted(kind for kind, _ in results) == ["denied", "ok"]
    denied = [message for kind, message in results if kind == "denied"]
    assert denied == [REGISTRATION_DENIED_MESSAGE]
    conn = connect(settings.db_path)
    try:
        row = conn.execute(
            "SELECT used_count, max_uses FROM account_invites WHERE token_hash=?",
            (hash_token(invite),),
        ).fetchone()
        assert int(row["used_count"]) == 1 and int(row["max_uses"]) == 1
        assert conn.execute("SELECT COUNT(*) FROM account_invite_uses").fetchone()[0] == 1
    finally:
        conn.close()


def test_admin_invite_listing_is_metadata_only_and_revocable_by_id(settings):
    conn = connect(settings.db_path)
    try:
        invite, _ = issue_invite(
            conn, max_uses=3, ttl_seconds=3600, note="orientation", invited_email=None,
        )
        row = conn.execute(
            "SELECT id FROM account_invites WHERE token_hash=?", (hash_token(invite),),
        ).fetchone()
        items = list_all_invites(conn, limit=10)
        assert len(items) == 1
        item = items[0]
        assert item["id"] == row["id"] and item["status"] == "active"
        assert item["max_uses"] == 3 and item["used_count"] == 0
        assert item["note"] == "orientation" and item["email_bound"] is False
        assert item["creator_user_id"] is None
        encoded = json.dumps(item, ensure_ascii=False)
        assert invite not in encoded and "token_hash" not in encoded
        assert revoke_invite_by_id(conn, item["id"]) is True
        assert revoke_invite_by_id(conn, item["id"]) is False
        assert list_all_invites(conn, limit=10)[0]["status"] == "revoked"
    finally:
        conn.close()


def test_legacy_invite_rows_are_migrated_without_reactivating_used_codes(tmp_path):
    path = tmp_path / "legacy-invites.sqlite3"
    raw = sqlite3.connect(str(path))
    raw.executescript(
        "CREATE TABLE account_invites ("
        "id TEXT PRIMARY KEY, token_hash TEXT NOT NULL UNIQUE, expires_at TEXT NOT NULL, "
        "created_at TEXT NOT NULL, used_at TEXT, invited_email TEXT, user_id TEXT, revoked_at TEXT);"
    )
    raw.execute(
        "INSERT INTO account_invites VALUES ('inv_used','hash-used','2099-01-01T00:00:00Z',"
        "'2026-01-01T00:00:00Z','2026-01-02T00:00:00Z',NULL,'000000000000001',NULL)"
    )
    raw.execute(
        "INSERT INTO account_invites VALUES ('inv_free','hash-free','2099-01-01T00:00:00Z',"
        "'2026-01-01T00:00:00Z',NULL,NULL,NULL,NULL)"
    )
    raw.commit()
    raw.close()

    init_db(path)
    conn = connect(path)
    try:
        rows = {
            row["id"]: row for row in conn.execute(
                "SELECT id, max_uses, used_count, used_at, note, creator_user_id FROM account_invites"
            )
        }
        assert rows["inv_used"]["max_uses"] == 1 and rows["inv_used"]["used_count"] == 1
        assert rows["inv_free"]["used_count"] == 0 and rows["inv_free"]["used_at"] is None
        assert rows["inv_free"]["note"] is None and rows["inv_free"]["creator_user_id"] is None
        assert conn.execute(
            "SELECT 1 FROM sqlite_master WHERE type='table' AND name='account_invite_uses'"
        ).fetchone() is not None

        fresh, _ = issue_invite(conn, max_uses=2, ttl_seconds=60)
        fresh_row = conn.execute(
            "SELECT max_uses, used_count FROM account_invites WHERE token_hash=?",
            (hash_token(fresh),),
        ).fetchone()
        assert fresh_row["max_uses"] == 2 and fresh_row["used_count"] == 0
    finally:
        conn.close()


def test_creator_quota_helper_raises_quota_error(settings):
    conn = connect(settings.db_path)
    try:
        with conn:
            conn.execute(
                "INSERT INTO users(id, display_name, created_at) VALUES ('000000000000042','配额用户','2026-01-01T00:00:00Z')"
            )
        for _ in range(3):
            created = create_user_invite(conn, "000000000000042")
            assert created["status"] == "active"
        with pytest.raises(InviteQuotaExceeded):
            create_user_invite(conn, "000000000000042")
        assert revoke_invite_for_creator(conn, "000000000000042", created["id"]) is True
        assert revoke_invite_for_creator(conn, "000000000000042", "missing") is False
    finally:
        conn.close()


def test_admin_batch_issues_unique_codes_with_requested_limits(settings):
    conn = connect(settings.db_path)
    try:
        issued = issue_invites(conn, count=4, max_uses=2, ttl_seconds=120, note="batch")
        assert len(issued) == 4
        assert len({code for code, _ in issued}) == 4
        rows = conn.execute(
            "SELECT max_uses, used_count, note FROM account_invites"
        ).fetchall()
        assert len(rows) == 4
        assert all(row["max_uses"] == 2 and row["used_count"] == 0 and row["note"] == "batch" for row in rows)
        with pytest.raises(ValueError, match="批量"):
            issue_invites(conn, count=0)
        with pytest.raises(ValueError, match="只能生成 1 个"):
            issue_invites(conn, count=2, invited_email="batch@example.test")
        assert conn.execute("SELECT COUNT(*) FROM account_invites").fetchone()[0] == 4
    finally:
        conn.close()
