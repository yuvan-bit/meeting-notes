import sys
import threading
from types import SimpleNamespace

from app import wecom_inbox as inbox


def frame(mid='m1', group='classroom', user='student-a', text='课表\n周三更新', **kwargs):
    return {'body': {'msgid': mid, 'chattype': 'group', 'chatid': group,
                     'from': {'userid': user}, 'msgtype': 'text', 'text': {'content': text},
                     'create_time': 1704067200, **kwargs}}


def test_filters_and_masks_sources(monkeypatch):
    box = inbox._Inbox({'classroom'}, {'student-a'})
    monkeypatch.setattr(inbox, '_active', box)
    for rejected in (None, {}, frame(mid=''), frame(group='another'), frame(chattype='other'),
                     frame(chattype='single', user='other'), frame(msgtype='image'), frame(text=None)):
        box.receive(rejected)
    assert inbox.snapshot() == ''
    box.receive(frame())
    box.receive(frame(text='重放'))
    box.receive(frame(mid='m2', chattype='single', create_time=1704067200000))
    lines = inbox.snapshot().splitlines()
    assert len(lines) == 2
    assert all(x.startswith('2024-01-01 08:00:00') and x.endswith('课表 周三更新') for x in lines)
    assert '私聊' in lines[1] and '群' in lines[0]
    assert 'classroom' not in inbox.snapshot() and 'student-a' not in inbox.snapshot()


def test_memory_bound_and_expiration(monkeypatch):
    box = inbox._Inbox({'classroom'}, set())
    monkeypatch.setattr(inbox, '_active', box)
    monkeypatch.setattr(inbox, 'time', SimpleNamespace(monotonic=lambda: 0))
    for i in range(201):
        box.receive(frame(str(i), create_time=None))
    assert len(inbox.snapshot().splitlines()) == 200 and '0' not in box.lines
    assert '发送时间未知' in inbox.snapshot()
    monkeypatch.setattr(inbox, 'time', SimpleNamespace(monotonic=lambda: 1800))
    assert inbox.snapshot() == '' and not box.lines


def test_missing_config_or_optional_sdk(monkeypatch):
    env = {}
    monkeypatch.setattr(inbox, 'os', SimpleNamespace(getenv=env.get))
    monkeypatch.setitem(sys.modules, 'aibot', None)
    assert '未启动' in inbox.start()
    env['WECOM_ALLOWED_CHATS'] = '*'
    assert '不支持通配符' in inbox.start()
    env['WECOM_ALLOWED_CHATS'] = 'classroom'
    assert 'WECOM_BOT_ID' in inbox.start()
    env.update(WECOM_BOT_ID='demo', WECOM_BOT_SECRET='demo-key')
    assert '可选依赖' in inbox.start()
    assert inbox.snapshot() == ''


def test_start_and_stop_are_explicit_and_idempotent(monkeypatch):
    ready = threading.Event()
    disconnected = threading.Event()
    events = {}

    class Client:
        def __init__(self, options):
            assert options.bot_id == 'demo' and options.secret == 'demo-key'

        def on(self, event, callback):
            events[event] = callback

        async def connect(self):
            events['authenticated']()
            events['message.text'](frame())
            ready.set()

        def disconnect(self):
            disconnected.set()

    env = dict(WECOM_ALLOWED_CHATS='classroom, club', WECOM_BOT_ID='demo', WECOM_BOT_SECRET='demo-key')
    monkeypatch.setattr(inbox, 'os', SimpleNamespace(getenv=env.get))
    monkeypatch.setitem(sys.modules, 'aibot', SimpleNamespace(WSClient=Client, WSClientOptions=SimpleNamespace))
    assert inbox.snapshot() == '' and not events
    try:
        assert 'demo-key' not in inbox.start()
        assert ready.wait(timeout=2)
        assert '已连接' in inbox.start() and '周三更新' in inbox.snapshot()
        events['error'](Exception('demo-key'))
        assert 'demo-key' not in inbox.status()
    finally:
        inbox.stop()
    assert disconnected.is_set()
    events['message.text'](frame(mid='late'))
    assert inbox.snapshot() == '' and '已停止' in inbox.stop()
