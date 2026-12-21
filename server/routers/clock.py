"""Authenticated observations of this server's wall clock, not a UTC authority."""
from __future__ import annotations

import re
import time
from collections.abc import Mapping

from fastapi import APIRouter, Depends, Request
from fastapi.routing import APIRoute
from starlette.exceptions import HTTPException

from ..deps import require_device


def _observation_headers(existing: Mapping[str, str] | None = None) -> dict[str, str]:
    headers = dict(existing or {})
    vary: list[str] = []
    for name in list(headers):
        if name.lower() == "vary":
            vary.extend(value.strip() for value in headers.pop(name).split(",") if value.strip())
        elif name.lower() in {"cache-control", "pragma"}:
            del headers[name]
    if not any(value.lower() == "authorization" for value in vary):
        vary.append("Authorization")
    headers.update({"Cache-Control": "no-store", "Pragma": "no-cache", "Vary": ", ".join(vary)})
    return headers


class _ClockObservationRoute(APIRoute):
    def get_route_handler(self):
        original = super().get_route_handler()

        async def handle(request: Request):
            try:
                response = await original(request)
            except HTTPException as exc:
                # Authentication can fail before the endpoint is entered.
                exc.headers = _observation_headers(exc.headers)
                raise
            response.headers.update(_observation_headers(response.headers))
            return response

        return handle


router = APIRouter(tags=["clock"], route_class=_ClockObservationRoute)
_PROBE_ID = re.compile(r"[A-Za-z0-9_-]{16,64}", flags=re.ASCII)


@router.get("/clock")
def observe_clock(request: Request, device: dict = Depends(require_device)):
    # Manual validation deliberately avoids reflecting an invalid probe in 422.
    # The ID is a random per-request nonce, never an account or recording ID.
    probes = request.query_params.getlist("probe_id")
    if len(probes) != 1 or not _PROBE_ID.fullmatch(probes[0]):
        raise HTTPException(status_code=422, detail="时间测量标识格式无效")
    return {
        "protocol_version": 1,
        "probe_id": probes[0],
        "server_epoch_ms": time.time_ns() // 1_000_000,
        "clock_source": "server_system_wall",
        "utc_verified": False,
    }
