# 会议记录开发交接

2026-12-16，Android 0.4.3 已发布到应用内更新；服务端代码与数据库沿用原部署。先核对 git status，保留已有修改。用户允许并行分工、旧录音本地测试。同一台小米主手机采集并提醒，超级岛申请暂缓。不要读取网页凭据或将私人录音、逐字稿提交给外部模型。

## Android 0.4.3 已发布，2026-12-16 01:12（北京时间）

- 通过现有应用更新服务发布 versionCode 13。`dist/会议记录-0.4.3-release.apk` 共 31855384 字节，SHA-256 为 bcd0a33bec44aec757af03cf7048edc371423b3dcfad899f5675a1ad84dfe7bf，签名与 0.4.2 相同（证书 SHA-256 2665753b688608fd885b4aee2b9175e61a564bdad49b8004f72dd183a1487f49）。0.4.2 的 APK 与 latest.json 已备份到 `/var/lib/meeting-notes/backups/pre-043-20261216/` 并校验，发布脚本在 `tmp/release043-publish.sh`。
- 0.4.3 内容：课表导入新增「企微扫码登录教务系统」（应用内 WebView 打开学校教务页，用户自行登录，手动点识别才读取当前表格，进入预览）和「识别课表长截图」（本机 PP-OCRv4 + ONNX Runtime，长图分条解码，按表格线推断星期/节次/周次，仅在点识别后提供结果）；课程明细支持「节次」列并勾选后逐行填写学校作息，只有节次时自动展开填写框；识别结果可修改后再预览、返回修改保留编辑、确认导入/替换，课表仅存本机。OCR 模型随包约 10.6 MB。
- 为控制安装包体积，`defaultConfig` 增加 `ndk.abiFilters = ["arm64-v8a"]`（onnxruntime 自带四种 ABI，全量约 63 MB，限制后 31.9 MB）。ADB 确认主手机 2510DRK44C 为 arm64-v8a。若以后要支持 32 位设备或 x86 模拟器，需先移除该限制。
- 验证：Android 75 项 JVM 测试全部通过（`tmp/build-043.log`，13 个测试类；含 AcademicScreenshotTest 的 OCR 离线识别、真实长截图回放、节次导入）。Python 250 项通过、1 项跳过（`tmp/regression-043.log`）。APK 用 aapt2 确认包名 com.meetingnotes.app、versionCode 13、versionName 0.4.3。
- 发布后验证：经 Tailscale `https://meeting-server.taile31a22.ts.net` 读取 `/api/v1/app/latest` 返回 0.4.3；`/health` ok；服务 meeting-notes、meeting-wechat、meeting-wechat-inbox、napcat 均 active、NRestarts=0，未重启未改配置。更新服务只替换了 `latest.apk` 与 `latest.json`。
- 服务端代码未更新：本地 `server/routers/agent_chat.py` 比线上多只读接口 `GET /api/v1/agent/chat/review`，线上仍返回 404；手机 0.4.3 不调用该接口。其余 server 文件与部署一致，`deploy/install-server.sh` 本地与线上不同（补采相关安装），均留待单独验证后部署。暂存目录 `/opt/meeting-notes/.release-043-20261216/`。
- 手机状态：ADB 只读确认已安装 0.4.2；本次未通过 ADB 强制安装 0.4.3，待用户在「设置 → 应用更新」检查更新（Tailscale 需在线）。01:14 查看 Tailscale 时 redmi-k90 显示 offline、上次约 4 小时前。真机待测：长截图 OCR 的合并单元格/缺失分隔线/同节次多门课/单双周、教务网页扫码登录与列表提取、节次作息导入、预览后返回修改、确认保存与回读、冲突提示、深色模式与字体放大下的布局。旧版 0.4.2 的课表导入回归也可顺手核对。

## Android 0.4.2 已发布，2026-12-15

- 北京时间 19:47，通过现有应用更新服务发布 versionCode 12，包含 0.4.1 的手机改动和本机教务课表导入。未更换后端代码或数据库，未重启会议和微信服务。0.4.0 安装包和元数据已备份到 /var/lib/meeting-notes/backups/pre-042-20261215/ 并校验。
- dist/会议记录-0.4.2-release.apk 共 12296802 字节，SHA-256 为 ec74bfa5a0f19c5bf7d8e4b99716db6de5cf5358f1488b75208231ec697f96ef，签名与线上 0.4.0 相同。71 项 JVM 测试通过，见 tmp/build-042.log。通过 Tailscale 实测 /health、/api/v1/app/latest 和 /api/v1/app/apk?v=12，下载后校验一致。发布后 USB 只读核对手机仍为 0.4.0，未强制安装。
- 入口和格式见[教务导入说明](../wechat-review.md)。支持课程明细文件、粘贴带表头的列表、ICS 和系统日历。没有对接学校登录页，学校真实格式、企微能否导出、手机预览保存流程均待实测。下一步按实际导出样式核对首末周、作息和冲突提示。如果仅有矩阵周视图，需另做适配。不要保存登录信息和私人课表到项目。

## Linux 微信补采试运行，2026-12-15

- 已在原服务器独立部署官方 Linux 微信 4.1.13.29。meeting-wechat 和 meeting-wechat-inbox 均已启用并运行，前者使用私有 Xvfb 和 D-Bus，后者通过 Unix socket 接收白名单通知，未新增公网端口。登录入口为项目根目录的「服务器微信登录.bat」，由用户在本机操作。主服务与 Android 版本未随补采部署更新。
- 微信服务内存回收阈值 440 MiB，硬上限 600 MiB，CPU 配额 0.8 核，接收服务内存上限 100 MiB。北京时间 18:26 只读采样 30 秒，2 核、1736 MiB 内存，起止可用 840 与 842 MiB，微信服务占约 262 MiB，接收端约 16 MiB。整机 CPU 空闲 98% 至 100%，无交换读写，本次启动微信服务未发生 OOM，会议服务健康。此数据不代表登录后峰值。
- 本地回归 250 项通过、1 项跳过，见 tmp/regression-linux-wechat.log。Linux 隔离模拟通知及临时数据库接收、去重已验证。health.json 的登录字段固定为 unverified，本次进程尚未记录真实通知。登录状态、真实桌面通知及额外覆盖率待测。
- 当前仅监听桌面通知，等待约 40 秒再去重，只写入待确认事项。尚无跨进程即时唤醒，手机不会对这类事项自动弹窗。下一步在已知测试消息下对照手机单独运行和双端运行，统计独有补采、双方漏报、重复、提醒延迟及内存峰值，再决定是否常驻。不要在交接中留存消息正文或登录材料。

## 0.4.1 仅本地，2026-12-15

- [微信补采与课表使用说明](../wechat-review.md)。工作台已接入学期课表、企微日程、企微机器人、网页 AI 引用核对和电脑微信窗口补采。新增只读接口 GET /api/v1/agent/chat/review 尚未上线，暂可手动粘贴。未运行真实企微授权、网页模型提交或生产发布。
- 用户电脑无法常开。以已配对主手机接收、判断、提醒为主，服务器同步，电脑仅选用。新增 LocalCheckWorker 和 CaptureBufferState.localPending，在入队事务中保存待识别 ID，启动和重连恢复，离线重试，同会话顺序处理，待识别项不可上传清除。旧版已缓存的消息无识别标记，不自动重新创建历史任务。支持通知附带的带时间、发送人的结构化前文。见 [手机说明](../phone-reminders.md)。
- Android 0.4.1 版本号 11，dist/会议记录-0.4.1-release.apk 已含本机重试、日历选择和选文补录，与 0.4.0 同签名。SHA-256 为 BE97CAEF7D878DEFE92A2BFB01F751670314869F73ACB01AD292E3605966BB95。57 项 JVM 测试通过，正式包与独立回放包均已构建，见 tmp/build-041-local.log。日历授权、实际数据和变化通知待真机核对。
- USB 已重新连通。Android 17 设备实际安装 0.4.0，微信 8.0.79，企微 5.0.12。监听已授权，服务运行中，已列入系统省电白名单。独立测试包安装返回 INSTALL_FAILED_USER_RESTRICTED。另已编译新增系统 MessagingStyle 两条消息测试的独立回放包，未在手机执行。保留原应用，无需卸载。待手机允许 USB 安装后，按下文独立包流程验证。
- Python 227 项通过，见 tmp/regression-041-windows.log。本机工作台构建为 54 个事件。以虚构数据调用 Gradio 事件验证启动、轮询、读取与清空。Windows 微信 4.2.1.11 正在运行，未发现可用独立聊天窗口。pywinauto 0.6.9 已安装，实际文字可读性、免打扰群、锁屏及真实漏报率待测。未打开私人会话或上传补采。先用一个主动打开的测试群做真实对照。

## 生产交付

- 0.4.0，versionCode 10。dist/会议记录-0.4.0-release.apk 用 apksigner 验证签名与手机 0.3.3 一致。SHA-256 为 62E4DC3BB48E51D49AE5395971BD8589AFFB27E21A49690C477C58BCE081F740。
- SQLiteOpenHelper 事务队列和 AtomicFile 待办存储。新增重连回补、诊断、身份配置、离线规则、闹钟、下一件事和小组件。见 [手机使用说明](../phone-reminders.md)。
- 新服务端支持来源编号、手机与电脑待办合并、手改和已关闭任务保护。GET /api/v1/todos 的 supports_phone_actions 控制新操作同步。已在服务器上只读调用路由函数确认返回 true，手机端实际同步待测。
- 本地转写后默认归档待总结。网页 AI 人工提交及导回，Ollama 可选。笔记更新依赖新版服务端。已测合成材料和本机接口，未验证第三方实际回答及额度。见 [网页总结](../web-summary.md)。
- 一份约 103 分钟录音解码全零，另一份两个 90 秒片段双引擎分歧为 52.44% 与 58.24%，没有人工真值。已加手机 15 秒无信号提示、转写前全零检查和较小 FunASR 批次。避免并行跑 Gradle 与 GPU 推理，本次曾耗尽系统内存。见 [转写评测](../asr-evaluation.md)。

## 生产发布记录

- 2026-12-15 10:59（北京时间）完成发布。桌面的《服务器对接笔记》与 deploy/tasks/002-deploy-control-plane.md 指向同一个 SSH 管理程序。多行脚本写成 UTF-8 无 BOM、LF，运行前确认换行存在。上线前已比对 31 个源码与依赖文件，未发现线上独有的代码改动。
- 服务器备份目录为 /var/lib/meeting-notes/backups/pre-040-20261215/。server.tar.gz、meeting.db（首次切换前）、retry.db（第二次切换前）、preview.db、旧 latest.apk 和 latest.json 均通过 checksums 校验。快照含私人内容，保留在服务器受限目录。恢复前先保护发布后的新增数据。
- 数据库副本连续迁移两次通过。线上已检查 notes.summary_status、todo_message_refs、两个新索引、完整性和外键。与首次切换前相比，31 条笔记、34 条录音记录、34 个任务、21 条待办的原字段均未改变，3 台设备的角色和撤销状态保持一致。任务中 31 个完成，3 个排队。
- 首次校验将过期缓存计入持久数据，触发代码回滚。对照快照确认减少的 6 条消息均超过 24 小时，91 个聊天批次的状态不变。重新切换时旧进程等待连接关闭 90 秒后被 systemd 终止。新服务启动后检查正常，未见新增错误。下次发布前关注长连接退出耗时。未改动其他服务，Koishi 原为 inactive，NapCat 和 Tailscale 持续运行。
- 经 Tailscale 验证 /health、/api/v1/app/latest 和 /api/v1/app/apk?v=10，下载的 APK 共 12,247,574 字节，与本地签名包逐字节相同。健康接口版本 0.1.0 独立于 Android 版本。发布后 ADB 未检测到设备，尚未确认手机安装新版。

## 已验证

Android 43 个 JVM 单元测试通过，包括 500 次合成通知解析、个人规则、改期、提醒计划、来源及回写。独立测试 APK、调试包和签名发布包编译通过。日志 tmp/build-current.log。Python 桌面与服务端 139 项测试通过。日志 tmp/regression-final.log。

~~~powershell
$env:NO_PROXY = 'localhost,127.0.0.1,::1'
& .venv/Scripts/python.exe -B -m pytest -q -p no:cacheprovider tests server/tests --tb=short
~~~

真机 Android 17、澎湃 OS 4，ADB 已授权，旧应用通知使用权和监听服务正常。安装独立测试 APK 返回 INSTALL_FAILED_USER_RESTRICTED，未修改系统设置、未卸载或覆盖旧应用。当时手机仍为 0.3.3；2026-12-16 已确认更新到 0.4.2，见开头。

## 下轮优先事项

先完成 Android 0.4.3 真机实测：长截图 OCR、教务网页扫码登录后识别列表、按节次作息导入、预览后返回修改、确认保存并重新进入核对、冲突与异常提示。手机 Tailscale 当时离线，更新前先连上。若需 x86 模拟器或 32 位设备，再评估 ABI 限制；APK 约 31.9 MB 属预期（OCR 模型与 onnxruntime）。

手机允许安装后，用独立包验证旧缓存迁移、500 条入库和重放、离线更正和任务重载。先核对 X 盘映射指向此项目。中文路径直接运行 Gradle 曾导致测试类加载失败。未映射时可从项目根目录用 subst.exe X: (Get-Location).Path 临时映射，已有其他映射时换空闲盘符。

~~~powershell
$d = 'C:/Users/asus/Downloads/tools'
$env:JAVA_HOME = "$d/jdk-17.0.20.1+1"
$env:ANDROID_HOME = "$d/android-sdk"
$adb = "$env:ANDROID_HOME/platform-tools/adb.exe"
Set-Location X:/android
& "$d/gradle-8.9/bin/gradle.bat" :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest :app:assembleRelease -PisolatedReplay=true --console=plain --max-workers 2 '-Pkotlin.incremental=false'
$dir = 'app/build/outputs/apk'
if ((Get-Content "$dir/debug/output-metadata.json" -Raw | ConvertFrom-Json).applicationId -ne 'com.meetingnotes.app.replay') { throw '未构建独立回放包' }
& $adb install -r -t "$dir/debug/app-debug.apk"
& $adb install -r -t "$dir/androidTest/debug/app-debug-androidTest.apk"
& $adb shell am instrument -w com.meetingnotes.app.replay.test/com.meetingnotes.app.ReplayInstrumentation
~~~

真机验证断网补传及旧客户端兼容。手机升级时检查未在录音，保护原包和原始记录。真实微信与企微、锁屏省电、监听中断、精确闹钟及重启回补均待测。按 [路线图](../personal-assistant-roadmap.md) 统计漏报、误报与延迟，尚无达标结论。继续检验多小时录音和人工稿字错率。网页总结先用虚构稿做端到端人工检验。
