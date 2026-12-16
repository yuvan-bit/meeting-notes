from __future__ import annotations

import inspect
import os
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
    body_background_fill="#F5F3EC",
    body_background_fill_dark="#151A17",
    body_text_color="#193A31",
    body_text_color_dark="#E8E7DF",
    block_background_fill="#FFFDF8",
    block_background_fill_dark="#202722",
    block_border_color="#E1DDD2",
    block_border_color_dark="#39433C",
    button_primary_background_fill="#285B4A",
    button_primary_background_fill_hover="#204A3D",
    button_primary_background_fill_dark="#39735E",
    button_primary_text_color="#FFFDF8",
    button_secondary_background_fill="#EEE8DE",
    button_secondary_background_fill_dark="#303931",
    button_secondary_text_color="#594B42",
    button_secondary_text_color_dark="#E8E2D9",
)

WORKSPACE_CSS = r"""
.gradio-container {
    width: 100% !important;
    max-width: 1480px !important;
    margin: 0 auto !important;
    padding-left: clamp(16px, 3vw, 42px) !important;
    padding-right: clamp(16px, 3vw, 42px) !important;
}
.workspace-hero {
    margin: 10px 0 16px;
    padding: 20px 24px;
    border: 1px solid var(--block-border-color);
    border-radius: 22px;
    background: linear-gradient(125deg, var(--block-background-fill), var(--background-fill-secondary));
}
.workspace-hero h1 { margin: 0 0 8px; letter-spacing: .015em; }
.workspace-hero p { margin: 4px 0; color: var(--body-text-color-subdued); }
.workspace-section-title { margin: 8px 0 2px; }
.workspace-section-title h2, .workspace-section-title h3 { margin-bottom: 3px; }
.workspace-settings {
    align-self: stretch;
    padding-left: 18px;
    border-left: 1px solid var(--block-border-color);
}
.workspace-dropzone {
    min-height: 250px;
    border: 1.5px dashed var(--border-color-accent) !important;
    border-radius: 18px !important;
}
.workspace-primary-action button {
    min-height: 48px;
    border-radius: 14px;
    font-weight: 700;
}
.workspace-status {
    border-left: 3px solid var(--color-accent);
    padding-left: 14px;
}
.workspace-note {
    border-left: 3px solid #897A94;
    padding: 10px 14px;
    border-radius: 0 12px 12px 0;
    background: rgba(137, 122, 148, .08);
}
.dark .workspace-note {
    border-left-color: #B8A9C3;
    background: rgba(184, 169, 195, .09);
}
.semester-section {
    margin: 10px 0;
    padding: 16px 18px;
    border: 1px solid var(--block-border-color);
    border-radius: 18px;
    background: var(--block-background-fill);
}
.semester-section h3 { margin-top: 0; }
@media (max-width: 760px) {
    .workspace-hero { padding: 16px; border-radius: 16px; }
    .workspace-settings { padding-left: 0; border-left: 0; }
    .workspace-dropzone { min-height: 190px; }
    .semester-section { padding: 12px; }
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
    return gr.update(choices=_entry_choices(entries), value=job_id), _library_overview(entries), *show_library_entry(job_id)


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
    with gr.Blocks(title="本地会议与课程纪要工作台", **_blocks_style_kwargs()) as demo:
        gr.Markdown(
            "# 会议与课程，清楚留下来\n"
            "先导入录音，确认识别与总结方式，再开始处理。结果会归档到本机资料库。\n\n"
            "录音在电脑上转写。选择网页 AI 后，请先在 **资料库 → 网页总结** 中预览材料并导入答案。"
            "工作台不会自动将内容发送给第三方 AI。",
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
        with gr.Row(equal_height=True, elem_classes="recording-flow"):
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
        with gr.Row(elem_classes="workspace-options"):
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

        with gr.Tabs(elem_classes="workspace-results") as main_tabs:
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
            with gr.Tab("资料库", id="library"):
                with gr.Row():
                    type_filter = gr.Dropdown(
                        label="筛选类型",
                        choices=["全部", "会议", "课程"],
                        value="全部",
                        scale=1,
                    )
                    search_input = gr.Textbox(
                        label="搜索",
                        placeholder="主题、摘要、来源或标签",
                        scale=2,
                    )
                    refresh_button = gr.Button("刷新", scale=1)
                library_overview = gr.Markdown(_library_overview(initial_entries))
                library_select = gr.Dropdown(
                    label="选择记录",
                    choices=_entry_choices(initial_entries),
                    value=None,
                    filterable=True,
                )
                with gr.Row():
                    open_button = gr.Button("打开所在文件夹", size="sm")
                    sync_button = gr.Button("同步到手机", size="sm")
                    library_status = gr.Markdown("选择一条记录可预览内容。")
                with gr.Tabs() as library_tabs:
                    with gr.Tab("网页总结", id="web"):
                        state = gr.State({})
                        gr.Markdown("**1 · 准备逐字稿**　可手动替换姓名或内部词汇。请核对预览，只提交允许外发的文字。")
                        terms = gr.Textbox(label="需要替换的词语", placeholder="用逗号分隔，例如姓名、学号、项目名称",
                                           info="修改替换词或隐藏选项会清空材料预览，请重新生成并核对。")
                        mask = gr.Checkbox(value=True, label="尝试隐藏手机号、邮箱和身份证号")
                        prepare_button = gr.Button("生成提示词与材料预览", variant="primary")
                        prompt = gr.Textbox(label="提示词", lines=4, buttons=["copy"], interactive=False)
                        material = gr.Textbox(label="提交前可继续编辑", lines=8, max_lines=16, buttons=["copy"], interactive=True)
                        export_button = gr.Button("将上方材料另存为 TXT")
                        exported = gr.File(label="供网页上传的文字材料", interactive=False)
                        gr.Markdown("**2 · 在网页提交**　请自行粘贴提示词与材料，或上传 TXT。工作台只打开主页。")
                        with gr.Row():
                            provider = gr.Dropdown(choices=list(web_summary.PROVIDERS), value="Kimi", label="答案来源")
                            open_provider = gr.Button("用默认浏览器打开")
                        browser_status = gr.Markdown()
                        gr.Markdown("**3 · 保存答案**　核对引文、负责人和期限后保存。历史版本在本条记录的 versions 目录。")
                        answer_file = gr.File(label="可选，读取答案文件", file_types=[".md", ".txt"], type="filepath")
                        answer = gr.Textbox(label="粘贴或编辑网页回答", lines=8, max_lines=20, interactive=True)
                        confirm = gr.Checkbox(value=False, label="答案没有稿件编号，我已人工确认与当前记录匹配")
                        save_button = gr.Button("保存到当前记录", variant="primary")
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
            with gr.Tab("环境自检"):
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
        check_button.click(run_checks, inputs=None, outputs=env_output)
        open_summary.click(
            lambda: (gr.update(selected="library"), gr.update(selected="web")),
            None, [main_tabs, library_tabs], scroll_to_output=True,
        )
        open_term.click(lambda: gr.update(selected="semester"), None, main_tabs, scroll_to_output=True)
        open_provider.click(launch_provider, provider, browser_status)
        prepare_button.click(prepare_material, [library_select, terms, mask], [state, prompt, material, exported, answer, confirm])
        for setting in (terms, mask):
            setting.input(lambda: ({}, "", "", None, False), None, [state, prompt, material, exported, confirm], queue=False)
        material.input(lambda: None, None, exported, queue=False)
        export_button.click(export_material, [library_select, state, material], exported)
        answer_file.upload(read_answer, answer_file, answer)
        save_button.click(
            save_summary, [library_select, state, provider, answer, confirm, type_filter, search_input],
            [library_select, library_overview, library_minutes, library_transcript, library_files, library_status],
        )
        library_select.change(
            lambda: ({}, "", "", None, "", False, None, "", True), None,
            [state, prompt, material, exported, answer, confirm, answer_file, terms, mask],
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
