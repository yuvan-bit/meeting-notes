from __future__ import annotations

import json
from pathlib import Path

from app.cloud.agent import requeue_orphans


def _make_orphan(
    root: Path,
    job_id: str,
    duration: float = 600.0,
    stamp: str = "20261029_203457",
) -> Path:
    folder = root / f"{job_id}_{stamp}"
    folder.mkdir(parents=True)
    (folder / "audio.m4a").write_bytes(b"fake-audio")
    manifest = {
        "job_id": job_id,
        "recording_id": "rec_1",
        "recording": {"title": "测试", "duration_s": duration},
        "audio_file": "audio.m4a",
        "failures": 3,
        "last_error": "boom",
    }
    (folder / "manifest.json").write_text(
        json.dumps(manifest, ensure_ascii=False), encoding="utf-8"
    )
    return folder


def test_requeue_moves_audio_and_resets_failures(tmp_path: Path) -> None:
    orphan_dir = tmp_path / "orphaned"
    prefetch_dir = tmp_path / "prefetch"
    _make_orphan(orphan_dir, "job_aaa")

    results = requeue_orphans(
        queued_ids={"job_aaa"}, orphan_dir=orphan_dir, prefetch_dir=prefetch_dir
    )

    assert results == [
        {"job_id": "job_aaa", "status": "已放回预取队列", "duration_s": 600.0}
    ]
    manifest = json.loads(
        (prefetch_dir / "job_aaa" / "manifest.json").read_text(encoding="utf-8")
    )
    assert manifest["failures"] == 0
    assert "last_error" not in manifest
    assert manifest["requeued_at"]
    assert not any(orphan_dir.iterdir())


def test_requeue_skips_jobs_gone_from_server(tmp_path: Path) -> None:
    orphan_dir = tmp_path / "orphaned"
    prefetch_dir = tmp_path / "prefetch"
    _make_orphan(orphan_dir, "job_bbb")

    results = requeue_orphans(
        queued_ids={"job_other"}, orphan_dir=orphan_dir, prefetch_dir=prefetch_dir
    )

    assert results[0]["status"].startswith("服务器队列已无此任务")
    assert (orphan_dir / "job_bbb_20261029_203457").is_dir()
    assert not prefetch_dir.exists()


def test_requeue_dry_run_orders_by_duration_and_keeps_files(tmp_path: Path) -> None:
    orphan_dir = tmp_path / "orphaned"
    prefetch_dir = tmp_path / "prefetch"
    _make_orphan(orphan_dir, "job_long", 7200.0, "20261029_100000")
    _make_orphan(orphan_dir, "job_short", 900.0, "20261029_110000")

    results = requeue_orphans(
        orphan_dir=orphan_dir,
        prefetch_dir=prefetch_dir,
        dry_run=True,
    )

    assert [item["job_id"] for item in results] == ["job_short", "job_long"]
    assert all("演练" in item["status"] for item in results)
    assert len(list(orphan_dir.iterdir())) == 2
    assert not prefetch_dir.exists()


def test_requeue_skips_when_prefetch_already_has_job(tmp_path: Path) -> None:
    orphan_dir = tmp_path / "orphaned"
    prefetch_dir = tmp_path / "prefetch"
    _make_orphan(orphan_dir, "job_ccc")
    (prefetch_dir / "job_ccc").mkdir(parents=True)

    results = requeue_orphans(
        queued_ids={"job_ccc"}, orphan_dir=orphan_dir, prefetch_dir=prefetch_dir
    )

    assert results[0]["status"].startswith("预取队列里已有同名任务")


def test_requeue_ignores_unreadable_manifest(tmp_path: Path) -> None:
    orphan_dir = tmp_path / "orphaned"
    broken = orphan_dir / "job_ddd_20261029_120000"
    broken.mkdir(parents=True)

    results = requeue_orphans(orphan_dir=orphan_dir, prefetch_dir=tmp_path / "prefetch")

    assert results[0]["status"] == "清单无法读取"
