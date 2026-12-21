from __future__ import annotations

import json
import sqlite3
import hashlib
import re
from datetime import timedelta

from fastapi import APIRouter, Depends, HTTPException

from ..deps import get_db, get_settings, require_device
from ..config import Settings
from ..processing import summary_baseline_matches
from ..utils import iso, new_id, utcnow

router = APIRouter(tags=["processing"])
_DURABLE_PROVIDERS = {"deepseek-transcribe-chunks-v1", "deepseek-summary-long-v2", "responses-summary-long-v1"}
_EXTERNAL_PROVIDERS = {"assemblyai-transcribe-v1", "deepseek-summary-v1", *_DURABLE_PROVIDERS}


def _retry_mode(stage, settings=None):
    if stage["status"] != "failed":
        return None
    if stage["provider"] == "local-sensevoice-chunks-v1":
        # Local inference can resume a failed slice without repeating paid work.
        task = stage["provider_task_id"]
        if settings is not None and isinstance(task, str) and re.fullmatch(r"[a-f0-9]{64}", task):
            folder = settings.data_dir / "processing-local-transcription" / task
            path = folder / "state.json"
            try:
                if (not folder.parent.is_symlink() and not folder.is_symlink() and
                        not path.is_symlink() and path.stat().st_size <= 21 * 1024**2):
                    state = json.loads(path.read_text(encoding="utf-8"))
                    if (isinstance(state, dict) and state.get("phase") == "failed" and
                            state.get("error") == "local_transcription_inference_failed"):
                        return "resume_existing"
            except (OSError, ValueError, UnicodeError, RecursionError):
                pass
        return "reconcile_required"
    if stage["provider"] in _EXTERNAL_PROVIDERS and stage["error"] == "deadline_or_attempt_limit":
        # Deadline is a local decision, not proof that the paid remote work failed.
        return "resume_existing" if stage["provider_task_id"] else "reconcile_required"
    if stage["provider"] in _DURABLE_PROVIDERS:
        # A new key would rebill already completed chunks. Only a known rejected
        # ASR slice is resumable; malformed/local failures need review first.
        task = stage["provider_task_id"]
        if (stage["provider"] == "deepseek-transcribe-chunks-v1" and settings is not None and
                isinstance(task, str) and re.fullmatch(r"[a-f0-9]{64}", task)):
            folder = settings.data_dir / "processing-transcription" / task
            path = folder / "state.json"
            try:
                if (not folder.parent.is_symlink() and not folder.is_symlink() and
                        not path.is_symlink() and path.stat().st_size <= 21 * 1024**2):
                    state = json.loads(path.read_text(encoding="utf-8"))
                    if (isinstance(state, dict) and state.get("phase") == "failed" and
                            state.get("error") == "transcription_request_rejected"):
                        return "resume_existing"
            except (OSError, ValueError, UnicodeError, RecursionError):
                pass
        return "reconcile_required"
    return "new_request"


def _owned(db, recording_id, device):
    row = db.execute("SELECT r.*,j.id AS job_id,j.status AS job_status FROM recordings r "
                     "LEFT JOIN jobs j ON j.recording_id=r.id WHERE r.id=? AND r.user_id=?",
                     (recording_id,device["user_id"])).fetchone()
    if not row:
        raise HTTPException(status_code=404,detail="录音不存在")
    return row


@router.get("/recordings/{recording_id}/processing")
def processing_status(recording_id: str,device: dict=Depends(require_device),db: sqlite3.Connection=Depends(get_db),
                      settings: Settings=Depends(get_settings)):
    row = _owned(db,recording_id,device)
    stages = db.execute("SELECT stage,status,attempts,provider,provider_task_id,next_poll_at,deadline,error,updated_at "
                        "FROM processing_stages WHERE job_id=? AND user_id=? ORDER BY stage",
                        (row["job_id"],device["user_id"])).fetchall()
    presented = []
    for stage in stages:
        fields = dict(stage)
        fields.pop("provider_task_id")
        fields["retry_mode"] = _retry_mode(stage, settings)
        presented.append(fields)
    return {"recording_id":recording_id,"job_id":row["job_id"],"status":row["job_status"] or row["status"],
            "stages":presented if row["job_status"]!="done" or any(stage["provider"] for stage in stages) else [],
            "awaiting_provider":row["job_status"]=="queued" and all(not stage["provider"] for stage in stages)}


@router.post("/recordings/{recording_id}/processing/cancel")
def cancel_processing(recording_id: str,device: dict=Depends(require_device),db: sqlite3.Connection=Depends(get_db)):
    with db:
        db.execute("BEGIN IMMEDIATE")
        row = _owned(db,recording_id,device)
        if not row["job_id"]:
            raise HTTPException(status_code=409,detail="上传尚未完成，没有可取消的处理任务")
        if row["job_status"] and row["job_status"]!="done":
            db.execute("UPDATE processing_stages SET cancel=1,status='cancelled',lease_token=NULL,lease_expires_at=NULL,updated_at=? "
                       "WHERE job_id=? AND user_id=? AND status!='succeeded'", (iso(),row["job_id"],device["user_id"]))
            db.execute("UPDATE jobs SET status='cancelled',lease_owner=NULL,lease_expires_at=NULL WHERE id=?", (row["job_id"],))
            db.execute("UPDATE recordings SET status='cancelled' WHERE id=?", (recording_id,))
    return {"recording_id":recording_id,"cancelled":row["job_status"]!="done"}


@router.post("/recordings/{recording_id}/processing/retry")
def retry_processing(recording_id: str,device: dict=Depends(require_device),db: sqlite3.Connection=Depends(get_db),
                     settings: Settings=Depends(get_settings)):
    with db:
        db.execute("BEGIN IMMEDIATE")
        row = _owned(db,recording_id,device)
        if row["job_status"] not in {"partial","failed"}:
            raise HTTPException(status_code=409,detail="当前处理状态不可重试")
        stage = db.execute("SELECT * FROM processing_stages WHERE job_id=? AND user_id=? AND status='failed' ORDER BY stage LIMIT 1",
                           (row["job_id"],device["user_id"])).fetchone()
        if not stage or stage["cancel"]:
            raise HTTPException(status_code=409,detail="没有可重试的外部处理阶段")
        mode = _retry_mode(stage, settings)
        if mode == "reconcile_required":
            raise HTTPException(status_code=409, detail="外部请求结果未知，请先核对服务记录；未重新提交")
        if stage["stage"] == "summarize":
            note = db.execute("SELECT updated_at,dir_rel,manual_revision FROM notes WHERE job_id=? AND user_id=?",
                              (row["job_id"],device["user_id"])).fetchone()
            if not summary_baseline_matches(note, stage):
                raise HTTPException(status_code=409,detail="笔记已被修改，未安排覆盖")
        if mode == "resume_existing":
            status = "waiting"
            db.execute("UPDATE processing_stages SET status='waiting',lease_token=NULL,lease_expires_at=NULL,"
                       "next_poll_at=NULL,deadline=?,error=NULL,updated_at=? WHERE id=?",
                       (iso(utcnow()+timedelta(days=7)),iso(),stage["id"]))
        else:
            status = "queued"
            key = hashlib.sha256((stage["idempotency_key"]+new_id("retry")).encode()).hexdigest()
            db.execute("UPDATE processing_stages SET status='queued',attempts=0,attempt_id=NULL,provider_task_id=NULL,"
                       "lease_token=NULL,lease_expires_at=NULL,idempotency_key=?,next_poll_at=NULL,deadline=?,error=NULL,updated_at=? WHERE id=?",
                       (key,iso(utcnow()+timedelta(days=7)),iso(),stage["id"]))
        db.execute("UPDATE jobs SET status='external',error=NULL WHERE id=?",(row["job_id"],))
        db.execute("UPDATE recordings SET status='processing' WHERE id=?",(recording_id,))
    return {"recording_id":recording_id,"stage":stage["stage"],"status":status,"retry_mode":mode}


@router.get("/recordings/{recording_id}/timeline")
def recording_timeline(recording_id: str,device: dict=Depends(require_device),db: sqlite3.Connection=Depends(get_db)):
    _owned(db,recording_id,device)
    row = db.execute("SELECT payload_json FROM recording_timelines WHERE recording_id=? AND user_id=?",
                     (recording_id,device["user_id"])).fetchone()
    return {"recording_id":recording_id,"recording_timeline":json.loads(row["payload_json"]) if row else None}
