"""Immutable, owner-scoped semester publications, separate from personal_sync.

A publication is one complete confirmed graph. It does not create, modify or
delete personal_objects, and its revisions are scoped to one semester.
"""
from __future__ import annotations

import base64
import hashlib
import json
import sqlite3
from datetime import date
from pathlib import Path

from fastapi import HTTPException
from pydantic import BaseModel, ConfigDict, Field, StrictBool, StrictInt, model_validator

from .db import connect
from .personal_sync import MAX_REVISION, CourseData, LessonData, ObjectId, SemesterData
from .utils import iso

MAX_REQUEST_BYTES = 2 * 1024 * 1024
MAX_MEMBERS = 5000
NAMESPACE = "semester-publications"


def _json(value: object) -> str:
    return json.dumps(value, ensure_ascii=False, sort_keys=True, separators=(",", ":"))


class PublishedCourse(BaseModel):
    model_config = ConfigDict(extra="forbid", str_strip_whitespace=True)
    object_id: ObjectId
    data: CourseData


class PublishedLesson(BaseModel):
    model_config = ConfigDict(extra="forbid", str_strip_whitespace=True)
    object_id: ObjectId
    data: LessonData


class SemesterPublication(BaseModel):
    model_config = ConfigDict(extra="forbid", str_strip_whitespace=True)
    operation_id: ObjectId
    expected_revision: StrictInt = Field(ge=0, le=MAX_REVISION)
    confirmed: StrictBool
    semester: SemesterData
    courses: list[PublishedCourse] = Field(max_length=MAX_MEMBERS)
    lessons: list[PublishedLesson] = Field(max_length=MAX_MEMBERS)

    @model_validator(mode="after")
    def confirmed_complete_graph(self):
        if self.confirmed is not True:
            raise ValueError("explicit confirmation required")
        course_ids = {item.object_id for item in self.courses}
        if len(course_ids) != len(self.courses):
            raise ValueError("duplicate course IDs")
        if len({item.object_id for item in self.lessons}) != len(self.lessons):
            raise ValueError("duplicate lesson IDs")
        monday = date.fromisoformat(self.semester.monday)
        for lesson in self.lessons:
            days = (date.fromisoformat(lesson.data.date) - monday).days
            if lesson.data.course_id not in course_ids:
                raise ValueError("lesson course must be in this publication")
            if not 0 <= days < self.semester.weeks * 7 or days // 7 + 1 != lesson.data.week:
                raise ValueError("lesson date and week must be in this semester")
        if len(_json(self.model_dump(mode="json")).encode("utf-8")) > MAX_REQUEST_BYTES:
            raise ValueError("normalized publication exceeds 2 MiB")
        return self

    def validate_semester_id(self, semester_id: str) -> None:
        if any(item.data.semester_id != semester_id for item in (*self.courses, *self.lessons)):
            raise ValueError("all members must belong to the publication semester")


def init_personal_semesters(path: str | Path) -> None:
    db = connect(path)
    try:
        db.executescript("""
            CREATE TABLE IF NOT EXISTS personal_semester_publications (
                sequence INTEGER PRIMARY KEY AUTOINCREMENT,
                user_id TEXT NOT NULL REFERENCES users(id),
                semester_id TEXT NOT NULL,
                revision INTEGER NOT NULL CHECK(revision > 0),
                operation_id TEXT NOT NULL,
                title TEXT NOT NULL,
                course_count INTEGER NOT NULL, lesson_count INTEGER NOT NULL,
                created_at TEXT NOT NULL, etag TEXT NOT NULL,
                snapshot_json TEXT NOT NULL,
                UNIQUE(user_id,semester_id,revision));
            CREATE INDEX IF NOT EXISTS idx_semester_publications_owner_sequence
                ON personal_semester_publications(user_id,sequence);
            CREATE TABLE IF NOT EXISTS personal_semester_operations (
                user_id TEXT NOT NULL REFERENCES users(id), operation_id TEXT NOT NULL,
                request_hash TEXT NOT NULL, status INTEGER NOT NULL,
                publication_sequence INTEGER REFERENCES personal_semester_publications(sequence),
                response_json TEXT, created_at TEXT NOT NULL,
                PRIMARY KEY(user_id,operation_id));
            CREATE TABLE IF NOT EXISTS classification_rechecks (
                recording_id TEXT PRIMARY KEY REFERENCES recordings(id) ON DELETE CASCADE,
                user_id TEXT NOT NULL, generation INTEGER NOT NULL, retry_at TEXT NOT NULL,
                attempts INTEGER NOT NULL DEFAULT 0, last_error TEXT);
            CREATE INDEX IF NOT EXISTS idx_classification_recheck_ready ON classification_rechecks(retry_at);
        """)
    finally:
        db.close()


def _header(row: sqlite3.Row) -> dict:
    return {
        "semester_id": row["semester_id"], "revision": row["revision"],
        "title": row["title"], "updated_at": row["created_at"],
        "course_count": row["course_count"], "lesson_count": row["lesson_count"],
    }


def _latest(db: sqlite3.Connection, user_id: str, semester_id: str):
    return db.execute(
        "SELECT * FROM personal_semester_publications WHERE user_id=? AND semester_id=? "
        "ORDER BY revision DESC LIMIT 1", (user_id, semester_id),
    ).fetchone()


def publish_semester(
    db: sqlite3.Connection, user_id: str, semester_id: str, payload: SemesterPublication,
) -> tuple[int, dict]:
    """Prepare large JSON before the write lock; commit a complete row and receipt together."""
    payload.validate_semester_id(semester_id)
    normalized = payload.model_dump(mode="json")
    request_hash = hashlib.sha256(_json({"semester_id": semester_id, **normalized}).encode("utf-8")).hexdigest()
    now = iso()
    revision = payload.expected_revision + 1
    snapshot = {
        "namespace": NAMESPACE, "personal_sync_linked": False,
        "semester_id": semester_id, "revision": revision, "created_at": now,
        "operation_id": payload.operation_id,
        "semester": normalized["semester"], "courses": normalized["courses"], "lessons": normalized["lessons"],
        "manifest": {
            "revision_scope": "publication",
            "course_count": len(payload.courses), "lesson_count": len(payload.lessons),
            "members": [{"kind": "semester", "object_id": semester_id, "revision": revision}] + [
                {"kind": kind, "object_id": item["object_id"], "revision": revision}
                for kind, items in (("course", normalized["courses"]), ("lesson", normalized["lessons"]))
                for item in items
            ],
        },
    }
    etag = hashlib.sha256(_json(snapshot).encode("utf-8")).hexdigest()
    snapshot["etag"] = etag
    prepared_json = _json(snapshot)
    status, body, committed_json, committed_sequence = 200, None, None, None
    db.execute("BEGIN IMMEDIATE")
    with db:
        previous = db.execute(
            "SELECT * FROM personal_semester_operations WHERE user_id=? AND operation_id=?",
            (user_id, payload.operation_id),
        ).fetchone()
        if previous:
            if previous["request_hash"] != request_hash:
                status, body = 409, {"error": "operation_id_reused", "message": "操作编号已用于不同内容"}
            elif previous["status"] == 200:
                committed_sequence = previous["publication_sequence"]
            else:
                status, body = previous["status"], json.loads(previous["response_json"])
        else:
            current = db.execute(
                "SELECT semester_id,revision,title,created_at,course_count,lesson_count "
                "FROM personal_semester_publications WHERE user_id=? AND semester_id=? "
                "ORDER BY revision DESC LIMIT 1", (user_id, semester_id),
            ).fetchone()
            current_revision = current["revision"] if current else 0
            sequence = None
            if current_revision != payload.expected_revision:
                status, body = 409, {
                    "error": "revision_conflict", "current": _header(current) if current else None,
                    "server_revision": current_revision,
                }
            elif current_revision >= MAX_REVISION:
                status, body = 409, {
                    "error": "revision_exhausted", "current": _header(current),
                    "server_revision": current_revision,
                }
            else:
                result = db.execute(
                    "INSERT INTO personal_semester_publications(user_id,semester_id,revision,operation_id,title,"
                    "course_count,lesson_count,created_at,etag,snapshot_json) VALUES (?,?,?,?,?,?,?,?,?,?)",
                    (user_id, semester_id, revision, payload.operation_id, payload.semester.title,
                     len(payload.courses), len(payload.lessons), now, etag, prepared_json),
                )
                sequence, committed_json = result.lastrowid, prepared_json
                from .organization import enqueue_classification_rechecks
                enqueue_classification_rechecks(db, user_id, sequence)
            # Success receipts reference an immutable full snapshot rather than duplicating it.
            db.execute(
                "INSERT INTO personal_semester_operations(user_id,operation_id,request_hash,status,"
                "publication_sequence,response_json,created_at) VALUES (?,?,?,?,?,?,?)",
                (user_id, payload.operation_id, request_hash, status, sequence,
                 _json(body) if body is not None else None, now),
            )
    if committed_sequence is not None:
        row = db.execute(
            "SELECT snapshot_json FROM personal_semester_publications WHERE user_id=? AND sequence=?",
            (user_id, committed_sequence),
        ).fetchone()
        if row is None:
            raise RuntimeError("publication receipt has no snapshot")
        committed_json = row["snapshot_json"]
    if committed_json is not None:
        return 200, {"applied": True, "snapshot": json.loads(committed_json)}
    return status, body


def get_publication(db: sqlite3.Connection, user_id: str, semester_id: str, revision: int | None = None) -> dict:
    if revision is None:
        row = _latest(db, user_id, semester_id)
    else:
        row = db.execute(
            "SELECT * FROM personal_semester_publications WHERE user_id=? AND semester_id=? AND revision=?",
            (user_id, semester_id, revision),
        ).fetchone()
    if row is None:
        raise HTTPException(status_code=404, detail="尚无已发布的完整学期")
    return json.loads(row["snapshot_json"])


def _owner_tag(user_id: str) -> str:
    return hashlib.sha256(user_id.encode("utf-8")).hexdigest()


def list_publications(db: sqlite3.Connection, user_id: str, limit: int, cursor: str | None = None) -> dict:
    """List each semester once, using its latest publication at a fixed first-page boundary."""
    highest = db.execute(
        "SELECT COALESCE(MAX(sequence),0) AS revision FROM personal_semester_publications WHERE user_id=?",
        (user_id,),
    ).fetchone()["revision"]
    after, until = 0, highest
    if cursor is not None:
        try:
            raw = json.loads(base64.b64decode(cursor + "=" * (-len(cursor) % 4), altchars=b"-_", validate=True))
            if not isinstance(raw, dict) or set(raw) != {"owner", "after", "until"}:
                raise ValueError("cursor fields")
            if raw["owner"] != _owner_tag(user_id):
                raise ValueError("cursor owner")
            after, until = raw["after"], raw["until"]
            if type(after) is not int or type(until) is not int or not 0 < after < until <= highest:
                raise ValueError("cursor range")
        except (ValueError, TypeError, KeyError, UnicodeDecodeError) as exc:
            raise HTTPException(status_code=400, detail="无效的学期发布游标") from exc
    rows = db.execute(
        "SELECT p.sequence,p.semester_id,p.revision,p.title,p.created_at,p.course_count,p.lesson_count "
        "FROM personal_semester_publications p WHERE p.user_id=? AND p.sequence>? AND p.sequence<=? "
        "AND NOT EXISTS (SELECT 1 FROM personal_semester_publications n WHERE n.user_id=p.user_id "
        "AND n.semester_id=p.semester_id AND n.sequence>p.sequence AND n.sequence<=?) "
        "ORDER BY p.sequence LIMIT ?", (user_id, after, until, until, limit + 1),
    ).fetchall()
    more, page = len(rows) > limit, rows[:limit]
    next_cursor = None
    if more:
        raw = {"owner": _owner_tag(user_id), "after": page[-1]["sequence"], "until": until}
        next_cursor = base64.urlsafe_b64encode(_json(raw).encode("utf-8")).decode("ascii").rstrip("=")
    return {"items": [_header(row) for row in page], "next_cursor": next_cursor, "complete": not more}
