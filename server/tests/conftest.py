from __future__ import annotations

import hashlib
import json
from pathlib import Path

import pytest
from fastapi.testclient import TestClient

from server.config import Settings
from server.db import connect, init_db
from server.main import create_app
from server.pairing import issue_pairing_code


@pytest.fixture
def settings(tmp_path: Path) -> Settings:
    value = Settings.create(
        tmp_path / "data",
        pairing_pepper="test-pepper",
        chunk_size=4,
        max_chunk_bytes=8,
        max_upload_bytes=1024,
        audio_retention_days=30,
        email_verification_enabled=True,
        email_smtp_username="noreply@example.test",
        email_smtp_password="synthetic-test-password",
        email_sender="noreply@example.test",
        email_total_send_cap=2000,
    )
    value.ensure_dirs()
    init_db(value.db_path)
    return value


@pytest.fixture
def client(settings: Settings):
    app = create_app(settings)
    app.state.registration_test_mailbox = []

    def capture_mail(settings, recipient: str, code: str) -> None:
        app.state.registration_test_mailbox.append({"recipient": recipient, "code": code})

    app.state.registration_mailer = capture_mail
    with TestClient(app) as test_client:
        yield test_client


def make_pairing_code(settings: Settings, role: str = "phone") -> str:
    conn = connect(settings.db_path)
    try:
        # Existing integration tests exercise legacy data ownership, so mark
        # the synthetic owner as already credentialed. Production migrations
        # leave this field null and therefore cannot pair through the legacy
        # CLI route.
        with conn:
            conn.execute(
                "UPDATE users SET email='legacy-owner@example.test', "
                "password_hash='synthetic-existing-password-hash' WHERE id='legacy-owner'"
            )
        code, _ = issue_pairing_code(conn, settings, role)
        return code
    finally:
        conn.close()


def pair(
    client: TestClient,
    settings: Settings,
    role: str = "phone",
    name: str = "test-device",
    device_kind: str | None = None,
):
    code = make_pairing_code(settings, role)
    payload = {"code": code, "device_name": name, "role": role}
    if device_kind is not None:
        payload["device_kind"] = device_kind
    response = client.post("/api/v1/pair", json=payload)
    assert response.status_code == 201, response.text
    return response.json()


def auth(token: str) -> dict[str, str]:
    return {"Authorization": f"Bearer {token}"}


def request_registration_code(client: TestClient, invite_code: str, email: str) -> str:
    response = client.post("/api/v1/accounts/registration-codes", json={
        "invite_code": invite_code,
        "email": email,
    })
    assert response.status_code == 202, response.text
    matches = [
        item["code"] for item in client.app.state.registration_test_mailbox
        if item["recipient"] == email.strip().lower()
    ]
    assert matches, "synthetic mailer did not capture an eligible registration code"
    return matches[-1]


def claim_headers(client: TestClient, token: str, job_id: str) -> dict[str, str]:
    response = client.post(f"/api/v1/agent/jobs/{job_id}/claim", headers=auth(token))
    assert response.status_code == 200, response.text
    lease = response.json()
    return {**auth(token), "X-Job-Attempt": str(lease.get("attempts", 1))}


def create_recording(client: TestClient, token: str, data: bytes, **overrides):
    payload = {
        "title": "测试会议",
        "content_type": "meeting",
        "filename": "demo.m4a",
        "size_bytes": len(data),
        "sha256": hashlib.sha256(data).hexdigest(),
        "client_upload_id": "upload-1",
    }
    payload.update(overrides)
    response = client.post("/api/v1/recordings", json=payload, headers=auth(token))
    assert response.status_code == 201, response.text
    return response.json()


def upload_all_chunks(client: TestClient, token: str, recording: dict, data: bytes) -> None:
    chunk_size = recording["chunk_size"]
    for idx, offset in enumerate(range(0, len(data), chunk_size)):
        chunk = data[offset : offset + chunk_size]
        response = client.put(
            f"/api/v1/recordings/{recording['recording_id']}/chunks/{idx}",
            content=chunk,
            headers={
                **auth(token),
                "X-Chunk-SHA256": hashlib.sha256(chunk).hexdigest(),
            },
        )
        assert response.status_code == 200, response.text


def complete(client: TestClient, token: str, recording_id: str) -> dict:
    response = client.post(
        f"/api/v1/recordings/{recording_id}/complete",
        headers=auth(token),
    )
    assert response.status_code == 200, response.text
    return response.json()


def submit_result(client: TestClient, token: str, job_id: str, content_type: str = "meeting") -> dict:
    minutes = "# 课程笔记\n\n## 一句话概括\n勾股定理及其应用\n\n## 核心概念\n直角三角形成立。\n"
    meta = {
        "content_type": content_type,
        "topic": "勾股定理",
        "summary": "勾股定理及其应用",
    }
    files = [
        ("files", ("minutes.md", minutes.encode("utf-8"), "text/markdown")),
        ("files", ("transcript.md", b"# transcript\n", "text/markdown")),
        ("files", ("transcript.txt", b"transcript\n", "text/plain")),
        ("files", ("transcript.json", b"[]", "application/json")),
        ("files", ("meta.json", json.dumps(meta).encode("utf-8"), "application/json")),
    ]
    response = client.post(
        f"/api/v1/agent/jobs/{job_id}/result",
        headers=claim_headers(client, token, job_id),
        files=files,
    )
    assert response.status_code == 200, response.text
    return response.json()
