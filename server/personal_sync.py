"""Confirmed timetable/profile objects with owner-scoped CAS and durable revisions.

This protocol is deliberately independent of the current Android import file.
Object IDs are assigned by clients and are stable only within an owner and kind.
Single-object operations never silently merge conflicts or revive tombstones.
"""
from __future__ import annotations

import base64
import hashlib
import json
import sqlite3
from datetime import date, datetime, timedelta, timezone
from pathlib import Path
from typing import Annotated, Literal
from zoneinfo import ZoneInfo, ZoneInfoNotFoundError

from fastapi import HTTPException
from pydantic import AfterValidator, BaseModel, ConfigDict, Field, StrictBool, StrictInt, model_validator

from .db import connect
from .utils import iso

Kind = Literal["semester", "course", "lesson", "profile", "source_profile"]
MAX_REVISION = 2**53 - 1
ObjectId = Annotated[str, Field(min_length=1, max_length=100, pattern=r"^[A-Za-z0-9][A-Za-z0-9._:-]*$")]
Label = Annotated[str, Field(min_length=1, max_length=100)]


def _utc(value: str) -> str:
    try:
        if not value.endswith(("Z", "+00:00")):
            raise ValueError("explicit UTC timestamp required")
        parsed = datetime.fromisoformat(value.replace("Z", "+00:00"))
        if parsed.tzinfo is None or parsed.utcoffset() != timedelta(0):
            raise ValueError("explicit UTC timestamp required")
        return parsed.astimezone(timezone.utc).isoformat().replace("+00:00", "Z")
    except (ValueError, OverflowError) as exc:
        raise ValueError("explicit UTC timestamp required") from exc


def _iana(value: str) -> str:
    try:
        if value in {"localtime", "posixrules"} or value.startswith(("posix/", "right/")):
            raise ValueError("explicit IANA timezone required")
        ZoneInfo(value)
    except (ValueError, ZoneInfoNotFoundError) as exc:
        raise ValueError("unknown IANA timezone") from exc
    return value


def _day(value: str) -> str:
    parsed = date.fromisoformat(value)
    if parsed.isoformat() != value:
        raise ValueError("date must use YYYY-MM-DD")
    return value

Utc = Annotated[str, Field(min_length=20, max_length=40), AfterValidator(_utc)]
Iana = Annotated[str, Field(min_length=1, max_length=100), AfterValidator(_iana)]
Day = Annotated[str, Field(min_length=10, max_length=10), AfterValidator(_day)]


class ConfirmedData(BaseModel):
    # Unknown keys, including school login/session/cookie fields, are rejected.
    model_config = ConfigDict(extra="forbid", str_strip_whitespace=True)


class SchoolPeriodData(ConfirmedData):
    start: str = Field(pattern=r"^(?:[01][0-9]|2[0-3]):[0-5][0-9]$")
    end: str = Field(pattern=r"^(?:[01][0-9]|2[0-3]):[0-5][0-9]$")

    @model_validator(mode="after")
    def positive_range(self):
        if self.start >= self.end:
            raise ValueError("school period must end after it starts")
        return self


class SemesterData(ConfirmedData):
    title: str = Field(min_length=1, max_length=200)
    monday: Day
    weeks: StrictInt = Field(ge=1, le=53)
    timezone: Iana
    periods: list[SchoolPeriodData] = Field(default_factory=list, max_length=30)

    @model_validator(mode="after")
    def starts_on_monday(self):
        if date.fromisoformat(self.monday).weekday() != 0:
            raise ValueError("semester must start on Monday")
        if any(previous.end > current.start for previous, current in zip(self.periods, self.periods[1:])):
            raise ValueError("school periods must be ordered and not overlap")
        return self


class CourseData(ConfirmedData):
    semester_id: ObjectId
    title: str = Field(min_length=1, max_length=200)
    teacher: str = Field(default="", max_length=100)


class LessonData(ConfirmedData):
    semester_id: ObjectId
    course_id: ObjectId
    date: Day
    week: StrictInt = Field(ge=1, le=53)
    location: str = Field(default="", max_length=200)
    period_start: StrictInt | None = Field(default=None, ge=1, le=30)
    period_end: StrictInt | None = Field(default=None, ge=1, le=30)
    timezone: Iana | None = None
    started_at: Utc | None = None
    ended_at: Utc | None = None

    @model_validator(mode="after")
    def has_explicit_time_or_sections(self):
        if (self.period_start is None) != (self.period_end is None):
            raise ValueError("section endpoints must be present together")
        if self.period_start is not None and self.period_end < self.period_start:
            raise ValueError("section range is reversed")
        if (self.started_at is None) != (self.ended_at is None):
            raise ValueError("UTC endpoints must be present together")
        if self.started_at is None:
            if self.period_start is None:
                raise ValueError("lesson needs UTC endpoints or a section range")
            return self
        if self.timezone is None:
            raise ValueError("timed lesson needs an explicit IANA timezone")
        begin, end = _parse(self.started_at), _parse(self.ended_at)
        if not timedelta(0) < end - begin <= timedelta(days=1):
            raise ValueError("lesson interval must be positive and no longer than one day")
        if begin.astimezone(ZoneInfo(self.timezone)).date().isoformat() != self.date:
            raise ValueError("lesson date must match its explicit timezone")
        return self


class EffectiveData(ConfirmedData):
    effective_from: Utc | None = None
    effective_until: Utc | None = None

    @model_validator(mode="after")
    def valid_effective_range(self):
        if self.effective_from and self.effective_until and _parse(self.effective_from) >= _parse(self.effective_until):
            raise ValueError("effective range is reversed")
        return self


class ProfileVersionData(EffectiveData):
    version_id: ObjectId
    names: list[Label] = Field(default_factory=list, max_length=20)
    class_names: list[Label] = Field(default_factory=list, max_length=30)
    course_ids: list[ObjectId] = Field(default_factory=list, max_length=100)
    groups: list[Label] = Field(default_factory=list, max_length=50)
    roles: list[Label] = Field(default_factory=list, max_length=30)


class SourceProfileVersionData(EffectiveData):
    version_id: ObjectId
    source_id: ObjectId
    names: list[Label] | None = Field(default=None, max_length=20)
    class_names: list[Label] | None = Field(default=None, max_length=30)
    course_ids: list[ObjectId] | None = Field(default=None, max_length=100)
    groups: list[Label] | None = Field(default=None, max_length=50)
    roles: list[Label] | None = Field(default=None, max_length=30)
    direct: StrictBool | None = None
    everyone: StrictBool | None = None

    @model_validator(mode="after")
    def private_chat_has_no_group_wide_opt_in(self):
        if self.direct is True and self.everyone is True:
            raise ValueError("private chats have no group-wide assignment opt-in")
        return self


class ProfileHistoryData(ConfirmedData):
    profile_id: ObjectId
    versions: list[ProfileVersionData] = Field(default_factory=list, max_length=2000)
    source_versions: list[SourceProfileVersionData] = Field(default_factory=list, max_length=2000)

    @model_validator(mode="after")
    def unique_versions_and_total_limit(self):
        versions = self.versions + self.source_versions
        if len(versions) > 2000:
            raise ValueError("profile history exceeds supported size")
        ids = [version.version_id for version in versions]
        if len(ids) != len(set(ids)):
            raise ValueError("profile history version IDs must be unique")
        return self


class ProfileData(EffectiveData):
    names: list[Label] = Field(default_factory=list, max_length=20)
    class_names: list[Label] = Field(default_factory=list, max_length=30)
    course_ids: list[ObjectId] = Field(default_factory=list, max_length=100)
    groups: list[Label] = Field(default_factory=list, max_length=50)
    roles: list[Label] = Field(default_factory=list, max_length=30)
    history: ProfileHistoryData | None = None

    @model_validator(mode="after")
    def history_is_a_complete_replacement(self):
        if self.history is not None:
            legacy_fields = {"names", "class_names", "course_ids", "groups", "roles",
                             "effective_from", "effective_until"}
            if self.model_fields_set & legacy_fields:
                raise ValueError("profile history cannot be mixed with legacy single-version fields")
        return self


class SourceProfileData(EffectiveData):
    profile_id: ObjectId
    source_id: ObjectId
    names: list[Label] | None = Field(default=None, max_length=20)
    class_names: list[Label] | None = Field(default=None, max_length=30)
    course_ids: list[ObjectId] | None = Field(default=None, max_length=100)
    groups: list[Label] | None = Field(default=None, max_length=50)
    roles: list[Label] | None = Field(default=None, max_length=30)
    direct: StrictBool | None = None
    everyone: StrictBool | None = None

    @model_validator(mode="after")
    def private_chat_has_no_group_wide_opt_in(self):
        if self.direct is True and self.everyone is True:
            raise ValueError("private chats have no group-wide assignment opt-in")
        return self


DATA_MODELS = {
    "semester": SemesterData, "course": CourseData, "lesson": LessonData,
    "profile": ProfileData, "source_profile": SourceProfileData,
}


class PersonalOperation(BaseModel):
    model_config = ConfigDict(extra="forbid", str_strip_whitespace=True)
    operation_id: ObjectId
    object_id: ObjectId
    kind: Kind
    action: Literal["upsert", "delete", "restore"] = "upsert"
    base_revision: StrictInt = Field(ge=0, le=MAX_REVISION)
    confirmed: StrictBool | None = None
    data: dict | None = None

    @model_validator(mode="after")
    def confirmed_structured_data_only(self):
        if self.action == "delete":
            if self.data is not None:
                raise ValueError("delete must not include replacement data")
        else:
            if self.confirmed is not True or self.data is None:
                raise ValueError("only explicitly confirmed structured data may be synchronized")
            validated = DATA_MODELS[self.kind].model_validate(self.data)
            self.data = validated.model_dump(mode="json", exclude_unset=(self.kind == "profile" and
                "history" in validated.model_fields_set))
            if self.kind == "profile" and self.data.get("history") is not None:
                if self.data["history"]["profile_id"] != self.object_id:
                    raise ValueError("profile history identity must match the object ID")
            # Keep pre-periods request hashes stable for durable operation replays.
            if self.kind == "semester" and "periods" not in validated.model_fields_set:
                self.data.pop("periods", None)
            if len(_json(self.data).encode("utf-8")) > 32 * 1024:
                raise ValueError("confirmed object exceeds 32 KiB")
        return self


def _parse(value: str) -> datetime:
    return datetime.fromisoformat(value.replace("Z", "+00:00"))


def _json(value: object) -> str:
    return json.dumps(value, ensure_ascii=False, sort_keys=True, separators=(",", ":"))


def init_personal_sync(path: str | Path) -> None:
    db = connect(path)
    try:
        db.executescript("""
            CREATE TABLE IF NOT EXISTS personal_versions (
                user_id TEXT PRIMARY KEY REFERENCES users(id),
                revision INTEGER NOT NULL CHECK(revision >= 0));
            CREATE TABLE IF NOT EXISTS personal_objects (
                user_id TEXT NOT NULL REFERENCES users(id),
                kind TEXT NOT NULL CHECK(kind IN ('semester','course','lesson','profile','source_profile')),
                object_id TEXT NOT NULL, revision INTEGER NOT NULL,
                payload_json TEXT NOT NULL, source_id TEXT,
                created_at TEXT NOT NULL, updated_at TEXT NOT NULL, deleted_at TEXT,
                PRIMARY KEY(user_id,kind,object_id));
            CREATE UNIQUE INDEX IF NOT EXISTS idx_personal_global_profile
                ON personal_objects(user_id) WHERE kind='profile' AND deleted_at IS NULL;
            CREATE UNIQUE INDEX IF NOT EXISTS idx_personal_source_profile
                ON personal_objects(user_id,source_id) WHERE kind='source_profile' AND deleted_at IS NULL;
            CREATE TABLE IF NOT EXISTS personal_refs (
                user_id TEXT NOT NULL, from_kind TEXT NOT NULL, from_id TEXT NOT NULL,
                to_kind TEXT NOT NULL, to_id TEXT NOT NULL,
                PRIMARY KEY(user_id,from_kind,from_id,to_kind,to_id),
                FOREIGN KEY(user_id,from_kind,from_id)
                    REFERENCES personal_objects(user_id,kind,object_id) ON DELETE CASCADE);
            CREATE INDEX IF NOT EXISTS idx_personal_incoming_refs
                ON personal_refs(user_id,to_kind,to_id);
            CREATE TABLE IF NOT EXISTS personal_changes (
                user_id TEXT NOT NULL REFERENCES users(id), revision INTEGER NOT NULL,
                item_json TEXT NOT NULL, PRIMARY KEY(user_id,revision));
            CREATE TABLE IF NOT EXISTS personal_operations (
                user_id TEXT NOT NULL REFERENCES users(id), operation_id TEXT NOT NULL,
                request_hash TEXT NOT NULL, status INTEGER NOT NULL, response_json TEXT NOT NULL,
                created_at TEXT NOT NULL, PRIMARY KEY(user_id,operation_id));
        """)
    finally:
        db.close()


def current_revision(db: sqlite3.Connection, user_id: str) -> int:
    row = db.execute("SELECT revision FROM personal_versions WHERE user_id=?", (user_id,)).fetchone()
    return row["revision"] if row else 0


def _find(db: sqlite3.Connection, user_id: str, kind: str, object_id: str):
    return db.execute("SELECT * FROM personal_objects WHERE user_id=? AND kind=? AND object_id=?",
                      (user_id, kind, object_id)).fetchone()


def serialize(row: sqlite3.Row) -> dict:
    return {
        "kind": row["kind"], "object_id": row["object_id"], "revision": row["revision"],
        "data": None if row["deleted_at"] else json.loads(row["payload_json"]),
        "created_at": row["created_at"], "updated_at": row["updated_at"], "deleted_at": row["deleted_at"],
    }


def get_object(db: sqlite3.Connection, user_id: str, kind: Kind, object_id: str) -> dict:
    row = _find(db, user_id, kind, object_id)
    if row is None:
        raise HTTPException(status_code=404, detail="对象不存在")
    return serialize(row)


def _references(kind: str, data: dict) -> list[tuple[str, str]]:
    refs: set[tuple[str, str]] = set()
    if kind in {"course", "lesson"}:
        refs.add(("semester", data["semester_id"]))
    if kind == "lesson":
        refs.add(("course", data["course_id"]))
    if kind == "source_profile":
        refs.update({("profile", data["profile_id"]), ("source", data["source_id"])})
    if kind == "profile" and data.get("history") is not None:
        history = data["history"]
        for version in history["versions"]:
            refs.update(("course", item) for item in version.get("course_ids", []))
        for version in history["source_versions"]:
            refs.add(("source", version["source_id"]))
            refs.update(("course", item) for item in (version.get("course_ids") or []))
    elif kind in {"profile", "source_profile"}:
        refs.update(("course", item) for item in data["course_ids"] or [])
    return sorted(refs)


def _lesson_in_semester(lesson: dict, semester: dict) -> bool:
    days = (date.fromisoformat(lesson["date"]) - date.fromisoformat(semester["monday"])).days
    return 0 <= days < semester["weeks"] * 7 and days // 7 + 1 == lesson["week"]


def _relation_error(db: sqlite3.Connection, user_id: str, operation: PersonalOperation) -> str | None:
    kind, object_id, data = operation.kind, operation.object_id, operation.data
    related = {}
    for target_kind, target_id in _references(kind, data):
        if target_kind == "source":
            row = db.execute("SELECT id FROM chat_sources WHERE id=? AND user_id=?",
                             (target_id, user_id)).fetchone()
        else:
            row = _find(db, user_id, target_kind, target_id)
            if row is not None and row["deleted_at"] is not None:
                row = None
        if row is None:
            return "关联对象不可用，请先同步本账号的关联对象"
        if target_kind != "source":
            related[(target_kind, target_id)] = json.loads(row["payload_json"])
    if kind == "lesson":
        if related[("course", data["course_id"])]["semester_id"] != data["semester_id"]:
            return "课程与课次必须属于同一学期"
        if not _lesson_in_semester(data, related[("semester", data["semester_id"])]):
            return "课次日期和周次不在所选学期内"
    if kind == "profile":
        if db.execute("SELECT 1 FROM personal_objects WHERE user_id=? AND kind='profile' "
                      "AND object_id<>? AND deleted_at IS NULL", (user_id, object_id)).fetchone():
            return "每个账号只保留一个全局本人档案"
    if kind == "source_profile":
        if db.execute("SELECT 1 FROM personal_objects WHERE user_id=? AND kind='source_profile' "
                      "AND source_id=? AND object_id<>? AND deleted_at IS NULL",
                      (user_id, data["source_id"], object_id)).fetchone():
            return "这个来源已有身份覆盖，请更新已有对象"
    if kind in {"semester", "course"}:
        children = db.execute("SELECT o.payload_json FROM personal_refs r JOIN personal_objects o "
                              "ON o.user_id=r.user_id AND o.kind=r.from_kind AND o.object_id=r.from_id "
                              "WHERE r.user_id=? AND r.to_kind=? AND r.to_id=? "
                              "AND o.kind='lesson' AND o.deleted_at IS NULL",
                              (user_id, kind, object_id)).fetchall()
        for child in children:
            lesson = json.loads(child["payload_json"])
            if kind == "semester" and not _lesson_in_semester(lesson, data):
                return "学期变更会使已有课次日期或周次失效，请先明确处理相关课次"
            if kind == "course" and lesson["semester_id"] != data["semester_id"]:
                return "课程仍有原学期课次，不能直接移至另一学期"
    return None


def apply_operation(db: sqlite3.Connection, user_id: str, operation: PersonalOperation) -> tuple[int, dict]:
    """One transaction stores state, change snapshot and operation outcome together."""
    request_hash = hashlib.sha256(_json(operation.model_dump(mode="json")).encode("utf-8")).hexdigest()
    db.execute("BEGIN IMMEDIATE")
    with db:
        previous = db.execute("SELECT * FROM personal_operations WHERE user_id=? AND operation_id=?",
                              (user_id, operation.operation_id)).fetchone()
        if previous:
            if previous["request_hash"] != request_hash:
                return 409, {"error": "operation_id_reused", "message": "操作编号已用于不同内容"}
            return previous["status"], json.loads(previous["response_json"])
        row = _find(db, user_id, operation.kind, operation.object_id)
        revision = current_revision(db, user_id)
        now = iso()

        def finish(status: int, body: dict) -> tuple[int, dict]:
            db.execute("INSERT INTO personal_operations(user_id,operation_id,request_hash,status,response_json,created_at) "
                       "VALUES (?,?,?,?,?,?)",
                       (user_id, operation.operation_id, request_hash, status, _json(body), now))
            return status, body

        def conflict(code: str, message: str) -> tuple[int, dict]:
            return finish(409, {"error": code, "message": message, "server_revision": revision,
                                "current": serialize(row) if row else None})

        if operation.base_revision != (row["revision"] if row else 0):
            return conflict("revision_conflict", "对象已变化，请保留本机修改并核对服务器版本")
        if operation.action == "upsert" and row and row["deleted_at"]:
            return conflict("object_deleted", "对象已删除，恢复需要显式 restore 操作")
        if operation.action == "restore" and (row is None or row["deleted_at"] is None):
            return conflict("not_deleted", "只有墓碑对象可以恢复")
        if operation.action == "delete":
            if db.execute("SELECT 1 FROM personal_refs WHERE user_id=? AND to_kind=? AND to_id=? LIMIT 1",
                          (user_id, operation.kind, operation.object_id)).fetchone():
                return conflict("relationship_conflict", "对象仍被引用，请先处理相关对象")
        else:
            error = _relation_error(db, user_id, operation)
            if error:
                return conflict("relationship_conflict", error)
        if revision >= MAX_REVISION:
            return conflict("revision_exhausted", "同步修订号已达到协议上限")
        revision += 1
        deleted_at = now if operation.action == "delete" else None
        source_id = operation.data["source_id"] if operation.kind == "source_profile" and not deleted_at else None
        db.execute("INSERT INTO personal_objects(user_id,kind,object_id,revision,payload_json,source_id,created_at,updated_at,deleted_at) "
                   "VALUES (?,?,?,?,?,?,?,?,?) ON CONFLICT(user_id,kind,object_id) DO UPDATE SET "
                   "revision=excluded.revision,payload_json=excluded.payload_json,source_id=excluded.source_id,"
                   "updated_at=excluded.updated_at,deleted_at=excluded.deleted_at",
                   (user_id, operation.kind, operation.object_id, revision, _json(None if deleted_at else operation.data),
                    source_id, now, now, deleted_at))
        db.execute("DELETE FROM personal_refs WHERE user_id=? AND from_kind=? AND from_id=?",
                   (user_id, operation.kind, operation.object_id))
        if not deleted_at:
            db.executemany("INSERT INTO personal_refs(user_id,from_kind,from_id,to_kind,to_id) VALUES (?,?,?,?,?)",
                           [(user_id, operation.kind, operation.object_id, kind, key)
                            for kind, key in _references(operation.kind, operation.data)])
        item = serialize(_find(db, user_id, operation.kind, operation.object_id))
        db.execute("INSERT INTO personal_versions(user_id,revision) VALUES (?,?) "
                   "ON CONFLICT(user_id) DO UPDATE SET revision=excluded.revision", (user_id, revision))
        db.execute("INSERT INTO personal_changes(user_id,revision,item_json) VALUES (?,?,?)",
                   (user_id, revision, _json(item)))
        return finish(200, {"applied": True, "item": item, "server_revision": revision})


def _owner_tag(user_id: str) -> str:
    return hashlib.sha256(user_id.encode("utf-8")).hexdigest()


def list_changes(
    db: sqlite3.Connection,
    user_id: str,
    since: int,
    limit: int,
    cursor: str | None,
    kind: str | None = None,
) -> dict:
    if kind is not None and kind not in {"semester", "course", "lesson", "profile", "source_profile"}:
        raise HTTPException(status_code=422, detail="无效的同步对象范围")
    highest = current_revision(db, user_id)
    after, until = since, highest
    if cursor:
        try:
            raw = json.loads(base64.urlsafe_b64decode(cursor + "=" * (-len(cursor) % 4)))
            base_keys = {"owner", "after", "until", "since"}
            expected_keys = base_keys if kind is None else base_keys | {"kind"}
            if set(raw) != expected_keys or raw["owner"] != _owner_tag(user_id):
                raise ValueError("cursor owner mismatch")
            if kind is not None and raw["kind"] != kind:
                raise ValueError("cursor scope mismatch")
            if any(type(raw[key]) is not int for key in ("after", "until", "since")):
                raise ValueError("cursor revisions must be integers")
            after, until = raw["after"], raw["until"]
            if raw["since"] != since or not 0 <= since <= after <= until <= highest:
                raise ValueError("cursor range mismatch")
        except (ValueError, TypeError, KeyError, UnicodeDecodeError) as exc:
            raise HTTPException(status_code=400, detail="无效的账号同步游标") from exc
    elif since > highest:
        raise HTTPException(status_code=409, detail={"error": "cursor_ahead", "server_revision": highest})
    query = ("SELECT revision,item_json FROM personal_changes WHERE user_id=? AND revision>? AND revision<=? ")
    params: tuple[object, ...] = (user_id, after, until)
    if kind is not None:
        query += "AND json_extract(item_json, '$.kind')=? "
        params += (kind,)
    query += "ORDER BY revision LIMIT ?"
    rows = db.execute(query, params + (limit + 1,)).fetchall()
    more, page = len(rows) > limit, rows[:limit]
    next_cursor = None
    if more:
        value = {"owner": _owner_tag(user_id), "after": page[-1]["revision"], "until": until, "since": since}
        if kind is not None:
            value["kind"] = kind
        next_cursor = base64.urlsafe_b64encode(_json(value).encode("utf-8")).decode("ascii").rstrip("=")
    return {
        "items": [json.loads(row["item_json"]) for row in page], "server_revision": until,
        "next_cursor": next_cursor, "checkpoint_revision": None if more else until,
        "kind_scope": kind,
    }
