"""Provider wiring preserves old journals and explicit configuration."""
import json
from pathlib import Path

import pytest

from server import config
from server.config import Settings
from server.dispatcher import build_providers
from server.providers.long_summary import LongSummaryProvider
from server.providers.responses_summary import ResponsesSummaryProvider
from server.providers.local_transcription import LocalTranscriptionProvider
from server.routers.processing import _retry_mode


def test_local_and_responses_construct_without_key_or_network_for_local(tmp_path, monkeypatch):
    monkeypatch.setattr(config.os, 'environ', {
        'MEETING_DATA_DIR': str(tmp_path/'data'), 'MEETING_PAIRING_PEPPER': 'synthetic',
        'MEETING_TRANSCRIPTION_PROVIDER': 'local_sensevoice',
        'MEETING_TRANSCRIPTION_MODEL_DIR': str(tmp_path/'model'),
        'MEETING_TRANSCRIPTION_API_KEY': 'unused',
        'MEETING_SUMMARY_PROVIDER': 'responses', 'MEETING_SUMMARY_API_KEY': 'synthetic-secret',
        'MEETING_SUMMARY_BASE_URL': 'https://example.test/v1', 'MEETING_SUMMARY_MODEL': 'synthetic-model',
    })
    settings=Settings.from_env()
    providers=build_providers(settings)
    assert isinstance(providers['transcribe'], LocalTranscriptionProvider)
    assert isinstance(providers['summarize'].delegate, ResponsesSummaryProvider)
    assert settings.transcription_api_key == ''
    assert providers['summarize'].name == 'responses-summary-long-v1'
    assert providers['summarize'].root == settings.data_dir/'processing-responses-summary'
    assert providers['transcribe'].root == settings.data_dir/'processing-local-transcription'
    assert 'synthetic-secret' not in repr(providers)+repr(settings)


@pytest.mark.parametrize('url', ['', 'http://example.test/v1', 'https://u:p@example.test/v1',
    'https://example.test/v1?token=synthetic', 'https://example.test/v1#test'])
def test_responses_settings_reject_invalid_endpoint(tmp_path, url):
    with pytest.raises(ValueError, match='^invalid_summary_base_url$'):
        Settings.create(tmp_path, summary_provider='responses',summary_api_key='synthetic',
            summary_base_url=url,summary_model='test')


@pytest.mark.parametrize('path', ['', 'relative/model'])
def test_local_model_requires_explicit_absolute_directory(tmp_path, path):
    with pytest.raises(ValueError, match='^invalid_transcription_model_dir$'):
        Settings.create(tmp_path, transcription_provider='local_sensevoice',transcription_model_dir=path)


def test_responses_long_summary_does_not_reuse_deepseek_unknown_journal(settings):
    delegate=ResponsesSummaryProvider('synthetic',base_url='https://example.test/v1',model='test')
    provider=LongSummaryProvider(settings,delegate)
    import hashlib
    key=hashlib.sha256(b'same-operation').hexdigest()
    old=settings.data_dir/'processing-summary'/key
    old.mkdir(parents=True)
    (old/'state.json').write_text(json.dumps({'phase':'uncertain'}))
    assert provider.lookup('same-operation') is None
    assert json.loads((old/'state.json').read_text()) == {'phase':'uncertain'}


def test_local_retry_resumes_only_recoverable_existing_journal(settings):
    key='a'*64
    folder=settings.data_dir/'processing-local-transcription'/key
    folder.mkdir(parents=True)
    stage={'status':'failed','provider':'local-sensevoice-chunks-v1','provider_task_id':key,'error':'provider_failed'}
    path=folder/'state.json'
    path.write_text(json.dumps({'phase':'failed','error':'local_transcription_inference_failed'}))
    assert _retry_mode(stage,settings)=='resume_existing'
    path.write_text(json.dumps({'phase':'failed','error':'local_transcription_source_changed'}))
    assert _retry_mode(stage,settings)=='reconcile_required'
    path.write_text('broken')
    assert _retry_mode(stage,settings)=='reconcile_required'
    stage['provider']='responses-summary-long-v1'
    assert _retry_mode(stage,settings)=='reconcile_required'
