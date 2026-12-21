from __future__ import annotations

import sqlite3

from fastapi import APIRouter, BackgroundTasks, Depends, HTTPException, Request, Response

from ..accounts import (
    InviteQuotaExceeded,
    authenticate_account,
    create_session,
    create_user_invite,
    creator_invite_summary,
    list_creator_invites,
    register_account,
    revoke_invite_for_creator,
)
from ..account_profile import AccountProfilePatch, AccountRegister
from ..chat_common import ensure_device_settings
from ..config import Settings
from ..deps import get_db, get_settings, require_account, require_device
from ..pairing import consume_pairing_code, create_device, issue_pairing_code
from ..email_verification import (
    deliver_registration_code,
    EmailVerificationDisabled,
    GENERIC_REGISTRATION_MESSAGE,
    request_registration_code,
)
from ..schemas import AccountLogin, AccountPairingCode, PairRequest, RegistrationCodeRequest
from ..security import PasswordHashBusy
from ..utils import iso

router = APIRouter(tags=["auth"])


@router.post("/pair", status_code=201)
def pair(
    payload: PairRequest,
    request: Request,
    db: sqlite3.Connection = Depends(get_db),
    settings: Settings = Depends(get_settings),
):
    limiter = request.app.state.pair_limiter
    client_key = request.client.host if request.client else "unknown"
    if not limiter.allow(client_key):
        raise HTTPException(status_code=429, detail="尝试过于频繁，请稍后重试")

    code_row = consume_pairing_code(db, settings, payload.code, payload.role)
    if code_row is None:
        raise HTTPException(status_code=400, detail="配对码无效或已过期")

    device_id, token = create_device(db, payload.device_name, payload.role, user_id=code_row["user_id"])
    if payload.role == "pc":
        kind, digest, capture = "pc", 0, 0
    else:
        kind = payload.device_kind or "main"
        digest = 0 if kind == "capture" else 1
        capture = 1
    with db:
        db.execute(
            "INSERT OR REPLACE INTO device_settings(device_id, kind, digest_enabled, "
            "capture_enabled, updated_at, user_id) VALUES (?, ?, ?, ?, ?, ?)",
            (device_id, kind, digest, capture, iso(), code_row["user_id"]),
        )
    limiter.clear(client_key)
    return {
        "device_id": device_id,
        "user_id": code_row["user_id"],
        "token": token,
        "role": payload.role,
        "device_kind": kind,
        "digest_enabled": bool(digest),
        "capture_enabled": bool(capture),
        "server_time": iso(),
    }


@router.get("/me")
def me(
    device: dict = Depends(require_device),
    db: sqlite3.Connection = Depends(get_db),
):
    settings_row = ensure_device_settings(db, device)
    return {
        "device_id": device["id"],
        "user_id": device["user_id"],
        "name": device["name"],
        "role": device["role"],
        "device_kind": settings_row["kind"],
        "digest_enabled": bool(settings_row["digest_enabled"]),
        "capture_enabled": bool(settings_row["capture_enabled"]),
        "created_at": device["created_at"],
    }


def _check_attempt(request: Request, name: str) -> None:
    limiter = getattr(request.app.state, name)
    client_key = request.client.host if request.client else "unknown"
    if not limiter.allow(client_key):
        raise HTTPException(status_code=429, detail="尝试过于频繁，请稍后重试", headers={"Retry-After": "300"})


def _session_response(db: sqlite3.Connection, settings: Settings, user: dict) -> dict:
    token, expires = create_session(db, settings, user["id"])
    identity_migration = None
    migrated_from = user.get("migrated_from_user_id")
    if migrated_from is not None:
        identity_migration = {"from_user_id": migrated_from, "to_user_id": user["id"]}
    public_user = {key: value for key, value in user.items() if key != "migrated_from_user_id"}
    response = {
        "user": public_user, "token": token, "token_type": "Bearer",
        "expires_at": expires, "server_time": iso(),
    }
    if identity_migration is not None:
        response["identity_migration"] = identity_migration
    return response


@router.post("/accounts/register", status_code=201)
def register(
    payload: AccountRegister, request: Request,
    db: sqlite3.Connection = Depends(get_db), settings: Settings = Depends(get_settings),
):
    _check_attempt(request, "register_limiter")
    if not settings.email_verification_enabled:
        raise HTTPException(status_code=503, detail="邮箱验证服务暂未就绪，请联系管理员")
    try:
        user = register_account(db, settings, **payload.model_dump())
    except PasswordHashBusy as exc:
        raise HTTPException(status_code=503, detail=str(exc), headers={"Retry-After": "2"}) from exc
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc)) from exc
    return _session_response(db, settings, user)


@router.post("/accounts/registration-codes", status_code=202)
def send_registration_code(
    payload: RegistrationCodeRequest,
    request: Request,
    background_tasks: BackgroundTasks,
    db: sqlite3.Connection = Depends(get_db),
    settings: Settings = Depends(get_settings),
):
    _check_attempt(request, "registration_code_limiter")
    if not settings.email_verification_enabled:
        raise HTTPException(status_code=503, detail="邮箱验证服务暂未就绪，请联系管理员")
    source_ip = request.client.host if request.client else "unknown"
    try:
        delivery = request_registration_code(
            db,
            settings,
            invite_code=payload.invite_code,
            email=payload.email,
            source_ip=source_ip,
        )
        if delivery is not None:
            background_tasks.add_task(
                deliver_registration_code,
                settings,
                delivery,
                request.app.state.registration_mailer,
            )
    except EmailVerificationDisabled as exc:
        raise HTTPException(status_code=503, detail="邮箱验证服务暂未就绪，请联系管理员") from exc
    return {"message": GENERIC_REGISTRATION_MESSAGE}


@router.post("/accounts/login")
def login(
    payload: AccountLogin, request: Request,
    db: sqlite3.Connection = Depends(get_db), settings: Settings = Depends(get_settings),
):
    _check_attempt(request, "login_limiter")
    try:
        user = authenticate_account(db, email=payload.email, username=payload.username, password=payload.password)
    except PasswordHashBusy as exc:
        raise HTTPException(status_code=503, detail=str(exc), headers={"Retry-After": "2"}) from exc
    if user is None:
        raise HTTPException(status_code=401, detail="邮箱或密码不正确", headers={"WWW-Authenticate": "Bearer"})
    return _session_response(db, settings, user)


@router.get("/accounts/me")
def account_me(user: dict = Depends(require_account)):
    return {
        "id": user["id"], "email": user.get("email"),
        "username": user["username"], "display_name": user["display_name"],
    }


@router.get("/accounts/invites")
def list_account_invites(
    device: dict = Depends(require_device),
    db: sqlite3.Connection = Depends(get_db),
):
    summary = creator_invite_summary(db, device["user_id"])
    return {
        "invites": list_creator_invites(db, device["user_id"]),
        **summary,
    }


@router.post("/accounts/invites", status_code=201)
def create_account_invite(
    device: dict = Depends(require_device),
    db: sqlite3.Connection = Depends(get_db),
):
    try:
        invite = create_user_invite(db, device["user_id"])
    except InviteQuotaExceeded as exc:
        raise HTTPException(
            status_code=429, detail=str(exc), headers={"Retry-After": "3600"}
        ) from exc
    except ValueError as exc:
        raise HTTPException(status_code=404, detail="账号不存在或已停用") from exc
    return {"invite": invite}


@router.delete("/accounts/invites/{invite_id}", status_code=204)
def revoke_account_invite(
    invite_id: str,
    device: dict = Depends(require_device),
    db: sqlite3.Connection = Depends(get_db),
):
    if not revoke_invite_for_creator(db, device["user_id"], invite_id):
        raise HTTPException(status_code=404, detail="邀请码不存在、已用完或已撤销")
    return Response(status_code=204)


@router.get("/accounts/profile")
def read_profile(device: dict = Depends(require_device), db: sqlite3.Connection = Depends(get_db)):
    row = db.execute(
        "SELECT u.id AS user_id,p.nickname,p.avatar_id,p.grade,p.school,p.avatar_asset_id,p.updated_at,u.email "
        "FROM users u LEFT JOIN user_profiles p ON p.user_id=u.id WHERE u.id=? AND u.disabled=0",
        (device["user_id"],),
    ).fetchone()
    if row is None:
        raise HTTPException(status_code=404, detail="个人资料不存在")
    return {"profile": {
        "user_id": row["user_id"],
        "email": row["email"],
        "nickname": row["nickname"] or device.get("name") or "聆序用户",
        "avatar_id": row["avatar_id"],
        "grade": row["grade"],
        "school": row["school"],
        "avatar_asset_id": row["avatar_asset_id"],
        "updated_at": row["updated_at"],
    }}


@router.put("/accounts/profile")
def update_profile(
    payload: AccountProfilePatch,
    device: dict = Depends(require_device),
    db: sqlite3.Connection = Depends(get_db),
):
    user = db.execute("SELECT id,display_name FROM users WHERE id=? AND disabled=0", (device["user_id"],)).fetchone()
    if user is None:
        raise HTTPException(status_code=404, detail="个人资料不存在")
    now = iso()
    with db:
        db.execute(
            "INSERT INTO user_profiles(user_id,nickname,avatar_id,grade,school,updated_at) VALUES (?,?,?,?,?,?) "
            "ON CONFLICT(user_id) DO UPDATE SET nickname=excluded.nickname,avatar_id=excluded.avatar_id,"
            "grade=excluded.grade,school=excluded.school,updated_at=excluded.updated_at",
            (user["id"], payload.nickname, payload.avatar_id, payload.grade, payload.school, now),
        )
        db.execute("UPDATE users SET display_name=? WHERE id=?", (payload.nickname, user["id"]))
    return read_profile(device, db)


@router.put("/accounts/profile/avatar")
async def upload_avatar(
    request: Request, device: dict = Depends(require_device),
    db: sqlite3.Connection = Depends(get_db), settings: Settings = Depends(get_settings),
):
    from ..controlled_images import store_image
    chunks: list[bytes] = []
    size = 0
    async for chunk in request.stream():
        size += len(chunk)
        if size > 8 * 1024 * 1024:
            raise HTTPException(status_code=413, detail="图片不能超过 8 MiB")
        chunks.append(chunk)
    image = store_image(db, settings, device["user_id"], "avatar", b"".join(chunks))
    with db:
        db.execute(
            "UPDATE user_profiles SET avatar_asset_id=?,updated_at=? WHERE user_id=?",
            (image["image_id"], iso(), device["user_id"]),
        )
    return read_profile(device, db)


@router.delete("/accounts/profile/avatar")
def remove_avatar(device: dict = Depends(require_device), db: sqlite3.Connection = Depends(get_db)):
    with db:
        db.execute(
            "UPDATE user_profiles SET avatar_asset_id=NULL,updated_at=? WHERE user_id=?",
            (iso(), device["user_id"]),
        )
    return read_profile(device, db)


@router.post("/accounts/logout")
def logout(user: dict = Depends(require_account), db: sqlite3.Connection = Depends(get_db)):
    with db:
        db.execute("UPDATE user_sessions SET revoked=1 WHERE id=? AND user_id=?", (user["session_id"], user["id"]))
    return {"ok": True}


@router.post("/accounts/pairing-codes", status_code=201)
def account_pairing_code(
    payload: AccountPairingCode, request: Request,
    user: dict = Depends(require_account), db: sqlite3.Connection = Depends(get_db),
    settings: Settings = Depends(get_settings),
):
    if not request.app.state.pair_limiter.allow("account:" + user["id"]):
        raise HTTPException(status_code=429, detail="配对码生成过于频繁")
    code, expires = issue_pairing_code(db, settings, payload.role, payload.ttl_seconds, user_id=user["id"])
    return {"code": code, "role": payload.role, "expires_at": expires, "user_id": user["id"]}


@router.get("/accounts/devices")
def account_devices(user: dict = Depends(require_account), db: sqlite3.Connection = Depends(get_db)):
    rows = db.execute(
        "SELECT id, name, role, created_at, last_seen_at, revoked FROM devices WHERE user_id=? ORDER BY created_at",
        (user["id"],),
    ).fetchall()
    return {"items": [dict(row) for row in rows]}


@router.delete("/accounts/devices/{device_id}")
def account_revoke_device(
    device_id: str, user: dict = Depends(require_account), db: sqlite3.Connection = Depends(get_db),
):
    with db:
        changed = db.execute("UPDATE devices SET revoked=1 WHERE id=? AND user_id=?", (device_id, user["id"]))
    if changed.rowcount != 1:
        raise HTTPException(status_code=404, detail="设备不存在")
    return {"ok": True}
