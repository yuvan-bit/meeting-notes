from __future__ import annotations

import hashlib
import json
from uuid import uuid4

import pytest
from fastapi import FastAPI
from fastapi.testclient import TestClient

from server.db import connect
from server.pairing import create_device
from server.personal_sync import init_personal_sync
from server.routers.personal_sync import router
from server.utils import iso

from .conftest import auth


ROOT = "/api/v1/personal-sync"
SEMESTER = {"title": "合成学期", "monday": "2026-12-14", "weeks": 16, "timezone": "Asia/Shanghai"}
PERIODS = [{"start": "08:10", "end": "08:55"}, {"start": "09:05", "end": "09:50"}]


@pytest.fixture
def periods_client(settings):
    init_personal_sync(settings.db_path)
    db = connect(settings.db_path)
    try:
        with db:
            db.execute("INSERT INTO users(id,display_name,created_at) VALUES (?,?,?)",
                       ("2", "合成账号B", iso()))
        _, first = create_device(db, "合成手机A", "phone")
        _, second = create_device(db, "合成手机B", "phone", user_id="2")
    finally:
        db.close()
    app = FastAPI()
    app.state.settings = settings
    app.include_router(router, prefix="/api/v1")
    with TestClient(app) as client:
        yield client, auth(first), auth(second)


def operation(data=None, *, kind="semester", object_id="term", base=0, action="upsert", operation_id=None):
    value = {"operation_id": operation_id or uuid4().hex, "object_id": object_id, "kind": kind,
             "action": action, "base_revision": base}
    if action != "delete":
        value.update(confirmed=True, data=data)
    return value


def accepted(client, headers, data=None, **kwargs):
    response = client.post(ROOT + "/operations", json=operation(data, **kwargs), headers=headers)
    assert response.status_code == 200, response.text
    return response.json()["item"]


def test_omitted_periods_keep_legacy_payload_and_durable_retry_hash(periods_client, settings):
    client, headers, _ = periods_client
    response = client.post(ROOT + "/operations", json=operation(SEMESTER), headers=headers)
    assert response.status_code == 200, response.text
    snapshot = response.json()
    assert snapshot["item"]["data"] == SEMESTER

    # A receipt written before periods existed used this exact normalized request.
    legacy = operation(SEMESTER, operation_id="legacy-retry")
    request_hash = hashlib.sha256(json.dumps(legacy, ensure_ascii=False, sort_keys=True,
                                            separators=(",", ":")).encode("utf-8")).hexdigest()
    db = connect(settings.db_path)
    try:
        with db:
            db.execute("INSERT INTO personal_operations(user_id,operation_id,request_hash,status,response_json,created_at) "
                       "VALUES ('legacy-owner',?,?,?,?,?)",
                       ("legacy-retry", request_hash, 200, json.dumps(snapshot), iso()))
    finally:
        db.close()
    retry = client.post(ROOT + "/operations", json=legacy, headers=headers)
    assert retry.status_code == 200, retry.text
    assert retry.json() == snapshot
    assert client.get(ROOT, headers=headers).json()["checkpoint_revision"] == 1


@pytest.mark.parametrize("periods", [
    [],
    [{"start": "08:00", "end": "08:45"}, {"start": "08:45", "end": "09:30"}],
    [{"start": f"00:{index * 2:02d}", "end": f"00:{index * 2 + 1:02d}"} for index in range(30)],
])
def test_empty_adjacent_and_thirty_period_schedules_are_accepted(periods_client, periods):
    client, headers, _ = periods_client
    item = accepted(client, headers, {**SEMESTER, "periods": periods})
    assert item["data"]["periods"] == periods


def test_periods_persist_in_owned_objects_and_incremental_snapshots(periods_client, settings):
    client, headers, foreign_headers = periods_client
    item = accepted(client, headers, {**SEMESTER, "periods": PERIODS})
    init_personal_sync(settings.db_path)
    assert client.get(ROOT + "/objects/semester/term", headers=headers).json() == item
    page = client.get(ROOT, headers=headers).json()
    assert page["items"] == [item] and page["checkpoint_revision"] == item["revision"]
    assert client.get(ROOT + "/objects/semester/term", headers=foreign_headers).status_code == 404
    assert client.get(ROOT, headers=foreign_headers).json()["items"] == []


@pytest.mark.parametrize("periods", [
    None,
    "08:10-08:55",
    [None],
    [{"start": "8:10", "end": "08:55"}],
    [{"start": "08:60", "end": "09:55"}],
    [{"start": "23:10", "end": "24:00"}],
    [{"start": "０８:１０", "end": "08:55"}],
    [{"start": "08:10:00", "end": "08:55"}],
    [{"start": "08:10Z", "end": "08:55"}],
    [{"start": 810, "end": "08:55"}],
    [{"start": "08:10"}],
    [{"start": "08:10", "end": "08:10"}],
    [{"start": "08:55", "end": "08:10"}],
    [{"start": "08:10", "end": "08:55", "cookie": "synthetic-forbidden-value"}],
    [{"start": "08:10", "end": "09:00"}, {"start": "08:59", "end": "09:45"}],
    [{"start": "09:05", "end": "09:50"}, {"start": "08:10", "end": "08:55"}],
    PERIODS * 16,
])
def test_invalid_or_unconfirmed_period_structure_cannot_advance_sync(periods_client, periods):
    client, headers, _ = periods_client
    response = client.post(ROOT + "/operations", json=operation({**SEMESTER, "periods": periods}), headers=headers)
    assert response.status_code == 422, response.text
    page = client.get(ROOT, headers=headers).json()
    assert page["items"] == [] and page["checkpoint_revision"] == 0


def test_thirty_one_valid_periods_are_rejected_by_count(periods_client):
    client, headers, _ = periods_client
    periods = [{"start": f"{index // 60:02d}:{index % 60:02d}",
                "end": f"{(index + 1) // 60:02d}:{(index + 1) % 60:02d}"} for index in range(31)]
    response = client.post(ROOT + "/operations", json=operation({**SEMESTER, "periods": periods}), headers=headers)
    assert response.status_code == 422, response.text
    assert client.get(ROOT, headers=headers).json()["checkpoint_revision"] == 0


def test_schedule_changes_do_not_invent_or_overwrite_lesson_times(periods_client):
    client, headers, _ = periods_client
    term = accepted(client, headers, {**SEMESTER, "periods": PERIODS})
    accepted(client, headers, {"semester_id": "term", "title": "合成课程"}, kind="course", object_id="course")
    section_data = {"semester_id": "term", "course_id": "course", "date": "2026-12-17",
                    "week": 1, "period_start": 1, "period_end": 2}
    section = accepted(client, headers, section_data, kind="lesson", object_id="section")
    assert section["data"]["started_at"] is None and section["data"]["ended_at"] is None
    timed_data = {**section_data, "timezone": "Asia/Shanghai",
                  "started_at": "2026-12-17T02:00:00Z", "ended_at": "2026-12-17T03:00:00Z"}
    timed = accepted(client, headers, timed_data, kind="lesson", object_id="timed")
    changed = accepted(client, headers, {**SEMESTER, "periods": [
        {"start": "10:10", "end": "10:55"}, {"start": "11:05", "end": "11:50"},
    ]}, base=term["revision"])
    assert client.get(ROOT + "/objects/lesson/section", headers=headers).json() == section
    assert client.get(ROOT + "/objects/lesson/timed", headers=headers).json() == timed
    page = client.get(ROOT, params={"since": timed["revision"]}, headers=headers).json()
    assert page["items"] == [changed]
    accepted(client, headers, {**SEMESTER, "periods": []}, base=changed["revision"])
    assert client.get(ROOT + "/objects/lesson/timed", headers=headers).json() == timed


def test_restore_requires_the_confirmed_schedule_again(periods_client):
    client, headers, _ = periods_client
    term = accepted(client, headers, {**SEMESTER, "periods": PERIODS})
    deleted = accepted(client, headers, base=term["revision"], action="delete")
    assert deleted["data"] is None and deleted["deleted_at"] is not None
    restored = accepted(client, headers, {**SEMESTER, "periods": PERIODS},
                        base=deleted["revision"], action="restore")
    assert restored["data"]["periods"] == PERIODS and restored["deleted_at"] is None
