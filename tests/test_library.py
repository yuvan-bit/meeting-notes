from __future__ import annotations

from app.library import derive_summary, derive_topic, is_generic_topic


def test_derive_topic_uses_structured_section() -> None:
    minutes = (
        "# 课程笔记\n\n"
        "## 课程主题\n"
        "英语图表题教学（Reading & Charts）\n\n"
        "## 核心概念\n"
        "- 柱状图\n"
    )
    assert derive_topic(minutes, "course") == "英语图表题教学（Reading & Charts）"


def test_derive_topic_uses_document_heading_without_template() -> None:
    minutes = (
        "# 会议纪要：网络安全、防诈骗及国际安全案例分享\n\n"
        "这是一份基于转写整理的纪要。\n\n"
        "## 一、网络安全\n"
        "- 事件背景\n"
    )
    assert derive_topic(minutes, "meeting") == "网络安全、防诈骗及国际安全案例分享"


def test_derive_topic_uses_prose_description() -> None:
    minutes = (
        "基于您提供的会议记录片段，这是一份关于**艺术摄影与拼贴创作课程**的整理摘要。\n\n"
        "### 课程核心内容梳理\n"
        "- 作业提交与反馈\n"
    )
    assert derive_topic(minutes, "course") == "艺术摄影与拼贴创作课程"


def test_derive_topic_prefers_core_segment_heading_over_meta() -> None:
    minutes = (
        "### 📊 语音转写质量分析报告\n\n"
        "根据您提供的文本内容，这是一份关于语音转写质量评估报告。\n\n"
        "##### **第 17-18 段：定格动画教学 (核心知识点)**\n"
        "- 逐帧拍摄\n"
    )
    assert derive_topic(minutes, "course") == "定格动画教学"


def test_derive_topic_never_falls_back_to_generic_filename() -> None:
    minutes = "# 课程笔记\n\n## 核心概念\n"
    topic = derive_topic(minutes, "course", fallbacks=("audio",))
    assert topic == "未命名课程"
    assert not is_generic_topic(topic) or topic.startswith("未命名")


def test_is_generic_topic_recognizes_filenames() -> None:
    for value in ("audio", "audio.m4a", "录音", "未命名录音 10-27 16:00", "untitled"):
        assert is_generic_topic(value), value
    assert not is_generic_topic("艺术摄影与拼贴创作课程")


def test_derive_summary_uses_exact_section_not_contains_match() -> None:
    minutes = (
        "# 课程笔记\n\n"
        "### 2. 各段落内容摘要与待确认点\n"
        "- 要点：逐段分析。\n\n"
        "## 一句话概括\n"
        "围绕图表阅读讲解柱状图、饼图和折线图。\n"
    )
    assert derive_summary(minutes) == "围绕图表阅读讲解柱状图、饼图和折线图"
