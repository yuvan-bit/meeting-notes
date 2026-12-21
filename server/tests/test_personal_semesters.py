from __future__ import annotations

import asyncio
import base64
import hashlib
import json
import sqlite3
import threading
from concurrent.futures import ThreadPoolExecutor
from uuid import uuid4

import pytest
from fastapi import HTTPException
from starlette.requests import Request

from server.db import LEGACY_USER_ID, connect
from server.pairing import create_device
from server.personal_semesters import (
    MAX_REQUEST_BYTES, SemesterPublication, get_publication, init_personal_semesters, publish_semester,
)
from server.personal_sync import PersonalOperation, apply_operation, get_object, init_personal_sync
from server.routers.personal_semesters import _read_publication
from server.utils import iso

from .conftest import auth

ROOT = "/api/v1/personal-semesters"


def publication(term="term", *, expected=0, operation_id=None, title="合成学期"):
    return {
        "operation_id": operation_id or uuid4().hex, "expected_revision": expected, "confirmed": True,
        "semester": {"title": title, "monday": "2026-12-14", "weeks": 16, "timezone": "Asia/Shanghai"},
        "courses": [{"object_id": "course", "data": {"semester_id": term, "title": "合成课程"}}],
        "lessons": [{"object_id": "lesson", "data": {"semester_id": term, "course_id": "course",
            "date": "2026-12-17", "week": 1, "period_start": 1, "period_end": 2}}],
    }


@pytest.fixture
def devices(settings):
    db = connect(settings.db_path)
    try:
        with db:
            db.execute("INSERT INTO users(id,display_name,created_at) VALUES (?,?,?)",
                       ("2", "合成账号B", iso()))
        _, phone_a = create_device(db, "合成手机A", "phone")
        _, pc_a = create_device(db, "合成电脑A", "pc")
        _, phone_b = create_device(db, "合成手机B", "phone", user_id="2")
        return {"a": phone_a, "pc": pc_a, "b": phone_b}
    finally:
        db.close()


def send(client, token, payload=None, term="term"):
    return client.post(f"{ROOT}/{term}/publications", json=payload or publication(term), headers=auth(token))


def accepted(response):
    assert response.status_code == 200, response.text
    assert response.json()["applied"] is True
    return response.json()["snapshot"]


def test_complete_snapshot_manifest_history_and_content_etag(client, devices):
    payload = publication(title="  合成学期  ")
    response = send(client, devices["a"], payload)
    first = accepted(response)
    assert first["namespace"] == "semester-publications" and first["personal_sync_linked"] is False
    assert first["revision"] == 1 and first["semester_id"] == "term"
    assert first["semester"]["title"] == "合成学期"  # ConfirmedData intentionally normalizes whitespace.
    assert first["courses"][0]["data"]["teacher"] == ""
    assert first["manifest"] == {"revision_scope": "publication", "course_count": 1, "lesson_count": 1,
        "members": [{"kind": kind, "object_id": key, "revision": 1}
                    for kind, key in [("semester", "term"), ("course", "course"), ("lesson", "lesson")]]}
    value = {key: val for key, val in first.items() if key != "etag"}
    expected = hashlib.sha256(json.dumps(value, ensure_ascii=False, sort_keys=True,
                                       separators=(",", ":")).encode()).hexdigest()
    assert first["etag"] == expected and response.headers["etag"] == f'"{expected}"'
    latest = client.get(ROOT + "/term", headers=auth(devices["a"]))
    assert latest.json() == first and latest.headers["etag"] == response.headers["etag"]
    second_payload = publication(expected=1, title="新发布")
    second_payload["courses"] = []
    second_payload["lessons"] = []
    second = accepted(send(client, devices["a"], second_payload))
    assert second["revision"] == 2 and second["manifest"]["members"] == [
        {"kind": "semester", "object_id": "term", "revision": 2}]
    assert client.get(ROOT + "/term/publications/1", headers=auth(devices["a"])).json() == first
    assert client.get(ROOT + "/term", headers=auth(devices["a"])).json() == second


def test_owner_scoped_ids_operations_headers_and_device_auth(client, devices):
    payload = publication(operation_id="same-operation")
    a = accepted(send(client, devices["a"], payload))
    assert client.get(ROOT + "/term", headers=auth(devices["b"])).status_code == 404
    assert client.get(ROOT + "/term/publications/1", headers=auth(devices["b"])).status_code == 404
    assert client.get(ROOT, headers=auth(devices["b"])).json() == {"items": [], "next_cursor": None, "complete": True}
    b = accepted(send(client, devices["b"], {**payload, "semester": {**payload["semester"], "title": "账号B"}}))
    assert b["revision"] == 1 and b["semester"]["title"] == "账号B"
    assert client.get(ROOT + "/term", headers=auth(devices["pc"])).json() == a
    assert client.get(ROOT).status_code == 401
    assert send(client, "not-a-device-token").status_code == 401


def test_success_and_conflict_receipts_are_durable_snapshots(client, devices, settings):
    token = devices["a"]
    initial = publication(operation_id="create-once")
    first = send(client, token, initial)
    assert first.status_code == 200
    stale = publication(operation_id="stale-once", title="迟到修改")
    conflict = send(client, token, stale)
    assert conflict.status_code == 409
    assert conflict.json()["error"] == "revision_conflict"
    assert conflict.json()["server_revision"] == 1 and conflict.json()["current"]["revision"] == 1
    accepted(send(client, token, publication(expected=1, title="更新后的学期")))
    assert send(client, token, initial).json() == first.json()
    assert send(client, token, stale).json() == conflict.json()
    reused = send(client, token, {**stale, "expected_revision": 2})
    assert reused.status_code == 409 and reused.json()["error"] == "operation_id_reused"
    # IDs are owner-wide and the path participates in the full normalized request hash.
    reused_path = send(client, token, publication("other", operation_id="create-once"), term="other")
    assert reused_path.status_code == 409 and reused_path.json()["error"] == "operation_id_reused"
    db = connect(settings.db_path)
    try:
        assert db.execute("SELECT COUNT(*) FROM personal_semester_publications").fetchone()[0] == 2
        assert db.execute("SELECT COUNT(*) FROM personal_semester_operations").fetchone()[0] == 3
    finally:
        db.close()


@pytest.mark.parametrize("same_operation", [False, True])
def test_concurrent_cas_and_same_operation_replays_have_one_publication(settings, same_operation):
    init_personal_semesters(settings.db_path)
    barrier = threading.Barrier(2)
    shared = publication(operation_id="concurrent-operation")

    def attempt(index):
        db = connect(settings.db_path)
        try:
            payload = shared if same_operation else publication(title=f"竞态{index}")
            barrier.wait(timeout=5)
            return publish_semester(db, LEGACY_USER_ID, "term", SemesterPublication.model_validate(payload))
        finally:
            db.close()

    with ThreadPoolExecutor(max_workers=2) as pool:
        results = list(pool.map(attempt, range(2)))
    assert sorted(status for status, _ in results) == ([200, 200] if same_operation else [200, 409])
    if same_operation:
        assert results[0][1] == results[1][1]
    db = connect(settings.db_path)
    try:
        assert db.execute("SELECT COUNT(*) FROM personal_semester_publications").fetchone()[0] == 1
        assert db.execute("SELECT COUNT(*) FROM personal_semester_operations").fetchone()[0] == (1 if same_operation else 2)
    finally:
        db.close()


def test_receipt_insert_failure_rolls_back_snapshot_and_can_retry(settings):
    init_personal_semesters(settings.db_path)
    db = connect(settings.db_path)
    payload = SemesterPublication.model_validate(publication(operation_id="rollback-operation"))
    try:
        db.execute("CREATE TRIGGER reject_publication_receipt BEFORE INSERT ON personal_semester_operations "
                   "BEGIN SELECT RAISE(ABORT,'synthetic receipt failure'); END")
        db.commit()
        with pytest.raises(sqlite3.IntegrityError):
            publish_semester(db, LEGACY_USER_ID, "term", payload)
        assert not db.in_transaction
        assert db.execute("SELECT COUNT(*) FROM personal_semester_publications").fetchone()[0] == 0
        assert db.execute("SELECT COUNT(*) FROM personal_semester_operations").fetchone()[0] == 0
        db.execute("DROP TRIGGER reject_publication_receipt")
        db.commit()
        status, body = publish_semester(db, LEGACY_USER_ID, "term", payload)
        assert status == 200 and body["snapshot"]["revision"] == 1
    finally:
        db.close()


def test_reader_sees_only_previous_complete_snapshot_until_writer_commits(settings):
    init_personal_semesters(settings.db_path)
    seed = connect(settings.db_path)
    try:
        old = publish_semester(seed, LEGACY_USER_ID, "term", SemesterPublication.model_validate(publication()))[1]["snapshot"]
    finally:
        seed.close()
    entered, release = threading.Event(), threading.Event()

    def writer():
        db = connect(settings.db_path)
        def block_commit():
            entered.set()
            if not release.wait(5):
                raise RuntimeError("synthetic timeout")
            return 1
        try:
            db.create_function("block_publication_commit", 0, block_commit)
            db.execute("CREATE TEMP TRIGGER wait_before_receipt BEFORE INSERT ON personal_semester_operations "
                       "BEGIN SELECT block_publication_commit(); END")
            return publish_semester(db, LEGACY_USER_ID, "term",
                                    SemesterPublication.model_validate(publication(expected=1, title="完整新学期")))
        finally:
            db.close()

    with ThreadPoolExecutor(max_workers=1) as pool:
        future = pool.submit(writer)
        try:
            assert entered.wait(5)
            reader = connect(settings.db_path)
            try:
                assert get_publication(reader, LEGACY_USER_ID, "term") == old
            finally:
                reader.close()
        finally:
            release.set()
        assert future.result(timeout=5)[0] == 200


def test_fixed_boundary_headers_include_each_term_once_despite_new_and_updated_terms(client, devices):
    token = devices["a"]
    for key in ("a", "b", "c"):
        accepted(send(client, token, publication(key, title=key), term=key))
    first = client.get(ROOT, params={"limit": 1}, headers=auth(token)).json()
    assert first["complete"] is False and first["items"][0]["semester_id"] == "a"
    cursor = first["next_cursor"]
    # Updates to both an already-seen and not-yet-seen term, and a new term, are outside the round.
    accepted(send(client, token, publication("a", expected=1, title="a2"), term="a"))
    accepted(send(client, token, publication("b", expected=1, title="b2"), term="b"))
    accepted(send(client, token, publication("d", title="d"), term="d"))
    items = first["items"]
    while cursor:
        response = client.get(ROOT, params={"limit": 1, "cursor": cursor}, headers=auth(token))
        assert response.status_code == 200, response.text
        page = response.json()
        assert page["complete"] == (page["next_cursor"] is None)
        items += page["items"]
        cursor = page["next_cursor"]
    assert [(item["semester_id"], item["revision"]) for item in items] == [("a", 1), ("b", 1), ("c", 1)]
    fresh = client.get(ROOT, headers=auth(token)).json()
    assert {(item["semester_id"], item["revision"]) for item in fresh["items"]} == {
        ("a", 2), ("b", 2), ("c", 1), ("d", 1)}
    assert all(set(item) == {"semester_id", "revision", "title", "updated_at", "course_count", "lesson_count"}
               for item in fresh["items"])
    assert client.get(ROOT, params={"cursor": first["next_cursor"]}, headers=auth(devices["b"])).status_code == 400
    for invalid in ("%%%", base64.urlsafe_b64encode(b'{}').decode()):
        response = client.get(ROOT, params={"cursor": invalid}, headers=auth(token))
        assert response.status_code == 400 and invalid not in response.text


def test_publication_namespace_never_dual_writes_or_tracks_personal_objects(client, devices, settings):
    db = connect(settings.db_path)
    try:
        init_personal_sync(settings.db_path)
        original = {"title": "旧对象", "monday": "2026-12-14", "weeks": 16, "timezone": "Asia/Shanghai"}
        def op(data, base=0):
            return PersonalOperation(operation_id=uuid4().hex, kind="semester", object_id="term",
                                     confirmed=True, base_revision=base, data=data)
        assert apply_operation(db, LEGACY_USER_ID, op(original))[0] == 200
        published = accepted(send(client, devices["a"]))
        assert get_object(db, LEGACY_USER_ID, "semester", "term")["data"]["title"] == "旧对象"
        assert db.execute("SELECT COUNT(*) FROM personal_objects WHERE kind='course'").fetchone()[0] == 0
        assert apply_operation(db, LEGACY_USER_ID, op({**original, "title": "独立修改"}, 1))[0] == 200
        assert client.get(ROOT + "/term", headers=auth(devices["a"])).json() == published
        assert published["personal_sync_linked"] is False
    finally:
        db.close()


@pytest.mark.parametrize("problem", ["unconfirmed", "unknown-field", "duplicate-course",
    "duplicate-lesson", "missing-course", "foreign-semester", "wrong-week", "5001-courses", "5001-lessons"])
def test_invalid_graphs_return_safe_422_without_writing_anything(client, devices, settings, problem):
    value = publication(title="PRIVATE_MARKER")
    if problem == "unconfirmed":
        value["confirmed"] = False
    elif problem == "unknown-field":
        value["school_cookie"] = "PRIVATE_MARKER"
    elif problem == "duplicate-course":
        value["courses"] *= 2
    elif problem == "duplicate-lesson":
        value["lessons"] *= 2
    elif problem == "missing-course":
        value["lessons"][0]["data"]["course_id"] = "PRIVATE_MARKER"
    elif problem == "foreign-semester":
        value["courses"][0]["data"]["semester_id"] = "PRIVATE_MARKER"
    elif problem == "wrong-week":
        value["lessons"][0]["data"]["week"] = 2
    else:
        key = "courses" if problem == "5001-courses" else "lessons"
        value[key] = [{**value[key][0], "object_id": f"item-{index}"} for index in range(5001)]
    response = send(client, devices["a"], value)
    assert response.status_code == 422, response.text
    assert "PRIVATE_MARKER" not in response.text and set(response.json()) == {"detail"}
    db = connect(settings.db_path)
    try:
        assert db.execute("SELECT COUNT(*) FROM personal_semester_publications").fetchone()[0] == 0
        assert db.execute("SELECT COUNT(*) FROM personal_semester_operations").fetchone()[0] == 0
    finally:
        db.close()


@pytest.mark.parametrize("key", ["courses", "lessons"])
def test_inclusive_5000_member_limit_and_response_size(client, devices, key):
    value = publication()
    value[key] = [{**value[key][0], "object_id": f"item-{index}"} for index in range(5000)]
    if key == "courses":
        value["lessons"][0]["data"]["course_id"] = "item-0"
    response = send(client, devices["a"], value)
    snapshot = accepted(response)
    assert len(snapshot[key]) == 5000
    assert len(response.content) < 4 * 1024 * 1024
    assert snapshot["manifest"]["course_count"] == len(value["courses"])
    assert snapshot["manifest"]["lesson_count"] == len(value["lessons"])


def test_raw_body_limit_checks_declared_and_actual_bytes_before_json_parse(client, devices):
    payload = json.dumps(publication(), separators=(",", ":")).encode()
    exact = payload + b" " * (MAX_REQUEST_BYTES - len(payload))
    assert client.post(ROOT + "/term/publications", content=exact, headers=auth(devices["a"])).status_code == 200
    oversized = exact + b" "
    # A false low Content-Length cannot bypass actual streamed byte accounting.
    response = client.post(ROOT + "/term/publications", content=oversized,
                           headers={**auth(devices["a"]), "Content-Length": "1"})
    assert response.status_code == 413
    response = client.post(ROOT + "/term/publications", content=b"{}",
                           headers={**auth(devices["a"]), "Content-Length": str(MAX_REQUEST_BYTES + 1)})
    assert response.status_code == 413


def test_chunked_body_without_content_length_is_capped_before_parse(monkeypatch):
    chunks = iter([
        {"type": "http.request", "body": b"x" * MAX_REQUEST_BYTES, "more_body": True},
        {"type": "http.request", "body": b"x", "more_body": False},
    ])
    async def receive():
        return next(chunks)
    request = Request({"type": "http", "method": "POST", "path": "/", "headers": []}, receive)
    def forbidden_parse(*args, **kwargs):
        pytest.fail("oversized body reached JSON parse")
    monkeypatch.setattr("server.routers.personal_semesters.json.loads", forbidden_parse)
    with pytest.raises(HTTPException) as error:
        asyncio.run(_read_publication(request, "term"))
    assert error.value.status_code == 413


def test_normalized_size_limit_can_reject_a_smaller_raw_request(client, devices):
    value = publication()
    value["courses"] = [{"object_id": f"course-{index:04d}",
        "data": {"semester_id": "term", "title": "c" * 150}} for index in range(5000)]
    value["lessons"] = [{"object_id": f"lesson-{index:04d}",
        "data": {"semester_id": "term", "course_id": "course-0000", "date": "2026-12-17",
                 "week": 1, "period_start": 1, "period_end": 2}} for index in range(5000)]
    raw = json.dumps(value, separators=(",", ":")).encode()
    assert len(raw) < MAX_REQUEST_BYTES
    response = client.post(ROOT + "/term/publications", content=raw, headers=auth(devices["a"]))
    assert response.status_code == 422, f"unexpected status {response.status_code}"
    assert set(response.json()) == {"detail"}


def test_200_unicode_codepoint_title_round_trips_publish_list_and_read(client, devices):
    title = "📚" * 200
    snapshot = accepted(send(client, devices["a"], publication(title=title)))
    assert snapshot["semester"]["title"] == title
    assert client.get(ROOT, headers=auth(devices["a"])).json()["items"][0]["title"] == title
    assert client.get(ROOT + "/term", headers=auth(devices["a"])).json() == snapshot


@pytest.mark.parametrize("path,params", [
    ("/PRIVATE_MARKER!/publications", None),
    ("/term/publications/PRIVATE_MARKER", None),
    ("", {"cursor": "PRIVATE_MARKER" * 100}),
    ("", {"limit": "PRIVATE_MARKER"}),
])
def test_path_and_query_validation_errors_do_not_echo_inputs(client, devices, path, params):
    if path.endswith("/publications"):
        response = client.post(ROOT + path, json=publication(), headers=auth(devices["a"]))
    else:
        response = client.get(ROOT + path, params=params, headers=auth(devices["a"]))
    assert response.status_code == 422
    assert "PRIVATE_MARKER" not in response.text and set(response.json()) == {"detail"}
