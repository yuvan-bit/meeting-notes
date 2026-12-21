from __future__ import annotations

import base64
import hashlib
import json

from server.db import connect

from .conftest import auth, complete, create_recording, upload_all_chunks
from .test_accounts import pair_user, register_user
from .test_note_import import import_note


def _owners(client, settings):
    a = register_user(client, settings, "resources.a")
    b = register_user(client, settings, "resources.b")
    return a, b


def test_notes_and_files_are_private_including_pc_writes(client, settings):
    a, b = _owners(client, settings)
    phone_a, phone_b = pair_user(client, a), pair_user(client, b)
    pc_a, pc_b = pair_user(client, a, "pc"), pair_user(client, b, "pc")
    bodies = []
    for index, pc in enumerate((pc_a, pc_b)):
        result = import_note(client, pc["token"], local_id="same-local-note",
                             title=f"synthetic owner {index}", minutes=f"# synthetic owner {index}\n")
        assert result.status_code == 201, result.text
        bodies.append(result.json())
    assert bodies[0]["job_id"] != bodies[1]["job_id"]
    for index, phone in enumerate((phone_a, phone_b)):
        listing = client.get("/api/v1/notes", headers=auth(phone["token"])).json()
        assert listing["total"] == 1
        assert [row["job_id"] for row in listing["items"]] == [bodies[index]["job_id"]]
        own_file = client.get(f"/api/v1/notes/{bodies[index]['job_id']}/files/minutes.md", headers=auth(phone["token"]))
        assert own_file.status_code == 200 and own_file.text == f"# synthetic owner {index}\n"
    foreign_path = f"/api/v1/notes/{bodies[0]['job_id']}"
    for caller in (phone_b, pc_b):
        assert client.get(foreign_path, headers=auth(caller["token"])).status_code == 404
        assert client.get(f"{foreign_path}/files/minutes.md", headers=auth(caller["token"])).status_code == 404
        assert client.post(f"{foreign_path}/pin", json={"pinned": True}, headers=auth(caller["token"])).status_code == 404
    assert client.patch(foreign_path, json={"topic": "intrusion"}, headers=auth(pc_b["token"])).status_code == 404
    summary = {
        "topic": "intrusion", "summary": "intrusion", "provider": "synthetic",
        "minutes": "# intrusion", "transcript_sha256": hashlib.sha256(b"transcript\n").hexdigest(),
        "parents": [hashlib.sha256(b"# synthetic owner 0\n").hexdigest()],
    }
    assert client.post(f"{foreign_path}/summary", json=summary, headers=auth(pc_b["token"])).status_code == 404
    assert client.get("/api/v1/notes?q=synthetic%20owner%200", headers=auth(phone_b["token"])).json()["total"] == 0
    own_patch = client.patch(foreign_path, json={"topic": "own edit", "summary": "own summary"}, headers=auth(pc_a["token"]))
    assert own_patch.status_code == 200, own_patch.text
    assert client.post(f"{foreign_path}/pin", json={"pinned": True}, headers=auth(phone_a["token"])).status_code == 200
    assert client.get(foreign_path, headers=auth(phone_a["token"])).json()["topic"] == "own edit"
    assert client.get(f"/api/v1/notes/{bodies[1]['job_id']}", headers=auth(phone_b["token"])).json()["pinned"] is False


def test_recording_list_audio_and_upload_controls_are_private(client, settings):
    a, b = _owners(client, settings)
    phone_a, phone_b = pair_user(client, a), pair_user(client, b)
    data_a, data_b = b"SYNTH-A!", b"SYNTH-B!"
    recording_a = create_recording(client, phone_a["token"], data_a)
    recording_b = create_recording(client, phone_b["token"], data_b)
    assert recording_a["recording_id"] != recording_b["recording_id"]
    rid_a, rid_b = recording_a["recording_id"], recording_b["recording_id"]
    for phone, expected in ((phone_a, rid_a), (phone_b, rid_b)):
        listing = client.get("/api/v1/recordings", headers=auth(phone["token"])).json()["items"]
        assert [row["id"] for row in listing] == [expected]
    for caller, foreign in ((phone_a, rid_b), (phone_b, rid_a)):
        path = f"/api/v1/recordings/{foreign}"
        assert client.get(path, headers=auth(caller["token"])).status_code == 404
        assert client.get(f"{path}/audio", headers=auth(caller["token"])).status_code == 404
        assert client.get(f"{path}/chunks", headers=auth(caller["token"])).status_code == 404
        assert client.put(f"{path}/chunks/0", content=b"EVIL", headers=auth(caller["token"])).status_code == 404
        assert client.post(f"{path}/complete", headers=auth(caller["token"])).status_code == 404
    for phone, recording, data in ((phone_a, recording_a, data_a), (phone_b, recording_b, data_b)):
        upload_all_chunks(client, phone["token"], recording, data)
        complete(client, phone["token"], recording["recording_id"])
        own_audio = client.get(f"/api/v1/recordings/{recording['recording_id']}/audio", headers=auth(phone["token"]))
        assert own_audio.status_code == 200 and own_audio.content == data
    # Availability must not reveal another account's completed or cleaned files.
    assert client.get(f"/api/v1/recordings/{rid_a}/audio", headers=auth(phone_b["token"])).status_code == 404
    db = connect(settings.db_path)
    try:
        with db:
            db.execute("UPDATE recordings SET audio_deleted_at='2026-12-17T00:00:00Z' WHERE id=?", (rid_a,))
        assert client.get(f"/api/v1/recordings/{rid_a}/audio", headers=auth(phone_a["token"])).status_code == 410
        assert client.get(f"/api/v1/recordings/{rid_a}/audio", headers=auth(phone_b["token"])).status_code == 404
    finally:
        db.close()


def _create_todo(client, phone, number):
    response = client.post("/api/v1/todos", json={"title": f"synthetic task {number}",
                            "client_todo_id": f"same-client-{number}", "source_client_msg_id": f"same-message-{number}"},
                           headers=auth(phone["token"]))
    assert response.status_code == 201, response.text
    return response.json()


def test_todo_guessing_edits_status_and_deletion_are_private(client, settings):
    a, b = _owners(client, settings)
    phone_a, phone_b = pair_user(client, a), pair_user(client, b)
    todo_a, todo_b = _create_todo(client, phone_a, 1), _create_todo(client, phone_b, 1)
    assert todo_a["id"] != todo_b["id"]
    path = f"/api/v1/todos/{todo_a['id']}"
    assert client.patch(path, json={"title": "intrusion"}, headers=auth(phone_b["token"])).status_code == 404
    for action in ("complete", "reopen", "dismiss"):
        assert client.post(f"{path}/{action}", headers=auth(phone_b["token"])).status_code == 404
    assert client.delete(path, headers=auth(phone_b["token"])).status_code == 404
    # Stale edits return only a caller-owned conflict record.
    stale = {"title": "stale", "client_updated_at": "2000-01-01T00:00:00Z"}
    assert client.patch(path, json=stale, headers=auth(phone_b["token"])).status_code == 404
    own_conflict = client.patch(path, json=stale, headers=auth(phone_a["token"]))
    assert own_conflict.status_code == 409 and own_conflict.json()["item"]["id"] == todo_a["id"]
    assert client.post(f"{path}/complete", headers=auth(phone_a["token"])).status_code == 200
    assert client.get("/api/v1/todos?scope=completed", headers=auth(phone_b["token"])).json()["items"] == []
    assert client.delete(path, headers=auth(phone_a["token"])).status_code == 200
    # Tombstones remain private even after the live object disappears.
    assert client.delete(path, headers=auth(phone_b["token"])).status_code == 404
    listing_a = client.get("/api/v1/todos?scope=all", headers=auth(phone_a["token"])).json()
    listing_b = client.get("/api/v1/todos?scope=all", headers=auth(phone_b["token"])).json()
    assert listing_a["deleted_ids"] == [todo_a["id"]]
    assert listing_b["deleted_ids"] == []
    assert [row["id"] for row in listing_b["items"]] == [todo_b["id"]]
    assert client.delete("/api/v1/todos?all=true", headers=auth(phone_a["token"])).json()["deleted"] == 0
    assert client.delete("/api/v1/todos?all=true", headers=auth(phone_b["token"])).json()["deleted"] == 1
    assert client.get("/api/v1/todos?scope=all", headers=auth(phone_b["token"])).json()["deleted_ids"] == [todo_b["id"]]


def test_todo_paging_cursors_and_same_owner_devices_do_not_leak(client, settings):
    a, b = _owners(client, settings)
    phone_a, second_a, phone_b = pair_user(client, a), pair_user(client, a), pair_user(client, b)
    a_ids = {_create_todo(client, phone_a, index)["id"] for index in range(3)}
    b_ids = {_create_todo(client, phone_b, index)["id"] for index in range(3)}
    assert not a_ids & b_ids
    page_path = "/api/v1/todos?scope=all&limit=1"
    page_a = client.get(page_path, headers=auth(phone_a["token"])).json()
    assert page_a["next_cursor"]
    observed = {page_a["items"][0]["id"]}
    cursor = page_a["next_cursor"]
    while cursor:
        page = client.get("/api/v1/todos", params={"scope": "all", "limit": 1, "cursor": cursor},
                          headers=auth(second_a["token"])).json()
        observed.update(row["id"] for row in page["items"])
        cursor = page["next_cursor"]
    assert observed == a_ids
    replayed = client.get("/api/v1/todos", params={"scope": "all", "limit": 1, "cursor": page_a["next_cursor"]},
                          headers=auth(phone_b["token"])).json()
    assert {row["id"] for row in replayed["items"]} <= b_ids
    # A cursor is a page position, never authorization to the embedded ID.
    forged = base64.urlsafe_b64encode(json.dumps({"u": "2000-01-01T00:00:00Z",
                                                 "id": next(iter(a_ids)), "user_id": a["user"]["id"]}).encode()).decode()
    page_b = client.get("/api/v1/todos?scope=all", params={"cursor": forged}, headers=auth(phone_b["token"])).json()
    assert {row["id"] for row in page_b["items"]} == b_ids
    assert client.delete("/api/v1/todos?all=true", headers=auth(second_a["token"])).json()["deleted"] == 3
    assert client.get("/api/v1/todos?scope=all&since=2000-01-01T00:00:00Z", headers=auth(phone_b["token"])).json()["deleted_ids"] == []
    assert {row["id"] for row in client.get("/api/v1/todos", headers=auth(phone_b["token"])).json()["items"]} == b_ids
