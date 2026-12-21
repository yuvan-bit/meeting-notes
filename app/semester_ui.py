"""Local semester and cross-notification workspace."""
from __future__ import annotations

import gradio as gr

from . import review_flow, semester_files, semester_workflow as flow, wecom_inbox, wechat_window
from .web_summary import PROVIDERS

SAMPLE = """课程,星期,周次,开始,结束,地点,教师
线性代数,周一,1-16,08:00,09:40,A101,李老师
物理实验,周三,1-16单周,14:00,15:40,B302,陈老师
工程制图,周五,1-7、9-16,10:00,11:40,C205,王老师"""
FORMAT = """请把整学期课表整理为纯 TSV，保留单双周、停课周和不同教室，逐项核对原表，勿按照一周推断全部学期。每行一门课程的一种时间和地点组合。表头为 课程、星期、周次、开始、结束、地点、教师，用制表符分隔列。星期写一至日，周次示例 1-16单周 或 1-6、9-16。时间为 HH:MM。只有节次时用“节次”列代替开始、结束，例如 1-2，不要猜作息。未知教师或地点保留空列。无法确定的课程请另列待核对项，不得补造。不要输出学号和个人资料。"""


def guard(fn):
    def run(*values):
        try:
            return fn(*values)
        except ValueError as error:
            raise gr.Error(str(error)) from None
    return run


def mount(open_provider):
    with gr.Tab('学期课表与通知核对', id='semester'):
        gr.Markdown(
            '''## 把一学期的安排，整理成一张清楚的课表
按北京时间展开。先确认校历，再导入课表、检查每次上课日期，最后导出到手机。''',
            elem_classes='workspace-hero',
        )
        snapshots = gr.State({})
        digest = gr.State('')

        with gr.Group(elem_classes='semester-section'):
            gr.Markdown('### 01 · 校历范围', elem_classes='workspace-section-title')
            gr.Markdown('请使用学校校历确认第一教学周。周数按校历填写，应用不会从一周课程推测整学期。', elem_classes='workspace-note')
            with gr.Row():
                first = gr.Textbox(label='第一教学周的周一', placeholder='2026-09-07', scale=2)
                weeks = gr.Number(label='教学周数', value=18, minimum=1, maximum=53, precision=0, scale=1)

        with gr.Group(elem_classes='semester-section'):
            gr.Markdown('### 02 · 导入或粘贴课程', elem_classes='workspace-section-title')
            gr.Markdown('文件入口支持单张工作表，格式为 CSV、TSV、TXT 或 XLSX。读取后会替换编辑区内容。', elem_classes='workspace-note')
            with gr.Row(equal_height=True):
                file = gr.File(
                    label='选择课表文件',
                    file_types=['.csv', '.tsv', '.txt', '.xlsx'],
                    type='filepath',
                    scale=3,
                )
                with gr.Column(scale=2):
                    gr.Textbox(
                        value=FORMAT,
                        label='横排课表、截图或节次表的整理指引',
                        info='可复制给网页 AI 整理。逐项核对后，再粘贴回左侧编辑区。',
                        lines=7,
                        max_lines=10,
                        buttons=['copy'],
                        interactive=False,
                    )
                    example = gr.Button('填入虚构课表示例', variant='secondary', size='sm')
            with gr.Accordion('可选 · 从已授权的企业微信日程读取', open=False):
                gr.Markdown('需要本机官方 wecom-cli 授权。按学期分段查询，保留实际返回的北京时间单日日程。重新读取会替换编辑区，独立教务小程序需另行导出。')
                fetch = gr.Button('读取企微日程并比较上次结果', variant='secondary')
                diff = gr.Textbox(label='变动核对', interactive=False)
            table = gr.Textbox(
                label='课表编辑区 · 一行一个上课规律，识别后请核对并修改',
                info='保留单双周、停课周、地点变化和待核对项。编辑器内容只保存在本机工作台。',
                lines=8,
                max_lines=18,
                placeholder=SAMPLE,
                buttons=['copy'],
                interactive=True,
            )
            periods = gr.Textbox(
                label='只有节次时补充学校作息',
                info='每行填写 节次,开始,结束。不要猜测作息时间。',
                placeholder='''1,08:00,08:45
2,08:55,09:40''',
                lines=2,
            )

        inputs = [first, weeks, table, periods]
        with gr.Group(elem_classes='semester-section'):
            gr.Markdown('### 03 · 展开学期，核对后导出', elem_classes='workspace-section-title')
            gr.Markdown('先检查首末周、单双周和每次上课日期，再确认导出。原始课表不会因预览自动替换。', elem_classes='workspace-note')
            scan = gr.Button('展开学期并检查冲突', variant='primary')
            result = gr.Textbox(label='逐次课次核对', lines=5, max_lines=12, interactive=False)
            save = gr.Button('确认课表并导出手机 JSON 与日历 ICS', variant='primary', interactive=False)
            gr.Markdown('JSON 用于应用内查看。ICS 可导入系统日历并含课前 15 分钟提醒，请避免重复导入。', elem_classes='workspace-note')
            files = gr.File(
                label='导出文件',
                file_count='multiple',
                interactive=False,
            )

        gr.Markdown(
            '''### 多通知交叉核对
可同时使用微信、企微、手动补录与课表。先检查来源、删去无关内容，再生成材料供你自行核对。''',
            elem_classes=['workspace-section-title', 'workspace-notice-title'],
        )
        with gr.Row():
            hours = gr.Dropdown(
                [1, 3, 6, 12, 24], value=6,
                label='手机通知范围', info='读取已配对手机最近几小时内上传的通知。',
            )
            read = gr.Button('追加已配对手机的通知', variant='secondary')
        status = gr.Textbox(label='读取情况', interactive=False, elem_classes='workspace-source-status')
        with gr.Accordion('可选 · 电脑微信独立窗口补采（实验）', open=False):
            gr.Markdown('请在 Windows 微信单独打开目标聊天，保持窗口可见。点击启动后会读取已有和随后显示的文字，每约 4 秒一次，限 30 分钟、200 条。页面休眠、刷屏、图片和语音可能漏收。仅在本机核对，不会自动发给 AI 或推送手机。')
            names = gr.Textbox(label='按顺序填写独立窗口的完整标题，一行一个，最多 5 个', lines=2)
            watch = gr.State(None, time_to_live=1800)
            timer = gr.Timer(4, active=False)
            with gr.Row():
                begin = gr.Button('启动窗口补采', variant='secondary')
                take = gr.Button('用本次缓存替换下方补采文字')
                end = gr.Button('停止并清空补采', variant='stop')
            activity = gr.Textbox(label='窗口状态', interactive=False)
            desktop = gr.Textbox(label='参与核对的电脑微信文字，按窗口编号区分。请核实发言人和原始时间', lines=4, interactive=True)
        with gr.Accordion('可选 · 企微智能机器人独立接收', open=False):
            gr.Markdown('只收企微下发给机器人的白名单文字。只在此电脑运行，最近 30 分钟最多 200 条。结束时请点停止。')
            with gr.Row():
                start = gr.Button('启动接收')
                check = gr.Button('查看状态')
                append = gr.Button('刷新待核对文字')
                stop = gr.Button('停止并清空接收缓存', variant='stop')
            bot = gr.Textbox(label='本机机器人', interactive=False)
            messages = gr.Textbox(label='一并参与核对的企微文字，可删除无关内容', interactive=True, lines=3)
        notices = gr.Textbox(label='每行一条，建议保留日期、时间、群名、发言人和原文', lines=6, interactive=True)
        terms = gr.Textbox(label='额外替换的人名、群名、地点或学号，用逗号分隔')
        include = gr.Checkbox(label='附上本次已核对的整学期课表，包含日期与地点', value=False)
        generate = gr.Button('生成网页 AI 核对材料', variant='primary', elem_classes='workspace-primary-action')
        prompt = gr.Textbox(label='仅复制可外发的内容，自动替换可能遗漏隐私，修改上方内容可重新生成', lines=6, buttons=['copy'], interactive=False)
        with gr.Row():
            provider = gr.Dropdown(list(PROVIDERS), value='Kimi', label='网页 AI')
            launch = gr.Button('仅打开主页')
        opened = gr.Markdown(label='打开结果')
        answer = gr.Textbox(label='粘贴回答，保留首行批次及全部引用', lines=5, interactive=True)
        validate = gr.Button('检查漏项并与本机原文对照')
        report = gr.Textbox(label='本机核对结果 · 不自动修改任务或课表', interactive=False, lines=7)
        gr.Markdown('清空会移除本页手动通知、企微消息、替换词、回答和核对结果，并停止微信/企微补采；此操作无法撤销。')
        confirm_clear = gr.Checkbox(label='我确认清空本页内容并停止补采', value=False)
        clear = gr.Button('清空本页内容', variant='stop', interactive=False)
        file.upload(guard(semester_files.read_table), file, table)
        example.click(lambda: ('2026-09-07', 18, SAMPLE, ''), None, inputs)
        fetch.click(guard(flow.fetch_term), [first, weeks, snapshots], [snapshots, table, diff], api_visibility='private')
        scan.click(
            lambda: gr.update(interactive=False), None, save, queue=False,
        ).then(
            guard(flow.preview), inputs, [digest, result, files],
        ).success(
            lambda preview_digest: gr.update(interactive=bool(preview_digest)),
            digest, save, queue=False,
        )
        save.click(guard(flow.export), [*inputs, digest], files)
        read.click(guard(review_flow.recent), [hours, notices], [notices, status], api_visibility='private')
        start.click(wecom_inbox.start, None, bot, api_visibility='private')
        check.click(wecom_inbox.status, None, bot, api_visibility='private')
        stop.click(lambda: (wecom_inbox.stop(), ''), None, [bot, messages], api_visibility='private')
        append.click(wecom_inbox.snapshot, None, messages, api_visibility='private')
        def begin_capture(titles):
            box, info = wechat_window.start(titles)
            return box, info, gr.Timer(4, active=bool(box)), gr.update(interactive=not box), ''

        def poll(box):
            box, info = wechat_window.tick(box)
            if box:
                return box, info, gr.skip(), gr.skip()
            return None, info, gr.Timer(4, active=False), gr.update(interactive=True)

        def stop_capture():
            return None, '已停止，补采缓存和编辑区已清空。', gr.Timer(4, active=False), gr.update(interactive=True), ''

        opts = dict(api_visibility='private', concurrency_id='wechat_window', concurrency_limit=1)
        controls = [watch, activity, timer, names]
        begin.click(begin_capture, names, [*controls, desktop], **opts)
        timer.tick(poll, watch, controls, show_progress='hidden', **opts)
        take.click(wechat_window.snapshot, watch, desktop, **opts)
        end.click(stop_capture, None, [*controls, desktop], **opts)
        sources = [notices, messages, terms, include, *inputs, digest, desktop]
        generate.click(guard(lambda *args: review_flow.prepare(*args)[1:]), sources, [prompt, answer, report])
        launch.click(open_provider, provider, opened)
        validate.click(guard(review_flow.validate), [answer, *sources], report)
        answer.input(lambda: '', None, report, queue=False)
        confirm_clear.change(
            lambda confirmed: gr.update(interactive=bool(confirmed)),
            confirm_clear, clear, queue=False,
        )

        def clear_page(confirmed):
            if not confirmed:
                return tuple(gr.skip() for _ in range(15))
            bot_status = wecom_inbox.stop()
            stopped = stop_capture()
            return (
                '', '', '', '', '', '',
                '本页内容已清空；微信补采已停止。企微停止结果见右侧状态。',
                bot_status,
                *stopped,
                False,
                gr.update(interactive=False),
            )

        clear.click(
            clear_page,
            confirm_clear,
            [notices, messages, terms, prompt, answer, report, status, bot, *controls, desktop, confirm_clear, clear],
            **opts,
        )
        for field in inputs:
            field.change(
                lambda: ('', '', None, gr.update(interactive=False)),
                None,
                [digest, result, files, save],
                queue=False,
            )
        for field in sources:
            if field is digest:
                continue
            field.change(lambda: ('', '', ''), None, [prompt, answer, report], queue=False)
