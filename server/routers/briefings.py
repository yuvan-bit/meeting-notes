from __future__ import annotations

import re
import sqlite3
from datetime import date

from fastapi import APIRouter, Depends, HTTPException, Query

from ..daily_briefing import briefing_by_date, latest_briefing, list_briefings
from ..deps import get_db, require_device

router = APIRouter(tags=["briefings"])


@router.get("/briefings/latest")
def get_latest_briefing(
    device: dict = Depends(require_device),
    db: sqlite3.Connection = Depends(get_db),
):
    return {"briefing": latest_briefing(db)}


@router.get("/briefings")
def get_briefings(
    limit: int = Query(14, ge=1, le=30),
    device: dict = Depends(require_device),
    db: sqlite3.Connection = Depends(get_db),
):
    return {"briefings": list_briefings(db, limit)}


@router.get("/briefings/{briefing_date}")
def get_briefing(
    briefing_date: str,
    device: dict = Depends(require_device),
    db: sqlite3.Connection = Depends(get_db),
):
    if not re.fullmatch(r"\d{4}-\d{2}-\d{2}", briefing_date):
        raise HTTPException(404, "该日期暂无简报")
    try:
        if date.fromisoformat(briefing_date).isoformat() != briefing_date:
            raise ValueError()
    except ValueError:
        raise HTTPException(404, "该日期暂无简报") from None
    briefing = briefing_by_date(db, briefing_date)
    if briefing is None:
        raise HTTPException(404, "该日期暂无简报")
    return {"briefing": briefing}
