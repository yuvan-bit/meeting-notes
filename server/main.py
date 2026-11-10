from __future__ import annotations

import asyncio
import logging
import threading
from contextlib import asynccontextmanager

from fastapi import FastAPI

from .cleanup import cleanup_chat
from .config import Settings
from .db import init_db
from .routers import (
    agent,
    agent_chat,
    app_update,
    auth,
    chat,
    devices,
    health,
    notes,
    recordings,
    todos,
)
from .security import AttemptLimiter


def create_app(settings: Settings | None = None) -> FastAPI:
    settings = settings or Settings.from_env()
    settings.ensure_dirs()
    init_db(settings.db_path)

    @asynccontextmanager
    async def lifespan(app: FastAPI):
        stop = threading.Event()

        async def chat_cleanup_loop() -> None:
            while not stop.is_set():
                try:
                    await asyncio.to_thread(cleanup_chat, settings)
                except Exception:
                    logging.getLogger("uvicorn.error").exception("聊天数据清理失败")
                try:
                    await asyncio.sleep(3600)
                except asyncio.CancelledError:
                    return

        cleanup_task = None
        if settings.chat_enabled:
            cleanup_task = asyncio.create_task(chat_cleanup_loop())
        try:
            yield
        finally:
            stop.set()
            if cleanup_task is not None:
                cleanup_task.cancel()

    app = FastAPI(
        title="会议记录云端控制面",
        version=settings.version,
        docs_url="/docs" if settings.docs_enabled else None,
        redoc_url=None,
        lifespan=lifespan,
    )
    app.state.settings = settings
    app.state.pair_limiter = AttemptLimiter()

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

    @app.get("/")
    def root():
        return {"name": "meeting-notes-cloud", "version": settings.version}

    return app
