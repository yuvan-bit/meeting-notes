"""Validate provider timing without inventing alignment or speaker identities."""
import json
import math


def _utf8_text(value: object, limit: int) -> bool:
    if not isinstance(value, str) or not value.strip() or len(value) > limit or "\x00" in value:
        return False
    try:
        value.encode("utf-8")
    except UnicodeError:
        return False
    return True


def timing_files(payload: dict) -> dict[str, bytes]:
    raw = payload.get("words")
    words = []
    status = "not_provided"
    if raw is not None and (not isinstance(raw, list) or len(raw) > 200000):
        status = "invalid"
    elif isinstance(raw, list) and raw:
        status = "provided"
        previous = 0
        for item in raw:
            if not isinstance(item, dict):
                status = "invalid"
                break
            start, end, text = item.get("start"), item.get("end"), item.get("text")
            if (type(start) is not int or type(end) is not int or not 0 <= start <= end <= 7*86400000 or
                    start < previous or not _utf8_text(text, 4000)):
                status = "invalid"
                break
            word = {"start_ms": start, "end_ms": end, "text": text}
            confidence = item.get("confidence")
            # Check the range before isfinite: JSON integers can be larger than
            # a float and must not turn optional metadata into a failed result.
            if type(confidence) in (int, float) and 0 <= confidence <= 1 and math.isfinite(confidence):
                word["confidence"] = confidence
            speaker = item.get("speaker")
            if (_utf8_text(speaker, 100) and
                    not any(ord(char) < 32 or ord(char) == 127 for char in speaker)):
                word["speaker"] = speaker
            words.append(word)
            previous = start
    if status != "provided":
        words = []
    data = {"version": 1, "timing_status": status, "time_unit": "milliseconds",
            "offset_origin": "uploaded_audio_start", "words": words}
    return {"transcript.json": json.dumps(data, ensure_ascii=False, separators=(",", ":")).encode("utf-8")}
