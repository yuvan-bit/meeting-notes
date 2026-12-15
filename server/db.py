from __future__ import annotations

import sqlite3
from pathlib import Path

SCHEMA = """
CREATE TABLE IF NOT EXISTS devices (
    id TEXT PRIMARY KEY,
    name TEXT NOT NULL,
    role TEXT NOT NULL CHECK (role IN ('phone', 'pc')),
    token_hash TEXT NOT NULL UNIQUE,
    created_at TEXT NOT NULL,
    last_seen_at TEXT,
    revoked INTEGER NOT NULL DEFAULT 0
);

CREATE TABLE IF NOT EXISTS pairing_codes (
    id TEXT PRIMARY KEY,
    code_hash TEXT NOT NULL,
    role TEXT NOT NULL CHECK (role IN ('phone', 'pc')),
    expires_at TEXT NOT NULL,
    used_at TEXT,
    created_at TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_pairing_codes_hash ON pairing_codes(code_hash);

CREATE TABLE IF NOT EXISTS recordings (
    id TEXT PRIMARY KEY,
    device_id TEXT NOT NULL,
    title TEXT NOT NULL,
    content_type TEXT NOT NULL DEFAULT 'auto',
    original_filename TEXT NOT NULL,
    client_upload_id TEXT,
    size_bytes INTEGER NOT NULL,
    sha256 TEXT NOT NULL,
    duration_s REAL,
    status TEXT NOT NULL DEFAULT 'uploading',
    audio_path TEXT,
    chunk_size INTEGER NOT NULL,
    total_chunks INTEGER NOT NULL,
    created_at TEXT NOT NULL,
    uploaded_at TEXT,
    pinned INTEGER NOT NULL DEFAULT 0,
    audio_deleted_at TEXT,
    FOREIGN KEY (device_id) REFERENCES devices(id)
);
CREATE UNIQUE INDEX IF NOT EXISTS idx_recordings_client_upload
    ON recordings(device_id, client_upload_id);
CREATE INDEX IF NOT EXISTS idx_recordings_created ON recordings(created_at);
CREATE INDEX IF NOT EXISTS idx_recordings_status ON recordings(status);

CREATE TABLE IF NOT EXISTS recording_chunks (
    recording_id TEXT NOT NULL,
    idx INTEGER NOT NULL,
    size_bytes INTEGER NOT NULL,
    sha256 TEXT NOT NULL,
    path TEXT NOT NULL,
    created_at TEXT NOT NULL,
    PRIMARY KEY (recording_id, idx),
    FOREIGN KEY (recording_id) REFERENCES recordings(id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS jobs (
    id TEXT PRIMARY KEY,
    recording_id TEXT NOT NULL UNIQUE,
    status TEXT NOT NULL DEFAULT 'queued',
    attempts INTEGER NOT NULL DEFAULT 0,
    lease_owner TEXT,
    lease_expires_at TEXT,
    last_heartbeat_at TEXT,
    error TEXT,
    created_at TEXT NOT NULL,
    started_at TEXT,
    finished_at TEXT,
    FOREIGN KEY (recording_id) REFERENCES recordings(id)
);
CREATE INDEX IF NOT EXISTS idx_jobs_status_created ON jobs(status, created_at);
CREATE INDEX IF NOT EXISTS idx_jobs_lease ON jobs(status, lease_expires_at);

CREATE TABLE IF NOT EXISTS notes (
    id TEXT PRIMARY KEY,
    job_id TEXT NOT NULL UNIQUE,
    content_type TEXT NOT NULL,
    topic TEXT NOT NULL,
    summary TEXT,
    summary_status TEXT NOT NULL DEFAULT 'ready',
    dir_rel TEXT NOT NULL,
    files_json TEXT NOT NULL,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    FOREIGN KEY (job_id) REFERENCES jobs(id)
);
CREATE INDEX IF NOT EXISTS idx_notes_created ON notes(created_at);

CREATE TABLE IF NOT EXISTS events (
    id TEXT PRIMARY KEY,
    job_id TEXT,
    type TEXT NOT NULL,
    message TEXT,
    created_at TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_events_job ON events(job_id, created_at);

CREATE TABLE IF NOT EXISTS device_settings (
    device_id TEXT PRIMARY KEY,
    kind TEXT NOT NULL DEFAULT 'main' CHECK (kind IN ('main','capture','pc')),
    digest_enabled INTEGER NOT NULL DEFAULT 1,
    capture_enabled INTEGER NOT NULL DEFAULT 1,
    updated_at TEXT NOT NULL,
    FOREIGN KEY (device_id) REFERENCES devices(id)
);

CREATE TABLE IF NOT EXISTS device_health (
    device_id TEXT PRIMARY KEY,
    last_seen_at TEXT NOT NULL,
    notification_access INTEGER,
    accessibility_enabled INTEGER,
    battery_optimized INTEGER,
    tailscale_connected INTEGER,
    pending_uploads INTEGER NOT NULL DEFAULT 0,
    last_capture_at TEXT,
    pc_online INTEGER,
    ollama_ok INTEGER,
    model TEXT,
    queue_depth INTEGER,
    note TEXT,
    FOREIGN KEY (device_id) REFERENCES devices(id)
);

CREATE TABLE IF NOT EXISTS chat_sources (
    id TEXT PRIMARY KEY,
    provider TEXT NOT NULL DEFAULT 'android_notifications'
        CHECK (provider IN ('android_notifications','manual','wecom_archive')),
    app TEXT NOT NULL CHECK (app IN ('wechat','wecom')),
    external_id TEXT,
    title TEXT NOT NULL,
    normalized_title TEXT NOT NULL,
    aliases_json TEXT NOT NULL DEFAULT '[]',
    enabled INTEGER NOT NULL DEFAULT 1,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL
);
CREATE UNIQUE INDEX IF NOT EXISTS idx_chat_sources_key
    ON chat_sources(provider, app, normalized_title);
CREATE INDEX IF NOT EXISTS idx_chat_sources_enabled ON chat_sources(enabled);

CREATE TABLE IF NOT EXISTS chat_batches (
    id TEXT PRIMARY KEY,
    device_id TEXT NOT NULL,
    client_batch_id TEXT NOT NULL,
    provider TEXT NOT NULL DEFAULT 'android_notifications',
    status TEXT NOT NULL DEFAULT 'queued'
        CHECK (status IN ('queued','processing','done','failed','expired')),
    message_count INTEGER NOT NULL DEFAULT 0,
    char_count INTEGER NOT NULL DEFAULT 0,
    captured_from TEXT,
    captured_to TEXT,
    attempts INTEGER NOT NULL DEFAULT 0,
    lease_owner TEXT,
    lease_expires_at TEXT,
    error TEXT,
    todos_created INTEGER NOT NULL DEFAULT 0,
    created_at TEXT NOT NULL,
    started_at TEXT,
    finished_at TEXT,
    UNIQUE(device_id, client_batch_id),
    FOREIGN KEY (device_id) REFERENCES devices(id)
);
CREATE INDEX IF NOT EXISTS idx_chat_batches_status
    ON chat_batches(status, created_at);
CREATE INDEX IF NOT EXISTS idx_chat_batches_device_created
    ON chat_batches(device_id, created_at);

CREATE TABLE IF NOT EXISTS chat_messages (
    id TEXT PRIMARY KEY,
    batch_id TEXT NOT NULL,
    source_id TEXT NOT NULL,
    device_id TEXT NOT NULL,
    app TEXT NOT NULL,
    conversation_title TEXT NOT NULL,
    sender TEXT,
    text TEXT NOT NULL,
    posted_at TEXT,
    posted_at_source TEXT,
    captured_at TEXT NOT NULL,
    client_msg_id TEXT,
    content_hash TEXT NOT NULL,
    capture_method TEXT NOT NULL DEFAULT 'notification'
        CHECK (capture_method IN ('notification','ocr','manual','archive')),
    fidelity TEXT NOT NULL DEFAULT 'medium'
        CHECK (fidelity IN ('high','medium','low')),
    possibly_truncated INTEGER NOT NULL DEFAULT 0,
    created_at TEXT NOT NULL,
    FOREIGN KEY (batch_id) REFERENCES chat_batches(id) ON DELETE CASCADE,
    FOREIGN KEY (source_id) REFERENCES chat_sources(id)
);
CREATE INDEX IF NOT EXISTS idx_chat_messages_source_time
    ON chat_messages(source_id, captured_at);
CREATE INDEX IF NOT EXISTS idx_chat_messages_batch
    ON chat_messages(batch_id);
CREATE INDEX IF NOT EXISTS idx_chat_messages_device_msg
    ON chat_messages(device_id, client_msg_id);

CREATE TABLE IF NOT EXISTS todos (
    id TEXT PRIMARY KEY,
    source_id TEXT,
    batch_id TEXT,
    created_by_device_id TEXT,
    title TEXT NOT NULL,
    detail TEXT NOT NULL DEFAULT '',
    assignee TEXT NOT NULL DEFAULT 'me'
        CHECK (assignee IN ('me','other','unknown')),
    assignee_name TEXT,
    for_me INTEGER NOT NULL DEFAULT 1,
    owner_confidence REAL NOT NULL DEFAULT 1.0,
    due_at TEXT,
    due_date TEXT,
    due_text TEXT NOT NULL DEFAULT '',
    due_precision TEXT NOT NULL DEFAULT 'none'
        CHECK (due_precision IN ('datetime','date','none')),
    due_inferred INTEGER NOT NULL DEFAULT 0,
    recurrence TEXT,
    priority TEXT NOT NULL DEFAULT 'normal'
        CHECK (priority IN ('low','normal','high')),
    status TEXT NOT NULL DEFAULT 'open'
        CHECK (status IN ('suggested','open','done','dismissed','cancelled')),
    suggested_done INTEGER NOT NULL DEFAULT 0,
    confidence REAL NOT NULL DEFAULT 1.0,
    evidence TEXT NOT NULL DEFAULT '',
    dedupe_key TEXT,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    completed_at TEXT,
    deleted_at TEXT,
    FOREIGN KEY (source_id) REFERENCES chat_sources(id),
    FOREIGN KEY (batch_id) REFERENCES chat_batches(id)
);
CREATE INDEX IF NOT EXISTS idx_todos_status_due_at ON todos(status, due_at);
CREATE INDEX IF NOT EXISTS idx_todos_status_due_date ON todos(status, due_date);
CREATE INDEX IF NOT EXISTS idx_todos_updated ON todos(updated_at);
CREATE INDEX IF NOT EXISTS idx_todos_source_status ON todos(source_id, status);
CREATE INDEX IF NOT EXISTS idx_todos_dedupe ON todos(source_id, dedupe_key);

-- The phone can submit a task before the corresponding batch arrives. Keep only
-- opaque message IDs here, even when the 24-hour raw message cache expires.
CREATE TABLE IF NOT EXISTS todo_message_refs (
    device_id TEXT NOT NULL,
    client_msg_id TEXT NOT NULL,
    todo_id TEXT NOT NULL REFERENCES todos(id) ON DELETE CASCADE,
    PRIMARY KEY (device_id, client_msg_id, todo_id)
);
CREATE INDEX IF NOT EXISTS idx_todo_message_refs_todo ON todo_message_refs(todo_id);

CREATE TABLE IF NOT EXISTS todo_events (
    id TEXT PRIMARY KEY,
    todo_id TEXT NOT NULL,
    batch_id TEXT,
    type TEXT NOT NULL,
    message TEXT,
    created_at TEXT NOT NULL,
    FOREIGN KEY (todo_id) REFERENCES todos(id) ON DELETE CASCADE
);
CREATE INDEX IF NOT EXISTS idx_todo_events_todo ON todo_events(todo_id, created_at);
"""


def connect(path: str | Path) -> sqlite3.Connection:
    conn = sqlite3.connect(str(path), timeout=30, check_same_thread=False)
    conn.row_factory = sqlite3.Row
    conn.execute("PRAGMA journal_mode=WAL")
    conn.execute("PRAGMA synchronous=NORMAL")
    conn.execute("PRAGMA foreign_keys=ON")
    conn.execute("PRAGMA busy_timeout=30000")
    return conn


def init_db(path: str | Path) -> None:
    Path(path).parent.mkdir(parents=True, exist_ok=True)
    conn = connect(path)
    try:
        conn.executescript(SCHEMA)
        if "summary_status" not in {row["name"] for row in conn.execute("PRAGMA table_info(notes)")}:
            conn.execute("ALTER TABLE notes ADD COLUMN summary_status TEXT NOT NULL DEFAULT 'ready'")
        conn.execute("PRAGMA user_version=2")
        conn.commit()
    finally:
        conn.close()
