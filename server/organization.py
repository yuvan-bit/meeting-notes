"""Owner-scoped recording classification and user-created reference archives."""
from __future__ import annotations

from datetime import datetime, timedelta
import hashlib
import json
from pathlib import Path
import re
import sqlite3
from typing import Literal
from zoneinfo import ZoneInfo

from fastapi import APIRouter, Depends, HTTPException, Query
from pydantic import BaseModel, ConfigDict, Field, StrictInt, field_validator
from .config import Settings
from .db import connect
from .deps import get_db, get_settings, require_device
from .recording_clock import corrected_segments
from .storage import note_file_path
from .utils import iso, new_id, utcnow

router = APIRouter(tags=["organization"])
Kind = Literal["meeting", "course", "unclassified"]
ID = r"^[A-Za-z0-9][A-Za-z0-9._:-]{0,99}$"


def init_organization(path: str | Path):
    db = connect(path)
    try:
        db.executescript("""
        CREATE TABLE IF NOT EXISTS recording_classifications (
          recording_id TEXT PRIMARY KEY REFERENCES recordings(id) ON DELETE CASCADE,
          user_id TEXT NOT NULL, revision INTEGER NOT NULL, kind TEXT NOT NULL,
          locked INTEGER NOT NULL, courses_json TEXT NOT NULL, evidence_json TEXT NOT NULL, updated_at TEXT NOT NULL);
        CREATE INDEX IF NOT EXISTS idx_recording_class_owner ON recording_classifications(user_id);
        CREATE TABLE IF NOT EXISTS classification_rechecks (
          recording_id TEXT PRIMARY KEY REFERENCES recordings(id) ON DELETE CASCADE,
          user_id TEXT NOT NULL, generation INTEGER NOT NULL, retry_at TEXT NOT NULL,
          attempts INTEGER NOT NULL DEFAULT 0, last_error TEXT);
        CREATE INDEX IF NOT EXISTS idx_classification_recheck_ready ON classification_rechecks(retry_at);
        CREATE TABLE IF NOT EXISTS archives (
          id TEXT PRIMARY KEY, user_id TEXT NOT NULL, title TEXT NOT NULL, description TEXT NOT NULL,
          revision INTEGER NOT NULL, created_at TEXT NOT NULL, updated_at TEXT NOT NULL, deleted_at TEXT);
        CREATE INDEX IF NOT EXISTS idx_archives_owner ON archives(user_id,updated_at);
        CREATE TABLE IF NOT EXISTS archive_references (
          archive_id TEXT NOT NULL REFERENCES archives(id) ON DELETE CASCADE, user_id TEXT NOT NULL,
          kind TEXT NOT NULL, entity_id TEXT NOT NULL, created_at TEXT NOT NULL,
          PRIMARY KEY(archive_id,kind,entity_id));
        """)
    finally:
        db.close()


def content_evidence(text: str):
    # Conservative transcript evidence; a timetable coincidence cannot imply meeting/course.
    # Quoted/example text and negated labels are not observations of this recording.
    text = re.sub(r'“[^”]*”|「[^」]*」|『[^』]*』|"[^"]*"', " ", text, flags=re.S)
    lines = [line for line in re.split(r"[。！？\n]", text) if not re.search(r"例如|假设|举个例子|假如|示例", line)]
    patterns = (
        ("meeting", r"本次会议|今天的会议|例会开始|会议开始|项目例会|会议议程如下|请.{0,6}与会人员|与会人员.{0,6}(?:签到|到齐|发言)"),
        ("course", r"本节课|这节课|今天这堂课|同学们.{0,20}(?:上课|课程|作业)|下课前|课后作业"),
    )
    for kind, pattern in patterns:
        for line in lines:
            for match in re.finditer(pattern, line):
                if re.search(r"(?:不是|不属于|不算|并非|没有|尚未|还没|取消).{0,6}$", line[max(0, match.start()-12):match.start()]):
                    continue
                if re.match(r".{0,3}(?:已取消|取消了|不存在)", line[match.end():]):
                    continue
                return kind, line[max(0,match.start()-15):match.end()+50]
    return "unclassified", ""


def _instant(text):
    return datetime.fromisoformat(text.replace("Z", "+00:00"))


def _local_instant(day, clock, zone):
    naive = datetime.fromisoformat(day + "T" + clock)
    first, second = naive.replace(tzinfo=zone, fold=0), naive.replace(tzinfo=zone, fold=1)
    # Ambiguous or nonexistent wall times never become an automatic candidate.
    if first.utcoffset() != second.utcoffset():
        return None
    return first


def _lessons(db, owner):
    result = []
    rows = db.execute("SELECT p.* FROM personal_semester_publications p WHERE user_id=? AND revision="
                      "(SELECT MAX(q.revision) FROM personal_semester_publications q WHERE q.user_id=p.user_id AND q.semester_id=p.semester_id)", (owner,))
    for row in rows:
        graph = json.loads(row["snapshot_json"])
        semester = graph["semester"]
        titles = {c["object_id"]: c["data"]["title"] for c in graph["courses"]}
        for item in graph["lessons"]:
            data = item["data"]
            begin, finish = data.get("started_at"), data.get("ended_at")
            if begin:
                start, end = _instant(begin), _instant(finish)
            else:
                periods = semester.get("periods", [])
                a, b = data.get("period_start"), data.get("period_end")
                if a and b and len(periods) >= b:
                    zone = ZoneInfo(data.get("timezone") or semester["timezone"])
                    start = _local_instant(data["date"], periods[a-1]["start"], zone)
                    end = _local_instant(data["date"], periods[b-1]["end"], zone)
                else:
                    start = end = None
            result.append({"namespace": "semester-publications", "semester_id": row["semester_id"],
                           "semester_revision": row["revision"], "course_id": data["course_id"],
                           "lesson_id": item["object_id"], "title": titles[data["course_id"]],
                           "date": data["date"], "timezone": data.get("timezone") or semester["timezone"],
                           "start": start, "end": end})
    return result


def _default_classification(recording_id):
    return {"recording_id": recording_id, "revision": 0, "kind": "unclassified", "locked": False,
            "courses": [], "evidence": {"reason": "not_analyzed"}, "updated_at": None}


def _classification(row):
    return {"recording_id": row["recording_id"], "revision": row["revision"], "kind": row["kind"],
            "locked": bool(row["locked"]), "courses": json.loads(row["courses_json"]),
            "evidence": json.loads(row["evidence_json"]), "updated_at": row["updated_at"]}


def _save_classification(db, recording, kind, courses, evidence, locked=False):
    previous = db.execute("SELECT * FROM recording_classifications WHERE recording_id=? AND user_id=?",
                          (recording["id"],recording["user_id"])).fetchone()
    data = (kind, int(locked), json.dumps(courses,ensure_ascii=False,sort_keys=True), json.dumps(evidence,ensure_ascii=False,sort_keys=True))
    if previous and data == (previous["kind"], previous["locked"], previous["courses_json"], previous["evidence_json"]):
        return _classification(previous)
    revision = previous["revision"]+1 if previous else 1
    db.execute("INSERT INTO recording_classifications VALUES (?,?,?,?,?,?,?,?) ON CONFLICT(recording_id) DO UPDATE SET "
               "revision=excluded.revision,kind=excluded.kind,locked=excluded.locked,courses_json=excluded.courses_json,evidence_json=excluded.evidence_json,updated_at=excluded.updated_at",
               (recording["id"],recording["user_id"],revision,*data,iso()))
    db.execute("UPDATE notes SET content_type=?,updated_at=? WHERE user_id=? AND job_id IN (SELECT id FROM jobs WHERE recording_id=? AND user_id=?)",
               ("auto" if kind == "unclassified" else kind,iso(),recording["user_id"],recording["id"],recording["user_id"]))
    return _classification(db.execute("SELECT * FROM recording_classifications WHERE recording_id=?",(recording["id"],)).fetchone())


def refresh_recording_classification(db, settings, recording_id, owner, transcript):
    recording = db.execute("SELECT * FROM recordings WHERE id=? AND user_id=?", (recording_id,owner)).fetchone()
    if not recording:
        return None
    previous = db.execute("SELECT * FROM recording_classifications WHERE recording_id=? AND user_id=?", (recording_id,owner)).fetchone()
    if previous and previous["locked"]:
        return _classification(previous)
    explicit = recording["content_type"]
    if explicit == "meeting":
        return _save_classification(db, recording, "meeting", [], {"reason": "explicit_upload_type", "producer": "upload"})
    kind, excerpt = content_evidence(transcript)
    evidence = {"reason": "content_unknown", "content_excerpt": excerpt, "producer": "transcript-rules-v1"}
    if explicit == "course" and kind != "course":
        evidence["reason"] = "explicit_upload_type_without_classroom_evidence"
        return _save_classification(db,recording,"course",[],evidence)
    if kind == "meeting" and explicit != "course":
        evidence["reason"] = "explicit_meeting_content"
        return _save_classification(db,recording,"meeting",[],evidence)
    if kind != "course" and explicit != "course":
        return _save_classification(db,recording,"unclassified",[],evidence)
    # Upload intent establishes the content type, but never fabricates a lesson.
    fallback = "course" if explicit == "course" else "unclassified"
    timeline = db.execute("SELECT payload_json FROM recording_timelines WHERE recording_id=? AND user_id=?", (recording_id,owner)).fetchone()
    corrected, reason = corrected_segments(settings, recording, json.loads(timeline[0]) if timeline else {})
    evidence["reason"] = reason
    if not corrected:
        return _save_classification(db,recording,fallback,[],evidence)
    intervals, error = corrected
    lessons = _lessons(db,owner)
    candidates, unknown = [], False
    margin = timedelta(milliseconds=error)
    for lesson in lessons:
        if lesson["start"] is None or lesson["end"] is None:
            local_zone = ZoneInfo(lesson["timezone"])
            if any(start.astimezone(local_zone).date().isoformat() <= lesson["date"] <= end.astimezone(local_zone).date().isoformat() for start,end in intervals):
                unknown = True
            continue
        if any(start-margin < lesson["end"] and end+margin > lesson["start"] for start,end in intervals):
            candidates.append(lesson)
    evidence.update(reason="no_unique_lesson", uncertainty_ms=round(error), candidate_count=len(candidates))
    if len(candidates) == 1 and not unknown:
        candidate = candidates[0]
        total = sum((end-start).total_seconds() for start,end in intervals)
        covered = sum(max(0,(min(end-margin,candidate["end"])-max(start+margin,candidate["start"])).total_seconds()) for start,end in intervals)
        mentioned = {lesson["title"] for lesson in lessons if len(lesson["title"])>=2 and lesson["title"] in transcript}
        if total > 0 and covered / total >= .9 and (not mentioned or mentioned == {candidate["title"]}):
            reference = {key:value for key,value in candidate.items() if key not in ("start","end")}
            evidence["reason"] = "unique_lesson_and_classroom_content"
            return _save_classification(db,recording,"course",[reference],evidence)
        evidence["reason"] = "partial_coverage_or_content_conflict"
    return _save_classification(db,recording,fallback,[],evidence)


def enqueue_classification_rechecks(db, owner, generation):
    """Called in the publication transaction: a new generation restarts every item."""
    db.execute("INSERT INTO classification_rechecks(recording_id,user_id,generation,retry_at) "
               "SELECT r.id,r.user_id,?,? FROM recordings r WHERE r.user_id=? AND EXISTS "
               "(SELECT 1 FROM jobs j JOIN notes n ON n.job_id=j.id AND n.user_id=j.user_id "
               "WHERE j.recording_id=r.id AND j.user_id=r.user_id) "
               "ON CONFLICT(recording_id) DO UPDATE SET generation=excluded.generation,"
               "retry_at=excluded.retry_at,attempts=0,last_error=NULL", (generation, iso(), owner))


def _recheck_input(db, owner, recording_id):
    recording = db.execute("SELECT * FROM recordings WHERE id=? AND user_id=?", (recording_id, owner)).fetchone()
    note = db.execute("SELECT n.* FROM notes n JOIN jobs j ON j.id=n.job_id AND j.user_id=n.user_id "
                      "JOIN recordings r ON r.id=j.recording_id AND r.user_id=j.user_id "
                      "WHERE r.id=? AND r.user_id=?", (recording_id, owner)).fetchone()
    job = db.execute("SELECT * FROM jobs WHERE recording_id=? AND user_id=?", (recording_id, owner)).fetchone()
    timeline = db.execute("SELECT payload_json FROM recording_timelines WHERE recording_id=? AND user_id=?",
                          (recording_id, owner)).fetchone()
    return (dict(recording) if recording else None, dict(note) if note else None,
            dict(job) if job else None, timeline[0] if timeline else None)


def _transcript_signature(path):
    stat = path.stat()
    return stat.st_dev, stat.st_ino, stat.st_size, stat.st_mtime_ns, stat.st_ctime_ns


def _recheck_transcript(settings, note):
    for name in ("transcript.txt", "transcript.md"):
        path = note_file_path(settings, note["dir_rel"], name)
        try:
            before = _transcript_signature(path)
            if before[2] > settings.max_result_file_bytes:
                raise ValueError("transcript_too_large")
            raw = path.read_bytes()
            after = _transcript_signature(path)
            if before != after or len(raw) != after[2]:
                raise ValueError("transcript_changed")
            return path, raw.decode("utf-8"), hashlib.sha256(raw).digest(), after
        except FileNotFoundError:
            continue
    raise FileNotFoundError("transcript_not_available")


def reclassify_once(settings, *, limit=8, before_commit=None):
    """Bounded restartable work; unavailable inputs retry without starving others.

    Body reads and SHA checks happen before the write lock. The transaction
    rechecks the complete database snapshot and file identity/metadata. Published
    note directories are immutable; a new revision changes the database pointer.
    Multiple workers are safe: generation checks and idempotent saves fence them.
    """
    db = connect(settings.db_path)
    worked = False
    try:
        items = db.execute("SELECT * FROM classification_rechecks WHERE retry_at<=? ORDER BY retry_at,recording_id LIMIT ?",
                           (iso(), min(max(limit, 1), 50))).fetchall()
        for item in items:
            owner, recording_id = item["user_id"], item["recording_id"]
            snapshot = _recheck_input(db, owner, recording_id)
            error = None
            try:
                if snapshot[0] is None or snapshot[1] is None:
                    raise FileNotFoundError("note_not_available")
                transcript = _recheck_transcript(settings, snapshot[1])
                if before_commit is not None:
                    before_commit(recording_id)
                # Reopen the preferred source, so a newly arrived transcript.txt
                # also invalidates a legacy transcript.md read. No body IO is
                # performed while holding the SQLite write lock.
                if _recheck_transcript(settings, snapshot[1]) != transcript:
                    raise ValueError("input_changed")
                path, text, _, signature = transcript
                with db:
                    db.execute("BEGIN IMMEDIATE")
                    current = db.execute("SELECT generation FROM classification_rechecks WHERE recording_id=? AND user_id=?",
                                         (recording_id, owner)).fetchone()
                    if current is None or current[0] != item["generation"]:
                        continue
                    if _recheck_input(db, owner, recording_id) != snapshot or _transcript_signature(path) != signature:
                        raise ValueError("input_changed")
                    refresh_recording_classification(db, settings, recording_id, owner, text)
                    db.execute("DELETE FROM classification_rechecks WHERE recording_id=? AND user_id=? AND generation=?",
                               (recording_id, owner, item["generation"]))
                    worked = True
            except (OSError, ValueError, UnicodeError):
                error = "input_unavailable_or_changed"
            if error:
                with db:
                    db.execute("UPDATE classification_rechecks SET retry_at=?,attempts=attempts+1,last_error=? "
                               "WHERE recording_id=? AND user_id=? AND generation=?",
                               (iso(utcnow() + timedelta(seconds=60)), error, recording_id, owner, item["generation"]))
        return worked
    finally:
        db.close()


class CourseSelection(BaseModel):
    model_config = ConfigDict(extra="forbid")
    semester_id: str = Field(pattern=ID)
    lesson_id: str = Field(pattern=ID)


class ClassificationEdit(BaseModel):
    model_config = ConfigDict(extra="forbid")
    expected_revision: StrictInt = Field(ge=0)
    kind: Kind
    locked: bool = True
    courses: list[CourseSelection] = Field(default_factory=list,max_length=100)


def _owned_recording(db,owner,recording_id):
    row = db.execute("SELECT * FROM recordings WHERE id=? AND user_id=?", (recording_id,owner)).fetchone()
    if not row:
        raise HTTPException(404,"录音不存在")
    return row


@router.get("/recordings/{recording_id}/classification")
def get_classification(recording_id: str, device=Depends(require_device), db=Depends(get_db)):
    _owned_recording(db,device["user_id"],recording_id)
    row = db.execute("SELECT * FROM recording_classifications WHERE recording_id=? AND user_id=?",(recording_id,device["user_id"])).fetchone()
    return _classification(row) if row else _default_classification(recording_id)


@router.put("/recordings/{recording_id}/classification")
def edit_classification(recording_id: str,payload: ClassificationEdit,device=Depends(require_device),db=Depends(get_db)):
    with db:
        db.execute("BEGIN IMMEDIATE")
        recording = _owned_recording(db,device["user_id"],recording_id)
        current = get_classification(recording_id,device,db)
        if current["revision"] != payload.expected_revision:
            raise HTTPException(409,"归类已变化，请重新读取后核对")
        if not payload.locked and (payload.kind != "unclassified" or payload.courses):
            raise HTTPException(422,"解除人工锁时请使用未分类")
        if (payload.kind == "course") != bool(payload.courses):
            raise HTTPException(422,"课程归类必须选择已保存的课次")
        lessons = {(x["semester_id"],x["lesson_id"]): x for x in _lessons(db,device["user_id"])}
        refs=[]
        for selection in payload.courses:
            item=lessons.get((selection.semester_id,selection.lesson_id))
            if not item:
                raise HTTPException(404,"课次不存在或已更新，请重新同步")
            refs.append({key:value for key,value in item.items() if key not in ("start","end")})
        return _save_classification(db,recording,payload.kind,refs,{"reason":"manual" if payload.locked else "unlocked"},payload.locked)


class ArchiveText(BaseModel):
    model_config=ConfigDict(extra="forbid")
    title: str = Field(min_length=1,max_length=120)
    description: str = Field(default="",max_length=2000)

    @field_validator("title","description")
    @classmethod
    def clean(cls,value):
        if any(ord(c)<32 and c not in "\n\t" for c in value):
            raise ValueError("invalid_text")
        return value.strip()

    @field_validator("title")
    @classmethod
    def nonempty(cls,value):
        if not value:
            raise ValueError("empty_title")
        return value


class ArchiveCreate(ArchiveText):
    id: str = Field(pattern=ID)


class ArchiveEdit(ArchiveText):
    expected_revision: StrictInt=Field(ge=1)


class ArchiveReference(BaseModel):
    model_config=ConfigDict(extra="forbid")
    expected_revision: StrictInt=Field(ge=1)
    kind: Literal["recording","note","todo"]
    entity_id: str=Field(pattern=ID)


def _archive(db,owner,archive_id):
    row=db.execute("SELECT * FROM archives WHERE id=? AND user_id=? AND deleted_at IS NULL",(archive_id,owner)).fetchone()
    if not row:
        raise HTTPException(404,"档案不存在")
    return row


def _entity(db,owner,kind,entity_id):
    if kind == "note":
        row=db.execute("SELECT topic AS title FROM notes WHERE job_id=? AND user_id=?",(entity_id,owner)).fetchone()
    elif kind == "todo":
        row=db.execute("SELECT title FROM todos WHERE id=? AND user_id=? AND deleted_at IS NULL",(entity_id,owner)).fetchone()
    elif kind == "recording":
        row=db.execute("SELECT title FROM recordings WHERE id=? AND user_id=?",(entity_id,owner)).fetchone()
    else:
        raise HTTPException(422,"资料类型无效")
    return row["title"] if row else None


def _archive_view(db,row):
    refs=[]
    for ref in db.execute("SELECT * FROM archive_references WHERE archive_id=? AND user_id=? ORDER BY created_at",(row["id"],row["user_id"])):
        title=_entity(db,row["user_id"],ref["kind"],ref["entity_id"])
        refs.append({"kind":ref["kind"],"entity_id":ref["entity_id"],"title":title,"available":title is not None})
    return {**{k:row[k] for k in ("id","title","description","revision","created_at","updated_at")},"references":refs}


@router.get("/organization/resources")
def list_resources(device=Depends(require_device),db=Depends(get_db)):
    owner=device["user_id"]
    items=[]
    for kind,sql in (("recording","SELECT id AS entity_id,title FROM recordings WHERE user_id=? ORDER BY created_at DESC LIMIT 200"),
                     ("note","SELECT job_id AS entity_id,topic AS title FROM notes WHERE user_id=? ORDER BY created_at DESC LIMIT 200"),
                     ("todo","SELECT id AS entity_id,title FROM todos WHERE user_id=? AND deleted_at IS NULL ORDER BY created_at DESC LIMIT 200")):
        items.extend({"kind":kind,"entity_id":r["entity_id"],"title":r["title"]} for r in db.execute(sql,(owner,)))
    return {"items":items,"limit_per_kind":200}


@router.get("/organization/lessons")
def list_lessons(device=Depends(require_device),db=Depends(get_db)):
    return {"items":[{k:v for k,v in lesson.items() if k not in ("start","end")} for lesson in _lessons(db,device["user_id"])]}


@router.get("/archives")
def list_archives(device=Depends(require_device),db=Depends(get_db),limit: int=Query(100,ge=1,le=200),offset: int=Query(0,ge=0)):
    return {"items":[_archive_view(db,row) for row in db.execute("SELECT * FROM archives WHERE user_id=? AND deleted_at IS NULL ORDER BY updated_at DESC LIMIT ? OFFSET ?",(device["user_id"],limit,offset))]}


@router.post("/archives",status_code=201)
def create_archive(payload: ArchiveCreate,device=Depends(require_device),db=Depends(get_db)):
    with db:
        db.execute("BEGIN IMMEDIATE")
        previous=db.execute("SELECT * FROM archives WHERE id=?",(payload.id,)).fetchone()
        if previous:
            if previous["user_id"]!=device["user_id"] or previous["deleted_at"] or previous["title"]!=payload.title or previous["description"]!=payload.description:
                raise HTTPException(409,"档案标识已使用，请刷新后重试")
            return _archive_view(db,previous)
        now=iso()
        db.execute("INSERT INTO archives VALUES (?,?,?,?,1,?,?,NULL)",(payload.id,device["user_id"],payload.title,payload.description,now,now))
        return _archive_view(db,_archive(db,device["user_id"],payload.id))


@router.get("/archives/{archive_id}")
def get_archive(archive_id: str,device=Depends(require_device),db=Depends(get_db)):
    return _archive_view(db,_archive(db,device["user_id"],archive_id))


def _cas_archive(db,row,expected):
    if row["revision"] != expected:
        raise HTTPException(409,"档案已变化，请刷新后核对")
    db.execute("UPDATE archives SET revision=revision+1,updated_at=? WHERE id=? AND user_id=?",(iso(),row["id"],row["user_id"]))


@router.put("/archives/{archive_id}")
def edit_archive(archive_id: str,payload: ArchiveEdit,device=Depends(require_device),db=Depends(get_db)):
    with db:
        db.execute("BEGIN IMMEDIATE")
        row=_archive(db,device["user_id"],archive_id)
        _cas_archive(db,row,payload.expected_revision)
        db.execute("UPDATE archives SET title=?,description=? WHERE id=? AND user_id=?",(payload.title,payload.description,archive_id,device["user_id"]))
        return _archive_view(db,_archive(db,device["user_id"],archive_id))


@router.delete("/archives/{archive_id}")
def delete_archive(archive_id: str,expected_revision: int=Query(...,ge=1),device=Depends(require_device),db=Depends(get_db)):
    with db:
        db.execute("BEGIN IMMEDIATE")
        row=_archive(db,device["user_id"],archive_id)
        _cas_archive(db,row,expected_revision)
        db.execute("UPDATE archives SET deleted_at=? WHERE id=? AND user_id=?",(iso(),archive_id,device["user_id"]))
    return {"deleted":True,"original_resources_deleted":False}


@router.put("/archives/{archive_id}/references")
def add_reference(archive_id: str,payload: ArchiveReference,device=Depends(require_device),db=Depends(get_db)):
    with db:
        db.execute("BEGIN IMMEDIATE")
        row=_archive(db,device["user_id"],archive_id)
        if _entity(db,device["user_id"],payload.kind,payload.entity_id) is None:
            raise HTTPException(404,"原资料不存在")
        _cas_archive(db,row,payload.expected_revision)
        db.execute("INSERT OR IGNORE INTO archive_references VALUES (?,?,?,?,?)",(archive_id,device["user_id"],payload.kind,payload.entity_id,iso()))
        return _archive_view(db,_archive(db,device["user_id"],archive_id))


@router.delete("/archives/{archive_id}/references/{kind}/{entity_id}")
def remove_reference(archive_id: str,kind: Literal["recording","note","todo"],entity_id: str,expected_revision: int=Query(...,ge=1),device=Depends(require_device),db=Depends(get_db)):
    with db:
        db.execute("BEGIN IMMEDIATE")
        row=_archive(db,device["user_id"],archive_id)
        _cas_archive(db,row,expected_revision)
        db.execute("DELETE FROM archive_references WHERE archive_id=? AND user_id=? AND kind=? AND entity_id=?",(archive_id,device["user_id"],kind,entity_id))
        return _archive_view(db,_archive(db,device["user_id"],archive_id))
