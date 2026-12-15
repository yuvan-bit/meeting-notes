import json
from pathlib import Path

import pytest

from app import semester_workflow as wf


START = '2026-09-07'
HEADER = '课程,星期,周次,开始,结束,地点\n'
TABLE = HEADER + '英语,周三,1-4单周,08:00,09:30,A楼\n物理,周三,1,09:15,10:10,B楼'


def test_export_and_digest(tmp_path, monkeypatch):
    monkeypatch.setattr(wf.config, 'OUTPUT_DIR', tmp_path)
    digest, report, empty = wf.preview(START, 4, TABLE, '')
    assert empty is None and '空周　2、4' in report and '时间重叠' in report
    assert '2026-09-23 周三' in report and '3 节课' in report
    with pytest.raises(ValueError, match='重新预览'):
        wf.export(START, 4, TABLE.replace('B楼', 'C楼'), '', digest)
    assert not list(tmp_path.iterdir())
    json_path, ics = map(Path, wf.export(START, 4.0, TABLE, '', digest))
    assert json_path.name == 'semester.json' and json_path.parent.parent == tmp_path / 'semesters'
    term = json.loads(json_path.read_bytes())
    assert term == dict(version=1, monday=START, weeks=4, rows=wf.plan(START, 4, TABLE)[0])
    assert type(term['weeks']) is int
    assert ics.read_bytes().count(b'BEGIN:VEVENT') == 3
    assert wf.export(START, 4, TABLE, '', digest)[0] != str(json_path)


@pytest.mark.parametrize('title', ['课\x00表', '课\x7f表', '课\x9f表', '🐱'*257, '课'*513])
def test_android_limits(title):
    with pytest.raises(ValueError, match='512'):
        wf.plan(START, 4, TABLE.replace('英语', title))


def test_oversized_inputs():
    with pytest.raises(ValueError, match='2 MiB'):
        wf.plan(START, 4, 'x' * (2**21 + 1))
    with pytest.raises(ValueError, match='5000'):
        wf.plan(START, 53, HEADER + '\n'.join(f'课程{i},1,每周,08:00,10:00,A' for i in range(100)))
    with pytest.raises(ValueError, match='2 MiB'):
        wf.plan(START, 50, HEADER + '\n'.join(f'{"课"*500}{i},1,每周,08:00,10:00,A' for i in range(40)))


def test_fetch_term_roundtrip_and_changes(monkeypatch):
    current, _ = wf.plan(START, 4, TABLE)
    monkeypatch.setattr(wf.wecom_calendar, 'fetch', lambda start, weeks: current)
    initial, table, report = wf.fetch_term(START, 4, {})
    assert '首次' in report and wf.plan(START, 4, table.strip())[0] == current
    current = [{**r, 'location': 'C楼'} for r in current]
    _, _, report = wf.fetch_term(START, 4, initial)
    assert '本次未见' in report and '本次新增' in report and 'C楼' in report
    _, _, report = wf.fetch_term(START, 5, initial)
    assert '首次' in report and '本次未见' not in report
    current = []
    with pytest.raises(ValueError, match='未读取'):
        wf.fetch_term(START, 4, initial)
