from __future__ import annotations

import json

import pytest

from app.chat.schema import ChatParseError, parse_result


def _create(**overrides):
    action = {
        "action": "create",
        "title": "把表发给张三",
        "assignee": "me",
        "for_me": True,
        "owner_confidence": 0.9,
        "confidence": 0.85,
        "due_text": "明天下午3点前",
        "due_at": "2026-11-11T07:00:00Z",
        "due_date": "2026-11-11",
        "due_precision": "datetime",
        "due_inferred": True,
        "evidence": "你明天下午3点前把表发我",
        "source_message_ids": ["msg_1"],
    }
    action.update(overrides)
    return action


def test_parse_valid_create_and_payload() -> None:
    parsed = parse_result(
        json.dumps({"actions": [_create()]}, ensure_ascii=False),
        open_todo_ids=set(),
        message_ids={"msg_1"},
    )
    assert len(parsed.actions) == 1
    payload = parsed.payload()[0]
    assert payload["title"] == "把表发给张三"
    assert payload["source_message_ids"] == ["msg_1"]
    assert "due_at" in payload


def test_parse_accepts_code_fence() -> None:
    text = "```json\n" + json.dumps({"actions": []}) + "\n```"
    parsed = parse_result(text)
    assert parsed.actions == []


def test_invalid_action_is_dropped_with_warning() -> None:
    parsed = parse_result(
        json.dumps(
            {
                "actions": [
                    _create(),
                    {"action": "create", "title": ""},
                ]
            },
            ensure_ascii=False,
        ),
        open_todo_ids=set(),
        message_ids={"msg_1"},
    )
    assert len(parsed.actions) == 1
    assert parsed.warnings


def test_all_invalid_raises() -> None:
    with pytest.raises(ChatParseError):
        parse_result(json.dumps({"actions": [{"action": "create"}]}))


def test_update_requires_known_todo() -> None:
    parsed = parse_result(
        json.dumps(
            {
                "actions": [
                    {"action": "update", "todo_id": "todo_1", "title": "新标题"},
                    {"action": "cancel", "todo_id": "todo_missing"},
                ]
            },
            ensure_ascii=False,
        ),
        open_todo_ids={"todo_1"},
        message_ids=set(),
    )
    assert len(parsed.actions) == 1
    assert parsed.actions[0].todo_id == "todo_1"
    assert any("未知待办" in item for item in parsed.warnings)


def test_update_without_changes_is_dropped() -> None:
    with pytest.raises(ChatParseError):
        parse_result(
            json.dumps(
                {
                    "actions": [
                        {"action": "update", "todo_id": "todo_1", "evidence": "原话"}
                    ]
                },
                ensure_ascii=False,
            ),
            open_todo_ids={"todo_1"},
            message_ids=set(),
        )


def test_update_payload_only_contains_given_fields() -> None:
    parsed = parse_result(
        json.dumps(
            {
                "actions": [
                    {
                        "action": "update",
                        "todo_id": "todo_1",
                        "due_date": "2026-11-13",
                        "due_text": "周五前",
                    }
                ]
            },
            ensure_ascii=False,
        ),
        open_todo_ids={"todo_1"},
        message_ids=set(),
    )
    payload = parsed.payload()[0]
    assert "due_at" not in payload
    assert payload["due_date"] == "2026-11-13"


def test_source_message_ids_are_filtered() -> None:
    parsed = parse_result(
        json.dumps(
            {"actions": [_create(source_message_ids=["msg_1", "msg_other"])]},
            ensure_ascii=False,
        ),
        open_todo_ids=set(),
        message_ids={"msg_1"},
    )
    assert parsed.actions[0].source_message_ids == ["msg_1"]
    assert any("过滤" in item for item in parsed.warnings)


def test_action_limit_is_twenty() -> None:
    actions = [_create(title=f"任务{index}") for index in range(25)]
    parsed = parse_result(
        json.dumps({"actions": actions}, ensure_ascii=False),
        open_todo_ids=set(),
        message_ids={"msg_1"},
    )
    assert len(parsed.actions) == 20
    assert any("截断" in item for item in parsed.warnings)


def test_invalid_due_date_fails_when_all_actions_invalid() -> None:
    with pytest.raises(ChatParseError):
        parse_result(
            json.dumps(
                {"actions": [_create(due_date="2026-13-40")]},
                ensure_ascii=False,
            ),
            open_todo_ids=set(),
            message_ids={"msg_1"},
        )
