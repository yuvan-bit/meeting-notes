from dataclasses import replace
from deploy.wechat import desktop
from server import wechat_relay as relay
from .test_wechat_relay import allow


def test_whitelist_checked_before_queue_and_on_delivery(settings, monkeypatch):
    clock = desktop.time.time()
    monkeypatch.setattr(desktop.time, 'time', lambda: clock)
    def submit(item):
        return relay.ingest(settings, item)
    allow(settings, aliases=['课程'])
    queue = desktop.Pending()
    queue.receive('未知', '请提交', submit)
    queue.receive('课程', '请提交', submit)
    assert len(queue.items) == 1 and queue.counts['unmatched'] == 1
    queue.flush(submit)
    assert len(queue.items) == 1
    clock += 41
    allow(settings, enabled=False)
    queue.flush(submit)
    assert queue.counts['ignored'] == 1 and not queue.items
    assert relay.ingest(replace(settings, chat_enabled=False), {'check_title': '课程'}) == 'ignored'


def test_outage_and_ambiguous_grants(settings, monkeypatch):
    def unavailable(_):
        raise TimeoutError()
    queue = desktop.Pending()
    queue.receive('课程', '请确认', unavailable)
    assert not queue.items and queue.counts['whitelist_unavailable'] == 1
    allow(settings, aliases=['课程'])
    allow(settings, title='课程')
    queue.receive('课程', '请提交', lambda item: relay.ingest(settings, item))
    assert not queue.items and queue.counts['unmatched'] == 1
    clock = desktop.time.time()
    monkeypatch.setattr(desktop.time, 'time', lambda: clock)
    queue.receive('项目群', '请确认', lambda _: 'allowed')
    clock += 50
    queue.flush(unavailable)
    assert len(queue.items) == 1 and queue.counts['retries'] == 1
    clock += 1800
    queue.flush(unavailable)
    assert not queue.items and queue.counts['expired'] == 1


def test_sidecar_candidate_and_retry_after_lost_ack(settings, monkeypatch):
    allow(settings)
    now = desktop.time.time()
    monkeypatch.setattr(desktop.time, 'time', lambda: now)
    queue = desktop.Pending()
    queue.receive('项目群', '明天提交报告', lambda v: relay.ingest(settings, v))
    now += 45
    def lost(event):
        assert relay.ingest(settings, event) == 'accepted'
        raise TimeoutError()
    queue.flush(lost)
    queue.flush(lambda v: relay.ingest(settings, v))
    assert not queue.items and queue.counts['duplicate'] == 1
