import json
import subprocess

import pytest

from app import wecom_calendar as wc


FIRST = "2026-09-07"


def event(day=FIRST, **extra):
    return dict({"schedule_id": "first", "subject": "物理", "begin_time": day + " 09:00:00",
                 "end_time": day + " 10:00:00", "description": "private", "attendees": ["hidden"]}, **extra)


def reply(rows):
    return subprocess.CompletedProcess([], 0, json.dumps({"schedule_list_count": len(rows), "schedule_list": rows}).encode())


@pytest.fixture(autouse=True)
def fake_cli(monkeypatch):
    monkeypatch.setattr(wc.shutil, "which", lambda name: "wecom-cli.exe")
    monkeypatch.setattr(wc.subprocess, "run", lambda *a, **k: pytest.fail("unexpected process"))


def test_full_semester_read_only_windows_sanitization_and_dedup(monkeypatch):
    windows = []

    def run(cmd, **kw):
        assert cmd[:-1] == ["wecom-cli.exe", "calendar", "schedules", "list", "--json"]
        assert kw["stdin"] == subprocess.DEVNULL and not kw.get("shell")
        windows.append(json.loads(cmd[-1]))
        return reply([event(), event("2026-12-27", location="B1"), event("2026-12-28"),
                      event(is_all_day=True, subject="假日"), event(end_time="2026-09-08 01:00:00")])

    monkeypatch.setattr(wc.subprocess, "run", run)
    rows = wc.fetch(FIRST, 16)
    assert len(windows) == 4
    assert windows[0] == {"begin_time": FIRST + " 00:00:00", "end_time": "2026-10-04 23:59:59"}
    assert windows[1]["begin_time"] == "2026-10-05 00:00:00"
    assert windows[-1]["end_time"] == "2026-12-27 23:59:59"
    assert rows == [dict(title="物理", date=day, start="09:00", end="10:00", teacher="", week=w, location=room)
                    for day, w, room in [(FIRST, 1, ""), ("2026-12-27", 16, "B1")]]


def test_deleted_and_moved_instances(monkeypatch):
    rule = {"is_repeat": True, "exception": [{"flag": 2048, "begin_time": FIRST + " 09:00:00"},
                                             {"except_schedule_id": "moved", "begin_time": "2026-09-14 09:00:00"}]}
    entries = [event(repeat_rule=rule), event("2026-09-14"), event("2026-09-15", schedule_id="moved")]
    monkeypatch.setattr(wc.subprocess, "run", lambda *a, **kw: reply(entries))
    rows = wc.fetch(FIRST, 2)
    assert [x["date"] for x in rows] == ["2026-09-15"]
    assert wc.changes(rows, rows) == []
    diff = wc.changes(rows, [dict(rows[0], location="A2")])
    assert "本次未见" in diff[0] and "本次新增" in diff[1] and "A2" in diff[1]


@pytest.mark.parametrize("response", [subprocess.CompletedProcess([], 1, b"secret"),
                                      subprocess.CompletedProcess([], 0, b"secret"),
                                      subprocess.CompletedProcess([], 0, b'{"schedule_list_count":2,"schedule_list":[]}'),
                                      reply([event(begin_time="secret")]), reply([{}]),
                                      reply([event(timezone={"timezone_offset": 0})])])
def test_failed_later_window_never_yields_partial_results_or_private_errors(monkeypatch, response):
    responses = iter([reply([event()]), response])
    monkeypatch.setattr(wc.subprocess, "run", lambda *a, **kw: next(responses))
    with pytest.raises(ValueError) as exc:
        wc.fetch(FIRST, 5)
    assert "secret" not in str(exc.value)


def test_invalid_window_and_missing_install(monkeypatch):
    for start, weeks in [("2026-09-08", 2), (FIRST, 1.5), (FIRST, -2)]:
        with pytest.raises(ValueError):
            wc.fetch(start, weeks)
    monkeypatch.setattr(wc.shutil, "which", lambda name: None)
    with pytest.raises(ValueError, match="未找到"):
        wc.fetch(FIRST, 10)
