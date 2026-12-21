from __future__ import annotations

import sqlite3
from datetime import datetime, timezone
from pathlib import Path
import re
import secrets

LEGACY_USER_ID = "legacy-owner"
_NUMERIC_USER_ID = re.compile(r"^[0-9]+$")


def is_numeric_user_id(value: object) -> bool:
    """Return whether *value* is a valid ordinary user identifier.

    ``legacy-owner`` is deliberately kept outside this predicate.  It is a
    compatibility owner for data created before account registration existed,
    rather than an identifier that can be assigned to a new account.
    """
    return isinstance(value, str) and bool(_NUMERIC_USER_ID.fullmatch(value))


def validate_user_id(value: str, *, allow_legacy: bool = True) -> str:
    """Validate an owner ID at service boundaries.

    Ordinary users must use digits only.  The one historical owner sentinel is
    accepted where a route still needs to read or claim pre-account data.
    """
    if allow_legacy and value == LEGACY_USER_ID:
        return value
    if not is_numeric_user_id(value):
        raise ValueError("普通用户ID必须为纯数字")
    return value


def next_user_id(conn: sqlite3.Connection) -> str:
    """Allocate a fixed-width, unpredictable numeric user ID.

    Registration/migration holds a write transaction while calling this
    helper. Collision checks remain authoritative even though the 15-digit
    space makes collisions unlikely. IDs stay text in SQLite for compatibility.
    """
    for _ in range(128):
        candidate = str(secrets.randbelow(900_000_000_000_000) + 100_000_000_000_000)
        if not conn.execute("SELECT 1 FROM users WHERE id=?", (candidate,)).fetchone():
            return candidate
    raise RuntimeError("无法分配新的数字用户ID")


def reassign_user_owner(conn: sqlite3.Connection, old_id: str, new_id: str) -> None:
    """Move an existing user's ownership key and all owner-scoped rows.

    The caller must hold a write transaction and ensure ``new_id`` is unused.
    This is used both by database migration and when a legacy owner becomes an
    ordinary registered account.
    """
    tables = _tables_with_user_id(conn)
    conn.execute("PRAGMA defer_foreign_keys=ON")
    conn.execute("UPDATE users SET id=? WHERE id=?", (new_id, old_id))
    for table in tables:
        conn.execute(f"UPDATE {table} SET user_id=? WHERE user_id=?", (new_id, old_id))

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

ACCOUNT_SCHEMA = """
CREATE TABLE IF NOT EXISTS users (
    id TEXT PRIMARY KEY,
    username TEXT UNIQUE,
    email TEXT UNIQUE,
    password_hash TEXT,
    display_name TEXT NOT NULL,
    created_at TEXT NOT NULL,
    email_verified_at TEXT,
    disabled INTEGER NOT NULL DEFAULT 0
);
CREATE TABLE IF NOT EXISTS user_profiles (
    user_id TEXT PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
    nickname TEXT NOT NULL,
    avatar_id TEXT,
    grade TEXT,
    updated_at TEXT NOT NULL
);
CREATE TABLE IF NOT EXISTS account_invites (
    id TEXT PRIMARY KEY,
    token_hash TEXT NOT NULL UNIQUE,
    expires_at TEXT NOT NULL,
    created_at TEXT NOT NULL,
    used_at TEXT,
    revoked_at TEXT,
    invited_email TEXT,
    user_id TEXT REFERENCES users(id),
    max_uses INTEGER NOT NULL DEFAULT 1,
    used_count INTEGER NOT NULL DEFAULT 0,
    note TEXT,
    creator_user_id TEXT REFERENCES users(id)
);
CREATE TABLE IF NOT EXISTS account_invite_uses (
    id TEXT PRIMARY KEY,
    invite_id TEXT NOT NULL REFERENCES account_invites(id),
    user_id TEXT NOT NULL REFERENCES users(id),
    email_hash TEXT NOT NULL,
    used_at TEXT NOT NULL,
    UNIQUE(invite_id, user_id)
);
CREATE INDEX IF NOT EXISTS idx_account_invite_uses_invite
    ON account_invite_uses(invite_id);
CREATE TABLE IF NOT EXISTS user_sessions (
    id TEXT PRIMARY KEY,
    user_id TEXT NOT NULL REFERENCES users(id),
    token_hash TEXT NOT NULL UNIQUE,
    created_at TEXT NOT NULL,
    expires_at TEXT NOT NULL,
    revoked INTEGER NOT NULL DEFAULT 0
);
CREATE INDEX IF NOT EXISTS idx_user_sessions_user ON user_sessions(user_id, revoked);
CREATE TABLE IF NOT EXISTS registration_email_challenges (
    email_hash TEXT PRIMARY KEY,
    invite_hash TEXT NOT NULL,
    code_hash TEXT NOT NULL,
    created_at TEXT NOT NULL,
    expires_at TEXT NOT NULL,
    sent_at TEXT,
    status TEXT NOT NULL CHECK(status IN ('pending','sent','failed')),
    attempt_count INTEGER NOT NULL DEFAULT 0,
    consumed_at TEXT
);
CREATE INDEX IF NOT EXISTS idx_registration_challenges_expiry
    ON registration_email_challenges(expires_at, consumed_at);
CREATE TABLE IF NOT EXISTS registration_email_send_events (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    recipient_hash TEXT NOT NULL,
    source_hash TEXT NOT NULL,
    created_at TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_registration_email_recipient_time
    ON registration_email_send_events(recipient_hash, created_at);
CREATE INDEX IF NOT EXISTS idx_registration_email_source_time
    ON registration_email_send_events(source_hash, created_at);
"""

# Additive columns preserve existing file paths, IDs and device token hashes.
# The old single-user inserts remain compatible; new routes always set owner.
TENANT_PARENTS = {
    "devices": None,
    "pairing_codes": None,
    "recordings": ("devices", "device_id"),
    "recording_chunks": ("recordings", "recording_id"),
    "jobs": ("recordings", "recording_id"),
    "notes": ("jobs", "job_id"),
    "events": ("jobs", "job_id"),
    "device_settings": ("devices", "device_id"),
    "device_health": ("devices", "device_id"),
    "chat_sources": None,
    "chat_batches": ("devices", "device_id"),
    "chat_messages": ("chat_batches", "batch_id"),
    "todos": ("devices", "created_by_device_id"),
    "todo_message_refs": ("todos", "todo_id"),
    "todo_events": ("todos", "todo_id"),
}


def _columns(conn: sqlite3.Connection, table: str) -> set[str]:
    return {row["name"] for row in conn.execute(f"PRAGMA table_info({table})")}


def _tables_with_user_id(conn: sqlite3.Connection) -> list[str]:
    tables: list[str] = []
    for row in conn.execute(
        "SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%'"
    ):
        name = row["name"]
        if name != "users" and "user_id" in _columns(conn, name):
            tables.append(name)
    return tables


def _migrate_ordinary_user_ids(conn: sqlite3.Connection) -> None:
    """Convert pre-account owner IDs to numeric IDs in place.

    ``legacy-owner`` is the sole compatibility sentinel and remains stable so
    old recordings can still be claimed.  Any other existing user row is an
    ordinary account and receives a fresh numeric ID.  User-scoped rows are
    updated in the same transaction, including tables created by optional
    feature modules when an existing database already contains them.
    """
    rows = conn.execute(
        "SELECT id FROM users WHERE id<>? AND ("
        "id IS NULL OR id NOT GLOB '[0-9]*' OR id GLOB '*[^0-9]*'"
        ") ORDER BY created_at, id",
        (LEGACY_USER_ID,),
    ).fetchall()
    if not rows:
        return
    for row in rows:
        old_id = row["id"]
        new_id = next_user_id(conn)
        reassign_user_owner(conn, old_id, new_id)


def _migrate_tenants(conn: sqlite3.Connection) -> None:
    now = datetime.now(timezone.utc).isoformat().replace("+00:00", "Z")
    conn.execute(
        "INSERT OR IGNORE INTO users(id, display_name, created_at) VALUES (?, ?, ?)",
        (LEGACY_USER_ID, "原用户", now),
    )
    for table, parent in TENANT_PARENTS.items():
        if "user_id" not in _columns(conn, table):
            conn.execute(f"ALTER TABLE {table} ADD COLUMN user_id TEXT NOT NULL DEFAULT '{LEGACY_USER_ID}'")
            if parent is not None:
                parent_table, key = parent
                conn.execute(
                    f"UPDATE {table} SET user_id=COALESCE("
                    f"(SELECT user_id FROM {parent_table} WHERE id={table}.{key}), ?)",
                    (LEGACY_USER_ID,),
                )
            if table == "todos":
                conn.execute(
                    "UPDATE todos SET user_id=COALESCE("
                    "(SELECT user_id FROM devices WHERE id=todos.created_by_device_id),"
                    "(SELECT user_id FROM chat_batches WHERE id=todos.batch_id),"
                    "(SELECT user_id FROM chat_sources WHERE id=todos.source_id), ?)",
                    (LEGACY_USER_ID,),
                )
        conn.execute(f"CREATE INDEX IF NOT EXISTS idx_{table}_user ON {table}(user_id)")
    # The old global title uniqueness would merge same-named conversations.
    conn.execute("DROP INDEX IF EXISTS idx_chat_sources_key")
    conn.execute(
        "CREATE UNIQUE INDEX idx_chat_sources_key "
        "ON chat_sources(user_id, provider, app, normalized_title)"
    )
    for name in ("upload_updated_at", "assembly_token", "assembly_started_at"):
        if name not in _columns(conn, "recordings"):
            conn.execute(f"ALTER TABLE recordings ADD COLUMN {name} TEXT")
            if name == "upload_updated_at":
                conn.execute("UPDATE recordings SET upload_updated_at=created_at")
    # Account identity and profile columns are additive so existing databases
    # retain their user IDs, sessions and device ownership.
    for name, declaration in (("email", "TEXT"), ("email_verified_at", "TEXT")):
        if name not in _columns(conn, "users"):
            conn.execute(f"ALTER TABLE users ADD COLUMN {name} {declaration}")
    for name in ("revoked_at", "invited_email"):
        if name not in _columns(conn, "account_invites"):
            conn.execute(f"ALTER TABLE account_invites ADD COLUMN {name} TEXT")
    invite_columns = _columns(conn, "account_invites")
    if "max_uses" not in invite_columns:
        conn.execute("ALTER TABLE account_invites ADD COLUMN max_uses INTEGER NOT NULL DEFAULT 1")
    if "used_count" not in invite_columns:
        conn.execute("ALTER TABLE account_invites ADD COLUMN used_count INTEGER NOT NULL DEFAULT 0")
        conn.execute(
            "UPDATE account_invites SET used_count=CASE WHEN used_at IS NOT NULL THEN 1 ELSE 0 END"
        )
    for name in ("note", "creator_user_id"):
        if name not in invite_columns:
            conn.execute(f"ALTER TABLE account_invites ADD COLUMN {name} TEXT")
    conn.execute(
        "CREATE INDEX IF NOT EXISTS idx_account_invites_creator "
        "ON account_invites(creator_user_id, created_at)"
    )
    for name in ("school", "avatar_asset_id"):
        if name not in _columns(conn, "user_profiles"):
            conn.execute(f"ALTER TABLE user_profiles ADD COLUMN {name} TEXT")
    for name in ("source_note_id", "prominence_started_at", "prominence_cancelled_at", "due_timezone"):
        if name not in _columns(conn, "todos"):
            conn.execute(f"ALTER TABLE todos ADD COLUMN {name} TEXT")
    conn.execute("CREATE UNIQUE INDEX IF NOT EXISTS idx_users_email ON users(email)")
    _migrate_ordinary_user_ids(conn)
    conn.execute(
        "INSERT OR IGNORE INTO user_profiles(user_id, nickname, avatar_id, grade, updated_at) "
        "SELECT id, display_name, NULL, NULL, created_at FROM users"
    )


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
        conn.executescript(ACCOUNT_SCHEMA)
        conn.execute("BEGIN IMMEDIATE")
        if "summary_status" not in {row["name"] for row in conn.execute("PRAGMA table_info(notes)")}:
            conn.execute("ALTER TABLE notes ADD COLUMN summary_status TEXT NOT NULL DEFAULT 'ready'")
        _migrate_tenants(conn)
        conn.execute("PRAGMA user_version=6")
        conn.commit()
    finally:
        conn.close()
