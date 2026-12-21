"""Curated public RSS/Atom feeds for the daily briefing.

Only feed titles, links, publication times and bounded plain-text summaries are
retained. Feed content is untrusted input: it is size-limited, sanitised and
later treated strictly as data by the summariser.
"""
from __future__ import annotations

import html
import re
import urllib.request
import xml.etree.ElementTree as ET
from concurrent.futures import ThreadPoolExecutor
from dataclasses import dataclass
from datetime import datetime, timedelta, timezone
from email.utils import parsedate_to_datetime
from urllib.parse import urlsplit

MAX_FEED_BYTES = 1_500_000
MAX_ITEM_TITLE = 180
MAX_ITEM_SUMMARY = 240
MAX_ITEMS = 80
MAX_PER_FEED = 8
MAX_PER_SOURCE = 14
FETCH_TIMEOUT_SECONDS = 12.0
FRESH_WINDOW_HOURS = 36
USER_AGENT = "LingxuDailyBriefing/1.0 (+https://lingxuapp.asia)"


@dataclass(frozen=True)
class NewsFeed:
    source: str
    url: str


DEFAULT_FEEDS: tuple[NewsFeed, ...] = (
    NewsFeed("中国新闻网", "https://www.chinanews.com.cn/rss/scroll-news.xml"),
    NewsFeed("中国新闻网", "https://www.chinanews.com.cn/rss/china.xml"),
    NewsFeed("中国新闻网", "https://www.chinanews.com.cn/rss/world.xml"),
    NewsFeed("中国新闻网", "https://www.chinanews.com.cn/rss/finance.xml"),
    NewsFeed("中国新闻网", "https://www.chinanews.com.cn/rss/society.xml"),
    NewsFeed("中国新闻网", "https://www.chinanews.com.cn/rss/edu.xml"),
    NewsFeed("IT之家", "https://www.ithome.com/rss/"),
    NewsFeed("钛媒体", "https://www.tmtpost.com/rss"),
    NewsFeed("量子位", "https://www.qbitai.com/feed"),
    NewsFeed("Solidot", "https://www.solidot.org/index.rss"),
    NewsFeed("少数派", "https://sspai.com/feed"),
)

_TAG = re.compile(r"<[^>]*>")
_SCRIPT_STYLE = re.compile(r"<(script|style)\b[^>]*>.*?</\1\s*>", re.IGNORECASE | re.DOTALL)
_WS = re.compile(r"\s+")
_CONTROL = re.compile(r"[\x00-\x08\x0b\x0c\x0e-\x1f\x7f]")
_TITLE_KEY = re.compile(r"[\W_]+", re.UNICODE)


def clean_text(value: object, limit: int) -> str:
    """Collapse whitespace, drop control characters and bound a text field."""
    if not isinstance(value, str):
        return ""
    text = _CONTROL.sub(" ", value)
    text = _WS.sub(" ", text).strip()
    if len(text) > limit:
        text = text[:limit].rstrip()
    return text


def _strip_markup(value: str) -> str:
    without_code = _SCRIPT_STYLE.sub(" ", value)
    return html.unescape(_TAG.sub(" ", without_code))


def _local(tag: str) -> str:
    return tag.rsplit("}", 1)[-1].lower() if isinstance(tag, str) else ""


def _child_text(element: ET.Element, names: set[str], limit: int) -> str:
    for child in element:
        if _local(child.tag) in names:
            raw = "".join(child.itertext())
            if raw.strip():
                return clean_text(raw, limit)
    return ""


def _valid_link(raw: str) -> str | None:
    link = clean_text(raw, 600)
    if not link:
        return None
    try:
        parsed = urlsplit(link)
        if parsed.scheme not in {"http", "https"}:
            return None
        if not parsed.hostname or parsed.username is not None or parsed.password is not None:
            return None
        if parsed.hostname in {"localhost", "127.0.0.1", "::1"}:
            return None
    except (ValueError, TypeError):
        return None
    return link


def _parse_date(value: str) -> datetime | None:
    text = value.strip()
    if not text:
        return None
    try:
        parsed = parsedate_to_datetime(text)
        if parsed.tzinfo is None:
            parsed = parsed.replace(tzinfo=timezone.utc)
        return parsed.astimezone(timezone.utc)
    except (TypeError, ValueError, OverflowError):
        pass
    try:
        parsed = datetime.fromisoformat(text.replace("Z", "+00:00"))
        if parsed.tzinfo is None:
            parsed = parsed.replace(tzinfo=timezone.utc)
        return parsed.astimezone(timezone.utc)
    except (TypeError, ValueError, OverflowError):
        return None


def _atom_link(element: ET.Element) -> str:
    fallback = ""
    for child in element:
        if _local(child.tag) != "link":
            continue
        href = child.attrib.get("href")
        if href:
            rel = (child.attrib.get("rel") or "alternate").lower()
            if rel == "alternate":
                return href
            fallback = fallback or href
        elif child.text:
            return child.text
    return fallback


def parse_feed_items(raw: bytes, source: str) -> list[dict]:
    """Parse RSS 2.0 / Atom bytes into bounded, plain-text news items."""
    if not raw or len(raw) > MAX_FEED_BYTES or b"<!ENTITY" in raw.upper():
        raise ValueError("invalid_feed")
    try:
        root = ET.fromstring(raw)
    except ET.ParseError:
        raise ValueError("invalid_feed") from None
    is_atom = _local(root.tag) == "feed"
    items: list[dict] = []
    for element in root.iter():
        local = _local(element.tag)
        if not is_atom and local != "item":
            continue
        if is_atom and local != "entry":
            continue
        title = _strip_markup(_child_text(element, {"title"}, MAX_ITEM_TITLE * 2))
        title = clean_text(title, MAX_ITEM_TITLE)
        if len(title) < 4:
            continue
        link = _valid_link(_atom_link(element) if is_atom else _child_text(element, {"link"}, 600))
        if link is None:
            continue
        summary_raw = _child_text(
            element, {"description", "summary", "encoded", "content"}, MAX_ITEM_SUMMARY * 4,
        )
        summary = clean_text(_strip_markup(summary_raw), MAX_ITEM_SUMMARY)
        published = _parse_date(
            _child_text(element, {"pubdate", "published", "updated", "date"}, 120),
        )
        items.append({
            "source": source, "title": title, "summary": summary,
            "url": link, "published_at": published,
        })
    return items


class _HttpsOnlyRedirects(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        if urlsplit(newurl).scheme != "https":
            raise ValueError("feed_redirect_blocked")
        return super().redirect_request(req, fp, code, msg, headers, newurl)


def _fetch_bytes(url: str, timeout: float = FETCH_TIMEOUT_SECONDS) -> bytes:
    parsed = urlsplit(url)
    if (parsed.scheme != "https" or not parsed.hostname or parsed.username is not None
            or parsed.password is not None):
        raise ValueError("invalid_feed_url")
    request = urllib.request.Request(url, headers={
        "User-Agent": USER_AGENT,
        "Accept": "application/rss+xml, application/atom+xml, application/xml, text/xml;q=0.9, */*;q=0.1",
        "Accept-Encoding": "identity",
    })
    opener = urllib.request.build_opener(_HttpsOnlyRedirects())
    with opener.open(request, timeout=timeout) as response:
        if getattr(response, "status", 200) != 200:
            raise ValueError("feed_http_error")
        data = response.read(MAX_FEED_BYTES + 1)
    if len(data) > MAX_FEED_BYTES:
        raise ValueError("feed_too_large")
    return data


def _dedupe_key(item: dict) -> tuple[str, str]:
    title = _TITLE_KEY.sub("", item["title"]).lower()[:48]
    parsed = urlsplit(item["url"])
    path = parsed.path.rstrip("/")
    return title or item["url"], f"{parsed.netloc}{path}".lower()


def collect_news(
    *,
    now: datetime | None = None,
    feeds: tuple[NewsFeed, ...] = DEFAULT_FEEDS,
    fetch=None,
) -> tuple[list[dict], dict]:
    """Fetch all feeds concurrently and return fresh, de-duplicated items."""
    now = (now or datetime.now(timezone.utc)).astimezone(timezone.utc)
    fetch = fetch or _fetch_bytes
    cutoff = now - timedelta(hours=FRESH_WINDOW_HOURS)
    raw_items = 0
    feeds_ok = 0
    feeds_failed = 0
    by_source: dict[str, list[dict]] = {}

    def one(feed: NewsFeed) -> tuple[str, bool, list[dict]]:
        try:
            return feed.source, True, parse_feed_items(fetch(feed.url), feed.source)
        except Exception:
            return feed.source, False, []

    with ThreadPoolExecutor(max_workers=5, thread_name_prefix="briefing-feed") as pool:
        results = list(pool.map(one, feeds))

    for _source, ok, items in results:
        if ok:
            feeds_ok += 1
        else:
            feeds_failed += 1
        raw_items += len(items)
        fresh = [
            item for item in items
            if item["published_at"] is None or item["published_at"] >= cutoff
        ]
        fresh.sort(key=lambda item: item["published_at"] or datetime.min.replace(tzinfo=timezone.utc), reverse=True)
        by_source.setdefault(fresh[0]["source"] if fresh else "", [])
        for item in fresh[:MAX_PER_FEED]:
            bucket = by_source.setdefault(item["source"], [])
            if len(bucket) < MAX_PER_SOURCE * 2:
                bucket.append(item)

    source_lists: list[list[dict]] = []
    for source_items in by_source.values():
        source_items.sort(
            key=lambda item: item["published_at"] or datetime.min.replace(tzinfo=timezone.utc), reverse=True,
        )
        unique: list[dict] = []
        local_titles: set[str] = set()
        local_urls: set[str] = set()
        for item in source_items:
            title_key, url_key = _dedupe_key(item)
            if title_key in local_titles or url_key in local_urls:
                continue
            local_titles.add(title_key)
            local_urls.add(url_key)
            unique.append(item)
            if len(unique) >= MAX_PER_SOURCE:
                break
        if unique:
            source_lists.append(unique)

    selected: list[dict] = []
    seen_titles: set[str] = set()
    seen_urls: set[str] = set()
    # Round-robin across sources keeps the candidate pool diverse.
    for slot in range(MAX_PER_SOURCE):
        for source_items in source_lists:
            if slot >= len(source_items):
                continue
            item = source_items[slot]
            title_key, url_key = _dedupe_key(item)
            if title_key in seen_titles or url_key in seen_urls:
                continue
            seen_titles.add(title_key)
            seen_urls.add(url_key)
            published = item["published_at"]
            selected.append({
                "id": len(selected) + 1,
                "source": item["source"],
                "title": item["title"],
                "summary": item["summary"],
                "url": item["url"],
                "published_at": published.isoformat().replace("+00:00", "Z") if published else None,
            })
            if len(selected) >= MAX_ITEMS:
                break
        if len(selected) >= MAX_ITEMS:
            break
    stats = {
        "feeds_total": len(feeds),
        "feeds_ok": feeds_ok,
        "feeds_failed": feeds_failed,
        "raw_items": raw_items,
        "selected_items": len(selected),
    }
    return selected, stats
