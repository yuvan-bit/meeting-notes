from __future__ import annotations

import math
import os
import re
import secrets
from dataclasses import dataclass, field
from pathlib import Path


def _int_env(name: str, default: int) -> int:
    raw = os.environ.get(name)
    if raw is None or raw.strip() == "":
        return default
    try:
        return int(raw)
    except ValueError as exc:
        raise ValueError(f"{name} 必须是整数") from exc


def _bool_env(name: str, default: bool = False) -> bool:
    raw = os.environ.get(name)
    if raw is None:
        return default
    return raw.strip().lower() in {"1", "true", "yes", "on"}


def _shared_ai_env() -> dict:
    provider = os.environ.get("MEETING_AI_PROVIDER", "").strip().lower()
    if provider not in {"", "responses"}:
        raise ValueError("invalid_ai_provider")
    if not provider:
        return {}
    return {
        "ai_provider": provider,
        "ai_base_url": os.environ.get("MEETING_AI_BASE_URL", "https://apikey.casa/v1"),
        "ai_bearer_token": os.environ.get("MEETING_AI_BEARER_TOKEN", ""),
        "ai_model": os.environ.get("MEETING_AI_MODEL", "gpt-6.1-sol"),
    }


def _summary_env(shared_ai: dict | None = None) -> dict:
    if shared_ai and shared_ai.get("ai_provider") == "responses":
        try:
            timeout = float(os.environ.get("MEETING_SUMMARY_TIMEOUT_SECONDS", "120"))
        except (TypeError, ValueError, OverflowError):
            raise ValueError("invalid_summary_timeout") from None
        return {
            "summary_provider": "responses",
            "summary_api_key": shared_ai["ai_bearer_token"],
            "summary_model": shared_ai["ai_model"],
            "summary_timeout_seconds": timeout,
            "summary_base_url": shared_ai["ai_base_url"],
        }
    provider = os.environ.get("MEETING_SUMMARY_PROVIDER", "").strip().lower()
    if provider not in {"", "deepseek", "responses"}:
        raise ValueError("invalid_summary_provider")
    if not provider:
        # A stray credential never opts this server into an external service.
        # Do not even read optional credential/model/timeout values when off.
        return {}
    try:
        timeout = float(os.environ.get("MEETING_SUMMARY_TIMEOUT_SECONDS", "120"))
    except (TypeError, ValueError, OverflowError):
        raise ValueError("invalid_summary_timeout") from None
    return {
        "summary_provider": provider,
        "summary_api_key": os.environ.get("MEETING_SUMMARY_API_KEY", ""),
        "summary_model": os.environ.get("MEETING_SUMMARY_MODEL", "deepseek-flash"),
        "summary_timeout_seconds": timeout,
        "summary_base_url": os.environ.get("MEETING_SUMMARY_BASE_URL", "") if provider == "responses" else "",
    }


def _transcription_env() -> dict:
    provider = os.environ.get("MEETING_TRANSCRIPTION_PROVIDER", "").strip().lower()
    if provider not in {"", "assemblyai", "deepseek", "local_sensevoice"}:
        raise ValueError("invalid_transcription_provider")
    if not provider:
        return {}
    try:
        timeout = float(os.environ.get("MEETING_TRANSCRIPTION_TIMEOUT_SECONDS", "120"))
    except (TypeError, ValueError, OverflowError):
        raise ValueError("invalid_transcription_timeout") from None
    return {
        "transcription_provider": provider,
        "transcription_api_key": os.environ.get("MEETING_TRANSCRIPTION_API_KEY", "") if provider != "local_sensevoice" else "",
        "transcription_timeout_seconds": timeout,
        "transcription_model_dir": os.environ.get("MEETING_TRANSCRIPTION_MODEL_DIR", "") if provider == "local_sensevoice" else "",
    }


@dataclass(frozen=True)
class Settings:
    data_dir: Path
    db_path: Path
    audio_dir: Path
    notes_dir: Path
    tmp_dir: Path
    pairing_pepper: str
    chunk_size: int = 8 * 1024 * 1024
    max_chunk_bytes: int = 16 * 1024 * 1024
    max_upload_bytes: int = 2 * 1024**3
    audio_max_bytes: int = 5 * 1024**3
    audio_retention_days: int = 30
    lease_seconds: int = 900
    max_attempts: int = 3
    pairing_ttl_seconds: int = 600
    max_result_file_bytes: int = 20 * 1024 * 1024
    max_result_total_bytes: int = 100 * 1024 * 1024
    host: str = "127.0.0.1"
    port: int = 8787
    docs_enabled: bool = False
    version: str = "0.1.0"
    chat_enabled: bool = True
    chat_raw_retention_hours: int = 24
    chat_batch_max_messages: int = 200
    chat_batch_max_bytes: int = 65536
    chat_message_max_chars: int = 4000
    chat_batch_lease_seconds: int = 180
    chat_max_attempts: int = 3
    chat_rate_limit_per_hour: int = 60
    todo_evidence_max_chars: int = 200
    todo_title_max_chars: int = 200
    todo_detail_max_chars: int = 1000
    account_session_seconds: int = 30 * 24 * 3600
    email_verification_enabled: bool = False
    email_smtp_host: str = "smtpdm.aliyun.com"
    email_smtp_port: int = 465
    email_smtp_username: str = ""
    email_smtp_password: str = field(default="", repr=False)
    email_sender: str = ""
    email_smtp_timeout_seconds: float = 10.0
    email_daily_send_cap: int = 150
    # Must be set to the account's verified remaining free quota before
    # enabling email. Zero keeps delivery disabled until that is known.
    email_total_send_cap: int = 0
    worker_token: str = field(default="", repr=False)
    summary_provider: str = ""
    summary_api_key: str = field(default="", repr=False)
    summary_model: str = "deepseek-flash"
    summary_timeout_seconds: float = 120.0
    summary_base_url: str = ""
    daily_briefing_enabled: bool = False
    daily_briefing_time: str = "07:00"
    ai_provider: str = ""
    ai_base_url: str = "https://apikey.casa/v1"
    ai_bearer_token: str = field(default="", repr=False)
    ai_model: str = ""
    transcription_provider: str = ""
    transcription_api_key: str = field(default="", repr=False)
    transcription_timeout_seconds: float = 120.0
    transcription_model_dir: str = ""

    def __post_init__(self) -> None:
        if not isinstance(self.ai_provider, str) or self.ai_provider not in {"", "responses"}:
            raise ValueError("invalid_ai_provider")
        if self.ai_provider:
            if (not isinstance(self.ai_bearer_token, str) or not self.ai_bearer_token or
                    any(ord(char) < 33 or ord(char) > 126 for char in self.ai_bearer_token)):
                raise ValueError("invalid_ai_bearer_token")
            from .providers.responses_summary import validate_base_url, validate_model
            validate_base_url(self.ai_base_url)
            validate_model(self.ai_model)
        if not isinstance(self.transcription_provider, str) or self.transcription_provider not in {"", "assemblyai", "deepseek", "local_sensevoice"}:
            raise ValueError("invalid_transcription_provider")
        if self.transcription_provider:
            if self.transcription_provider == "local_sensevoice":
                if (not isinstance(self.transcription_model_dir, str) or not self.transcription_model_dir or
                        not Path(self.transcription_model_dir).is_absolute()):
                    raise ValueError("invalid_transcription_model_dir")
            elif (not isinstance(self.transcription_api_key, str) or not self.transcription_api_key or
                    any(ord(char) < 33 or ord(char) > 126 for char in self.transcription_api_key)):
                raise ValueError("invalid_transcription_api_key")
            transcription_timeout = self.transcription_timeout_seconds
            if (isinstance(transcription_timeout, bool) or not isinstance(transcription_timeout, (int, float)) or
                    not 0 < transcription_timeout <= 180 or not math.isfinite(transcription_timeout)):
                raise ValueError("invalid_transcription_timeout")
        if not isinstance(self.summary_provider, str) or self.summary_provider not in {"", "deepseek", "responses"}:
            raise ValueError("invalid_summary_provider")
        if self.email_verification_enabled:
            email_values = (self.email_smtp_username, self.email_sender)
            if (not isinstance(self.email_smtp_host, str) or
                    not re.fullmatch(r"[A-Za-z0-9.-]{1,253}", self.email_smtp_host) or
                    self.email_smtp_host.startswith(".") or self.email_smtp_host.endswith(".") or
                    isinstance(self.email_smtp_port, bool) or self.email_smtp_port != 465 or
                    any(not isinstance(value, str) or not value or "@" not in value or
                        any(ord(char) < 33 or ord(char) > 126 for char in value)
                        for value in email_values) or
                    self.email_smtp_username.lower() != self.email_sender.lower() or
                    not isinstance(self.email_smtp_password, str) or
                    not self.email_smtp_password or
                    any(ord(char) < 33 or ord(char) > 126 for char in self.email_smtp_password)):
                raise ValueError("invalid_email_verification_configuration")
            timeout = self.email_smtp_timeout_seconds
            if (isinstance(timeout, bool) or not isinstance(timeout, (int, float)) or
                    not 1 <= timeout <= 30 or not math.isfinite(timeout)):
                raise ValueError("invalid_email_smtp_timeout")
            if (isinstance(self.email_daily_send_cap, bool) or
                    not isinstance(self.email_daily_send_cap, int) or
                    not 1 <= self.email_daily_send_cap <= 180):
                raise ValueError("invalid_email_daily_send_cap")
            if (isinstance(self.email_total_send_cap, bool) or
                    not isinstance(self.email_total_send_cap, int) or
                    not 1 <= self.email_total_send_cap <= 2000):
                raise ValueError("invalid_email_total_send_cap")
        if not isinstance(self.daily_briefing_time, str) or not re.fullmatch(
            r"(?:[01]\d|2[0-3]):[0-5]\d", self.daily_briefing_time
        ):
            raise ValueError("invalid_daily_briefing_time")
        if self.daily_briefing_enabled and self.summary_provider not in {"deepseek", "responses"}:
            raise ValueError("invalid_daily_briefing_configuration")
        if not self.summary_provider:
            return
        if (not isinstance(self.summary_api_key, str) or not self.summary_api_key or
                any(ord(char) < 33 or ord(char) > 126 for char in self.summary_api_key)):
            raise ValueError("invalid_summary_api_key")
        if self.summary_provider == "responses":
            from .providers.responses_summary import validate_base_url
            validate_base_url(self.summary_base_url)
            if (not isinstance(self.summary_model, str) or
                    not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9._:/-]{0,127}", self.summary_model)):
                raise ValueError("unsupported_summary_model")
        elif self.summary_model != "deepseek-flash":
            raise ValueError("unsupported_summary_model")
        timeout = self.summary_timeout_seconds
        if (isinstance(timeout, bool) or not isinstance(timeout, (int, float)) or
                not 0 < timeout <= 180 or not math.isfinite(timeout)):
            raise ValueError("invalid_summary_timeout")

    @property
    def app_dir(self) -> Path:
        return self.data_dir / "app"

    @classmethod
    def create(cls, data_dir: str | Path, **overrides) -> "Settings":
        root = Path(data_dir).expanduser().resolve()
        values = {
            "data_dir": root,
            "db_path": root / "meeting.db",
            "audio_dir": root / "audio",
            "notes_dir": root / "notes",
            "tmp_dir": root / "tmp",
            "pairing_pepper": "",
        }
        values.update(overrides)
        return cls(**values)

    @classmethod
    def from_env(cls) -> "Settings":
        shared_ai = _shared_ai_env()
        summary = _summary_env(shared_ai)
        transcription = _transcription_env()
        data_dir = Path(os.environ.get("MEETING_DATA_DIR", "/var/lib/meeting-notes"))
        data_dir.mkdir(parents=True, exist_ok=True)
        pepper_path = data_dir / ".pairing_pepper"
        pepper = os.environ.get("MEETING_PAIRING_PEPPER", "").strip()
        if not pepper:
            if pepper_path.is_file():
                pepper = pepper_path.read_text(encoding="utf-8").strip()
            else:
                pepper = secrets.token_hex(32)
                pepper_path.write_text(pepper, encoding="utf-8")
                try:
                    pepper_path.chmod(0o600)
                except OSError:
                    pass
        settings = cls.create(
            data_dir,
            pairing_pepper=pepper,
            chunk_size=_int_env("MEETING_CHUNK_MB", 8) * 1024 * 1024,
            max_chunk_bytes=_int_env("MEETING_MAX_CHUNK_MB", 16) * 1024 * 1024,
            max_upload_bytes=_int_env("MEETING_MAX_UPLOAD_MB", 2048) * 1024 * 1024,
            audio_max_bytes=_int_env("MEETING_AUDIO_MAX_MB", 5120) * 1024 * 1024,
            audio_retention_days=_int_env("MEETING_AUDIO_RETENTION_DAYS", 30),
            lease_seconds=_int_env("MEETING_LEASE_SECONDS", 900),
            max_attempts=_int_env("MEETING_MAX_ATTEMPTS", 3),
            host=os.environ.get("MEETING_HOST", "127.0.0.1"),
            port=_int_env("MEETING_PORT", 8787),
            docs_enabled=_bool_env("MEETING_DOCS", False),
            version=os.environ.get("MEETING_VERSION", "0.1.0"),
            chat_enabled=_bool_env("MEETING_CHAT_ENABLED", True),
            chat_raw_retention_hours=max(1, _int_env("MEETING_CHAT_RAW_RETENTION_HOURS", 24)),
            chat_batch_max_messages=max(1, _int_env("MEETING_CHAT_BATCH_MAX_MESSAGES", 200)),
            chat_batch_max_bytes=max(1024, _int_env("MEETING_CHAT_BATCH_MAX_BYTES", 65536)),
            chat_message_max_chars=max(100, _int_env("MEETING_CHAT_MESSAGE_MAX_CHARS", 4000)),
            chat_batch_lease_seconds=max(30, _int_env("MEETING_CHAT_BATCH_LEASE_SECONDS", 180)),
            chat_max_attempts=max(1, _int_env("MEETING_CHAT_MAX_ATTEMPTS", 3)),
            chat_rate_limit_per_hour=max(1, _int_env("MEETING_CHAT_RATE_LIMIT_PER_HOUR", 60)),
            todo_evidence_max_chars=max(20, _int_env("MEETING_TODO_EVIDENCE_MAX_CHARS", 200)),
            todo_title_max_chars=max(20, _int_env("MEETING_TODO_TITLE_MAX_CHARS", 200)),
            todo_detail_max_chars=max(50, _int_env("MEETING_TODO_DETAIL_MAX_CHARS", 1000)),
            account_session_seconds=max(300, _int_env("MEETING_ACCOUNT_SESSION_SECONDS", 30 * 24 * 3600)),
            email_verification_enabled=_bool_env("MEETING_EMAIL_VERIFICATION_ENABLED", False),
            email_smtp_host=os.environ.get("MEETING_EMAIL_SMTP_HOST", "smtpdm.aliyun.com").strip(),
            email_smtp_port=_int_env("MEETING_EMAIL_SMTP_PORT", 465),
            email_smtp_username=os.environ.get("MEETING_EMAIL_SMTP_USERNAME", "").strip(),
            email_smtp_password=os.environ.get("MEETING_EMAIL_SMTP_PASSWORD", ""),
            email_sender=os.environ.get("MEETING_EMAIL_SENDER", "").strip(),
            email_smtp_timeout_seconds=float(os.environ.get("MEETING_EMAIL_SMTP_TIMEOUT_SECONDS", "10")),
            email_daily_send_cap=_int_env("MEETING_EMAIL_DAILY_SEND_CAP", 150),
            email_total_send_cap=_int_env("MEETING_EMAIL_TOTAL_SEND_CAP", 0),
            worker_token=os.environ.get("MEETING_WORKER_TOKEN", "").strip(),
            daily_briefing_enabled=_bool_env("MEETING_DAILY_BRIEFING_ENABLED", False),
            daily_briefing_time=(os.environ.get("MEETING_DAILY_BRIEFING_TIME", "07:00").strip() or "07:00"),
            **shared_ai,
            **summary,
            **transcription,
        )
        settings.ensure_dirs()
        return settings

    def ensure_dirs(self) -> None:
        for path in (self.data_dir, self.audio_dir, self.notes_dir, self.tmp_dir, self.app_dir):
            path.mkdir(parents=True, exist_ok=True)
        try:
            self.data_dir.chmod(0o700)
        except OSError:
            pass
