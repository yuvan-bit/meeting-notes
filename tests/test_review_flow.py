import pytest
from app import semester_workflow as flow, review_flow


def test_current_term_and_all_messages_required():
    term = ('2026-09-07', 18, '课程,星期,周次,开始,结束,地点'+chr(10)+'物理,3,1-16单周,14:00,15:40,B302', '')
    digest, *_ = flow.preview(*term)
    args = ('物理老师要求换教室', '教务更正至B305', '', True, *term, digest)
    state, prompt, *_ = review_flow.prepare(*args)
    answer = '【核对 '+state['marker']+'】'+chr(10)+'[N1][N2][C1] 教室有变化，课次待确认'
    assert 'B305' in review_flow.validate(answer, *args)
    with pytest.raises(ValueError):
        review_flow.validate(answer, '通知改变', *args[1:])
    with pytest.raises(ValueError):
        review_flow.prepare(*args[:-1], '')
    with pytest.raises(ValueError):
        review_flow.validate(answer.replace('[N2]', ''), *args)
