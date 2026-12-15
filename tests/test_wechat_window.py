from types import SimpleNamespace as NS

import pytest

from app import review_flow, wechat_window as wx


def ui():
    rows = [NS(visible=True, class_name=wx._TEXT, name='第二组\n交报告', runtime_id=[1, 2]),
            NS(visible=False, class_name=wx._TEXT), NS(visible=True, class_name='Image')]
    messages = NS(name='消息', visible=True, children=lambda **kw: rows)
    win = NS(class_name=wx._WINDOW, name='演示', process_id=9, handle=8, visible=True,
             descendants=lambda **kw: [messages])
    return NS(children=lambda **kw: [win]), win, messages


def test_visible_text_only():
    root, _, _ = ui()
    assert wx._extract(root, '演示', (9, 8), lambda _: 'Weixin.exe') == ((9, 8), [((1, 2), '第二组 交报告')])


def test_refuse_wrong_process_window_or_ambiguous_chat():
    root, win, _ = ui()
    win.descendants = lambda **kw: pytest.fail('读取了未授权窗口')
    with pytest.raises(wx.Unavailable):
        wx._extract(root, '演示', None, lambda _: 'Other.exe')
    with pytest.raises(wx.Unavailable):
        wx._extract(root, '演示', (9, 7), lambda _: 'Weixin.exe')
    with pytest.raises(wx.Unavailable):
        wx._extract(root, '不同', None, lambda _: 'Weixin.exe')
    root.children = lambda **kw: [win, win]
    with pytest.raises(wx.Unavailable):
        wx._extract(root, '演示', None, lambda _: 'Weixin.exe')


def test_discard_race():
    root, win, messages = ui()
    def changed(**kw):
        win.name = '其他'
        return []
    messages.children = changed
    with pytest.raises(wx.Unavailable):
        wx._extract(root, '演示', None, lambda _: 'Weixin.exe')


@pytest.mark.parametrize('value', ['', '*', '群*', 'a\x00b', 'a\nb\nc\nd\ne\nf', 'a'*201])
def test_explicit_titles_only(monkeypatch, value):
    monkeypatch.setattr(wx, '_read', lambda *_: pytest.fail('意外读取'))
    assert wx.start(value)[0] is None


def test_partial_grant_and_repeated_messages(monkeypatch):
    rows = [((1,), '15点交'), ((2,), '15点交')]
    calls = []
    def read(name, bound):
        calls.append((name, bound))
        if name == '其他':
            raise RuntimeError('隐私')
        return (9, 8), rows
    monkeypatch.setattr(wx, '_read', read)
    box, status = wx.start('演示\n其他\n演示')
    assert '隐私' not in status and '15点交' not in status and '暂停' in status
    assert wx.snapshot(box).count('15点交') == 2
    assert '演示' not in wx.snapshot(box)
    wx.tick(box)
    rows[0] = ((1,), '更正到16点')
    wx.tick(box)
    assert calls == [('演示', None), ('其他', None), ('演示', (9, 8)), ('演示', (9, 8))]
    assert len(box.lines) == 3 and '更正到16点' in wx.snapshot(box)


def test_limit_and_expiry(monkeypatch):
    monkeypatch.setattr(wx, '_read', lambda *_: ((1, 2), [((i,), str(i)) for i in range(201)]))
    box, status = wx.start('演示')
    assert len(box.lines) == 200 and '已挤出 1 条' in status
    box.started -= 1801
    monkeypatch.setattr(wx, '_read', lambda *_: pytest.fail('过期后读取'))
    assert wx.snapshot(box) == '' and wx.tick(box)[0] is None


def test_reference_coverage(monkeypatch):
    monkeypatch.setattr(wx, '_read', lambda *_: ((1, 2), [((1,), '更正到16点')]))
    box, _ = wx.start('演示')
    args = ('手机收到 15点交', '企微 课程', '', False, '', 0, '', '', '', wx.snapshot(box))
    state, prompt, *_ = review_flow.prepare(*args)
    assert '看到时间不代表发送时间' in prompt and '[N3] 电脑微信' in prompt
    answer = '【核对 '+state['marker']+'】\n[N1][N2][N3] 改期待确认'
    assert '更正到16点' in review_flow.validate(answer, *args)
    with pytest.raises(ValueError):
        review_flow.validate(answer.replace('[N3]', ''), *args)
    with pytest.raises(ValueError):
        review_flow.validate(answer, *args[:-1])
