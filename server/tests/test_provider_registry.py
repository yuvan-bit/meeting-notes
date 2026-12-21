from __future__ import annotations

import logging
from pathlib import Path
import traceback

import pytest

from server import config, dispatcher
from server.config import Settings
from server.processing import dispatch_once
from server.providers import deepseek_summary
from server.providers.deepseek_summary import DeepSeekSummaryProvider
from server.providers import assemblyai_transcription
from server.providers.assemblyai_transcription import AssemblyAITranscriptionProvider
from server.providers.deepseek_transcription import DeepSeekTranscriptionProvider
from server.db import connect

from .conftest import auth
from .test_deepseek_summary import fake_api  # Local HTTP fixture, no external request.
from .test_processing import SyntheticProvider, queued, stages
from .test_assemblyai_transcription import fake_assembly, TRANSCRIPT, TASK_ID, UPLOAD, CREATE, POLL


class FakeEnvironment(dict):
    def __init__(self, tmp_path: Path, **overrides):
        super().__init__({"MEETING_DATA_DIR": str(tmp_path / "data"),
                          "MEETING_PAIRING_PEPPER": "synthetic-test-pepper", **overrides})
        self.reads = []
        self.forbidden_reads = set()

    def get(self, key, default=None):
        assert key not in self.forbidden_reads, "disabled summary setting was read"
        self.reads.append(key)
        return super().get(key, default)


def test_explicit_deepseek_transcription_constructs_without_network(tmp_path, monkeypatch):
    env = FakeEnvironment(tmp_path, MEETING_TRANSCRIPTION_PROVIDER=" DeEpSeEk ",
                          MEETING_TRANSCRIPTION_API_KEY="synthetic-secret-transcription")
    monkeypatch.setattr(config.os, "environ", env)
    def forbidden(*args, **kwargs):
        pytest.fail("construction must not start HTTP")
    from server.providers import deepseek_transcription
    monkeypatch.setattr(deepseek_transcription, "HTTPSConnection", forbidden)
    configured = Settings.from_env()
    providers = dispatcher.build_providers(configured)
    assert set(providers) == {"transcribe"}
    assert isinstance(providers["transcribe"], DeepSeekTranscriptionProvider)
    assert "synthetic-secret" not in repr(providers) + repr(configured)


def test_default_registry_does_not_construct_any_adapter(settings, monkeypatch):
    def forbidden(*args, **kwargs):
        raise AssertionError("disabled provider must not be constructed")
    monkeypatch.setattr(deepseek_summary, "DeepSeekSummaryProvider", forbidden)
    monkeypatch.setattr(assemblyai_transcription, "AssemblyAITranscriptionProvider", forbidden)
    assert settings.summary_provider == "" and settings.summary_api_key == ""
    assert dispatcher.build_providers(settings) == {}
    assert settings.transcription_provider == "" and settings.transcription_api_key == ""


@pytest.mark.parametrize("provider", [None, "", "   "])
def test_disabled_transcription_does_not_read_optional_environment(tmp_path, monkeypatch, provider):
    env = FakeEnvironment(tmp_path, MEETING_TRANSCRIPTION_API_KEY="synthetic-secret",
                          MEETING_TRANSCRIPTION_TIMEOUT_SECONDS="bad")
    if provider is not None:
        env["MEETING_TRANSCRIPTION_PROVIDER"] = provider
    env.forbidden_reads = {"MEETING_TRANSCRIPTION_API_KEY", "MEETING_TRANSCRIPTION_TIMEOUT_SECONDS"}
    monkeypatch.setattr(config.os, "environ", env)
    value = Settings.from_env()
    assert dispatcher.build_providers(value) == {}
    assert value.transcription_timeout_seconds == 120
    assert "synthetic-secret" not in repr(value)


@pytest.mark.parametrize("summary", [False, True])
def test_explicit_transcription_registry_constructs_without_network(tmp_path, monkeypatch, summary):
    env = FakeEnvironment(tmp_path, MEETING_TRANSCRIPTION_PROVIDER=" AsSemBlyAI ",
                          MEETING_TRANSCRIPTION_API_KEY="synthetic-secret-transcription",
                          MEETING_TRANSCRIPTION_TIMEOUT_SECONDS="90.5")
    if summary:
        env.update(MEETING_SUMMARY_PROVIDER="deepseek", MEETING_SUMMARY_API_KEY="synthetic-secret-summary")
    monkeypatch.setattr(config.os, "environ", env)
    def forbidden(*args, **kwargs):
        pytest.fail("construction must not start HTTP")
    monkeypatch.setattr(deepseek_summary, "HTTPSConnection", forbidden)
    monkeypatch.setattr(assemblyai_transcription, "HTTPSConnection", forbidden)
    value = Settings.from_env()
    providers = dispatcher.build_providers(value)
    assert set(providers) == ({"transcribe", "summarize"} if summary else {"transcribe"})
    assert isinstance(providers["transcribe"], AssemblyAITranscriptionProvider)
    assert value.transcription_timeout_seconds == 90.5
    assert "synthetic-secret" not in repr(value) + repr(providers)


@pytest.mark.parametrize("overrides,code", [
    ({"transcription_provider": True}, "invalid_transcription_provider"),
    ({"transcription_provider": "synthetic-secret"}, "invalid_transcription_provider"),
    ({"transcription_provider": "assemblyai"}, "invalid_transcription_api_key"),
    ({"transcription_provider": "assemblyai", "transcription_api_key": "synthetic\nsecret"}, "invalid_transcription_api_key"),
    *[({"transcription_provider": "assemblyai", "transcription_api_key": "synthetic-secret",
        "transcription_timeout_seconds": value}, "invalid_transcription_timeout")
      for value in (0, 181, True, "120", float("inf"), float("nan"), 10**1000)],
])
def test_transcription_settings_fixed_validation(tmp_path, overrides, code):
    with pytest.raises(ValueError) as error:
        Settings.create(tmp_path, **overrides)
    assert str(error.value) == code
    assert "synthetic-secret" not in "".join(traceback.format_exception(error.value))


@pytest.mark.parametrize("name,value,code", [
    ("MEETING_TRANSCRIPTION_PROVIDER", "synthetic-secret", "invalid_transcription_provider"),
    ("MEETING_TRANSCRIPTION_API_KEY", "", "invalid_transcription_api_key"),
    ("MEETING_TRANSCRIPTION_TIMEOUT_SECONDS", "synthetic-secret", "invalid_transcription_timeout"),
    ("MEETING_TRANSCRIPTION_TIMEOUT_SECONDS", "nan", "invalid_transcription_timeout"),
])
def test_transcription_environment_fixed_validation(tmp_path, monkeypatch, name, value, code):
    env = FakeEnvironment(tmp_path, MEETING_TRANSCRIPTION_PROVIDER="assemblyai",
                          MEETING_TRANSCRIPTION_API_KEY="synthetic-secret")
    env[name] = value
    if name == "MEETING_TRANSCRIPTION_PROVIDER":
        env.forbidden_reads.add("MEETING_TRANSCRIPTION_API_KEY")
    monkeypatch.setattr(config.os, "environ", env)
    with pytest.raises(ValueError) as error:
        Settings.from_env()
    assert str(error.value) == code
    assert "synthetic-secret" not in "".join(traceback.format_exception(error.value))


def test_both_configured_apis_complete_one_note_after_dispatcher_restart(client, settings, fake_api, fake_assembly):
    phone, _, job = queued(client, settings)
    configured = Settings.create(settings.data_dir, pairing_pepper=settings.pairing_pepper,
        transcription_provider="assemblyai", transcription_api_key="synthetic-transcription-secret",
        summary_provider="deepseek", summary_api_key="synthetic-summary-secret")
    assert dispatch_once(configured, dispatcher.build_providers(configured))
    assert stages(settings, job)["transcribe"]["provider_task_id"] == TASK_ID
    assert stages(settings, job)["summarize"]["status"] == "blocked"
    db = connect(settings.db_path)
    with db:
        db.execute("UPDATE processing_stages SET next_poll_at=NULL WHERE job_id=?", (job,))
    db.close()
    # Reconstruct both providers to simulate restart with the persisted task ID.
    assert dispatch_once(configured, dispatcher.build_providers(configured))
    pending = client.get(f"/api/v1/notes/{job}", headers=auth(phone["token"])).json()
    assert pending["summary_status"] == "pending"
    assert dispatch_once(configured, dispatcher.build_providers(configured))
    ready = client.get(f"/api/v1/notes/{job}", headers=auth(phone["token"])).json()
    assert ready["summary_status"] == "ready" and ready["note_id"] == pending["note_id"]
    assert [r[0] for r in fake_assembly.requests] == [UPLOAD, CREATE, POLL]
    assert len(fake_api.requests) == 1
    assert fake_api.requests[0][2]["messages"][1]["content"].strip() == TRANSCRIPT
    assert client.get("/api/v1/notes", headers=auth(phone["token"])).json()["total"] == 1


@pytest.mark.parametrize("provider", [None, "", "   "])
def test_disabled_environment_ignores_stray_key_model_and_timeout(tmp_path, monkeypatch, provider):
    env = FakeEnvironment(tmp_path, MEETING_SUMMARY_API_KEY="synthetic-secret",
                          MEETING_SUMMARY_MODEL="invalid-model", MEETING_SUMMARY_TIMEOUT_SECONDS="bad")
    if provider is not None:
        env["MEETING_SUMMARY_PROVIDER"] = provider
    env.forbidden_reads = {"MEETING_SUMMARY_API_KEY", "MEETING_SUMMARY_MODEL",
                           "MEETING_SUMMARY_TIMEOUT_SECONDS"}
    monkeypatch.setattr(config.os, "environ", env)
    settings = Settings.from_env()
    assert settings.summary_provider == "" and settings.summary_api_key == ""
    assert settings.summary_model == "deepseek-flash" and settings.summary_timeout_seconds == 120
    assert dispatcher.build_providers(settings) == {}
    assert "synthetic-secret" not in repr(settings)


def test_explicit_summary_configuration_constructs_only_summary_without_network(tmp_path, monkeypatch):
    env = FakeEnvironment(tmp_path, MEETING_SUMMARY_PROVIDER="deepseek",
                          MEETING_SUMMARY_API_KEY="synthetic-secret",
                          MEETING_SUMMARY_MODEL="deepseek-flash", MEETING_SUMMARY_TIMEOUT_SECONDS="90.5")
    monkeypatch.setattr(config.os, "environ", env)

    def forbidden_connection(*args, **kwargs):
        raise AssertionError("registry construction must never start HTTP")
    monkeypatch.setattr(deepseek_summary, "HTTPSConnection", forbidden_connection)
    settings = Settings.from_env()
    providers = dispatcher.build_providers(settings)
    assert set(providers) == {"summarize"}
    from server.providers.long_summary import LongSummaryProvider
    assert isinstance(providers["summarize"], LongSummaryProvider)
    assert isinstance(providers["summarize"].delegate, DeepSeekSummaryProvider)
    assert settings.summary_provider == "deepseek" and settings.summary_timeout_seconds == 90.5
    assert "synthetic-secret" not in repr(settings) + repr(providers)


@pytest.mark.parametrize("overrides,code", [
    ({"summary_provider": "synthetic-secret"}, "invalid_summary_provider"),
    ({"summary_provider": True}, "invalid_summary_provider"),
    ({"summary_provider": "deepseek"}, "invalid_summary_api_key"),
    ({"summary_provider": "deepseek", "summary_api_key": "synthetic\nsecret"}, "invalid_summary_api_key"),
    ({"summary_provider": "deepseek", "summary_api_key": "synthetic-secret",
      "summary_model": "synthetic-secret-model"}, "unsupported_summary_model"),
    *[({"summary_provider": "deepseek", "summary_api_key": "synthetic-secret",
        "summary_timeout_seconds": value}, "invalid_summary_timeout")
      for value in (0, 181, True, "120", float("inf"), float("nan"), 10**1000)],
])
def test_enabled_settings_fail_fast_with_fixed_errors(tmp_path, overrides, code):
    with pytest.raises(ValueError) as error:
        Settings.create(tmp_path, **overrides)
    assert str(error.value) == code
    assert "synthetic-secret" not in "".join(traceback.format_exception(error.value))


@pytest.mark.parametrize("name,value,code", [
    ("MEETING_SUMMARY_PROVIDER", "synthetic-secret", "invalid_summary_provider"),
    ("MEETING_SUMMARY_API_KEY", "", "invalid_summary_api_key"),
    ("MEETING_SUMMARY_MODEL", "synthetic-secret", "unsupported_summary_model"),
    ("MEETING_SUMMARY_TIMEOUT_SECONDS", "synthetic-secret", "invalid_summary_timeout"),
    ("MEETING_SUMMARY_TIMEOUT_SECONDS", "nan", "invalid_summary_timeout"),
    ("MEETING_SUMMARY_TIMEOUT_SECONDS", "181", "invalid_summary_timeout"),
])
def test_environment_errors_do_not_echo_configuration(tmp_path, monkeypatch, name, value, code):
    env = FakeEnvironment(tmp_path, MEETING_SUMMARY_PROVIDER="deepseek",
                          MEETING_SUMMARY_API_KEY="synthetic-secret")
    env[name] = value
    if name == "MEETING_SUMMARY_PROVIDER":
        env.forbidden_reads.add("MEETING_SUMMARY_API_KEY")
    monkeypatch.setattr(config.os, "environ", env)
    with pytest.raises(ValueError) as error:
        Settings.from_env()
    assert str(error.value) == code
    assert "synthetic-secret" not in "".join(traceback.format_exception(error.value))


def test_summary_registry_cannot_claim_audio_without_transcription_provider(client, settings):
    _, _, job = queued(client, settings)
    configured = Settings.create(settings.data_dir, pairing_pepper=settings.pairing_pepper,
                                 summary_provider="deepseek", summary_api_key="synthetic-secret")
    before = stages(settings, job)
    assert dispatch_once(configured, dispatcher.build_providers(configured)) is False
    assert stages(settings, job) == before


def test_configured_registry_dispatches_summary_from_current_transcript(client, settings, fake_api):
    phone, _, job = queued(client, settings)
    assert dispatch_once(settings, {"transcribe": SyntheticProvider()})
    configured = Settings.create(settings.data_dir, pairing_pepper=settings.pairing_pepper,
                                 summary_provider="deepseek", summary_api_key="synthetic-secret")
    assert dispatch_once(configured, dispatcher.build_providers(configured))
    assert stages(settings, job)["summarize"]["status"] == "succeeded"
    note = client.get(f"/api/v1/notes/{job}", headers=auth(phone["token"])).json()
    assert note["summary_status"] == "ready"
    assert len(fake_api.requests) == 1
    assert fake_api.requests[0][2]["messages"][1]["content"] == "synthetic transcript"


@pytest.mark.parametrize("enabled", [False, True])
def test_dispatcher_startup_logs_only_enabled_stages(settings, monkeypatch, caplog, enabled):
    configured = Settings.create(settings.data_dir, pairing_pepper=settings.pairing_pepper,
                                 summary_provider="deepseek" if enabled else "",
                                 summary_api_key="synthetic-secret" if enabled else "")
    monkeypatch.setattr(dispatcher.Settings, "from_env", classmethod(lambda cls: configured))
    for name in ("init_db", "init_processing", "init_timeline", "init_sync_events"):
        monkeypatch.setattr(dispatcher, name, lambda *_: None)
    monkeypatch.setattr(dispatcher.signal, "signal", lambda *_: None)

    class StopAfterOne:
        stopped = False
        def is_set(self):
            return self.stopped
        def set(self):
            self.stopped = True
        def wait(self, delay):
            self.stopped = True

    monkeypatch.setattr(dispatcher.threading, "Event", StopAfterOne)
    seen = []

    def failed_iteration(actual_settings, providers):
        assert actual_settings is configured
        seen.append(set(providers))
        raise RuntimeError("synthetic-secret must not enter logs")

    monkeypatch.setattr(dispatcher, "dispatch_once", failed_iteration)
    with caplog.at_level(logging.INFO):
        dispatcher.main()
    assert seen == [{"summarize"} if enabled else set()]
    assert f"enabled stages: {'summarize' if enabled else 'none'}." in caplog.text
    assert "Dispatcher iteration failed; pending work remains durable." in caplog.text
    assert "synthetic-secret" not in caplog.text and "deepseek-flash" not in caplog.text
