"""Validate an isolated SQLite backup without printing user data or credentials.

Run on a server: python verify-migration-copy.py SOURCE.db WORK_DIRECTORY.
The work directory must be new and outside the live data directory.
"""
from __future__ import annotations

import hashlib
import json
from pathlib import Path
import shutil
import sqlite3
import sys

from server.config import Settings
from server.main import create_app


def digest_rows(db, table, columns):
    names=",".join('"'+name.replace('"','""')+'"' for name in columns)
    rows=db.execute(f'SELECT {names} FROM "{table}"').fetchall()
    encoded=sorted(json.dumps(row,ensure_ascii=False,default=lambda v: bytes(v).hex()) for row in rows)
    return hashlib.sha256("\n".join(encoded).encode()).hexdigest(),len(rows)


def verify(source: Path, workspace: Path):
    source=source.resolve(strict=True)
    workspace=workspace.resolve()
    if workspace.exists() or source.parent==workspace or source.parent in workspace.parents:
        raise ValueError("Use a new directory outside live data")
    workspace.mkdir(mode=0o700,parents=True)
    original=workspace/"original.db"
    with sqlite3.connect(source.as_uri()+"?mode=ro",uri=True) as live,sqlite3.connect(original) as backup:
        live.backup(backup)
    original.chmod(0o600)
    with sqlite3.connect(original) as before:
        if before.execute("PRAGMA integrity_check").fetchone()[0]!="ok":
            raise RuntimeError("backup integrity failed")
        schema=before.execute("PRAGMA user_version").fetchone()[0]
        tables=[row[0] for row in before.execute("SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%'")]
        columns={table:[row[1] for row in before.execute(f'PRAGMA table_info("{table}")')] for table in tables}
        fingerprints={table:digest_rows(before,table,columns[table]) for table in tables}
    baseline=hashlib.sha256(original.read_bytes()).hexdigest()
    data=workspace/"migrated"
    data.mkdir(mode=0o700)
    shutil.copy2(original,data/"meeting.db")
    settings=Settings.create(data,pairing_pepper="isolated-migration-only-not-production")
    create_app(settings)
    create_app(settings)  # Migration must be repeatable. No lifespan or providers run.
    with sqlite3.connect(settings.db_path) as migrated:
        after_schema=migrated.execute("PRAGMA user_version").fetchone()[0]
        integrity=migrated.execute("PRAGMA integrity_check").fetchone()[0]
        foreign_keys=migrated.execute("PRAGMA foreign_key_check").fetchall()
        if integrity!="ok" or foreign_keys:
            raise RuntimeError("migrated database integrity failed")
        for table in tables:
            if digest_rows(migrated,table,columns[table])!=fingerprints[table]:
                raise RuntimeError("existing rows changed in "+table)
    if hashlib.sha256(original.read_bytes()).hexdigest()!=baseline:
        raise RuntimeError("backup was modified")
    restored=workspace/"restored.db"
    shutil.copy2(original,restored)
    with sqlite3.connect(restored) as db:
        assert db.execute("PRAGMA user_version").fetchone()[0]==schema
        assert db.execute("PRAGMA integrity_check").fetchone()[0]=="ok"
        for table in tables:
            assert digest_rows(db,table,columns[table])==fingerprints[table]
    print(json.dumps({"backup_integrity":"ok","source_schema":schema,"migrated_schema":after_schema,
                      "existing_tables_preserved":len(tables),"existing_rows_preserved":True,
                      "idempotent_migration":True,"backup_unchanged":True,"restored_integrity":"ok"}))


if __name__=="__main__":
    if len(sys.argv)!=3:
        raise SystemExit("usage: python -m deploy.verify-migration-copy SOURCE.db NEW_WORK_DIRECTORY")
    verify(Path(sys.argv[1]),Path(sys.argv[2]))
