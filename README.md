# 聆序（Lingxu）

记录，让日常有序。

<img src="assets/app_icon.png" alt="聆序图标" width="96" />

[品牌与图标源文件](docs/brand.md)

收拢录音、课程和待办的个人工作台。安卓端支持录音和断点上传，电脑可预取音频并在空闲时用 FunASR 或 faster-whisper 转写。默认先保存逐字稿，再由你在工作台准备材料，手动提交给所选网页 AI 并导回回答。也可只转写或选择本地 Ollama。详见[网页总结使用指南](docs/web-summary.md)。

安卓当前为0.4.18/code28，支持内置HTTPS入口、邀请码注册/已有账号登录、个人主页和本地头像；本轮连接修复已保留数据安装，用户连续10次连接正常。新设备首次需联网认证，成功登录后可离线录音和使用缓存，联网补同步。服务端提供持久处理、按实际录音时间和内容归类、自建档案、笔记高亮/照片及受限答疑。通知支持本人/所有人任务、可取得原图时的本地OCR、分享/导入图片和录音任务醒目；源码实现与真机体验的验证范围见[详细交接](docs/development/HANDOFF_2026-12-18.md)。

账号采用小范围邀请注册：管理员通过 `invite-code` 生成一次性高熵邀请码，可选绑定目标邮箱和有效期；邀请码只以哈希保存，注册成功、过期或管理员撤销后不能再次使用。用户用邀请码、邮箱、昵称和至少 15 位密码注册，服务器分配 15 位随机纯数字用户 ID；注册完成后用短期账号会话生成一次性设备配对码，设备凭据随后独立保存。当前版本按可信渠道分发邀请码，尚未接入邮件发送与邮箱验证服务，不应当作公开自助注册入口。

当前服务器通过Nginx的`/meeting/`提供公网HTTPS，普通手机不需Tailscale或手填地址；用户已授权停用服务器Tailscale。线上由本地SenseVoice转写，Responses网关做文字总结及知识点AI，已核验约99分钟真实录音的音频覆盖、产物、公网读取、高亮和一次答疑。识别准确性尚未人工验收，网关存在历史uncertain；手机问答历史回看、本人档案为空时的任务回填等缺口仍保留。PC本地工作台为另一使用路径，其模型能力不代表服务器能力。详见[详细交接](docs/development/HANDOFF_2026-12-18.md)、[执行记录](docs/development/EXECUTION_2026-12-18.md)及[服务器发布手册](deploy/server-release-2026-12-18.md)。

## 功能

工作台新增[电脑微信补采、学期课表和多通知核对](docs/wechat-review.md)。电脑补采为实验功能，默认关闭。手机日历导入需要 Android 客户端 0.4.1；课表长截图离线识别和应用内教务网页扫码导入需要 0.4.3。

- **本地转写**：支持常见音频/视频文件，自动转成 16kHz WAV 后送入 FunASR；超过 30 分钟的长录音按停顿自动分段、逐段识别后合并时间轴。可设 `MEETING_ASR_ENGINE=whisper` 改用 faster-whisper：超过 10 分钟自动分段（目标 10 分钟、最长 15 分钟），装载前检查空闲显存（默认低于 2.5GB 直接用 CPU），GPU 失败自动降级 CPU，Whisper 不可用时回退 FunASR。
- **会议和课程**按内容类型准备提示词，支持替换姓名等词语、预览文字、导入回答、检查段号和保留旧版纪要。
- **说话人分离**：FunASR 模式使用 cam++ 声纹聚类，可在生成前手工映射 `0=张三,1=李四`；Whisper 模式暂不区分说话人，统一标记为「发言人0」。
- **分类归档**：按 `年/月/日期_类型_主题` 写入资料库，同时生成 Markdown 纪要、逐字稿和元数据。
- **本机工作台**：Gradio 界面浏览资料库、上传处理、查看进度。
- **托盘客户端**：常驻内存约 40MB；关闭工作台窗口即释放 WebUI 与浏览器窗口，再次启动只重开窗口。
- **安卓 App**：录音/暂停/续录、前台上传与并发分片断点续传、笔记本地缓存秒开、笔记列表与搜索、Markdown 预览、附件下载、应用内检查更新。
- **聊天待办**默认关闭。在主手机上选定微信或企业微信会话并设置昵称、组别和角色。手机离线即可识别明确的行动要求，归属不明的进入「待确认」。待办页和桌面小组件显示下一件事，支持截止前提醒、稍后提醒和完成。详见[同机采集与提醒](docs/phone-reminders.md)。
- **空闲代理**通过长连接接收新音频通知，每 30 分钟另有定时拉取。联网时预取音频到本地队列，空闲满 10 分钟、接电源、CPU/GPU 低负载时转写，联网后自动回传。网页总结和仅转写模式不启动 Ollama。
- **保留策略**：服务器音频最多 5GB、最多 30 天；笔记和转写稿永久保留，置顶记录不自动清理。

## 架构

```text
┌──────────────┐   录音 / 分片上传 / 浏览下载   ┌──────────────────────┐
│  Android App │ ─────────────────────────────▶ │  FastAPI + SQLite    │
└──────────────┘        公网 HTTPS /meeting    │  任务队列 / 文件仓库  │
                                                └──────────┬───────────┘
┌──────────────┐   预取音频 / 回传结果                     │
│  PC 空闲代理 │ ◀─────────────────────────────────────────┘
│  FunASR     │
│  / Whisper  │
│  可选 Ollama │ ──▶ 本地资料库（Markdown / 逐字稿 / 元数据）
└──────────────┘
```

## 目录

```text
app/                本地转写流水线、Gradio 工作台、托盘客户端、空闲代理
server/             云端控制面（FastAPI、SQLite、配对、上传、任务租约）
android/            安卓 App（Kotlin + Jetpack Compose）
deploy/             systemd 单元、安装脚本、上线手册
docs/               云端架构与 API 契约
tools/              快捷方式、计划任务安装脚本
assets/             图标
```

运行时数据都在 `data/`（已被 `.gitignore` 排除）；FunASR 模型缓存在 `models/modelscope/`，可选 Whisper 模型在 `models/faster-whisper-small`。

## 环境要求

**桌面端**

- Windows 10/11（托盘与应用窗口逻辑仅适配 Windows）
- Python 3.11（64 位）
- [ffmpeg](https://ffmpeg.org/) 与 ffprobe 已加入 `PATH`，或放到 `data/tools/ffmpeg/bin`（应用会自动加入 `PATH`）
- 可选 [Ollama](https://ollama.com/)，用于本地总结或电脑端聊天分析，默认模型为 `qwen3.5:9b` 和 `qwen3.5:4b`
- 可选 NVIDIA GPU；CPU 也能跑，但速度较慢。Whisper 在空闲显存低于 2.5GB 时自动使用 CPU。

**云端**

- Linux 服务器，Python 3.10+，建议 2 核 2GB 起
- 当前公网安卓包不需要 Tailscale；采用旧内网部署的设备仍需加入对应 Tailscale 网络
- 安卓 8.0+；构建需要 JDK 17 与 Android SDK 35

## 本地使用

```powershell
python -m venv .venv
.venv\Scripts\activate

# 按显卡选择 PyTorch 轮子；requirements.txt 注释里使用的是 CUDA 12.8
pip install torch --index-url https://download.pytorch.org/whl/cu128
pip install -r requirements.txt

# 先检查环境，再预加载所选转写模型。首次下载 FunASR 需要数 GB 空间
.venv\Scripts\python.exe -m app.cli --check
.venv\Scripts\python.exe -m app.cli --preload

# 可选：使用 Whisper 引擎时再下载（约 484MB）
pip install huggingface_hub
huggingface-cli download Systran/faster-whisper-small --local-dir models\faster-whisper-small
```

处理一个文件：

```powershell
.venv\Scripts\python.exe -m app.cli "D:\recordings\meeting.m4a" --type meeting --hotwords "项目名 人名"
.venv\Scripts\python.exe -m app.cli "D:\recordings\lesson.mp4" --type course --speakers "0=张老师,1=李同学"
```

`--type` 可选 `auto`、`meeting`、`course`。结果写入 `data/library/`。默认 `--summary-mode web` 让记录进入「待总结」。仅转写用 `--summary-mode transcript_only`，本地总结用 `--summary-mode local`。单独指定 `--model` 也会启用本地总结。

启动界面：

- `start.bat` 启动 Gradio 服务，按终端显示的本机地址访问工作台。
- `start_client.bat`：启动托盘客户端，并打开工作台；关闭工作台窗口后托盘继续运行。
- `start_agent.bat`：前台运行云代理，便于调试。

打开工作台的「进入资料库 · 网页总结」，选择记录，点「生成提示词与材料预览」。核对外发范围后，在网页手动提交提示词和材料。将回答粘回工作台或读取 UTF-8 文件，核对来源和期限后点「保存到当前记录」。已配对的电脑可点「同步到手机」。详细步骤和版本冲突处理见[网页总结使用指南](docs/web-summary.md)。

## 云端部署

### 1. 部署控制面

把仓库放到服务器的 `/opt/meeting-notes`，然后：

```bash
cd /opt/meeting-notes
sudo bash deploy/install-server.sh
```

脚本会创建 `meeting` 系统用户、虚拟环境、`/var/lib/meeting-notes` 数据目录和 systemd 单元，服务只监听 `127.0.0.1:8000`。保留策略、监听地址等可在 `/etc/meeting-notes.env` 中调整：

```ini
MEETING_DATA_DIR=/var/lib/meeting-notes
MEETING_HOST=127.0.0.1
MEETING_PORT=8000
MEETING_AUDIO_MAX_MB=5120
MEETING_AUDIO_RETENTION_DAYS=30
```

### 2. 公网 HTTPS 与可选 Tailscale

当前安装使用[服务器发布手册](deploy/server-release-2026-12-18.md)：API 仅监听回环，由现有 HTTPS 站点的独立前缀转发，保留同机站点和认证。普通用户入口编入 Release；邀请注册、登录和后续设备凭据鉴权均走该入口。以下为保留的 Tailscale 运维/旧部署方式。

按 [deploy/go-live.md](deploy/go-live.md) 安装 Tailscale、启用 Serve，并确认：

```bash
sudo tailscale serve --bg --yes 8000
sudo tailscale serve status
curl https://meeting-server.<tailnet>.ts.net/health
```

服务仍然只监听回环地址，Tailscale Serve 只把 443 映射到本机 8000，不暴露公网。

如果笔记和大文件加载偏慢，通常是 Tailscale 走了 DERP 中继。可在云服务器安全组和 UFW 同时放行 **UDP 41641**，让客户端与服务器建立直连：

```bash
sudo ufw allow 41641/udp comment 'tailscale direct'
tailscale ping <服务器主机名>   # 出现 direct 即已直连
```

该端口只承载 Tailscale 的 WireGuard 加密流量，不会把 FastAPI 暴露到公网。

### 3. 配对 PC

```bash
# 服务器
cd /opt/meeting-notes
sudo -u meeting .venv/bin/python -m server.cli pair-code --role pc
```

```powershell
# 本机
.venv\Scripts\python.exe -m app.cloud_agent pair --url https://meeting-server.<tailnet>.ts.net --code <配对码>
powershell -ExecutionPolicy Bypass -File tools\install_agent_task.ps1
```

安装脚本注册三个计划任务：

- `MeetingNotesCloudAgent` 每 30 分钟执行一次 `app.cloud_agent run --once`，拉取服务器未转写音频。只有本地总结模式才会尝试启动 Ollama。
- `MeetingNotesNotifyListener`：登录后常驻，保持一条服务器长连接；服务器收到新音频时立即触发一次代理。
- `MeetingNotesChatAgent`：登录后常驻，长轮询聊天批次；会议任务运行时等待安全点，避免同时抢占 GPU。

旧的 `OllamaKeepAlive` 会在安装或卸载脚本运行时自动移除。Ollama 不再开机自启，也不再每 5 分钟保活。自动采集依赖通知使用权、采集开关和白名单。手动分享的文字也会进入待上传队列，关掉开关不会撤回已入队的消息。

卸载任务：

```powershell
powershell -ExecutionPolicy Bypass -File tools\install_agent_task.ps1 -Uninstall
```

本机直接处理的录音不会经过服务器队列。要把这类历史纪要补到手机端，在资料库选中记录后点「同步到手机」，或使用命令行：

```powershell
.venv\Scripts\python.exe -m app.cloud_agent push "data\library\2026\10\<条目目录>"
```

本地条目按设备和本地任务编号去重。同步会上传纪要和原始转写文件，不上传音频。由本版代理处理的手机录音带有 `cloud_job_id`，导入总结后可在支持版本校验的服务器上更新原笔记。旧版记录缺少这个字段时按本地条目处理。

### 4. 安装手机 App

开发调试：

```bash
cd android
./gradlew assembleDebug
```

APK 位于 `android/app/build/outputs/apk/debug/app-debug.apk`。正式用户使用编入 HTTPS 入口的 Release，首次凭邀请码注册或登录已有账号；手填地址和旧配对选项只供开发连接。

正式使用需要固定签名，才能让后续版本覆盖安装：

```powershell
powershell -ExecutionPolicy Bypass -File tools\setup_android_signing.ps1
```

脚本会交互式询问签名密码，生成 `android/keystore/release.jks` 和 `android/keystore.properties`；两者都已排除在 Git 之外。请离线备份 keystore 和密码，丢失后将无法覆盖安装后续版本。

```bash
cd android
./gradlew -PpublicBaseUrl=https://your-server/meeting assembleRelease
```

APK 位于 `android/app/build/outputs/apk/release/app-release.apk`。首次从旧的 debug 签名包切换到正式签名包时，Android 会拒绝覆盖安装；请先上传未同步的录音，卸载旧版后手动安装一次。此后 App 启动时会自动检查新版本，也可以到“设置 → 应用更新”手动检查、下载并调起系统安装器。系统会要求允许“安装未知应用”，不会静默安装。

正式包通过 `-PpublicBaseUrl`（或构建环境 `MEETING_PUBLIC_BASE_URL`）内置 HTTPS 地址，普通界面隐藏运维地址。未配置入口的包会明确显示未配置并禁用登录。已连接旧设备保留其 owner 和服务器，不静默切换或清缓存。调试构建仍支持显式 HTTP 联调。

### 5. 发布安卓更新

递增 `android/app/build.gradle.kts` 中的 `versionCode`，构建 release APK，然后把 APK 传到服务器并发布：

```bash
sudo -u meeting .venv/bin/python -m server.cli publish-apk /path/meeting-notes.apk \
  --version-code 3 --version-name 0.2.1 --changelog "修复若干问题"
```

发布内容写入 `/var/lib/meeting-notes/app/latest.json` 和 `latest.apk`。App 通过 `GET /api/v1/app/latest` 检查版本，下载后校验 SHA-256 与文件大小，再交给系统安装器。更新元数据与签名 APK 可公开下载；账号、音频、笔记和私有图片仍要求各自设备鉴权。公网部署前缀由客户端保留，服务器返回的相对 API 路径不能脱离该前缀使用。

## 配置

| 环境变量 | 默认值 | 说明 |
|---|---|---|
| `MEETING_SUMMARY_MODE` | `web` | 工作台、命令行和代理的默认总结方式，可选 `web`、`transcript_only`、`local` |
| `MEETING_ASR_HOTWORDS` | 空 | 本机转写及代理的默认热词，以空格分隔 |
| `MEETING_LLM` | `qwen3.5:9b` | 本地摘要模型 |
| `MEETING_LLM_FAST` | `qwen3.5:4b` | 快速模型 |
| `MEETING_ASR_ENGINE` | `funasr` | `funasr` / `whisper`；Whisper 初始化或装载失败时自动回退 FunASR |
| `MEETING_ASR_DEVICE` | `auto` | `auto` / `cuda` / `cpu` |
| `MEETING_WHISPER_MODEL` | `models/faster-whisper-small` | Whisper 模型目录（需含 `model.bin`） |
| `MEETING_WHISPER_LANGUAGE` | `zh` | 识别语言；`auto` 为自动检测 |
| `MEETING_WHISPER_BEAM_SIZE` | `5` | 解码 beam 大小 |
| `MEETING_WHISPER_VRAM_MIN_GB` | `2.5` | 空闲显存低于该值时改用 CPU |
| `MEETING_WHISPER_CHUNK_THRESHOLD_S` | `600` | Whisper 模式超过该时长自动分段 |
| `MEETING_WHISPER_CHUNK_TARGET_S` | `600` | Whisper 每段目标时长（秒） |
| `MEETING_WHISPER_CHUNK_MIN_S` | `300` | Whisper 每段最短时长（秒） |
| `MEETING_WHISPER_CHUNK_MAX_S` | `900` | Whisper 每段最长时长（秒） |
| `MEETING_ASR_CHUNK_THRESHOLD_S` | `1800` | FunASR 模式超过该时长的音频自动分段转写 |
| `MEETING_ASR_CHUNK_TARGET_S` | `900` | FunASR 每段的目标时长（秒） |
| `MEETING_ASR_CHUNK_MIN_S` | `300` | FunASR 每段最短时长（秒） |
| `MEETING_ASR_CHUNK_MAX_S` | `1200` | FunASR 每段最长时长（秒） |
| `MEETING_CHUNK_CHARS` | `4000` | 长转写分段摘要的字符阈值 |
| `MEETING_NUM_CTX` | `8192` | Ollama 上下文长度 |
| `MEETING_CHAT_LLM` | `qwen3.5:4b` | 聊天待办提取模型 |
| `MEETING_CHAT_TIMEZONE` | 本机时区 | 聊天提示词里的时区名，可设 `Asia/Shanghai` |
| `MEETING_CHAT_USER_NAMES` | 空 | 逗号分隔的微信昵称，帮助判断“我” |
| `MEETING_CHAT_USER_ALIASES` | 空 | 逗号分隔的别名 |
| `MEETING_CHAT_IDLE_SECONDS` | `120` | 聊天模型要求的用户空闲秒数 |
| `MEETING_CHAT_CPU_MAX` | `30` | CPU 占用超过该值时不跑聊天模型；`off` 关闭 |
| `MEETING_CHAT_GPU_MAX` | `20` | GPU 占用超过该值时不跑聊天模型；`off` 关闭 |
| `MEETING_CHAT_REQUIRE_AC` | `0` | 是否要求接通电源 |
| `MEETING_CHAT_KEEP_ALIVE` | `5s` | 模型驻留时间，处理完尽快释放显存 |
| `OLLAMA_HOST` | `http://127.0.0.1:11434` | Ollama 地址 |

云端录音处理由服务端 dispatcher 负责：录音完整上传后会持久排入转写队列，转写成功后再运行总结。`MEETING_AI_PROVIDER=responses` 会同时启用云端总结和笔记知识点 AI；`MEETING_TRANSCRIPTION_PROVIDER` 单独选择音频转写 provider。设置示例：

| 环境变量 | 默认值 | 说明 |
|---|---|---|
| `MEETING_AI_PROVIDER` | 关闭 | 云端 AI provider；设为 `responses` 后启用共享 Responses 配置 |
| `MEETING_AI_BASE_URL` | `https://apikey.casa/v1` | Responses 服务基址 |
| `MEETING_AI_BEARER_TOKEN` | 空 | Responses bearer token；只放在服务端受保护的运行环境中 |
| `MEETING_AI_MODEL` | `gpt-6.1-sol` | 云端总结及知识点 AI 模型 |
| `MEETING_TRANSCRIPTION_PROVIDER` | 关闭 | `local_sensevoice`、`deepseek` 或 `assemblyai`；与总结网关凭据分开 |
| `MEETING_TRANSCRIPTION_MODEL_DIR` | 空 | `local_sensevoice` 模型目录 |
| `MEETING_TRANSCRIPTION_API_KEY` | 空 | 远程转写 provider 的独立凭据 |

云端配置见 `/etc/meeting-notes.env`，完整 API 契约见 [docs/cloud-architecture.md](docs/cloud-architecture.md)。

## 排障

- **本地总结失败**时先查看资料库中的逐字稿，可改用网页整理。检查 Ollama 时执行 `ollama list` 和 `ollama show <模型>`。只有启动环境设为 `MEETING_SUMMARY_MODE=local` 时，`--check` 才检查 Ollama。
- **代理把任务移进 `data/cloud/orphaned/`**：修好 Ollama / ffmpeg 后先 `python -m app.cloud_agent requeue --dry-run` 预览，再去掉 `--dry-run` 放回预取队列；失败次数会归零，并按音频时长从短到长排队。
- **断网时转写失败**：确认 `models/modelscope/models/` 下已有 Paraformer、VAD、标点、cam++ 四个模型快照。应用会把本地快照目录直接交给 FunASR，命中缓存时不访问 ModelScope。
- **日志显示「Whisper 不可用，改用 FunASR」**：`models/faster-whisper-small/model.bin` 不存在，或 GPU 装载失败。模型缺失时按上面的命令下载；只想用 CPU 可设 `MEETING_ASR_DEVICE=cpu`；确认 `torch` 是 CUDA 版本（CTranslate2 需要 cuBLAS/cuDNN，程序会自动把 `torch/lib` 加入 DLL 搜索路径）。
- **Whisper 转写没有说话人区分**：Whisper 模式按设计不输出说话人，统一标记为「发言人0」。需要 cam++ 声纹聚类时设 `MEETING_ASR_ENGINE=funasr`。
- **转写报 `MemoryError` 或 torch `c10.dll` 崩溃**：本机可用内存不够同时装下 ASR 和 Ollama 大模型。Whisper 在显存不足时会自动改用 CPU；仍失败时先关掉其它占内存的程序、等摘要模型卸载后再转写，不要并行启动第二个转写进程。
- **启动时报 `Python Launcher is sorry to say ... No Python at ...`**：`.venv/pyvenv.cfg` 的 `home` 指向的基础 Python 被删了。装回 Python 3.11.9 到原路径即可；不要为了省事删除 `.venv`，那会丢掉 5 GB 依赖。

## 测试

```bash
pip install -r server/requirements-dev.txt
pytest -q server/tests tests
```

## 交接

开发进度和待验证事项见[日期版交接](docs/development/NEXT_SESSION_2026-12-18.md)和[本次执行记录](docs/development/EXECUTION_2026-12-18.md)，历史部署记录见 [HANDOFF.md](HANDOFF.md)。

## 数据与隐私

- 本地音频、转写和纪要默认只写入 `data/`，不会上传，除非配置了云端代理。
- 云端设备令牌保存在 `data/cloud/agent.json`；服务端只存令牌哈希。安卓端令牌使用 Android Keystore AES-GCM 加密保存，旧明文会在读取时迁移。
- 云端音频默认 30 天后或被 LRU 清理；笔记与逐字稿不参与 5GB 配额。
- 聊天待办默认关闭；开启后只采集用户加入白名单的会话，不读取聊天历史、不自动回复、不执行消息里的指令。通知原图及分享/导入图片在手机本地 OCR，不把原图作为聊天附件上传；用户主动添加的头像/笔记照片存入鉴权私有图片库。聊天原文缓存有效期 24 小时，待办和短证据另行保留。请只监控自己参与的会话，并自行确认是否符合微信/企业微信条款和当地法律。
- 首次下载模型需要联网。网页总结只在你选择打开时请求默认浏览器访问服务主页。提交文字或文件会让对应平台收到内容，自动隐藏可能遗漏信息，请先核对预览。网页脱敏不改变原始逐字稿及配对服务器同步内容。
- 录音前请确认已获得所有参与者同意，并遵守当地法律与组织规定。

## 许可证

本项目以 [MIT License](LICENSE) 发布。第三方依赖与模型的许可见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。

## 鸣谢

感谢 faster-whisper、Whisper、FunASR、ModelScope、Ollama、Qwen、Gradio、pywebview、pystray、FFmpeg、AndroidX / Jetpack Compose、Tailscale 等开源项目及其维护者。本项目的转写、摘要、界面与远程访问能力，都建立在这些工作之上。
