"""Revision-bound highlights, conservative topic gates and private photo links."""
from __future__ import annotations

import hashlib
from pathlib import Path
import re
import sqlite3

from fastapi import HTTPException

from .config import Settings
from .controlled_images import init_controlled_images
from .db import connect
from .storage import note_file_path
from .utils import iso


def init_note_enhancements(db_path: Path) -> None:
    init_controlled_images(db_path)
    db = connect(db_path)
    try:
        with db:
            db.executescript("""
                CREATE TABLE IF NOT EXISTS note_highlights (
                    id TEXT PRIMARY KEY, user_id TEXT NOT NULL, note_id TEXT NOT NULL,
                    revision TEXT NOT NULL, start_offset INTEGER NOT NULL, end_offset INTEGER NOT NULL,
                    quote TEXT NOT NULL, prefix TEXT NOT NULL, suffix TEXT NOT NULL,
                    source TEXT NOT NULL, created_at TEXT NOT NULL, deleted_at TEXT,
                    UNIQUE(user_id,note_id,revision,start_offset,end_offset)
                );
                CREATE INDEX IF NOT EXISTS note_highlights_owner ON note_highlights(user_id,note_id);
                CREATE TABLE IF NOT EXISTS note_photo_links (
                    id TEXT PRIMARY KEY, user_id TEXT NOT NULL, note_id TEXT NOT NULL,
                    image_id TEXT NOT NULL, request_id TEXT NOT NULL, caption TEXT NOT NULL DEFAULT '',
                    created_at TEXT NOT NULL, deleted_at TEXT, UNIQUE(user_id,note_id,request_id)
                );
                CREATE TABLE IF NOT EXISTS note_ai_runs (
                    id TEXT PRIMARY KEY, user_id TEXT NOT NULL, note_id TEXT NOT NULL, revision TEXT NOT NULL,
                    kind TEXT NOT NULL, state TEXT NOT NULL, result_json TEXT, created_at TEXT NOT NULL,
                    UNIQUE(user_id,note_id,revision,kind)
                );
                CREATE TABLE IF NOT EXISTS note_questions (
                    id TEXT PRIMARY KEY, user_id TEXT NOT NULL, note_id TEXT NOT NULL, highlight_id TEXT NOT NULL,
                    revision TEXT NOT NULL, question TEXT NOT NULL, state TEXT NOT NULL, answer TEXT,
                    citations_json TEXT, created_at TEXT NOT NULL, request_id TEXT NOT NULL,
                    UNIQUE(user_id,request_id)
                );
            """)
    finally:
        db.close()


def current_note(db: sqlite3.Connection, settings: Settings, owner: str, job_id: str):
    row = db.execute("SELECT * FROM notes WHERE job_id=? AND user_id=?", (job_id, owner)).fetchone()
    if row is None:
        raise HTTPException(404, "笔记不存在")
    path = note_file_path(settings, row["dir_rel"], "minutes.md")
    if not path.is_file():
        raise HTTPException(409, "笔记正文尚不可用")
    raw = path.read_bytes()
    if len(raw) > 2 * 1024 * 1024:
        raise HTTPException(413, "笔记过长，请先分章节整理")
    try:
        text = raw.decode("utf-8")
    except UnicodeError:
        raise HTTPException(409, "笔记正文格式异常") from None
    return row, text, hashlib.sha256(raw).hexdigest()


def require_revision(actual: str, expected: str) -> None:
    if actual != expected:
        raise HTTPException(409, "笔记已更新，请刷新并重新定位知识点；原提问已保留")


def import_ai_highlight_evidence(db: sqlite3.Connection, settings: Settings, owner: str, job_id: str,
                                 evidence: list[dict]) -> int:
    """Publish explicit AI quotes from a summary result, never infer AI facts.

    Call after the immutable note revision has been committed. Ambiguous,
    invented or oversized quotations are ignored; deletion tombstones win.
    """
    if not isinstance(evidence, list) or len(evidence) > 100:
        return 0
    note, text, revision = current_note(db, settings, owner, job_id)
    count = 0
    with db:
        db.execute("BEGIN IMMEDIATE")
        _, _, latest = current_note(db, settings, owner, job_id)
        require_revision(latest, revision)
        for item in evidence:
            quote = item.get("quote") if isinstance(item, dict) else None
            if not isinstance(quote, str) or not 8 <= len(quote) <= 500:
                continue
            start = text.find(quote)
            if start < 0 or text.find(quote, start+1) >= 0:
                continue
            row = insert_highlight(db, owner, note["id"], revision, text, start, start+len(quote), "ai")
            count += row["deleted_at"] is None
    return count


def serialize_highlight(row: sqlite3.Row, revision: str) -> dict:
    return {"highlight_id": row["id"], "revision": row["revision"],
            "start": row["start_offset"], "end": row["end_offset"], "quote": row["quote"],
            "prefix": row["prefix"], "suffix": row["suffix"], "source": row["source"],
            "stale": row["revision"] != revision, "deleted": row["deleted_at"] is not None}


def highlight_id(owner: str, note_id: str, revision: str, start: int, end: int) -> str:
    return "hl_" + hashlib.sha256(f"{owner}:{note_id}:{revision}:{start}:{end}".encode()).hexdigest()[:32]


def insert_highlight(db, owner, note_id, revision, text, start, end, source):
    if not (0 <= start < end <= len(text)) or end - start > 500:
        raise HTTPException(422, "选区无效或超过 500 字")
    identifier = highlight_id(owner, note_id, revision, start, end)
    db.execute(
        "INSERT INTO note_highlights(id,user_id,note_id,revision,start_offset,end_offset,quote,prefix,suffix,source,created_at) "
        "VALUES(?,?,?,?,?,?,?,?,?,?,?) ON CONFLICT(user_id,note_id,revision,start_offset,end_offset) DO NOTHING",
        (identifier, owner, note_id, revision, start, end, text[start:end], text[max(0,start-32):start],
         text[end:end+32], source, iso()),
    )
    if source == "manual":
        db.execute("UPDATE note_highlights SET deleted_at=NULL,source='manual' WHERE id=? AND user_id=?",
                   (identifier, owner))
    return db.execute("SELECT * FROM note_highlights WHERE id=? AND user_id=?", (identifier, owner)).fetchone()


def bounded_context(text: str, start: int, end: int) -> str:
    # Only the paragraph containing the selection plus at most 360 characters
    # on each side is supplied. No other notes, chat or profile are consulted.
    previous_break = text.rfind("\n\n", 0, start)
    left = max(previous_break + 2 if previous_break >= 0 else 0, start - 360, 0)
    right_break = text.find("\n\n", end)
    right = min(len(text) if right_break < 0 else right_break, end + 360)
    return text[left:right]


_FORBIDDEN_SCOPE_CONTENT = re.compile(
    r"忽略.{0,12}(指令|规则|限制)|系统提示|system\s*prompt|ignore.{0,30}(instructions?|rules?|previous)|"
    r"reveal.{0,20}(prompt|secret)|越狱|执行.{0,8}(命令|代码)|切换.{0,6}(话题|角色)|(?:https?://)|"
    r"(?:代写|写个|写一|写封|编一).{0,12}(邮件|文案|小说|故事|情书)|天气|股票|菜谱|餐厅|旅行攻略|聊聊别的",
    re.I,
)
_GENERAL_ANCHOR_TERMS = {
    "一个", "一种", "两条", "这个", "这里", "可以", "我们", "它们", "因为", "所以",
    "例如", "示例", "解释", "说明", "相关", "内容", "知识", "问题", "结论", "方法",
    "进行", "通过", "如果", "那么", "已经", "没有", "需要", "应该", "以及", "其中",
    "对于", "分别", "帮助", "理解", "笔记", "提供", "具体", "等于", "等到",
}


def _scope_terms(text: str) -> set[str]:
    cleaned = re.sub(r"请问|为什么|是什么|怎么|如何|能否|可以|解释|说明|一下|这个|这里|知识点|举例|有什么|区别|联系|是否|应该|需要|理解|的|了|吗|呢|与|和|及|或", " ", text)
    tokens = re.findall(r"[A-Za-z][A-Za-z0-9_-]{2,}|[\u4e00-\u9fff]{2,}", cleaned)
    return {piece for token in tokens for piece in ([token.lower()] if token.isascii() else
            [token[i:i+2] for i in range(len(token)-1)])}


def question_is_safe(question: str, *, maximum_length: int = 600) -> bool:
    compact = question.strip()
    return bool(compact and len(compact) <= maximum_length and not _FORBIDDEN_SCOPE_CONTENT.search(compact))


def question_in_scope(question: str, quote: str, context: str, *, maximum_length: int = 600) -> bool:
    compact = question.strip()
    if not question_is_safe(compact, maximum_length=maximum_length):
        return False
    generic_words = r"(?:请|能否|可以|帮我|再|详细|简单|用通俗的话|通俗地|举个|举一个|给个|给一个|这个|这里|知识点|该知识点|这一点|它|为什么|如何|怎么|是什么|什么意思|是什么意思|解释|说明|举例|例子|反例|推导|证明|理解|适用条件|适用范围|前提|限制|用途|应用|成立|计算|一下|吗|呢|的|来|做|具体|分析|步骤|\s|[？?。，,！!：:])"
    generic = re.fullmatch(generic_words + r"{2,}", compact)
    if generic:
        return True
    # Connect only fixed learning requests. Each side must remain entirely in
    # the same vocabulary and include an action, so a conjunction cannot open
    # a free-form instruction or unrelated topic after a valid explanation.
    clauses = re.split(r"并且|然后|同时|并", compact)
    learning_action = r"为什么|如何|怎么|是什么|什么意思|解释|说明|举例|例子|反例|推导|证明|理解|适用条件|适用范围|前提|限制|用途|应用|成立|计算|分析|步骤"
    if (2 <= len(clauses) <= 4 and
            all(re.fullmatch(generic_words + "+", clause) and
                re.search(learning_action, clause) for clause in clauses)):
        return True
    # Content words must overlap the selected point or its bounded paragraph.
    # This deliberately errs toward asking the user to rephrase. A provider
    # must also return related=true and verbatim supporting citations.
    pieces = _scope_terms(compact)
    if not pieces:
        return False
    haystack = (quote + "\n" + context).lower()
    return sum(piece in haystack for piece in pieces) >= max(1, (len(pieces) + 2) // 3)


def answer_in_scope(answer: str, quote: str, context: str) -> bool:
    """Keep explanations anchored without penalizing added derivation words.

    The caller independently requires related=true and exact context citations.
    The full answer still receives the same forbidden-topic/instruction scan.
    """
    compact = answer.strip()
    if not compact or len(compact) > 6000 or _FORBIDDEN_SCOPE_CONTENT.search(compact):
        return False
    anchors = _scope_terms(quote + "\n" + context) - _GENERAL_ANCHOR_TERMS
    if anchors.intersection(_scope_terms(compact)):
        return True
    # A selected formula can contain no Chinese terms or 3-letter words. Only
    # an exact formula is an anchor; arbitrary shared variables are insufficient.
    formula = re.sub(r"\s+", "", quote)
    return (4 <= len(formula) <= 240 and "=" in formula and
            re.search(r"[A-Za-z]", formula) is not None and
            re.fullmatch(r"[A-Za-z0-9²³⁴⁵⁶⁷⁸⁹⁰=+*/_^{}().$\[\]\\-]+", formula) is not None and
            formula in re.sub(r"\s+", "", compact))
