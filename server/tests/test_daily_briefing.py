from __future__ import annotations

import html
import json
import sys
from datetime import datetime, timedelta, timezone

import pytest

from server import daily_briefing
from server.config import Settings
from server.daily_briefing import (
    BriefingFailure,
    init_daily_briefings,
    maybe_schedule_daily_briefing,
    parse_briefing_time,
    run_daily_briefing,
    validate_briefing_output,
)
from server.db import connect
from server.news_feeds import NewsFeed, collect_news, parse_feed_items
from server.processing import RemoteResult

from .conftest import auth, pair


def _rss(items: list[tuple[str, str, str, str]]) -> bytes:
    body = "".join(
        f"<item><title>{html.escape(title)}</title><link>{html.escape(link)}</link>"
        f"<description>{html.escape(desc)}</description><pubDate>{html.escape(date)}</pubDate></item>"
        for title, link, desc, date in items
    )
    return f"<?xml version='1.0' encoding='utf-8'?><rss version='2.0'><channel>{body}</channel></rss>".encode()


def _atom(items: list[tuple[str, str, str, str]]) -> bytes:
    body = "".join(
        f"<entry><title>{title}</title><link rel=\"alternate\" href=\"{link}\"/>"
        f"<summary>{desc}</summary><published>{date}</published></entry>"
        for title, link, desc, date in items
    )
    return f"<?xml version='1.0' encoding='utf-8'?><feed xmlns='http://www.w3.org/2005/Atom'>{body}</feed>".encode()


def _items(count: int = 12) -> list[dict]:
    sources = ["中国新闻网", "IT之家", "新浪财经", "Solidot"]
    return [{
        "id": index,
        "source": sources[index % len(sources)],
        "title": f"测试新闻标题 {index}",
        "summary": "用于测试的新闻摘要内容。",
        "url": f"https://news.example.test/item/{index}",
        "published_at": "2026-12-21T22:00:00Z",
    } for index in range(1, count + 1)]


def _ai_output(items: list[dict]) -> str:
    sections = ["top", "top", "top", "china", "china", "tech", "tech", "world"]
    return json.dumps({
        "headline": "今日新闻测试标题",
        "overview": "这是一段用于测试每日简报总览的文字，概括今天的主要新闻。",
        "key_points": ["要点一测试", "要点二测试", "要点三测试"],
        "items": [{
            "id": item["id"], "section": sections[index % len(sections)],
            "title": f"概括标题{index}", "summary": f"这是第{index}条新闻的概括摘要，说明发生了什么。",
        } for index, item in enumerate(items[:8])],
    }, ensure_ascii=False)


def _complete_ok(system: str, material: str) -> RemoteResult:
    material_items = json.loads(material)["items"]
    return RemoteResult("succeeded", text=_ai_output(material_items))


def test_parse_feed_items_supports_rss_atom_and_rejects_unsafe_input():
    rss = parse_feed_items(_rss([
        ("新能源汽车产业迎来新政策", "https://news.example.test/a?x=1&y=2",
         "<p>摘要&nbsp;内容</p><script>alert(1)</script>", "Mon, 21 Dec 2026 23:25:55 +0800"),
        ("短", "https://news.example.test/short", "丢弃", "Mon, 21 Dec 2026 23:25:55 +0800"),
        ("有效但链接危险", "javascript:alert(1)", "丢弃", "Mon, 21 Dec 2026 23:25:55 +0800"),
        ("有效但带账号链接", "https://user:pass@news.example.test/x", "丢弃", "Mon, 21 Dec 2026 23:25:55 +0800"),
    ]), "中国新闻网")
    assert len(rss) == 1
    assert rss[0]["title"] == "新能源汽车产业迎来新政策"
    assert rss[0]["summary"].startswith("摘要 内容")
    assert "alert" not in rss[0]["summary"]
    assert rss[0]["published_at"] == datetime(2026, 12, 21, 15, 25, 55, tzinfo=timezone.utc)

    atom = parse_feed_items(_atom([
        ("Atom 条目示例标题", "https://atom.example.test/1", "Atom 摘要", "2026-12-21T10:00:00Z"),
    ]), "少数派")
    assert len(atom) == 1 and atom[0]["url"] == "https://atom.example.test/1"
    assert atom[0]["published_at"] == datetime(2026, 12, 21, 10, 0, tzinfo=timezone.utc)

    with pytest.raises(ValueError):
        parse_feed_items(b"<!DOCTYPE x [<!ENTITY a 'b'>]><rss/>", "x")
    with pytest.raises(ValueError):
        parse_feed_items(b"<html>not xml", "x")
    with pytest.raises(ValueError):
        parse_feed_items(b"<rss>" + b"a" * 1_600_000 + b"</rss>", "x")


def test_collect_news_filters_stale_dedupes_and_isolates_failed_feeds():
    now = datetime(2026, 12, 22, 0, 0, tzinfo=timezone.utc)
    fresh = "Mon, 21 Dec 2026 20:00:00 +0800"
    stale = "Sat, 19 Dec 2026 08:00:00 +0800"
    feeds = (
        NewsFeed("甲来源", "https://a.example.test/rss"),
        NewsFeed("乙来源", "https://b.example.test/rss"),
        NewsFeed("坏来源", "https://bad.example.test/rss"),
    )
    payloads = {
        feeds[0].url: _rss([
            ("同一条新闻重复出现标题", "https://a.example.test/1", "摘要一", fresh),
            ("过期很久的旧新闻不应入选", "https://a.example.test/2", "摘要二", stale),
            ("另一条新鲜的科技新闻", "https://a.example.test/3", "摘要三", "2026-12-21T21:00:00+08:00"),
        ]),
        feeds[1].url: _atom([
            ("同一条新闻重复出现标题", "https://b.example.test/1", "重复的摘要", fresh),
            ("来自第二个来源的新消息", "https://b.example.test/2", "摘要四", fresh),
            ("缺少发布时间的消息仍保留", "https://b.example.test/3", "摘要五", ""),
        ]),
    }

    def fetch(url: str) -> bytes:
        if url not in payloads:
            raise TimeoutError("synthetic")
        return payloads[url]

    items, stats = collect_news(now=now, feeds=feeds, fetch=fetch)
    titles = [item["title"] for item in items]
    assert "过期很久的旧新闻不应入选" not in titles
    assert titles.count("同一条新闻重复出现标题") == 1
    assert {"另一条新鲜的科技新闻", "来自第二个来源的新消息", "缺少发布时间的消息仍保留"} <= set(titles)
    assert [item["id"] for item in items] == list(range(1, len(items) + 1))
    assert stats == {
        "feeds_total": 3, "feeds_ok": 2, "feeds_failed": 1,
        "raw_items": 6, "selected_items": len(items),
    }


def test_validate_briefing_output_grounds_links_and_rejects_bad_shapes():
    items = _items(10)
    payload = json.loads(_ai_output(items))
    payload["items"][0]["url"] = "https://attacker.example.test/phish"
    payload["items"][0]["source"] = "伪造来源"
    result = validate_briefing_output(json.dumps(payload, ensure_ascii=False), items)
    top = next(section for section in result["sections"] if section["key"] == "top")
    assert top["items"][0]["url"] == "https://news.example.test/item/1"
    assert top["items"][0]["source"] == "IT之家"
    assert result["item_count"] == 8 and result["source_count"] >= 2
    assert [section["key"] for section in result["sections"]][0] == "top"
    assert result["key_points"] == ["要点一测试", "要点二测试", "要点三测试"]

    # Unknown or repeated IDs cannot inflate the briefing.
    forged = json.loads(_ai_output(items))
    for entry in forged["items"]:
        entry["id"] = 999
    with pytest.raises(BriefingFailure) as error:
        validate_briefing_output(json.dumps(forged, ensure_ascii=False), items)
    assert error.value.code == "briefing_invalid_output" and not error.value.retryable

    single_section = json.loads(_ai_output(items))
    for entry in single_section["items"]:
        entry["section"] = "top"
    with pytest.raises(BriefingFailure):
        validate_briefing_output(json.dumps(single_section, ensure_ascii=False), items)

    with pytest.raises(BriefingFailure):
        validate_briefing_output("not json", items)
    with pytest.raises(BriefingFailure):
        validate_briefing_output(json.dumps({"headline": "x"}), items)

    fenced = "```json\n" + json.dumps(payload, ensure_ascii=False) + "\n```"
    assert validate_briefing_output(fenced, items)["item_count"] == 8


def test_run_daily_briefing_stores_result_and_serves_authenticated_api(client, settings):
    now = datetime(2026, 12, 22, 0, 30, tzinfo=timezone.utc)  # 08:30 Asia/Shanghai
    result = run_daily_briefing(
        settings, day="2026-12-22", now=now, collect=lambda now=None: (_items(12), {"feeds_ok": 2}),
        complete=_complete_ok,
    )
    assert result["ok"] is True
    assert result["day"] == "2026-12-22" and result["item_count"] == 8

    assert client.get("/api/v1/briefings/latest").status_code == 401
    assert client.get("/api/v1/briefings").status_code == 401
    paired = pair(client, settings)
    headers = auth(paired["token"])

    latest = client.get("/api/v1/briefings/latest", headers=headers)
    assert latest.status_code == 200
    briefing = latest.json()["briefing"]
    assert briefing["date"] == "2026-12-22"
    assert len(briefing["sections"]) >= 3
    assert briefing["sections"][0]["title"] == "今日要闻"
    assert all(item["url"].startswith("https://news.example.test/") for section in briefing["sections"] for item in section["items"])
    assert "raw_text" not in json.dumps(briefing)

    listed = client.get("/api/v1/briefings?limit=5", headers=headers)
    assert listed.status_code == 200
    rows = listed.json()["briefings"]
    assert len(rows) == 1 and rows[0]["headline"] == "今日新闻测试标题"
    assert "sections" not in rows[0]

    detail = client.get("/api/v1/briefings/2026-12-22", headers=headers)
    assert detail.status_code == 200
    assert detail.json()["briefing"]["item_count"] == 8
    assert client.get("/api/v1/briefings/2026-12-21", headers=headers).status_code == 404
    assert client.get("/api/v1/briefings/2026-13-99", headers=headers).status_code == 404
    assert client.get("/api/v1/briefings/not-a-date", headers=headers).status_code == 404

    conn = connect(settings.db_path)
    try:
        run = conn.execute("SELECT status, attempts, last_error FROM daily_briefing_runs").fetchone()
        assert run["status"] == "succeeded" and run["attempts"] == 1 and run["last_error"] is None
    finally:
        conn.close()


@pytest.mark.parametrize("result,expected_status,expected_retry", [
    (RemoteResult("retry", error_code="summary_rate_limited"), "retry", True),
    (RemoteResult("failed", error_code="summary_request_rejected"), "failed", False),
    (RemoteResult("uncertain", error_code="summary_outcome_unknown"), "failed", False),
])
def test_provider_outcomes_control_retry_semantics(settings, result, expected_status, expected_retry):
    now = datetime(2026, 12, 22, 0, 30, tzinfo=timezone.utc)
    outcome = run_daily_briefing(
        settings, day="2026-12-22", now=now,
        collect=lambda now=None: (_items(12), {"feeds_ok": 1}),
        complete=lambda system, material: result,
    )
    assert outcome["ok"] is False and outcome["retry"] is expected_retry
    expected_code = "briefing_provider_rate_limited" if result.status == "retry" else result.error_code
    assert outcome["error_code"] == expected_code
    conn = connect(settings.db_path)
    try:
        row = conn.execute("SELECT status, attempts, last_error FROM daily_briefing_runs").fetchone()
        assert row["status"] == expected_status and row["attempts"] == 1
        assert row["last_error"] == expected_code
        assert conn.execute("SELECT COUNT(*) FROM daily_briefings").fetchone()[0] == 0
    finally:
        conn.close()


def test_insufficient_news_and_invalid_output_do_not_publish(settings):
    now = datetime(2026, 12, 22, 0, 30, tzinfo=timezone.utc)
    few = run_daily_briefing(
        settings, day="2026-12-22", now=now,
        collect=lambda now=None: (_items(3), {}), complete=_complete_ok,
    )
    assert few["ok"] is False and few["retry"] is True and few["error_code"] == "briefing_not_enough_items"
    invalid = run_daily_briefing(
        settings, day="2026-12-23", now=now,
        collect=lambda now=None: (_items(12), {}),
        complete=lambda system, material: RemoteResult("succeeded", text='{"headline":""}'),
    )
    assert invalid["ok"] is False and invalid["retry"] is False
    conn = connect(settings.db_path)
    try:
        assert conn.execute("SELECT COUNT(*) FROM daily_briefings").fetchone()[0] == 0
        rows = {row["briefing_date"]: row["status"] for row in conn.execute("SELECT briefing_date, status FROM daily_briefing_runs")}
        assert rows == {"2026-12-22": "retry", "2026-12-23": "failed"}
    finally:
        conn.close()


def test_scheduler_waits_for_local_time_and_respects_retry_cooldown(settings, monkeypatch):
    settings = Settings.create(
        settings.data_dir, pairing_pepper="test-pepper", summary_provider="responses",
        summary_api_key="synthetic-key", summary_base_url="https://gateway.example.test/v1",
        summary_model="gpt-6.1-sol", daily_briefing_enabled=True, daily_briefing_time="07:00",
    )
    init_daily_briefings(settings.db_path)
    calls: list[tuple] = []

    def fake_run(target_settings, **kwargs):
        calls.append((kwargs.get("day"), kwargs.get("now")))
        return {"ok": True, "day": kwargs.get("day")}

    monkeypatch.setattr(daily_briefing, "run_daily_briefing", fake_run)
    starter = lambda target: target()

    # 06:59 Asia/Shanghai is too early; 07:01 is due.
    assert maybe_schedule_daily_briefing(
        settings, now=datetime(2026, 12, 21, 22, 59, tzinfo=timezone.utc), starter=starter,
    ) is False
    due = datetime(2026, 12, 21, 23, 1, tzinfo=timezone.utc)
    assert maybe_schedule_daily_briefing(settings, now=due, starter=starter) is True
    assert calls == [("2026-12-22", due)]
    # Re-running while no run row says succeeded would start again; mark success now.
    conn = connect(settings.db_path)
    try:
        with conn:
            conn.execute(
                "INSERT INTO daily_briefing_runs(briefing_date, status, attempts, started_at, finished_at, updated_at) "
                "VALUES ('2026-12-22','succeeded',1,?,?,?)",
                ("2026-12-21T23:01:00Z", "2026-12-21T23:02:00Z", "2026-12-21T23:02:00Z"),
            )
    finally:
        conn.close()
    assert maybe_schedule_daily_briefing(settings, now=due, starter=starter) is False

    # A retryable failure waits for the cooldown and max attempts.
    conn = connect(settings.db_path)
    try:
        with conn:
            conn.execute(
                "UPDATE daily_briefing_runs SET status='retry', attempts=1, last_error='briefing_provider_rate_limited', "
                "finished_at=?, updated_at=? WHERE briefing_date='2026-12-22'",
                ("2026-12-21T23:02:00Z", "2026-12-21T23:02:00Z"),
            )
    finally:
        conn.close()
    assert maybe_schedule_daily_briefing(
        settings, now=datetime(2026, 12, 21, 23, 5, tzinfo=timezone.utc), starter=starter,
    ) is False
    assert maybe_schedule_daily_briefing(
        settings, now=datetime(2026, 12, 21, 23, 13, tzinfo=timezone.utc), starter=starter,
    ) is True
    assert len(calls) == 2

    disabled = Settings.create(
        settings.data_dir, pairing_pepper="test-pepper", summary_provider="responses",
        summary_api_key="synthetic-key", summary_base_url="https://gateway.example.test/v1",
        summary_model="gpt-6.1-sol",
    )
    assert maybe_schedule_daily_briefing(
        disabled, now=datetime(2026, 12, 22, 1, 0, tzinfo=timezone.utc), starter=starter,
    ) is False


def test_briefing_config_and_time_validation():
    assert parse_briefing_time("07:00") == (7, 0)
    with pytest.raises(ValueError):
        parse_briefing_time("24:00")
    with pytest.raises(ValueError):
        parse_briefing_time("7:00")
    with pytest.raises(ValueError, match="invalid_daily_briefing_time"):
        Settings.create("data", pairing_pepper="p", daily_briefing_time="25:99")
    with pytest.raises(ValueError, match="invalid_daily_briefing_configuration"):
        Settings.create("data", pairing_pepper="p", daily_briefing_enabled=True)
    valid = Settings.create(
        "data", pairing_pepper="p", daily_briefing_enabled=True, daily_briefing_time="06:45",
        summary_provider="deepseek", summary_api_key="synthetic-key",
    )
    assert valid.daily_briefing_enabled is True and valid.daily_briefing_time == "06:45"


def test_init_daily_briefings_is_idempotent_on_old_database(tmp_path):
    path = tmp_path / "old.sqlite3"
    import sqlite3
    raw = sqlite3.connect(path)
    raw.execute("CREATE TABLE devices (id TEXT PRIMARY KEY)")
    raw.commit()
    raw.close()
    init_daily_briefings(path)
    init_daily_briefings(path)
    conn = connect(path)
    try:
        tables = {row[0] for row in conn.execute("SELECT name FROM sqlite_master WHERE type='table'")}
        assert {"daily_briefings", "daily_briefing_runs"} <= tables
    finally:
        conn.close()


def test_admin_briefing_cli_reports_failure_without_leaking_details(settings, monkeypatch, capsys):
    from server import cli
    import server.cli as cli_module

    monkeypatch.setattr(cli_module, "_settings", lambda: settings)
    monkeypatch.setattr(
        cli_module, "run_daily_briefing",
        lambda target_settings, day=None: {"ok": False, "day": day or "2026-12-22", "error_code": "summary_rate_limited", "retry": True},
    )
    monkeypatch.setattr(sys, "argv", ["cli", "briefing-generate", "--date", "2026-12-22"])
    assert cli.main() == 1
    output = capsys.readouterr().out
    assert "summary_rate_limited" in output and "自动重试" in output
