"""Read only visible text of explicitly selected Windows Weixin chat windows."""
from __future__ import annotations

import os
import time
from collections import deque
from dataclasses import dataclass, field
from datetime import datetime, timedelta, timezone
from hashlib import sha256

_WINDOW = 'mmui::ChatSingleWindow'
_TEXT = 'mmui::ChatTextItemView'
_TTL = 1800
_LIMIT = 200
_ZONE = timezone(timedelta(hours=8))


class Unavailable(Exception):
    """Fixed diagnostics only. No underlying exception strings or chat text."""


def _extract(root, title, bound, executable):
    matches = root.children(class_name=_WINDOW, title=title)
    if len(matches) != 1:
        raise Unavailable('找不到唯一的同名独立聊天窗口')
    window = matches[0]
    key = (window.process_id, window.handle)
    if not all(key) or (bound is not None and key != bound):
        raise Unavailable('窗口已更换，请重新启动补采')
    if executable(key[0]).lower() != 'weixin.exe':
        raise Unavailable('无法确认微信进程')

    def verify():
        if (window.class_name != _WINDOW or window.name != title or not window.visible
                or (window.process_id, window.handle) != key):
            raise Unavailable('独立窗口不可见或已变化')

    verify()
    lists = [item for item in window.descendants(control_type='List')
             if item.name in ('消息', '訊息', 'Messages') and item.visible]
    if len(lists) != 1:
        raise Unavailable('微信未公开唯一的消息列表，请检查窗口及版本')
    rows = []
    for item in lists[0].children(control_type='ListItem'):
        if item.class_name != _TEXT or not item.visible:
            continue
        text = ' '.join(item.name.splitlines()).strip()
        if not text:
            continue
        rid = item.runtime_id
        if not rid:
            raise Unavailable('消息缺少界面编号，无法可靠区分重放')
        rows.append((tuple(rid), text))
    verify()
    return key, rows


def _read(title, bound):
    if os.name != 'nt':
        raise Unavailable('仅支持 Windows 桌面微信')
    try:
        import pythoncom
        import win32api
        import win32process
        from pywinauto.uia_element_info import UIAElementInfo
    except ImportError:
        raise Unavailable('缺少可选依赖 pywinauto 0.6.9') from None

    def executable(pid):
        # PROCESS_QUERY_LIMITED_INFORMATION, only to verify the owning executable.
        handle = win32api.OpenProcess(0x1000, False, pid)
        try:
            return os.path.basename(win32process.GetModuleFileNameEx(handle, 0))
        finally:
            handle.Close()

    pythoncom.CoInitializeEx(pythoncom.COINIT_MULTITHREADED)
    try:
        return _extract(UIAElementInfo(), title, bound, executable)
    finally:
        pythoncom.CoUninitialize()


@dataclass
class Watch:
    titles: tuple[str, ...]
    started: float = field(default_factory=time.monotonic)
    windows: dict = field(default_factory=dict)
    seen: dict = field(default_factory=dict)
    lines: deque = field(default_factory=lambda: deque(maxlen=_LIMIT))
    dropped: int = 0

    def expired(self):
        return time.monotonic() - self.started >= _TTL

    def sample(self):
        stamp = datetime.now(_ZONE).strftime('%H:%M:%S')
        statuses = []
        initial = not self.windows
        for index, title in enumerate(self.titles, 1):
            if not initial and index not in self.windows:
                statuses.append(f'窗口{index} 未绑定，请重新启动补采')
                continue
            try:
                key, rows = _read(title, self.windows.get(index))
            except Unavailable as exc:
                statuses.append(f'窗口{index} 暂停，{exc}')
                continue
            except Exception:
                statuses.append(f'窗口{index} 暂停，读取失败，请检查微信版本和窗口状态')
                continue
            self.windows[index] = key
            current = set()
            for rid, text in rows:
                mark = (rid, sha256(text.encode('utf-8', errors='replace')).digest())
                current.add(mark)
                if mark in self.seen.get(index, ()):
                    continue
                if len(text) > 8192:
                    text = text[:8192] + '（文字已截断）'
                if len(self.lines) == _LIMIT:
                    self.dropped += 1
                self.lines.append(f'电脑微信·窗口{index}（{stamp}看到，发送时间与作者待核实） {text}')
            self.seen[index] = current
            statuses.append(f'窗口{index} 本次可见 {len(rows)} 条文字')
        limit = f'，已挤出 {self.dropped} 条' if self.dropped else ''
        return f'{stamp} 暂存 {len(self.lines)} 条{limit}。' + '。'.join(statuses)


def start(names):
    titles = tuple(dict.fromkeys(x.strip() for x in (names or '').splitlines() if x.strip()))
    if not 1 <= len(titles) <= 5 or any('*' in t or '\x00' in t or len(t) > 200 for t in titles):
        return None, '请逐行填写 1 至 5 个独立聊天窗口的完整标题，每个最多 200 字，不支持通配符。'
    box = Watch(titles)
    status = box.sample()
    if not box.windows:
        return None, '未启动。' + status
    return box, status


def tick(box):
    if not box or box.expired():
        return None, '补采已停止，缓存已清空。已放入编辑区的文字可继续核对。'
    return box, box.sample()


def snapshot(box):
    if not box or box.expired():
        return ''
    return '\n'.join(box.lines)
