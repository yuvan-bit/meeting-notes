# 项目交接说明

> 更新时间：2026-10-30
> 适用对象：接手本项目的开发者或 AI 代理
> 先读：`README.md`（安装与使用）、本文件（当前状态与注意事项）

## 1. 一分钟了解

这是一个本地优先的会议 / 课程录音转写与纪要系统：

- **安卓 App**：录音、暂停/续录、分片上传、浏览笔记、应用内更新。
- **云控制面**：FastAPI + SQLite，负责配对、任务队列、音频中转、笔记存储和应用更新。只部署在 Tailscale 内，不开放公网 HTTP 端口。
- **PC 空闲代理**：服务器有新音频时通过常驻长连接立即通知电脑；另有 30 分钟定时拉取兜底。空闲满 10 分钟、接电源、CPU/GPU 低负载且有本地任务时才启动 Ollama，任务结束释放；恢复联网后自动回传，断网期间仍可继续处理已预取的音频。
- **PC 工作台**：Gradio 界面，支持本机上传处理、资料库浏览、一键把本地纪要同步到手机。

数据默认留在本机。服务器音频最多保留 5GB / 30 天，笔记和转写稿永久保留。

## 2. 当前状态（2026-10-26 凌晨）

### 仓库

- 分支：`main`
- 最后提交：以 `git log -1` 为准
- 本次改动已提交到 `main`；是否已推送以 `git status -sb` 为准。
- 公开仓库：`github.com/yuvan-bit/meeting-notes`（MIT）。提交前确认没有私有纪要、密钥或部署信息。

### 线上部署

- 服务：`meeting-notes.service`（`/opt/meeting-notes`），数据目录 `/var/lib/meeting-notes`。
- 对外访问：Tailscale Serve 把 443 转发到 `127.0.0.1:8000`；FastAPI 本身不监听公网。
- Tailscale 直连已建立（2026-10-26）：安全组新增 UDP 41641，PC 和手机均已走 `direct`。
- 同机共存：Koishi、NapCat。**不要改动这两个服务**，也不要动无关端口。
- 服务器健康检查当时返回：5 条笔记、队列为空（2026-10-26 07:40）。
- 服务器版本字段仍为 `0.1.0`，与 Android 版本号无关。

### 安卓发布

- 已发布：**0.3.3（versionCode 9）**，12MB，签名证书 `CN=Meeting Notes`；`/api/v1/app/latest` 已返回正确哈希。上一版为 0.3.2（versionCode 8）、0.3.1（versionCode 7）、0.3.0（versionCode 6）。
- 发布方式：服务器 `server.cli publish-apk`，客户端通过 `/api/v1/app/latest` 检查更新。
- 手机升级路径：App →「设置」→「应用更新」。
- 本地构建产物：`android/app/build/outputs/apk/release/app-release.apk`（被 `.gitignore` 忽略，不要提交）。

### 队列

2026-10-26 凌晨有一个 26 分钟录音进入队列。代理在 03:21 领取，但前两次因旧版整文件下载在 1MB 处超时，第三次下载成功后 **Ollama 未运行**，摘要阶段失败并被标记 failed。修复后已重新排队，07:37 成功生成笔记，队列恢复为空。

日志：`data/cloud/agent.log`。详细修复见 5.5。

## 3. 架构与数据流

```text
Android 录音 ──分片上传──▶ FastAPI 控制面（SQLite + 文件仓库）
                                  ▲
                                  │ 预取音频 / 回传结果
                       PC 空闲代理（Whisper/FunASR + Ollama）
                                  │
                                  ▼
                        本机资料库 data/library/年/月/...
                                  │
                    工作台「同步到手机」/ CLI push
                                  ▼
                         FastAPI 笔记接口 ──▶ Android 笔记列表
```

关键点：

- 手机上传的是音频；PC 领取后下载音频、在本机转写，再把纪要 / 逐字稿回传。
- PC 本地直接处理的录音**不经过服务器队列**，需要手动同步到手机（见第 5 节）。
- 笔记列表和详情在手机上做本地缓存，先显示缓存再后台刷新。

## 4. 目录速查

| 路径 | 作用 |
| --- | --- |
| `app/` | PC 工作台、流水线、资料库、云端代理 |
| `app/cloud/` | 云端客户端、配对凭据、本地纪要导入 |
| `app/webui.py` | Gradio 工作台，资料库页有「同步到手机」 |
| `server/` | FastAPI 控制面、SQLite、配对、上传、笔记、应用更新 |
| `server/routers/notes.py` | 笔记列表 / 详情 / 下载 / 置顶 / 本地导入 |
| `android/` | Android App（Kotlin + Compose） |
| `android/.../upload/` | 前台上传、并发分片、续传 |
| `android/.../data/NoteCache.kt` | 笔记列表 / 详情磁盘缓存 |
| `deploy/` | systemd 单元、服务器安装脚本、发布说明 |
| `tools/` | 桌面快捷方式、计划任务、签名配置脚本 |
| `data/` | 本机资料库与运行状态（**不入库**） |
| `promo/` | 宣传片源材料与成片（**未跟踪，约 170MB，不要直接提交**） |

## 5. 本次交接前完成的功能

### 5.1 本地纪要同步到手机

问题：PC 直接导入的录音不会进入服务器队列，手机上永远看不到。

已完成：

- 服务端新增 `POST /api/v1/notes/import`，仅 PC 设备可调用。
  - 必填 `local_id` 和 `minutes.md`；允许的结果文件与任务回传一致。
  - 以「设备 + local_id」做确定性 ID，重复同步只刷新内容，不产生副本。
  - 不上传音频，也不上传本机路径；服务端用占位 recording/job 满足笔记查询的 JOIN。
- PC 客户端新增 `app/cloud/importer.py` 和 `CloudClient.import_note()`。
- 命令行：`python -m app.cloud_agent push "<资料库条目目录或 job_id>"`。
- 工作台：资料库选中记录 →「同步到手机」。当前正在运行的旧工作台需关闭重开一次才会出现该按钮。
- 测试：`server/tests/test_note_import.py` 覆盖 PC 权限、手机令牌 403、重复导入、缺少 minutes、非法文件、设备隔离。

当时已把一篇本地会议纪要补传到服务器，手机端笔记总数从 3 变为 4，详情和文件下载均验证通过。

### 5.2 安卓上传性能

服务器时间戳显示：一次 6.2MB 上传传完第 1 个分片后停了约 20 分钟，恢复后剩余 5.5MB 只用 8 秒。根因是后台上传任务被系统挂起、WorkManager 进入长时间退避，不是音频太大。

0.2.1 起：

- 上传改为**前台服务 + 加急任务**，通知栏显示分片进度；
- 3 个分片并发；
- 同一个分片最多尝试 3 次（间隔 1.5 秒、3 秒），全部失败后交给 WorkManager 线性 15 秒退避；
- 失败后清理 OkHttp 连接池再重试；
- App 回到前台时自动拉起待上传记录；「重试上传」会立即打断退避。

0.2.2 追加：

- 笔记列表和详情本地缓存，打开即显示，后台刷新；
- 列表刷新失败时继续显示缓存；详情刷新失败时保留缓存并提示「当前显示上次缓存」；
- App 恢复时预热一次 `/api/v1/me`（60 秒节流），减少 Tailscale 重连等待；
- 配对 / 解除配对时清空笔记缓存，避免串服务器数据。

### 5.3 Tailscale 直连

背景：PC 和手机到服务器都在走 DERP 中继，实测单连接约 58–84 KiB/s，笔记加载和更新下载都慢。

已完成（2026-10-26）：

- 服务器 UFW 已放行 `41641/udp`（IPv4 + IPv6），tailscaled 正在监听该端口。
- 阿里云安全组已加入方向规则：自定义 UDP，`41641/41641`，来源 `0.0.0.0/0`，描述 `Tailscale WireGuard direct`。
- 直连已建立：PC 和手机 `tailscale ping` 均显示 `direct`，RTT 约 **53ms**（之前 180–740ms）。
- PC → 服务器下载 2MiB 用 2.3 秒，约 **885 KiB/s ≈ 7.25 Mbps**（之前约 102 KiB/s）。
- 笔记列表接口降到 **0.08–0.21 秒**（之前 0.3–0.8 秒）。
- 控制台显示公网带宽峰值为 **5 Mbps**（按流量计费）；大文件下载仍受这个出网峰值影响，手机上传走入口带宽，通常会更高。
- 手机直连已建立；实际上传速度待下一次录音上传时用服务器分片时间戳确认。

无需重启 Tailscale。若某台设备又回到 DERP，在该设备上开关一次 Tailscale 触发重新握手。

### 5.4 宣传片

宣传片已完成并通过逐段检查：

- 新片：`promo/meeting-notes-promo-preview.mp4`，约 3 分 49 秒，86MB，1080p / 30fps。
- 旧片：`promo/meeting-notes-promo.mp4`，约 3 分 42 秒，84MB，**保留未动**。
- 源材料：`promo/render.py`、`promo/frames.py`、`promo/music.py`、`promo/narration.py`、`promo/segments.json`，音频和帧在 `promo/audio`、`promo/frames`。
- `promo/` 整体约 170MB，已加入 `.gitignore`，**不要强制 `git add`**；需要归档时放 Release 或本地存储。

### 5.5 PC 代理可靠性（2026-10-26）

> 2026-10-30 起已移除 `OllamaKeepAlive` 和通知常驻监听，改为 Ollama 按需启动、仅保留定时拉取任务，见 5.14。

夜间任务失败的根因不是电脑没开，而是：

- 前两次下载音频时，旧版整文件流在 1MB 处停顿，触发 120 秒读超时；
- 第三次下载成功，但 Ollama 没有运行，摘要阶段连接 `127.0.0.1:11434` 被拒绝，任务耗尽 3 次尝试后标记 failed。

修复：

- `CloudClient.download_audio()` 改为 **1MB Range 分片下载**，每片最多重试 3 次，按 `Content-Range` 校验连续性，最后校验整文件 SHA-256；同样 6.5MB 音频从反复超时变为约 10 秒完成。
- `app/cloud/ollama.py` 新增 `ensure_ollama()`：预取/转写前先检查 11434；不在时优先触发 `OllamaKeepAlive` 计划任务，再尝试直接启动。
- `tools/install_agent_task.ps1` 现在同时安装：
  - `MeetingNotesCloudAgent`：30 分钟兜底检查队列；
  - `MeetingNotesNotifyListener`：登录后常驻，等待服务器推送；
  - `OllamaKeepAlive`：每 5 分钟检查并拉起 Ollama。
- `tools/ollama-keepalive.vbs` 是保活脚本源文件，安装时复制到 `%LOCALAPPDATA%\MeetingNotes\ollama-keepalive.vbs`；计划任务用 `wscript.exe //B //Nologo` 运行，**不要改回 .cmd**，否则每 5 分钟会闪一次 cmd 窗口。
- `server/tests/test_cloud_agent.py` 已把 Ollama 检查替换为 mock，测试不再依赖本机 Ollama。

如果 Ollama 以后再次被关闭，代理会记录「Ollama 未运行，暂不转写」并保留本地队列，保活任务会在 5 分钟内把它拉起来，不会再把任务打到 failed。

### 5.6 预取、离线转写与联网回传（2026-10-28）

代理流程已从「联网领取→立刻下载→立刻转写→立刻上传」改为三段解耦：

1. **联网预取**：收到服务器推送（或 30 分钟兜底 tick）时调用 `GET /api/v1/agent/jobs/queued` 查看排队任务，把音频下载到 `data/cloud/prefetch/<job_id>/`，默认最多保留 2 个；预取不占服务器租约，任务在服务器仍保持 `queued`。
2. **空闲转写**：本地队列存在时，仍按空闲 10 分钟、接电源、CPU/GPU 低负载的条件启动 FunASR + Ollama；断网也能转写。结果写入 `data/cloud/outbox/<job_id>/`。
3. **联网回传**：每次 tick 先 `flush_outbox`；服务器允许 PC 对 `queued` 任务直接回传结果（不消耗尝试次数），上传成功即置 `done`。断网时结果留在 outbox，恢复后自动重试。

相关实现：

- `app/cloud/config.py`：新增 `PREFETCH_DIR` 与 `prefetch_limit`（默认 2）。
- `app/cloud/agent.py`：新增 `prefetch_jobs`、`_prefetch_job`、`next_local_job`、`process_local_job`；转写不再持有租约或心跳线程。
- `app/cloud/client.py`：新增 `queued_jobs()`；音频下载使用 1MB Range 分片。
- `server/routers/agent.py`：新增 `GET /agent/jobs/queued`；`POST /agent/jobs/{id}/result` 允许 `queued` 任务直接接收结果；过期租约在预取列表前回收。
- 本地失败的任务最多重试 3 次，之后移入 `data/cloud/orphaned/`，避免无限占用 GPU；服务器任务仍保留在队列，可人工处理。
- 当前按**单 PC 代理**设计：预取不占租约，多个 PC 同时预取同一任务会重复计算；回传按 job_id 幂等，但不要同时运行多个代理实例。

### 5.7 服务器推送通知（2026-10-28）

> 2026-10-30 起客户端不再常驻监听，只保留 30 分钟定时拉取；服务器推送接口仍在，但默认不使用，见 5.14。

为了避免电脑每 2 分钟查询一次队列，新增服务器到电脑的推送：

- 服务端 `GET /api/v1/agent/notifications?since=<version>&wait=300` 保持一条长连接；手机上传完成、生成 job 后调用 `server/notify.py` 的 `bump()` 唤醒等待中的 PC。版本号使用纳秒时间戳，服务器重启后 PC 重连也能立即收到变化。
- PC 端 `app/notify_listener.py` 登录后常驻，保持一条长连接；收到变化后触发一次 `pythonw -m app.cloud_agent run --once`。监听器约 28MB，无 GPU、无控制台窗口，**不轮询任务队列**。
- 计划任务新增 `MeetingNotesNotifyListener`（登录启动）；`MeetingNotesCloudAgent` 从每 2 分钟改为 **30 分钟兜底**。推送丢失、监听器重启或服务器重启时，兜底任务仍会补上。
- PC 不需要开放入站端口，也不需要 Windows 防火墙规则；长连接由 PC 主动建立，服务器有新音频时立即回复，效果等同服务器通知。
- 相关文件：`server/notify.py`、`server/routers/agent.py`、`server/routers/recordings.py`、`app/notify_listener.py`、`tools/install_agent_task.ps1`、`server/tests/test_agent_prefetch.py`。
- 监听器每 5 分钟会因长连接超时重连一次，这是空闲等待，不是任务队列轮询；实际任务查询只在收到通知或 30 分钟兜底时发生。

### 5.8 ffmpeg/ffprobe 缺失与队列恢复（2026-10-28）

19:00–21:00 的现象不是代理没运行：

- 18:02–20:58 外网中断，预取和监听日志都是 `SSL: UNEXPECTED_EOF_WHILE_READING`；但一个约 27MB、1 小时 51 分的录音已经在断网前预取到本地。
- 19:02:50 和 19:32:48 代理两次尝试本地转写，都因为 **`找不到 ffprobe`** 立即失败；第三次失败后任务被移入 `data/cloud/orphaned/`，所以 20:02、20:32 的兜底轮次显示「本地没有待转写音频」。
- 20:58 网络恢复，监听器收到新通知；21:03 又预取了一个约 24MB、1 小时 40 分的录音。

修复：

- 把 ffmpeg 9.0.2 的 `ffmpeg.exe` 和 `ffprobe.exe` 放到 `data/tools/ffmpeg/bin/`；`app/config.py` 会把它自动前置到 `PATH`，不再依赖计划任务的系统 PATH。
- `process_local_job` 增加媒体工具预检：缺少 ffmpeg/ffprobe 时只记录警告并**保留本地音频**，不消耗失败次数，也不把任务移入 orphan。
- 已把 27MB 的 orphan 任务移回 `data/cloud/prefetch/`，重置 failures=0，并用 ffprobe 验证可读。
- 当前服务器队列 **5**、本地预取 **5**（总时长约 8 小时 14 分，约 120MB）。其中 3 个是 10-27 因 ffprobe 失败、已重新排队的任务；另外 2 个是 10-28 的排队任务。全量拉取绕过了默认 `prefetch_limit=2`；后续自动预取仍保留 2 个的限额。两段时长接近（约 1 小时 40 分）的音频按服务器队列原样保留，未自行去重。
- **不要删除 `data/tools/ffmpeg/`**；如果以后升级 ffmpeg，保持 `ffmpeg.exe`、`ffprobe.exe` 在该目录或系统 PATH。

### 5.9 全量测试与环境修复（2026-10-29）

全量回归时发现项目 `.venv` 的基础 Python 已被破坏：`C:\Users\asus\AppData\Local\Python\pythoncore-3.11-64` 只剩 DLL 和 pythonw，缺少 `python.exe` 与 `Lib`，所有 `python`/`pythonw` 启动都会失败，计划任务的代理也受影响。

处理：

- 安装 Python 3.11.9 到 `C:\Users\asus\AppData\Local\Programs\Python\Python311`。
- 更新 `.venv/pyvenv.cfg` 的 `home`/`executable` 指向新安装；原文件备份为 `.venv/pyvenv.cfg.bak-20261028`。
- 验证 `venv` 可导入 `httpx`、`torch`，`cloud_agent status` 正常；计划任务运行结果 `LastTaskResult=0`。
- 若 `.venv` 需要重建，使用 Python 3.11.9 x64，并保留现有 `data/cloud/agent.json` 配对信息。

测试结果：

- 服务端 `pytest server/tests -q`：**36 passed**。
- PC 端 `pytest tests -q`：**6 passed**。
- Android `assembleRelease` + `testReleaseUnitTest`：**BUILD SUCCESSFUL**；APK 0.2.3 / versionCode 5，签名证书一致。
- Android `lintRelease`：修复 2 个 `MissingPermission` 错误（通知权限检查）和 API 30 前台服务类型守卫后 **0 errors, 4 warnings**；已作为 **0.2.3 / versionCode 5** 发布（SHA-256 `d323a9fa…`）。
- 线上只读冒烟：`/health` queue 5 / notes 5；queued API 5；通知长连接 2 秒等待正常；Tailscale 直连 66ms。
- 当前 5 个本地预取任务仍在等电脑空闲处理，测试没有触发转写，也没有改动业务数据。

### 5.10 运行环境与工具箱修复（2026-10-30）

现象：本地转写能跑，但摘要阶段全部失败；代理把 5 个已预取的长录音（合计约 8 小时 14 分）连续失败 3 次后移进 `data/cloud/orphaned/`。

三个独立根因：

1. **Ollama 模型清单损坏（摘要 404）**：`qwen3.5:4b` / `qwen3.5:9b` 的 manifest 引用的 blob 被删掉了（4b 缺 license 11 KB，9b 缺 params 109 B）。`/api/tags` 只读清单，所以 `--check` 显示「已安装」，但 `/api/show`、`/api/chat` 一律 404，摘要对 8 套候选配置逐个重试后报「所有本地摘要模型配置均失败」。
   - 处理：备份到 `data/backup/ollama-manifests-20261030/`，从 manifest 里删掉缺失的 layer（模型权重、config、params 保留），修完 `ollama show` 和 `/api/chat` 均正常。注意 manifest 必须是无 BOM 的 UTF-8 JSON，带 BOM 会让 Ollama 报 `invalid character 'ï'`。
2. **FunASR 断网时加载不了已缓存模型**：`AutoModel(model="paraformer-zh")` 每次构造都会访问 ModelScope 核对文件列表；断网时抛 `model 'paraformer-zh' is not registered`，看起来像模型不存在，实际是网络问题。
   - 处理：新增 `app/models.py::resolve_model_dir()`，把 4 个模型别名解析到 `models/modelscope/models/<repo>/snapshots/master`，命中本地目录就交给 FunASR，完全离线加载。
   - `app/cloud/agent.py` 把「模型未缓存 + 模型加载失败」以及网络类异常当成环境问题：保留本地音频、不消耗 3 次重试，避免像 ffprobe 那次一样把任务打成 orphan。
3. **孤儿任务没有回收手段**：新增 `python -m app.cloud_agent requeue [--job <id>] [--dry-run]`，把 `orphaned/` 里服务器仍在排队的音频放回 `prefetch/`，`failures` 归零，并按音频时长从短到长重排（短任务先跑）。

另外：

- `CloudClient.queued_jobs()` 的 `limit` 收敛到服务端允许的 `1..10`（之前传 200 直接 422）。
- `app/health.py` 改用 `/api/show` 逐个校验模型能否加载；`app/summarizer.py` 只对真正可用的模型重试，没有可用模型时直接提示「清单存在但缺少权重」。

验证：

- 本地全链路：`demo_meeting.wav` → 18 段转写 → `qwen3.5:9b`（num_gpu=8）生成纪要 → 归档资料库，105.8 秒完成。
- 模型解析：4 个 FunASR 模型全部命中本地缓存，`unresolved_models()` 为空；转写日志只从本地 `snapshots/master` 加载，不再出现 `Downloading …`。
- 长音频分段：100 分钟录音按停顿对齐切成 7 段（约 15 分钟/段），GPU 每段 21–24 秒，产出 236 KB `segments.json`、80 KB 逐字稿。
- 长转写 map-reduce 摘要：9813 字逐字稿切 3 段，`qwen3.5:4b`（num_gpu=8）196 秒产出 2219 字课程笔记。
- 云端全链路：`run --once --force` 处理 24.8 分钟课程录音，04:29 开始、04:34 上传成功（`note_4850d9db…`），服务器队列 7→6、笔记 5→6。
- 测试：`pytest server/tests tests -q` → **58 passed**（新增 `tests/test_models.py` 7 项、`tests/test_requeue.py` 5 项、`tests/test_summarizer.py` 4 项）。
- 计划任务：`MeetingNotesCloudAgent`、`MeetingNotesNotifyListener`、`OllamaKeepAlive` 均在位；监听器 `Running`，保活任务 `LastResult=0`。04:32 那轮 CloudAgent 返回 2，是因为手动强跑的代理正持有单实例锁，属预期。
- Android 工具链：`tools\android-sdk`、`jdk-17.0.20.1+1`、`gradle-8.9`、`android\keystore\release.jks` 都在，10-29 构建的 0.2.3 APK 仍在；本轮未改 Android 代码，未重跑 Gradle。
- 内存约束：本机 16 GB，Ollama 9b + FunASR 同时加载时可用内存会掉到 5 GB 以下；这时再起第二个 CPU 版 FunASR 会 `MemoryError`（或 torch `c10.dll` 访问冲突崩溃）。转写走 GPU，不要并行跑第二个 ASR 进程。
- 队列：本节记录时本地 `prefetch/` 剩 4 个（100.3 / 100.5 / 111.6 / 156.8 分钟），服务器排队 6 个。其中 `job_f8865…`（100.3 分钟）是手动强跑时在摘要阶段被外部结束的，音频仍在，会在下一次空闲轮次重跑；目前没有“摘要断点续跑”，中断后转写会重做。后续这 5 个长录音已在 05:32–07:45 全部处理并回传，见 5.11。

### 5.11 默认 ASR 切换为 Whisper（2026-10-30）

- **引擎**：新增 `app/whisper_transcriber.py`，可选 `MEETING_ASR_ENGINE=whisper`，使用 faster-whisper 1.2.1 + CTranslate2，模型目录 `models/faster-whisper-small`（约 484MB，已被 `.gitignore` 排除，不要提交）。默认引擎仍是 FunASR（见 5.12），Whisper 失败时也回退 FunASR。
- **显存保护**：装载前调用 `free_vram()`；空闲显存低于 `MEETING_WHISPER_VRAM_MIN_GB`（默认 2.5GB）直接用 CPU/int8。GPU 装载失败，或转写抛 OOM/cuBLAS/cuDNN 类错误时，重建 CPU 模型重试一次；仍失败或模型缺失则回退 FunASR，并在日志说明原因。每段转写前再检查一次，低于 0.8GB 会切 CPU。
- **分段**：Whisper 阈值 600s 触发、目标 600s、最短 300s、最长 900s；FunASR 保持 1800/900/300/1200。复用 `silencedetect + plan_boundaries + split_wav`，worker 合并时间轴并加「第N段」前缀。
- **说话人**：Whisper 不提供说话人分离，所有段落标为「发言人0」，转写稿抬头和警告会注明；`--speakers 0=张三` 在 Whisper 模式下不起作用。需要 cam++ 时设 `MEETING_ASR_ENGINE=funasr`。
- **引擎记录**：`asr_worker` 回报实际引擎（`whisper`/`funasr`），`transcript.md/json`、`meta.json` 记录 `asr_engine`，回退时文档不会误写成 Whisper。
- **Windows CUDA**：CTranslate2 不会自己找 `torch/lib` 的 cuBLAS/cuDNN；`whisper_transcriber.py` 在导入前把该目录加入 DLL 搜索路径和 `PATH`。
- **依赖**：`requirements.txt` 新增 `faster-whisper>=1.2,<2`；当前环境已装 1.2.1。
- **验证**：
  - 13.5 秒中文 TTS：`cuda/float16`，3 段、49 字；模型装载约 1.2 秒。
  - 1494.06 秒合成音频：切成 2 段（600 + 894 秒），段时长合计与源文件完全一致；两段清单合并的偏移和「第2段发言人0」前缀已核对。
  - 设备选择：模拟 1.2GB 空闲显存 → CPU/int8；6GB → CUDA/float16；强制 `cpu` 和无 GPU 均落到 CPU。
  - 完整流水线：13.5 秒 TTS → Whisper（cuda）→ `qwen3.5:4b` 纪要 → 归档，24.3 秒完成；`transcript.md` 抬头为「Whisper」且带说话人说明，`meta.json` 含 `asr_engine=whisper`。测试条目已删除。
  - `pytest server/tests tests -q` → **58 passed**。
- **尚未验证**：还没用真实长会议跑完「Whisper 转写 → Ollama 纪要 → 回传」的完整流水线；下一次服务器入队任务会自然覆盖。Whisper 与 FunASR 的真实录音识别质量也还没有做对照。
- **队列现状（2026-10-30 09:20）**：本机 `prefetch/`、`outbox/`、`orphaned/` 均为空；05:32–07:45 代理已用旧 FunASR 引擎处理完 5 个长录音并全部回传成功。服务器端数字本轮未复核：`app.cloud_agent status` 连接 Tailscale HTTPS 时握手超时。
- **自检**：`python -m app.cli --check` 已识别 faster-whisper 1.2.1、本地 Whisper 模型（0.45GB）和 CUDA 12.8，全部 OK。

### 5.12 FunASR / Whisper 准确度对比（2026-10-30）

测试集全部是本地合成音（Windows SAPI，Microsoft Huihui）：`demo_meeting.wav`（57.6 秒，7 句、3 个音色变体）、4 条 10 秒左右的短句（数字/日期、技术术语、人名、中英混合），以及同一会议音频叠加白噪声（约 10dB SNR）的版本。共 6 条、533 个参考字符。

评分口径：繁转简（OpenCC）、中文数字/百分比/日期统一为阿拉伯形式、去标点/空格/大小写，按字符计算 CER。FunASR 为 SeACo-Paraformer-large + FSMN-VAD + CT-Punc + CAM++；Whisper 为 faster-whisper small、`cuda/float16`、`beam_size=5`、`language=zh`。

| 场景 | 时长 | FunASR CER | Whisper CER |
|---|---:|---:|---:|
| demo_meeting（3 个音色变体） | 57.6s | 3.6%（7/193） | 5.2%（10/193） |
| 数字/日期 | 10.4s | 0%（0/38） | 0%（0/38） |
| 技术术语 | 11.1s | 0%（0/39） | 15.4%（6/39） |
| 人名（语速较慢） | 10.0s | 0%（0/31） | 9.7%（3/31） |
| 中英混合（语速较快） | 9.7s | 0%（0/39） | 0%（0/39） |
| 会议音频 + 白噪声 | 57.6s | 0.5%（1/193） | 5.2%（10/193） |

汇总：

| 指标 | FunASR | Whisper |
|---|---:|---:|
| 干净音频 micro CER | **2.06%**（7/340） | 5.59%（19/340） |
| 含噪音频 micro CER | **0.52%**（1/193） | 5.18%（10/193） |
| 全部 micro CER | **1.50%**（8/533） | 5.44%（29/533） |
| 整条完全正确 | **4/6** | 2/6 |
| 模型装载耗时 | 49.7s | **0.95s** |
| 156.3 秒音频纯转写耗时 | 9.02s（RTF 0.058） | **5.63s（RTF 0.036）** |
| 说话人分离 | **3 人（正确）** | 不支持，统一发言人0 |

典型错误：

- FunASR：`准备好`→`往后推`、`用例`→`用力`、`测试环境周五前就绪`→`测试环境模块的就绪`。
- Whisper：`权限`→`全线`、`联调`→`连条`（3 次）、`风控`→`封控`、`灰度`→`挥赌`、`李思远`→`李思源`、`就绪`→`就续`；另有一条输出为繁体中文。

结论与边界：

- 在这组中文合成音上，FunASR 的字符准确率、噪声鲁棒性和说话人分离都明显更好；Whisper small 的主要问题是中文同音字/领域词混淆，且偶发繁体输出。
- Whisper 的优势是模型装载快、纯转写 RTF 更低，中英混合样本与 FunASR 打平；如果换成 medium/large 或更大的模型，准确率可能提升，但本机 8GB 显存和耗时会明显增加，尚未测试。
- 样本只有 6 条、533 字，且全部是 TTS，**不能直接代表真实会议**；结论只用于“当前默认 small 模型是否适合中文会议”这个决策。真实录音还需要带人工校对文本的测试集。
- 已按这组数据把默认引擎切回 `MEETING_ASR_ENGINE=funasr`；Whisper 保留为可选（`MEETING_ASR_ENGINE=whisper`），换 medium/large 或更大模型后可再评估。

稳定性补充：`app/cloud/agent.py` 的 outbox 目录重命名增加了 5 次、每次 100ms 的 `PermissionError` 重试，避免 Windows 索引/杀毒软件短暂占用导致本地结果被误判为失败。全量测试连跑两次均为 **58 passed**。

### 5.13 标题回退为 audio 的修复（2026-10-30）

- 现象：5 条长录音的 `minutes.md` 有内容，但摘要模型没有按模板输出，`extract_section` 找不到 `## 课程主题`，`topic` 回退到源文件名 `audio`；手机端优先展示 `note.topic`，所以也显示 audio。
- 修复：`app/library.py` 新增 `derive_topic()` / `derive_summary()` / `is_generic_topic()`；支持多级标题、文档标题冒号后缀、正文里的“关于…的课程/会议”描述、分段标题（优先含“核心/重点”），并跳过“这是一份…”等模型自述；兜底用转写正文，不再用 audio/录音类文件名。`app/pipeline.py` 改用新函数。
- 历史修复：5 条本地条目已重新推导主题、更新 `meta.topic`/`summary` 并重命名目录，`index.json` 已重建；本地不再有 audio 标题。
- 服务端：新增 `PATCH /api/v1/notes/{job_id}`（PC 权限，更新 notes 表和 `meta.json`）和 `CloudClient.update_note()`；测试覆盖 PC 更新、手机拒绝、404。已通过 SSH harness 部署到服务器并回填 5 条旧笔记，服务器上不再有 `audio` 主题；部署备份在 `/tmp/meeting-notes-backup-20261030-171653`，Koishi/NapCat 保持 active。
- 稳定性：prefetch 和 outbox 的目录重命名都走同一套 `PermissionError` 重试，修掉 Windows 索引/杀毒软件导致的偶发 `empty` 失败。
- 测试：`pytest server/tests tests -q` → **68 passed**（连跑两次）。

### 5.14 仅保留定时拉取，Ollama 按需启动（2026-10-30）

> 2026-10-30 18:03 已恢复客户端推送监听，见 5.15；Ollama 按需启动、不保活的策略保留。

- 计划任务只保留 `MeetingNotesCloudAgent`（登录时 + 每 30 分钟执行 `run --once`），负责拉取服务器未转写音频。`MeetingNotesNotifyListener`、`OllamaKeepAlive` 已从安装脚本移除，本机也已卸载；`app/notify_listener.py`、`tools/ollama-keepalive.vbs` 已删除。服务器推送接口保留，但客户端不再常驻监听。
- `CloudAgent.tick` 现在先检查空闲和 `next_local_job()`；只有确实有待转写任务时才调用 `ensure_ollama()`，不会再因为“空闲但没任务”而启动 Ollama。
- 任务开始前记录 Ollama 是否已在运行；如果由代理启动，任务结束且 `/api/ps` 没有加载中的模型时调用 `stop_ollama()` 释放内存。用户本来就在运行的 Ollama 不会被停止。
- `ensure_ollama()` 不再触发保活计划任务，直接启动本机 Ollama，等待时间放宽到 45 秒。
- 本机 Ollama 的开机启动快捷方式已移到 `%LOCALAPPDATA%\MeetingNotes\Ollama-startup.lnk.bak`，Ollama 当前已停止。
- 注意：本机 Ollama 刚自动升级到 0.40.13，受限进程下启动时出现 `manifests-v2: Access is denied` 并返回 500，自动启停没能在这台机器上完整跑通；启动入口沿用原来的 `ensure_ollama`，需下一次真实任务观察 `agent.log`。若仍失败，再单独处理 Ollama 数据目录权限。
- 测试：`pytest server/tests tests -q` → **69 passed**。

### 5.15 恢复客户端推送监听（2026-10-30）

- 从上一版提交恢复 `app/notify_listener.py`；安装脚本重新注册 `MeetingNotesNotifyListener`（登录启动、长连接），同时保留 `MeetingNotesCloudAgent` 每 30 分钟拉取兜底。
- `OllamaKeepAlive` 仍不恢复：只有代理确认空闲且本地有任务时才启动 Ollama，任务结束释放。
- 本机已重装任务：`MeetingNotesCloudAgent` Ready、`MeetingNotesNotifyListener` Running；`data/cloud/notify.log` 显示 18:03:44 连接成功并收到一次通知，触发代理后因用户仍在操作，未领取任务，也未启动 Ollama。
- 测试：`pytest server/tests tests -q` → **69 passed**。

### 5.16 会话待办 M1（2026-11-10）

规格见 `docs/chat-todo-spec.md`。本轮在不改动会议录音链路的前提下实现了 M1 核心代码，工作分支 `feature/chat-todo-m1`；回档点：

```text
分支：backup/pre-chat-todo-20261110
tag： pre-chat-todo-20261110
```

**服务器**

- `server/db.py` 新增 `device_settings`、`device_health`、`chat_sources`、`chat_batches`、`chat_messages`、`todos`、`todo_events`，`user_version=2`；只新增表，不改现有表。
- 新增 `/api/v1/chat/*`、`/todos/*`、`/agent/chat/*`、`/devices/health`；`/me` 返回 `device_kind/digest_enabled/capture_enabled`；配对支持可选 `device_kind=main|capture`。
- `notify.py` 改为 `notes/inbox/todos` 三通道，旧的无 lane 调用仍等价于 notes。
- 批次租约 180 秒、attempts≥3 失败、按 `client_batch_id` 幂等、消息精确/近似去重、动作事务应用、跨会话修改拒绝、每设备 60 批/小时限流。
- 原文 24 小时、批次元数据 30 天、事件 180 天、墓碑 90 天、设备健康 30 天；服务启动和每小时各跑一次聊天清理，CLI `cleanup` 也会执行。
- 聊天/待办接口不记录正文、sender、标题全文。

**PC**

- 新增 `app/chat/{schema,prompt,worker,store,scheduler}.py` 与 `app/chat_agent.py`（`run/once/status`）；默认模型 `qwen3.5:4b`，输出 JSON Schema + Pydantic 校验，坏 JSON 重试一次，单条非法动作丢弃，全部非法才失败。
- 聊天 P0：长轮询 inbox，领取前获取 `processing_lock`；会议占用时写 `data/cloud/yield.request` 并等待安全点；一次最多处理 3 批。
- `app/pipeline.py` 新增阶段级 `yield_check`/`PipelinePaused`/`resume_state`；断点保存在 `data/cloud/prefetch/<job>/pause_state.json`，恢复时跳过重复 ASR。Gradio 默认不传 yield，行为不变。
- `CloudAgent` 优先续跑暂停任务；`CloudClient` 新增聊天批次、通知、健康接口。
- `tools/install_agent_task.ps1` 新增 `MeetingNotesChatAgent` 计划任务（pythonw、登录启动、无 `.cmd` 闪窗）；**尚未在本机执行安装脚本**。

**安卓**

- 新增通知监听、解析、本地缓冲/去重、WorkManager 批量上传、来源白名单、健康上报、待办同步与分组、每日摘要、待办/采集/诊断界面、分享文本补录、采集节点模式。
- 通知权限/监听服务只处理微信、企微（可配置额外包名）；通知详情隐藏时只计数；采集开关默认关闭，需在「设置 → 聊天待办」主动开启。
- token 改为 Android Keystore AES-GCM 加密，读取时迁移旧明文；`allowBackup=false` 保持不变。若 Keystore 不可用会回退明文并仍可使用，排查时注意。
- `TodoStore` 用 JSON + StateFlow；本地待同步操作按顺序推送，409 冲突以服务器为准并触发全量拉取。
- 采集节点隐藏录音 Tab、不运行每日摘要；主手机显示采集节点和 PC 在线状态。

**验证（2026-11-10）**

- Python：`NO_PROXY= no_proxy= .venv/Scripts/python.exe -m pytest server/tests tests -q` → **117 passed**（含聊天批次→PC→待办端到端、notes/todos 通道隔离、用户活动门控、租约/幂等/清理/暂停续跑）。
- 安卓：`testDebugUnitTest` **27 passed**（通知解析、分组时区/午夜/优先级、文本归一化、待办推送筛选）；`assembleDebug`、`assembleRelease`、`lintDebug` 通过（lint 0 errors；4 个既有 warning）。
- 说明：本机 `NO_PROXY` 含 `[::1]` 会让 httpx 0.28 解析代理失败，跑 Python 测试时需清空；Android 工程在中文路径下 JDK 17 读取 Gradle 参数文件会按 GBK 解码导致 ClassNotFoundException，单元测试使用 ASCII 盘符映射（`subst X: "<项目目录>"`，从 `X:\android` 运行）即可，构建产物不受影响。
- **已部署（2026-11-10 11:09）**：服务器代码已备份后更新，持久备份在 `/var/backups/meeting-notes/20261110-1110/`（`server.tar.gz` + SQLite `.backup`，600 权限）；`user_version=2`，新表齐全，`meeting-notes`/Koishi/NapCat/tailscaled 均 active，会议队列保持 2 个未受影响。
- **待办独立推送（2026-11-10）**：服务器 `notes` 与 `todos` 是两条独立通道，会议回传只 bump notes，待办应用只 bump todos；安卓新增 `TodoPushListener` 长轮询 `/api/v1/todos/notifications`，电脑处理完并回传后立即同步，并用独立的 `todo_push` 通知渠道（与会议上传/摘要通知分开）提醒新待办。仅对 `source_id` 非空、`for_me=true` 且 1 小时内创建的新待办提醒；断网重连保留版本游标，联网后补推离线期间的结果。App 进程被系统杀死时无实时通知，仍有 15 分钟待办同步和每日摘要兜底。
- **实测问题与修复（2026-11-11）**：0.3.2 实测未收到待办推送。服务器取证：`chat_batches=0`、`chat_messages=0`、`todos=0`；手机健康上报 `pending_uploads=47`、`notification_access=1`、最后捕获在更新前；PC 聊天代理从 06:34 起连不上服务器（SSL EOF），手动重启任务后恢复长轮询。根因是：采集开关默认关闭后，上传 Worker 也把 `chatCaptureEnabled` 当成了上传前置条件，更新前缓存的 47 条消息被永久挡住；同时后台代理进程在电脑休眠/网络切换后停留在失效连接上。
  - 0.3.3 修复：上传 Worker 只要求已配对，关闭采集仍会清空已缓冲消息；维护 Worker 始终触发上传；WorkManager 改用 `REPLACE` 打断卡住的旧任务链；采集页/诊断页显示上次上传错误。
  - 已手动重启 `MeetingNotesChatAgent`，服务器日志确认恢复 `/agent/chat/notifications` 长轮询和 `/agent/health`。
  - 真实模型冒烟又发现：`qwen3.5:4b` 默认把推理写进 `message.thinking`，`content` 为空；且输出 schema 只强制 `action` 时模型会省略 `title`/`evidence`，动作会被全部丢弃。PC 端已改为 `think=false` 并把 `title/todo_id/assignee/for_me/owner_confidence/confidence/evidence` 设为必填；真实模型合成消息已能产出合法 create/update 动作。该修复只涉及 PC，不需要新 APK。
  - **用户活动门控（2026-11-11）**：聊天代理在领取批次前和每批之间检查用户空闲/CPU/GPU；默认要求空闲 120 秒、CPU ≤30%、GPU ≤20%，用户工作或游戏时批次留在服务器队列，不启动 Ollama、不占用显存。模型 `keep_alive` 默认改为 5 秒，处理完尽快卸载。阈值可用 `MEETING_CHAT_IDLE_SECONDS`、`MEETING_CHAT_CPU_MAX`、`MEETING_CHAT_GPU_MAX` 调整，设 `off` 可关闭对应检查。该改动只涉及 PC，需要重启 `MeetingNotesChatAgent`。
- **已发布 0.3.3（versionCode 9）**：APK SHA-256 `f740ec30bfc1187c97b46d39d6b246a1fe9e20d0cd830f2d6872f913316b7502`，大小 12,180,142 字节；服务器 `/api/v1/app/latest` 与下载接口哈希一致。签名证书沿用 `2665753b…`。
- **已安装 PC 计划任务**：`MeetingNotesChatAgent` 已运行（LastTaskResult=267009），`chat_agent.log` 显示已连上服务器；会议通知监听仍有一个常驻实例。
- **未完成**：M0 真机验证（微信/企微通知详情、锁屏、免打扰、HyperOS 后台、隐藏详情）、真实聊天样本的模型准确率、08:30 实际到达时间、OCR Phase 3。上述项目不得宣称已验收。

## 6. 常用命令
### 测试

```powershell
# 服务端（FastAPI/SQLite/配对/上传/笔记/更新）
.venv\Scripts\python.exe -m pytest server/tests -q

# PC 端（长音频分段等辅助逻辑）
.venv\Scripts\python.exe -m pytest tests -q
```

最近一次结果（2026-11-10）：服务端 + PC 端共 **115 项通过**（需先清空 `NO_PROXY`）。

```powershell
# Android 单元测试（中文路径下建议先 subst 一个 ASCII 盘符）
subst X: "<项目目录>"
cd X:\android
$env:JAVA_HOME = "<JDK17 目录>"
<gradle-8.9>\bin\gradle.bat --no-daemon testDebugUnitTest assembleDebug
```

### 本机

```powershell
# 工作台
.venv\Scripts\python.exe -m app.webui

# 托盘客户端（正常入口）
.venv\Scripts\python.exe -m app.client

# 云代理单轮
.venv\Scripts\python.exe -m app.cloud_agent run --once

# 同步本地纪要
.venv\Scripts\python.exe -m app.cloud_agent push "data\library\2026\10\<条目目录>"

# 把 orphaned/ 里失败过的音频放回预取队列（先 --dry-run 看清单）
.venv\Scripts\python.exe -m app.cloud_agent requeue --dry-run
.venv\Scripts\python.exe -m app.cloud_agent requeue
```

### Android 构建

```powershell
cd android
$env:JAVA_HOME = "C:\path\to\jdk-17"
C:\path\to\gradle-8.9\bin\gradle.bat assembleRelease
```

- 使用项目现有的稳定签名密钥；**不要轮换密钥**，否则已安装的 App 无法应用内更新。
- 遇到 Windows 文件被占用导致 `mergeDexRelease` 失败：先 `gradle --stop`，删除 `android/app/build/intermediates/dex/release/mergeDexRelease`，再重试。
- 增量构建偶尔显示 `UP-TO-DATE` 但产物未更新；发布前建议停 daemon 后全量构建一次，并核对 versionCode / 签名。

### 发布 APK

把签名 APK 上传到服务器后，以 `meeting` 用户执行：

```bash
cd /opt/meeting-notes
sudo -u meeting env MEETING_DATA_DIR=/var/lib/meeting-notes \
  .venv/bin/python -m server.cli publish-apk /tmp/meeting-notes.apk \
  --version-code <code> --version-name <版本> --changelog "<说明>"
```

发布后验证 `/api/v1/app/latest` 的 `version_code` 和 `sha256` 与本地 APK 一致。

### 服务端代码更新

- 代码在 `/opt/meeting-notes`，更新前先备份 `server/`。
- 上传后保持 `root:root`，目录 755、文件 644；数据目录仍由 `meeting` 用户写入。
- 先做 `py_compile` / 导入检查，再 `systemctl restart meeting-notes`。
- 服务没有自动重载，改 Python 文件必须重启。
- 验证 `/health`、查看 `journalctl -u meeting-notes -n 50`，并确认 `koishi`、`napcat`、`tailscaled` 仍为 active。

## 7. 本次改动的提交拆分

本次工作已提交到 `main`，可用 `git log --oneline -5` 查看完整哈希：

1. **`feat: sync local library notes to phone`**
   - `server/routers/notes.py`
   - `server/tests/test_note_import.py`（新）
   - `app/cloud/client.py`
   - `app/cloud/importer.py`（新）
   - `app/cloud_agent.py`
   - `app/webui.py`
2. **`perf(android): foreground parallel upload and note cache`**
   - `android/app/build.gradle.kts`（0.2.2 / versionCode 4）
   - `android/app/src/main/AndroidManifest.xml`（dataSync 前台服务）
   - `upload/UploadWorker.kt`、`upload/UploadScheduler.kt`
   - `data/ApiClient.kt`、`data/Models.kt`、`data/NoteCache.kt`（新）
   - `MainActivity.kt`、`MeetingApp.kt`
   - `NotesScreen.kt`、`NoteDetailScreen.kt`、`RecordScreen.kt`、`PairingScreen.kt`、`SettingsScreen.kt`
3. **`docs: add handoff notes and ignore promo workspace`**
   - `README.md`、`HANDOFF.md`、`.gitignore`
4. **`docs: record Tailscale direct connection`**
   - `HANDOFF.md`（直连验证与实测速率）
5. **`fix(agent): keep Ollama available and resume stalled downloads`**
   - `app/cloud/client.py`、`app/cloud/agent.py`、`app/cloud/ollama.py`
   - `server/tests/test_cloud_agent.py`
   - `tools/install_agent_task.ps1`、`tools/ollama-keepalive.vbs`
   - `HANDOFF.md`（本次故障与修复）
6. **`feat(agent): prefetch audio and process offline`**
   - `app/cloud/agent.py`、`app/cloud/client.py`、`app/cloud/config.py`
   - `server/routers/agent.py`、`server/tests/test_agent_prefetch.py`、`server/tests/test_cloud_agent.py`
   - `README.md`、`docs/cloud-architecture.md`、`HANDOFF.md`
7. **`feat(agent): push new-audio notifications to the PC`**
   - `server/notify.py`、`server/routers/agent.py`、`server/routers/recordings.py`
   - `app/notify_listener.py`
   - `tools/install_agent_task.ps1`
   - `server/tests/test_agent_prefetch.py`、`README.md`、`docs/cloud-architecture.md`、`HANDOFF.md`
8. **`fix(agent): require ffmpeg and recover orphaned audio`**
   - `app/config.py`、`app/cloud/agent.py`
   - `README.md`、`HANDOFF.md`
9. **`fix(android): guard revocable notification permission`**
   - `android/.../MeetingApp.kt`、`android/.../recording/RecordingService.kt`
   - `HANDOFF.md`（全量测试记录）
10. **`release: Android 0.2.3`**
    - `android/app/build.gradle.kts`（versionCode 5 / 0.2.3）
    - `HANDOFF.md`

**不要提交**：

- `promo/`：约 170MB，含最终片和中间素材，已加入 `.gitignore`；如需长期归档，放 GitHub Release 或移出仓库。
- `data/`、`.venv/`、APK、签名文件、部署笔记，均已被 `.gitignore` 覆盖。

## 8. 待办与下一步

1. **直连已完成**（UDP 41641，PC/手机均 direct）；下次手机上传时确认实际分片速率，并继续观察隧道是否保持在 direct。
2. 在手机上安装 0.2.3，确认：
   - 笔记列表 / 详情第二次打开是秒显；
   - 断网或 Tailscale 未连时仍能看到缓存，详情页会显示「上次缓存」提示；
   - 上传通知栏显示进度，短录音能很快完成。
3. 当前服务器队列 5 个任务、本地预取 5 个（总约 8 小时 14 分）；3 个是此前 ffprobe 失败后重新排队的任务，已全部拉到本地。等电脑空闲后依次处理，确认能从本地转写到 queued 回传。
4. `promo/` 已加入 `.gitignore`；如需长期归档，发布到 GitHub Release 或移出仓库。
5. 视情况在手机上把 Tailscale 设为「始终开启 VPN」并关闭其电池优化，减少隧道断开。
6. 保留 `data/tools/ffmpeg/bin`（ffmpeg/ffprobe）；如果系统升级或清理，先确认这两个程序仍在，否则代理会暂不转写并保留队列。

## 9. 约束与安全注意事项

- **共享服务器**：同机跑着 Koishi / NapCat。除 2026-10-25 经用户同意新增的 UFW `41641/udp`、以及 2026-10-26 经用户同意新增的安全组 UDP 41641 外，不要改动 UFW、安全组、其他 systemd 单元或端口。
- **安全组现状**：除 UDP 41641 外，还有系统创建的全量 ICMP、SSH 22、RDP 3389 入方向规则。Linux 上未监听 RDP，但 3389 对 `0.0.0.0/0` 开放并不必要，建议后续单独确认是否删除；不要顺手改动。
- **公网暴露**：FastAPI 仍只监听回环，通过 Tailscale Serve 提供 HTTPS。UDP 41641 只承载 WireGuard，不直接暴露 HTTP。
- **密钥边界**：服务器 token、配对码、SSH `target.json`、Android keystore、`/android/keystore.properties` 只在本地保存。不要读取、打印或提交。
- **隐私**：不要把真实会议标题、纪要正文、本机绝对路径写进公开文档、宣传片或提交信息。
- **应用更新**：Android 必须继续使用现有稳定签名；发布前核对 `versionCode` 严格递增。
- **资源限制**：服务器 2C2G，`meeting-notes.service` 内存上限 300MB；线上分片大小 1MB（`MEETING_CHUNK_MB=1`）。不要随意加大并发或分片，先看内存和磁盘。
- **拉取与通知**：保留 `MeetingNotesCloudAgent`（默认 30 分钟拉取兜底）和 `MeetingNotesNotifyListener`（登录后长连接）。不要恢复 `OllamaKeepAlive`；Ollama 只在确认有空闲条件且本地确实有待转写任务后启动，任务结束且没有加载中的模型时自动停止。
- **Ollama 生命周期**：不要再注册 Ollama 开机自启或 5 分钟保活。
- **推送语义**：服务器在 `complete_recording` 生成 job 后调用 `bump()`；监听器触发一次代理，代理仍按预取/空闲/回传流程工作。PC 没有开放入站端口。
- **单 PC 代理**：预取不占服务器租约，当前只应运行一个 PC 代理实例。不要在多台机器同时启用预取，否则会重复下载和计算；结果回传按 job_id 幂等，但不会自动去重计算。
- **离线结果**：服务端允许 PC 对 `queued` 任务直接回传结果，不消耗 attempts；这是离线转写的关键路径，不要收紧成必须持有租约。
- **媒体工具**：ffmpeg 与 ffprobe 是转写前置依赖。当前放在 `data/tools/ffmpeg/bin`，`app/config.py` 会自动加入 PATH；不要只依赖系统 PATH。缺少时 `process_local_job` 会保留本地音频、不计失败次数。
- **Python 运行时**：`.venv` 依赖 `C:\Users\asus\AppData\Local\Programs\Python\Python311\python.exe`（3.11.9）。不要删除；如果 `.venv` 重建，recreate 后要保留 `data/cloud/agent.json` 配对文件。旧 base `pythoncore-3.11-64` 已损坏，`pyvenv.cfg` 已改指向新安装。
- **服务器版本号**：服务端健康检查的 `version` 仍是 `0.1.0`，属于历史配置；排查时不要拿它和 Android 版本混淆。

## 10. 快速验收清单

```text
[x] /health 返回 ok=true（2026-10-30 04:35：queue 6 / notes 6）
[x] 长音频任务在 Ollama 和 ffmpeg/ffprobe 可用时能完成下载、转写和摘要；24.8 分钟课程录音已跑通并回传
[x] 缺少 ffmpeg/ffprobe 时本地任务保留在 prefetch，不会因连续失败被移入 orphan
[x] Android `assembleRelease`、`testReleaseUnitTest` 通过；`lintRelease` 0 errors（4 warnings）
[x] 服务端 + PC 端 69 项测试通过（2026-10-30）
[x] 04:35 时剩余的 5 个长录音已于 05:32–07:45 全部转写并回传；09:20 本机 prefetch/outbox/orphaned 均为空
[x] Whisper 模型本地加载（cuda/float16），13.5 秒 TTS 转写成功
[x] 1494 秒音频按 600/900 秒阈值切成 2 段，时间轴合并正确
[x] 空闲显存低于 2.5GB 时选择 CPU；GPU 失败可回退 CPU/FunASR
[x] `app.cli --check` 识别 faster-whisper 1.2.1 与本地 Whisper 模型
[x] 合成音频跑通 Whisper → qwen3.5:4b → 归档完整流水线（24.3 秒）
[x] 默认 ASR 已切回 FunASR；Whisper 仅通过 `MEETING_ASR_ENGINE=whisper` 启用
[ ] 真实长会议跑完 Whisper（可选引擎）→ Ollama 纪要 → 回传全链路
[ ] 服务器 `/health` 队列与笔记数复核（2026-10-30 09:20 Tailscale 握手超时）
[x] 计划任务为 `MeetingNotesCloudAgent` + `MeetingNotesNotifyListener`；`OllamaKeepAlive` 已移除
[x] `notify.log` 显示长连接建立并能在收到通知后触发代理
[ ] Ollama 自动启停需在真实任务中验证（当前受限环境启动 Ollama 报 manifests-v2 权限错误）
[x] `ollama show qwen3.5:4b` / `qwen3.5:9b` 可加载，`/api/chat` 能返回内容（manifest 已修）
[x] 4 个 FunASR 模型全部命中本地缓存，`unresolved_models()` 为空（断网可转写）
[x] 100 分钟录音分段转写（7 段）通过；9813 字逐字稿 map-reduce 摘要（3 段）通过
[x] 工作台 `http://127.0.0.1:7861/` 返回 HTTP 200
[x] `cloud_agent requeue` 能把 orphaned 任务放回 pretch 并按短任务优先排序
[x] /api/v1/app/latest 返回 version_code=9 / 0.3.3，下载接口哈希一致（2026-11-11）
[ ] 手机安装 0.3.3 后能打开笔记，且二次打开秒显
[ ] 新录一段 1 分钟音频，通知栏出现上传进度并很快完成
[ ] 手机上传完成后，PC 的 `notify.log` 立即出现「收到服务器新音频通知」，随后 agent.log 出现「已预取音频」
[ ] 联网时 `data/cloud/prefetch/` 出现任务；断网后仍能完成转写并写入 outbox；恢复联网后自动上传
[x] PC 空闲后 agent.log 出现「开始本地转写」，结果直接上传（2026-10-30 04:29、04:34）
[x] 安全组放行后 tailscale ping 显示 direct（PC/手机均为 53ms 左右）
[x] git status 中没有 data/、APK、keystore、promo/、models/ 等不应提交的内容（2026-10-30 09:25）
[x] 聊天待办 M1 代码、服务器/PC/安卓自动测试通过（2026-11-11，117 + 27）
[x] PC 聊天模型用户活动门控：工作/游戏时不领取批次、不启动 Ollama
[ ] 待办独立推送真机验证：电脑处理完成后手机收到 `todo_push` 通知，会议通知不混入
[ ] 0.3.3 验证 47 条旧缓冲是否自动上传、服务器是否生成批次/待办（2026-11-11 实测中）
[ ] 聊天待办 M0 真机验收：微信/企微通知、隐藏详情、锁屏/免打扰、HyperOS 后台
[ ] 真实聊天样本的待办准确率/重复率/时间准确率
[x] 服务器部署聊天接口并备份数据库（2026-11-10，备份 `/var/backups/meeting-notes/20261110-1110/`）
[x] 本机安装 `MeetingNotesChatAgent` 计划任务（Running）
[ ] 每日摘要 08:30 真机到达时间
[ ] OCR 补读（Phase 3，未实现，按规格默认关闭）
```
