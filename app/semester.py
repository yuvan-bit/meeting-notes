"""Expand a Chinese semester timetable locally, then export independent calendar events."""
from __future__ import annotations

import csv
import io
import json
import re
import unicodedata
from datetime import date, datetime, timedelta, timezone
from uuid import NAMESPACE_URL, uuid5


def _records(text: str):
    text = (text or '').lstrip('\ufeff\r\n')
    first = text.partition('\n')[0]
    sep = '\t' if '\t' in first else ',' if ',' in first else '，'
    reader = csv.reader(io.StringIO(text), delimiter=sep, strict=True, skipinitialspace=True)
    try:
        for fields in reader:
            if any(cell.strip() for cell in fields):
                yield reader.line_num, [cell.strip() for cell in fields]
    except csv.Error as exc:
        raise ValueError(f'表格第 {reader.line_num} 行引号或分隔符错误') from exc


def _clock(value: str) -> str:
    value = unicodedata.normalize('NFKC', value)
    if not re.fullmatch(r'(?:[01]?\d|2[0-3]):[0-5]\d', value, re.ASCII):
        raise ValueError('请使用 24 小时时间，如 08:30')
    return value.zfill(5)


def _periods(text: str) -> dict[int, tuple[str, str]]:
    slots = {}
    for line, row in _records(text):
        if line == 1 and row in (['节次', '开始', '结束'], ['节次', '开始时间', '结束时间']):
            continue
        try:
            n, begin, end = row
            num = int(n)
            start, finish = _clock(begin), _clock(end)
            if num < 1 or num in slots or finish <= start:
                raise ValueError
            slots[num] = start, finish
        except ValueError as exc:
            raise ValueError(f'作息表第 {line} 行无效或节次重复，请按 1,08:00,08:45 填写') from exc
    previous = ''
    for num, (begin, end) in sorted(slots.items()):
        if begin < previous:
            raise ValueError(f'第 {num} 节与前面节次重叠或顺序错误')
        previous = end
    return slots


def _span(row, slots):
    section = unicodedata.normalize('NFKC', row.get('节次', ''))
    begin, end = row.get('开始', ''), row.get('结束', '')
    if section:
        match = re.fullmatch(r'第?\s*(\d{1,2})(?:\s*[-~至—–]\s*(\d{1,2}))?\s*节?', section)
        if not match:
            raise ValueError('节次请写成 1 或 1-2，非连续节次请分行')
        a, b = int(match[1]), int(match[2] or match[1])
        if not 1 <= a <= b or any(i not in slots for i in range(a, b + 1)):
            raise ValueError(f'请检查节次 {section} 和作息表，连堂中间的节次也需填写')
        span = (slots[a][0], slots[b][1])
        if (begin or end) and (_clock(begin), _clock(end)) != span:
            raise ValueError('节次与起止时间不一致')
        return span
    start, finish = _clock(begin), _clock(end)
    if finish <= start:
        raise ValueError('结束时间须晚于开始时间，跨日课程请分开填写')
    return start, finish


def _weeks(spec: str, total: int) -> set[int]:
    selected = set()
    spec = unicodedata.normalize('NFKC', spec)
    if re.search(r'\d\s+\d', spec):
        raise ValueError('多个周次请用顿号隔开，如 1、2')
    for part in re.split(r'[,，、;；]', re.sub(r'\s+', '', spec)):
        if part in ('每周', '全周', '单周', '双周'):
            part = f'1-{total}' + (part[0] if part[0] in '单双' else '')
        m = re.fullmatch(r'第?(\d{1,2})(?:[-~至—–～](\d{1,2}))?周?(?:([单双])周?|[(（]([单双])周?[)）])?', part)
        if not m:
            raise ValueError('周次请写成 1-16、1-16单周、1-8、10-16 等形式')
        a, b = int(m[1]), int(m[2] or m[1])
        if not 1 <= a <= b <= total:
            raise ValueError(f'周次必须在第 1 至 {total} 周之间，且不能倒序')
        parity = {None: None, '单': 1, '双': 0}[m[3] or m[4]]
        matches = {i for i in range(a, b + 1) if parity is None or i % 2 == parity}
        if not matches:
            raise ValueError('单双周与周次范围不匹配')
        selected.update(matches)
    return selected


def parse_semester(text: str, monday: str, weeks: int, periods: str = '') -> list[dict]:
    """Validate every row before returning a sorted, de-duplicated semester."""
    if type(weeks) not in (int, float) or not 1 <= weeks <= 53 or int(weeks) != weeks:
        raise ValueError('学期周数应为 1 至 53 的整数')
    weeks = int(weeks)
    try:
        first = date.fromisoformat((monday or '').strip())
        if first.weekday() != 0 or first > date.max - timedelta(weeks=weeks):
            raise ValueError
    except ValueError as exc:
        raise ValueError('请填写第一教学周的周一，格式为 YYYY-MM-DD') from exc
    slots = _periods(periods)
    records = _records(text)
    _, header = next(records, (0, []))
    aliases = {'课程名称': '课程', '课程名': '课程', '星期几': '星期', '上课周次': '周次',
               '上课节次': '节次', '开始时间': '开始', '结束时间': '结束', '教室': '地点',
               '上课地点': '地点', '任课教师': '教师', '老师': '教师'}
    keys = [aliases.get(k, k) for k in header]
    if not {'课程', '星期', '周次'}.issubset(keys) or not ('节次' in keys or {'开始', '结束'}.issubset(keys)):
        raise ValueError('需要表头“课程,星期,周次,开始,结束,地点”或“课程,星期,周次,节次,地点”')
    if len(set(keys)) != len(keys) or '' in keys:
        raise ValueError('表头中有重复或空列名')
    result = {}
    for line, values in records:
        try:
            if len(values) != len(keys):
                raise ValueError('列数与表头不符，多个周次可用顿号分隔')
            row = dict(zip(keys, values))
            if not row['课程']:
                raise ValueError('课程名称不能为空')
            day = re.fullmatch(r'(?:周|星期|礼拜)?([一二三四五六日天1-7])', unicodedata.normalize('NFKC', row['星期']))
            if not day:
                raise ValueError('星期请填写周一至周日或 1 至 7')
            index = '一二三四五六日'.index(day[1].replace('天', '日')) if not day[1].isdigit() else int(day[1]) - 1
            start, end = _span(row, slots)
            for week in _weeks(row['周次'], weeks):
                when = first + timedelta(weeks=week - 1, days=index)
                event = dict(title=row['课程'], date=when.isoformat(), start=start, end=end,
                             location=row.get('地点', ''), teacher=row.get('教师', ''), week=week)
                result[tuple(event.values())] = event
        except ValueError as exc:
            raise ValueError(f'课表第 {line} 行有误，{exc}') from exc
    if not result:
        raise ValueError('课表至少需要一行课程')
    return sorted(result.values(), key=lambda e: (e['date'], e['start'], e['end'], e['title']))


def conflicts(rows: list[dict], *, limit: int | None = None) -> list[str]:
    """Report all overlaps, including nested classes and differing rooms for one slot."""
    active, warnings = [], []
    for row in sorted(rows, key=lambda e: (e['date'], e['start'])):
        active = [e for e in active if e['date'] == row['date'] and e['end'] > row['start']]
        for prev in active:
            if limit is not None and len(warnings) >= limit:
                return warnings
            details = ' 与 '.join(f"{e['start']}-{e['end']} {e['title']} {e['location']}".strip() for e in (prev, row))
            warnings.append(f"{row['date']} {details} 时间重叠")
        active.append(row)
    return warnings


def _escape(text: str) -> str:
    clean = text.replace('\r\n', '\n').replace('\r', '\n')
    return clean.replace('\\', '\\\\').replace('\n', '\\n').replace(';', '\\;').replace(',', '\\,')


def _fold(line: str) -> bytes:
    # RFC 5545 limits physical lines to 75 octets, including the continuation space.
    out = bytearray()
    width = 0
    for char in line:
        encoded = char.encode('utf-8')
        if width + len(encoded) > 75:
            out.extend(b'\r\n ')
            width = 1
        out.extend(encoded)
        width += len(encoded)
    return bytes(out) + b'\r\n'


def to_ics(rows: list[dict]) -> bytes:
    """Export each class separately to preserve skipped weeks and per-date exceptions."""
    stamp = datetime.now(timezone.utc).strftime('%Y%m%dT%H%M%SZ')
    lines = ['BEGIN:VCALENDAR', 'VERSION:2.0', 'PRODID:-//Meeting Notes//Semester//ZH',
             'CALSCALE:GREGORIAN', 'X-WR-TIMEZONE:Asia/Shanghai',
             'BEGIN:VTIMEZONE', 'TZID:Asia/Shanghai', 'BEGIN:STANDARD',
             'DTSTART:19910915T020000', 'TZOFFSETFROM:+0900', 'TZOFFSETTO:+0800',
             'TZNAME:CST', 'END:STANDARD', 'END:VTIMEZONE']
    for row in rows:
        day = date.fromisoformat(row['date']).strftime('%Y%m%d')
        start, end = (_clock(row[k]).replace(':', '') + '00' for k in ('start', 'end'))
        key = json.dumps([row[k] for k in ('date', 'start', 'end', 'title', 'location', 'teacher')])
        uid = uuid5(NAMESPACE_URL, 'meeting-notes/semester/' + key)
        detail = f"第 {int(row['week'])} 周" + (' · ' + row['teacher'] if row['teacher'] else '')
        lines.extend(['BEGIN:VEVENT', f'UID:{uid}@meeting-notes.local', f'DTSTAMP:{stamp}',
                      f'DTSTART;TZID=Asia/Shanghai:{day}T{start}', f'DTEND;TZID=Asia/Shanghai:{day}T{end}',
                      'SUMMARY:' + _escape(row['title']), 'LOCATION:' + _escape(row['location']),
                      'DESCRIPTION:' + _escape(detail), 'BEGIN:VALARM', 'TRIGGER:-PT15M',
                      'ACTION:DISPLAY', 'DESCRIPTION:' + _escape(row['title']), 'END:VALARM', 'END:VEVENT'])
    lines.append('END:VCALENDAR')
    return b''.join(_fold(line) for line in lines)
