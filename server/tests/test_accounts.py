from __future__ import annotations

from dataclasses import replace
import threading

from fastapi import Depends

from server.accounts import issue_invite
from server import security
from server.db import LEGACY_USER_ID, SCHEMA, TENANT_PARENTS, connect, init_db, is_numeric_user_id
from server.deps import require_worker
from server.pairing import create_device
from server.security import hash_password, verify_password
from server.security import AttemptLimiter
from server.utils import iso

from .conftest import auth, request_registration_code

PASSWORD = "synthetic-password-2026"


def register_user(client, settings, username: str, *, claim: str | None = None):
    email = username if "@" in username else f"{username}@example.test"
    conn = connect(settings.db_path)
    try:
        invite, _ = issue_invite(conn, user_id=claim)
    finally:
        conn.close()
    verification_code = request_registration_code(client, invite, email)
    response = client.post(
        "/api/v1/accounts/register",
        json={"invite_code": invite, "email": email, "verification_code": verification_code,
              "password": PASSWORD, "display_name": username},
    )
    assert response.status_code == 201, response.text
    return response.json()


def pair_user(client, account, role="phone"):
    code = client.post(
        "/api/v1/accounts/pairing-codes", json={"role": role}, headers=auth(account["token"]),
    )
    assert code.status_code == 201, code.text
    paired = client.post(
        "/api/v1/pair", json={"code": code.json()["code"], "device_name": "synthetic-device", "role": role},
    )
    assert paired.status_code == 201, paired.text
    return paired.json()


def test_existing_database_migration_is_additive_and_repeatable(tmp_path):
    path = tmp_path / "legacy.sqlite3"
    conn = connect(path)
    conn.executescript(SCHEMA)
    now = iso()
    fixture = {
        "devices": dict(id="d", name="legacy", role="phone", token_hash="preserved-hash", created_at=now),
        "pairing_codes": dict(id="p", code_hash="code-hash", role="phone", expires_at=now, created_at=now),
        "recordings": dict(id="r", device_id="d", title="synthetic recording", original_filename="a.m4a", size_bytes=4, sha256="a"*64, audio_path="audio/unchanged.m4a", chunk_size=4, total_chunks=1, created_at=now),
        "recording_chunks": dict(recording_id="r", idx=0, size_bytes=4, sha256="a"*64, path="tmp/unchanged", created_at=now),
        "jobs": dict(id="j", recording_id="r", created_at=now),
        "notes": dict(id="n", job_id="j", content_type="meeting", topic="synthetic topic", dir_rel="notes/unchanged", files_json="{}", created_at=now, updated_at=now),
        "events": dict(id="e", job_id="j", type="queued", created_at=now),
        "device_settings": dict(device_id="d", updated_at=now),
        "device_health": dict(device_id="d", last_seen_at=now),
        "chat_sources": dict(id="s", app="wechat", title="same title", normalized_title="same title", created_at=now, updated_at=now),
        "chat_batches": dict(id="b", device_id="d", client_batch_id="client-b", created_at=now),
        "chat_messages": dict(id="m", batch_id="b", source_id="s", device_id="d", app="wechat", conversation_title="same title", text="synthetic message", captured_at=now, content_hash="hash", created_at=now),
        "todos": dict(id="t", source_id="s", batch_id="b", created_by_device_id="d", title="synthetic task", created_at=now, updated_at=now),
        "todo_message_refs": dict(device_id="d", client_msg_id="opaque", todo_id="t"),
        "todo_events": dict(id="te", todo_id="t", type="created", created_at=now),
    }
    for table, values in fixture.items():
        conn.execute(f"INSERT INTO {table} ({','.join(values)}) VALUES ({','.join('?' for _ in values)})", tuple(values.values()))
    conn.commit()
    before = {table: dict(conn.execute(f"SELECT * FROM {table}").fetchone()) for table in fixture}
    conn.close()
    init_db(path)
    init_db(path)
    conn = connect(path)
    try:
        assert conn.execute("PRAGMA user_version").fetchone()[0] == 6
        assert not conn.execute("PRAGMA foreign_key_check").fetchall()
        for table in TENANT_PARENTS:
            rows = conn.execute(f"SELECT * FROM {table}").fetchall()
            assert len(rows) == 1, table
            assert rows[0]["user_id"] == LEGACY_USER_ID, table
            assert {key: rows[0][key] for key in before[table]} == before[table], table
        assert conn.execute("SELECT upload_updated_at FROM recordings").fetchone()[0] == now
        assert {row["name"] for row in conn.execute("PRAGMA table_info(user_profiles)")} >= {"school", "avatar_asset_id"}
    finally:
        conn.close()


def test_invite_is_one_use_and_original_owner_can_claim_account(client, settings):
    conn = connect(settings.db_path)
    try:
        with conn:
            legacy_device_id, _ = create_device(conn, "已有旧设备", "phone")
    finally:
        conn.close()
    original = register_user(client, settings, "Original.Owner", claim=LEGACY_USER_ID)
    original_id = original["user"]["id"]
    assert is_numeric_user_id(original_id)
    assert original_id != LEGACY_USER_ID
    assert original["identity_migration"] == {
        "from_user_id": LEGACY_USER_ID,
        "to_user_id": original_id,
    }
    assert original["user"]["email"] == "original.owner@example.test"
    conn = connect(settings.db_path)
    try:
        password_hash = conn.execute("SELECT password_hash FROM users WHERE id=?", (original_id,)).fetchone()[0]
        assert password_hash != PASSWORD and password_hash.startswith("scrypt$")
        assert conn.execute("SELECT COUNT(*) FROM users").fetchone()[0] == 2
        assert conn.execute("SELECT 1 FROM users WHERE id=?", (LEGACY_USER_ID,)).fetchone() is not None
        assert conn.execute("SELECT user_id FROM devices WHERE id=?", (legacy_device_id,)).fetchone()[0] == original_id
        invite, _ = issue_invite(conn)
    finally:
        conn.close()
    payload = {"invite_code": invite, "email": "new.person@example.test", "password": PASSWORD, "display_name": "new person"}
    payload["verification_code"] = request_registration_code(client, invite, payload["email"])
    assert client.post("/api/v1/accounts/register", json=payload).status_code == 201
    payload["email"] = "second.person@example.test"
    # The used invite gets the same generic code-request response but cannot
    # cause a message to be sent. A well-shaped dummy OTP exercises the
    # business rejection instead of failing Pydantic request validation.
    assert client.post("/api/v1/accounts/registration-codes", json={
        "invite_code": invite, "email": payload["email"],
    }).status_code == 202
    payload["verification_code"] = "000000"
    assert client.post("/api/v1/accounts/register", json=payload).status_code == 400
    logged_in = client.post("/api/v1/accounts/login", json={"email": "ORIGINAL.OWNER@example.test", "password": PASSWORD})
    assert logged_in.status_code == 200
    assert logged_in.json()["user"]["id"] == original_id


def test_registration_requires_email_password_and_invite(client, settings):
    without_invite = client.post("/api/v1/accounts/register", json={
        "email": "required@example.test", "password": PASSWORD,
    })
    assert without_invite.status_code == 422
    username_only = client.post("/api/v1/accounts/register", json={
        "username": "required", "password": PASSWORD, "invite_code": "synthetic-invite-code",
    })
    assert username_only.status_code == 422
    invalid_email = client.post("/api/v1/accounts/register", json={
        "email": "not-an-email", "password": PASSWORD, "invite_code": "synthetic-invite-code",
    })
    assert invalid_email.status_code == 422
    conn = connect(settings.db_path)
    try:
        assert conn.execute("SELECT COUNT(*) FROM users WHERE email='required@example.test'").fetchone()[0] == 0
    finally:
        conn.close()


def test_pairing_code_requires_an_account_and_cannot_use_legacy_owner(client, settings):
    conn = connect(settings.db_path)
    try:
        try:
            issue_invite(conn)  # A separate registered user may pair.
            from server.pairing import issue_pairing_code
            issue_pairing_code(conn, settings, "phone")
            assert False, "uncredentialed legacy owner must not issue pairing codes"
        except ValueError as exc:
            assert "邮箱" in str(exc)
    finally:
        conn.close()


def test_profile_is_owned_by_paired_device_and_persists(client, settings):
    account_a = register_user(client, settings, "profile.a")
    account_b = register_user(client, settings, "profile.b")
    phone_a = pair_user(client, account_a)
    phone_b = pair_user(client, account_b)

    initial = client.get("/api/v1/accounts/profile", headers=auth(phone_a["token"]))
    assert initial.status_code == 200
    assert initial.json()["profile"]["user_id"] == account_a["user"]["id"]
    assert initial.json()["profile"]["nickname"] == "profile.a"
    updated = client.put("/api/v1/accounts/profile", headers=auth(phone_a["token"]), json={
        "nickname": "  林间风  ", "avatar_id": "avatar-03", "grade": "大学二年级",
    })
    assert updated.status_code == 200, updated.text
    assert updated.json()["profile"]["nickname"] == "林间风"
    assert client.get("/api/v1/accounts/profile", headers=auth(phone_a["token"])).json()["profile"]["grade"] == "大学二年级"
    assert client.get("/api/v1/accounts/profile", headers=auth(phone_b["token"])).json()["profile"]["nickname"] == "profile.b"
    invalid_avatar = client.put("/api/v1/accounts/profile", headers=auth(phone_a["token"]), json={
        "nickname": "林间风", "avatar_id": "https://example.test/avatar.png", "grade": "大学二年级",
    })
    assert invalid_avatar.status_code == 422
    assert client.get("/api/v1/accounts/profile").status_code == 401


def test_pairing_device_health_and_revocation_are_owned(client, settings):
    account_a = register_user(client, settings, "user.a")
    account_b = register_user(client, settings, "user.b")
    pc_a = pair_user(client, account_a, "pc")
    phone_b = pair_user(client, account_b)
    assert pc_a["user_id"] == account_a["user"]["id"]
    assert phone_b["user_id"] == account_b["user"]["id"]
    assert client.get("/api/v1/me", headers=auth(pc_a["token"])).json()["user_id"] == pc_a["user_id"]
    listed = client.get("/api/v1/devices/health", headers=auth(phone_b["token"])).json()["items"]
    assert [row["device_id"] for row in listed] == [phone_b["device_id"]]
    assert client.delete(f"/api/v1/accounts/devices/{pc_a['device_id']}", headers=auth(account_b["token"])).status_code == 404
    listed = client.get("/api/v1/accounts/devices", headers=auth(account_a["token"])).json()["items"]
    assert [row["id"] for row in listed] == [pc_a["device_id"]]
    assert client.delete(f"/api/v1/accounts/devices/{pc_a['device_id']}", headers=auth(account_a["token"])).status_code == 200
    assert client.get("/api/v1/me", headers=auth(pc_a["token"])).status_code == 401


def test_sessions_expire_logout_and_disabled_account_invalidates_devices(client, settings):
    account = register_user(client, settings, "session.user")
    phone = pair_user(client, account)
    assert client.post("/api/v1/accounts/logout", headers=auth(account["token"])).status_code == 200
    assert client.get("/api/v1/accounts/me", headers=auth(account["token"])).status_code == 401
    session = client.post("/api/v1/accounts/login", json={"email": "session.user@example.test", "password": PASSWORD}).json()
    conn = connect(settings.db_path)
    with conn:
        conn.execute("UPDATE user_sessions SET expires_at='2000-01-01T00:00:00Z' WHERE user_id=?", (account["user"]["id"],))
    assert client.get("/api/v1/accounts/me", headers=auth(session["token"])).status_code == 401
    with conn:
        conn.execute("UPDATE users SET disabled=1 WHERE id=?", (account["user"]["id"],))
    conn.close()
    assert client.get("/api/v1/me", headers=auth(phone["token"])).status_code == 401
    assert client.post("/api/v1/accounts/login", json={"email": "session.user@example.test", "password": PASSWORD}).status_code == 401


def test_password_salt_and_invalid_hashes_do_not_authenticate():
    first, second = hash_password(PASSWORD), hash_password(PASSWORD)
    assert first != second
    assert verify_password(PASSWORD, first)
    assert not verify_password("wrong-password", first)
    assert not verify_password(PASSWORD, "scrypt$999999999$8$1$00$00")
    assert not verify_password(PASSWORD, None)


def test_service_identity_cannot_be_claimed_by_pc(client, settings):
    account = register_user(client, settings, "worker.user")
    pc = pair_user(client, account, "pc")
    @client.app.get("/test-only-worker")
    def worker(identity=Depends(require_worker)):
        return identity
    assert client.get("/test-only-worker", headers=auth(pc["token"])).status_code == 401
    assert client.get("/test-only-worker", headers=auth(account["token"])).status_code == 401
    client.app.state.settings = replace(settings, worker_token="synthetic-service-token")
    assert client.get("/test-only-worker", headers=auth(pc["token"])).status_code == 401
    assert client.get("/test-only-worker", headers=auth("synthetic-service-token")).json() == {
        "id": "server-worker", "role": "worker",
    }
    assert client.get("/api/v1/me", headers=auth("synthetic-service-token")).status_code == 401


def test_login_and_registration_attempts_are_limited(client, settings):
    client.app.state.login_limiter = AttemptLimiter(limit=1)
    attempt = {"email": "unknown.user@example.test", "password": PASSWORD}
    assert client.post("/api/v1/accounts/login", json=attempt).status_code == 401
    limited = client.post("/api/v1/accounts/login", json=attempt)
    assert limited.status_code == 429
    assert limited.headers["retry-after"] == "300"
    client.app.state.register_limiter = AttemptLimiter(limit=1)
    attempt = {"email": "new.user@example.test", "password": PASSWORD, "display_name": "synthetic", "invite_code": "invalid-invite-code", "verification_code": "000000"}
    assert client.post("/api/v1/accounts/register", json=attempt).status_code == 400
    assert client.post("/api/v1/accounts/register", json=attempt).status_code == 429


def test_password_work_has_a_bounded_concurrency_response(client, monkeypatch):
    monkeypatch.setattr(security, "_PASSWORD_SLOTS", threading.BoundedSemaphore(0))
    busy = client.post("/api/v1/accounts/login", json={"email": "synthetic@example.test", "password": PASSWORD})
    assert busy.status_code == 503
    assert busy.headers["retry-after"] == "2"


def test_phone_code_cannot_be_used_to_claim_pc_role(client, settings):
    account = register_user(client, settings, "role.user")
    issued = client.post("/api/v1/accounts/pairing-codes", json={"role": "phone"}, headers=auth(account["token"]))
    assert issued.status_code == 201, issued.text
    payload = {"code": issued.json()["code"], "device_name": "synthetic", "role": "pc"}
    assert client.post("/api/v1/pair", json=payload).status_code == 400
    payload["role"] = "phone"
    phone = client.post("/api/v1/pair", json=payload)
    assert phone.status_code == 201, phone.text
    assert phone.json()["user_id"] == account["user"]["id"]


def test_same_conversation_title_can_exist_for_distinct_users(client, settings):
    account_a = register_user(client, settings, "source.a")
    account_b = register_user(client, settings, "source.b")
    conn = connect(settings.db_path)
    try:
        with conn:
            for index, account in enumerate((account_a, account_b)):
                conn.execute(
                    "INSERT INTO chat_sources(id,app,title,normalized_title,created_at,updated_at,user_id) VALUES (?,?,?,?,?,?,?)",
                    (f"source{index}", "wechat", "same title", "same title", iso(), iso(), account["user"]["id"]),
                )
        init_db(settings.db_path)
        assert conn.execute("SELECT COUNT(*) FROM chat_sources").fetchone()[0] == 2
    finally:
        conn.close()
