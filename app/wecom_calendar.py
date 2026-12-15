"""Read-only snapshot of timed WeCom calendar occurrences for local comparison.

Source: WecomTeam/wecom-unified, references/wecomcli-calendar-agenda.md.
The caller owns the snapshots. Never infer a recurrence or copy attendees/notes.
"""
from __future__ import annotations

import json
import shutil
import subprocess
from datetime import date, datetime, timedelta
from pathlib import Path


def window(monday: str, weeks: int) -> tuple[str, str]:
    """Inclusive start and end dates of the requested semester."""
    if type(weeks) not in (int, float) or not 1 <= weeks <= 53 or int(weeks) != weeks:
        raise ValueError("学期周数应为 1 至 53 的整数")
    try:
        first = date.fromisoformat((monday or "").strip())
        if first.weekday():
            raise ValueError
        last = first + timedelta(days=7 * int(weeks) - 1)
    except (OverflowError, ValueError) as exc:
        raise ValueError("请填写第一教学周的周一，格式为 YYYY-MM-DD") from exc
    return first.isoformat(), last.isoformat()


def _cli() -> list[str]:
    path = shutil.which("wecom-cli")
    if not path:
        raise ValueError("未找到官方 wecom-cli。请在本机安装并授权日程读取，或使用课表文件。")
    # Avoid command-shell quoting of JSON for the Windows npm shim.
    if Path(path).suffix.lower() in (".cmd", ".bat", ".ps1"):
        script = Path(path).parent / "node_modules/@wecom/cli/bin/wecom.js"
        node = shutil.which("node")
        if not node or not script.is_file():
            raise ValueError("找不到官方 @wecom/cli 入口或 Node.js，请检查本机安装。")
        return [node, str(script)]
    return [path]


def _query(cli: list[str], start: date, end: date) -> list[dict]:
    args = {"begin_time": f"{start} 00:00:00", "end_time": f"{end} 23:59:59"}
    try:
        result = subprocess.run(
            [*cli, "calendar", "schedules", "list", "--json", json.dumps(args)],
            stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
            timeout=30, check=False, creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
        )
    except subprocess.TimeoutExpired:
        raise ValueError("企微日程读取超时，请检查网络后重试。") from None
    except OSError:
        raise ValueError("无法启动 wecom-cli，请检查安装。") from None
    if result.returncode:
        raise ValueError("企微日程读取失败，请检查官方 CLI 登录、日程授权及网络。")
    try:
        data = json.loads(result.stdout)
    except (ValueError, UnicodeError):
        raise ValueError("企微返回的内容不是有效 JSON，请检查官方 CLI 版本与授权。") from None
    if not isinstance(data, dict) or data.get("errcode", 0) != 0:
        raise ValueError("企微没有返回有效日程，请检查授权和 CLI 版本。")
    entries = data.get("schedule_list")
    if not isinstance(entries, list) or data.get("schedule_list_count", len(entries)) != len(entries):
        raise ValueError("企微日程格式或条数不符，已停止本次核对。")
    return entries


def _events(entries: list[dict], start: date, end: date) -> list[dict]:
    # Series exceptions identify the old occurrence; the replacement, when
    # returned, has its own schedule_id and real start/end timestamps.
    excluded = set()
    present = {e["schedule_id"] for e in entries}
    for entry in entries:
        for ex in (entry.get("repeat_rule") or {}).get("exception") or []:
            if ex.get("flag") == 2048 or ex.get("except_schedule_id") in present:
                excluded.add((entry["schedule_id"], ex["begin_time"]))
    rows = {}
    for entry in entries:
        if entry.get("is_all_day") or (entry["schedule_id"], entry["begin_time"]) in excluded:
            continue
        try:
            begin, finish = (datetime.strptime(entry[k], "%Y-%m-%d %H:%M:%S") for k in ("begin_time", "end_time"))
        except ValueError:
            raise ValueError("企微日程时间格式无法识别。") from None
        if begin.date() != finish.date() or not start <= begin.date() <= end:
            continue
        zone = entry.get("timezone") or {}
        if zone.get("timezone_offset", 28800) != 28800 or (
            "timezone_offset" not in zone and zone.get("timezone_id") not in (None, "", "Asia/Shanghai")
        ):
            raise ValueError("当前课表仅核对北京时间，企微包含其他时区，请先手动确认。")
        title = " ".join(entry["subject"].split())
        if not title or finish.strftime("%H:%M") <= begin.strftime("%H:%M"):
            raise ValueError("企微存在缺少标题或时间无效的日程，请先核对。")
        room = entry.get("location") or (entry.get("meeting_room") or {}).get("meeting_room_name") or ""
        row = dict(title=title, date=begin.date().isoformat(), start=begin.strftime("%H:%M"),
                   end=finish.strftime("%H:%M"), location=" ".join(room.split()), teacher="",
                   week=(begin.date() - start).days // 7 + 1)
        rows[tuple(row.values())] = row
    return sorted(rows.values(), key=lambda r: (r["date"], r["start"], r["end"], r["title"]))


def fetch(monday: str, weeks: int) -> list[dict]:
    start, end = map(date.fromisoformat, window(monday, weeks))
    cli = _cli()
    entries = []
    cursor = start
    while cursor <= end:
        until = min(end, cursor + timedelta(days=27))
        entries.extend(_query(cli, cursor, until))
        cursor = until + timedelta(days=1)
    try:
        return _events(entries, start, end)
    except (KeyError, TypeError, AttributeError):
        raise ValueError("企微日程字段不完整，无法可靠核对。") from None


def changes(previous: list[dict], current: list[dict]) -> list[str]:
    """Compare snapshots for the same window. A missing entry does not prove cancellation."""
    def keys(rows):
        return {(r["date"], r["start"], r["end"], r["title"], r["location"]) for r in rows}

    before, after = keys(previous), keys(current)
    return [f"{label}　{day} {start}–{end} {title} {room}".rstrip()
            for label, items in (("本次未见", before - after), ("本次新增", after - before))
            for day, start, end, title, room in sorted(items)]
