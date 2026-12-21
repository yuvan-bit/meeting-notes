"""Conservative recording-task extraction, with owner checks and monotonic emphasis.

This is an evidence filter, not an AI response parser. It only creates tasks from
verbatim transcript clauses. Missing or uncertain identity becomes a suggestion;
an unrelated speaker's first-person commitment never becomes the user's task.
"""
from __future__ import annotations

from dataclasses import dataclass
from datetime import datetime, timedelta, timezone
import hashlib
import json
import re
import sqlite3
from zoneinfo import ZoneInfo

from .chat_common import write_todo_event
from .config import Settings
from .utils import iso, parse_iso, utcnow

_ACTION = re.compile(r"提交|上交|交.{0,5}(?:报告|作业|材料)|完成|填写|上传|准备|负责|整理|打印|核对|回复|报名|参加|出席|带上|练习|预习|复习|背诵")
_NOT_TASK = re.compile(r"已经|已完成|已提交|完成了|不用|无需|不必|取消|自愿|有兴趣|有意向|谁愿意|有人愿意|据说|引用|假如|如果.{0,8}(?:需要|愿意)")
_COLLECTIVE = re.compile(r"全班|全体同学|所有同学|每位同学|每个同学|大家")


@dataclass(frozen=True)
class RecordingTask:
    evidence: str
    confirmed: bool
    reason: str
    due_at: str | None = None
    due_date: str | None = None
    due_text: str = ""


def _named(text: str, name: str) -> bool:
    return bool(name.strip() and re.search(
        r"(?:^|[\s@,，:：;；、]|请|麻烦|由)" + re.escape(name.strip()) +
        r"(?=$|[\s,，:：;；、]|请|负责|记得|务必|需要|(?:同学)?(?:请|负责)|今[天晚]|明[天早晚]|后天)", text))


def _collective_requested(text: str) -> bool:
    collective = _COLLECTIVE.search(text)
    if not collective or not _ACTION.search(text, collective.end()):
        return False
    if re.match(r"(?:同学)?的", text[collective.end():]):
        return False
    prefix = text[:collective.start()]
    # “小张整理大家的报告” and “小张提醒大家交作业” assign work to
    # a coordinator. A group mentioned as that task's object is not its recipient.
    return not (_ACTION.search(prefix) or re.search(
        r"通知|提醒|告知|转告|督促|协助|指导|组织|带领|帮助|让|叫", prefix))


def _deadline(text: str, at: datetime | None = None) -> tuple[str | None, str | None, str]:
    # Without verified recording UTC do not turn 明天 or 下周 into invented dates.
    dates = list(re.finditer(r"(20\d{2})[-年/](\d{1,2})[-月/](\d{1,2})日?", text))
    clocks = list(re.finditer(r"(?<!\d)([01]?\d|2[0-3])(?::([0-5]\d)|[点时](半|[0-5]?\d分?)?)(?!\d)", text))
    label = " ".join(match.group() for match in dates + clocks)[:80]
    relative = list(re.finditer(r"大后天|后天|明天|明早|明晚|今天|今晚", text))
    if dates and relative:
        return None, None, label
    if len(dates) != 1:
        if at is not None and not dates and len(relative) == 1 and not re.search(r"下周|本周|或者|或|昨天|前天", text):
            day = (at + timedelta(days={"明天": 1, "明早": 1, "明晚": 1, "后天": 2, "大后天": 3}.get(relative[0].group(), 0))).date()
            if len(clocks) == 1:
                clock = clocks[0]
                hour = int(clock.group(1))
                if 1 <= hour <= 11 and re.search(r"下午|晚上|今晚|明晚", text):
                    hour += 12
                minute = int(clock.group(2)) if clock.group(2) is not None else 30 if clock.group(3) == "半" else int((clock.group(3) or "0").rstrip("分"))
                due = datetime.combine(day, datetime.min.time()).replace(hour=hour, minute=minute, tzinfo=at.tzinfo)
                if due.replace(fold=0).utcoffset() == due.replace(fold=1).utcoffset():
                    return iso(due.astimezone(timezone.utc)), None, relative[0].group() + clock.group()
            return None, day.isoformat(), relative[0].group()
        relative = re.search(r"(?:今天|明天|后天|下周|本周|周[一二三四五六日天]).{0,15}?(?:前|截止|$)", text)
        return None, None, relative.group()[:80] if relative else label
    try:
        match = dates[0]
        day = datetime(*(int(match.group(i)) for i in (1, 2, 3))).date().isoformat()
        if at is not None and len(clocks) == 1 and not relative:
            clock = clocks[0]
            hour = int(clock.group(1))
            if 1 <= hour <= 11 and re.search(r"下午|晚上", text):
                hour += 12
            minute = int(clock.group(2)) if clock.group(2) is not None else 30 if clock.group(3) == "半" else int((clock.group(3) or "0").rstrip("分"))
            due = datetime.fromisoformat(day).replace(hour=hour, minute=minute, tzinfo=at.tzinfo)
            if due.replace(fold=0).utcoffset() == due.replace(fold=1).utcoffset():
                return iso(due.astimezone(timezone.utc)), None, label
        # A clock without a proven timezone is date-level, never guessed UTC.
        return None, day, label
    except ValueError:
        return None, None, label


def recording_task_candidates(
    transcript: str, *, names: list[str], uncertain_names: list[str] | None = None,
    class_names: list[str] | None = None, confirmed_course: bool = False, content_type: str = "auto",
    occurred_at: datetime | None = None,
) -> list[RecordingTask]:
    result: list[RecordingTask] = []
    seen: set[str] = set()
    # A clause is the smallest evidence boundary. Tables and diarized lines keep
    # each recipient separate instead of pooling all names and actions together.
    for raw in re.split(r"[。！？!?\n\r]+", transcript):
        text = raw.strip().strip("-•* 	")
        if not 2 <= len(text) <= 200 or not _ACTION.search(text) or _NOT_TASK.search(text):
            continue
        explicit = [name for name in names if _named(text, name)]
        possible = [name for name in (uncertain_names or []) if _named(text, name)]
        group_evidence = content_type == "course" and _collective_requested(text) and (
            confirmed_course or any(name and name in text for name in class_names or []))
        # Named other-person clauses must not be picked up through a generic
        # class word later in that same line. First-person claims need a named speaker.
        if not explicit and re.search(r"(?:^|[：:])我(?:来|会|负责|准备)", text):
            continue
        if not explicit and not possible and not group_evidence:
            continue
        if text in seen:
            continue
        seen.add(text)
        due_at, due_date, due_text = _deadline(text, occurred_at)
        confirmed = bool(explicit or group_evidence)
        reason = ("录音原文明确点名本人" if explicit else "课程与本人档案共同证明全员作业" if group_evidence
                  else "原文出现本人身份线索，但录音时刻或档案版本待核对")
        result.append(RecordingTask(text, confirmed, reason, due_at, due_date, due_text))
        if len(result) >= 100:
            break
    return result


def _active(version: dict, at: datetime) -> bool:
    return ((not version.get("effective_from") or parse_iso(version["effective_from"]) <= at) and
            (not version.get("effective_until") or at < parse_iso(version["effective_until"])))


def _task_anchor(text: str) -> str:
    text = re.sub(r"20\d{2}[-年/]\d{1,2}[-月/]\d{1,2}日?", "", text)
    text = re.sub(r"(?:大后天|后天|明天|明早|明晚|今天|今晚|下周[一二三四五六日天]?|本周[一二三四五六日天]?|周[一二三四五六日天])", "", text)
    text = re.sub(r"(?:上午|下午|晚上|中午|凌晨)?\d{1,2}(?:[:：]\d{2}|[点时](?:半|\d{1,2}分?)?)(?:之前|以前|前)?", "", text)
    return re.sub(r"[\s,，:：;；、]", "", text).strip()


def trusted_recording_range(db, settings, note, owner):
    """Return the server-verified capture window, or None when it cannot be trusted."""
    from .recording_clock import corrected_segments

    recording = db.execute(
        "SELECT r.* FROM recordings r JOIN jobs j ON j.recording_id=r.id AND j.user_id=r.user_id "
        "WHERE j.id=? AND r.user_id=?", (note["job_id"], owner),
    ).fetchone()
    timeline = db.execute(
        "SELECT payload_json FROM recording_timelines WHERE recording_id=? AND user_id=?",
        (recording["id"], owner),
    ).fetchone() if recording else None
    if not timeline:
        return None
    data = json.loads(timeline[0])
    corrected, _ = corrected_segments(settings, recording, data)
    if not corrected:
        return None
    intervals, error = corrected
    if not intervals or not 0 <= error <= 10_000:
        return None
    margin = timedelta(milliseconds=error)
    return min(a for a, _ in intervals) - margin, max(b for _, b in intervals) + margin, data["timezone"]


def sync_recording_tasks(
    db: sqlite3.Connection, settings: Settings, note_id: str, *, user_id: str,
    transcript: str, occurred_at: str | None = None, course_ids: tuple[str, ...] = (),
) -> int:
    """Call in the note publication transaction. Never commits or changes existing tasks.

    occurred_at must be supplied only with trustworthy evidence, not upload time.
    course_ids are personal-sync course IDs, never independent-publication IDs.
    """
    note = db.execute("SELECT * FROM notes WHERE id=? AND user_id=?", (note_id, user_id)).fetchone()
    if note is None:
        return 0
    profiles = db.execute(
        "SELECT payload_json FROM personal_objects WHERE user_id=? AND kind='profile' AND deleted_at IS NULL",
        (user_id,),
    ).fetchall()
    if len(profiles) != 1:
        return 0
    try:
        data = json.loads(profiles[0]["payload_json"])
        versions = data.get("history", {}).get("versions", []) if data.get("history") is not None else [data]
        trusted = trusted_recording_range(db, settings, note, user_id) if not occurred_at else None
        at = parse_iso(occurred_at) if occurred_at else trusted[0] if trusted else None
        until = trusted[1] if trusted else at
        resolved = [v for v in versions if _active(v, at) and _active(v, until)] if at else [
            v for v in versions if not v.get("effective_from") and not v.get("effective_until")]
        if at is not None and any(
            version not in resolved and (not version.get("effective_from") or parse_iso(version["effective_from"]) <= until)
            and (not version.get("effective_until") or parse_iso(version["effective_until"]) > at)
            for version in versions
        ):
            resolved = []
        active = resolved[0] if len(resolved) == 1 else {}
        names = [n for n in active.get("names", []) if isinstance(n, str) and n.strip()]
        uncertain = sorted({n for version in versions for n in version.get("names", [])
                            if isinstance(n, str) and n.strip()} - set(names))
        content_type = note["content_type"]
        if content_type == "auto" and re.search(r"本节课|这节课|课后作业|同学们.{0,20}(?:上课|作业)", transcript):
            content_type = "course"
        local_at = at.astimezone(ZoneInfo(trusted[2])) if trusted and at.astimezone(ZoneInfo(trusted[2])).date() == until.astimezone(ZoneInfo(trusted[2])).date() else None
        candidates = recording_task_candidates(
            transcript, names=names, uncertain_names=uncertain, class_names=active.get("class_names", []),
            confirmed_course=bool(set(active.get("course_ids", [])) & set(course_ids)), content_type=content_type,
            occurred_at=local_at,
        )
    except (TypeError, ValueError, KeyError):
        # Invalid identity never widens responsibility. Let profile repair proceed separately.
        return 0
    now = iso()
    created = 0
    for candidate in candidates:
        digest = hashlib.sha256(f"{user_id}\0{note_id}\0{_task_anchor(candidate.evidence)}".encode()).hexdigest()
        task_id = "todo_rec_" + digest[:24]
        # ID includes the stable original evidence, not a result revision/deadline.
        # Done/deleted/cancelled emphasis remains closed across reruns and restarts.
        if db.execute("SELECT 1 FROM todos WHERE id=?", (task_id,)).fetchone():
            continue
        db.execute(
            "INSERT INTO todos(id,user_id,source_note_id,title,detail,assignee,for_me,owner_confidence,"
            "due_at,due_date,due_text,due_precision,status,confidence,evidence,dedupe_key,created_at,updated_at,"
            "prominence_started_at) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
            (task_id, user_id, note_id, candidate.evidence[:settings.todo_title_max_chars], candidate.reason,
             "me" if candidate.confirmed else "unknown", int(candidate.confirmed), 1.0 if candidate.confirmed else .4,
             candidate.due_at, candidate.due_date, candidate.due_text, "datetime" if candidate.due_at else "date" if candidate.due_date else "none",
             "open" if candidate.confirmed else "suggested", 1.0 if candidate.confirmed else .4,
             candidate.evidence[:settings.todo_evidence_max_chars], digest, now, now, now if candidate.confirmed else None),
        )
        if candidate.due_date and local_at is not None:
            db.execute("UPDATE todos SET due_timezone=? WHERE id=?", (trusted[2], task_id))
        write_todo_event(db, todo_id=task_id, event_type="recording_task", message=candidate.evidence)
        created += 1
    return created
