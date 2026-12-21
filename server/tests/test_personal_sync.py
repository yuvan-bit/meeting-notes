from __future__ import annotations

import base64
import json
import sqlite3
import threading
from concurrent.futures import ThreadPoolExecutor
from uuid import uuid4

import pytest
from fastapi import FastAPI
from fastapi.testclient import TestClient

from server.db import LEGACY_USER_ID, connect
from server.pairing import create_device
from server.personal_sync import PersonalOperation, apply_operation, current_revision, init_personal_sync
from server.routers.personal_sync import router
from server.utils import iso

from .conftest import auth

ROOT = "/api/v1/personal-sync"
SEMESTER = {"title": "合成学期", "monday": "2026-12-14", "weeks": 16, "timezone": "Asia/Shanghai"}
COURSE = {"semester_id": "term", "title": "合成课程", "teacher": "虚构教师"}
LESSON = {"semester_id": "term", "course_id": "course", "date": "2026-12-17", "week": 1,
          "timezone": "Asia/Shanghai", "started_at": "2026-12-17T00:00:00Z",
          "ended_at": "2026-12-17T01:30:00Z", "location": "合成教室"}


@pytest.fixture
def personal_client(settings):
    init_personal_sync(settings.db_path)
    app = FastAPI()
    app.state.settings = settings
    app.include_router(router, prefix="/api/v1")
    with TestClient(app) as client:
        yield client


@pytest.fixture
def devices(settings):
    db = connect(settings.db_path)
    try:
        with db:
            db.execute("INSERT INTO users(id,display_name,created_at) VALUES (?,?,?)",
                       ("2", "虚构账号B", iso()))
        _, phone_a = create_device(db, "合成手机A", "phone")
        _, pc_a = create_device(db, "合成电脑A", "pc")
        _, phone_b = create_device(db, "合成手机B", "phone", user_id="2")
        return {"a": phone_a, "a_pc": pc_a, "b": phone_b}
    finally:
        db.close()


def operation(kind, object_id, data=None, *, base=0, action="upsert", operation_id=None):
    value = {"operation_id": operation_id or uuid4().hex, "object_id": object_id, "kind": kind,
             "action": action, "base_revision": base}
    if action != "delete":
        value.update(confirmed=True, data=data)
    return value


def mutate(client, token, kind, object_id, data=None, **kwargs):
    return client.post(ROOT + "/operations", json=operation(kind, object_id, data, **kwargs), headers=auth(token))


def accepted(response):
    assert response.status_code == 200, response.text
    return response.json()["item"]


def seed(client, token):
    return (accepted(mutate(client, token, "semester", "term", SEMESTER)),
            accepted(mutate(client, token, "course", "course", COURSE)),
            accepted(mutate(client, token, "lesson", "lesson", LESSON)))


def add_source(settings, owner=LEGACY_USER_ID, key="synthetic-source"):
    db = connect(settings.db_path)
    try:
        with db:
            db.execute("INSERT INTO chat_sources(id,app,title,normalized_title,created_at,updated_at,user_id) "
                       "VALUES (?,'wechat','虚构同名群','虚构同名群',?,?,?)", (key, iso(), iso(), owner))
    finally:
        db.close()
    return key


def test_owner_scoping_includes_ids_operations_relations_and_cursors(personal_client, devices):
    client, token_a, token_b = personal_client, devices["a"], devices["b"]
    payload = operation("semester", "term", SEMESTER, operation_id="same-operation")
    assert client.post(ROOT + "/operations", json=payload, headers=auth(token_a)).status_code == 200
    assert client.get(ROOT + "/objects/semester/term", headers=auth(token_b)).status_code == 404
    assert client.get(ROOT, headers=auth(token_b)).json()["items"] == []
    denied = mutate(client, token_b, "course", "foreign-course", COURSE)
    assert denied.status_code == 409 and denied.json()["error"] == "relationship_conflict"
    assert denied.json()["current"] is None
    assert client.post(ROOT + "/operations", json=payload, headers=auth(token_b)).status_code == 200
    accepted(mutate(client, token_a, "course", "course", COURSE))
    first = client.get(ROOT, params={"limit": 1}, headers=auth(token_a)).json()
    assert first["next_cursor"]
    assert client.get(ROOT, params={"limit": 1, "cursor": first["next_cursor"]},
                      headers=auth(token_b)).status_code == 400
    assert client.get(ROOT, headers=auth(devices["a_pc"])).json()["items"] == \
        client.get(ROOT, headers=auth(token_a)).json()["items"]
    assert client.get(ROOT).status_code == 401


def test_cas_and_operation_replays_preserve_the_winning_user_edit(personal_client, devices):
    client, token = personal_client, devices["a"]
    first = operation("profile", "me", {"names": ["小岚"]}, operation_id="create-me")
    created = client.post(ROOT + "/operations", json=first, headers=auth(token))
    assert created.status_code == 200
    edit = operation("profile", "me", {"names": ["岚同学"]}, base=1, operation_id="manual-edit")
    edited = client.post(ROOT + "/operations", json=edit, headers=auth(token))
    assert edited.status_code == 200
    assert client.post(ROOT + "/operations", json=first, headers=auth(token)).json() == created.json()
    stale = operation("profile", "me", {"names": ["旧昵称"]}, base=1, operation_id="stale-edit")
    conflict = client.post(ROOT + "/operations", json=stale, headers=auth(token))
    assert conflict.status_code == 409 and conflict.json()["error"] == "revision_conflict"
    assert conflict.json()["current"]["data"]["names"] == ["岚同学"]
    accepted(mutate(client, token, "profile", "me", {"names": ["最新昵称"]}, base=2))
    assert client.post(ROOT + "/operations", json=stale, headers=auth(token)).json() == conflict.json()
    stale["base_revision"] = 3
    reused = client.post(ROOT + "/operations", json=stale, headers=auth(token))
    assert reused.status_code == 409 and reused.json()["error"] == "operation_id_reused"
    current = client.get(ROOT + "/objects/profile/me", headers=auth(token)).json()
    assert current["data"]["names"] == ["最新昵称"] and current["revision"] == 3


def test_tombstones_block_late_creates_and_require_explicit_restore(personal_client, devices):
    client, token = personal_client, devices["a"]
    accepted(mutate(client, token, "profile", "me", {"names": ["小岚"]}))
    deleted = accepted(mutate(client, token, "profile", "me", base=1, action="delete"))
    assert deleted["deleted_at"] and deleted["data"] is None
    assert mutate(client, token, "profile", "me", {"names": ["旧分析"]}, base=1).json()["error"] == "revision_conflict"
    assert mutate(client, token, "profile", "me", {"names": ["新档案"]}, base=2).json()["error"] == "object_deleted"
    restored = accepted(mutate(client, token, "profile", "me", {"names": ["手动恢复"]}, base=2, action="restore"))
    assert restored["revision"] == 3 and restored["deleted_at"] is None
    never_uploaded = accepted(mutate(client, token, "lesson", "offline-deleted", action="delete"))
    assert never_uploaded["deleted_at"] and never_uploaded["revision"] == 4
    late = mutate(client, token, "lesson", "offline-deleted", LESSON)
    assert late.status_code == 409 and late.json()["error"] == "revision_conflict"


def test_fixed_watermark_pagination_includes_deletions_and_catches_next_changes(personal_client, devices):
    client, token = personal_client, devices["a"]
    term, course, lesson = seed(client, token)
    accepted(mutate(client, token, "lesson", "lesson", base=lesson["revision"], action="delete"))
    first = client.get(ROOT, params={"limit": 1}, headers=auth(token)).json()
    assert first["server_revision"] == 4 and first["checkpoint_revision"] is None
    accepted(mutate(client, token, "course", "course", {**COURSE, "teacher": "新教师"}, base=course["revision"]))
    pages, page = first["items"], first
    while page["next_cursor"]:
        response = client.get(ROOT, params={"limit": 1, "cursor": page["next_cursor"]}, headers=auth(token))
        assert response.status_code == 200, response.text
        page = response.json()
        pages.extend(page["items"])
    assert [item["revision"] for item in pages] == [1, 2, 3, 4]
    assert pages[-1]["deleted_at"] and pages[-1]["data"] is None
    assert page["checkpoint_revision"] == 4
    followup = client.get(ROOT, params={"since": 4}, headers=auth(token)).json()
    assert [item["revision"] for item in followup["items"]] == [5]
    assert followup["checkpoint_revision"] == 5
    assert client.get(ROOT, params={"since": 6}, headers=auth(token)).status_code == 409
    raw = {"owner": "wrong-owner", "after": 1, "until": 4, "since": 0}
    invalid = base64.urlsafe_b64encode(json.dumps(raw).encode()).decode()
    assert client.get(ROOT, params={"cursor": invalid}, headers=auth(token)).status_code == 400
    assert client.get(ROOT, params={"cursor": "%%%"}, headers=auth(token)).status_code == 400
    assert client.get(ROOT, params={"limit": 201}, headers=auth(token)).status_code == 422


def test_kind_scoped_changes_skip_other_objects_bind_cursor_and_advance_empty_watermark(personal_client, devices):
    client, token = personal_client, devices["a"]
    semester = accepted(mutate(client, token, "semester", "term", SEMESTER))
    course = accepted(mutate(client, token, "course", "course-a", {**COURSE, "semester_id": "term"}))
    profile = accepted(mutate(client, token, "profile", "profile-a", {"names": ["合成甲"]}))
    course = accepted(mutate(client, token, "course", "course-a",
                             {**COURSE, "semester_id": "term", "teacher": "合成教师"}, base=course["revision"]))
    profile = accepted(mutate(client, token, "profile", "profile-a", {"names": ["合成乙"]},
                              base=profile["revision"]))
    semester = accepted(mutate(client, token, "semester", "term",
                               {**SEMESTER, "title": "合成学期二"}, base=semester["revision"]))
    profile = accepted(mutate(client, token, "profile", "profile-a", {"names": ["合成丙"]},
                              base=profile["revision"]))

    first = client.get(ROOT, params={"kind": "profile", "limit": 1}, headers=auth(token))
    assert first.status_code == 200, first.text
    page = first.json()
    assert page["kind_scope"] == "profile"
    assert [item["revision"] for item in page["items"]] == [3]
    assert page["server_revision"] == 7 and page["checkpoint_revision"] is None
    cursor = page["next_cursor"]
    assert cursor

    wrong_scope = client.get(ROOT, params={"kind": "course", "limit": 1, "cursor": cursor}, headers=auth(token))
    assert wrong_scope.status_code == 400
    missing_scope = client.get(ROOT, params={"limit": 1, "cursor": cursor}, headers=auth(token))
    assert missing_scope.status_code == 400

    second = client.get(ROOT, params={"kind": "profile", "limit": 1, "cursor": cursor}, headers=auth(token))
    assert second.status_code == 200, second.text
    assert [item["revision"] for item in second.json()["items"]] == [5]
    third = client.get(ROOT, params={"kind": "profile", "limit": 1,
                                     "cursor": second.json()["next_cursor"]}, headers=auth(token))
    assert third.status_code == 200, third.text
    assert [item["revision"] for item in third.json()["items"]] == [7]
    assert third.json()["checkpoint_revision"] == 7

    empty = client.get(ROOT, params={"kind": "source_profile", "since": 0}, headers=auth(token)).json()
    assert empty["items"] == [] and empty["kind_scope"] == "source_profile"
    assert empty["server_revision"] == empty["checkpoint_revision"] == 7


def test_relationships_block_orphans_and_conflicting_parent_edits(personal_client, devices):
    client, token = personal_client, devices["a"]
    term, course, lesson = seed(client, token)
    assert mutate(client, token, "semester", "term", base=term["revision"], action="delete").json()["error"] == "relationship_conflict"
    assert mutate(client, token, "course", "course", base=course["revision"], action="delete").json()["error"] == "relationship_conflict"
    assert mutate(client, token, "semester", "term", {**SEMESTER, "monday": "2026-12-21"}, base=term["revision"]).status_code == 409
    accepted(mutate(client, token, "semester", "next-term", {**SEMESTER, "title": "另一个学期"}))
    assert mutate(client, token, "course", "course", {**COURSE, "semester_id": "next-term"}, base=course["revision"]).status_code == 409
    assert mutate(client, token, "lesson", "bad-course-term", {**LESSON, "semester_id": "next-term"}).status_code == 409
    assert mutate(client, token, "lesson", "bad-week", {**LESSON, "week": 2}).status_code == 409
    moved = accepted(mutate(client, token, "lesson", "lesson",
                            {**LESSON, "started_at": "2026-12-17T02:00:00Z", "ended_at": "2026-12-17T03:00:00Z"},
                            base=lesson["revision"]))
    accepted(mutate(client, token, "lesson", "lesson", base=moved["revision"], action="delete"))
    accepted(mutate(client, token, "course", "course", base=course["revision"], action="delete"))
    accepted(mutate(client, token, "semester", "term", base=term["revision"], action="delete"))


def test_profiles_require_owned_explicit_sources_and_unique_overrides(personal_client, devices, settings):
    client, token = personal_client, devices["a"]
    seed(client, token)
    profile = accepted(mutate(client, token, "profile", "me", {"names": ["小岚"], "course_ids": ["course"]}))
    assert mutate(client, token, "profile", "second-global", {"names": ["另一个档案"]}).status_code == 409
    source = add_source(settings)
    foreign = add_source(settings, "2", "foreign-source")
    override = {"profile_id": "me", "source_id": foreign, "groups": ["第三组"], "direct": False, "everyone": True}
    assert mutate(client, token, "source_profile", "override", override).status_code == 409
    override["source_id"] = source
    item = accepted(mutate(client, token, "source_profile", "override", override))
    assert item["data"]["names"] is None  # inherit; empty list is a distinct explicit override
    assert mutate(client, token, "source_profile", "duplicate-source", override).status_code == 409
    assert mutate(client, token, "profile", "me", base=profile["revision"], action="delete").status_code == 409
    accepted(mutate(client, token, "source_profile", "override", base=item["revision"], action="delete"))
    accepted(mutate(client, token, "profile", "me", base=profile["revision"], action="delete"))


def test_profile_history_roundtrips_as_one_complete_object(personal_client, devices, settings):
    client, token = personal_client, devices["a"]
    seed(client, token)
    source = add_source(settings)
    history = {
        "profile_id": "me",
        "versions": [
            {"version_id": "global-old", "names": ["旧昵称"], "groups": ["旧组"],
             "effective_from": "2026-01-01T00:00:00Z", "effective_until": "2026-06-01T00:00:00Z"},
            {"version_id": "global-current", "names": ["当前昵称"], "course_ids": ["course"],
             "effective_from": "2026-06-01T00:00:00Z"},
        ],
        "source_versions": [
            {"version_id": "source-old", "source_id": source, "groups": ["旧来源组"], "direct": False,
             "effective_from": "2026-01-01T00:00:00Z", "effective_until": "2026-06-01T00:00:00Z"},
            {"version_id": "source-current", "source_id": source, "groups": [], "direct": False, "everyone": True,
             "effective_from": "2026-06-01T00:00:00Z"},
        ],
    }
    item = accepted(mutate(client, token, "profile", "me", {"history": history}))
    assert item["data"] == {"history": history}
    current = client.get(ROOT + "/objects/profile/me", headers=auth(token)).json()
    assert current["data"] == {"history": history}
    replacement = {"profile_id": "me", "versions": [
        {"version_id": "global-current", "names": ["当前昵称"]}], "source_versions": []}
    updated = accepted(mutate(client, token, "profile", "me", {"history": replacement}, base=item["revision"]))
    assert updated["data"] == {"history": replacement}


def test_profile_history_rejects_unknown_duplicate_and_mixed_fields(personal_client, devices, settings):
    client, token = personal_client, devices["a"]
    source = add_source(settings)
    base_history = {"profile_id": "me", "versions": [{"version_id": "global"}], "source_versions": []}
    assert mutate(client, token, "profile", "me", {"history": base_history, "names": ["混合"]}).status_code == 422
    duplicate = {"profile_id": "me", "versions": [{"version_id": "same"}],
                 "source_versions": [{"version_id": "same", "source_id": source}]}
    assert mutate(client, token, "profile", "me", {"history": duplicate}).status_code == 422
    unknown = {"profile_id": "me", "versions": [{"version_id": "global", "cookie": "synthetic-secret"}],
               "source_versions": []}
    assert mutate(client, token, "profile", "me", {"history": unknown}).status_code == 422
    bad_switch = {"profile_id": "me", "versions": [], "source_versions": [
        {"version_id": "source", "source_id": source, "direct": True, "everyone": True}]}
    assert mutate(client, token, "profile", "me", {"history": bad_switch}).status_code == 422
    wrong_id = {"profile_id": "another", "versions": [], "source_versions": []}
    assert mutate(client, token, "profile", "me", {"history": wrong_id}).status_code == 422
    assert client.get(ROOT, headers=auth(token)).json()["items"] == []


def test_profile_history_requires_account_owned_stable_references(personal_client, devices, settings):
    client, token = personal_client, devices["a"]
    seed(client, token)
    add_source(settings, "2", "foreign-source")
    history = {"profile_id": "me", "versions": [
        {"version_id": "global", "course_ids": ["missing-course"]}], "source_versions": []}
    assert mutate(client, token, "profile", "me", {"history": history}).status_code == 409
    history["versions"][0]["course_ids"] = ["course"]
    history["source_versions"] = [{"version_id": "source", "source_id": "foreign-source"}]
    assert mutate(client, token, "profile", "me", {"history": history}).status_code == 409
    assert client.get(ROOT + "/objects/profile/me", headers=auth(token)).status_code == 404


def test_section_only_lessons_keep_unknown_clock_times(personal_client, devices):
    client, token = personal_client, devices["a"]
    seed(client, token)
    data = {key: value for key, value in LESSON.items() if key not in {"timezone", "started_at", "ended_at"}}
    item = accepted(mutate(client, token, "lesson", "section-only", {**data, "period_start": 3, "period_end": 4}))
    assert item["data"]["timezone"] is None
    assert item["data"]["started_at"] is None and item["data"]["ended_at"] is None
    assert item["data"]["period_start"] == 3 and item["data"]["period_end"] == 4


@pytest.mark.parametrize("changes", [
    {"timezone": None}, {"timezone": "GMT+08:00"}, {"timezone": "localtime"},
    {"started_at": "2026-12-17T08:00:00+08:00"}, {"started_at": "2026-12-17T00:00:00"},
    {"started_at": "2026-12-17T00:00:00-00:00"},
    {"ended_at": None}, {"ended_at": "2026-12-17T00:00:00Z"},
    {"ended_at": "2026-12-19T00:00:00Z"}, {"date": "2026-12-18"},
    {"period_start": 5, "period_end": 3}, {"period_start": 1}, {"week": True},
])
def test_timed_lessons_reject_implicit_or_invalid_times(personal_client, devices, changes):
    response = mutate(personal_client, devices["a"], "lesson", "invalid", {**LESSON, **changes})
    assert response.status_code == 422, response.text


@pytest.mark.parametrize("kind,data,key", [
    ("semester", SEMESTER, "cookie"), ("course", COURSE, "school_login"),
    ("lesson", LESSON, "session"), ("profile", {"names": ["小岚"]}, "password"),
    ("source_profile", {"profile_id": "me", "source_id": "source"}, "authorization"),
])
def test_unknown_school_authentication_fields_are_never_stored(personal_client, devices, kind, data, key):
    response = mutate(personal_client, devices["a"], kind, "invalid", {**data, key: "synthetic-secret"})
    assert response.status_code == 422
    assert personal_client.get(ROOT, headers=auth(devices["a"])).json()["items"] == []


@pytest.mark.parametrize("confirmed", [None, False, 1, "true"])
def test_confirmation_must_be_explicit_boolean_true(personal_client, devices, confirmed):
    value = operation("semester", "term", SEMESTER)
    value["confirmed"] = confirmed
    assert personal_client.post(ROOT + "/operations", json=value, headers=auth(devices["a"])).status_code == 422


def test_top_level_owner_and_unbounded_profile_payload_are_rejected(personal_client, devices):
    value = operation("profile", "me", {"names": ["小岚"]})
    value["user_id"] = "2"
    assert personal_client.post(ROOT + "/operations", json=value, headers=auth(devices["a"])).status_code == 422
    large = {"names": ["合" * 100] * 20, "class_names": ["合" * 100] * 30,
             "groups": ["合" * 100] * 50, "roles": ["合" * 100] * 30}
    assert mutate(personal_client, devices["a"], "profile", "me", large).status_code == 422


def test_racing_devices_use_one_cas_winner_and_one_durable_conflict(settings):
    init_personal_sync(settings.db_path)
    barrier = threading.Barrier(2)

    def write(name):
        db = connect(settings.db_path)
        try:
            barrier.wait()
            return apply_operation(db, LEGACY_USER_ID, PersonalOperation.model_validate(
                operation("profile", "me", {"names": [name]})))
        finally:
            db.close()

    with ThreadPoolExecutor(max_workers=2) as pool:
        results = list(pool.map(write, ["虚构设备A", "虚构设备B"]))
    assert sorted(status for status, _ in results) == [200, 409]
    db = connect(settings.db_path)
    try:
        assert current_revision(db, LEGACY_USER_ID) == 1
        assert db.execute("SELECT COUNT(*) FROM personal_changes").fetchone()[0] == 1
        assert db.execute("SELECT COUNT(*) FROM personal_operations").fetchone()[0] == 2
        assert not db.execute("PRAGMA foreign_key_check").fetchall()
    finally:
        db.close()


def test_racing_retries_share_the_same_receipt_and_revision(settings):
    init_personal_sync(settings.db_path)
    barrier = threading.Barrier(2)
    value = PersonalOperation.model_validate(operation("semester", "term", SEMESTER, operation_id="same-retry"))

    def write(_):
        db = connect(settings.db_path)
        try:
            barrier.wait()
            return apply_operation(db, LEGACY_USER_ID, value)
        finally:
            db.close()

    with ThreadPoolExecutor(max_workers=2) as pool:
        results = list(pool.map(write, range(2)))
    assert results[0] == results[1] and results[0][0] == 200
    db = connect(settings.db_path)
    try:
        assert current_revision(db, LEGACY_USER_ID) == 1
        assert db.execute("SELECT COUNT(*) FROM personal_operations").fetchone()[0] == 1
    finally:
        db.close()


def test_transaction_failure_rolls_back_state_change_and_idempotency_receipt(settings):
    init_personal_sync(settings.db_path)
    db = connect(settings.db_path)
    value = PersonalOperation.model_validate(operation("semester", "term", SEMESTER, operation_id="retry-after-crash"))
    try:
        db.execute("CREATE TEMP TRIGGER fail_personal_change BEFORE INSERT ON personal_changes "
                   "BEGIN SELECT RAISE(ABORT,'synthetic crash'); END")
        with pytest.raises(sqlite3.IntegrityError, match="synthetic crash"):
            apply_operation(db, LEGACY_USER_ID, value)
        assert current_revision(db, LEGACY_USER_ID) == 0
        assert db.execute("SELECT COUNT(*) FROM personal_objects").fetchone()[0] == 0
        assert db.execute("SELECT COUNT(*) FROM personal_operations").fetchone()[0] == 0
        db.execute("DROP TRIGGER fail_personal_change")
        assert apply_operation(db, LEGACY_USER_ID, value)[0] == 200
    finally:
        db.close()
    init_personal_sync(settings.db_path)
    init_personal_sync(settings.db_path)
    reopened = connect(settings.db_path)
    try:
        assert apply_operation(reopened, LEGACY_USER_ID, value)[0] == 200
        assert current_revision(reopened, LEGACY_USER_ID) == 1
        assert reopened.execute("SELECT COUNT(*) FROM personal_changes").fetchone()[0] == 1
    finally:
        reopened.close()
