from __future__ import annotations

from copy import deepcopy
from dataclasses import replace
from datetime import datetime, timedelta, timezone

import pytest

from server import recording_clock
from server.recording_clock import ClockProbe, MAX_AGE_MS, corrected_segments, issue_receipt

from .conftest import auth, pair


def _iso(ms):
    return datetime.fromtimestamp(ms/1000, timezone.utc).isoformat(timespec="milliseconds").replace("+00:00", "Z")


def signed_timeline(settings, *, owner="legacy-owner", device="clock-phone",
                    intervals=((60_000, 10*60_000),), server_time="2026-12-17T02:00:00Z",
                    device_offset_ms=5*60_000):
    """Operational fixture: server clock is trusted, device is five minutes fast.

    Intervals are offsets from 02:00 UTC and can contain arbitrary real pauses.
    The proof is captured 30 seconds before recording; upload time is absent.
    """
    target = int(datetime.fromisoformat(server_time.replace("Z", "+00:00")).timestamp()*1000)
    probe_server = target-30_000
    probe_wall = probe_server+device_offset_ms
    elapsed = 1_000_000
    start_elapsed = elapsed+30_100+intervals[0][0]
    end_elapsed = elapsed+30_100+intervals[-1][1]
    wall_start = probe_wall+(start_elapsed-elapsed)
    wall_end = probe_wall+(end_elapsed-elapsed)
    probe = ClockProbe(wall_ms=probe_wall, elapsed_ms=elapsed, boot_id="boot-synthetic")
    receipt = issue_receipt(settings, {"id":device,"user_id":owner}, probe, now_ms=probe_server)
    segments = []
    audio = 0
    for begin, end in intervals:
        duration = end-begin
        segments.append({"started_at":_iso(probe_wall+30_100+begin), "ended_at":_iso(probe_wall+30_100+end),
                         "audio_start_ms":audio,"audio_end_ms":audio+duration})
        audio += duration
    return {"version":1,"started_at":_iso(wall_start),"ended_at":_iso(wall_end),
            "device_started_at_ms":wall_start,"device_ended_at_ms":wall_end,"timezone":"Asia/Shanghai",
            "clock_status":"device_unverified","interrupted":False,"segments":segments,
            "clock_anchor":{"receipt":receipt,"boot_id":"boot-synthetic","received_elapsed_ms":elapsed+200,
                            "recording_started_elapsed_ms":start_elapsed,"recording_ended_elapsed_ms":end_elapsed}}


def test_receipt_corrects_only_capture_time_and_retains_pause_intervals(settings):
    timeline = signed_timeline(settings, intervals=((60_000,600_000),(2100_000,2700_000)))
    corrected, reason = corrected_segments(settings,{"user_id":"legacy-owner","device_id":"clock-phone"},timeline)
    assert reason == "ntp_bound"
    intervals, error = corrected
    assert [(a.isoformat(), b.isoformat()) for a,b in intervals] == [
        ("2026-12-17T02:01:00+00:00","2026-12-17T02:10:00+00:00"),
        ("2026-12-17T02:35:00+00:00","2026-12-17T02:45:00+00:00")]
    assert sum((b-a).total_seconds() for a,b in intervals) == 19*60
    assert 4000 < error < 10000
    # No datetime.now()/upload timestamp comparison: tomorrow upload of this
    # correctly bounded historical recording must preserve the same intervals.
    assert corrected_segments(settings,{"user_id":"legacy-owner","device_id":"clock-phone"},deepcopy(timeline))[0] == corrected


@pytest.mark.parametrize("mutate,reason", [
    (lambda t: t["clock_anchor"].update(receipt=t["clock_anchor"]["receipt"][:-1]+"x"), "invalid_time_receipt"),
    (lambda t: t["clock_anchor"].update(boot_id="rebooted"), "time_receipt_boot_mismatch"),
    (lambda t: t["clock_anchor"].pop("boot_id"), "time_receipt_boot_mismatch"),
    (lambda t: t["clock_anchor"].update(recording_started_elapsed_ms=1), "time_receipt_expired"),
    (lambda t: t["clock_anchor"].update(recording_started_elapsed_ms=1_000_200+MAX_AGE_MS+1), "time_receipt_expired"),
    (lambda t: t.update(clock_status="device_clock_changed"), "time_unverified"),
    (lambda t: t.update(interrupted=True), "time_unverified"),
])
def test_invalid_stale_reboot_or_changed_clock_proofs_never_correct_history(settings,mutate,reason):
    timeline = signed_timeline(settings)
    mutate(timeline)
    result, code = corrected_segments(settings,{"user_id":"legacy-owner","device_id":"clock-phone"},timeline)
    assert result is None and code == reason


def test_receipt_cannot_cross_owner_device_or_use_empty_signing_key(settings):
    timeline = signed_timeline(settings)
    assert corrected_segments(settings,{"user_id":"someone-else","device_id":"clock-phone"},timeline) == (None,"time_receipt_owner_mismatch")
    assert corrected_segments(settings,{"user_id":"legacy-owner","device_id":"another-device"},timeline) == (None,"time_receipt_owner_mismatch")
    assert corrected_segments(replace(settings,pairing_pepper=""),{"user_id":"legacy-owner","device_id":"clock-phone"},timeline) == (None,"time_unverified")


def test_wall_clock_jump_and_segment_audio_mismatch_are_rejected(settings):
    recording={"user_id":"legacy-owner","device_id":"clock-phone"}
    shifted=signed_timeline(settings)
    shifted["clock_anchor"]["recording_ended_elapsed_ms"] += 3000
    assert corrected_segments(settings,recording,shifted) == (None,"device_clock_changed")
    inconsistent=signed_timeline(settings)
    inconsistent["segments"][0]["audio_end_ms"] -= 3000
    assert corrected_segments(settings,recording,inconsistent) == (None,"segment_clock_changed")


def test_ntp_probe_is_phone_only_and_explicitly_unavailable_when_unconfirmed(client,settings,monkeypatch):
    phone=pair(client,settings)
    pc=pair(client,settings,"pc")
    payload={"wall_ms":1_800_000_000_000,"elapsed_ms":5000,"boot_id":"synthetic-boot"}
    monkeypatch.setattr(recording_clock,"synchronized_clock",lambda:False)
    assert client.post("/api/v1/recording-clock",json=payload,headers=auth(phone["token"])).status_code == 503
    monkeypatch.setattr(recording_clock,"synchronized_clock",lambda:True)
    assert client.post("/api/v1/recording-clock",json=payload,headers=auth(pc["token"])).status_code == 403
    assert client.post("/api/v1/recording-clock",json=payload).status_code == 401
    issued=client.post("/api/v1/recording-clock",json=payload,headers=auth(phone["token"]))
    assert issued.status_code == 200 and issued.json()["policy"] == "ntp-synchronized-2s-v1"
    assert issued.json()["max_age_ms"] == MAX_AGE_MS and "." in issued.json()["receipt"]
    assert client.post("/api/v1/recording-clock",json={**payload,"elapsed_ms":True},headers=auth(phone["token"])).status_code == 422
