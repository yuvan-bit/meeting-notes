"""One-way Linux desktop notification input for the existing phone todo list.

Run as meeting:meeting-wechat with a systemd-owned RuntimeDirectory (0750).
Only short suggestions are kept. No phone credentials or chat batch is created.
"""
from __future__ import annotations

import json
import os
import re
import socket
import sqlite3
import struct
import time
from contextlib import closing
from pathlib import Path

from .chat_common import apply_todo_create, normalize_text, normalized_key, text_hash
from .config import Settings, _bool_env, _int_env
from .db import LEGACY_USER_ID
from .schemas import ChatActionCreate
from .utils import parse_iso

SOCKET_PATH = Path('/run/meeting-wechat-inbox/relay.sock')
PEER = 'meeting-wechat'
MAX_LINE = 65536
_ACTION = re.compile(
    r'提交|上交|补交|交.{0,6}(报告|表|作业|材料)|作业|请.{0,16}(查|看|交|带|到|发|联系|处理)|'
    r'通知|截止|确认|回复|接龙|报名|预约|报到|签到|签到表|登记|填写|填报|上传|打印|反馈|'
    r'缴费|领取|携带|参加|出席|集合|培训|值班|考试|答辩|开会|到场|汇报|选课|上课|'
    r'更正|改到|改为|变更|延期|推迟|调整|改期|换教室|取消|停课|补课|调课|立刻|紧急|速回'
)
_HIDDEN = re.compile(
    r'(?:[^:]{1,40}:\s*)?(?:(?:你?收到(?:了)?|有)?(?:一|[0-9]+)?\s*条?新消息[。!]?'
    r'|\[(?:图片|语音|视频|文件|动画表情)\])'
)


def _source(db: sqlite3.Connection, title: str, stamp: int) -> str | None:
    key = normalized_key(title)
    matches = []
    for source in db.execute(
        "SELECT * FROM chat_sources WHERE app='wechat' AND provider='android_notifications' AND user_id=?",
        (LEGACY_USER_ID,),
    ):
        aliases = json.loads(source['aliases_json'])
        if key == source['normalized_title'] or any(key == normalized_key(a) for a in aliases):
            matches.append(source)
    # A disabled title sharing an alias is still an ambiguous grant.
    if len(matches) != 1 or not matches[0]['enabled']:
        return None
    if stamp < int(parse_iso(matches[0]['created_at']).timestamp()):
        return None
    return matches[0]['id']


def _duplicate(db: sqlite3.Connection, source: str, body: str, stamp: int) -> bool:
    # Compare full notification text when available. Don't merge two senders, dates
    # or changes that merely share a prefix. Include closed and dismissed todos.
    rows = db.execute(
        "SELECT m.text, m.sender FROM chat_messages m JOIN todo_message_refs r "
        "ON m.device_id=r.device_id AND m.client_msg_id=r.client_msg_id "
        "WHERE m.source_id=? AND ABS(strftime('%s',m.captured_at)-?)<=120",
        (source, stamp),
    )
    for row in rows:
        text = normalize_text(row['text'])
        sender = normalize_text(row['sender'] or '')
        if body == text or (sender and body in (f'{sender}: {text}', f'{sender}:{text}')):
            return True
    return db.execute(
        "SELECT 1 FROM todos WHERE source_id=? AND evidence=? "
        "AND ABS(strftime('%s',created_at)-?)<=120 LIMIT 1",
        (source, body, stamp),
    ).fetchone() is not None


def ingest(settings: Settings, item: object) -> str:
    if not settings.chat_enabled or not isinstance(item, dict):
        return 'ignored'
    if set(item) == {'check_title'}:
        title = item['check_title']
        if (not isinstance(title, str) or not 1 <= len(title) <= 200 or
                re.search(r'[\x00-\x1f\x7f\ud800-\udfff]', title) or not normalize_text(title)):
            return 'ignored'
        with closing(sqlite3.connect(settings.db_path.resolve().as_uri() + '?mode=ro', uri=True, timeout=0.3)) as db:
            db.row_factory = sqlite3.Row
            return 'allowed' if _source(db, title, int(time.time())) else 'ignored'
    if set(item) != {'event_id', 'title', 'body', 'timestamp'}:
        return 'ignored'
    event, title, body, stamp = (item[k] for k in ('event_id', 'title', 'body', 'timestamp'))
    if (not isinstance(event, str) or not re.fullmatch('[0-9a-f]{32}', event)
            or not isinstance(title, str) or not isinstance(body, str) or type(stamp) is not int
            or not -60 <= int(time.time()) - stamp < min(settings.chat_raw_retention_hours, 24) * 3600
            or not 1 <= len(title) <= 200 or not 1 <= len(body) <= settings.chat_message_max_chars
            or re.search(r'[\x00-\x1f\x7f\ud800-\udfff]', title)
            or re.search(r'[\x00\ud800-\udfff]', body)):
        return 'ignored'
    body = normalize_text(body)
    if (not normalize_text(title) or not _ACTION.search(body) or _HIDDEN.fullmatch(body)
            or len(body) > settings.chat_message_max_chars):
        return 'ignored'
    # mode=rw makes an incorrect deployment fail closed instead of creating an
    # empty production database. All tests and inserts share one write lock.
    uri = settings.db_path.resolve().as_uri() + '?mode=rw'
    with closing(sqlite3.connect(uri, uri=True, timeout=2)) as db, db:
        db.row_factory = sqlite3.Row
        db.execute('PRAGMA foreign_keys=ON')
        db.execute('BEGIN IMMEDIATE')
        source = _source(db, title, stamp)
        if not source:
            return 'ignored'
        if _duplicate(db, source, body, stamp):
            return 'duplicate'
        action = ChatActionCreate(
            action='create', client_todo_id='wx_' + event + '_' + text_hash(body)[:32],
            title=body[:100], evidence=body[:200],
            detail='Linux 微信通知补采。请核对原文、本人是否需要办理以及实际截止时间。',
            assignee='unknown', for_me=False, owner_confidence=0.0, confidence=0.0,
        )
        todo_id, _ = apply_todo_create(
            db, settings, device_id=None, source_id=source, batch_id=None, action=action,
        )
        return 'accepted' if todo_id else 'duplicate'


def _peer_uid(conn: socket.socket) -> int:
    cred = struct.Struct('iII')
    return cred.unpack(conn.getsockopt(socket.SOL_SOCKET, socket.SO_PEERCRED, cred.size))[1]


def handle(conn: socket.socket, settings: Settings, uid: int) -> None:
    conn.settimeout(3)
    try:
        if _peer_uid(conn) != uid:
            return
        with conn.makefile('rb') as stream:
            line = stream.readline(MAX_LINE + 1)
        if len(line) > MAX_LINE or not line.endswith(b'\n'):
            status = 'ignored'
        else:
            status = ingest(settings, json.loads(line.decode('utf-8')))
    except (ValueError, RecursionError):
        status = 'ignored'
    except Exception:
        # Do not log errors which may contain the raw socket payload.
        status = 'error'
    conn.sendall((json.dumps({'status': status}) + '\n').encode('ascii'))


def main() -> None:
    import pwd

    uid = pwd.getpwnam(PEER).pw_uid
    if uid == 0 or uid == os.geteuid():
        raise RuntimeError('Invalid relay account')
    # Do not load or generate a pairing secret, or initialize a new control plane.
    settings = Settings.create(
        os.environ.get('MEETING_DATA_DIR', '/var/lib/meeting-notes'),
        chat_enabled=_bool_env('MEETING_CHAT_ENABLED', True),
        chat_raw_retention_hours=max(1, _int_env('MEETING_CHAT_RAW_RETENTION_HOURS', 24)),
        chat_message_max_chars=max(100, _int_env('MEETING_CHAT_MESSAGE_MAX_CHARS', 4000)),
        todo_evidence_max_chars=max(20, _int_env('MEETING_TODO_EVIDENCE_MAX_CHARS', 200)),
        todo_title_max_chars=max(20, _int_env('MEETING_TODO_TITLE_MAX_CHARS', 200)),
        todo_detail_max_chars=max(50, _int_env('MEETING_TODO_DETAIL_MAX_CHARS', 1000)),
    )
    if not settings.chat_enabled or not settings.db_path.is_file():
        raise RuntimeError('Chat disabled or control plane unavailable')
    os.umask(0o077)
    with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as listener:
        if SOCKET_PATH.is_socket() and SOCKET_PATH.lstat().st_uid == os.geteuid():
            SOCKET_PATH.unlink()
        listener.bind(str(SOCKET_PATH))
        SOCKET_PATH.chmod(0o660)
        listener.listen(16)
        while True:
            conn, _ = listener.accept()
            with conn:
                try:
                    handle(conn, settings, uid)
                except OSError:
                    pass  # sender disconnected, retrying the same event is safe


if __name__ == '__main__':
    main()
