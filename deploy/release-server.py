"""Root-only, reversible release for this installation. Never prints credentials.

backup DIR; activate DIR CANDIDATE; rollback-code DIR; restore-all DIR.
restore-all deliberately preserves the displaced live directory for recovery.
"""
from __future__ import annotations

import hashlib
from contextlib import closing
import json
import os
from pathlib import Path
import shlex
import shutil
import sqlite3
import subprocess
import sys
import tarfile
import time
import urllib.request

APP = Path('/opt/meeting-notes')
DATA = Path('/var/lib/meeting-notes')
ENV = Path('/etc/meeting-notes.env')
NGINX = Path('/etc/nginx/sites-available/galaxy-christmas-tree')
SNIPPET = Path('/etc/nginx/snippets/meeting-notes-location.conf')
UNITS = Path('/etc/systemd/system')
API = 'meeting-notes.service'
DISPATCH = 'meeting-notes-dispatcher.service'
TIMER = 'meeting-notes-cleanup.timer'
CLEANUP = 'meeting-notes-cleanup.service'
BACKUPS = Path('/var/backups/meeting-notes')
CANDIDATES = Path('/opt/meeting-notes-candidates')


def run(*args, check=True):
    result = subprocess.run(args, capture_output=True, text=True)
    if check and result.returncode:
        raise RuntimeError('command_failed: ' + args[0] + ' ' + args[1])
    return result


def active(unit):
    return run('systemctl', 'is-active', '--quiet', unit, check=False).returncode == 0


def stop_writers():
    run('systemctl', 'stop', TIMER)
    for unit in (CLEANUP, DISPATCH, API):
        run('systemctl', 'stop', unit, check=False)
    if any(active(unit) for unit in (CLEANUP, DISPATCH, API)):
        raise RuntimeError('writer_still_active')


def digest(path):
    h = hashlib.sha256()
    with path.open('rb') as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b''):
            h.update(chunk)
    return h.hexdigest()


def tree_manifest(root):
    return {p.relative_to(root).as_posix(): digest(p) for p in sorted(root.rglob('*'))
            if p.is_file() and p.name not in ('meeting.db-wal', 'meeting.db-shm')}


def db_fingerprint(path):
    with closing(sqlite3.connect(path.as_uri() + '?mode=ro', uri=True)) as db:
        assert db.execute('PRAGMA integrity_check').fetchone()[0] == 'ok'
        names = [r[0] for r in db.execute("SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%'")]
        result = {}
        for name in names:
            safe = name.replace('"', '""')
            rows = sorted(json.dumps(row, ensure_ascii=False, default=lambda v: bytes(v).hex())
                          for row in db.execute(f'SELECT * FROM "{safe}"'))
            result[name] = (len(rows), hashlib.sha256('\n'.join(rows).encode()).hexdigest())
        return result


def write_state(folder, state):
    temp = folder / 'state.json.tmp'
    temp.write_text(json.dumps(state, indent=2) + '\n')
    temp.chmod(0o600)
    temp.replace(folder / 'state.json')


def backup(folder):
    if folder.exists() or folder.parent != BACKUPS:
        raise ValueError('new_backup_directory_required')
    folder.mkdir(parents=True, mode=0o700)
    state = {'api_active': active(API), 'timer_active': active(TIMER),
             'dispatcher_active': active(DISPATCH), 'app_original': str(APP.resolve()),
             'app_was_symlink': APP.is_symlink(), 'verified': False}
    write_state(folder, state)
    try:
        stop_writers()
        with closing(sqlite3.connect(DATA / 'meeting.db')) as db:
            db.execute('PRAGMA wal_checkpoint(TRUNCATE)')
        manifest = tree_manifest(DATA)
        before = db_fingerprint(DATA / 'meeting.db')
        with tarfile.open(folder / 'data.tar', 'w') as archive:
            archive.add(DATA, arcname='data')
        with tarfile.open(folder / 'program.tar', 'w', dereference=True) as archive:
            archive.add(APP, arcname='program')
        files = [ENV, NGINX, SNIPPET, UNITS / API, UNITS / DISPATCH, UNITS / CLEANUP, UNITS / TIMER]
        state['config_files'] = [str(p) for p in files if p.exists()]
        with tarfile.open(folder / 'config.tar', 'w') as archive:
            for path in files:
                if path.exists():
                    archive.add(path, arcname=path.relative_to(path.anchor).as_posix())
        restored = folder / 'restore-check'
        restored.mkdir(mode=0o700)
        with tarfile.open(folder / 'data.tar') as archive:
            archive.extractall(restored, filter='data')
        assert tree_manifest(restored / 'data') == manifest, 'restored_file_hash_mismatch'
        assert db_fingerprint(restored / 'data' / 'meeting.db') == before, 'restored_database_mismatch'
        with closing(sqlite3.connect(DATA / 'meeting.db')) as db:
            old_schema = db.execute('PRAGMA user_version').fetchone()[0]
        state.update(verified=True, file_count=len(manifest), existing_tables=len(before), old_schema=old_schema)
        (folder / 'data-manifest.json').write_text(json.dumps(manifest, sort_keys=True))
        (folder / 'database-fingerprints.json').write_text(json.dumps(before, sort_keys=True))
        write_state(folder, state)
        print(json.dumps({'backup_verified': True, 'files_restored_and_hashed': len(manifest),
                          'tables_restored_and_compared': len(before), 'credentials_and_owner_rows_preserved': True}))
    finally:
        if not state['verified'] and state['api_active']:
            run('systemctl', 'start', API)
        if not state['verified'] and state['dispatcher_active']:
            run('systemctl', 'start', DISPATCH)
        if not state['verified'] and state['timer_active']:
            run('systemctl', 'start', TIMER)


def load_state(folder):
    state = json.loads((folder / 'state.json').read_text())
    if not state['verified']:
        raise ValueError('verified_backup_required')
    return state


def environment():
    env = dict(os.environ)
    for line in ENV.read_text().splitlines():
        line = line.strip()
        if not line or line.startswith('#'):
            continue
        key, value = line.split('=', 1)
        parts = shlex.split(value)
        env[key] = parts[0] if parts else ''
    return env


def health():
    for _ in range(30):
        try:
            with urllib.request.urlopen('http://127.0.0.1:8000/health', timeout=2) as response:
                if json.load(response)['ok']:
                    return
        except Exception:
            time.sleep(1)
    raise RuntimeError('health_timeout')


def restore_config(folder, state):
    with tarfile.open(folder / 'config.tar') as archive:
        archive.extractall('/', filter='data')
    for optional in (SNIPPET, UNITS / DISPATCH):
        if str(optional) not in state['config_files']:
            optional.unlink(missing_ok=True)
    run('systemctl', 'daemon-reload')
    run('nginx', '-t')
    run('systemctl', 'reload', 'nginx')


def rollback(folder, restore_data=False):
    state = load_state(folder)
    stop_writers()
    run('systemctl', 'disable', DISPATCH, check=False)
    if APP.is_symlink() or not APP.exists():
        if APP.is_symlink():
            APP.unlink()
        original = Path(state.get('previous_program', state['app_original']))
        if state['app_was_symlink']:
            APP.symlink_to(original)
        elif original.exists() and original != APP:
            original.rename(APP)
        else:
            raise RuntimeError('old_program_missing')
    if restore_data:
        # Keep all post-release writes separately; never delete the live tree.
        displaced = DATA.with_name('meeting-notes-displaced-' + str(time.time_ns()))
        DATA.rename(displaced)
        with tarfile.open(folder / 'data.tar') as archive:
            restore = folder / ('restore-' + str(time.time_ns()))
            restore.mkdir(mode=0o700)
            archive.extractall(restore, filter='data')
        (restore / 'data').rename(DATA)
        run('chown', '-R', 'meeting:meeting', str(DATA))
    restore_config(folder, state)
    if state['api_active']:
        run('systemctl', 'start', API)
        health()
    if state['dispatcher_active']:
        run('systemctl', 'enable', '--now', DISPATCH)
    if state['timer_active']:
        run('systemctl', 'start', TIMER)
    state['rolled_back'] = 'full' if restore_data else 'code_only'
    write_state(folder, state)
    print(json.dumps({'rollback': state['rolled_back'], 'health': 'ok', 'new_data_preserved': True}))


def activate(folder, candidate):
    state = load_state(folder)
    candidate = candidate.resolve(strict=True)
    if candidate.parent != CANDIDATES:
        raise ValueError('candidate_path_invalid')
    try:
        stop_writers()
        before = json.loads((folder / 'data-manifest.json').read_text())
        # A successful backup leaves writers stopped until activation.
        with closing(sqlite3.connect(DATA / 'meeting.db')) as db:
            db.execute('PRAGMA wal_checkpoint(TRUNCATE)')
        manifest = tree_manifest(DATA)
        if manifest != before:
            raise RuntimeError('data_changed_since_backup_make_new_backup')
        previous = APP.with_name('meeting-notes-previous-' + folder.name)
        if previous.exists():
            raise RuntimeError('previous_program_path_exists')
        if APP.is_symlink():
            state['previous_program'] = str(APP.resolve())
            write_state(folder, state)
            APP.unlink()
        else:
            state['previous_program'] = str(previous)
            # Persist recovery location before moving the original directory.
            write_state(folder, state)
            APP.rename(previous)
        APP.symlink_to(candidate)
        write_state(folder, state)
        env = environment()
        env['PYTHONPATH'] = str(APP)
        env['PYTHONDONTWRITEBYTECODE'] = '1'
        result = subprocess.run(['runuser', '-u', 'meeting', '--', str(APP / '.venv/bin/python'),
                                 '-c', 'from server.main import create_app;create_app();print("migration_ok")'],
                                cwd=APP, env=env, capture_output=True, text=True)
        if result.returncode:
            raise RuntimeError('production_migration_failed')
        shutil.copy2(candidate / 'deploy/systemd/meeting-notes-dispatcher.service', UNITS / DISPATCH)
        shutil.copy2(candidate / 'deploy/nginx-meeting-location.conf', SNIPPET)
        config = NGINX.read_text()
        marker = '    include /etc/nginx/snippets/galaxy-christmas-auth.conf;'
        include = '    include /etc/nginx/snippets/meeting-notes-location.conf;'
        if include not in config:
            if config.count(marker) != 1:
                raise RuntimeError('nginx_insertion_point_changed')
            NGINX.write_text(config.replace(marker, marker + '\n' + include))
        run('nginx', '-t')
        run('systemctl', 'daemon-reload')
        run('systemctl', 'start', API)
        health()
        run('systemctl', 'enable', '--now', DISPATCH)
        if not active(DISPATCH):
            raise RuntimeError('dispatcher_not_active')
        run('systemctl', 'reload', 'nginx')
        if state['timer_active']:
            run('systemctl', 'start', TIMER)
        state['activated'] = True
        write_state(folder, state)
        print(json.dumps({'activated': True, 'health': 'ok', 'dispatcher': 'active',
                          'public_prefix': '/meeting/', 'backup': str(folder)}))
    except Exception:
        rollback(folder, restore_data=False)
        raise


if __name__ == '__main__':
    if os.geteuid() != 0:
        raise SystemExit('root_required')
    os.umask(0o077)
    action, target, *rest = sys.argv[1:]
    folder = Path(target).resolve()
    if action == 'backup':
        backup(folder)
    elif action == 'activate':
        activate(folder, Path(rest[0]))
    elif action in ('rollback-code', 'restore-all'):
        rollback(folder, restore_data=action == 'restore-all')
    else:
        raise SystemExit('unknown_action')
