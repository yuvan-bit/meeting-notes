"""Prepare local multi-source previews without posting to the chat providers."""
from datetime import datetime, timedelta, timezone

from . import notice_review


def recent(hours, old):
    from .cloud.client import CloudClient, CloudError
    from .cloud.store import load_agent
    creds = load_agent()
    if not creds:
        raise ValueError('请先配对电脑，或直接粘贴通知。')
    try:
        with CloudClient(creds.server_url, creds.token) as client:
            data = client.review_chat(int(hours))
    except CloudError as e:
        if e.status_code == 404:
            raise ValueError('服务器还未更新到支持通知核对的版本，请先粘贴。') from None
        raise ValueError('通知读取失败，请检查配对和连接。') from None
    lines = (old or '').splitlines()
    for m in data['messages']:
        when = datetime.fromisoformat((m['posted_at'] or m['captured_at']).replace('Z','+00:00')).astimezone(timezone(timedelta(hours=8)))
        app = '企微' if m['app']=='wecom' else '微信'
        flags = (' 时间约略' if m['posted_at_source']=='approx' else '') + (' 可能截断' if m['possibly_truncated'] else '')
        line = f"{when:%Y-%m-%d %H:%M:%S} {app} {m['title']} · {m['sender'] or '发送人未知'}{flags}　{m['text']}"
        lines.append(' '.join(line.splitlines()))
    status = '只取最近 200 条，范围内仍有更早的通知。' if data['limited'] else f'读取 {len(data["messages"])} 条，完全相同的行只保留一次。'
    return chr(10).join(dict.fromkeys(lines)), status


def prepare(notices, bot, terms, use_table, first, weeks, text, periods, digest, desktop=''):
    from .semester_workflow import plan
    rows = []
    if use_table:
        rows, actual = plan(first, weeks, text, periods)
        if digest != actual:
            raise ValueError('请先核对当前课表或关闭课表引用。')
    content = chr(10).join((notices or '', bot or '', desktop or ''))
    if len(content) > 100_000 or len(terms or '') > 2000:
        raise ValueError('文字过多，请选择相关群或缩短日期范围。')
    return (*notice_review.prepare(content, rows, terms), '', '')


def validate(answer, *values):
    # Recompute against the current inputs even if a UI invalidation event is delayed.
    state, *_ = prepare(*values)
    return notice_review.validate(state, answer)
