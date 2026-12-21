from __future__ import annotations

import io

import pytest
from PIL import Image

from server.accounts import issue_invite
from server.db import connect

from .conftest import auth, request_registration_code
from .test_accounts import PASSWORD, pair_user, register_user


def image_bytes(color="green"):
    output = io.BytesIO()
    Image.new("RGB", (80, 40), color).save(output, "PNG")
    return output.getvalue()


def test_optional_school_grade_and_stable_id_on_second_device(client, settings):
    account = register_user(client, settings, "profile.new")
    phone = pair_user(client, account)
    second = pair_user(client, account)
    response = client.put("/api/v1/accounts/profile", headers=auth(phone["token"]), json={
        "nickname": "新名字", "school": "  示例学校  ", "grade": None,
    })
    assert response.status_code == 200, response.text
    profile = response.json()["profile"]
    assert profile["school"] == "示例学校"
    assert profile["grade"] is None
    assert profile["user_id"] == phone["user_id"] == second["user_id"] == account["user"]["id"]
    assert client.get("/api/v1/accounts/profile", headers=auth(second["token"])).json()["profile"] == profile
    blank = client.put("/api/v1/accounts/profile", headers=auth(phone["token"]), json={"nickname": "新名字", "school": "  "})
    assert blank.json()["profile"]["school"] is None


@pytest.mark.parametrize("nickname", ["名" * 33, "🌳" * 33, "傻逼", "ｆｕｃｋ", "f.u.c.k", "小\u202e明", "小\n明"])
def test_registration_and_profile_share_nickname_policy(client, settings, nickname):
    account = register_user(client, settings, "bounded.name")
    phone = pair_user(client, account)
    edited = client.put("/api/v1/accounts/profile", headers=auth(phone["token"]), json={"nickname": nickname})
    assert edited.status_code == 422
    conn = connect(settings.db_path)
    try:
        invite, _ = issue_invite(conn)
    finally:
        conn.close()
    attempted = client.post("/api/v1/accounts/register", json={
        "invite_code": invite, "email": "rejected@example.test", "verification_code": "000000",
        "password": PASSWORD, "display_name": nickname,
    })
    assert attempted.status_code == 422
    email = "rejected@example.test"
    accepted = client.post("/api/v1/accounts/register", json={
        "invite_code": invite, "email": email,
        "verification_code": request_registration_code(client, invite, email),
        "password": PASSWORD, "display_name": "🌳" * 32,
    })
    assert accepted.status_code == 201, accepted.text


def test_operator_can_extend_nickname_filter(client, settings, monkeypatch):
    account = register_user(client, settings, "moderation")
    phone = pair_user(client, account)
    monkeypatch.setenv("MEETING_NICKNAME_BLOCKED_TERMS", "syntheticblocked")
    assert client.put("/api/v1/accounts/profile", headers=auth(phone["token"]), json={"nickname": "syntheticblocked"}).status_code == 422


def test_uploaded_avatar_is_private_and_failures_keep_previous_reference(client, settings):
    account_a = register_user(client, settings, "avatar.a")
    account_b = register_user(client, settings, "avatar.b")
    phone_a, phone_b = pair_user(client, account_a), pair_user(client, account_b)
    uploaded = client.put("/api/v1/accounts/profile/avatar", headers=auth(phone_a["token"]), content=image_bytes())
    assert uploaded.status_code == 200, uploaded.text
    image_id = uploaded.json()["profile"]["avatar_asset_id"]
    download = f"/api/v1/images/{image_id}"
    assert client.get(download).status_code == 401
    assert client.get(download, headers=auth(phone_b["token"])).status_code == 404
    image = client.get(download, headers=auth(phone_a["token"]))
    assert image.status_code == 200 and image.headers["content-type"] == "image/jpeg"
    assert Image.open(io.BytesIO(image.content)).size == (80, 40)
    invalid = client.put("/api/v1/accounts/profile/avatar", headers=auth(phone_a["token"]), content=b"not-an-image")
    assert invalid.status_code == 422
    assert client.get("/api/v1/accounts/profile", headers=auth(phone_a["token"])).json()["profile"]["avatar_asset_id"] == image_id
    forged = client.put("/api/v1/accounts/profile", headers=auth(phone_b["token"]), json={"nickname": "another", "avatar_asset_id": image_id})
    assert forged.status_code == 200 and forged.json()["profile"]["avatar_asset_id"] is None
    removed = client.delete("/api/v1/accounts/profile/avatar", headers=auth(phone_a["token"]))
    assert removed.status_code == 200 and removed.json()["profile"]["avatar_asset_id"] is None
    assert client.get("/api/v1/accounts/profile", headers=auth(phone_b["token"])).json()["profile"]["avatar_asset_id"] is None


def test_expired_invitation_cannot_register_or_bind_device(client, settings):
    conn = connect(settings.db_path)
    try:
        invite, _ = issue_invite(conn)
        with conn:
            conn.execute("UPDATE account_invites SET expires_at='2000-01-01T00:00:00Z' WHERE used_at IS NULL")
    finally:
        conn.close()
    result = client.post("/api/v1/accounts/register", json={
        "invite_code": invite, "email": "expired@example.test", "verification_code": "000000",
        "password": PASSWORD, "display_name": "示例",
    })
    assert result.status_code == 400
    assert client.post("/api/v1/accounts/pairing-codes", json={"role": "phone"}).status_code == 401
