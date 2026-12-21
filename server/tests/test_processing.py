from __future__ import annotations

from pathlib import Path

import pytest

from server.db import connect
from server.main import create_app
from server.processing import RemoteResult, dispatch_once
from server.utils import iso

from .conftest import auth, complete, create_recording, pair, upload_all_chunks


def queued(client, settings):
    phone = pair(client,settings)
    rec = create_recording(client,phone["token"],b"abcd")
    upload_all_chunks(client,phone["token"],rec,b"abcd")
    job = complete(client,phone["token"],rec["recording_id"])
    return phone,rec["recording_id"],job["job_id"]


class SyntheticProvider:
    name = "synthetic-local-test"
    def __init__(self):
        self.calls = []
        self.fail_summary = False
        self.timeout = False
        self.callback = None
    def submit(self,stage,source,key):
        assert Path(source).is_file()
        self.calls.append((stage,key))
        if self.callback:
            self.callback(stage)
        if self.timeout:
            raise TimeoutError()
        if stage == "summarize" and self.fail_summary:
            return RemoteResult("failed")
        return RemoteResult("succeeded",text="synthetic transcript" if stage=="transcribe" else "# 合成纪要\n\n## 一句话概括\n仅测试材料。\n")
    def poll(self,task_id):
        return RemoteResult("succeeded",text="synthetic transcript")
    def lookup(self,key):
        return RemoteResult("succeeded",text="reconciled synthetic transcript")


def stages(settings,job):
    db=connect(settings.db_path)
    try:
        return {row["stage"]:dict(row) for row in db.execute("SELECT * FROM processing_stages WHERE job_id=?",(job,))}
    finally:
        db.close()


def test_upload_enqueues_dependencies_and_restart_preserves_them(client,settings):
    phone,rec,job=queued(client,settings)
    before=stages(settings,job)
    assert before["transcribe"]["status"]=="queued"
    assert before["summarize"]["status"]=="blocked"
    create_app(settings)
    assert stages(settings,job)==before
    assert dispatch_once(settings,{}) is False
    result=client.get(f"/api/v1/recordings/{rec}/processing",headers=auth(phone["token"])).json()
    assert result["awaiting_provider"] is True


def test_transcript_unlocks_summary_and_publishes_one_note(client,settings):
    phone,rec,job=queued(client,settings)
    provider=SyntheticProvider()
    providers={"transcribe":provider,"summarize":provider}
    assert dispatch_once(settings,providers)
    middle=stages(settings,job)
    assert middle["transcribe"]["status"]=="succeeded"
    assert middle["summarize"]["status"]=="queued"
    detail=client.get(f"/api/v1/notes/{job}",headers=auth(phone["token"])).json()
    assert detail["summary_status"]=="pending"
    assert dispatch_once(settings,providers)
    assert dispatch_once(settings,providers) is False
    after=client.get(f"/api/v1/notes/{job}",headers=auth(phone["token"])).json()
    assert after["note_id"]==detail["note_id"] and after["summary_status"]=="ready"
    assert len(provider.calls)==2
    assert all(row["status"]=="succeeded" for row in stages(settings,job).values())


def test_submit_timeout_reconciles_instead_of_resubmitting(client,settings):
    _,_,job=queued(client,settings)
    provider=SyntheticProvider();provider.timeout=True
    assert dispatch_once(settings,{"transcribe":provider})
    assert stages(settings,job)["transcribe"]["status"]=="uncertain"
    db=connect(settings.db_path)
    with db:
        db.execute("UPDATE processing_stages SET next_poll_at=NULL WHERE job_id=?",(job,))
    db.close()
    assert dispatch_once(settings,{"transcribe":provider})
    assert len(provider.calls)==1
    assert stages(settings,job)["transcribe"]["status"]=="succeeded"


def test_summary_retry_does_not_repeat_transcription(client,settings):
    phone,rec,job=queued(client,settings)
    provider=SyntheticProvider();provider.fail_summary=True
    providers={"transcribe":provider,"summarize":provider}
    dispatch_once(settings,providers);dispatch_once(settings,providers)
    status=client.get(f"/api/v1/recordings/{rec}/processing",headers=auth(phone["token"])).json()
    assert status["status"]=="partial"
    response=client.post(f"/api/v1/recordings/{rec}/processing/retry",headers=auth(phone["token"]))
    assert response.status_code==200 and response.json()["stage"]=="summarize"
    provider.fail_summary=False
    dispatch_once(settings,providers)
    assert [stage for stage,_ in provider.calls].count("transcribe")==1
    assert stages(settings,job)["summarize"]["status"]=="succeeded"


def test_late_result_after_cancel_cannot_publish(client,settings):
    phone,rec,job=queued(client,settings)
    provider=SyntheticProvider()
    provider.callback=lambda _:client.post(f"/api/v1/recordings/{rec}/processing/cancel",headers=auth(phone["token"]))
    dispatch_once(settings,{"transcribe":provider})
    assert client.get(f"/api/v1/notes/{job}",headers=auth(phone["token"])).status_code==404
    assert all(row["status"]=="cancelled" for row in stages(settings,job).values())
    assert not list(settings.notes_dir.rglob("transcript.txt"))


def test_manual_note_edit_blocks_late_summary(client,settings):
    phone,rec,job=queued(client,settings)
    pc=pair(client,settings,"pc")
    provider=SyntheticProvider()
    dispatch_once(settings,{"transcribe":provider})
    def edit(stage):
        assert stage=="summarize"
        assert client.patch(f"/api/v1/notes/{job}",headers=auth(pc["token"]),json={"topic":"人工保留","summary":"人工内容"}).status_code==200
    provider.callback=edit
    dispatch_once(settings,{"summarize":provider})
    note=client.get(f"/api/v1/notes/{job}",headers=auth(phone["token"])).json()
    assert note["topic"]=="人工保留" and note["summary"]=="人工内容"
    assert stages(settings,job)["summarize"]["status"]=="failed"
    assert client.post(f"/api/v1/recordings/{rec}/processing/retry",headers=auth(phone["token"])).status_code==409


@pytest.mark.parametrize("retry", [False, True])
def test_classification_change_preserves_summary_baseline(client, settings, retry):
    phone, rec, job = queued(client, settings)
    provider = SyntheticProvider()
    providers = {"transcribe": provider, "summarize": provider}
    dispatch_once(settings, providers)
    if retry:
        provider.fail_summary = True
        dispatch_once(settings, providers)
        provider.fail_summary = False

    def classify(_=None):
        current = client.get(f"/api/v1/recordings/{rec}/classification", headers=auth(phone["token"])).json()
        response = client.put(f"/api/v1/recordings/{rec}/classification", headers=auth(phone["token"]),
                              json={"expected_revision": current["revision"], "kind": "meeting", "locked": True, "courses": []})
        assert response.status_code == 200

    if retry:
        classify()
        assert client.post(f"/api/v1/recordings/{rec}/processing/retry", headers=auth(phone["token"])).status_code == 200
    else:
        provider.callback = classify
    dispatch_once(settings, providers)
    note = client.get(f"/api/v1/notes/{job}", headers=auth(phone["token"])).json()
    assert note["summary_status"] == "ready" and note["content_type"] == "meeting"
    assert stages(settings, job)["summarize"]["status"] == "succeeded"


def test_expired_submit_lease_reconciles_and_rejects_old_fence(client,settings):
    from server.processing import _claim,_publish
    _,_,job=queued(client,settings)
    provider=SyntheticProvider()
    db=connect(settings.db_path)
    item=_claim(db,{"transcribe":provider})
    with db:
        db.execute("UPDATE processing_stages SET lease_expires_at='2000-01-01T00:00:00Z' WHERE id=?",(item["id"],))
    assert dispatch_once(settings,{"transcribe":provider})
    assert _publish(db,settings,item,"stale text") is False
    db.close()
    assert stages(settings,job)["transcribe"]["status"]=="succeeded"


def test_other_provider_task_does_not_starve_queue(client,settings):
    phone,_,first=queued(client,settings)
    rec=create_recording(client,phone["token"],b"efgh",client_upload_id="second")
    upload_all_chunks(client,phone["token"],rec,b"efgh")
    second=complete(client,phone["token"],rec["recording_id"])["job_id"]
    db=connect(settings.db_path)
    with db:
        db.execute("UPDATE processing_stages SET provider='old-provider' WHERE job_id=?",(first,))
    db.close()
    assert dispatch_once(settings,{"transcribe":SyntheticProvider()})
    assert stages(settings,second)["transcribe"]["status"]=="succeeded"


def test_partial_artifact_write_failure_is_cleaned(client,settings,monkeypatch):
    from server import processing
    _,_,job=queued(client,settings)
    def no_space(folder,files):
        (folder/"transcript.txt").write_bytes(b"partial")
        raise OSError("synthetic ENOSPC")
    monkeypatch.setattr(processing,"_write_files",no_space)
    dispatch_once(settings,{"transcribe":SyntheticProvider()})
    assert not list(settings.notes_dir.rglob("transcript.txt"))
    assert stages(settings,job)["transcribe"]["status"]=="failed"


def test_unpublished_artifacts_are_reconciled_after_process_death(client,settings):
    from server.processing import _claim,recover_artifacts
    _,_,job=queued(client,settings)
    db=connect(settings.db_path)
    item=_claim(db,{"transcribe":SyntheticProvider()})
    rel=f"2026/12/{job}/{item['lease_token']}"
    folder=settings.notes_dir/rel
    folder.mkdir(parents=True)
    (folder/"transcript.txt").write_text("unpublished synthetic output")
    with db:
        db.execute("INSERT INTO processing_artifacts(path_rel,stage_id,lease_token,created_at) VALUES (?,?,?,?)",
                   (rel,item["id"],item["lease_token"],iso()))
    recover_artifacts(db,settings)
    assert folder.exists()  # active writer is protected
    with db:
        db.execute("UPDATE processing_stages SET lease_expires_at='2000-01-01T00:00:00Z' WHERE id=?",(item["id"],))
    recover_artifacts(db,settings)
    assert not folder.exists()
    assert db.execute("SELECT COUNT(*) FROM processing_artifacts").fetchone()[0]==0
    db.close()


def test_replayed_publish_preserves_successful_note_files(client,settings):
    from server.processing import _claim,_publish
    _,_,job=queued(client,settings)
    db=connect(settings.db_path)
    try:
        item=_claim(db,{"transcribe":SyntheticProvider()})
        assert _publish(db,settings,item,"accepted synthetic text")
        note=db.execute("SELECT * FROM notes WHERE job_id=?",(job,)).fetchone()
        folder=settings.notes_dir/note["dir_rel"]
        before={path.name:path.read_bytes() for path in folder.iterdir()}
        assert _publish(db,settings,item,"duplicate stale text") is False
        assert {path.name:path.read_bytes() for path in folder.iterdir()}==before
    finally:
        db.close()


def test_duplicate_writer_cannot_clean_active_publisher(client,settings,monkeypatch):
    from server import processing
    _,_,job=queued(client,settings)
    db=connect(settings.db_path)
    other=connect(settings.db_path)
    original_write=processing._write_files
    try:
        item=processing._claim(db,{"transcribe":SyntheticProvider()})
        def duplicate_during_write(folder,files):
            listing=original_write(folder,files)
            assert processing._publish(other,settings,item,"duplicate text") is False
            assert (folder/"transcript.txt").read_text()=="accepted text"
            assert other.execute("SELECT COUNT(*) FROM processing_artifacts").fetchone()[0]==1
            return listing
        monkeypatch.setattr(processing,"_write_files",duplicate_during_write)
        assert processing._publish(db,settings,item,"accepted text")
        note=db.execute("SELECT dir_rel FROM notes WHERE job_id=?",(job,)).fetchone()
        assert (settings.notes_dir/note["dir_rel"]/"transcript.txt").read_text()=="accepted text"
    finally:
        other.close()
        db.close()


def test_dispatch_rotates_users_instead_of_draining_one_backlog(client,settings):
    from server.processing import _claim
    from .test_accounts import pair_user,register_user
    owners=[register_user(client,settings,name) for name in ("queue.a","queue.b")]
    phones=[pair_user(client,owner) for owner in owners]
    jobs=[]
    for index in range(3):
        rec=create_recording(client,phones[0]["token"],b"abcd",client_upload_id=f"a-{index}")
        upload_all_chunks(client,phones[0]["token"],rec,b"abcd")
        jobs.append(complete(client,phones[0]["token"],rec["recording_id"])["job_id"])
    rec=create_recording(client,phones[1]["token"],b"abcd",client_upload_id="b-0")
    upload_all_chunks(client,phones[1]["token"],rec,b"abcd")
    complete(client,phones[1]["token"],rec["recording_id"])
    db=connect(settings.db_path)
    try:
        first=_claim(db,{"transcribe":SyntheticProvider()})
        second=_claim(db,{"transcribe":SyntheticProvider()})
        third=_claim(db,{"transcribe":SyntheticProvider()})
        assert first["user_id"]==owners[0]["user"]["id"]
        assert second["user_id"]==owners[1]["user"]["id"]
        assert third["user_id"]==first["user_id"]
    finally:
        db.close()


def test_polling_and_rate_backoff_do_not_count_as_new_submissions(client,settings):
    _,_,job=queued(client,settings)
    class WaitingProvider(SyntheticProvider):
        def submit(self,stage,source,key):
            self.calls.append((stage,key))
            return RemoteResult("waiting",task_id="synthetic-task",retry_after=60)
        def poll(self,task_id):
            assert task_id=="synthetic-task"
            return RemoteResult("waiting",retry_after=60)
    provider=WaitingProvider()
    assert dispatch_once(settings,{"transcribe":provider})
    assert dispatch_once(settings,{"transcribe":provider}) is False
    for _ in range(4):
        db=connect(settings.db_path)
        with db:
            db.execute("UPDATE processing_stages SET next_poll_at=NULL WHERE job_id=?",(job,))
        db.close()
        assert dispatch_once(settings,{"transcribe":provider})
    assert len(provider.calls)==1
    assert stages(settings,job)["transcribe"]["attempts"]==1


def test_foreign_owner_cannot_inspect_cancel_or_retry_processing(client,settings):
    from .test_accounts import pair_user,register_user
    owner,rec,job=queued(client,settings)
    foreign=pair_user(client,register_user(client,settings,"processing.foreign"))
    before=stages(settings,job)
    path=f"/api/v1/recordings/{rec}/processing"
    assert client.get(path,headers=auth(foreign["token"])).status_code==404
    for action in ("cancel","retry"):
        assert client.post(f"{path}/{action}",headers=auth(foreign["token"])).status_code==404
    assert stages(settings,job)==before
    assert client.get(path,headers=auth(owner["token"])).status_code==200


@pytest.mark.parametrize("known_task", [False, True])
def test_expired_external_request_never_resubmits_unknown_work(client, settings, known_task):
    phone, rec, job = queued(client, settings)
    class ExternalWaiting(SyntheticProvider):
        name = "assemblyai-transcribe-v1"
        def submit(self, stage, source, key):
            self.calls.append((stage, key))
            return RemoteResult("waiting", task_id="safe-existing-task") if known_task else RemoteResult("uncertain")
        def poll(self, task_id):
            assert task_id == "safe-existing-task"
            return RemoteResult("succeeded", task_id=task_id, text="synthetic resumed transcript")
        def lookup(self, key):
            return None
    provider = ExternalWaiting()
    assert dispatch_once(settings, {"transcribe": provider})
    db = connect(settings.db_path)
    with db:
        db.execute("UPDATE processing_stages SET next_poll_at=NULL,deadline='2000-01-01T00:00:00Z' WHERE job_id=?", (job,))
    db.close()
    assert dispatch_once(settings, {"transcribe": provider}) is False
    before = stages(settings, job)
    assert before["transcribe"]["status"] == "failed"
    url = f"/api/v1/recordings/{rec}/processing"
    displayed = client.get(url, headers=auth(phone["token"])).json()
    stage = next(item for item in displayed["stages"] if item["stage"] == "transcribe")
    assert "provider_task_id" not in stage
    assert stage["retry_mode"] == ("resume_existing" if known_task else "reconcile_required")
    response = client.post(url + "/retry", headers=auth(phone["token"]))
    if known_task:
        assert response.status_code == 200 and response.json()["status"] == "waiting"
        resumed = stages(settings, job)["transcribe"]
        for field in ("provider_task_id", "idempotency_key", "attempt_id", "attempts"):
            assert resumed[field] == before["transcribe"][field]
        assert dispatch_once(settings, {"transcribe": provider})
        assert stages(settings, job)["transcribe"]["status"] == "succeeded"
    else:
        assert response.status_code == 409
        assert stages(settings, job) == before
    assert len(provider.calls) == 1
