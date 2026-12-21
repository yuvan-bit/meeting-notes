"""Durable external processing stages. No provider or network call is implicit."""
from __future__ import annotations

import hashlib
import json
import os
import shutil
import sqlite3
from dataclasses import dataclass
from datetime import timedelta
from pathlib import Path
from typing import Protocol

from .config import Settings
from .db import connect
from .storage import extract_summary, extract_topic, notes_rel_dir
from .utils import iso, new_id, utcnow

SCHEMA = """
CREATE TABLE IF NOT EXISTS processing_stages (
    id TEXT PRIMARY KEY, user_id TEXT NOT NULL, job_id TEXT NOT NULL REFERENCES jobs(id),
    recording_id TEXT NOT NULL REFERENCES recordings(id), input_version TEXT NOT NULL,
    stage TEXT NOT NULL CHECK(stage IN ('transcribe','summarize')),
    status TEXT NOT NULL, attempt_id TEXT, lease_token TEXT, lease_expires_at TEXT,
    attempts INTEGER NOT NULL DEFAULT 0, provider TEXT, provider_task_id TEXT,
    idempotency_key TEXT NOT NULL UNIQUE, next_poll_at TEXT, deadline TEXT NOT NULL,
    cancel INTEGER NOT NULL DEFAULT 0, error TEXT, artifact_rel TEXT,
    source_sha256 TEXT, base_note_updated_at TEXT, base_minutes_sha256 TEXT,
    base_note_dir_rel TEXT, base_manual_revision INTEGER,
    created_at TEXT NOT NULL, updated_at TEXT NOT NULL,
    UNIQUE(job_id,input_version,stage)
);
CREATE INDEX IF NOT EXISTS idx_processing_ready ON processing_stages(status,next_poll_at);
CREATE INDEX IF NOT EXISTS idx_processing_user ON processing_stages(user_id,job_id);
CREATE TABLE IF NOT EXISTS processing_artifacts (
    path_rel TEXT PRIMARY KEY, stage_id TEXT NOT NULL, lease_token TEXT NOT NULL,
    created_at TEXT NOT NULL
);
CREATE TABLE IF NOT EXISTS processing_dispatch_users (
    user_id TEXT PRIMARY KEY, last_claim_at TEXT NOT NULL
);
"""


def init_processing(path: str | Path) -> None:
    db = connect(path)
    try:
        db.executescript(SCHEMA)
        if "manual_revision" not in {row["name"] for row in db.execute("PRAGMA table_info(notes)")}:
            with db:
                db.execute("ALTER TABLE notes ADD COLUMN manual_revision INTEGER NOT NULL DEFAULT 0")
        columns = {row["name"] for row in db.execute("PRAGMA table_info(processing_stages)")}
        with db:
            for name, kind in (("base_note_dir_rel", "TEXT"), ("base_manual_revision", "INTEGER")):
                if name not in columns:
                    db.execute(f"ALTER TABLE processing_stages ADD COLUMN {name} {kind}")
            # Upgrade only an unchanged legacy baseline. A changed note remains
            # guarded by the old timestamp rather than blessing a newer edit.
            db.execute("UPDATE processing_stages SET base_note_dir_rel="
                       "(SELECT dir_rel FROM notes WHERE notes.job_id=processing_stages.job_id AND notes.user_id=processing_stages.user_id),"
                       "base_manual_revision=(SELECT manual_revision FROM notes WHERE notes.job_id=processing_stages.job_id AND notes.user_id=processing_stages.user_id) "
                       "WHERE stage='summarize' AND base_note_dir_rel IS NULL AND EXISTS "
                       "(SELECT 1 FROM notes WHERE notes.job_id=processing_stages.job_id AND notes.user_id=processing_stages.user_id "
                       "AND notes.updated_at=processing_stages.base_note_updated_at)")
        # Restore the chain for already confirmed queued uploads, never completed
        # imports or work currently leased to an older PC processor.
        with db:
            for row in db.execute("SELECT j.id AS job_id,r.* FROM jobs j JOIN recordings r "
                                  "ON r.id=j.recording_id WHERE j.status IN ('queued','leased') AND r.audio_path IS NOT NULL").fetchall():
                enqueue(db, row["job_id"], row)
    finally:
        db.close()


def enqueue(db: sqlite3.Connection, job_id: str, recording) -> None:
    now = iso()
    deadline = iso(utcnow() + timedelta(days=7))
    for stage, status in (("transcribe", "queued"), ("summarize", "blocked")):
        key = hashlib.sha256(f"{recording['user_id']}:{job_id}:{recording['sha256']}:{stage}".encode()).hexdigest()
        db.execute("INSERT OR IGNORE INTO processing_stages "
                   "(id,user_id,job_id,recording_id,input_version,stage,status,idempotency_key,deadline,created_at,updated_at) "
                   "VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                   (new_id("stage"), recording["user_id"], job_id, recording["id"],
                    recording["sha256"], stage, status, key, deadline, now, now))


@dataclass(frozen=True)
class RemoteResult:
    status: str  # waiting, succeeded, failed, retry
    task_id: str | None = None
    text: str | None = None
    retry_after: float = 5.0
    error_code: str | None = None  # safe code; never raw provider response/credentials
    files: dict[str, bytes] | None = None


class Provider(Protocol):
    name: str

    def submit(self, stage: str, source: Path, idempotency_key: str) -> RemoteResult: ...
    def poll(self, task_id: str) -> RemoteResult: ...
    def lookup(self, idempotency_key: str) -> RemoteResult | None: ...


def _failed_job(db, item, now):
    status = "partial" if item["stage"] == "summarize" else "failed"
    db.execute("UPDATE jobs SET status=?,error='external_stage_failed' WHERE id=? AND status IN ('queued','external')",
               (status,item["job_id"]))
    db.execute("UPDATE recordings SET status=? WHERE id=?",
               ("transcript_ready" if status=="partial" else "failed",item["recording_id"]))


def _claim(db: sqlite3.Connection, providers: dict[str, Provider]) -> dict | None:
    if not providers:
        return None
    now = iso()
    with db:
        db.execute("BEGIN IMMEDIATE")
        # A crash during submission has an unknown remote outcome. Never blindly
        # submit again. Polling can safely resume with the persisted task ID.
        db.execute("UPDATE processing_stages SET status=CASE WHEN provider_task_id IS NOT NULL "
                   "THEN 'waiting' ELSE 'uncertain' END,lease_token=NULL,lease_expires_at=NULL,updated_at=? "
                   "WHERE status IN ('submitting','polling','reconciling') AND lease_expires_at<=?", (now, now))
        row = db.execute("SELECT s.* FROM processing_stages s JOIN jobs j ON j.id=s.job_id "
                         "JOIN recordings r ON r.id=s.recording_id "
                         "LEFT JOIN processing_dispatch_users u ON u.user_id=s.user_id "
                         "WHERE s.cancel=0 AND s.status IN ('queued','retry','waiting','uncertain') "
                         "AND (" + " OR ".join("(s.stage=? AND (s.provider IS NULL OR s.provider=?))" for _ in providers) + ") "
                         "AND (s.next_poll_at IS NULL OR s.next_poll_at<=?) "
                         "AND j.status IN ('queued','external') AND r.sha256=s.input_version "
                         "ORDER BY COALESCE(u.last_claim_at,''),s.created_at,s.id LIMIT 1",
                         (*[value for stage,provider in providers.items() for value in (stage,provider.name)],now)).fetchone()
        if row is None:
            return None
        item = dict(row)
        if item["deadline"] <= now or (item["status"] == "retry" and item["attempts"] >= 3):
            db.execute("UPDATE processing_stages SET status='failed',error='deadline_or_attempt_limit',updated_at=? WHERE id=?", (now,item["id"]))
            _failed_job(db,item,now)
            return None
        provider = providers[item["stage"]]
        mode = "polling" if item["provider_task_id"] else "reconciling" if item["status"] == "uncertain" else "submitting"
        token = new_id("fence")
        attempt = new_id("attempt") if mode == "submitting" else item["attempt_id"]
        db.execute("UPDATE jobs SET status='external' WHERE id=? AND status='queued'", (item["job_id"],))
        db.execute("UPDATE recordings SET status='processing' WHERE id=?", (item["recording_id"],))
        db.execute("INSERT INTO processing_dispatch_users(user_id,last_claim_at) VALUES (?,?) "
                   "ON CONFLICT(user_id) DO UPDATE SET last_claim_at=excluded.last_claim_at",
                   (item["user_id"],now))
        db.execute("UPDATE processing_stages SET status=?,lease_token=?,lease_expires_at=?,attempt_id=?,"
                   "attempts=attempts+?,provider=?,updated_at=? WHERE id=?",
                   (mode,token,iso(utcnow()+timedelta(minutes=5)),attempt,int(mode=="submitting"),provider.name,now,item["id"]))
        item.update(status=mode,lease_token=token,attempt_id=attempt,provider=provider.name)
        return item


def _fenced(db: sqlite3.Connection, item: dict):
    return db.execute("SELECT s.* FROM processing_stages s JOIN jobs j ON j.id=s.job_id "
                      "JOIN recordings r ON r.id=s.recording_id WHERE s.id=? AND s.user_id=? "
                      "AND s.lease_token=? AND s.attempt_id=? AND s.cancel=0 "
                      "AND s.lease_expires_at>? AND s.input_version=r.sha256 AND j.status='external'",
                      (item["id"],item["user_id"],item["lease_token"],item["attempt_id"],iso())).fetchone()


def _safe_source(db, settings, item):
    if item["stage"] == "transcribe":
        row = db.execute("SELECT audio_path,audio_deleted_at FROM recordings WHERE id=? AND user_id=?",
                         (item["recording_id"],item["user_id"])).fetchone()
        if not row or row["audio_deleted_at"] or not row["audio_path"]:
            raise FileNotFoundError()
        return settings.audio_dir / row["audio_path"]
    source = settings.notes_dir / item["artifact_rel"] / "transcript.txt"
    if hashlib.sha256(source.read_bytes()).hexdigest() != item["source_sha256"]:
        raise ValueError("input_changed")
    return source


def _write_files(folder: Path, files: dict[str, bytes]) -> list[dict]:
    for name, content in files.items():
        with (folder/name).open("xb") as handle:
            handle.write(content)
            handle.flush()
            os.fsync(handle.fileno())
    from .uploads import sync_directory
    sync_directory(folder)
    return [{"name": name, "size_bytes": len(content)} for name,content in sorted(files.items())]


def recover_artifacts(db, settings) -> None:
    """Reconcile output files left between filesystem write and DB publication."""
    now = iso()
    rows = db.execute("SELECT a.* FROM processing_artifacts a LEFT JOIN processing_stages s ON s.id=a.stage_id "
                      "WHERE s.lease_token IS NULL OR s.lease_token!=a.lease_token OR s.lease_expires_at<=?",(now,)).fetchall()
    for row in rows:
        referenced = db.execute("SELECT 1 FROM notes WHERE dir_rel=? UNION ALL "
                                "SELECT 1 FROM processing_stages WHERE artifact_rel=? LIMIT 1",
                                (row["path_rel"],row["path_rel"])).fetchone()
        path = (settings.notes_dir/row["path_rel"]).resolve()
        root = settings.notes_dir.resolve()
        if not referenced and root in path.parents and path.name==row["lease_token"]:
            shutil.rmtree(path,ignore_errors=True)
        with db:
            db.execute("DELETE FROM processing_artifacts WHERE path_rel=? AND lease_token=?",
                       (row["path_rel"],row["lease_token"]))


def summary_baseline_matches(note, stage) -> bool:
    if note is None:
        return False
    if stage["base_note_dir_rel"] is None or stage["base_manual_revision"] is None:
        return note["updated_at"] == stage["base_note_updated_at"]
    return (note["dir_rel"] == stage["base_note_dir_rel"]
            and note["manual_revision"] == stage["base_manual_revision"])


def _publish(db, settings, item, text: str, artifacts: dict[str, bytes] | None = None) -> bool:
    encoded = text.encode("utf-8")
    if not text.strip() or len(encoded) > settings.max_result_file_bytes:
        raise ValueError("empty_or_large_result")
    recording = db.execute("SELECT * FROM recordings WHERE id=? AND user_id=?",
                           (item["recording_id"],item["user_id"])).fetchone()
    now = iso()
    rel = notes_rel_dir(utcnow(),item["job_id"]) / item["lease_token"]
    folder = settings.notes_dir / rel
    if item["stage"] == "transcribe":
        minutes = "# 逐字稿已就绪\n\n等待总结。\n"
        topic, summary = recording["title"], ""
        source = encoded
    else:
        source_folder = settings.notes_dir / item["artifact_rel"]
        source = (source_folder/"transcript.txt").read_bytes()
        minutes = text
        topic = extract_topic(text,recording["title"])[:200]
        summary = extract_summary(text)[:500]
    files = {"transcript.txt":source,"minutes.md":minutes.encode(),
             "meta.json":json.dumps({"topic":topic,"summary":summary,"summary_status":"pending" if item["stage"]=="transcribe" else "ready",
                                      "provider":item["provider"],"input_version":item["input_version"]},ensure_ascii=False).encode()}
    if item["stage"] == "transcribe":
        for name, content in (artifacts or {}).items():
            if name not in {"transcript.json", "transcript.srt"} or not isinstance(content, bytes) or len(content) > settings.max_result_file_bytes:
                raise ValueError("invalid_transcript_artifact")
            files[name] = content
    else:
        for name in ("transcript.json", "transcript.srt"):
            path = source_folder / name
            if path.is_file():
                if path.stat().st_size > settings.max_result_file_bytes:
                    raise ValueError("invalid_transcript_artifact")
                files[name] = path.read_bytes()
    if sum(len(content) for content in files.values()) > settings.max_result_total_bytes:
        raise ValueError("result_total_too_large")
    published = False
    journal_owned = False
    folder_owned = False
    try:
        with db:
            db.execute("BEGIN IMMEDIATE")
            if not _fenced(db,item):
                return False
            claimed = db.execute("INSERT OR IGNORE INTO processing_artifacts(path_rel,stage_id,lease_token,created_at) VALUES (?,?,?,?)",
                                 (rel.as_posix(),item["id"],item["lease_token"],now))
            if claimed.rowcount != 1:
                return False
        journal_owned = True
        # Only this call may clean a directory it created exclusively. A replay
        # or duplicate writer must never remove another writer's/published files.
        folder.mkdir(parents=True, exist_ok=False)
        folder_owned = True
        listing = _write_files(folder,files)
        from .uploads import sync_directory
        parent = folder.parent
        while parent == settings.notes_dir or settings.notes_dir in parent.parents:
            sync_directory(parent)
            parent = parent.parent
        expected = None
        if item["stage"] == "summarize":
            expected = db.execute("SELECT updated_at,dir_rel FROM notes WHERE job_id=? AND user_id=?",
                                  (item["job_id"],item["user_id"])).fetchone()
            if not expected:
                raise ValueError("note_changed")
            base = settings.notes_dir / expected["dir_rel"]
            if hashlib.sha256((base/"transcript.txt").read_bytes()).hexdigest()!=item["source_sha256"] or hashlib.sha256((base/"minutes.md").read_bytes()).hexdigest()!=item["base_minutes_sha256"]:
                raise ValueError("note_changed")
        with db:
            db.execute("BEGIN IMMEDIATE")
            if not _fenced(db,item):
                return False
            existing = db.execute("SELECT * FROM notes WHERE job_id=? AND user_id=?", (item["job_id"],item["user_id"])).fetchone()
            if item["stage"] == "transcribe":
                if existing:
                    raise ValueError("note_already_exists")
                db.execute("INSERT INTO notes(id,user_id,job_id,content_type,topic,summary,dir_rel,files_json,created_at,updated_at,summary_status) "
                           "VALUES (?,?,?,?,?,?,?,?,?,?,'pending')",
                           (new_id("note"),item["user_id"],item["job_id"],recording["content_type"],topic,summary,rel.as_posix(),json.dumps(listing),now,now))
                db.execute("UPDATE processing_stages SET status='queued',artifact_rel=?,source_sha256=?,"
                           "base_note_updated_at=?,base_minutes_sha256=?,base_note_dir_rel=?,base_manual_revision=0,updated_at=? WHERE job_id=? AND input_version=? AND stage='summarize' AND status='blocked' AND cancel=0",
                           (rel.as_posix(),hashlib.sha256(source).hexdigest(),now,hashlib.sha256(files["minutes.md"]).hexdigest(),rel.as_posix(),now,item["job_id"],item["input_version"]))
            else:
                if not summary_baseline_matches(existing, item) or existing["dir_rel"] != expected["dir_rel"]:
                    raise ValueError("note_changed")
                db.execute("UPDATE notes SET topic=?,summary=?,dir_rel=?,files_json=?,summary_status='ready',updated_at=? WHERE id=?",
                           (topic,summary,rel.as_posix(),json.dumps(listing),now,existing["id"]))
                db.execute("UPDATE jobs SET status='done',finished_at=?,error=NULL WHERE id=?", (now,item["job_id"]))
                db.execute("UPDATE recordings SET status='done' WHERE id=?", (item["recording_id"],))
            db.execute("UPDATE processing_stages SET status='succeeded',artifact_rel=?,error=NULL,lease_token=NULL,lease_expires_at=NULL,updated_at=? WHERE id=?",
                       (rel.as_posix(),now,item["id"]))
            db.execute("INSERT INTO events(id,user_id,job_id,type,message,created_at) VALUES (?,?,?,'stage_done',?,?)",
                       (new_id("evt"),item["user_id"],item["job_id"],item["stage"],now))
            db.execute("DELETE FROM processing_artifacts WHERE path_rel=?",(rel.as_posix(),))
            from .organization import refresh_recording_classification
            refresh_recording_classification(db, settings, item["recording_id"], item["user_id"], source.decode("utf-8"))
            if item["stage"] == "summarize":
                from .recording_tasks import sync_recording_tasks
                saved_note = db.execute("SELECT id FROM notes WHERE job_id=? AND user_id=?", (item["job_id"],item["user_id"])).fetchone()
                sync_recording_tasks(db,settings,saved_note["id"],user_id=item["user_id"],transcript=source.decode("utf-8"))
        published = True
        return True
    finally:
        if not published and journal_owned:
            referenced = db.execute("SELECT 1 FROM notes WHERE dir_rel=? UNION ALL "
                                    "SELECT 1 FROM processing_stages WHERE artifact_rel=? LIMIT 1",
                                    (rel.as_posix(),rel.as_posix())).fetchone()
            if folder_owned and not referenced:
                shutil.rmtree(folder,ignore_errors=True)
            with db:
                db.execute("DELETE FROM processing_artifacts WHERE path_rel=? AND lease_token=?",(rel.as_posix(),item["lease_token"]))


def _record_outcome(db, item, result: RemoteResult) -> None:
    if result.status not in {"waiting","retry","failed","uncertain"}:
        raise ValueError("invalid_provider_status")
    if result.status == "waiting" and not (result.task_id or item["provider_task_id"]):
        result = RemoteResult("uncertain",error_code="missing_remote_task_id",retry_after=300)
    delay = min(3600,max(1,result.retry_after))
    # Error text is deliberately fixed; provider responses may embed secrets.
    with db:
        db.execute("BEGIN IMMEDIATE")
        if _fenced(db,item):
            db.execute("UPDATE processing_stages SET status=?,provider_task_id=COALESCE(?,provider_task_id),"
                       "next_poll_at=?,error=?,lease_token=NULL,lease_expires_at=NULL,updated_at=? WHERE id=?",
                       (result.status,result.task_id,iso(utcnow()+timedelta(seconds=delay)),
                        None if result.status=="waiting" else "provider_"+result.status,iso(),item["id"]))
            if result.status == "failed":
                _failed_job(db,item,iso())


def dispatch_once(settings: Settings, providers: dict[str,Provider]) -> bool:
    """One bounded submit/poll. Adapters must enforce HTTP timeouts < lease."""
    db = connect(settings.db_path)
    try:
        recover_artifacts(db,settings)
        item = _claim(db,providers)
        if not item:
            return False
        provider = providers[item["stage"]]
        try:
            if item["status"] == "polling":
                result = provider.poll(item["provider_task_id"])
            elif item["status"] == "reconciling":
                result = provider.lookup(item["idempotency_key"]) or RemoteResult("uncertain",retry_after=300)
            else:
                result = provider.submit(item["stage"],_safe_source(db,settings,item),item["idempotency_key"])
            if result.status == "succeeded":
                _publish(db,settings,item,result.text or "",result.files)
            else:
                _record_outcome(db,item,result)
        except (TimeoutError,ConnectionError):
            # A submit timeout can mean accepted remotely; reconcile instead of
            # making another potentially billable submission.
            _record_outcome(db,item,RemoteResult("waiting" if item["provider_task_id"] else "uncertain",retry_after=30))
        except Exception:
            db.rollback()
            _record_outcome(db,item,RemoteResult("failed",error_code="processing_failed"))
        return True
    finally:
        db.close()
