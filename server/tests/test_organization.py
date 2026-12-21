from __future__ import annotations

from datetime import date, timedelta
from pathlib import Path
import sqlite3
from uuid import uuid4

import pytest

from server.db import connect
from server.organization import content_evidence, init_organization, refresh_recording_classification, reclassify_once
from server.storage import note_file_path
from server.utils import iso

from .conftest import auth, create_recording
from .test_accounts import pair_user, register_user
from .test_personal_semesters import publication
from .test_recording_clock import signed_timeline

ROOT = "/api/v1"
CLASSROOM = "同学们，本节课继续学习合成课程的基本定理。下课前完成练习。"


@pytest.fixture
def owners(client, settings):
    a = register_user(client, settings, "organization-a")
    b = register_user(client, settings, "organization-b")
    return pair_user(client, a), pair_user(client, b)


def publish(client, phone, *, lessons=None, periods=True, zone="Asia/Shanghai", day="2026-12-17", expected=0):
    payload = publication(expected=expected)
    payload["semester"]["timezone"] = zone
    target = date.fromisoformat(day)
    payload["semester"]["monday"] = (target - timedelta(days=target.weekday())).isoformat()
    if periods:
        payload["semester"]["periods"] = [
            {"start": "10:00", "end": "10:45"},
            {"start": "10:50", "end": "11:35"},
        ]
    payload["lessons"][0]["data"].update(date=day, period_end=1)
    if lessons is not None:
        payload["lessons"] = lessons
    response = client.post(ROOT + "/personal-semesters/term/publications", json=payload, headers=auth(phone["token"]))
    assert response.status_code == 200, response.text
    return response.json()


def lesson(id="lesson", *, start=None, end=None, day="2026-12-17", course="course", zone="Asia/Shanghai", period=1):
    data = {"semester_id": "term", "course_id": course, "date": day, "week": 1,
            "period_start": period, "period_end": period}
    if start:
        data.update(started_at=start, ended_at=end, timezone=zone)
    return {"object_id": id, "data": data}


def recording(client, settings, phone, *, intervals=((60_000, 10*60_000),), server_time="2026-12-17T02:00:00Z", mutate=None):
    timeline = signed_timeline(settings, owner=phone["user_id"], device=phone["device_id"],
                               intervals=intervals, server_time=server_time)
    if mutate:
        mutate(timeline)
    created = create_recording(client, phone["token"], b"1234", client_upload_id=uuid4().hex,
                               recording_timeline=timeline, content_type="auto")
    return created["recording_id"]


def classify(settings, phone, recording_id, text=CLASSROOM):
    db = connect(settings.db_path)
    try:
        with db:
            db.execute("BEGIN IMMEDIATE")
            return refresh_recording_classification(db, settings, recording_id, phone["user_id"], text)
    finally:
        db.close()


@pytest.mark.parametrize("text,expected", [
    ("本次会议讨论下月预算。", "meeting"),
    ("本节课学习电路分析。", "course"),
    ("这不是本次会议，也不是这节课。", "unclassified"),
    ("文献写道：“本次会议讨论预算”。下面分析这句话。", "unclassified"),
    ("例如本次会议讨论预算，假设这节课安排测验。", "unclassified"),
    ("今天学习会议议程的格式，本节课进行例题练习。", "course"),
    ("本次会议核对预算。本节课学习电路。", "meeting"),
    ("请稍后处理录音。", "unclassified"),
])
def test_content_evidence_requires_actual_context_not_negation_or_quotation(text, expected):
    assert content_evidence(text)[0] == expected


def test_unique_course_uses_actual_corrected_time_and_revision_namespace(client, settings, owners):
    phone, _ = owners
    publish(client, phone)
    item = recording(client, settings, phone)
    result = classify(settings, phone, item)
    assert result["kind"] == "course"
    assert result["evidence"]["reason"] == "unique_lesson_and_classroom_content"
    assert result["courses"][0]["namespace"] == "semester-publications"
    assert result["courses"][0]["semester_revision"] == 1
    assert classify(settings, phone, item) == result
    # The synthetic proof corrects a device clock five minutes fast and remains
    # valid for delayed uploads; classification never reads received/upload time.
    db = connect(settings.db_path)
    with db:
        db.execute("UPDATE recordings SET created_at='2026-12-19T12:00:00Z' WHERE id=?", (item,))
    db.close()
    assert classify(settings, phone, item) == result
    meeting = classify(settings, phone, item, "本次会议核对项目预算。")
    assert meeting["kind"] == "meeting" and meeting["courses"] == []
    unknown = classify(settings, phone, item, "今天讨论一个数学公式。")
    assert unknown["kind"] == "unclassified"


def test_missing_conflicting_or_partial_lessons_never_auto_classify(client, settings, owners):
    phone, _ = owners
    item = recording(client, settings, phone)
    assert classify(settings, phone, item)["kind"] == "unclassified"
    publish(client, phone, lessons=[lesson(), lesson("collision")])
    assert classify(settings, phone, item)["evidence"]["candidate_count"] == 2
    publish(client, phone, lessons=[lesson()], expected=1)
    across = recording(client, settings, phone, intervals=((60_000, 100*60_000),))
    assert classify(settings, phone, across)["kind"] == "unclassified"
    assert classify(settings, phone, across)["evidence"]["reason"] == "partial_coverage_or_content_conflict"


def test_pause_is_not_continuous_classroom_coverage(client, settings, owners):
    phone, _ = owners
    # The only lesson is entirely within the pause, never within recorded audio.
    publish(client, phone, lessons=[lesson(start="2026-12-17T02:15:00Z", end="2026-12-17T02:30:00Z")])
    item = recording(client, settings, phone, intervals=((60_000,10*60_000),(35*60_000,45*60_000)))
    result = classify(settings, phone, item)
    assert result["kind"] == "unclassified" and result["evidence"]["candidate_count"] == 0


def test_unverified_clock_and_interruption_never_become_automatic_course(client, settings, owners):
    phone, _ = owners
    publish(client, phone)
    changed = recording(client, settings, phone, mutate=lambda t:t.update(clock_status="device_clock_changed"))
    assert classify(settings, phone, changed)["kind"] == "unclassified"
    interrupted = recording(client, settings, phone, mutate=lambda t:t.update(interrupted=True))
    assert classify(settings, phone, interrupted)["kind"] == "unclassified"


def test_explicit_lesson_timezone_and_latest_snapshot_win(client, settings, owners):
    phone, _ = owners
    local = lesson(zone="America/New_York")
    local["data"]["timezone"] = "America/New_York"
    publish(client, phone, lessons=[local])
    # The school table says 10:00. The lesson's explicit zone means 15:00 UTC,
    # although its enclosing semester uses Shanghai. No device locale guessing.
    item = recording(client, settings, phone, server_time="2026-12-17T15:00:00Z")
    first = classify(settings, phone, item)
    assert first["kind"] == "course"
    assert first["courses"][0]["timezone"] == "America/New_York"
    publish(client, phone, lessons=[lesson(start="2026-12-17T02:00:00Z",end="2026-12-17T02:45:00Z")], expected=1)
    assert classify(settings, phone, item)["kind"] == "unclassified"


def test_course_name_conflict_prevents_timetable_guess(client, settings, owners):
    phone, _ = owners
    payload = publication()
    payload["courses"].append({"object_id":"other-course","data":{"semester_id":"term","title":"线性代数"}})
    payload["lessons"] = [lesson(start="2026-12-17T02:00:00Z",end="2026-12-17T02:45:00Z"),
                          lesson("other",course="other-course",start="2026-12-17T06:00:00Z",end="2026-12-17T06:45:00Z")]
    response=client.post(ROOT+"/personal-semesters/term/publications",json=payload,headers=auth(phone["token"]))
    assert response.status_code == 200,response.text
    item=recording(client,settings,phone)
    result=classify(settings,phone,item,"本节课学习线性代数的特征值。")
    assert result["kind"] == "unclassified"
    assert result["evidence"]["reason"] == "partial_coverage_or_content_conflict"


def test_local_day_unknown_lesson_blocks_cross_midnight_utc_guess(client, settings, owners):
    phone, _ = owners
    publish(client, phone, periods=False, lessons=[
        lesson(start="2026-12-16T16:00:00Z", end="2026-12-16T17:00:00Z"),
        lesson("unknown", period=2),
    ])
    item = recording(client, settings, phone, server_time="2026-12-16T16:00:00Z")
    assert classify(settings, phone, item)["kind"] == "unclassified"


@pytest.mark.parametrize("day,server_time,clock", [
    ("2026-11-01", "2026-11-01T05:00:00Z", "01:00"),
    ("2026-03-08", "2026-03-08T07:00:00Z", "02:00"),
])
def test_dst_ambiguous_or_missing_wall_time_is_unclassified(client, settings, owners, day, server_time, clock):
    phone, _ = owners
    payload = publication()
    target = date.fromisoformat(day)
    payload["semester"].update(timezone="America/New_York", monday=(target-timedelta(days=target.weekday())).isoformat(),
                               periods=[{"start":clock,"end":clock[:3]+"45"}])
    payload["lessons"] = [lesson(day=day)]
    response=client.post(ROOT+"/personal-semesters/term/publications",json=payload,headers=auth(phone["token"]))
    assert response.status_code == 200, response.text
    item=recording(client, settings, phone, server_time=server_time)
    assert classify(settings, phone, item)["kind"] == "unclassified"


def test_manual_override_is_owner_scoped_cas_locked_and_unlockable(client, settings, owners):
    phone, other = owners
    publish(client, phone)
    item = recording(client, settings, phone)
    path = ROOT + f"/recordings/{item}/classification"
    initial = client.get(path,headers=auth(phone["token"])).json()
    assert initial["revision"] == 0
    payload={"expected_revision":0,"kind":"course","courses":[{"semester_id":"term","lesson_id":"lesson"}]}
    assert client.put(path,json=payload,headers=auth(other["token"])).status_code == 404
    saved=client.put(path,json=payload,headers=auth(phone["token"]))
    assert saved.status_code == 200, saved.text
    locked=saved.json()
    publish(client,phone,lessons=[],expected=1)
    assert locked["locked"] and classify(settings,phone,item,"本次会议核对预算") == locked
    assert client.put(path,json=payload,headers=auth(phone["token"])).status_code == 409
    invalid={"expected_revision":locked["revision"],"kind":"meeting","locked":False}
    assert client.put(path,json=invalid,headers=auth(phone["token"])).status_code == 422
    invalid["kind"]="unclassified"
    unlocked=client.put(path,json=invalid,headers=auth(phone["token"]))
    assert unlocked.status_code == 200 and not unlocked.json()["locked"]
    assert classify(settings,phone,item,"本次会议核对预算")["kind"] == "meeting"
    assert client.get(ROOT+"/organization/lessons",headers=auth(other["token"])).json()["items"] == []


def test_archives_cas_references_and_deletion_preserve_originals(client, settings, owners):
    phone, other = owners
    item=recording(client,settings,phone)
    db=connect(settings.db_path)
    with db:
        db.execute("INSERT INTO jobs(id,user_id,recording_id,created_at) VALUES ('organization-job',?,?,?)",(phone["user_id"],item,iso()))
        db.execute("INSERT INTO notes(id,user_id,job_id,content_type,topic,dir_rel,files_json,created_at,updated_at) VALUES ('organization-note',?,'organization-job','auto','合成笔记','synthetic','[]',?,?)",(phone["user_id"],iso(),iso()))
        db.execute("INSERT INTO todos(id,user_id,title,created_at,updated_at) VALUES ('organization-todo',?,'合成待办',?,?)",(phone["user_id"],iso(),iso()))
    db.close()
    headers=auth(phone["token"])
    path=ROOT+"/archives/organization-archive"
    payload={"id":"organization-archive","title":"  合成档案  ","description":"说明"}
    created=client.post(ROOT+"/archives",json=payload,headers=headers)
    assert created.status_code == 201 and created.json()["title"] == "合成档案"
    assert client.post(ROOT+"/archives",json=payload,headers=headers).json() == created.json()
    assert client.post(ROOT+"/archives",json=payload,headers=auth(other["token"])).status_code == 409
    assert client.get(path,headers=auth(other["token"])).status_code == 404
    refs=[("recording",item),("note","organization-job"),("todo","organization-todo")]
    current=created.json()
    for kind,entity in refs:
        request={"expected_revision":current["revision"],"kind":kind,"entity_id":entity}
        assert client.put(path+"/references",json=request,headers=auth(other["token"])).status_code == 404
        response=client.put(path+"/references",json=request,headers=headers)
        assert response.status_code == 200,response.text
        current=response.json()
    assert len(current["references"]) == 3 and all(ref["available"] for ref in current["references"])
    assert client.put(path,json={"expected_revision":1,"title":"过期"},headers=headers).status_code == 409
    changed=client.put(path,json={"expected_revision":current["revision"],"title":"更新档案"},headers=headers)
    assert changed.status_code == 200,changed.text
    current=changed.json()
    response=client.delete(path+f"/references/note/organization-job?expected_revision={current['revision']}",headers=headers)
    assert response.status_code == 200 and len(response.json()["references"]) == 2
    current=response.json()
    resources=client.get(ROOT+"/organization/resources",headers=headers).json()["items"]
    assert {(x["kind"],x["entity_id"]) for x in resources} == set(refs)
    assert client.get(ROOT+"/organization/resources",headers=auth(other["token"])).json()["items"] == []
    foreign=client.post(ROOT+"/archives",json={"id":"foreign-archive","title":"其他账号档案"},headers=auth(other["token"]))
    assert foreign.status_code == 201
    for kind,entity in refs:
        assert client.put(ROOT+"/archives/foreign-archive/references",json={"expected_revision":1,"kind":kind,"entity_id":entity},headers=auth(other["token"])).status_code == 404
    assert client.delete(path+f"/references/invalid/organization-job?expected_revision={current['revision']}",headers=headers).status_code == 422
    assert client.delete(path+f"?expected_revision={current['revision']}",headers=headers).json() == {"deleted":True,"original_resources_deleted":False}
    assert client.get(path,headers=headers).status_code == 404
    assert client.get(ROOT+"/archives",headers=headers).json()["items"] == []
    db=connect(settings.db_path)
    assert db.execute("SELECT COUNT(*) FROM recordings WHERE id=?",(item,)).fetchone()[0] == 1
    assert db.execute("SELECT COUNT(*) FROM notes WHERE job_id='organization-job'").fetchone()[0] == 1
    assert db.execute("SELECT COUNT(*) FROM todos WHERE id='organization-todo'").fetchone()[0] == 1
    db.close()


@pytest.mark.parametrize("title",["   ","\n\t","标题\x00"])
def test_archive_edit_validates_text_as_client_error(client, owners, title):
    phone,_=owners
    headers=auth(phone["token"])
    client.post(ROOT+"/archives",json={"id":"invalid-edit","title":"有效标题"},headers=headers)
    response=client.put(ROOT+"/archives/invalid-edit",json={"expected_revision":1,"title":title},headers=headers)
    assert response.status_code == 422
    assert client.get(ROOT+"/archives/invalid-edit",headers=headers).json()["revision"] == 1


def attach_transcript(settings, phone, item, *, text=CLASSROOM, legacy=False):
    job = uuid4().hex
    directory = "synthetic/" + job
    path = note_file_path(settings, directory, "transcript.md" if legacy else "transcript.txt")
    path.parent.mkdir(parents=True)
    path.write_bytes(text.encode("utf-8"))
    db = connect(settings.db_path)
    try:
        with db:
            db.execute("INSERT INTO jobs(id,user_id,recording_id,created_at) VALUES (?,?,?,?)", (job,phone["user_id"],item,iso()))
            db.execute("INSERT INTO notes(id,user_id,job_id,content_type,topic,dir_rel,files_json,created_at,updated_at) VALUES (?,?,?,'auto','synthetic',?,'[]',?,?)",
                       (uuid4().hex,phone["user_id"],job,directory,iso(),iso()))
    finally:
        db.close()
    return path


def read_class(client, phone, item):
    return client.get(ROOT+f"/recordings/{item}/classification",headers=auth(phone["token"])).json()


@pytest.mark.parametrize("kind,text", [("meeting","发布计划讨论"),("meeting",CLASSROOM),("course","发布计划讨论"),("course","本次会议讨论预算")])
def test_explicit_upload_type_survives_weak_or_conflicting_transcript(client, settings, owners, kind, text):
    phone,_ = owners
    created = create_recording(client,phone["token"],b"1234",client_upload_id=uuid4().hex,content_type=kind)
    value = classify(settings,phone,created["recording_id"],text)
    assert value["kind"] == kind and value["courses"] == []


@pytest.mark.parametrize("kind", ["meeting", "course"])
def test_manual_lock_precedes_explicit_upload_type(client, settings, owners, kind):
    phone, _ = owners
    created = create_recording(client, phone["token"], b"1234",
                               client_upload_id=uuid4().hex, content_type=kind)
    item = created["recording_id"]
    response = client.put(ROOT+f"/recordings/{item}/classification",
                          json={"expected_revision":0,"kind":"unclassified"}, headers=auth(phone["token"]))
    assert response.status_code == 200
    assert response.json()["locked"]
    assert classify(settings, phone, item) == response.json()


def test_publication_rechecks_are_durable_owner_scoped_and_follow_new_generations(client, settings, owners):
    phone,other = owners
    item = recording(client,settings,phone)
    foreign = recording(client,settings,other)
    attach_transcript(settings,phone,item,legacy=True)
    attach_transcript(settings,other,foreign)
    publish(client,phone)
    # Connections close between publisher and worker, as on process restart.
    assert reclassify_once(settings,limit=1)
    first = read_class(client,phone,item)
    assert first["kind"] == "course" and first["courses"][0]["semester_revision"] == 1
    assert read_class(client,other,foreign)["revision"] == 0
    publish(client,phone,lessons=[lesson(),lesson("collision")],expected=1)
    assert reclassify_once(settings)
    assert read_class(client,phone,item)["kind"] == "unclassified"
    publish(client,phone,expected=2)
    assert reclassify_once(settings)
    assert read_class(client,phone,item)["kind"] == "course"
    publish(client,phone,lessons=[],expected=3)
    assert reclassify_once(settings)
    assert read_class(client,phone,item)["kind"] == "unclassified"
    assert not reclassify_once(settings)


def test_recheck_respects_manual_lock_and_newer_publication_during_read(client, settings, owners):
    phone,_=owners
    item=recording(client,settings,phone)
    attach_transcript(settings,phone,item)
    publish(client,phone)
    # A second publication while the old input is being read fences the old task.
    assert not reclassify_once(settings,before_commit=lambda _:publish(client,phone,lessons=[],expected=1))
    assert read_class(client,phone,item)["revision"] == 0
    assert reclassify_once(settings)
    assert read_class(client,phone,item)["kind"] == "unclassified"
    payload={"expected_revision":1,"kind":"meeting"}
    locked=client.put(ROOT+f"/recordings/{item}/classification",json=payload,headers=auth(phone["token"])).json()
    assert locked["locked"]
    publish(client,phone,expected=2)
    assert reclassify_once(settings)
    assert read_class(client,phone,item) == locked


@pytest.mark.parametrize("change",["body","manual_revision","directory","recording","job","timeline","owner"])
def test_recheck_input_change_is_retryable_without_overwriting_newer_input(client,settings,owners,change):
    phone,_=owners
    item=recording(client,settings,phone)
    path=attach_transcript(settings,phone,item)
    publish(client,phone)
    def mutate(_):
        if change == "body":
            path.write_text("本次会议讨论预算",encoding="utf-8")
        else:
            db=connect(settings.db_path)
            try:
                with db:
                    if change in ("manual_revision", "directory"):
                        field="manual_revision=manual_revision+1" if change == "manual_revision" else "dir_rel='synthetic/moved'"
                        db.execute("UPDATE notes SET "+field+" WHERE user_id=?",(phone["user_id"],))
                    elif change == "recording":
                        db.execute("UPDATE recordings SET sha256=? WHERE id=?", ("0"*64,item))
                    elif change == "job":
                        db.execute("UPDATE jobs SET attempts=attempts+1 WHERE recording_id=?", (item,))
                    elif change == "timeline":
                        db.execute("UPDATE recording_timelines SET payload_json='{}' WHERE recording_id=?", (item,))
                    else:
                        db.execute("UPDATE recordings SET user_id=? WHERE id=?", (owners[1]["user_id"],item))
            finally:
                db.close()
    assert not reclassify_once(settings,before_commit=mutate)
    if change == "owner":
        assert client.get(ROOT+f"/recordings/{item}/classification", headers=auth(phone["token"])).status_code == 404
    else:
        assert read_class(client,phone,item)["revision"] == 0
    db=connect(settings.db_path)
    try:
        row=db.execute("SELECT * FROM classification_rechecks WHERE recording_id=?",(item,)).fetchone()
        assert row["attempts"] == 1 and row["last_error"] == "input_unavailable_or_changed"
    finally:
        db.close()


def test_missing_transcript_does_not_starve_other_work(client,settings,owners):
    phone,_=owners
    missing=recording(client,settings,phone)
    path=attach_transcript(settings,phone,missing)
    path.unlink()
    available=recording(client,settings,phone)
    attach_transcript(settings,phone,available)
    publish(client,phone)
    assert reclassify_once(settings)
    assert read_class(client,phone,available)["kind"] == "course"
    assert read_class(client,phone,missing)["revision"] == 0
    path.write_bytes(CLASSROOM.encode("utf-8"))
    # A fresh publication immediately makes missing-file retries eligible again.
    publish(client,phone,expected=1)
    assert reclassify_once(settings)
    assert read_class(client,phone,missing)["kind"] == "course"


def test_recheck_reads_and_hashes_bodies_outside_write_transaction(client, settings, owners, monkeypatch):
    import server.organization as organization

    phone, _ = owners
    item = recording(client, settings, phone)
    path = attach_transcript(settings, phone, item)
    publish(client, phone)
    worker_db = connect(settings.db_path)
    original = Path.read_bytes
    body_reads = []

    def checked_read(file):
        if file == path:
            assert not worker_db.in_transaction
            body_reads.append(file)
        return original(file)

    monkeypatch.setattr(organization, "connect", lambda _: worker_db)
    monkeypatch.setattr(Path, "read_bytes", checked_read)
    assert reclassify_once(settings)
    assert len(body_reads) == 2
    assert read_class(client, phone, item)["kind"] == "course"


def test_new_preferred_transcript_invalidates_legacy_read(client, settings, owners):
    phone, _ = owners
    item = recording(client, settings, phone)
    path = attach_transcript(settings, phone, item, legacy=True)
    publish(client, phone)
    assert not reclassify_once(settings, before_commit=lambda _: path.with_name("transcript.txt").write_text(
        "本次会议讨论预算", encoding="utf-8"))
    assert read_class(client, phone, item)["revision"] == 0
    db = connect(settings.db_path)
    with db:
        db.execute("UPDATE classification_rechecks SET retry_at=?", ("2000-01-01T00:00:00Z",))
    db.close()
    assert reclassify_once(settings)
    assert read_class(client, phone, item)["kind"] == "meeting"


def test_manual_lock_created_during_recheck_is_preserved(client, settings, owners):
    phone, _ = owners
    item = recording(client, settings, phone)
    attach_transcript(settings, phone, item)
    publish(client, phone)
    locked = []

    def lock(_):
        response = client.put(ROOT+f"/recordings/{item}/classification",
                              json={"expected_revision":0,"kind":"meeting"}, headers=auth(phone["token"]))
        assert response.status_code == 200
        locked.append(response.json())

    assert not reclassify_once(settings, before_commit=lock)
    assert read_class(client, phone, item) == locked[0]
    publish(client, phone, expected=1)
    assert reclassify_once(settings)
    assert read_class(client, phone, item) == locked[0]


def test_bounded_rechecks_resume_after_restart_and_retry_missing_without_starvation(client, settings, owners):
    phone, _ = owners
    missing = recording(client, settings, phone)
    path = attach_transcript(settings, phone, missing)
    path.unlink()
    available = [recording(client, settings, phone) for _ in range(2)]
    for item in available:
        attach_transcript(settings, phone, item)
    publish(client, phone)
    db = connect(settings.db_path)
    with db:
        db.execute("UPDATE classification_rechecks SET retry_at=? WHERE recording_id=?",
                   ("2000-01-01T00:00:00Z",missing))
    db.close()
    assert not reclassify_once(settings, limit=1)
    init_organization(settings.db_path)
    assert reclassify_once(settings, limit=1)
    init_organization(settings.db_path)
    assert reclassify_once(settings, limit=1)
    assert all(read_class(client, phone, item)["kind"] == "course" for item in available)
    assert not reclassify_once(settings, limit=1)
    path.write_text(CLASSROOM, encoding="utf-8")
    db = connect(settings.db_path)
    with db:
        db.execute("UPDATE classification_rechecks SET retry_at=? WHERE recording_id=?",
                   ("2000-01-01T00:00:00Z",missing))
    db.close()
    assert reclassify_once(settings, limit=1)
    assert read_class(client, phone, missing)["kind"] == "course"


def test_publication_replay_conflict_and_rollback_do_not_reset_rechecks(client, settings, owners):
    phone, _ = owners
    item = recording(client, settings, phone)
    attach_transcript(settings, phone, item)
    payload = publication()
    url = ROOT+"/personal-semesters/term/publications"
    headers = auth(phone["token"])
    response = client.post(url, json=payload, headers=headers)
    assert response.status_code == 200
    assert reclassify_once(settings)
    assert client.post(url, json=payload, headers=headers).json() == response.json()
    assert client.post(url, json=publication(), headers=headers).status_code == 409
    assert not reclassify_once(settings)
    db = connect(settings.db_path)
    with db:
        db.execute("CREATE TRIGGER synthetic_recheck_receipt_failure BEFORE INSERT ON personal_semester_operations "
                   "BEGIN SELECT RAISE(ABORT,'synthetic receipt failure'); END")
    db.close()
    with pytest.raises(sqlite3.IntegrityError, match="synthetic receipt failure"):
        client.post(url, json=publication(expected=1), headers=headers)
    assert not reclassify_once(settings)
    db = connect(settings.db_path)
    try:
        assert db.execute("SELECT MAX(revision) FROM personal_semester_publications WHERE user_id=?",
                          (phone["user_id"],)).fetchone()[0] == 1
        assert db.execute("SELECT COUNT(*) FROM classification_rechecks").fetchone()[0] == 0
    finally:
        db.close()
