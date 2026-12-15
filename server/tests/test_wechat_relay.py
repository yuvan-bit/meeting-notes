import json
import os
import socket
import time
from concurrent.futures import ThreadPoolExecutor
from contextlib import closing
from dataclasses import replace

import pytest

from server import wechat_relay as relay
from server.chat_common import upsert_source
from server.db import connect
from .conftest import auth, pair
from .test_chat_flow import _message, _upload


def event(**updates):
    return {'event_id': 'a' * 32, 'title': '项目群', 'body': '张三：明天提交报告',
            'timestamp': int(time.time()), **updates}


def allow(settings, **overrides):
    with closing(connect(settings.db_path)) as db, db:
        return upsert_source(db, **{'title': '项目群', 'app': 'wechat', **overrides})['id']


def test_phone_receives_only_suggestion_and_retry_does_not_reopen(client, settings):
    phone = pair(client, settings)
    headers = auth(phone['token'])
    source = allow(settings, aliases=['项目组'])
    message = event(title='项目组')
    assert relay.ingest(settings, message) == 'accepted'
    todos = client.get('/api/v1/todos', headers=headers).json()['items']
    assert len(todos) == 1
    todo = todos[0]
    assert todo['source_id'] == source and todo['source_title'] == '项目群'
    assert todo['status'] == 'suggested' and not todo['for_me'] and todo['assignee'] == 'unknown'
    assert not todo['due_at'] and '明天提交报告' in todo['evidence']
    assert client.delete('/api/v1/todos/' + todo['id'], headers=headers).is_success
    assert relay.ingest(settings, message) == 'duplicate'
    assert not client.get('/api/v1/todos', headers=headers).json()['items']
    with closing(connect(settings.db_path)) as db:
        assert db.execute('SELECT count(*) FROM devices').fetchone()[0] == 1
        assert db.execute('SELECT created_by_device_id FROM todos').fetchone()[0] is None
        assert not db.execute('SELECT 1 FROM chat_messages').fetchone()
        assert not db.execute('SELECT 1 FROM chat_batches').fetchone()


def test_rejects_missing_disabled_ambiguous_and_unauthorized_source(settings):
    assert relay.ingest(settings, event()) == 'ignored'
    allow(settings, app='wecom')
    allow(settings, provider='manual')
    assert relay.ingest(settings, event()) == 'ignored'
    allow(settings, enabled=False)
    assert relay.ingest(settings, event()) == 'ignored'
    allow(settings, title='测试', aliases=['项目群'])
    assert relay.ingest(settings, event()) == 'ignored'
    allow(settings, enabled=True)
    assert relay.ingest(settings, event()) == 'ignored'
    assert relay.ingest(settings, event(title='测试(15人)')) == 'ignored'
    assert relay.ingest(replace(settings, chat_enabled=False), event(title='测试')) == 'ignored'
    assert relay.ingest(settings, event(title='测试', timestamp=int(time.time())-15)) == 'ignored'
    with closing(connect(settings.db_path)) as db:
        assert not db.execute('SELECT 1 FROM todos').fetchone()


@pytest.mark.parametrize('updates', [
    {'event_id': 'x' * 32}, {'body': '收到'}, {'body': '报名通知：你收到了3条新消息'},
    {'body': '作业：[图片]'}, {'body': '提交' * 2200}, {'body': '提交\x00测试'},
    {'title': '项目群\n'}, {'timestamp': 1}, {'timestamp': int(time.time())+3600},
    {'timestamp': 123.45}, {'title': None}, {'sender': '未知'}, {'body': '请查收\ud800'},
])
def test_invalid_and_empty_events(settings, updates):
    allow(settings)
    assert relay.ingest(settings, event(**updates)) == 'ignored'


def test_phone_task_precedes_relay_but_correction_survives(client, settings):
    phone = pair(client, settings)
    allow(settings)
    message = _message('明天提交报告', client_msg_id='msg')
    assert _upload(client, phone['token'], [message]).is_success
    assert client.post('/api/v1/todos', headers=auth(phone['token']), json={
        'title': '提交报告', 'source_client_msg_id': 'msg', 'evidence': '明天提交报告',
    }).is_success
    assert relay.ingest(settings, event()) == 'duplicate'
    assert relay.ingest(settings, event(body='张三：更正，后天提交报告')) == 'accepted'
    assert relay.ingest(settings, event(body='李四：明天提交报告', event_id='b'*32)) == 'accepted'
    assert relay.ingest(settings, event(body='李四：明天提交报告', event_id='c'*32)) == 'duplicate'
    with closing(connect(settings.db_path)) as db:
        assert db.execute('SELECT count(*) FROM todos').fetchone()[0] == 3
        row = db.execute("SELECT title FROM todos WHERE status='open'").fetchone()
        assert row['title'] == '提交报告'


def test_concurrent_replay_and_long_message_idempotent(settings):
    allow(settings)
    message = event(body='请提交' + '字' * 2000)
    with ThreadPoolExecutor(4) as pool:
        answers = list(pool.map(lambda _: relay.ingest(settings, message), range(6)))
    assert answers.count('accepted') == 1 and answers.count('duplicate') == 5
    with closing(connect(settings.db_path)) as db:
        assert db.execute('SELECT length(evidence) FROM todos').fetchone()[0] == 200
        assert db.execute('SELECT count(*) FROM todo_events').fetchone()[0] == 1


def test_message_with_caption_still_gets_checked_and_delayed_retry_is_safe(settings):
    allow(settings)
    message = event(body='张三：请按要求提交报告 [图片]')
    assert relay.ingest(settings, message) == 'accepted'
    with closing(connect(settings.db_path)) as db, db:
        db.execute("UPDATE todos SET status='dismissed', created_at='2025-01-01T00:00:00Z'")
    assert relay.ingest(settings, message) == 'duplicate'
    with closing(connect(settings.db_path)) as db:
        assert db.execute('SELECT status FROM todos').fetchone()[0] == 'dismissed'
        assert db.execute('SELECT count(*) FROM todos').fetchone()[0] == 1


def test_unavailable_database_never_created(settings, monkeypatch):
    target = settings.db_path.with_name('unavailable.db')
    monkeypatch.setattr(relay, '_peer_uid', lambda _: 42)
    client, conn = socket.socketpair()
    with client, conn:
        client.sendall(json.dumps(event()).encode() + b'\n')
        relay.handle(conn, replace(settings, db_path=target), 42)
        assert json.loads(client.recv(512)) == {'status': 'error'}
    assert not target.exists()


def test_socket_lines_and_peer_gate(settings, monkeypatch, capsys):
    allow(settings)
    monkeypatch.setattr(relay, '_peer_uid', lambda _: 42)
    def send(line, uid=42):
        client, conn = socket.socketpair()
        with client, conn:
            client.sendall(line)
            client.shutdown(socket.SHUT_WR)
            relay.handle(conn, settings, uid)
            conn.close()
            return client.recv(512)
    raw = json.dumps(event(), ensure_ascii=False).encode()
    assert send(b'', uid=7) == b''
    assert json.loads(send(raw)) == {'status': 'ignored'}
    assert json.loads(send(b'not json\n')) == {'status': 'ignored'}
    assert json.loads(send(raw+b'\n')) == {'status': 'accepted'}
    assert json.loads(send(raw+b'\n')) == {'status': 'duplicate'}
    assert capsys.readouterr() == ('', '')


@pytest.mark.skipif(not hasattr(socket, 'SO_PEERCRED'), reason='Linux only')
def test_linux_socket_identity():
    client, conn = socket.socketpair()
    with client, conn:
        assert relay._peer_uid(conn) == os.getuid()
