"""Durable, owner-scoped change watermarks shared by all API/worker processes."""
from __future__ import annotations

import asyncio
import sqlite3
import time
from pathlib import Path

from .db import connect

LANES = {
    "notes": ("recordings", "jobs", "notes", "events", "processing_stages"),
    "inbox": ("chat_sources", "chat_batches", "chat_messages"),
    "todos": ("todos", "todo_events"),
}
# Microseconds fit exactly in JSON/JavaScript numbers. The previous process-local
# nanosecond cursors do not; clients get one explicit refresh to reset them.
MAX_SAFE_INTEGER = 2**53 - 1
_CLOCK_SQL = "(CAST(strftime('%s','now') AS INTEGER)*1000000 + CAST(substr(strftime('%f','now'),4,3) AS INTEGER)*1000)"


def init_sync_events(path: str | Path) -> None:
    db = connect(path)
    try:
        with db:
            db.execute("""CREATE TABLE IF NOT EXISTS sync_versions (
                user_id TEXT NOT NULL, lane TEXT NOT NULL, version INTEGER NOT NULL,
                PRIMARY KEY(user_id, lane))""")
            for lane, tables in LANES.items():
                for table in tables:
                    for operation in ("INSERT", "UPDATE", "DELETE"):
                        record = "OLD" if operation == "DELETE" else "NEW"
                        db.execute(f"""CREATE TRIGGER IF NOT EXISTS sync_{table}_{operation.lower()}
                            AFTER {operation} ON {table} BEGIN
                            INSERT INTO sync_versions(user_id, lane, version)
                            VALUES ({record}.user_id, '{lane}', {_CLOCK_SQL})
                            ON CONFLICT(user_id,lane) DO UPDATE
                            SET version=MAX(sync_versions.version+1, excluded.version);
                            END""")
                    # Existing data is discoverable on first installation; subsequent
                    # process starts leave the stored watermark unchanged.
                    db.execute(f"INSERT OR IGNORE INTO sync_versions(user_id,lane,version) "
                               f"SELECT DISTINCT user_id, ?, {_CLOCK_SQL} FROM {table}", (lane,))
    finally:
        db.close()


def current_version(path: str | Path, user_id: str, lane: str) -> int:
    if lane not in LANES:
        raise ValueError("unknown sync lane")
    db = connect(path)
    try:
        row = db.execute("SELECT version FROM sync_versions WHERE user_id=? AND lane=?",
                         (user_id, lane)).fetchone()
        return int(row["version"]) if row else 0
    finally:
        db.close()


async def poll(path: str | Path, user_id: str, lane: str, since: int, wait: float) -> dict:
    deadline = time.monotonic() + max(0.0, wait)
    while True:
        version = await asyncio.to_thread(current_version, path, user_id, lane)
        reset = since > MAX_SAFE_INTEGER or since > version
        if reset or version > since or time.monotonic() >= deadline:
            return {"version": version, "changed": reset or version > since}
        # No connection/transaction is held while waiting. Polling also observes
        # writes from other processes and does not rely on an in-memory wakeup.
        await asyncio.sleep(min(0.25, max(0.0, deadline - time.monotonic())))
