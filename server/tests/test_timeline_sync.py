from __future__ import annotations

import asyncio
import copy
import subprocess
import sys

import pytest

from server import sync_events
from server.db import connect
from server.main import create_app
from server.timeline import Timeline

from .conftest import auth, create_recording, pair
from .test_accounts import register_user,pair_user


def timeline():
    return {"version":1,"started_at":"2026-12-16T01:00:00Z","ended_at":"2026-12-16T01:12:00Z",
            "device_started_at_ms":1797382800000,"device_ended_at_ms":1797383520000,
            "timezone":"Asia/Shanghai","clock_status":"device_unverified","interrupted":False,
            "segments":[{"started_at":"2026-12-16T01:00:00Z","ended_at":"2026-12-16T01:05:00Z","audio_start_ms":0,"audio_end_ms":300000},
                        {"started_at":"2026-12-16T01:10:00Z","ended_at":"2026-12-16T01:12:00Z","audio_start_ms":300000,"audio_end_ms":420000}]}


def test_observed_pause_intervals_and_old_record_unknown(client,settings):
    phone=pair(client,settings)
    observed=timeline()
    # Derive fixture raw clock directly from the fixed UTC observations.
    from datetime import datetime
    for field,raw in (("started_at","device_started_at_ms"),("ended_at","device_ended_at_ms")):
        observed[raw]=int(datetime.fromisoformat(observed[field].replace("Z","+00:00")).timestamp()*1000)
    rec=create_recording(client,phone["token"],b"abcd",recording_timeline=observed,duration_s=420)
    path=f"/api/v1/recordings/{rec['recording_id']}/timeline"
    assert client.get(path,headers=auth(phone["token"])).json()["recording_timeline"]==observed
    duplicate=create_recording(client,phone["token"],b"abcd",recording_timeline=observed,duration_s=420)
    assert duplicate["recording_id"]==rec["recording_id"]
    old=create_recording(client,phone["token"],b"efgh",client_upload_id="legacy")
    assert client.get(f"/api/v1/recordings/{old['recording_id']}/timeline",headers=auth(phone["token"])).json()["recording_timeline"] is None


def test_interrupted_unknown_endpoint_and_clock_change_are_preserved():
    value=timeline()
    value.update(ended_at=None,device_ended_at_ms=None,interrupted=True)
    value["segments"][-1].update(ended_at=None,audio_end_ms=None)
    # Fixture observations are canonical and raw values verified separately.
    from datetime import datetime
    value["device_started_at_ms"]=int(datetime.fromisoformat(value["started_at"].replace("Z","+00:00")).timestamp()*1000)
    assert Timeline.model_validate(value).segments[-1].ended_at is None
    value["clock_status"]="device_clock_changed"
    value["segments"][0]["ended_at"]="2026-12-16T00:59:00Z"
    assert Timeline.model_validate(value).clock_status=="device_clock_changed"


@pytest.mark.parametrize("mutate",[
    lambda x:x.update(timezone="Not/AZone"),
    lambda x:x.update(interrupted=False,ended_at=None,device_ended_at_ms=None),
    lambda x:x["segments"][1].update(audio_start_ms=1),
    lambda x:x["segments"][0].update(audio_end_ms=-1),
    lambda x:x.update(clock_status="trusted"),
    lambda x:x.update(cookie="must_not_be_accepted"),
])
def test_invalid_or_invented_timeline_is_rejected(mutate):
    value=timeline()
    from datetime import datetime
    for field,raw in (("started_at","device_started_at_ms"),("ended_at","device_ended_at_ms")):
        value[raw]=int(datetime.fromisoformat(value[field].replace("Z","+00:00")).timestamp()*1000)
    mutate(value)
    with pytest.raises(ValueError):
        Timeline.model_validate(value)


def test_duplicate_timeline_mismatch_and_other_owner_rejected(client,settings):
    a=pair_user(client,register_user(client,settings,"timeline.a"))
    b=pair_user(client,register_user(client,settings,"timeline.b"))
    rec=create_recording(client,a["token"],b"abcd")
    assert client.get(f"/api/v1/recordings/{rec['recording_id']}/timeline",headers=auth(b["token"])).status_code==404
    payload={"title":"same","filename":"demo.m4a","size_bytes":4,"sha256":__import__("hashlib").sha256(b"abcd").hexdigest(),"client_upload_id":"upload-1","recording_timeline":timeline()}
    from datetime import datetime
    for field,raw in (("started_at","device_started_at_ms"),("ended_at","device_ended_at_ms")):
        payload["recording_timeline"][raw]=int(datetime.fromisoformat(payload["recording_timeline"][field].replace("Z","+00:00")).timestamp()*1000)
    assert client.post("/api/v1/recordings",headers=auth(a["token"]),json=payload).status_code==409


def test_persistent_watermarks_observe_another_process_and_do_not_cross_owner(client,settings):
    a=register_user(client,settings,"cursor.a")["user"]["id"]
    b=register_user(client,settings,"cursor.b")["user"]["id"]
    before_a=sync_events.current_version(settings.db_path,a,"todos")
    before_b=sync_events.current_version(settings.db_path,b,"todos")
    script="from server.db import connect;import sys;db=connect(sys.argv[1]);db.execute(\"INSERT INTO todos(id,user_id,title,created_at,updated_at) VALUES ('child-todo',?,'synthetic','2026-12-16T00:00:00Z','2026-12-16T00:00:00Z')\",(sys.argv[2],));db.commit();db.close()"
    subprocess.run([sys.executable,"-B","-c",script,str(settings.db_path),a],check=True,capture_output=True,timeout=15)
    after=sync_events.current_version(settings.db_path,a,"todos")
    assert after>before_a and after<=sync_events.MAX_SAFE_INTEGER
    assert sync_events.current_version(settings.db_path,b,"todos")==before_b
    create_app(settings)
    assert sync_events.current_version(settings.db_path,a,"todos")==after
    assert asyncio.run(sync_events.poll(settings.db_path,a,"todos",after,0))["changed"] is False
    reset=asyncio.run(sync_events.poll(settings.db_path,a,"todos",10**18,0))
    assert reset=={"version":after,"changed":True}


def test_watermarks_rollback_with_business_transaction(client,settings):
    before=sync_events.current_version(settings.db_path,"legacy-owner","todos")
    db=connect(settings.db_path)
    db.execute("INSERT INTO todos(id,title,created_at,updated_at) VALUES ('rollback','synthetic','x','x')")
    db.rollback();db.close()
    assert sync_events.current_version(settings.db_path,"legacy-owner","todos")==before
