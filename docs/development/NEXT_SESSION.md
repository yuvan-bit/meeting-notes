# 会议记录开发交接

最后更新：2026-12-16 01:45（北京时间）。仓库 `main` 工作区干净，HEAD `74780e4`（0.4.3 发布与文档），下接 `39e0d2c`（0.4.0~0.4.3 WIP 快照）和 `2183173`。本地领先 `origin/main` 14 个提交，尚未推送。

协作约定：用户允许并行分工、旧录音本地测试；以同一台小米主手机采集并提醒，超级岛暂缓；不要读取网页凭据，不要把私人录音/逐字稿上传外部模型；交接中不记录凭据或私人内容。

## 当前状态（先看这里）

| 项目 | 状态 |
|---|---|
| 线上 Android | **0.4.3 / versionCode 13**，2026-12-16 01:12 通过现有更新服务发布 |
| 手机 | **0.4.3 已安装**：ADB 只读 `lastUpdateTime=2026-12-16 01:20:11`；型号 2510DRK44C，纯 `arm64-v8a` |
| 服务器更新服务 | `latest.json` = 0.4.3、versionCode 13；APK 31,855,384 字节 |
| 服务器后端 | **未随本次更新**：代码和数据库沿用 2026-12-15 10:59 的 0.4.0 部署 |
| 本机回归 | Android 75 项 JVM 测试通过；Python 250 通过、1 跳过 |
| Linux 微信补采 | `meeting-wechat` / `meeting-wechat-inbox` active，登录与真实通知仍未验证 |
| 工作区 | 无未提交源码改动；`dist/`、`tmp/` 在 `.gitignore` 中 |

## Android 0.4.3（已完成并发布）

- 发布：`dist/会议记录-0.4.3-release.apk`，31,855,384 字节，SHA-256 `bcd0a33bec44aec757af03cf7048edc371423b3dcfad899f5675a1ad84dfe7bf`；签名与 0.4.2 相同（证书 SHA-256 `2665753b688608fd885b4aee2b9175e61a564bdad49b8004f72dd183a1487f49`）。发布脚本 `tmp/release043-publish.sh`，0.4.2 的 APK 与 `latest.json` 备份在 `/var/lib/meeting-notes/backups/pre-043-20261216/` 并已校验。
- 课表导入四入口：教务网页、课表截图、教务文件、粘贴课程列表。
  - **企微扫码登录教务系统**：应用内 WebView 打开学校教务页（当前写死湖北商贸学院 `jwxt.hbc.edu.cn`，仅允许 `*.hbc.edu.cn` 与企微扫码域名，禁止明文/跨站跳转）。用户自行用企微扫码或学校账号登录；进入个人课表、选学期、切到「列表」后手动点「识别导课」，只在该时刻读取当前页表格；不保存登录资料。JS 提取有 512 KB、400 行上限；红色斜体待筛选课程会提示核对或删除。
  - **识别课表长截图**：本机 PP-OCRv4 mobile + ONNX Runtime，模型在 `android/app/src/main/assets/ocr/`（约 10.6 MB），完全离线。长图按 384 像素条带分段解码，按表格线推断星期/节次/周次，处理合并单元格、缺失分隔线、同节次多门课、单双周/不连续周段、拼接断行；结果写入可编辑文字框，识别失败提示对照原图裁剪。此前对示例原图（约 1156×15290）的回放结果为 24 条排课记录 → 展开 126 次课，其中一处星期缺失、一处标题被拼接截断，导入预览会提示核对。
  - **按节次导入**：课程明细支持「节次」列；勾选「按节次填写学校作息」后从第 1 节起逐行填 `08:00-08:45`。识别结果只有节次时会自动展开作息填写框。校验范围 1~53 周、每节起止递增、节次与显式起止时间一致、单双周与周次一致、最多 5000 次课。
  - 预览：显示有课周数、首末周、时间重叠提示；「返回修改」保留刚才的识别/粘贴内容与作息，「放弃预览」丢弃本次预览，原有已保存课表在确认前不变。
- 记住：合并单元格、缺线、多课程同节、断行等仍可能识别错，**识别结果和学校作息必须真机核对**；页面结构或学校教务系统变化也可能让网页识别失效。
- 包体：onnxruntime 自带 4 种 ABI，全量约 63 MB；`defaultConfig` 增加 `ndk.abiFilters = ["arm64-v8a"]` 后降到 31.9 MB。若要支持 32 位设备或 x86 模拟器需先移除该限制。

### 本次已验证

- Android：13 个测试类、75 项 JVM 测试全部通过（`tmp/build-043.log`），含 OCR 离线识别、真实长截图回放、节次导入。aapt2 确认包名 `com.meetingnotes.app`、versionCode 13、versionName 0.4.3；apksigner 确认签名与 0.4.2 一致。
- Python：`250 passed, 1 skipped`（`tmp/regression-043.log`）。
- 发布后经 `https://meeting-server.taile31a22.ts.net` 实际读取 `/api/v1/app/latest` 得到 0.4.3，完整下载 APK 并核对 SHA-256 一致；`/health` ok。`meeting-notes`、`meeting-wechat`、`meeting-wechat-inbox`、`napcat` 均 active、NRestarts=0，未重启、未改配置。
- 手机：ADB 只读确认 0.4.2 于 01:20 更新到 0.4.3（版本名与 versionCode 均 13）。01:45 查看 Tailscale 时 `redmi-k90` 显示 offline（上次约 01:20），应用如需联网先确认手机 Tailscale 在线。

### 尚未验证（真机功能）

长截图 OCR 的真实识别质量（合并单元格、缺失分隔线、同节次多门课、单双周、拼接断行、超长图耗时/内存）；教务网页真实页面、企微扫码登录流程、列表结构与提取结果；按节次作息导入的保存/回读；预览后返回修改再确认；时间冲突提示；深色模式与大字体布局；取消对话框后的编辑保留行为。旧功能（通知采集、离线重试、提醒、小组件）在 0.4.3 上也未做真机回归。

## 服务器与部署现状

- 更新服务只替换了 `/var/lib/meeting-notes/app/latest.apk` 与 `latest.json`，元数据为 0.4.3；发布暂存目录 `/opt/meeting-notes/.release-043-20261216/`。
- 后端代码与线上只差一处：本地 `server/routers/agent_chat.py` 多只读接口 `GET /api/v1/agent/chat/review`，线上仍返回 404；手机 0.4.3 不调用它。其余 `server/` 文件哈希与线上一致。`deploy/install-server.sh` 本地与线上不同（补采相关），均未部署。
- 发布后端前先备份 `server/` 与数据库副本到 `/var/lib/meeting-notes/backups/pre-<版本>-<日期>/`，验证后再重启 `meeting-notes`；注意长连接退出可能需要 90 秒才会被 systemd 终止（0.4.0 发布时出现过）。参考 `deploy/tasks/002-deploy-control-plane.md` 与 `tmp/release042-publish.sh`/`tmp/release043-publish.sh`。
- SSH 管理程序：`C:\Users\asus\Downloads\AI恋人\deploy\harness`（`node ssh.mjs exec|runfile|put`）；多行脚本写成 UTF-8 无 BOM、LF。交接不记录任何账号密码或配对码。
- Linux 微信补采（2026-12-15 部署）：官方 Linux 微信 4.1.13.29 + 自写桌面通知接收；`meeting-wechat` 私有 Xvfb/D-Bus（内存回收 440 MiB、硬上限 600 MiB、CPU 0.8 核），`meeting-wechat-inbox` 走 Unix socket、白名单、内存上限 100 MiB；未新增公网端口。只接收桌面通知，约 40 秒去重，只写「待确认」，手机不会立即弹窗。登录入口为项目根目录 `服务器微信登录.bat`（需用户手机扫码），`health.json` 登录字段固定 `unverified`，真实登录与通知覆盖待测。曾只读采样：2 核/1736 MiB，微信服务约 262 MiB，CPU 空闲 98–100%，未 OOM；登录后峰值未知。

## 已知问题与风险（下次开工前可复核）

1. 消息采集不能保证 100%：微信无系统通知、隐藏正文、图片/语音、免打扰群、合并通知都可能漏；Linux/Windows 补采也只覆盖部分。
2. 服务端去重风险（规划时复现）：同一会话跨天相同文字、或同文不同时间（如「今天 15:00 前交…」与「16:00 前…」）可能被误合并，是否在 0.4.x 修复需跑对应复现测试。
3. 三套存储并存：CaptureBuffer（SQLite）、TodoStore（AtomicFile/JSON）、Reminders（SharedPreferences）；规划迁到统一 Room；离线 409 冲突目前可能清除待同步操作。
4. 提醒模型依赖「截止前 15 分钟/稍后 10 分钟/早上 8:30」；只有日期没有时间的事项可能没有独立闹钟，需要区分发生/截止/准备/出发/提醒时间。
5. 身份与上下文判断仍以关键词/正则为主；群昵称、角色、组别、省略上下文、改期/取消识别仍不足。
6. 手机 USB 安装独立测试包曾返回 `INSTALL_FAILED_USER_RESTRICTED`；本次 0.4.3 是应用内更新安装。独立回放包（`-PisolatedReplay=true`）真机验证仍需允许 USB 安装。
7. 教务网页导入写死了学校与页面；教务小程序与企微日程可能是两套系统；学校真实页面/字段、扫码流程、合并单元格均待真机验证。
8. 企微智能机器人、企微日程读取、电脑微信窗口补采、网页 AI 交叉核对均仅有合成/本地测试或待授权验证；Windows 微信补采为实验功能，默认关闭。
9. ASR：约 103 分钟录音解码全零；两个 90 秒片段双引擎分歧 52.44% / 58.24%（无人工真值）；9B 本地总结能力差，默认走人工网页 AI 流程。
10. APK 仅 arm64-v8a；OCR 模型与 onnxruntime 使安装包固定约 31.9 MB。

## 下一步建议

1. **先做 0.4.3 真机实测**（用户已完成安装）：按 `docs/wechat-review.md` 的流程测长截图 OCR、教务网页扫码登录与列表提取、按节次作息导入、预览→返回修改→确认保存→重新进入核对、冲突提示；记录失败样例与截图（不要提交私人课表/凭据）。
2. 视需要部署服务端只读接口 `GET /api/v1/agent/chat/review`（先备份 server 与数据库，重启后验证 `/health` 与接口 404→200；手机不依赖）。
3. Linux 微信 `服务器微信登录.bat` 扫码登录，观察 24–72 小时内存与通知覆盖；补掉线健康监控和「服务器→手机即时提醒」前先做双端对照统计。
4. 按 [路线图](../personal-assistant-roadmap.md) 推进：统一 Room、离线冲突保护、身份/会话上下文/任务关联、提醒时间模型；ASR 评测（Qwen3-ASR 1.7B/0.6B、Qwen3-ForcedAligner、专业词库、低置信复核）；网页 AI 自动化前先人工验证。
5. 不要 reset 工作区、不要丢弃已有数据；升级前确认手机未在录音，保护应用包与原始记录。

## 常用命令

```powershell
# Python 回归（项目 .venv）
$env:NO_PROXY = 'localhost,127.0.0.1,::1'
& .venv/Scripts/python.exe -B -m pytest -q -p no:cacheprovider tests server/tests --tb=short

# Android：X: 映射到项目根（中文路径直接跑 Gradle 会失败）
$d = 'C:/Users/asus/Downloads/tools'
$env:JAVA_HOME = "$d/jdk-17.0.20.1+1"
$env:ANDROID_HOME = "$d/android-sdk"
Set-Location X:/android
& "$d/gradle-8.9/bin/gradle.bat" :app:testDebugUnitTest :app:assembleRelease --console=plain --max-workers 2 '-Pkotlin.incremental=false'
```

- Gradle 需要读写 `~/.gradle`（native-platform、缓存）；若在 DSH 沙箱中报 `Failed to load native library 'native-platform.dll'`，需在可访问用户目录的模式下运行。不要并行跑 Gradle 和 GPU 推理（曾耗尽内存）。
- 发布 APK 流程：递增 `versionCode/versionName` → 构建并验证版本/签名 → 复制为 `dist/会议记录-<版本>-release.apk` → 备份线上 `latest.apk`/`latest.json` → 上传到 `/opt/meeting-notes/.release-<版本>-<日期>/release.apk` → 参考 `tmp/release043-publish.sh` 执行 `publish-apk` 并校验 `/api/v1/app/latest`、`/api/v1/app/apk?v=<code>`、`/health`。写入 `latest.json` 不需要重启服务。
- 外部验证地址：`https://meeting-server.taile31a22.ts.net`（仅在 Tailscale 内可达）。

## 关键文件

- 交接：本文件；协作文档 `AGENTS.md`；路线图 `docs/personal-assistant-roadmap.md`。
- 使用说明：`docs/wechat-review.md`（补采、课表四入口）、`docs/phone-reminders.md`、`docs/web-summary.md`、`docs/asr-evaluation.md`。
- 0.4.3 课表代码：`android/app/src/main/java/com/meetingnotes/app/course/`（`AcademicImportDialog`、`AcademicPortalDialog`、`AcademicScreenshotOcr`、`AcademicTextRecognizer`、`AcademicGrid`、`AcademicCourseCells`、`SemesterScreen` 等）；模型与许可证 `android/app/src/main/assets/ocr/`。
- 测试：`android/app/src/test/java/com/meetingnotes/app/course/AcademicScreenshotTest.kt` 等；最近日志 `tmp/build-043.log`、`tmp/regression-043.log`、`tmp/release043-publish.sh`、`tmp/ocr-real4.log`。
- 发布包：`dist/会议记录-0.4.3-release.apk`（0.4.0~0.4.2 同级保留，均在 `.gitignore` 中未入库）。
- 服务器：代码 `/opt/meeting-notes`，数据 `/var/lib/meeting-notes`，应用更新目录 `/var/lib/meeting-notes/app`，备份 `/var/lib/meeting-notes/backups/`。

## 历史发布记录

- **0.4.2（2026-12-15 19:47）**：versionCode 12，12,296,802 字节，SHA-256 `ec74bfa5…6f96ef`，71 项 JVM 测试通过；手机整学期课表导入（xlsx/csv/tsv/txt/ics、粘贴、系统日历），备份 `/var/lib/meeting-notes/backups/pre-042-20261215/`。
- **0.4.1（仅本地构建）**：versionCode 11，SHA-256 `BE97CAEF…6BB95`，57 项 JVM 测试；`LocalCheckWorker` + `CaptureBufferState.localPending`（入队与待识别 ID 同事务、启动/重连恢复、离线重试、同会话顺序、待识别项不被上传清除）、通知前文解析、选文补录（ShareActivity）、系统日历读取；独立回放包因 USB 安装受限未执行。
- **0.4.0（生产）**：versionCode 10，SHA-256 `62E4DC3B…1F740`；SQLiteOpenHelper 事务队列、AtomicFile 待办、重连回补、诊断、身份配置、离线规则、闹钟、下一件事和小组件；服务端新增来源编号、手机/电脑待办合并与手改/已关闭保护、`supports_phone_actions`。
- **2026-12-15 10:59 控制面发布**：备份 `/var/lib/meeting-notes/backups/pre-040-20261215/`（server.tar.gz、meeting.db、retry.db、preview.db、旧 latest.apk/json，均校验）；数据库副本连续迁移两次通过；线上检查 31 条笔记、34 条录音、34 个任务、21 条待办原字段未变；首次校验曾把过期缓存计入持久数据触发回滚；旧进程等待连接关闭 90 秒后被 systemd 终止。经 Tailscale 验证下载包逐字节一致。Koishi 当时 inactive，NapCat 与 Tailscale 正常。
- **更早**：转写默认 FunASR、备用 faster-whisper；转写与 AI 总结解耦，默认保存逐字稿，网页 AI 人工提交/导回，本地 Ollama 可选；详情见 `docs/asr-evaluation.md`、`docs/web-summary.md` 与 Git 历史。
