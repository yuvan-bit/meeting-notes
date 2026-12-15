from .test_chat_flow import _devices, _message, _upload, _at, _next
from .conftest import auth
from server.db import connect


def test_review_is_read_only_and_scoped(client, settings):
    phone, pc = _devices(client, settings)
    api = '/api/v1/agent/chat/review'
    assert client.get(api).status_code == 401
    assert client.get(api, headers=auth(phone['token'])).status_code == 403
    assert client.get(api, params={'hours': 25}, headers=auth(pc['token'])).status_code == 422
    items = [_message('上周的作业', captured_at=_at(86410)), _message('本周改到周五', title='小组'),
             _message('新教室B302', title='教务', app='wecom'), _message('私聊',title='已停用')]
    batch = _upload(client, phone['token'], items)
    assert batch.status_code == 201
    db = connect(settings.db_path)
    with db:
        db.execute("UPDATE chat_sources SET enabled=0 WHERE title='已停用'")
    db.close()
    result = client.get(api, headers=auth(pc['token']))
    assert result.headers['cache-control'] == 'no-store'
    assert [r['text'] for r in result.json()['messages']] == ['本周改到周五', '新教室B302']
    assert _next(client, pc['token']).json()['batch_id'] == batch.json()['batch_id']
