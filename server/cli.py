from __future__ import annotations

import argparse
import json
import shutil

from .app_update import ReleaseError, publish_apk
from .accounts import (
    MAX_INVITE_BATCH, MAX_INVITE_USES, issue_invites, list_all_invites,
    revoke_invite, revoke_invite_by_id,
)
from .cleanup import cleanup
from .config import Settings
from .db import LEGACY_USER_ID, connect, init_db
from .pairing import issue_pairing_code, revoke_device
from .daily_briefing import init_daily_briefings, list_briefings, run_daily_briefing
from .processing import init_processing
from .utils import human_bytes


def _settings() -> Settings:
    settings = Settings.from_env()
    settings.ensure_dirs()
    init_db(settings.db_path)
    init_processing(settings.db_path)
    init_daily_briefings(settings.db_path)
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


def _invite_code(
    settings: Settings, ttl: int, user_id: str | None, invited_email: str | None,
    max_uses: int = 1, count: int = 1, note: str | None = None,
) -> int:
    if not 1 <= count <= MAX_INVITE_BATCH:
        print(f"批量数量必须为 1 至 {MAX_INVITE_BATCH}")
        return 1
    if not 1 <= max_uses <= MAX_INVITE_USES:
        print(f"每码可用次数必须为 1 至 {MAX_INVITE_USES}")
        return 1
    if (invited_email or user_id) and (count != 1 or max_uses != 1):
        print("绑定邮箱或认领用户的邀请只能生成 1 个且只能使用 1 次")
        return 1
    conn = connect(settings.db_path)
    try:
        issued = issue_invites(
            conn, count=count, ttl_seconds=ttl, user_id=user_id, invited_email=invited_email,
            max_uses=max_uses, note=note,
        )
    except ValueError as exc:
        print(str(exc))
        return 1
    finally:
        conn.close()
    for index, (code, expires_at) in enumerate(issued, start=1):
        prefix = f"注册邀请 {index}/{count}" if count > 1 else "注册邀请"
        print(f"{prefix}：{code}")
        print(f"有效期至：{expires_at}")
    if max_uses > 1:
        print(f"每码可注册：{max_uses} 人（用完或撤销后失效）。")
    if user_id:
        print(f"用于认领已有用户：{user_id}，原有设备与资料将保留。")
    if invited_email:
        print(f"绑定邮箱：{invited_email.strip().lower()}（注册时必须使用此邮箱）。")
    if note:
        print(f"备注：{note.strip()}")
    print("邀请只显示一次；请通过可信渠道交给目标用户。")
    return 0


def _list_invites(settings: Settings, limit: int) -> int:
    conn = connect(settings.db_path)
    try:
        rows = list_all_invites(conn, limit)
    finally:
        conn.close()
    if not rows:
        print("暂无邀请码记录")
        return 0
    for row in rows:
        owner = f"user:{row['creator_user_id']}" if row["creator_user_id"] else "admin"
        extras = []
        if row["note"]:
            extras.append(f"note={row['note']}")
        if row["email_bound"]:
            extras.append("email_bound=yes")
        if row["claim_user_id"]:
            extras.append(f"claim_user={row['claim_user_id']}")
        suffix = ("  " + "  ".join(extras)) if extras else ""
        print(
            f"{row['id']}  {row['status']:8s}  used={row['used_count']}/{row['max_uses']}  "
            f"owner={owner}  expires={row['expires_at']}  created={row['created_at']}{suffix}"
        )
    return 0


def _revoke_invite(settings: Settings, invite_code: str | None, invite_id: str | None) -> int:
    conn = connect(settings.db_path)
    try:
        revoked = (
            revoke_invite_by_id(conn, invite_id) if invite_id else revoke_invite(conn, invite_code or "")
        )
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


def _briefing_generate(settings: Settings, day: str | None) -> int:
    result = run_daily_briefing(settings, day=day)
    if result.get("ok"):
        print(f"每日简报已生成：{result['day']} · {result['headline']}")
        print(
            f"条目 {result['item_count']} 条，来源 {result['source_count']} 类；"
            f"新闻源成功 {result.get('feeds_ok', 0)} 个、失败 {result.get('feeds_failed', 0)} 个。"
        )
        return 0
    print(f"每日简报生成失败：{result.get('error_code')}（日期 {result.get('day')}）")
    if result.get("retry"):
        print("该错误会在冷却后自动重试。")
    return 1


def _briefing_list(settings: Settings, limit: int) -> int:
    conn = connect(settings.db_path)
    try:
        rows = list_briefings(conn, limit)
    finally:
        conn.close()
    if not rows:
        print("暂无每日简报")
        return 0
    for row in rows:
        print(
            f"{row['date']}  {row['headline']}  "
            f"({row['item_count']} 条，生成于 {row['generated_at']})"
        )
    return 0


def main() -> int:
    parser = argparse.ArgumentParser(description="聆序云端运维工具")
    sub = parser.add_subparsers(dest="command", required=True)

    sub.add_parser("init-db", help="初始化数据库")
    pair = sub.add_parser("pair-code", help="生成一次性配对码")
    pair.add_argument("--role", choices=["phone", "pc"], default="phone")
    pair.add_argument("--ttl", type=int, default=600, help="有效期秒数")
    pair.add_argument("--user-id", default=LEGACY_USER_ID, help="绑定的已有用户ID")
    invite = sub.add_parser("invite-code", help="生成账号注册邀请码（可批量、可限次）")
    invite.add_argument("--ttl", type=int, default=86400, help="有效期秒数（60秒至7天）")
    invite.add_argument("--email", help="绑定目标邮箱；填写后注册时必须使用此邮箱")
    invite.add_argument("--claim-user", help="认领尚无登录身份的已有用户，例如 legacy-owner")
    invite.add_argument("--uses", type=int, default=1,
                        help=f"每个邀请码最多可注册人数（1至{MAX_INVITE_USES}，默认1）")
    invite.add_argument("--count", type=int, default=1,
                        help=f"一次生成的邀请码数量（1至{MAX_INVITE_BATCH}，默认1）")
    invite.add_argument("--note", help="管理备注（最多80字符，不参与注册校验）")
    list_invites = sub.add_parser("list-invites", help="列出近期邀请码状态（不显示明文）")
    list_invites.add_argument("--limit", type=int, default=50, help="最多显示条数（1至200）")
    revoke = sub.add_parser("revoke-invite", help="撤销仍有可用次数的邀请码")
    revoke.add_argument("invite_code", nargs="?", help="要撤销的邀请码")
    revoke.add_argument("--id", dest="invite_id", help="按邀请记录 ID 撤销（管理员查看列表后使用）")
    sub.add_parser("cleanup", help="执行保留策略清理")
    sub.add_parser("stats", help="查看统计")
    sub.add_parser("list-devices", help="列出设备")
    revoke = sub.add_parser("revoke-device", help="撤销设备令牌")
    revoke.add_argument("device_id")
    briefing = sub.add_parser("briefing-generate", help="立即生成指定日期的每日简报（默认今天）")
    briefing.add_argument("--date", help="简报日期 YYYY-MM-DD（北京时间），默认当天")
    briefing_list = sub.add_parser("briefing-list", help="列出最近的每日简报")
    briefing_list.add_argument("--limit", type=int, default=14, help="最多显示条数（1至30）")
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
        return _invite_code(
            settings, args.ttl, args.claim_user, args.email,
            max_uses=args.uses, count=args.count, note=args.note,
        )
    if args.command == "list-invites":
        return _list_invites(settings, args.limit)
    if args.command == "revoke-invite":
        if not args.invite_code and not args.invite_id:
            parser.error("revoke-invite 需要邀请码或 --id")
        return _revoke_invite(settings, args.invite_code, args.invite_id)
    if args.command == "cleanup":
        return _cleanup(settings)
    if args.command == "stats":
        return _stats(settings)
    if args.command == "list-devices":
        return _list_devices(settings)
    if args.command == "revoke-device":
        return _revoke(settings, args.device_id)
    if args.command == "briefing-generate":
        return _briefing_generate(settings, args.date)
    if args.command == "briefing-list":
        return _briefing_list(settings, args.limit)
    if args.command == "publish-apk":
        return _publish_apk(settings, args)
    parser.error("未知命令")
    return 2


if __name__ == "__main__":
    raise SystemExit(main())
