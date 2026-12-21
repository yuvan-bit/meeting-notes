from __future__ import annotations

import asyncio
import logging
import threading
from contextlib import asynccontextmanager

from fastapi import FastAPI, Request
from fastapi.exception_handlers import request_validation_exception_handler
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse

from .cleanup import cleanup_chat
from .config import Settings
from .db import init_db
from .routers import (
    agent,
    agent_chat,
    app_update,
    auth,
    chat,
    clock,
    devices,
    health,
    notes,
    recordings,
    todos,
    processing,
    personal_sync,
    personal_semesters,
)
from .security import AttemptLimiter
from .email_delivery import send_registration_code
from .sync_events import init_sync_events
from .timeline import init_timeline
from .processing import init_processing
from .personal_sync import init_personal_sync
from .personal_semesters import init_personal_semesters
from .organization import init_organization, router as organization_router
from .recording_clock import router as recording_clock_router
from .note_enhancements import init_note_enhancements
from .routers import note_enhancements, briefings
from .providers.note_ai import configured_note_ai
from .daily_briefing import init_daily_briefings


def create_app(settings: Settings | None = None) -> FastAPI:
    settings = settings or Settings.from_env()
    settings.ensure_dirs()
    init_db(settings.db_path)
    init_processing(settings.db_path)
    init_sync_events(settings.db_path)
    init_timeline(settings.db_path)
    init_personal_sync(settings.db_path)
    init_personal_semesters(settings.db_path)
    init_organization(settings.db_path)
    init_note_enhancements(settings.db_path)
    init_daily_briefings(settings.db_path)

    @asynccontextmanager
    async def lifespan(app: FastAPI):
        stop = threading.Event()

        async def chat_cleanup_loop() -> None:
            while not stop.is_set():
                try:
                    if settings.chat_enabled:
                        await asyncio.to_thread(cleanup_chat, settings)
                    from .controlled_images import cleanup_images
                    await asyncio.to_thread(cleanup_images, settings)
                except Exception:
                    logging.getLogger("uvicorn.error").exception("聊天数据清理失败")
                try:
                    await asyncio.sleep(3600)
                except asyncio.CancelledError:
                    return

        cleanup_task = None
        cleanup_task = asyncio.create_task(chat_cleanup_loop())
        try:
            yield
        finally:
            stop.set()
            if cleanup_task is not None:
                cleanup_task.cancel()

    app = FastAPI(
        title="聆序云端控制面",
        version=settings.version,
        docs_url="/docs" if settings.docs_enabled else None,
        redoc_url=None,
        lifespan=lifespan,
    )
    app.state.settings = settings
    app.state.pair_limiter = AttemptLimiter()
    app.state.login_limiter = AttemptLimiter(limit=20, window_seconds=300)
    app.state.register_limiter = AttemptLimiter(limit=10, window_seconds=300)
    app.state.registration_code_limiter = AttemptLimiter(limit=30, window_seconds=3600)
    app.state.registration_mailer = send_registration_code
    app.state.note_ai_provider = configured_note_ai(settings)

    @app.exception_handler(RequestValidationError)
    async def validation_error(request: Request, exc: RequestValidationError):
        # Pydantic errors include rejected input values by default. Credentials
        # and invitations must not be echoed into clients or their error logs.
        if request.url.path == "/api/v1/personal-semesters" or request.url.path.startswith(
            "/api/v1/personal-semesters/"
        ):
            return JSONResponse(status_code=422, content={
                "detail": "学期发布请求格式无效，请核对已确认的完整课表",
            })
        if request.url.path.startswith("/api/v1/accounts/") or request.url.path == "/api/v1/pair":
            return JSONResponse(status_code=422, content={
                "detail": "连接请求格式无效，请核对账号、密码或邀请信息",
            })
        return await request_validation_exception_handler(request, exc)

    app.include_router(health.router)
    app.include_router(auth.router, prefix="/api/v1")
    app.include_router(recordings.router, prefix="/api/v1")
    app.include_router(agent.router, prefix="/api/v1")
    app.include_router(notes.router, prefix="/api/v1")
    app.include_router(app_update.router, prefix="/api/v1")
    app.include_router(chat.router, prefix="/api/v1")
    app.include_router(todos.router, prefix="/api/v1")
    app.include_router(agent_chat.router, prefix="/api/v1")
    app.include_router(devices.router, prefix="/api/v1")
    app.include_router(processing.router, prefix="/api/v1")
    app.include_router(personal_sync.router, prefix="/api/v1")
    app.include_router(personal_semesters.router, prefix="/api/v1")
    app.include_router(clock.router, prefix="/api/v1")
    app.include_router(recording_clock_router, prefix="/api/v1")
    app.include_router(organization_router, prefix="/api/v1")
    app.include_router(note_enhancements.router, prefix="/api/v1")
    app.include_router(briefings.router, prefix="/api/v1")

    @app.get("/")
    def root():
        return {"name": "meeting-notes-cloud", "version": settings.version}

    return app
