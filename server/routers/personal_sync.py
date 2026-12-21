"""Only confirmed structured user data; no school authentication material."""
from __future__ import annotations

import sqlite3

from fastapi import APIRouter, Depends, Query
from fastapi.responses import JSONResponse

from ..deps import get_db, require_device
from ..personal_sync import Kind, MAX_REVISION, ObjectId, PersonalOperation, apply_operation, get_object, list_changes

router = APIRouter(prefix="/personal-sync", tags=["personal-sync"])


@router.post("/operations")
def mutate(
    payload: PersonalOperation,
    device: dict = Depends(require_device),
    db: sqlite3.Connection = Depends(get_db),
):
    status, body = apply_operation(db, device["user_id"], payload)
    return JSONResponse(status_code=status, content=body)


@router.get("")
def changes(
    since: int = Query(default=0, ge=0, le=MAX_REVISION),
    limit: int = Query(default=200, ge=1, le=200),
    cursor: str | None = Query(default=None, max_length=1024),
    kind: Kind | None = Query(default=None),
    device: dict = Depends(require_device),
    db: sqlite3.Connection = Depends(get_db),
):
    """Advance since to checkpoint_revision only after every page is applied."""
    return list_changes(db, device["user_id"], since, limit, cursor, kind)


@router.get("/objects/{kind}/{object_id}")
def current(
    kind: Kind, object_id: ObjectId,
    device: dict = Depends(require_device),
    db: sqlite3.Connection = Depends(get_db),
):
    return get_object(db, device["user_id"], kind, object_id)
