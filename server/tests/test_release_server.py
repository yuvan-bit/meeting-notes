"""Exercise deployment recovery on synthetic files, never operating host services."""
from __future__ import annotations

import importlib.util
from contextlib import closing
import json
import os
from pathlib import Path
import sqlite3
from types import SimpleNamespace

import pytest


@pytest.fixture
def release(tmp_path, monkeypatch):
    path = Path(__file__).resolve().parents[2] / 'deploy/release-server.py'
    spec = importlib.util.spec_from_file_location('release_server_test', path)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    for name in ('APP', 'DATA', 'ENV', 'NGINX', 'SNIPPET', 'UNITS', 'BACKUPS', 'CANDIDATES'):
        monkeypatch.setattr(module, name, tmp_path / name.lower())
    for name in ('APP', 'DATA', 'UNITS', 'BACKUPS', 'CANDIDATES'):
        getattr(module, name).mkdir()
    (module.APP / 'old.py').write_text('original program')
    (module.DATA / 'audio.bin').write_bytes(b'synthetic audio')
    with closing(sqlite3.connect(module.DATA / 'meeting.db')) as db:
        with db:
            db.execute('CREATE TABLE devices(id TEXT, owner TEXT, token_hash TEXT)')
            db.execute("INSERT INTO devices VALUES ('synthetic', 'owner-a', 'synthetic-hash')")
            db.execute('PRAGMA user_version=2')
    module.ENV.write_text('MEETING_DATA_DIR=' + str(module.DATA) + '\n')
    module.NGINX.write_text('    include /etc/nginx/snippets/galaxy-christmas-auth.conf;\n')
    calls = []
    monkeypatch.setattr(module, 'run', lambda *args, **kw: calls.append(args) or SimpleNamespace(returncode=0))
    monkeypatch.setattr(module, 'active', lambda unit: unit in (module.API, module.TIMER))
    monkeypatch.setattr(module, 'stop_writers', lambda: calls.append(('stop_writers',)))
    monkeypatch.setattr(module, 'health', lambda: None)
    module.real_restore_config = module.restore_config
    # Restore real archive content into this fixture rather than the root filesystem.
    def restore_config(folder, state):
        calls.append(('restore_config',))
    monkeypatch.setattr(module, 'restore_config', restore_config)
    module.calls = calls
    return module


def test_backup_verifies_full_files_and_owner_credentials(release):
    folder = release.BACKUPS / 'release-1'
    release.backup(folder)
    state = json.loads((folder / 'state.json').read_text())
    assert state['verified'] and state['existing_tables'] == 1
    assert (folder / 'restore-check/data/audio.bin').read_bytes() == b'synthetic audio'
    assert release.db_fingerprint(folder / 'restore-check/data/meeting.db') == release.db_fingerprint(release.DATA / 'meeting.db')
    assert ('systemctl', 'start', release.API) not in release.calls


def test_failed_backup_restarts_original_writers(release, monkeypatch):
    monkeypatch.setattr(release, 'tree_manifest', lambda *_: (_ for _ in ()).throw(OSError('synthetic failure')))
    with pytest.raises(OSError):
        release.backup(release.BACKUPS / 'release-1')
    assert ('systemctl', 'start', release.API) in release.calls
    assert ('systemctl', 'start', release.TIMER) in release.calls


@pytest.mark.skipif(os.name == 'nt', reason='Linux deployment symlink requires a Windows privilege; also run on Linux candidate')
def test_failed_migration_rolls_back_program_and_keeps_new_data(release, monkeypatch):
    folder = release.BACKUPS / 'release-1'
    release.backup(folder)
    candidate = release.CANDIDATES / 'candidate'
    candidate.mkdir()
    def failed_migration(*args, **kwargs):
        (release.DATA / 'post-migration.bin').write_bytes(b'new data must survive')
        return SimpleNamespace(returncode=1)
    monkeypatch.setattr(release.subprocess, 'run', failed_migration)
    with pytest.raises(RuntimeError, match='production_migration_failed'):
        release.activate(folder, candidate)
    assert not release.APP.is_symlink()
    assert (release.APP / 'old.py').read_text() == 'original program'
    assert (release.DATA / 'post-migration.bin').read_bytes() == b'new data must survive'
    assert json.loads((folder / 'state.json').read_text())['rolled_back'] == 'code_only'


def test_rollback_recovers_interrupted_move_before_symlink(release):
    folder = release.BACKUPS / 'release-1'
    release.backup(folder)
    state = release.load_state(folder)
    previous = release.APP.with_name('saved-program')
    state['previous_program'] = str(previous)
    release.write_state(folder, state)
    release.APP.rename(previous)
    release.rollback(folder)
    assert (release.APP / 'old.py').exists()
    assert ('systemctl', 'start', release.API) in release.calls


@pytest.mark.skipif(os.name == 'nt', reason='Production archive paths are Linux absolute paths')
def test_actual_config_archive_restores_site_and_removes_new_optional_files(release):
    folder = release.BACKUPS / 'config-roundtrip'
    original_site = release.NGINX.read_bytes()
    original_env = release.ENV.read_bytes()
    release.backup(folder)
    release.NGINX.write_text('synthetic changed site')
    release.ENV.write_text('synthetic changed environment')
    release.SNIPPET.write_text('new location')
    (release.UNITS / release.DISPATCH).write_text('new dispatcher')
    release.real_restore_config(folder, release.load_state(folder))
    assert release.NGINX.read_bytes() == original_site
    assert release.ENV.read_bytes() == original_env
    assert not release.SNIPPET.exists()
    assert not (release.UNITS / release.DISPATCH).exists()
    assert ('nginx', '-t') in release.calls
    assert ('systemctl', 'reload', 'nginx') in release.calls


def test_full_restore_preserves_displaced_new_data(release):
    folder = release.BACKUPS / 'data-roundtrip'
    release.backup(folder)
    (release.DATA / 'audio.bin').write_bytes(b'changed after release')
    (release.DATA / 'new.bin').write_bytes(b'new after release')
    release.rollback(folder, restore_data=True)
    assert (release.DATA / 'audio.bin').read_bytes() == b'synthetic audio'
    assert not (release.DATA / 'new.bin').exists()
    displaced = list(release.DATA.parent.glob('meeting-notes-displaced-*'))
    assert len(displaced) == 1
    assert (displaced[0] / 'new.bin').read_bytes() == b'new after release'
    assert release.db_fingerprint(release.DATA / 'meeting.db') == release.db_fingerprint(folder / 'restore-check/data/meeting.db')
