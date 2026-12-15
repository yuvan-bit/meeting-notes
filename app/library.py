from __future__ import annotations

import json
import re
from datetime import datetime
from pathlib import Path
from typing import Iterable
from uuid import uuid4

from . import config

LIBRARY_DIR = config.LIBRARY_DIR
INDEX_PATH = LIBRARY_DIR / "index.json"

TYPE_LABELS = {"meeting": "会议", "course": "课程"}

COURSE_HINTS = (
    "同学们", "大家好", "老师", "上课", "这节课", "本节课", "本章", "这一章",
    "知识点", "作业", "考试", "复习", "教材", "例题", "定理", "公式", "实验",
    "课程", "课堂", "定义", "证明",
)
MEETING_HINTS = (
    "会议", "项目", "进度", "上线", "需求", "负责人", "决策", "待办", "排期",
    "评审", "汇报", "客户", "预算", "风险", "方案", "交付", "产品",
)


def detect_content_type(text: str) -> str:
    course_score = sum(text.count(word) for word in COURSE_HINTS)
    meeting_score = sum(text.count(word) for word in MEETING_HINTS)
    return "course" if course_score > meeting_score else "meeting"


def type_label(content_type: str) -> str:
    return TYPE_LABELS.get(content_type, content_type)


def sanitize_topic(topic: str, limit: int = 40) -> str:
    text = re.sub(r'[\\/:*?"<>|\r\n\t]+', " ", topic or "")
    text = re.sub(r"\s+", " ", text).strip(" .")
    if not text:
        return "未命名"
    return text[:limit].rstrip(" .")


GENERIC_TOPICS = {
    "audio",
    "音频",
    "录音",
    "语音",
    "未命名",
    "untitled",
    "voice",
    "voice memo",
    "memo",
    "sound",
    "record",
    "recording",
    "会议纪要",
    "课程笔记",
    "课堂笔记",
    "纪要",
    "笔记",
    "摘要",
    "总结",
    "内容摘要",
    "语音转写质量分析报告",
    "会议/讲座纪要与内容摘要",
}
GENERIC_TOPIC_RE = re.compile(
    r"^(?:audio|音频|录音|语音|未命名(?:录音)?|untitled|voice|memo|sound|record(?:ing)?)[\s_\-]*\d*$",
    re.IGNORECASE,
)
BAD_TOPIC_RE = re.compile(
    r"(?:语音)?转写质量|记录分析|识别错误|语义不明|内容摘要|课程核心主题|"
    r"各段落|总体概况|待确认|总结与建议|关键错误词表|本段要点|例题|疑问"
)
META_LINE_PREFIXES = (
    "这是一份",
    "这份文档",
    "基于您提供的",
    "根据您提供的",
    "以下是",
    "鉴于前文",
    "由于原始",
    "相反",
    "我将",
    "我们将",
    "为您",
    "以便您",
    "好的",
    "收到",
)
DOC_TITLE_PREFIXES = {
    "会议纪要",
    "课程笔记",
    "课堂笔记",
    "纪要",
    "笔记",
    "录音转写",
    "转写",
}


def is_generic_topic(topic: str) -> bool:
    value = re.sub(r"\s+", " ", str(topic or "")).strip(" ._-")
    if not value:
        return True
    lower = value.lower()
    if lower in GENERIC_TOPICS or GENERIC_TOPIC_RE.fullmatch(lower):
        return True
    for prefix in ("未命名", "audio", "音频", "录音", "recording", "untitled", "voice memo"):
        if lower.startswith(prefix) and len(lower) <= 30:
            return True
    return False


def _clean_title(text: str) -> str:
    value = str(text or "").strip()
    value = re.sub(r"^#{1,6}\s*", "", value)
    value = re.sub(r"^[\-*>\s]+", "", value)
    value = value.replace("**", "").replace("__", "").strip()
    value = re.sub(r"^\d+[.、)]\s*", "", value)
    value = re.sub(r"^[一二三四五六七八九十]+[、.]\s*", "", value)
    value = re.sub(r"^第\s*\d+(?:\s*[-–]\s*\d+)?\s*段\s*[：:]\s*", "", value)
    value = re.sub(
        r"^(?:课程主题|会议主题|议题|主题|教学内容|课程名称|"
        r"一句话摘要|一句话概括|摘要|概括)\s*[：:]\s*",
        "",
        value,
    )
    value = re.sub(
        r"[（(]\s*(?:第\s*\d+[^）)]*|核心知识点|重点|补充)\s*[）)]\s*$",
        "",
        value,
    )
    value = re.sub(r"\s+", " ", value).strip("：:，,。；; ")
    return value[:60].strip()


def _topic_acceptable(topic: str) -> bool:
    return (
        len(topic) >= 4
        and not is_generic_topic(topic)
        and not BAD_TOPIC_RE.search(topic)
    )


def _iter_headings(markdown: str) -> list[tuple[int, str]]:
    headings = []
    for line in markdown.splitlines():
        match = re.match(r"^(#{1,6})\s+(.*)$", line.strip())
        if match:
            headings.append((len(match.group(1)), match.group(2).strip()))
    return headings


def _split_heading_colon(raw: str) -> tuple[str, str]:
    text = re.sub(r"^[\-*>\s]+", "", raw).replace("**", "").strip()
    if "：" not in text:
        return "", ""
    prefix, rest = text.split("：", 1)
    return prefix.strip(), rest.strip()


def _extract_exact_section(markdown: str, names: Iterable[str]) -> str:
    wanted = {name.strip() for name in names}
    lines = markdown.splitlines()
    for index, line in enumerate(lines):
        match = re.match(r"^(#{1,4})\s+(.*)$", line.strip())
        if not match:
            continue
        heading = _clean_title(match.group(2))
        heading = re.sub(r"^[^\w\u4e00-\u9fff]+", "", heading).strip()
        if heading not in wanted:
            continue
        for candidate in lines[index + 1 :]:
            value = candidate.strip()
            if not value or value.startswith("#"):
                continue
            cleaned = _clean_title(value)
            if cleaned and not re.fullmatch(r"[|\-\s:.]+", cleaned):
                return cleaned
    return ""


def _is_meta_line(line: str) -> bool:
    value = line.strip()
    if any(value.startswith(prefix) for prefix in META_LINE_PREFIXES):
        return True
    return ("语音识别" in value or "转写" in value) and any(
        word in value for word in ("整理", "分析", "重构")
    )


def derive_topic(
    markdown: str,
    content_type: str,
    fallbacks: Iterable[str] = (),
) -> str:
    keywords = (
        ("课程主题", "课程名称", "课题")
        if content_type == "course"
        else ("会议主题", "议题")
    )
    for keyword in (*keywords, "主题"):
        value = extract_section(markdown, (keyword,))
        if _topic_acceptable(value):
            return value

    headings = _iter_headings(markdown)
    for level, raw in headings:
        if level > 2:
            continue
        prefix, rest = _split_heading_colon(raw)
        if prefix in DOC_TITLE_PREFIXES:
            candidate = _clean_title(rest)
            if _topic_acceptable(candidate):
                return candidate

    early = " ".join(
        line.strip() for line in markdown.splitlines()[:25] if line.strip()
    )
    patterns = (
        r"内容主要围绕(.+?)展开",
        r"主要围绕(.+?)展开",
        r"关于(.+?)的(?:会议记录|会议|讲座|课程|课堂|录音|记录|整理)",
        r"对(.+?)的(?:会议记录|会议|讲座|课程|课堂|录音|记录|整理)",
    )
    for pattern in patterns:
        match = re.search(pattern, early)
        if match:
            candidate = _clean_title(match.group(1))
            if _topic_acceptable(candidate):
                return candidate

    for level, raw in headings:
        prefix, rest = _split_heading_colon(raw)
        if not rest or re.match(r"^第\s*\d+", prefix):
            continue
        candidate = _clean_title(rest)
        if _topic_acceptable(candidate):
            return candidate

    segment_topics: list[tuple[bool, str]] = []
    for level, raw in headings:
        prefix, rest = _split_heading_colon(raw)
        if not rest or not re.match(r"^第\s*\d+", prefix):
            continue
        candidate = _clean_title(rest)
        if _topic_acceptable(candidate):
            segment_topics.append((("核心" in rest or "重点" in rest), candidate))
    for core, candidate in segment_topics:
        if core:
            return candidate
    if segment_topics:
        return segment_topics[0][1]

    for line in markdown.splitlines():
        value = line.strip()
        if not value or value.startswith(("#", "|", "---")):
            continue
        if _is_meta_line(value):
            continue
        candidate = _clean_title(value.split("。")[0])
        if _topic_acceptable(candidate):
            return candidate

    for fallback in fallbacks:
        candidate = _clean_title(str(fallback or "").split("。")[0])
        if _topic_acceptable(candidate):
            return candidate[:40].rstrip(" .")
    return f"未命名{type_label(content_type)}"


def derive_summary(markdown: str, limit: int = 240) -> str:
    for names in (("一句话摘要", "一句话概括"), ("摘要", "概括")):
        value = _extract_exact_section(markdown, names)
        if value:
            return value[:limit]
    for line in markdown.splitlines():
        value = line.strip()
        if not value or value.startswith(("#", "|", "---")):
            continue
        if _is_meta_line(value):
            continue
        candidate = _clean_title(value)
        if len(candidate) >= 10:
            return candidate[:limit]
    return ""


def extract_section(markdown: str, names: Iterable[str]) -> str:
    wanted = tuple(names)
    lines = markdown.splitlines()
    for index, line in enumerate(lines):
        heading = line.strip()
        match = re.match(r"^#{2,4}\s+(.*)$", heading)
        if not match or not any(name in match.group(1) for name in wanted):
            continue
        for candidate in lines[index + 1:]:
            value = _clean_title(candidate)
            if value and not re.fullmatch(r"[|\-\s:.]+", value):
                return value
    return ""


def create_entry_dir(created: datetime, content_type: str, topic: str) -> Path:
    month_dir = LIBRARY_DIR / created.strftime("%Y") / created.strftime("%m")
    month_dir.mkdir(parents=True, exist_ok=True)
    stem = (
        f"{created.strftime('%Y-%m-%d_%H%M')}"
        f"_{type_label(content_type)}_{sanitize_topic(topic)}"
    )
    candidate = month_dir / stem
    suffix = 2
    while candidate.exists():
        candidate = month_dir / f"{stem}_{suffix}"
        suffix += 1
    candidate.mkdir(parents=True)
    return candidate


def _load_meta(path: Path) -> dict | None:
    try:
        data = json.loads(path.read_text(encoding="utf-8"))
    except Exception:
        return None
    if not isinstance(data, dict):
        return None
    try:
        data["path"] = path.parent.relative_to(LIBRARY_DIR).as_posix()
    except ValueError:
        return None
    return data


def scan_entries() -> list[dict]:
    if not LIBRARY_DIR.exists():
        return []
    entries: list[dict] = []
    for meta_path in LIBRARY_DIR.glob("*/*/*/meta.json"):
        meta = _load_meta(meta_path)
        if meta is not None:
            entries.append(meta)
    entries.sort(key=lambda item: item.get("created_at", ""), reverse=True)
    return entries


def rebuild_index() -> list[dict]:
    entries = scan_entries()
    LIBRARY_DIR.mkdir(parents=True, exist_ok=True)
    temp = INDEX_PATH.with_suffix(f".{uuid4().hex}.tmp")
    temp.write_text(
        json.dumps(
            {
                "updated_at": datetime.now().isoformat(timespec="seconds"),
                "entries": entries,
            },
            ensure_ascii=False,
            indent=2,
        ),
        encoding="utf-8",
    )
    temp.replace(INDEX_PATH)
    return entries


def list_entries() -> list[dict]:
    if not INDEX_PATH.exists():
        return rebuild_index()
    try:
        data = json.loads(INDEX_PATH.read_text(encoding="utf-8"))
        entries = data.get("entries", [])
        if isinstance(entries, list) and entries:
            return entries
    except Exception:
        pass
    return rebuild_index()


def filter_entries(
    entries: list[dict],
    type_filter: str = "全部",
    search: str = "",
) -> list[dict]:
    result = entries
    if type_filter in TYPE_LABELS.values():
        result = [item for item in result if item.get("type_label") == type_filter]
    keyword = (search or "").strip().lower()
    if keyword:
        def haystack(item: dict) -> str:
            parts = [
                str(item.get("topic", "")),
                str(item.get("summary", "")),
                str(item.get("source", "")),
                " ".join(item.get("tags", []) or []),
            ]
            return " ".join(parts).lower()

        result = [item for item in result if keyword in haystack(item)]
    return result


def entry_label(entry: dict) -> str:
    created = str(entry.get("created_at", "")).replace("T", " ")[:16]
    label = {"pending": "[待总结] ", "transcript_only": "[仅转写] "}.get(entry.get("summary_status"), "")
    return (
        f"{label}{created}｜{entry.get('type_label', '')}｜"
        f"{entry.get('topic', '未命名')}"
    )


def entry_path(entry: dict) -> Path:
    return LIBRARY_DIR / entry["path"]


def entry_file_paths(entry: dict) -> list[str]:
    root = entry_path(entry)
    paths: list[str] = []
    seen: set[str] = set()
    for name in (entry.get("files") or {}).values():
        candidate = root / name
        if candidate.is_file() and str(candidate) not in seen:
            seen.add(str(candidate))
            paths.append(str(candidate))
    return paths


def read_text_file(path: str | Path, limit: int = 600_000) -> str:
    candidate = Path(path)
    try:
        text = candidate.read_text(encoding="utf-8", errors="replace")
    except Exception as exc:
        return f"无法读取文件：{exc}"
    if len(text) > limit:
        return text[:limit] + "\n\n…（内容过长，已截断）"
    return text
