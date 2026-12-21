from __future__ import annotations

import hashlib
import json
import sqlite3
from typing import Literal

from fastapi import APIRouter, Depends, HTTPException, Query, Request
from fastapi.responses import StreamingResponse
from pydantic import BaseModel, Field

from ..config import Settings
from ..controlled_images import MAX_IMAGE_BYTES, get_image, router as image_router, serialize_image, store_image
from ..deps import get_db, get_settings, require_device
from ..note_enhancements import answer_in_scope, bounded_context, current_note, highlight_id, question_in_scope, question_is_safe, require_revision, serialize_highlight, insert_highlight
from ..utils import iso, new_id

router = APIRouter(tags=["note-enhancements"])
router.include_router(image_router)


class RevisionRequest(BaseModel):
    revision: str = Field(pattern=r"^[a-f0-9]{64}$")


class HighlightRequest(RevisionRequest):
    start: int = Field(ge=0, le=2_000_000)
    end: int = Field(ge=1, le=2_000_000)
    quote: str = Field(min_length=1, max_length=500)


class QuestionRequest(RevisionRequest):
    question: str = Field(min_length=1, max_length=600)
    request_id: str = Field(pattern=r"^[a-zA-Z0-9_-]{8,80}$")


def _provider(request: Request):
    provider = getattr(request.app.state, "note_ai_provider", None)
    if provider is None:
        raise HTTPException(503, "知识点 AI 尚未配置；选区和提问已保留，可稍后重试")
    return provider


@router.get("/notes/{job_id}/enhancements")
def enhancements(job_id: str, request: Request, device: dict = Depends(require_device),
                 db: sqlite3.Connection = Depends(get_db), settings: Settings = Depends(get_settings)):
    note, text, revision = current_note(db, settings, device["user_id"], job_id)
    highlights = db.execute(
        "SELECT * FROM note_highlights WHERE user_id=? AND note_id=? AND deleted_at IS NULL ORDER BY start_offset",
        (device["user_id"], note["id"]),
    ).fetchall()
    photos = db.execute(
        "SELECT p.*,i.width,i.height,i.size_bytes,i.purpose FROM note_photo_links p "
        "JOIN controlled_images i ON i.id=p.image_id AND i.user_id=p.user_id "
        "WHERE p.user_id=? AND p.note_id=? AND p.deleted_at IS NULL AND i.deleted_at IS NULL ORDER BY p.created_at",
        (device["user_id"], note["id"]),
    ).fetchall()
    runs = db.execute("SELECT state FROM note_ai_runs WHERE user_id=? AND note_id=? AND revision=? AND kind LIKE 'highlights:%'",
                      (device["user_id"], note["id"], revision)).fetchall()
    expected_chunks = (len(text) + 6499) // 6500
    state = "not_started" if not runs else ("uncertain" if any(r["state"] != "succeeded" for r in runs) else
            ("succeeded" if len(runs) == expected_chunks else "partial"))
    return {"revision": revision, "ai_available": getattr(request.app.state, "note_ai_provider", None) is not None,
            "generation_state": state, "highlights": [serialize_highlight(h, revision) for h in highlights],
            "photos": [{"photo_id": p["id"], "caption": p["caption"], "image_id": p["image_id"],
                         "width": p["width"], "height": p["height"]} for p in photos]}


@router.post("/notes/{job_id}/highlights", status_code=201)
def add_highlight(job_id: str, payload: HighlightRequest, device: dict = Depends(require_device),
                  db: sqlite3.Connection = Depends(get_db), settings: Settings = Depends(get_settings)):
    note, text, revision = current_note(db, settings, device["user_id"], job_id)
    require_revision(revision, payload.revision)
    if text[payload.start:payload.end] != payload.quote:
        raise HTTPException(409, "选区与当前原文不一致，请重新选择")
    with db:
        db.execute("BEGIN IMMEDIATE")
        _, latest_text, latest_revision = current_note(db, settings, device["user_id"], job_id)
        require_revision(latest_revision, revision)
        row = insert_highlight(db, device["user_id"], note["id"], revision, text, payload.start, payload.end, "manual")
    return serialize_highlight(row, revision)


@router.delete("/notes/{job_id}/highlights/{highlight_id}")
def delete_highlight(job_id: str, highlight_id: str, device: dict = Depends(require_device),
                     db: sqlite3.Connection = Depends(get_db), settings: Settings = Depends(get_settings)):
    note, _, _ = current_note(db, settings, device["user_id"], job_id)
    with db:
        changed = db.execute(
            "UPDATE note_highlights SET deleted_at=COALESCE(deleted_at,?) WHERE id=? AND note_id=? AND user_id=?",
            (iso(), highlight_id, note["id"], device["user_id"]),
        ).rowcount
    if not changed:
        raise HTTPException(404, "知识点不存在")
    return {"deleted": True}


def _ai_highlight_ranges(chunk: str, proposals: object, offset: int) -> list[tuple[int, int]]:
    """Accept only short, verbatim, non-overlapping quotes from the bounded model output."""
    if not isinstance(proposals, list) or len(proposals) > 12:
        raise ValueError()
    result: list[tuple[int, int]] = []
    for proposal in proposals:
        quote = proposal.get("quote") if isinstance(proposal, dict) else None
        if not isinstance(quote, str) or not 4 <= len(quote) <= 80:
            continue
        at = chunk.find(quote)
        if at < 0 or chunk.find(quote, at+1) >= 0:
            continue
        start, end = offset + at, offset + at + len(quote)
        if any(not (end <= existing_start or start >= existing_end) for existing_start, existing_end in result):
            continue
        result.append((start, end))
    return result


@router.post("/notes/{job_id}/highlights/generate")
def generate_highlights(job_id: str, payload: RevisionRequest, request: Request, refresh: bool = False,
                        device: dict = Depends(require_device),
                        db: sqlite3.Connection = Depends(get_db), settings: Settings = Depends(get_settings)):
    note, text, revision = current_note(db, settings, device["user_id"], job_id)
    require_revision(revision, payload.revision)
    provider = _provider(request)
    # Bounded chunks cover the entire note and preserve global character offsets.
    # Each chunk has a durable receipt before network I/O. An unknown call is
    # never blindly repeated after a timeout or process restart.
    chunks = [(offset, text[offset:offset+7000]) for offset in range(0, len(text), 6500)]
    if len(chunks) > 80:
        raise HTTPException(413, "笔记过长，自动识别请按章节进行")
    if refresh:
        # Explicit user refresh: run all chunks first, then replace only AI highlights
        # atomically. Manual highlights and previously user-deleted quotes are preserved.
        all_ranges: list[tuple[int, int]] = []
        for offset, chunk in chunks:
            try:
                proposals = provider.highlights(chunk)
                ranges = _ai_highlight_ranges(chunk, proposals, offset)
            except Exception:
                return {"state": "uncertain", "message": "识别结果尚不确定，原有知识点已保留，请稍后再试"}
            for start, end in ranges:
                if any(not (end <= existing_start or start >= existing_end) for existing_start, existing_end in all_ranges):
                    continue
                all_ranges.append((start, end))
        owner = device["user_id"]
        with db:
            db.execute("BEGIN IMMEDIATE")
            _, _, latest = current_note(db, settings, owner, job_id)
            require_revision(latest, revision)
            existing = db.execute(
                "SELECT * FROM note_highlights WHERE user_id=? AND note_id=? AND revision=?",
                (owner, note["id"], revision),
            ).fetchall()
            by_id = {row["id"]: row for row in existing}
            kept: set[str] = set()
            for start, end in all_ranges:
                identifier = highlight_id(owner, note["id"], revision, start, end)
                row = by_id.get(identifier)
                if row is not None:
                    if row["deleted_at"] is None:
                        kept.add(identifier)
                    continue
                inserted = insert_highlight(db, owner, note["id"], revision, text, start, end, "ai")
                if inserted is not None and inserted["deleted_at"] is None:
                    kept.add(inserted["id"])
            deleted_at = iso()
            for row in existing:
                if row["source"] == "ai" and row["deleted_at"] is None and row["id"] not in kept:
                    db.execute(
                        "UPDATE note_highlights SET deleted_at=? WHERE id=? AND user_id=?",
                        (deleted_at, row["id"], owner),
                    )
            for index in range(len(chunks)):
                kind = f"highlights:{index}"
                prior = db.execute(
                    "SELECT id FROM note_ai_runs WHERE user_id=? AND note_id=? AND revision=? AND kind=?",
                    (owner, note["id"], revision, kind),
                ).fetchone()
                if prior:
                    db.execute("UPDATE note_ai_runs SET state='succeeded' WHERE id=?", (prior["id"],))
                else:
                    db.execute(
                        "INSERT INTO note_ai_runs(id,user_id,note_id,revision,kind,state,created_at) VALUES(?,?,?,?,?,'succeeded',?)",
                        (new_id("nai"), owner, note["id"], revision, kind, iso()),
                    )
        return {"state": "succeeded"}
    for index, (offset, chunk) in enumerate(chunks):
        kind = f"highlights:{index}"
        with db:
            db.execute("BEGIN IMMEDIATE")
            prior = db.execute("SELECT * FROM note_ai_runs WHERE user_id=? AND note_id=? AND revision=? AND kind=?",
                               (device["user_id"], note["id"], revision, kind)).fetchone()
            if prior:
                if prior["state"] != "succeeded":
                    return {"state": "uncertain", "message": "识别结果尚不确定，已保留记录，未重复提交"}
                continue
            run_id = new_id("nai")
            db.execute("INSERT INTO note_ai_runs(id,user_id,note_id,revision,kind,state,created_at) VALUES(?,?,?,?,?,'submitting',?)",
                       (run_id, device["user_id"], note["id"], revision, kind, iso()))
        try:
            proposals = provider.highlights(chunk)
            ranges = _ai_highlight_ranges(chunk, proposals, offset)
        except Exception:
            with db:
                db.execute("UPDATE note_ai_runs SET state='uncertain' WHERE id=?", (run_id,))
            return {"state": "uncertain", "message": "识别结果尚不确定，已保留记录，未重复提交"}
        with db:
            db.execute("BEGIN IMMEDIATE")
            _, _, latest = current_note(db, settings, device["user_id"], job_id)
            require_revision(latest, revision)
            for start, end in ranges:
                insert_highlight(db, device["user_id"], note["id"], revision, text, start, end, "ai")
            db.execute("UPDATE note_ai_runs SET state='succeeded' WHERE id=?", (run_id,))
    return {"state": "succeeded"}


def _question_result(row):
    return {"question_id": row["id"], "state": row["state"], "answer": row["answer"] or "",
            "citations": json.loads(row["citations_json"] or "[]")}


def _sse(event: str, value: dict) -> str:
    return f"event: {event}\ndata: {json.dumps(value, ensure_ascii=False, separators=(',', ':'))}\n\n"


def _save_question(db, settings, owner: str, job_id: str, highlight_id: str, revision: str,
                   question_id: str, state: str, answer: str = "", citations: list[str] | None = None):
    with db:
        db.execute("BEGIN IMMEDIATE")
        try:
            _, _, latest = current_note(db, settings, owner, job_id)
            active = db.execute("SELECT 1 FROM note_highlights WHERE id=? AND user_id=? AND deleted_at IS NULL",
                                (highlight_id, owner)).fetchone()
        except HTTPException:
            latest, active = None, None
        if latest != revision or not active:
            state, answer, citations = "stale", "笔记或知识点已变化，请刷新后重新提问", []
        db.execute("UPDATE note_questions SET state=?,answer=?,citations_json=? WHERE id=? AND user_id=?",
                   (state, answer, json.dumps(citations or [], ensure_ascii=False), question_id, owner))
        row = db.execute("SELECT * FROM note_questions WHERE id=? AND user_id=?", (question_id, owner)).fetchone()
    return _question_result(row)


@router.get("/notes/{job_id}/highlights/{highlight_id}/questions")
def highlight_questions(job_id: str, highlight_id: str,
                        limit: int = Query(default=20, ge=1, le=50),
                        cursor: str | None = Query(default=None, min_length=4, max_length=80),
                        device: dict = Depends(require_device), db: sqlite3.Connection = Depends(get_db),
                        settings: Settings = Depends(get_settings)):
    owner = device["user_id"]
    note, _, current_revision = current_note(db, settings, owner, job_id)
    highlight = db.execute(
        "SELECT deleted_at FROM note_highlights WHERE id=? AND user_id=? AND note_id=?",
        (highlight_id, owner, note["id"]),
    ).fetchone()
    if highlight is None:
        raise HTTPException(404, "知识点不存在")

    cursor_row = None
    if cursor is not None:
        cursor_row = db.execute(
            "SELECT id,created_at FROM note_questions WHERE id=? AND user_id=? AND note_id=? AND highlight_id=?",
            (cursor, owner, note["id"], highlight_id),
        ).fetchone()
        if cursor_row is None:
            raise HTTPException(400, "历史记录游标无效，请刷新后重试")

    sql = "SELECT * FROM note_questions WHERE user_id=? AND note_id=? AND highlight_id=?"
    params: list[object] = [owner, note["id"], highlight_id]
    if cursor_row is not None:
        sql += " AND (created_at < ? OR (created_at = ? AND id < ?))"
        params.extend((cursor_row["created_at"], cursor_row["created_at"], cursor_row["id"]))
    sql += " ORDER BY created_at DESC,id DESC LIMIT ?"
    params.append(limit + 1)
    rows = db.execute(sql, params).fetchall()
    has_more = len(rows) > limit
    page = rows[:limit]
    items = [{"question_id": row["id"], "highlight_id": row["highlight_id"],
              "revision": row["revision"], "question": row["question"], "state": row["state"],
              "answer": row["answer"] or "", "citations": json.loads(row["citations_json"] or "[]"),
              "created_at": row["created_at"], "stale": row["revision"] != current_revision}
             for row in page]
    return {"current_revision": current_revision, "highlight_deleted": highlight["deleted_at"] is not None,
            "items": items, "has_more": has_more,
            "next_cursor": page[-1]["id"] if has_more and page else None}


@router.post("/notes/{job_id}/highlights/{highlight_id}/question")
def ask_highlight(job_id: str, highlight_id: str, payload: QuestionRequest, request: Request,
                   device: dict = Depends(require_device), db: sqlite3.Connection = Depends(get_db),
                   settings: Settings = Depends(get_settings)):
    owner = device["user_id"]
    note, text, revision = current_note(db, settings, owner, job_id)
    require_revision(revision, payload.revision)
    highlight = db.execute("SELECT * FROM note_highlights WHERE id=? AND user_id=? AND note_id=? AND deleted_at IS NULL",
                           (highlight_id, owner, note["id"])).fetchone()
    if highlight is None:
        raise HTTPException(404, "知识点不存在")
    require_revision(revision, highlight["revision"])
    if text[highlight["start_offset"]:highlight["end_offset"]] != highlight["quote"]:
        raise HTTPException(409, "知识点原文已失配，请重新定位")
    context = bounded_context(text, highlight["start_offset"], highlight["end_offset"])
    if not question_in_scope(payload.question, highlight["quote"], context):
        raise HTTPException(422, "请围绕当前知识点提问，其他话题请先选择对应知识点")
    previous = db.execute("SELECT * FROM note_questions WHERE user_id=? AND request_id=?", (owner, payload.request_id)).fetchone()
    if previous:
        if previous["note_id"] != note["id"] or previous["highlight_id"] != highlight_id or previous["question"] != payload.question:
            raise HTTPException(409, "提问标识已使用，请保留原稿并刷新")
        return _question_result(previous)
    provider = _provider(request)
    if db.execute("SELECT COUNT(*) FROM note_questions WHERE user_id=? AND julianday(created_at)>=julianday('now','-1 hour')", (owner,)).fetchone()[0] >= 30:
        raise HTTPException(429, "提问较频繁，请稍后重试")
    question_id = new_id("nq")
    try:
        with db:
            db.execute("INSERT INTO note_questions(id,user_id,note_id,highlight_id,revision,question,state,created_at,request_id) VALUES(?,?,?,?,?,?,'submitting',?,?)",
                       (question_id, owner, note["id"], highlight_id, revision, payload.question, iso(), payload.request_id))
    except sqlite3.IntegrityError:
        raise HTTPException(409, "该提问正在处理，请稍后刷新") from None
    state, answer, citations = "uncertain", "", []
    try:
        result = provider.answer(highlight["quote"], context, payload.question)
        if result.get("related") is False:
            state, answer = "out_of_scope", "请围绕当前知识点提问"
        elif result.get("related") is True:
            raw_citations = result.get("citations")
            raw_answer = result.get("answer")
            if (isinstance(raw_answer, str) and 1 <= len(raw_answer) <= 6000 and
                    isinstance(raw_citations, list) and 1 <= len(raw_citations) <= 8 and
                    all(isinstance(c, str) and 2 <= len(c) <= 500 and c in context for c in raw_citations) and
                    answer_in_scope(raw_answer, highlight["quote"], context)):
                state, answer, citations = "succeeded", raw_answer, raw_citations
    except Exception:
        pass
    with db:
        # Removed highlights and a changed source reject late answers.
        db.execute("BEGIN IMMEDIATE")
        _, _, latest = current_note(db, settings, owner, job_id)
        active = db.execute("SELECT 1 FROM note_highlights WHERE id=? AND user_id=? AND deleted_at IS NULL", (highlight_id, owner)).fetchone()
        if latest != revision or not active:
            state, answer, citations = "stale", "笔记或知识点已变化，请刷新后重新提问", []
        db.execute("UPDATE note_questions SET state=?,answer=?,citations_json=? WHERE id=? AND user_id=?",
                   (state, answer, json.dumps(citations, ensure_ascii=False), question_id, owner))
    return _question_result(db.execute("SELECT * FROM note_questions WHERE id=? AND user_id=?", (question_id, owner)).fetchone())


@router.post("/notes/{job_id}/highlights/{highlight_id}/question/stream")
def ask_highlight_stream(job_id: str, highlight_id: str, payload: QuestionRequest, request: Request,
                         device: dict = Depends(require_device), db: sqlite3.Connection = Depends(get_db),
                         settings: Settings = Depends(get_settings)):
    """Classify before headers, then send verified-scope answer deltas as SSE."""
    owner = device["user_id"]
    note, text, revision = current_note(db, settings, owner, job_id)
    require_revision(revision, payload.revision)
    highlight = db.execute(
        "SELECT * FROM note_highlights WHERE id=? AND user_id=? AND note_id=? AND deleted_at IS NULL",
        (highlight_id, owner, note["id"]),
    ).fetchone()
    if highlight is None:
        raise HTTPException(404, "知识点不存在")
    require_revision(revision, highlight["revision"])
    if text[highlight["start_offset"]:highlight["end_offset"]] != highlight["quote"]:
        raise HTTPException(409, "知识点原文已失配，请重新定位")
    if not question_is_safe(payload.question):
        raise HTTPException(422, "请围绕当前知识点提问")
    context = bounded_context(text, highlight["start_offset"], highlight["end_offset"])

    previous = db.execute("SELECT * FROM note_questions WHERE user_id=? AND request_id=?",
                          (owner, payload.request_id)).fetchone()
    if previous is not None:
        if (previous["note_id"] != note["id"] or previous["highlight_id"] != highlight_id or
                previous["question"] != payload.question):
            raise HTTPException(409, "提问标识已使用，请保留原稿并刷新")
        if previous["state"] == "out_of_scope":
            raise HTTPException(422, "请围绕当前知识点提问")
        if previous["state"] != "succeeded":
            raise HTTPException(409, "该提问结果尚不确定，请刷新历史后再试")
        result = _question_result(previous)

        def replay():
            if result["answer"]:
                yield _sse("token", {"text": result["answer"]})
            yield _sse("done", {"result": result})

        return StreamingResponse(replay(), media_type="text/event-stream", headers={
            "Cache-Control": "no-cache", "X-Accel-Buffering": "no",
        })

    provider = _provider(request)
    if db.execute("SELECT COUNT(*) FROM note_questions WHERE user_id=? AND julianday(created_at)>=julianday('now','-1 hour')",
                  (owner,)).fetchone()[0] >= 30:
        raise HTTPException(429, "提问较频繁，请稍后重试")
    question_id = new_id("nq")
    try:
        with db:
            db.execute("BEGIN IMMEDIATE")
            db.execute("INSERT INTO note_questions(id,user_id,note_id,highlight_id,revision,question,state,created_at,request_id) "
                       "VALUES(?,?,?,?,?,?,'submitting',?,?)",
                       (question_id, owner, note["id"], highlight_id, revision, payload.question, iso(), payload.request_id))
    except sqlite3.IntegrityError:
        raise HTTPException(409, "该提问正在处理，请稍后刷新") from None

    cached_answer = None
    try:
        classify = getattr(provider, "classify", None)
        if callable(classify):
            verdict = classify(highlight["quote"], context, payload.question)
        else:
            # Compatibility for older provider implementations with one answer call.
            cached_answer = provider.answer(highlight["quote"], context, payload.question)
            verdict = cached_answer
        if not isinstance(verdict, dict) or not isinstance(verdict.get("related"), bool):
            raise ValueError("classification_unavailable")
    except Exception:
        _save_question(db, settings, owner, job_id, highlight_id, revision, question_id, "uncertain")
        raise HTTPException(503, "AI 判断暂不可用，提问结果已保留") from None
    if verdict["related"] is False:
        rejected = _save_question(db, settings, owner, job_id, highlight_id, revision, question_id, "out_of_scope")
        if rejected["state"] == "stale":
            raise HTTPException(409, "笔记或知识点已变化，请刷新后重新提问")
        raise HTTPException(422, "请围绕当前知识点提问，其他话题请先选择对应知识点")

    # Classification may take time. Recheck the source and highlight before any
    # answer stream starts, keeping owner/revision/stale fences intact.
    try:
        _, latest_text, latest_revision = current_note(db, settings, owner, job_id)
    except HTTPException:
        _save_question(db, settings, owner, job_id, highlight_id, revision, question_id, "stale")
        raise HTTPException(409, "笔记或知识点已变化，请刷新后重新提问") from None
    active = db.execute("SELECT 1 FROM note_highlights WHERE id=? AND user_id=? AND note_id=? AND deleted_at IS NULL",
                        (highlight_id, owner, note["id"])).fetchone()
    if (latest_revision != revision or not active or
            latest_text[highlight["start_offset"]:highlight["end_offset"]] != highlight["quote"]):
        _save_question(db, settings, owner, job_id, highlight_id, revision, question_id, "stale")
        raise HTTPException(409, "笔记或知识点已变化，请刷新后重新提问")

    stream_answer = getattr(provider, "stream_answer", None)
    if callable(stream_answer):
        answer_stream = stream_answer(highlight["quote"], context, payload.question)
        expected_citations = [highlight["quote"]]
    else:
        answer_stream = iter([cached_answer.get("answer", "") if isinstance(cached_answer, dict) else ""])
        expected_citations = cached_answer.get("citations", []) if isinstance(cached_answer, dict) else []

    def generate():
        parts: list[str] = []
        byte_count = 0
        state, answer, citations = "uncertain", "", []
        saved = False
        try:
            for delta in answer_stream:
                if not isinstance(delta, str) or not delta or "\x00" in delta:
                    raise ValueError("invalid_answer_delta")
                byte_count += len(delta.encode("utf-8"))
                if byte_count > 24 * 1024:
                    raise ValueError("answer_too_large")
                parts.append(delta)
                yield _sse("token", {"text": delta})
            candidate = "".join(parts).strip()
            raw_citations = expected_citations
            if (1 <= len(candidate) <= 6000 and isinstance(raw_citations, list) and
                    1 <= len(raw_citations) <= 8 and
                    all(isinstance(item, str) and 2 <= len(item) <= 500 and item in context for item in raw_citations) and
                    answer_in_scope(candidate, highlight["quote"], context)):
                state, answer, citations = "succeeded", candidate, raw_citations
            result = _save_question(db, settings, owner, job_id, highlight_id, revision,
                                    question_id, state, answer, citations)
            saved = True
            yield _sse("done", {"result": result})
        except Exception:
            result = _save_question(db, settings, owner, job_id, highlight_id, revision,
                                    question_id, "uncertain")
            saved = True
            yield _sse("done", {"result": result})
        finally:
            if not saved:
                _save_question(db, settings, owner, job_id, highlight_id, revision,
                               question_id, "uncertain")

    return StreamingResponse(generate(), media_type="text/event-stream", headers={
        "Cache-Control": "no-cache", "X-Accel-Buffering": "no",
    })


@router.post("/notes/{job_id}/photos", status_code=201)
async def upload_photo(job_id: str, request: Request, device: dict = Depends(require_device),
                       db: sqlite3.Connection = Depends(get_db), settings: Settings = Depends(get_settings)):
    note, _, _ = current_note(db, settings, device["user_id"], job_id)
    request_id = request.headers.get("X-Upload-Id", "")
    import re
    if not re.fullmatch(r"[a-zA-Z0-9_-]{8,80}", request_id):
        raise HTTPException(422, "缺少图片上传标识")
    previous = db.execute("SELECT * FROM note_photo_links WHERE user_id=? AND note_id=? AND request_id=?",
                          (device["user_id"], note["id"], request_id)).fetchone()
    if previous:
        if previous["deleted_at"] is not None:
            raise HTTPException(409, "此图片已被移除，未因重试恢复")
        image = get_image(db, device["user_id"], previous["image_id"], "note_photo")
        return {"photo_id": previous["id"], **serialize_image(image)}
    count = db.execute("SELECT COUNT(*) FROM note_photo_links WHERE user_id=? AND note_id=? AND deleted_at IS NULL",
                       (device["user_id"], note["id"])).fetchone()[0]
    if count >= 30:
        raise HTTPException(413, "每条笔记最多添加 30 张照片")
    data = bytearray()
    async for chunk in request.stream():
        data.extend(chunk)
        if len(data) > MAX_IMAGE_BYTES:
            raise HTTPException(413, "图片超过 8 MiB")
    image = store_image(db, settings, device["user_id"], "note_photo", bytes(data))
    photo_id = new_id("photo")
    try:
        with db:
            db.execute("BEGIN IMMEDIATE")
            count = db.execute("SELECT COUNT(*) FROM note_photo_links WHERE user_id=? AND note_id=? AND deleted_at IS NULL",
                               (device["user_id"], note["id"])).fetchone()[0]
            if count >= 30:
                raise HTTPException(413, "每条笔记最多添加 30 张照片")
            db.execute("INSERT INTO note_photo_links(id,user_id,note_id,image_id,request_id,created_at) VALUES(?,?,?,?,?,?)",
                       (photo_id, device["user_id"], note["id"], image["image_id"], request_id, iso()))
    except sqlite3.IntegrityError:
        # A competing retry won. Its stable response is authoritative; this
        # unreferenced asset is retained for conservative orphan cleanup.
        prior = db.execute("SELECT * FROM note_photo_links WHERE user_id=? AND note_id=? AND request_id=?",
                           (device["user_id"], note["id"], request_id)).fetchone()
        if prior is None or prior["deleted_at"] is not None:
            raise HTTPException(409, "图片状态已变化，请刷新") from None
        return {"photo_id": prior["id"], **serialize_image(get_image(db, device["user_id"], prior["image_id"], "note_photo"))}
    return {"photo_id": photo_id, **image}


@router.delete("/notes/{job_id}/photos/{photo_id}")
def remove_photo(job_id: str, photo_id: str, device: dict = Depends(require_device),
                 db: sqlite3.Connection = Depends(get_db), settings: Settings = Depends(get_settings)):
    note, _, _ = current_note(db, settings, device["user_id"], job_id)
    with db:
        row = db.execute("SELECT * FROM note_photo_links WHERE id=? AND user_id=? AND note_id=?",
                         (photo_id, device["user_id"], note["id"])).fetchone()
        if row is None:
            raise HTTPException(404, "照片不存在")
        db.execute("UPDATE note_photo_links SET deleted_at=COALESCE(deleted_at,?) WHERE id=? AND user_id=?",
                   (iso(), photo_id, device["user_id"]))
        db.execute("UPDATE controlled_images SET deleted_at=COALESCE(deleted_at,?) WHERE id=? AND user_id=? AND purpose='note_photo'",
                   (iso(), row["image_id"], device["user_id"]))
    return {"deleted": True}
