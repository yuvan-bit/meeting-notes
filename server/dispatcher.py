"""Separate service entry point; external adapters are deliberately opt-in."""
from __future__ import annotations

import logging
import signal
import threading

from .config import Settings
from .db import init_db
from .processing import Provider, dispatch_once, init_processing
from .sync_events import init_sync_events
from .timeline import init_timeline
from .organization import init_organization, reclassify_once
from .personal_semesters import init_personal_semesters
from .personal_sync import init_personal_sync
from .note_enhancements import init_note_enhancements
from .daily_briefing import init_daily_briefings, maybe_schedule_daily_briefing


def build_providers(settings: Settings) -> dict[str, Provider]:
    """Construct only explicitly enabled adapters. Construction never submits."""
    providers: dict[str, Provider] = {}
    if settings.summary_provider:
        from .providers.long_summary import LongSummaryProvider
        if settings.summary_provider == "responses":
            from .providers.responses_summary import ResponsesSummaryProvider
            delegate = ResponsesSummaryProvider(
                settings.summary_api_key, base_url=settings.summary_base_url, model=settings.summary_model,
                request_timeout=settings.summary_timeout_seconds,
            )
        else:
            from .providers.deepseek_summary import DeepSeekSummaryProvider
            delegate = DeepSeekSummaryProvider(
                settings.summary_api_key, model=settings.summary_model,
                request_timeout=settings.summary_timeout_seconds,
            )
        providers["summarize"] = LongSummaryProvider(settings, delegate)
    if settings.transcription_provider == "local_sensevoice":
        from .providers.local_transcription import LocalTranscriptionProvider
        from pathlib import Path
        providers["transcribe"] = LocalTranscriptionProvider(
            settings, model_dir=Path(settings.transcription_model_dir),
            request_timeout=settings.transcription_timeout_seconds,
        )
    elif settings.transcription_provider == "deepseek":
        from .providers.deepseek_transcription import DeepSeekTranscriptionProvider
        providers["transcribe"] = DeepSeekTranscriptionProvider(
            settings, settings.transcription_api_key, request_timeout=settings.transcription_timeout_seconds,
        )
    elif settings.transcription_provider == "assemblyai":
        from .providers.assemblyai_transcription import AssemblyAITranscriptionProvider
        providers["transcribe"] = AssemblyAITranscriptionProvider(
            settings.transcription_api_key, request_timeout=settings.transcription_timeout_seconds,
        )
    return providers


def main() -> None:
    settings = Settings.from_env()
    providers = build_providers(settings)
    init_db(settings.db_path)
    init_processing(settings.db_path)
    init_timeline(settings.db_path)
    init_sync_events(settings.db_path)
    init_personal_sync(settings.db_path)
    init_personal_semesters(settings.db_path)
    init_organization(settings.db_path)
    init_note_enhancements(settings.db_path)
    init_daily_briefings(settings.db_path)
    stop = threading.Event()
    signal.signal(signal.SIGTERM,lambda *_:stop.set())
    signal.signal(signal.SIGINT,lambda *_:stop.set())
    logging.basicConfig(level=logging.INFO)
    logging.info("Dispatcher ready; enabled stages: %s.", ", ".join(sorted(providers)) or "none")
    while not stop.is_set():
        try:
            worked = dispatch_once(settings,providers)
            worked = reclassify_once(settings) or worked
            maybe_schedule_daily_briefing(settings)
        except Exception:
            logging.error("Dispatcher iteration failed; pending work remains durable.")
            worked = False
        stop.wait(0.25 if worked else 5.0)


if __name__ == "__main__":
    main()
