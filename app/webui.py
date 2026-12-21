from __future__ import annotations

import base64
import inspect
import os
import re
import subprocess
import sys
import traceback
import webbrowser
from pathlib import Path

import gradio as gr

from . import config, web_summary
from .audio import format_ts
from .health import run_checks
from .library import (
    entry_file_paths,
    entry_label,
    entry_path,
    filter_entries,
    list_entries,
    read_text_file,
    rebuild_index,
)
from .pipeline import JobResult, run_pipeline

AUDIO_VIDEO_TYPES = [
    ".wav", ".mp3", ".m4a", ".aac", ".flac", ".ogg", ".opus", ".wma", ".amr",
    ".mp4", ".mkv", ".mov", ".avi", ".webm", ".m4v", ".flv", ".wmv", ".3gp",
]

DOWNLOAD_ORDER = [
    ("纪要 / 笔记", "minutes"),
    ("转写稿 MD", "transcript_md"),
    ("逐字稿 TXT", "transcript_txt"),
    ("字幕 SRT", "transcript_srt"),
    ("转写 JSON", "transcript_json"),
    ("任务信息", "job_json"),
]

CONTENT_TYPES = [
    ("自动识别", "auto"),
    ("会议", "meeting"),
    ("课程", "course"),
]

TEXT_SUFFIXES = {".md", ".txt", ".json", ".srt", ".csv", ".log"}

WORKSPACE_THEME = gr.themes.Soft(
    primary_hue=gr.themes.colors.green,
    secondary_hue=gr.themes.colors.orange,
    neutral_hue=gr.themes.colors.stone,
).set(
    body_background_fill="#F5F1E8",
    body_background_fill_dark="#141C19",
    body_text_color="#203A33",
    body_text_color_dark="#E8E9E3",
    body_text_color_subdued="#65736B",
    body_text_color_subdued_dark="#AEB9B0",
    background_fill_primary="#FFFEFA",
    background_fill_primary_dark="#202A25",
    background_fill_secondary="#EEEAE0",
    background_fill_secondary_dark="#29342E",
    border_color_primary="#D8D8CC",
    border_color_primary_dark="#46554A",
    border_color_accent="#557766",
    border_color_accent_dark="#8EAD98",
    color_accent="#245046",
    color_accent_soft="#E5ECE5",
    color_accent_soft_dark="#2F473B",
    link_text_color="#245046",
    link_text_color_dark="#B9D4C0",
    block_background_fill="#FFFEFA",
    block_background_fill_dark="#202A25",
    block_border_color="#DDDCD1",
    block_border_color_dark="#3E4A42",
    block_label_background_fill="#E5ECE5",
    block_label_background_fill_dark="#304239",
    block_label_border_color="#D5E0D5",
    block_label_border_color_dark="#455A4C",
    block_label_text_color="#163C35",
    block_label_text_color_dark="#D5E4D6",
    block_title_background_fill="#E5ECE5",
    block_title_background_fill_dark="#304239",
    block_title_border_color="#D5E0D5",
    block_title_border_color_dark="#455A4C",
    block_title_text_color="#163C35",
    block_title_text_color_dark="#D5E4D6",
    block_radius="16px",
    block_shadow="0 1px 3px rgba(25, 45, 35, 0.04)",
    button_large_radius="12px",
    button_medium_radius="11px",
    button_small_radius="10px",
    button_primary_background_fill="#163C35",
    button_primary_background_fill_hover="#245046",
    button_primary_background_fill_hover_dark="#527B68",
    button_primary_background_fill_dark="#315B4B",
    button_primary_text_color="#FFFDF8",
    button_primary_text_color_dark="#F8F7F0",
    button_secondary_background_fill="#EEEAE0",
    button_secondary_background_fill_dark="#303C35",
    button_secondary_background_fill_hover="#E5E0D5",
    button_secondary_background_fill_hover_dark="#3A4A40",
    button_secondary_text_color="#354B40",
    button_secondary_text_color_dark="#E8E2D9",
)

WORKSPACE_CSS = r"""
:root {
    --workspace-ink: #163C35;
    --workspace-ink-strong: #102F2B;
    --workspace-paper: #F5F1E8;
    --workspace-leaf: #BACBBE;
    --workspace-gold: #D5B57A;
    --workspace-line: #DDDCD1;
    --workspace-focus: #B07A25;
}
.gradio-container {
    width: 100% !important;
    max-width: 1440px !important;
    margin: 0 auto !important;
    padding: 26px clamp(16px, 3.2vw, 44px) 48px !important;
    color: var(--body-text-color);
}
#workspace-brand-header {
    position: relative;
    margin: 0 0 20px;
    padding: clamp(22px, 3vw, 36px);
    border: 1px solid var(--block-border-color);
    border-radius: 28px;
    background:
        radial-gradient(ellipse at 95% 4%, rgba(213, 181, 122, .2), transparent 38%),
        radial-gradient(ellipse at 0% 100%, rgba(186, 203, 190, .22), transparent 42%),
        linear-gradient(130deg, var(--block-background-fill), var(--background-fill-secondary));
    box-shadow: 0 10px 30px rgba(25, 45, 35, .05);
}
#workspace-brand-header::before {
    content: ""; position: absolute; left: clamp(22px, 3vw, 36px); right: clamp(22px, 3vw, 36px);
    top: 0; height: 3px; border-radius: 0 0 3px 3px;
    background: linear-gradient(90deg, #163C35, #D5B57A 42%, #BACBBE 78%, transparent);
    opacity: .82;
}
#workspace-brand-header > .html-container { padding: 0; }
#workspace-brand-header .workspace-brand { display: flex; align-items: center; gap: 18px; margin: 0 0 16px; }
#workspace-brand-header .workspace-brand img,
#workspace-brand-header .workspace-brand-glyph {
    width: 72px; height: 72px; flex: 0 0 72px; border-radius: 21px;
    box-shadow: 0 4px 12px rgba(16, 47, 43, .12);
}
#workspace-brand-header .workspace-brand-glyph {
    display: grid; place-items: center; background: #163C35; color: #F5F1E8; font-size: 30px;
}
#workspace-brand-header .workspace-brand h1 {
    margin: 2px 0 3px; color: var(--workspace-ink); font-size: clamp(28px, 3vw, 38px);
    line-height: 1.15; letter-spacing: .16em;
    font-family: "Songti SC", "Noto Serif CJK SC", "Source Han Serif SC", Georgia, serif;
    font-weight: 600;
}
#workspace-brand-header .workspace-eyebrow {
    color: #8A7550; font-size: 10px; font-weight: 700; letter-spacing: .18em;
}
#workspace-brand-header .workspace-tagline { margin: 0; color: var(--workspace-ink); font-size: 15px; letter-spacing: .04em; }
#workspace-brand-header .workspace-intro {
    max-width: 900px; margin: 4px 0; color: var(--body-text-color); font-size: 15px; line-height: 1.7;
}
#workspace-brand-header .workspace-privacy {
    max-width: 980px; margin: 10px 0 0; padding: 10px 13px; border-radius: 0 12px 12px 0;
    border-left: 3px solid var(--workspace-gold); background: rgba(213, 181, 122, .10);
    color: var(--body-text-color-subdued); font-size: 13px; line-height: 1.65;
}
.dark #workspace-brand-header .workspace-brand h1 { color: #E8E9E3; }
.dark #workspace-brand-header .workspace-tagline { color: #C5DCCB; }
.dark #workspace-brand-header .workspace-privacy { background: rgba(213, 181, 122, .08); }
.workspace-shortcuts { margin: 0 0 22px; gap: 10px; }
.workspace-shortcuts button { min-height: 48px; padding-inline: 16px; }
.block.workspace-section-title { margin: 22px 0 9px; }
.workspace-section-title h2, .workspace-section-title h3 { margin-bottom: 4px; line-height: 1.3; }
.workspace-recording-panel {
    padding: clamp(14px, 2vw, 22px); border: 1px solid var(--block-border-color);
    border-radius: 22px; background: var(--block-background-fill);
    box-shadow: 0 4px 16px rgba(25, 45, 35, .035);
}
.workspace-settings { align-self: stretch; padding-left: 18px; border-left: 1px solid var(--block-border-color); }
.workspace-settings > .block.workspace-section-title { margin-top: 4px; }
.workspace-dropzone { min-height: 248px; border: 1.5px dashed var(--border-color-accent) !important; border-radius: 18px !important; }
.workspace-options { gap: 14px; margin-top: 14px; }
.workspace-actions { gap: 12px; margin: 16px 0 4px; }
button.workspace-primary-action, .workspace-primary-action button { min-height: 50px; border-radius: 13px; font-weight: 700; letter-spacing: .01em; }
.block.workspace-status {
    margin: 16px 0 22px; padding: 15px 18px; border: 1px solid var(--block-border-color);
    border-left: 4px solid var(--color-accent); border-radius: 13px;
    background: var(--block-background-fill); line-height: 1.65;
}
.workspace-status p:last-child { margin-bottom: 0; }
.workspace-results { margin-top: 12px; }
.workspace-results [role="tablist"], .workspace-library [role="tablist"] { gap: 6px; border-bottom: 1px solid var(--block-border-color); }
.workspace-results [role="tab"], .workspace-library [role="tab"] { min-height: 48px; padding-inline: 15px; }
.workspace-results [role="tab"][aria-selected="true"],
.workspace-library [role="tab"][aria-selected="true"] {
    color: var(--workspace-ink) !important;
    background: var(--color-accent-soft) !important;
    border-radius: 10px 10px 0 0;
}
.dark .workspace-results [role="tab"][aria-selected="true"],
.dark .workspace-library [role="tab"][aria-selected="true"] {
    color: #E8E9E3 !important;
    background: #304239 !important;
}
.workspace-library { margin-top: 8px; }
.workspace-library-toolbar { align-items: end; gap: 12px; }
.block.workspace-library-overview { margin: 14px 0; padding: 14px 18px; border-radius: 14px; background: var(--background-fill-secondary); }
.block.workspace-library-selected { padding: 13px 16px; border-radius: 13px; background: var(--background-fill-secondary); }
.workspace-library-actions { align-items: center; gap: 8px; margin: 8px 0 14px; }
.workspace-library-actions button { min-height: 48px; }
.workspace-library .tabitem { padding-top: 16px; }
.workspace-subsection { padding: 16px; border: 1px solid var(--block-border-color); border-radius: 16px; background: var(--block-background-fill); }
.block.workspace-stage { margin-top: 16px; }
.workspace-stage-title { color: var(--workspace-ink); font-weight: 650; }
.dark .workspace-stage-title { color: #C5DCCB; }
.block.workspace-note {
    border-left: 3px solid #8A7550; padding: 10px 14px; border-radius: 0 12px 12px 0;
    background: rgba(213, 181, 122, .10); line-height: 1.65;
}
.dark .block.workspace-note { border-left-color: #D5B57A; background: rgba(213, 181, 122, .08); }
.semester-section {
    margin: 14px 0; padding: clamp(14px, 2vw, 20px); border: 1px solid var(--block-border-color);
    border-radius: 18px; background: var(--block-background-fill);
}
.semester-section h3 { margin-top: 0; line-height: 1.35; }
.semester-section .block.workspace-section-title { margin-top: 4px; }
.semester-section .block.workspace-note { margin: 4px 0 12px; }
.block.workspace-notice-title { margin-top: 28px; padding-top: 18px; border-top: 1px solid var(--block-border-color); }
.block.workspace-source-status { margin: 8px 0 14px; }
.gradio-container button, .gradio-container a, .gradio-container input, .gradio-container textarea,
.gradio-container select, .gradio-container [role="tab"] { transition: border-color .16s ease, box-shadow .16s ease, background-color .16s ease; }
.gradio-container button:focus-visible, .gradio-container a:focus-visible,
.gradio-container input:focus-visible, .gradio-container textarea:focus-visible,
.gradio-container select:focus-visible, .gradio-container [role="tab"]:focus-visible,
.gradio-container [tabindex]:focus-visible {
    outline: 3px solid var(--workspace-focus) !important; outline-offset: 2px !important;
    box-shadow: 0 0 0 2px var(--background-fill-primary) !important;
}
.gradio-container button:disabled { cursor: not-allowed; opacity: .62; }
.gradio-container button { min-height: 48px; }
.gradio-container textarea, .gradio-container input { line-height: 1.55; }
.gradio-container details > summary { min-height: 48px; align-content: center; }
.gradio-container .wrap { overflow-wrap: anywhere; }
@media (max-width: 760px) {
    .gradio-container { padding: 14px 14px 30px !important; }
    #workspace-brand-header { margin-bottom: 14px; padding: 18px; border-radius: 18px; }
    #workspace-brand-header .workspace-brand { gap: 13px; }
    #workspace-brand-header .workspace-brand img, #workspace-brand-header .workspace-brand-glyph { width: 58px; height: 58px; flex-basis: 58px; border-radius: 16px; }
    #workspace-brand-header .workspace-brand h1 { font-size: 27px; }
    #workspace-brand-header .workspace-eyebrow { font-size: 9px; letter-spacing: .12em; }
    #workspace-brand-header .workspace-intro { font-size: 14px; }
    .workspace-shortcuts { display: grid; grid-template-columns: 1fr 1fr; gap: 8px; }
    .workspace-shortcuts button { padding-inline: 8px; font-size: 13px; }
    .workspace-recording-panel { padding: 12px; border-radius: 16px; flex-direction: column !important; }
    .workspace-settings { padding: 10px 0 0; border: 0; border-top: 1px solid var(--block-border-color); }
    .workspace-settings, .workspace-recording-panel > * { width: 100% !important; min-width: 0; }
    .workspace-dropzone { min-height: 176px; }
    .workspace-options, .workspace-actions { flex-direction: column !important; gap: 8px; }
    .workspace-options > *, .workspace-actions > * { width: 100% !important; min-width: 0; }
    .block.workspace-status { padding: 12px 14px; }
    .workspace-results [role="tablist"], .workspace-library [role="tablist"] {
        flex-wrap: wrap !important; overflow: visible !important; gap: 6px; scrollbar-width: auto;
    }
    .workspace-results [role="tab"], .workspace-library [role="tab"] {
        min-height: 48px; padding-inline: 11px; flex: 0 1 auto; white-space: normal; line-height: 1.35;
    }
    .workspace-library-toolbar { align-items: stretch; flex-direction: column !important; }
    .workspace-library-toolbar > * { width: 100% !important; min-width: 0; }
    .workspace-library-actions { flex-wrap: wrap; }
    .semester-section { padding: 12px; border-radius: 15px; }
}
@media (prefers-reduced-motion: reduce) {
    .gradio-container button, .gradio-container a, .gradio-container input, .gradio-container textarea,
    .gradio-container select, .gradio-container [role="tab"] { transition: none !important; }
}
"""


def _blocks_style_kwargs() -> dict:
    """Use the Gradio 5 Blocks style API when the installed version exposes it."""
    parameters = inspect.signature(gr.Blocks.__init__).parameters
    if "theme" in parameters and "css" in parameters:
        return {"theme": WORKSPACE_THEME, "css": WORKSPACE_CSS}
    return {}


def _launch_style_kwargs() -> dict:
    """Gradio 6 moved theme and CSS from Blocks to launch."""
    parameters = inspect.signature(gr.Blocks.launch).parameters
    if "theme" in parameters and "css" in parameters:
        return {"theme": WORKSPACE_THEME, "css": WORKSPACE_CSS}
    return {}


def _workspace_hero_html() -> str:
    try:
        encoded = base64.b64encode((config.BASE_DIR / "assets" / "app_icon.png").read_bytes()).decode("ascii")
        mark = f'<img src="data:image/png;base64,{encoded}" alt="" />'
    except OSError:
        mark = '<div class="workspace-brand-glyph" aria-hidden="true">聆</div>'
    return (
        '<header aria-labelledby="workspace-title">'
        f'<div class="workspace-brand">{mark}<div>'
        '<span class="workspace-eyebrow">LINGXU · PERSONAL WORKSPACE</span>'
        '<h1 id="workspace-title">聆序</h1><p class="workspace-tagline">记录，让日常有序。</p></div></div>'
        '<p class="workspace-intro">从录音开始，检查识别方式后归档；之后可在资料库查看纪要、逐字稿和相关文件。</p>'
        '<p class="workspace-privacy"><strong>数据处理说明</strong>　录音在本机转写。选择网页 AI 后，请先在“资料库 → 网页总结”检查材料，再由你自行提交；工作台不会自动把内容发送给第三方。</p>'
        '</header>'
    )


def _status_markdown(result: JobResult) -> str:
    summary = (
        f"摘要模型 {result.summary_model} · {result.summary_chunks} 段"
        if result.summary_status == "ready" else result.summary
    )
    lines = [
        "### 处理完成，已归档到资料库",
        "",
        f"- 分类：{result.content_type_label}",
        f"- 主题：{result.topic or '未命名'}",
        f"- 任务：`{result.job_id}`",
        f"- 音频时长：{format_ts(result.duration_s * 1000)}",
        f"- 转写设备：`{result.asr_device}`",
        f"- {summary}",
        f"- 总耗时：{result.elapsed_s}s",
        f"- 资料库目录：`{result.output_dir}`",
    ]
    if result.warnings:
        lines.extend(["", "**注意**："])
        lines.extend(f"- {warning}" for warning in result.warnings)
    return "\n".join(lines)


def _entry_choices(entries: list[dict]) -> list[tuple[str, str]]:
    return [
        (entry_label(entry), str(entry.get("job_id", "")))
        for entry in entries
        if entry.get("job_id")
    ]


def _selected(job_id):
    entry = _find_entry(job_id)
    if entry is None:
        raise gr.Error("请先在资料库中选择记录。")
    return entry


def prepare_material(job_id, terms, mask):
    try:
        return (*web_summary.prepare(_selected(job_id), terms or "", mask), None, "", False)
    except (OSError, ValueError) as exc:
        raise gr.Error(str(exc)) from exc


def summary_action_updates(job_id, state, material, answer, confirmed):
    state = state if isinstance(state, dict) else {}
    preview_matches = bool(job_id) and state.get("job") == job_id and bool(state.get("marker"))
    can_export = preview_matches and bool((material or "").strip())
    labels = re.findall(r"【稿件[\s:：]*([^】]*)】", answer or "")
    labels_match = bool(labels) and all(label.strip() == state.get("marker") for label in labels)
    can_save = preview_matches and bool((answer or "").strip()) and (labels_match or (not labels and bool(confirmed)))
    return gr.update(interactive=can_export), gr.update(interactive=can_save)


def export_material(job_id, state, text):
    try:
        return web_summary.export_material(_selected(job_id), state or {}, text or "")
    except (OSError, ValueError) as exc:
        raise gr.Error(str(exc)) from exc


def save_summary(job_id, state, provider, answer, confirmed, type_filter, search):
    try:
        web_summary.save_answer(_selected(job_id), state or {}, provider, answer or "", confirmed)
    except (OSError, ValueError) as exc:
        raise gr.Error(str(exc)) from exc
    entries = filter_entries(list_entries(), type_filter, search)
    if not any(e["job_id"] == job_id for e in entries):
        entries.insert(0, _selected(job_id))
    gr.Info("总结已存入资料库。旧版本保留在 versions 文件夹，点击同步到手机可更新云端。")
    return (
        gr.update(choices=_entry_choices(entries), value=job_id),
        _library_overview(entries),
        *show_library_entry(job_id),
        {},
        gr.update(interactive=False),
        gr.update(interactive=False),
    )


def read_answer(path):
    if not path:
        return ""
    file = Path(path)
    if file.suffix.lower() not in {".md", ".txt"} or file.stat().st_size > 1_200_000:
        raise gr.Error("请选用不超过 1.2 MB 的 Markdown 或 TXT 文件。")
    try:
        return file.read_text(encoding="utf-8-sig")
    except UnicodeDecodeError as exc:
        raise gr.Error("请将文件另存为 UTF-8。") from exc


def launch_provider(provider):
    url = web_summary.PROVIDERS.get(provider)
    if not url:
        return "请在浏览器打开你选用的服务。"
    # A desktop webview has its own browser profile. Use the user's normal browser instead.
    if webbrowser.open(url, new=2):
        return f"已请求默认浏览器打开 {provider}。没有发送逐字稿。"
    return f"未能打开默认浏览器，可直接访问 [{provider}]({url})。"


def _find_entry(job_id: str | None) -> dict | None:
    if not job_id:
        return None
    for entry in list_entries():
        if str(entry.get("job_id")) == str(job_id):
            return entry
    return None


def _library_overview(entries: list[dict]) -> str:
    meetings = sum(1 for item in entries if item.get("type") == "meeting")
    courses = sum(1 for item in entries if item.get("type") == "course")
    lines = [
        "### 资料库",
        "",
        f"共 {len(entries)} 条记录（会议 {meetings}｜课程 {courses}）。",
    ]
    if entries:
        lines.extend(["", "最近归档："])
        for entry in entries[:12]:
            lines.append(f"- {entry_label(entry)}")
        if len(entries) > 12:
            lines.append(f"- ……另有 {len(entries) - 12} 条，可用搜索缩小范围。")
    else:
        lines.extend(["", "暂无记录。完成一次转写后会自动按时间、类型和主题归档。"])
    return "\n".join(lines)


def refresh_library(type_filter: str, search: str):
    entries = filter_entries(rebuild_index(), type_filter or "全部", search or "")
    choices = _entry_choices(entries)
    return (
        gr.update(choices=choices, value=None),
        _library_overview(entries),
        "在下方选择一条记录查看纪要 / 笔记。",
        "",
        None,
    )


def show_library_entry(job_id: str | None):
    entry = _find_entry(job_id)
    if entry is None:
        return "请选择一条资料库记录。", "", None, ""
    root = entry_path(entry)
    files = entry.get("files") or {}
    minutes_text = read_text_file(root / files.get("minutes", "minutes.md"), 200_000)
    transcript_path = root / files.get("transcript_txt", "transcript.txt")
    transcript_text = (
        read_text_file(transcript_path, 400_000)
        if transcript_path.is_file()
        else "（没有逐字稿文件）"
    )
    detail = (
        f"**{entry_label(entry)}**\n\n"
        f"- 来源：{entry.get('source', '未知')}\n"
        f"- 时长：{format_ts(float(entry.get('duration_s') or 0) * 1000)}\n"
        f"- 说话人：{'、'.join((entry.get('speakers') or {}).values()) or '未识别'}\n"
        f"- 路径：`{root}`"
    )
    return minutes_text, transcript_text, entry_file_paths(entry), detail


def open_entry_folder(job_id: str | None) -> str:
    entry = _find_entry(job_id)
    if entry is None:
        return "请先选择一条记录。"
    target = entry_path(entry)
    try:
        if sys.platform.startswith("win"):
            os.startfile(str(target))  # type: ignore[attr-defined]
        elif sys.platform == "darwin":
            subprocess.Popen(["open", str(target)])
        else:
            subprocess.Popen(["xdg-open", str(target)])
    except Exception as exc:
        return f"打开文件夹失败：{exc}\n\n路径：`{target}`"
    return f"已在资源管理器中打开：`{target}`"


def sync_library_entry(job_id: str | None) -> str:
    entry = _find_entry(job_id)
    if entry is None:
        return "请先选择一条记录。"
    from .cloud.importer import LocalImportError, push_entry

    try:
        result = push_entry(entry)
    except LocalImportError as exc:
        return f"同步失败：{exc}"
    except Exception as exc:
        traceback.print_exc()
        return f"同步失败：{exc}"
    if entry.get("cloud_job_id"):
        return "已更新原手机笔记，下拉刷新可查看新总结。"
    if result.get("duplicate"):
        return f"这篇已在手机端，已刷新为本地最新内容（`{result.get('note_id')}`）。"
    return f"已同步到手机，打开 App 下拉刷新即可看到（`{result.get('note_id')}`）。"


def preview_explorer(selected) -> str:
    if not selected:
        return "在文件树中选择一个或多个文件，即可在这里预览。"
    if isinstance(selected, str):
        selected = [selected]
    blocks: list[str] = []
    for item in list(selected)[:5]:
        raw = Path(str(item))
        path = raw if raw.is_absolute() else config.LIBRARY_DIR / raw
        if not path.is_file():
            continue
        if path.suffix.lower() in TEXT_SUFFIXES:
            content = read_text_file(path, 20_000)
            blocks.append(f"### {path.name}\n\n{content}")
        else:
            size_kb = path.stat().st_size / 1024
            blocks.append(f"### {path.name}\n\n非文本文件，{size_kb:.1f} KB。")
    return "\n\n---\n\n".join(blocks) or "没有可预览的文件。"


def process(
    file_path: str | None,
    hotwords: str,
    speaker_map: str,
    model: str,
    content_type: str,
    summary_mode: str = config.SUMMARY_MODE,
    progress=gr.Progress(),
):
    if not file_path:
        yield "请先上传会议录音、课程录音或视频文件。", "", "", None
        return

    yield "开始处理，正在准备音频…", "", "", None
    try:
        def on_progress(fraction: float, message: str) -> None:
            progress(fraction, desc=message)

        result = run_pipeline(
            file_path,
            hotwords=hotwords or "",
            speaker_map_text=speaker_map or "",
            model=model or config.DEFAULT_LLM,
            summary_mode=summary_mode,
            content_type=content_type or "auto",
            progress=on_progress,
        )
        minutes = Path(result.files["minutes"]).read_text(encoding="utf-8")
        transcript = Path(result.files["transcript_txt"]).read_text(encoding="utf-8")
        downloads = [
            result.files[key] for _, key in DOWNLOAD_ORDER if key in result.files
        ]
        yield _status_markdown(result), minutes, transcript, downloads
    except Exception as exc:
        traceback.print_exc()
        yield f"### 处理失败\n\n```\n{exc}\n```", "", "", None


def build_demo() -> gr.Blocks:
    initial_entries = filter_entries(rebuild_index(), "全部", "")
    with gr.Blocks(title="聆序 · 个人工作台", **_blocks_style_kwargs()) as demo:
        gr.HTML(
            _workspace_hero_html(),
            elem_id="workspace-brand-header",
            elem_classes="workspace-hero",
        )

        with gr.Row(elem_classes="workspace-shortcuts"):
            open_summary = gr.Button("资料库 · 网页总结", variant="secondary", size="sm")
            open_term = gr.Button("课表 · 多通知核对", variant="secondary", size="sm")

        gr.Markdown(
            "### 01 · 导入录音并选择处理方式\n"
            "支持常见音频和视频格式。选择文件后，检查会议/课程类型与总结方式。",
            elem_classes="workspace-section-title",
        )
        with gr.Row(equal_height=True, elem_classes=["recording-flow", "workspace-recording-panel"]):
            file_input = gr.File(
                label="选择会议或课程录音 / 视频",
                file_types=AUDIO_VIDEO_TYPES,
                file_count="single",
                type="filepath",
                scale=5,
                elem_classes="workspace-dropzone",
            )
            with gr.Column(scale=2, elem_classes="workspace-settings"):
                gr.Markdown("**识别与归档**", elem_classes="workspace-section-title")
                type_input = gr.Dropdown(
                    label="内容类型",
                    choices=CONTENT_TYPES,
                    value="auto",
                    info="自动识别依据转写内容中的关键词，识别不准时可手动指定。",
                )
                summary_input = gr.Dropdown(
                    label="总结方式",
                    choices=[("网页 AI · 稍后导入", "web"), ("仅转写", "transcript_only"), ("本地 Ollama", "local")],
                    value=config.SUMMARY_MODE,
                    info="网页 AI 模式只在本机准备材料，需你检查后自行提交。",
                )
                model_input = gr.Dropdown(
                    label="本地摘要模型",
                    visible=config.SUMMARY_MODE == "local",
                    choices=[config.DEFAULT_LLM, config.FAST_LLM],
                    value=config.DEFAULT_LLM,
                )
                summary_input.change(lambda mode: gr.update(visible=mode == "local"), summary_input, model_input)

        gr.Markdown(
            "### 02 · 补充识别线索（可选）",
            elem_classes="workspace-section-title",
        )
        with gr.Row(elem_classes=["workspace-options", "workspace-subsection"]):
            hotwords_input = gr.Textbox(
                label="识别热词",
                value=config.ASR_HOTWORDS,
                placeholder="产品名 人名 项目代号 课程术语，用空格分隔",
                info="只帮助语音识别，不会自动改写原始音频。",
                scale=1,
            )
            speakers_input = gr.Textbox(
                label="发言人映射",
                placeholder="0=张三,1=李四",
                info="例如 0=张三,1=李四。说话人编号只在本条录音内有效。",
                scale=1,
            )

        with gr.Row(elem_classes="workspace-actions"):
            run_button = gr.Button("开始转写并归档", variant="primary", scale=3, elem_classes="workspace-primary-action")
            check_button = gr.Button("环境自检", variant="secondary", scale=1)

        status_output = gr.Markdown("上传录音后即可开始。处理状态与结果会显示在这里。", elem_classes="workspace-status")

        with gr.Tabs(elem_id="workspace-results", elem_classes="workspace-results", overflow_behavior="wrap") as main_tabs:
            with gr.Tab("纪要 / 笔记"):
                minutes_output = gr.Markdown()
            with gr.Tab("逐字稿"):
                transcript_output = gr.Textbox(
                    label="逐字稿（带时间戳和发言人）",
                    lines=22,
                    max_lines=32,
                )
            with gr.Tab("下载文件"):
                files_output = gr.File(label="输出文件", file_count="multiple")
            with gr.Tab("资料库", id="library", elem_classes="workspace-library"):
                with gr.Row(elem_classes="workspace-library-toolbar"):
                    type_filter = gr.Dropdown(
                        label="筛选类型",
                        choices=["全部", "会议", "课程"],
                        value="全部",
                        scale=1,
                    )
                    search_input = gr.Textbox(
                        label="搜索",
                        placeholder="主题、摘要、来源或标签",
                        info="输入后按 Enter 搜索，清空后按 Enter 显示全部。",
                        scale=2,
                    )
                    refresh_button = gr.Button("刷新", scale=1)
                library_overview = gr.Markdown(_library_overview(initial_entries), elem_classes="workspace-library-overview")
                library_select = gr.Dropdown(
                    label="选择记录",
                    choices=_entry_choices(initial_entries),
                    value=None,
                    filterable=True,
                )
                with gr.Row(elem_classes="workspace-library-actions"):
                    open_button = gr.Button("打开所在文件夹", size="sm", interactive=False)
                    sync_button = gr.Button("同步到手机", size="sm", interactive=False)
                    library_status = gr.Markdown("选择一条记录可预览内容。", elem_classes="workspace-library-selected")
                with gr.Tabs(elem_classes="workspace-library", overflow_behavior="wrap") as library_tabs:
                    with gr.Tab("网页总结", id="web"):
                        state = gr.State({})
                        gr.Markdown("#### 1 · 准备并检查材料\n可替换姓名或内部词汇。确认预览后，只复制你允许外发的文字。", elem_classes="workspace-stage-title")
                        terms = gr.Textbox(label="需要替换的词语", placeholder="用逗号分隔，例如姓名、学号、项目名称",
                                           info="修改替换词或隐藏选项会清空材料预览，请重新生成并核对。")
                        mask = gr.Checkbox(value=True, label="尝试隐藏手机号、邮箱和身份证号")
                        prepare_button = gr.Button("生成并预览材料", variant="primary", interactive=False, elem_classes="workspace-primary-action")
                        prompt = gr.Textbox(label="给网页 AI 的提示词", lines=4, buttons=["copy"], interactive=False)
                        material = gr.Textbox(label="材料预览 · 可继续编辑", lines=8, max_lines=16, buttons=["copy"], interactive=True)
                        export_button = gr.Button("另存材料为 TXT", interactive=False)
                        exported = gr.File(label="供网页上传的文字材料", interactive=False)
                        gr.Markdown("#### 2 · 自行提交\n复制提示词与材料到你选择的网页 AI，或上传导出的 TXT。工作台只打开服务主页。", elem_classes=["workspace-stage-title", "workspace-stage"])
                        with gr.Row():
                            provider = gr.Dropdown(choices=list(web_summary.PROVIDERS), value="Kimi", label="答案来源")
                            open_provider = gr.Button("打开网页 AI 主页", variant="secondary")
                        browser_status = gr.Markdown()
                        gr.Markdown("#### 3 · 核对并保存答案\n确认引文、负责人和期限后保存。历史版本会保留在本条记录的 versions 目录。", elem_classes=["workspace-stage-title", "workspace-stage"])
                        answer_file = gr.File(label="可选，读取答案文件", file_types=[".md", ".txt"], type="filepath")
                        answer = gr.Textbox(label="粘贴或编辑网页回答", lines=8, max_lines=20, interactive=True)
                        confirm = gr.Checkbox(value=False, label="答案没有稿件编号，我已人工确认与当前记录匹配")
                        save_button = gr.Button("保存答案到当前记录", variant="primary", interactive=False, elem_classes="workspace-primary-action")
                    with gr.Tab("纪要 / 笔记"):
                        library_minutes = gr.Markdown()
                    with gr.Tab("逐字稿"):
                        library_transcript = gr.Textbox(lines=20, max_lines=32)
                    with gr.Tab("文件"):
                        library_files = gr.File(label="条目文件", file_count="multiple")
                with gr.Accordion("资料库文件树", open=False):
                    library_explorer = gr.FileExplorer(
                        root_dir=str(config.LIBRARY_DIR),
                        glob="**/*",
                        file_count="multiple",
                        label="data/library",
                        height=320,
                    )
                    explorer_preview = gr.Markdown()
            from . import semester_ui
            semester_ui.mount(launch_provider)
            with gr.Tab("环境自检", id="environment"):
                env_output = gr.Markdown()

        run_button.click(
            process,
            inputs=[
                file_input,
                hotwords_input,
                speakers_input,
                model_input,
                type_input,
                summary_input,
            ],
            outputs=[status_output, minutes_output, transcript_output, files_output],
        ).then(
            refresh_library,
            inputs=[type_filter, search_input],
            outputs=[
                library_select,
                library_overview,
                library_minutes,
                library_transcript,
                library_files,
            ],
        )
        # Tabs are containers, so Gradio's scroll_to_output does not consistently
        # reveal them. Scroll to their visible navigation after selecting a tab.
        reveal_results = """async () => {
            await new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve)));
            const target = document.getElementById('workspace-results');
            target?.scrollIntoView({block: 'start', behavior: 'instant'});
        }"""
        check_button.click(
            lambda: gr.update(selected="environment"), None, main_tabs,
        ).then(None, js=reveal_results).then(run_checks, inputs=None, outputs=env_output)
        open_summary.click(
            lambda: (gr.update(selected="library"), gr.update(selected="web")),
            None, [main_tabs, library_tabs],
        ).then(None, js=reveal_results)
        open_term.click(
            lambda: gr.update(selected="semester"), None, main_tabs,
        ).then(None, js=reveal_results)
        open_provider.click(launch_provider, provider, browser_status)
        prepare_event = prepare_button.click(
            prepare_material, [library_select, terms, mask], [state, prompt, material, exported, answer, confirm]
        )
        prepare_event.then(
            summary_action_updates,
            [library_select, state, material, answer, confirm],
            [export_button, save_button],
            queue=False,
        )

        def invalidate_preview():
            return {}, "", "", None, "", False, None, gr.update(interactive=False), gr.update(interactive=False)

        for setting in (terms, mask):
            setting.input(
                invalidate_preview,
                None,
                [state, prompt, material, exported, answer, confirm, answer_file, export_button, save_button],
                queue=False,
            )
        material.input(lambda: None, None, exported, queue=False).then(
            summary_action_updates,
            [library_select, state, material, answer, confirm],
            [export_button, save_button],
            queue=False,
        )
        export_button.click(export_material, [library_select, state, material], exported)
        answer_file.upload(read_answer, answer_file, answer).then(
            summary_action_updates,
            [library_select, state, material, answer, confirm],
            [export_button, save_button],
            queue=False,
        )
        save_button.click(
            save_summary, [library_select, state, provider, answer, confirm, type_filter, search_input],
            [library_select, library_overview, library_minutes, library_transcript, library_files, library_status, state, export_button, save_button],
        )
        library_select.change(
            lambda: ({}, "", "", None, "", False, None, "", True, gr.update(interactive=False), gr.update(interactive=False)), None,
            [state, prompt, material, exported, answer, confirm, answer_file, terms, mask, export_button, save_button],
        )
        library_select.change(
            lambda job_id: tuple(gr.update(interactive=bool(job_id)) for _ in range(3)),
            library_select, [open_button, sync_button, prepare_button], queue=False,
        )
        answer.input(
            summary_action_updates,
            [library_select, state, material, answer, confirm],
            [export_button, save_button],
            queue=False,
        )
        confirm.change(
            summary_action_updates,
            [library_select, state, material, answer, confirm],
            [export_button, save_button],
            queue=False,
        )

        refresh_button.click(
            refresh_library,
            inputs=[type_filter, search_input],
            outputs=[
                library_select,
                library_overview,
                library_minutes,
                library_transcript,
                library_files,
            ],
        )
        type_filter.change(
            refresh_library,
            inputs=[type_filter, search_input],
            outputs=[
                library_select,
                library_overview,
                library_minutes,
                library_transcript,
                library_files,
            ],
        )
        search_input.submit(
            refresh_library,
            inputs=[type_filter, search_input],
            outputs=[
                library_select,
                library_overview,
                library_minutes,
                library_transcript,
                library_files,
            ],
        )
        library_select.change(
            show_library_entry,
            inputs=library_select,
            outputs=[
                library_minutes,
                library_transcript,
                library_files,
                library_status,
            ],
        )
        open_button.click(
            open_entry_folder,
            inputs=library_select,
            outputs=library_status,
        )
        sync_button.click(
            sync_library_entry,
            inputs=library_select,
            outputs=library_status,
        )
        library_explorer.change(
            preview_explorer,
            inputs=library_explorer,
            outputs=explorer_preview,
        )

        gr.Markdown(
            "> 提示：说话人编号来自声纹聚类，跨会议不可比。"
            "重要结论、负责人、期限、公式和作业要求请人工复核。"
        )
    return demo


def main() -> None:
    demo = build_demo()
    demo.queue()
    requested = os.environ.get("MEETING_UI_PORT", "").strip()
    ports = (
        [int(requested)]
        if requested.isdigit()
        else list(range(7860, 7871))
    )
    last_error: Exception | None = None
    icon = config.BASE_DIR / "assets" / "app_icon.png"
    for port in ports:
        try:
            demo.launch(
                server_name="127.0.0.1",
                server_port=port,
                allowed_paths=[str(config.DATA_DIR)],
                show_error=True,
                inbrowser=False,
                footer_links=[],
                favicon_path=str(icon) if icon.is_file() else None,
                **_launch_style_kwargs(),
            )
            return
        except OSError as exc:
            last_error = exc
            continue
    raise RuntimeError(f"无法启动 Web UI：{last_error}")


if __name__ == "__main__":
    main()
