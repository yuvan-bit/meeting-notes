from __future__ import annotations

import pytest


@pytest.mark.parametrize("path,payload,secrets", [
    ("/api/v1/accounts/register", {
        "email": "synthetic.user@example.test", "password": "tinySecret",
        "invite_code": "synthetic-invitation-value", "display_name": "Synthetic",
    }, ["tinySecret", "synthetic-invitation-value"]),
    ("/api/v1/accounts/login", {
        "email": "synthetic.user@example.test", "password": "largeSyntheticSecret" * 20,
    }, ["largeSyntheticSecret"]),
    ("/api/v1/pair", {
        "code": "private-one-use-code" * 100, "device_name": "Synthetic",
    }, ["private-one-use-code"]),
])
def test_credential_validation_never_echoes_rejected_values(client,path,payload,secrets):
    response=client.post(path,json=payload)
    assert response.status_code==422
    assert isinstance(response.json()["detail"],str)
    for secret in secrets:
        assert secret not in response.text
    assert "input" not in response.json()
