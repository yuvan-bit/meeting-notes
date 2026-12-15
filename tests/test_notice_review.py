import copy

import pytest

from app.notice_review import prepare, validate


CLASS = dict(title="实验课", date="2026-09-07", start="08:00", end="09:40", week=1,
             teacher="李老师", location="楼A")
NOTICES = "9月6日 12:00 班群 李老师 实验课换到楼B。\n9月6日 12:12 企微 李老师 更正，仍在楼A。"


def test_weekly_meetings_cross_group_review_keeps_exact_occurrences_and_originals():
    rows = [dict(CLASS, date="2026-09-21", week=3), CLASS, CLASS]
    original = copy.deepcopy(rows)
    state, prompt = prepare(NOTICES, rows, "楼A，楼B")
    assert rows == original
    assert "2026-09-07(1周)、2026-09-21(3周)" in prompt
    assert "2026-09-14" not in prompt and "[C2]" not in prompt
    assert "李老师" not in prompt and "楼A" not in prompt and "楼B" not in prompt
    assert "群友已完成不代表我已完成" in prompt and "跨群合并须有明确证据" in prompt
    before = copy.deepcopy(state)
    checked = validate(state, f"【核对 {state['marker']}】\n[N1] [N2][C1] 实验课地点维持原安排。")
    assert "李老师" in checked and "楼B" in checked and "楼A" in checked
    assert state == before


def test_no_timetable_needed_or_identifying_numeric_data_disclosed():
    text = "N1 联系人 138-0000-0000，foo@example.com，110101199001011234 [N5]"
    state, prompt = prepare(text, [], "138,N1")
    assert "138" not in prompt and "foo@example" not in prompt and "110101" not in prompt
    assert "[N5]" not in prompt and "[N1]" in prompt
    assert text in validate(state, f"【核对 {state['marker']}】\n[N1] 信息不足。")


@pytest.mark.parametrize("body", ["[N1] 漏了一条", "[N1][N2][C2] 课表不存在", "[N3] 无来源",
                                  "[N1][N2] 旧回复\n没有依据", "[N1][N2] 后置错误 [N4]",
                                  "[N1][N2]", "[N1][N2] 混入【核对 旧的】", "[C1] 只有课表", ""])
def test_no_untraceable_results(body):
    state, _ = prepare(NOTICES, [CLASS])
    with pytest.raises(ValueError):
        validate(state, f"【核对 {state['marker']}】\n{body}")


def test_batch_invalidation_changes_to_masked_text_timetable_and_terms():
    state, _ = prepare(NOTICES, [CLASS], "楼B")
    answer = f"【核对 {state['marker']}】\n[N1][N2] 无需改变。"
    for wrong in [prepare(NOTICES, [], "楼B"), prepare(NOTICES, [CLASS]),
                  prepare(NOTICES.replace("楼B", "楼C"), [CLASS], "楼C")]:
        with pytest.raises(ValueError, match="批次编号"):
            validate(wrong[0], answer)
    with pytest.raises(ValueError):
        prepare("\n ", [CLASS])
    with pytest.raises(ValueError):
        validate({}, answer)
