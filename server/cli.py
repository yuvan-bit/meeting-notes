from __future__ import annotations

import argparse
import json
import shutil

from .app_update import ReleaseError, publish_apk
from .accounts import issue_invite, revoke_invite
from .cleanup import cleanup
from .config import Settings
from .db import LEGACY_USER_ID, connect, init_db
from .pairing import issue_pairing_code, revoke_device
from .processing import init_processing
from .utils import human_bytes


def _settings() -> Settings:
    settings = Settings.from_env()
    settings.ensure_dirs()
    init_db(settings.db_path)
    init_processing(settings.db_path)
    return settings


def _pair_code(settings: Settings, role: str, ttl: int, user_id: str = LEGACY_USER_ID) -> int:
    conn = connect(settings.db_path)
    try:
        code, expires_at = issue_pairing_code(conn, settings, role, ttl, user_id=user_id)
    except ValueError as exc:
        print(str(exc))
        return 1
    finally:
        conn.close()
    print(f"配对码：{code}")
    print(f"角色：{role}")
    print(f"有效期至：{expires_at}")
    print("配对码只显示一次，请立即在客户端输入。")
    return 0


def _invite_code(settings: Settings, ttl: int, user_id: str | None, invited_email: str | None) -> int:
    conn = connect(settings.db_path)
    try:
        code, expires_at = issue_invite(
            conn, ttl_seconds=ttl, user_id=user_id, invited_email=invited_email,
        )
    except ValueError as exc:
        print(str(exc))
        return 1
    finally:
        conn.close()
    print(f"注册邀请：{code}")
    print(f"有效期至：{expires_at}")
    if user_id:
        print(f"用于认领已有用户：{user_id}，原有设备与资料将保留。")
    if invited_email:
        print(f"绑定邮箱：{invited_email.strip().lower()}（注册时必须使用此邮箱）。")
    print("邀请只显示一次；注册成功后失效。请通过可信渠道交给目标用户。")
    return 0


def _revoke_invite(settings: Settings, invite_code: str) -> int:
    conn = connect(settings.db_path)
    try:
        revoked = revoke_invite(conn, invite_code)
    finally:
        conn.close()
    print("邀请码已撤销" if revoked else "邀请码不存在、已使用或已撤销")
    return 0 if revoked else 1


def _cleanup(settings: Settings) -> int:
    stats = cleanup(settings)
    print(json.dumps(stats, ensure_ascii=False, indent=2))
    return 0


def _stats(settings: Settings) -> int:
    conn = connect(settings.db_path)
    try:
        devices = conn.execute("SELECT COUNT(*) AS n FROM devices WHERE revoked=0").fetchone()["n"]
        recordings = conn.execute("SELECT COUNT(*) AS n FROM recordings").fetchone()["n"]
        jobs = {
            row["status"]: row["n"]
            for row in conn.execute("SELECT status, COUNT(*) AS n FROM jobs GROUP BY status")
        }
        notes = conn.execute("SELECT COUNT(*) AS n FROM notes").fetchone()["n"]
        audio_bytes = conn.execute(
            "SELECT COALESCE(SUM(size_bytes), 0) AS n FROM recordings "
            "WHERE audio_path IS NOT NULL AND audio_deleted_at IS NULL"
        ).fetchone()["n"]
        usage = shutil.disk_usage(settings.data_dir)
    finally:
        conn.close()
    print(
        json.dumps(
            {
                "data_dir": str(settings.data_dir),
                "devices": devices,
                "recordings": recordings,
                "jobs": jobs,
                "notes": notes,
                "audio_bytes": audio_bytes,
                "audio_human": human_bytes(audio_bytes),
                "disk_free_bytes": usage.free,
            },
            ensure_ascii=False,
            indent=2,
        )
    )
    return 0


def _list_devices(settings: Settings) -> int:
    conn = connect(settings.db_path)
    try:
        rows = conn.execute(
            "SELECT id, name, role, revoked, created_at, last_seen_at "
            "FROM devices ORDER BY created_at DESC"
        ).fetchall()
    finally:
        conn.close()
    for row in rows:
        print(
            f"{row['id']}  {row['role']:5s}  revoked={row['revoked']}  "
            f"{row['name']}  last_seen={row['last_seen_at']}"
        )
    return 0


def _publish_apk(settings: Settings, args: argparse.Namespace) -> int:
    try:
        meta = publish_apk(
            settings,
            args.apk,
            args.version_code,
            args.version_name,
            args.changelog,
        )
    except ReleaseError as exc:
        print(f"发布失败：{exc}")
        return 1
    print(json.dumps(meta, ensure_ascii=False, indent=2))
    return 0


def _revoke(settings: Settings, device_id: str) -> int:
    conn = connect(settings.db_path)
    try:
        ok = revoke_device(conn, device_id)
    finally:
        conn.close()
    print("已撤销" if ok else "设备不存在或已撤销")
    return 0 if ok else 1


def main() -> int:
    parser = argparse.ArgumentParser(description="聆序云端运维工具")
    sub = parser.add_subparsers(dest="command", required=True)

    sub.add_parser("init-db", help="初始化数据库")
    pair = sub.add_parser("pair-code", help="生成一次性配对码")
    pair.add_argument("--role", choices=["phone", "pc"], default="phone")
    pair.add_argument("--ttl", type=int, default=600, help="有效期秒数")
    pair.add_argument("--user-id", default=LEGACY_USER_ID, help="绑定的已有用户ID")
    invite = sub.add_parser("invite-code", help="生成一次性账号注册邀请")
    invite.add_argument("--ttl", type=int, default=86400, help="有效期秒数（60秒至7天）")
    invite.add_argument("--email", help="绑定目标邮箱；填写后注册时必须使用此邮箱")
    invite.add_argument("--claim-user", help="认领尚无登录身份的已有用户，例如 legacy-owner")
    revoke = sub.add_parser("revoke-invite", help="撤销尚未使用的邀请码")
    revoke.add_argument("invite_code", help="要撤销的邀请码")
    sub.add_parser("cleanup", help="执行保留策略清理")
    sub.add_parser("stats", help="查看统计")
    sub.add_parser("list-devices", help="列出设备")
    revoke = sub.add_parser("revoke-device", help="撤销设备令牌")
    revoke.add_argument("device_id")
    publish = sub.add_parser("publish-apk", help="发布安卓安装包供客户端更新")
    publish.add_argument("apk")
    publish.add_argument("--version-code", type=int, required=True)
    publish.add_argument("--version-name", required=True)
    publish.add_argument("--changelog", default="")

    args = parser.parse_args()
    settings = _settings()
    if args.command == "init-db":
        print(f"数据库已初始化：{settings.db_path}")
        return 0
    if args.command == "pair-code":
        return _pair_code(settings, args.role, args.ttl, args.user_id)
    if args.command == "invite-code":
        return _invite_code(settings, args.ttl, args.claim_user, args.email)
    if args.command == "revoke-invite":
        return _revoke_invite(settings, args.invite_code)
    if args.command == "cleanup":
        return _cleanup(settings)
    if args.command == "stats":
        return _stats(settings)
    if args.command == "list-devices":
        return _list_devices(settings)
    if args.command == "revoke-device":
        return _revoke(settings, args.device_id)
    if args.command == "publish-apk":
        return _publish_apk(settings, args)
    parser.error("未知命令")
    return 2


if __name__ == "__main__":
    raise SystemExit(main())
