from __future__ import annotations

import pytest
from fastapi import HTTPException

from server.db import connect
from server.deps import require_device
from server.routers import clock

from .conftest import auth, pair


PROBE = "0123456789abcdef0123456789abcdef"
URL = "/api/v1/clock"


def assert_private_observation(response):
    assert response.headers["cache-control"] == "no-store"
    assert response.headers["pragma"] == "no-cache"
    assert "authorization" in {value.strip().lower() for value in response.headers["vary"].split(",")}


def test_clock_returns_fresh_unverified_system_observation_after_authentication(client, settings, monkeypatch):
    device = pair(client, settings)
    values = iter([1_800_000_000_123_999_999, 1_800_000_000_456_000_001])
    monkeypatch.setattr(clock.time, "time_ns", lambda: next(values))
    for expected in [1_800_000_000_123, 1_800_000_000_456]:
        response = client.get(URL, params={"probe_id": PROBE}, headers=auth(device["token"]))
        assert response.status_code == 200, response.text
        assert response.json() == {
            "protocol_version": 1, "probe_id": PROBE, "server_epoch_ms": expected,
            "clock_source": "server_system_wall", "utc_verified": False,
        }
        assert_private_observation(response)


@pytest.mark.parametrize("token", [None, "synthetic-invalid-token"])
def test_clock_requires_authentication_without_sampling_the_clock(client, monkeypatch, token):
    def unexpected_clock_read():
        pytest.fail("Unauthorized request sampled the server clock")
    monkeypatch.setattr(clock.time, "time_ns", unexpected_clock_read)
    response = client.get(URL, params={"probe_id": PROBE}, headers=auth(token) if token else {})
    assert response.status_code == 401
    assert response.headers["www-authenticate"] == "Bearer"
    assert_private_observation(response)


@pytest.mark.parametrize("disabled", [False, True])
def test_clock_rejects_revoked_device_or_disabled_owner(client, settings, disabled):
    device = pair(client, settings)
    db = connect(settings.db_path)
    try:
        with db:
            if disabled:
                db.execute("UPDATE users SET disabled=1 WHERE id=(SELECT user_id FROM devices WHERE id=?)", (device["device_id"],))
            else:
                db.execute("UPDATE devices SET revoked=1 WHERE id=?", (device["device_id"],))
    finally:
        db.close()
    response = client.get(URL, params={"probe_id": PROBE}, headers=auth(device["token"]))
    assert response.status_code == 401
    assert_private_observation(response)


def test_clock_retains_forbidden_dependency_decision_and_cache_headers(client):
    def denied():
        raise HTTPException(403, "synthetic-denied", headers={"Vary": "Accept-Language"})
    client.app.dependency_overrides[require_device] = denied
    try:
        response = client.get(URL, params={"probe_id": PROBE})
    finally:
        client.app.dependency_overrides.pop(require_device, None)
    assert response.status_code == 403
    assert_private_observation(response)
    assert "accept-language" in response.headers["vary"].lower()


@pytest.mark.parametrize("params", [
    {}, {"probe_id": ""}, {"probe_id": "short"}, {"probe_id": "x" * 65},
    {"probe_id": "含中文-synthetic-probe"}, {"probe_id": "invalid/probe/with/private-material"},
    [("probe_id", PROBE), ("probe_id", PROBE)],
])
def test_clock_probe_validation_is_fixed_and_never_reflects_input(client, settings, params):
    device = pair(client, settings)
    response = client.get(URL, params=params, headers=auth(device["token"]))
    assert response.status_code == 422
    assert response.json() == {"detail": "时间测量标识格式无效"}
    assert_private_observation(response)


@pytest.mark.parametrize("probe", ["a" * 16, "_" * 64, "synthetic-id-0123456789"])
def test_clock_accepts_bounded_ascii_nonce(client, settings, probe):
    device = pair(client, settings)
    response = client.get(URL, params={"probe_id": probe}, headers=auth(device["token"]))
    assert response.status_code == 200, response.text
    assert response.json()["probe_id"] == probe
    assert_private_observation(response)


def test_invalid_unauthenticated_probe_does_not_bypass_authentication(client):
    response = client.get(URL, params={"probe_id": "synthetic-private-invalid-value/"})
    assert response.status_code == 401
    assert "synthetic-private" not in response.text
    assert_private_observation(response)
