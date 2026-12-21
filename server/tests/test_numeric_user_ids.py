from __future__ import annotations

import pytest

from server.accounts import issue_invite
from server.db import LEGACY_USER_ID, connect, init_db, is_numeric_user_id
from server.pairing import create_device
from server.utils import iso

from .test_accounts import register_user


def test_new_accounts_receive_distinct_numeric_ids(client, settings):
    first = register_user(client, settings, "numeric.one")
    second = register_user(client, settings, "numeric.two")
    first_id = first["user"]["id"]
    second_id = second["user"]["id"]
    assert is_numeric_user_id(first_id)
    assert is_numeric_user_id(second_id)
    assert len(first_id) == len(second_id) == 15
    assert first_id != second_id
    assert first_id != LEGACY_USER_ID and second_id != LEGACY_USER_ID


def test_new_invites_reject_non_numeric_claim_ids(settings):
    conn = connect(settings.db_path)
    try:
        with conn:
            conn.execute(
                "INSERT INTO users(id,display_name,created_at) VALUES (?,?,?)",
                ("user-a", "旧账号", iso()),
            )
        with pytest.raises(ValueError, match="纯数字"):
            issue_invite(conn, user_id="user-a")
        with pytest.raises(ValueError, match="纯数字"):
            create_device(conn, "旧设备", "phone", user_id="user-a")
    finally:
        conn.close()


def test_existing_ordinary_ids_are_migrated_with_owner_rows(tmp_path):
    path = tmp_path / "legacy-user.sqlite3"
    init_db(path)
    conn = connect(path)
    try:
        now = iso()
        with conn:
            conn.execute(
                "INSERT INTO users(id,display_name,created_at) VALUES (?,?,?)",
                ("usr_old", "历史账号", now),
            )
            conn.execute(
                "INSERT INTO user_profiles(user_id,nickname,updated_at) VALUES (?,?,?)",
                ("usr_old", "历史账号", now),
            )
            conn.execute(
                "INSERT INTO devices(id,name,role,token_hash,created_at,user_id) "
                "VALUES (?,?,?,?,?,?)",
                ("device-old", "历史设备", "phone", "token-old", now, "usr_old"),
            )
        init_db(path)
        migrated = conn.execute(
            "SELECT id FROM users WHERE display_name='历史账号'"
        ).fetchone()[0]
        assert is_numeric_user_id(migrated)
        assert conn.execute("SELECT 1 FROM users WHERE id='usr_old'").fetchone() is None
        assert conn.execute(
            "SELECT user_id FROM user_profiles WHERE nickname='历史账号'"
        ).fetchone()[0] == migrated
        assert conn.execute(
            "SELECT user_id FROM devices WHERE id='device-old'"
        ).fetchone()[0] == migrated
        assert not conn.execute("PRAGMA foreign_key_check").fetchall()
    finally:
        conn.close()
