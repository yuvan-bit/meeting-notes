"""Bounded confirmed whole-semester publications; no school session material."""
from __future__ import annotations

import json
import sqlite3

from fastapi import APIRouter, Depends, HTTPException, Path, Query, Request
from fastapi.responses import JSONResponse
from pydantic import ValidationError
from starlette.concurrency import run_in_threadpool

from ..deps import get_db, require_device
from ..personal_semesters import (
    MAX_REQUEST_BYTES, SemesterPublication, get_publication, list_publications, publish_semester,
)
from ..personal_sync import MAX_REVISION, ObjectId

router = APIRouter(prefix="/personal-semesters", tags=["personal-semesters"])


async def _read_publication(request: Request, semester_id: str) -> SemesterPublication:
    length = request.headers.get("content-length")
    if length is not None:
        try:
            declared = int(length)
        except ValueError as exc:
            raise HTTPException(status_code=400, detail="无效的学期发布请求") from exc
        if declared < 0:
            raise HTTPException(status_code=400, detail="无效的学期发布请求")
        if declared > MAX_REQUEST_BYTES:
            raise HTTPException(status_code=413, detail="整学期发布最多 2 MiB")
    body = bytearray()
    async for chunk in request.stream():
        if len(body) + len(chunk) > MAX_REQUEST_BYTES:
            raise HTTPException(status_code=413, detail="整学期发布最多 2 MiB")
        body.extend(chunk)
    try:
        payload = SemesterPublication.model_validate(json.loads(body))
        payload.validate_semester_id(semester_id)
        return payload
    except (ValueError, TypeError, RecursionError, ValidationError) as exc:
        # Never return Pydantic's input/context fields or fragments of private imports.
        raise HTTPException(status_code=422, detail="学期发布格式无效，请核对已确认的完整课表") from exc


@router.post("/{semester_id}/publications")
async def publish(
    semester_id: ObjectId, request: Request,
    device: dict = Depends(require_device), db: sqlite3.Connection = Depends(get_db),
):
    payload = await _read_publication(request, semester_id)
    status, body = await run_in_threadpool(publish_semester, db, device["user_id"], semester_id, payload)
    headers = {"ETag": '"' + body["snapshot"]["etag"] + '"'} if status == 200 else None
    return JSONResponse(status_code=status, content=body, headers=headers)


@router.get("")
def headers(
    limit: int = Query(default=100, ge=1, le=100),
    cursor: str | None = Query(default=None, min_length=1, max_length=1024),
    device: dict = Depends(require_device), db: sqlite3.Connection = Depends(get_db),
):
    return list_publications(db, device["user_id"], limit, cursor)


def _snapshot_response(snapshot: dict) -> JSONResponse:
    return JSONResponse(content=snapshot, headers={"ETag": '"' + snapshot["etag"] + '"'})


@router.get("/{semester_id}")
def latest(
    semester_id: ObjectId,
    device: dict = Depends(require_device), db: sqlite3.Connection = Depends(get_db),
):
    return _snapshot_response(get_publication(db, device["user_id"], semester_id))


@router.get("/{semester_id}/publications/{revision}")
def historical(
    semester_id: ObjectId, revision: int = Path(ge=1, le=MAX_REVISION),
    device: dict = Depends(require_device), db: sqlite3.Connection = Depends(get_db),
):
    return _snapshot_response(get_publication(db, device["user_id"], semester_id, revision))
