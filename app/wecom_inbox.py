"""Opt-in, local-only inbox for callbacks sent to an official WeCom smart bot."""
from __future__ import annotations

import asyncio
import hashlib
import os
import secrets
import threading
import time
from collections import OrderedDict
from datetime import datetime, timedelta, timezone

_TTL = 1800
_LIMIT = 200
_ZONE = timezone(timedelta(hours=8))
_lock = threading.RLock()
_active: _Inbox | None = None


class _Quiet:
    # The SDK debug logger would otherwise include message bodies.
    def debug(self, *args, **kwargs):
        pass

    info = warn = error = debug


def _ids(key: str) -> set[str]:
    return {s.strip() for s in os.getenv(key, '').replace('，', ',').split(',') if s.strip()}


def _stamp(body: dict) -> str:
    raw = body.get('create_time')
    try:
        value = int(raw)
        if value >= 10**12:
            value //= 1000
        if value > 0:
            return datetime.fromtimestamp(value, _ZONE).strftime('%Y-%m-%d %H:%M:%S')
    except (ValueError, TypeError, OSError, OverflowError):
        pass
    return datetime.now(_ZONE).strftime('%Y-%m-%d %H:%M:%S 接收，发送时间未知')


class _Inbox:
    def __init__(self, chats: set[str], users: set[str]):
        self.chats, self.users = chats, users
        self.salt = secrets.token_bytes(16)
        self.lines = OrderedDict()
        self.stopped = threading.Event()
        self.state = '正在连接企微机器人'
        self.worker = None

    def _alias(self, value: str) -> str:
        return hashlib.blake2s(value.encode(), key=self.salt, digest_size=4).hexdigest()

    def prune(self):
        while self.lines and next(iter(self.lines.values()))[0] <= time.monotonic() - _TTL:
            self.lines.popitem(last=False)

    def receive(self, frame):
        body = frame.get('body') if isinstance(frame, dict) else None
        if not isinstance(body, dict) or body.get('msgtype') != 'text':
            return
        msgid, chat, sender = body.get('msgid'), body.get('chatid'), body.get('from')
        user = sender.get('userid') if isinstance(sender, dict) else None
        if not all(isinstance(v, str) and v.strip() for v in (msgid, user)):
            return
        if body.get('chattype') == 'group' and isinstance(chat, str) and chat in self.chats:
            source = f'群{self._alias(chat)}·成员{self._alias(user)}'
        elif body.get('chattype') == 'single' and user in self.users:
            source = f'私聊{self._alias(user)}'
        else:
            return
        payload = body.get('text')
        content = payload.get('content') if isinstance(payload, dict) else None
        if not isinstance(content, str) or not content.strip():
            return
        line = ' '.join(content.splitlines()).strip()
        if len(line) > 8192:
            line = line[:8192] + '（文字已截断）'
        with _lock:
            self.prune()
            if self.stopped.is_set() or msgid in self.lines:
                return
            self.lines[msgid] = (time.monotonic(), f'{_stamp(body)} 企微机器人·{source} {line}')
            if len(self.lines) > _LIMIT:
                self.lines.popitem(last=False)

    async def listen(self, client_class, options):
        if self.stopped.is_set():
            return
        client = client_class(options)

        def state(label):
            def change(*args):
                self.state = label
            return change

        client.on('authenticated', state('企微机器人已连接'))
        client.on('disconnected', state('企微机器人已断开'))
        client.on('reconnecting', state('企微机器人正在重连'))
        client.on('error', state('企微连接异常，请检查配置和网络'))
        client.on('message.text', self.receive)
        connection = asyncio.create_task(client.connect())
        try:
            while not self.stopped.is_set():
                if connection.done():
                    connection.result()
                with _lock:
                    self.prune()
                await asyncio.sleep(0.2)
        finally:
            if not connection.done():
                connection.cancel()
            await asyncio.gather(connection, return_exceptions=True)
            client.disconnect()
            # SDK 1.0.2 schedules the socket close in a separate task.
            await asyncio.sleep(0.1)

    def run(self, client_class, options):
        try:
            asyncio.run(self.listen(client_class, options))
        except Exception:
            self.state = '企微连接失败，请检查配置和可选依赖后重启'
        finally:
            with _lock:
                self.stopped.set()
                self.lines.clear()


def start() -> str:
    """Start only on explicit user action. Group and direct grants are independent."""
    global _active
    with _lock:
        if _active and _active.worker.is_alive():
            return status()
        chats, users = _ids('WECOM_ALLOWED_CHATS'), _ids('WECOM_ALLOWED_USERS')
        if not (chats or users) or '*' in (chats | users):
            return '未启动，请明确设置 WECOM_ALLOWED_CHATS 或 WECOM_ALLOWED_USERS，不支持通配符。'
        bot = os.getenv('WECOM_BOT_ID', '').strip()
        secret = os.getenv('WECOM_BOT_SECRET', '').strip()
        if not bot or not secret:
            return '未启动，请在本机环境设置 WECOM_BOT_ID 和 WECOM_BOT_SECRET。'
        try:
            from aibot import WSClient, WSClientOptions
            options = WSClientOptions(bot_id=bot, secret=secret, logger=_Quiet())
        except (ImportError, TypeError):
            return '未启动，请安装可选依赖 wecom-aibot-python-sdk==1.0.2。'
        box = _Inbox(chats, users)
        box.worker = threading.Thread(target=box.run, args=(WSClient, options), daemon=True)
        box.worker.start()
        _active = box
        return status()


def status() -> str:
    with _lock:
        if not _active:
            return '企微机器人未启动。'
        _active.prune()
        return f'{_active.state} · 近 30 分钟暂存 {len(_active.lines)} 条文字，最多 200 条。'


def snapshot() -> str:
    with _lock:
        if not _active or _active.stopped.is_set():
            return ''
        _active.prune()
        return '\n'.join(text for _, text in _active.lines.values())


def stop() -> str:
    global _active
    with _lock:
        box = _active
        if box:
            box.stopped.set()
            box.lines.clear()
            box.state = '企微机器人正在停止'
    if box:
        box.worker.join(timeout=2)
        if box.worker.is_alive():
            return '企微收件箱已清空，正在断开连接。'
        with _lock:
            if _active is box:
                _active = None
    return '企微机器人已停止，本机收件箱已清空。'
