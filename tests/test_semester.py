import pytest

from app.semester import conflicts, parse_semester, to_ics


HEADER = '课程,星期,周次,开始,结束,地点\n'
MONDAY = '2026-09-07'


def test_expand_odd_even_skip_and_dedupe():
    text = HEADER + ('物理,星期二,第1-16周(单),8:00,09:35,A101\n'
                     '物理,周二,1-5单周,08:00,09:35,A101\n'
                     '实验,2,双周,08:00,09:35,A101\n'
                     '英语,周日,1-8、10-16,14:00,16:30,音乐楼\n')
    rows = parse_semester(text, MONDAY, 16)
    assert len(rows) == 31
    assert rows[0] == dict(title='物理', date='2026-09-08', start='08:00', end='09:35',
                           location='A101', teacher='', week=1)
    assert rows[2]['title'] == '实验'
    assert rows[-1]['date'] == '2026-12-27'
    assert all(x['week'] != 9 or x['title'] != '英语' for x in rows)
    assert not conflicts(rows)


def test_tsv_with_sections_year_boundary():
    text = '\ufeff课程名\t星期\t周次\t节次\t任课教师\n生物\t星期天\t每周\t第1-2节\t李老师'
    rows = parse_semester(text, '2026-12-28', 2, '节次,开始,结束\n1,8:30,9:15\n2,09:30,10:15')
    assert rows[0] == dict(title='生物', date='2027-01-03', start='08:30', end='10:15',
                           location='', teacher='李老师', week=1)


def test_conflict_nested_and_touching():
    rows = parse_semester(HEADER + ('甲,1,1,10:00,13:00,东\n乙,1,1,11:00,12:00,西\n'
                                     '丁,1,1,13:00,14:00,南\n丙,1,1,12:00,13:00,中'), MONDAY, 1)
    warnings = conflicts(rows[::-1])
    assert len(warnings) == 2
    assert all('甲' in s and '丁' not in s for s in warnings)


def test_full_width_numbers_in_copied_text():
    rows = parse_semester(HEADER + '美术,星期５,１～４周（单）,８：００,９：３０,南楼', MONDAY, 4)
    assert [(e['week'], e['start']) for e in rows] == [(1, '08:00'), (3, '08:00')]


@pytest.mark.parametrize('bad_row', [
    '物理,星期八,1,08:00,08:45,A', '物理,周三,0-2,08:00,08:45,A', '物理,周三,17,08:00,08:45,A',
    '物理,周三,3-1,08:00,08:45,A', '物理,周三,1双,08:00,08:45,A', '物理,周三,,08:00,08:45,A',
    '物理,周三,1,08:60,08:45,A', '物理,周三,1,08:45,08:45,A', '物理,周三,1,23:15,00:15,A',
    '物理,周三,1,08:00,08:45', ',周三,1,08:00,08:45,A', '物理,周三,1,08:00,08:45,"A',
    '物理,周三,1 2,08:00,08:45,A',
])
def test_mistakes_are_not_silently_ignored(bad_row):
    with pytest.raises(ValueError, match='第 3 行'):
        parse_semester(HEADER + '数学,1,1,08:00,09:00,A\n' + bad_row, MONDAY, 16)


@pytest.mark.parametrize('periods', [
    '', '1,08:00,08:45\n3,10:15,11:00', '1,08:00,08:45\n1,08:46,09:30',
    '1,08:00,08:45\n2,08:01,09:30\n3,09:45,10:30',
])
def test_section_checks(periods):
    with pytest.raises(ValueError, match='节'):
        parse_semester('课程,星期,周次,节次\n物理,3,1,1-3', MONDAY, 16, periods)


@pytest.mark.parametrize('monday,weeks', [('2026-09-08', 16), ('2026-09-31', 1),
                                          (MONDAY, 0), (MONDAY, 1.5)])
def test_semester_checks(monday, weeks):
    with pytest.raises(ValueError):
        parse_semester(HEADER + '数学,1,1,08:00,09:00,A', monday, weeks)


def test_ics_escaping_folding_and_stable_uids():
    title = '工程制图' * 20
    rows = parse_semester(HEADER + f'{title},周一,"1,3",08:00,09:00,"东;楼,A\nEND:VEVENT"', MONDAY, 16)
    data = to_ics(rows)
    assert data.endswith(b'END:VCALENDAR\r\n')
    assert all(len(line) <= 75 for line in data.split(b'\r\n'))
    text = data.decode().replace('\r\n ', '')
    assert 'SUMMARY:' + title in text
    assert 'DTSTART;TZID=Asia/Shanghai:20260921T080000' in text
    assert text.count('TRIGGER:-PT15M') == 2
    assert r'LOCATION:东\;楼\,A\nEND:VEVENT' in text
    assert text.count('\r\nEND:VEVENT') == 2
    uids = [s for s in data.splitlines() if s.startswith(b'UID:')]
    assert len(set(uids)) == 2
    assert uids == [s for s in to_ics(rows).splitlines() if s.startswith(b'UID:')]
