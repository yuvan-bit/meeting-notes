"""Local semester preview, Android export and read-only calendar comparison."""
from __future__ import annotations

import csv
import hashlib
import io
import json
import re
from datetime import date
from uuid import uuid4

from . import config, semester, wecom_calendar
from .semester_files import MAX_BYTES


def _payload(first: str, weeks: int, rows: list[dict]) -> bytes:
    if not 1 <= len(rows) <= 5000:
        raise ValueError('每学期需包含 1 至 5000 节课')
    for row in rows:
        for field in ('title', 'location', 'teacher'):
            value = row[field]
            if re.search(r'[\x00-\x1f\x7f-\x9f]', value) or len(value.encode('utf-16-le')) > 1024:
                raise ValueError(f"{row['date']} 的课程、地点和教师不能包含控制字符或超过 512 个 UTF-16 单元")
    term = dict(version=1, monday=first.strip(), weeks=int(weeks), rows=rows)
    data = json.dumps(term, ensure_ascii=False, separators=(',', ':')).encode('utf-8')
    if len(data) > MAX_BYTES:
        raise ValueError('展开后手机课表超过 2 MiB，请精简课程信息')
    return data


def _window(first, weeks):
    start, end = wecom_calendar.window(first, weeks)
    if first.strip() != start:
        raise ValueError('请用 YYYY-MM-DD 填写第一周周一')
    return start, end


def plan(first: str, weeks: int, text: str, periods: str = '') -> tuple[list[dict], str]:
    start, _ = _window(first, weeks)
    if any(len(s) > MAX_BYTES or len(s.encode('utf-8')) > MAX_BYTES or s.count('\n') > 5001
           for s in (text or '', periods or '')):
        raise ValueError('课表和作息表各限 2 MiB、5000 行课程')
    rows = semester.parse_semester(text, start, int(weeks), periods)
    return rows, hashlib.sha256(_payload(start, weeks, rows)).hexdigest()


def preview(first: str, weeks: int, text: str, periods: str = '') -> tuple[str, str, None]:
    rows, digest = plan(first, weeks, text, periods)
    start, end = _window(first, weeks)
    empty = sorted(set(range(1, int(weeks) + 1)) - {r['week'] for r in rows})
    collisions = semester.conflicts(rows, limit=51)
    lines = [f'{start} 至 {end}，共 {int(weeks)} 周，去重后 {len(rows)} 节课（北京时间）',
             '空周　' + ('、'.join(map(str, empty)) if empty else '无'),
             '时间重叠　' + ('请核对以下安排' if collisions else '未发现'), *collisions[:50]]
    if len(collisions) > 50:
        lines.append('重叠较多，仅列前 50 组。')
    lines.append('')
    for row in rows:
        day = '一二三四五六日'[date.fromisoformat(row['date']).weekday()]
        lines.append(f"第{row['week']}周　{row['date']} 周{day}　{row['start']}–{row['end']}　"
                     f"{row['title']}　{row['location']}　{row['teacher']}".rstrip())
    return digest, '\n'.join(lines), None


def export(first: str, weeks: int, text: str, periods: str, digest: str) -> list[str]:
    rows, current = plan(first, weeks, text, periods)
    if not digest or digest != current:
        raise ValueError('请先重新预览当前课表并核对，再导出')
    data, calendar = _payload(first, weeks, rows), semester.to_ics(rows)
    folder = config.OUTPUT_DIR / 'semesters' / uuid4().hex
    folder.mkdir(parents=True)
    phone, ics = folder / 'semester.json', folder / 'semester.ics'
    phone.write_bytes(data)
    ics.write_bytes(calendar)
    return [str(phone), str(ics)]


def fetch_term(first: str, weeks: int, previous: dict) -> tuple[dict, str, str]:
    start, end = _window(first, weeks)
    weeks = int(weeks)
    rows = wecom_calendar.fetch(start, weeks)
    if not rows:
        raise ValueError('本学期未读取到可用的企微定时日程，请确认课表已写入日历，或改用文件导入')
    _payload(start, weeks, rows)
    table = io.StringIO(newline='')
    # Quote empty trailing columns as well, so a paste through a trimming text box is lossless.
    writer = csv.writer(table, delimiter='\t', lineterminator='\n', quoting=csv.QUOTE_ALL)
    writer.writerow(['课程', '星期', '周次', '开始', '结束', '地点', '教师'])
    for row in rows:
        writer.writerow([row['title'], date.fromisoformat(row['date']).isoweekday(), row['week'],
                         row['start'], row['end'], row['location'], row['teacher']])
    snapshot = dict(monday=start, weeks=weeks, rows=rows)
    lines = [f'{start} 至 {end}，企微返回 {len(rows)} 条同日定时日程。请删去与课程无关的行。']
    if previous and previous.get('monday') == start and previous.get('weeks') == weeks:
        delta = wecom_calendar.changes(previous['rows'], rows)
        lines.extend(delta or ['与上次读取相比没有变化。'])
        if delta:
            lines.append('本次未见的日程需人工核实，不能据此判定停课。')
    else:
        lines.append('已记录本学期首次读取结果，下次读取相同学期可对比。')
    return snapshot, table.getvalue(), '\n'.join(lines)
