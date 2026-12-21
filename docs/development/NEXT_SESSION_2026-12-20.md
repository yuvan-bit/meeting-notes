# 下一轮接续入口｜2026-12-20

详细事实以 HANDOFF_2026-12-20.md 为准。

## 当前最重要的判断

- 工作区有大量未提交 Android、服务端、网页和测试成果，禁止 reset、clean 或批量覆盖。
- 普通新账号 ID 已按源码设计为 15 位纯数字；legacy-owner 只用于历史兼容。
- 邀请码已支持邮箱绑定、哈希存储、一次性消费、过期和撤销。
- 邮箱验证码服务源码已完成，但 DirectMail 尚未取得 email_configured=ok；真实收件箱、真实注册、登录、手机配对和注销还未完成。
- 2026-12-20 本会话对验证码、账号、邀请码生命周期及认证验证专项重跑为 24 passed；这是本地合成测试，不代表 SMTP/生产邮件已验收。邮件具体边界见 EMAIL_REGISTRATION_ACTIVATION_2026-12-20.md。
- 当前 Release APK 是 0.4.18/code28 的 12 月 18 日旧构建，不能假设包含 12 月 19–20 日后续源码。
- 现有 Android 本地产物为 731 项：730 通过、1 跳过；debug lint 为 0 error、14 warning、9 information。
- 隔离 replay instrumentation 日志通过，但报告 XML 的 tests=0 是自定义 Instrumentation 的报告方式，不是普通 JUnit 数量。
- 云端录音完整上传后会持久排入转写队列，完成转写再总结；高亮短按可进入“问AI”并流式答疑。共享 Responses 网关默认地址、服务端环境要求及本轮测试边界见 [HANDOFF_2026-12-20.md](HANDOFF_2026-12-20.md) 末尾“云端录音处理与高亮答疑”。

## 2026-12-20 UI 重构续测

- 前一轮 UI 改造已覆盖 Android Compose 与 Gradio 主工作台，本轮在已有成果上继续调试；详细代码面和参考规范见 HANDOFF_2026-12-20.md。
- 本轮 Python UI/workflow 目标测试 **56 passed**；Android JVM **731 项、730 passed、1 skipped、0 failures/errors**；Android lint **0 errors / 8 warnings / 9 information**；`assembleDebug` 成功。
- 320dp / 2.0x 合成模拟器走查覆盖录音、笔记、课表、待办、我的、笔记详情和待办详情/新建；修复了 Todo 大字号页头拥挤。补录音启停时模拟器断开，因此没有覆盖该功能。日志显示 UTP `Starting 0 tests`，不能写成 instrumentation 本轮通过。
- 临时合成服务和 replay 已隔离，主包数据未触碰；测试截图/XML 在 `tmp/ui-validation/recheck/`。模拟器退出时还未恢复设置，重启 emulator 后先检查字号/分辨率。未部署/未生成 Release APK。

## 下一轮顺序

1. 运行 git status --short --branch 和 git diff --check，保护所有未提交成果。
2. 不操作浏览器前先跑认证/邀请码/数字 ID专项。
3. 先在安全人工接管可用且已连接服务器的会话中检查 /root/configure-meeting-email.sh 配置写入顺序；只用单一 ECS 云助手/VNC 会话，由用户在隐藏提示输入 SMTP 密码。若没有真实接管或远端连接能力，停止于本地检查，不收集密码到聊天或普通 shell。
4. 只有看到 email_configured=ok 后，才检查服务、健康接口和脱敏邮件状态。
5. 使用真实测试邮箱完成一次验证码、绑定邀请码注册、登录、配对和注销，日志只保存脱敏状态。
6. 继续完成 UI 页面矩阵，重启模拟器后复核 Todo 1.0/1.3/2.0 字号和录音启停；对 Gradio 当前页面补浏览器/键盘走查。
7. 当前源码重新跑受影响的 Python/Android 专项；若准备发布，提升版本、重建 APK、部署匹配后端并做真机回归。

## 2026-12-20 再次续接补记

- 本轮先未见 Edge/ECS/VNC 标签；随后发现内置浏览器中的阿里云 ECS 详情页，但绑定/读取该标签连续超时。工作区也没有 `/root/configure-meeting-email.sh` 正文或生成来源，因此尚未取得可操作的远端终端，无法推进到 SMTP 密码提示或验证脚本顺序。
- 没有输入密码、修改服务器配置、启用邮箱验证或发送邮件。下一步是恢复现有 ECS 标签的内置浏览器控制，再打开阿里云云助手/VNC，只读检查远端脚本并由用户在隐藏提示输入密码。
- `docs/development/NEXT_SESSION.md` 当前处于删除状态，本轮没有恢复它；继续以本日期版和 `HANDOFF_2026-12-20.md` 为入口。

## 2026-12-21 UI 续接补记

- 本轮已修复课表导出按钮状态：默认禁用，只有当前预览成功后才启用；日期、周数、课表或节次作息变化会清除旧预览并禁用导出。网页 AI 回退链接改为 Markdown 输出。
- Android 档案筛选、云端分类筛选和头像编辑动作已改成 `FlowRow`；当前 JVM XML 为 731 项、0 failures、0 errors、7 skipped，`assembleDebug` 成功，lint 为 0 errors / 8 warnings / 9 information。代码已编译，但这三个页面尚未做本轮模拟器视觉验收。
- Gradio 专项为 24 passed；本地隔离浏览器在 320px 视口无横向溢出，导航标签高 48px、键盘焦点可见。合成课表 39 节无时间重叠，预览成功后导出可用；修改日期后旧预览失效并禁用导出。强制模拟主页打开失败时已看到可点击 Markdown 回退链接。
- 本地测试页监听 7861 已停止，8877 无监听；`tmp/ui-validation/recheck/credentials.json` 已精确删除，`tmp/ui-validation/gradio-live-20261220/` 与既有截图/XML 仍保留。不要把历史合成凭据恢复到交接或再次输出。
- `medium_phone` 已启动并恢复物理 1080×2400、420 dpi、1.0 字号；主包和 replay 包仍在，本轮未改包或数据。录音启停仍待隔离 replay 上做设备实测。
- 详细证据与设计参考见 `HANDOFF_2026-12-20.md` §14。继续时先 `git status --short --branch`、`git diff --check`；不要 reset、clean 或批量覆盖工作区。

## 保护规则

不记录密码、验证码、原始邀请码、真实邮箱地址、Cookie、环境文件内容、私人录音和私人通知。不要把历史测试数字、旧 APK 或邮件发布包写成当前线上验收。

## 2026-12-21 真机预览续接

- 当前源码 Release 已安装到真机 `e6e3af68` 并启动至 `MainActivity`；包版本仍为 `0.4.18` / code `28`，签名与安装前一致。详细校验、SHA-256 和 APK 级回滚命令见 `HANDOFF_2026-12-20.md` §15。
- 回滚目录在仓库外 `C:\Users\asus\Downloads\meeting-notes-device-rollback-e6e3af68-20261221-023652`，不要移动或清理。安装前旧 APK 和旧本地 Release 完全相同；更新采用 `adb install -r`，未清 app data。
- 需要用户在设备上目视查看当前 UI。若只需恢复原二进制，按 §15 命令安装 `installed-base.apk`；这不是私有 app data 备份，避免 `pm clear` 或卸载。Preview APK 未升版本号，不作为公共发布件。

## 2026-12-21 剖象 UI 此前构建的真机安装记录

- 此前源码的 `:app:assembleRelease` 已通过；定向测试 `UiStyleSettingsTest` 为 **1 passed**。此前交接所述 `askStreaming` 缺失与当时源码状态不一致：`NoteKnowledgePanel` 使用的 `NoteEnhancementTransport` 已有该方法，本轮没有改动这个接口。
- 真机 `e6e3af68` 已通过 `adb install -r` 安装新 APK，未卸载或清除数据。设备拉回 APK 与新构建 SHA-256 相同：`955A26D691EC33F8ECB2CB3631E249FD7E8371C18CBD4B2E11F5CB322F038B2F`；包名 `com.meetingnotes.app`、版本 `0.4.18` / code `28`、ABI `arm64-v8a`，签名与安装前相同。
- 安装前 APK、安装后 APK 保存在 `C:\Users\asus\Downloads\meeting-notes-device-rollback-e6e3af68-cutaway-style-20261220\`。只备份 APK，没有完整私有 app data 副本；`install -r` 保留现有数据。
- 启动到 `MainActivity` 已确认。ADB 模拟点击被真机以 `INJECT_EVENTS` 权限错误拒绝，未改变设备安全设置；尚未手动验收设置切换、预览页和重启持久性。新设置仍以“现有”样式为默认。
- 这条记录只对应当时的 APK；最新源码构建与验收见下方“剖象 UI 复验补记”。

## 2026-12-21 剖象 UI 复验补记

- 隔离预览 APK `com.meetingnotes.app.cutawaypreview` 构建和 `CutawayUiPreviewInstrumentation` 均通过；真实主包数据未触碰。320dp / 2.0x 下复核录音、笔记、课表、待办、我的、设置和设计预览；常规字号 411dp 与日间/夜间主题也做了目视检查。
- 两种样式均能即时切换并在强停重启后保持。设计预览标题在 2.0x 下没有重叠；笔记、课表和待办沿用各自的纸面构图。
- 最终 Release 构建通过，APK SHA-256 `5D11A9A265E2780BA98F43CDA7F80CB9EBCA3865B2A28FBAB2D7D3E65652E99E`，签名与原签名一致。设计预览标题/插画间距已在 411dp / 1.0x 和 320dp / 2.0x 复验。详见 `HANDOFF_2026-12-20.md` §16。
- Android JVM 全量测试为 738 项，0 failures、0 errors、7 skipped；需经临时 ASCII `subst` 路径运行，直接从中文仓库路径启动会报测试类 `ClassNotFoundException`。临时映射已移除。
- 当前 ADB 只发现 `emulator-5554`；真机 `e6e3af68` 未出现在设备清单，本轮没有把最新 APK 推送到真机。恢复连接后再检查签名/版本并 `adb install -r`，保留 app data，再拉回 APK 核对哈希和启动。
- 最终设计截图在 `tmp/ui-validation/cutaway-design-411dp-1x-v5.png` 和 `tmp/ui-validation/cutaway-design-320dp-2x-v6.png`。模拟器已恢复 1080×2400、420 dpi、1.0 字号和日间主题。当前 Release 仍是同版本本机预览构建，不作为公共发布件。

## 2026-12-21 录音空状态文案精简

- 剖象录音页空列表现在只显示“暂无录音”，已移除“等待第一段声音”和“录音先保存在本机”；声纹插画保留。源码位置及编译证据见 `HANDOFF_2026-12-20.md` §17。
- `:app:compileDebugKotlin` 和 `:app:assembleRelease --offline --no-daemon` 经临时 `Z:` ASCII 映射成功；构建命令结束时已移除映射。最新 Release APK SHA-256 及版本信息见 `HANDOFF_2026-12-20.md` §17。
- ADB 仅发现 `emulator-5554`，真机暂不可用；此改动尚未安装到真机。

## 2026-12-21 录音 AI 与完成版 UI 整合

- 当前整合分支：`codex/meeting-ai-cutaway-integration`。包含录音上传后持久排队转写、转写后总结、知识点相关性判断与 SSE 流式答疑，以及已完成的剖象 UI 和“暂无录音”空状态。
- Android JVM **738 tests / 0 failures / 0 errors / 7 skipped**；Release 构建通过。APK SHA-256 为 `76B0C0E5CD4D3AD5098A70511C5DEAFC0D4EB57065C6B61EF7FB8B722F66AC1F`，签名与现有正式包一致。详见 [详细交接](HANDOFF_2026-12-20.md) §18。
- 服务器 AI 目标专项 **277 passed**。Python 全量曾有 1 个 provider registry 用例失败，但该用例单独复跑和包含它的两个专项集均通过；完整结果仍记为 1167 passed、8 skipped、1 failed，故全量状态尚未全绿。
- 真实 Responses 网关未请求、服务器未部署；bearer token 继续只放在服务器受保护环境变量中。实际录音消费需转写 provider 和 dispatcher 已配置并运行。
- 最新整合 APK 已安装到真机 `e6e3af68`，未清 app data；安装和哈希复核见 `HANDOFF_2026-12-20.md` §20。此前“真机未连接/尚未安装”的状态已过期。

## 2026-12-21 DirectMail SMTP 配置完成

- 服务器 `/root/configure-meeting-email.sh` 原顺序会在写入环境文件前校验并失败；已备份为 `/root/configure-meeting-email.sh.bak-20261221-pre-fix` 并替换为修正版（先合并校验、再原子写入、重启失败回滚）。
- 用户在隐藏提示中亲自输入 DirectMail SMTP 密码，脚本输出 `configuration_validated`、`email_configured=ok`；两个主服务与 cleanup timer 均 active，公网 `/meeting/health` 正常，`MEETING_EMAIL_VERIFICATION_ENABLED=true`，SMTP 参数存在性检查通过。未输出环境文件内容。
- 尚未请求验证码、未发送真实邮件；真实收件箱、邀请码注册、登录、手机配对和注销仍待用户提供测试邮箱后验收。详见 `HANDOFF_2026-12-20.md` §19。

## 2026-12-21 真实发信测试

- 首次发信 `delivery_status=failed`：SMTP 登录 `535 Authentication failure`（用户确认输错密码）；DNS/TCP/TLS 正常。
- 用户重新输入正确 SMTP 密码后配置脚本再次 `email_configured=ok`；重发返回 HTTP 202，`delivery_status=sent`（`send_events_total=2`）。详见 `HANDOFF_2026-12-20.md` §19.1。
- 真实收件箱由用户确认；邮箱绑定邀请码仍有效但未使用，注册/登录/配对/注销尚未执行。详见 `HANDOFF_2026-12-20.md` §19.1。

## 2026-12-21 整合 APK 真机安装

- 真机 `e6e3af68`（`2510DRK44C`）已用 `adb install -r` 安装整合 APK，包 `com.meetingnotes.app` 版本 `0.4.18` / code `28`；应用数据保留，`MainActivity` 已启动。
- 安装后从设备拉回 APK 与本机构建 SHA-256 一致：`76B0C0E5CD4D3AD5098A70511C5DEAFC0D4EB57065C6B61EF7FB8B722F66AC1F`。安装前 APK 及安装后 APK 均保存在仓库外 `C:\Users\asus\Downloads\meeting-notes-device-rollback-e6e3af68-integrated-20261221-122517\`；旧 APK SHA-256 为 `955A26D691EC33F8ECB2CB3631E249FD7E8371C18CBD4B2E11F5CB322F038B2F`。
- 仅确认包安装、签名/哈希和启动；真机功能回归、真实 AI 网关和服务器部署仍未完成。详细记录见 `HANDOFF_2026-12-20.md` §20。

## 2026-12-21 域名连通性诊断

- 用户确认业务域名为 `lingxuapp.asia`，目标入口为 `https://lingxuapp.asia/meeting`。根域名 A 记录已在阿里云添加为 `8.148.8.55`，权威 NS 和公共解析器已确认；原有 4 条 `notify` 邮件记录未改。
- 当前 22/80/443 TCP 可达，HTTP 路径重定向到 HTTPS；IP HTTPS 健康路径严格校验返回 200，但 `lingxuapp.asia` SNI 的 TLS 握手被服务器重置。用户已展示 root SSH 登录成功；无需重新认证。先在该已登录会话只读检查/备份 Nginx，再配置新域名证书并严格验证。
- Android 生产路由已切换到域名并提交 `dc53d4e`；`ServerEndpointTest` 与 `LegacyEndpointRoutingTest` 两项通过。已安装 APK 仍是域名更改前的构建。
- 真机 `e6e3af68` 已在线；当前整合 APK 已单独备份到仓库外 `meeting-notes-device-rollback-e6e3af68-pre-domain-20261221-140451`，SHA-256 与已知整合版一致。成功完成 HTTPS 后再用 `adb install -r` 更新，保留 app data。
- 用户已展示本机 root SSH 登录成功；此前单独启动的自动化 SSH 会话不是该连接，已经结束。不要要求用户重复认证。现有 root 会话仍由用户终端持有；先在该会话只读检查 Nginx/证书/服务状态。阿里云 DNS 控制台和公共解析器 `223.5.5.5`、`8.8.8.8` 均确认 `A @ → 8.148.8.55`，但严格 SNI HTTPS 健康检查仍被服务器重置，本轮未修改 Nginx 或证书。完成证书配置及严格健康检查后，再以 `-PpublicBaseUrl=https://lingxuapp.asia/meeting` 构建 Release、ADB 更新真机并核对哈希；此前 AI 网关和 ASR provider 上线配置仍需另行核验。细节见 `HANDOFF_2026-12-20.md` §21。
- 从 root shell 回报，Nginx active，但当前活动站点只配置 `server_name 8.148.8.55`，443 只监听内网地址 `172.25.5.232`，证书仅覆盖 IP 且于 2026-12-24 到期。仍待只读检查完整 TLS 指令、监听 socket 和本机域名 SNI 握手，以确定握手重置原因；此前没有改服务配置。

## 2026-12-21 域名阻断根因（已定位）

- 通过用户加入的专用公钥 SSH 只读检查服务器后确认：`http://lingxuapp.asia` 外部访问返回阿里云 ICP 未备案阻断页（403，`Server: Beaver`，`Non-compliance ICP Filing`）；HTTPS 带域名 SNI 时握手可达 Nginx 但外部连接常被 RST，服务器本机访问正常。根因是 `lingxuapp.asia` 未完成 ICP 备案，不是 Nginx 证书配置问题；备案完成前不要继续为域名签发证书或构建域名版 APK。
- 服务器 Nginx、证书、服务均未改动。`https://8.148.8.55/meeting` 严格 HTTPS 连续验证 200，IP 证书由 certbot shortlived 自动续期。
- 已提交 `7901611` 回退 `dc53d4e`：App 生产入口恢复为 `https://8.148.8.55/meeting`，9 项定向 JVM 测试通过；以 `-PpublicBaseUrl=https://8.148.8.55/meeting` 重建 Release（SHA-256 `962F479E0C3F7D708BBB7E6254C345C47290AD5B5EFDE4B94EAD54CE2217AF0E`，签名与既有版本一致）。
- 构建与验证期间 ADB 无设备，未执行真机覆盖安装。真机重连后执行 `adb -s e6e3af68 install -r` 安装新 APK 并核对哈希。后续若需域名入口，先完成阿里云 ICP 备案。详见 `HANDOFF_2026-12-20.md` §22。

## 2026-12-21 录音自动命名、课表新建课程与 0.4.19 发布

- 已实现：未命名录音按开始时间对照课表自动命名为 `yyyy-MM-dd HH:mm [课程名]`，无匹配仅日期时间；课表页“新建课程”弹窗；历史托管标题启动时批量回填并同步服务端（仅空/未命名/自动格式标题，不覆盖手动标题与 AI topic）；服务端新增 `PATCH /api/v1/recordings/{recording_id}/auto-title` 并部署到 `/opt/meeting-notes`（候选 `20261221-titles`，备份 `release-20261221-titles`）。
- 49:15 录音 `rec_ba2e1fcb78e248b1ada9d34844a12565` 的 summarize `uncertain` 状态已恢复，数据库确认转写/总结均 succeeded、`jobs.status=done`、`notes.summary_status=ready`。
- 新 Release **0.4.19 / code29 / arm64**，32,910,832 bytes，SHA-256 `565912fd3fbbb636291edc38e4ec4b07ae2c0bd35421d76fe875f5b53c2b8818`；已用服务端 `publish-apk` 发布，公网下载逐字节一致；旧 code28 备份在 `/var/backups/meeting-notes/apk-code28-before-autotitle-20261221`。
- 未完成：真机 `e6e3af68` 未连接、新 APK 未安装；模拟器 x86_64 且主机内存不足未完成 UI 走查。下一步真机 `adb -s e6e3af68 install -r` 后核对 code29，验证“新建课程”弹窗、历史 37 条 `未命名录音` 回填及服务端同步。详情见 `HANDOFF_2026-12-20.md` §26。

## 2026-12-21 高亮问 AI 修复与界面重做（0.4.20）

- 根因：旧问 AI 弹窗及流式状态挂在 LazyColumn 的 item 内，滑出视口即销毁；同时 AndroidView update 反复重装触摸监听并重置 Markdown，触摸只认按下时命中的高亮。已将弹窗提升到 `NoteDetailScreen` 根 Box（新 `NoteAiAskOverlay.kt`），正文渲染仅在内容变化时更新并放松边缘命中；`NoteKnowledgePanel` 移除旧弹窗，通过与浮层同步的草稿/历史 key 刷新。
- 新 UI：底部圆角悬浮卡、可展开原文引用、用户问题气泡、AI 流式回答、Markwon 正文渲染、独立代码块卡片与一键复制（整段回答/单代码块）、胶囊输入框、IME 发送、自动跟随滚动、中文错误提示与流式代码未闭合处理（解析器 `NoteAnswerMarkdown.kt` + 5 项单测）。Android JVM 全量 755 项 0 失败 0 错误 7 跳过。
- 新 Release **0.4.20 / code30 / arm64**，32,939,148 bytes，SHA-256 `8e3d18e3c4170a3b4fef67944629c83979e1ed1a63a0e14d28d4ac2a2845b0eb`，已发布且公网下载逐字节一致；旧 code29 备份 `/var/backups/meeting-notes/apk-code29-before-askui-20261221`。未部署服务端（无后端改动）。
- 未完成：真机未连接，未做实机安装和 UI/键盘/剪贴板走查；真机连接后安装 0.4.20 并核对 code30，验证正文高亮点按、下方卡片入口、流式输出不消失、代码块与一键复制。详情见 `HANDOFF_2026-12-20.md` §27。

## 2026-12-21 更新弹窗与问 AI 409 修复（0.4.21）

- 更新提示：移除 `AppRoot` 顶部横幅（“更新”只跳设置，设置页点击无反应），新增 `ui/AppUpdateDialog.kt` 在进入主页面（含设置）时自动弹出；弹出框内直接“立即更新”下载并显示进度，完成后变“安装更新”，权限/错误提示在框内，下载中禁关；控制器增加 `startDownload()`（应用级协程，不随页面取消）并在 `ON_RESUME` 重新检查更新；设置页下载按钮改用 `startDownload()`。
- 问 AI 409：旧草稿保存了上一次 `uncertain` 请求的 `requestId`，0.4.20 同问题复用导致服务端固定 409。修复为每次发送新 UUID，仅本次弹窗内的不确定网络错误（状态 0/502）才允许重试复用该 id；复用 id 遇 409 时清除标记并提示再点一次，下一次用新 id。已用服务端真实高亮/“举个例子”验证 `ResponsesNoteAi` 当前返回 197 字 Markdown 答案，网关可用。
- Release **0.4.21 / code31 / arm64**，32,946,420 bytes，SHA-256 `9b5ec886751868cbabee854cd0fa024d2bd24391040bb76b8a8fdedeaecb5909`，已发布；本机公网下载逐字节一致；旧 code30 备份 `/var/backups/meeting-notes/apk-code30-before-updatefix-20261221`；JVM 755 项 0 失败 0 错误 7 跳过；未改服务端。详情见 `HANDOFF_2026-12-20.md` §28。

## 2026-12-21 答疑保留、中文 Markdown、精炼高亮与课表导出（0.4.22）

- 高亮答疑：弹窗改为按高亮点展示多轮 `AskExchange` 线程，本地草稿立即显示最近一轮，随后读取服务器 `loadQuestionHistory`（最多 20 条有答案记录）补齐历史；发送成功后追加并刷新历史；关闭重开保留回答，可继续追问；离线保留草稿最近一轮。新增 `normalizeEmphasis` 修复中文标点相邻 `**` 不解析（`**解释：**有` 自动补空格，行内代码除外），Android JVM 全量 757 项 0 失败 0 错误 7 跳过。
- 高亮精炼：服务端提示改为最多 10 个短术语/关键短句（目标 4–48 字、上限 80 字符），`_ai_highlight_ranges` 校验 4..80、逐字唯一、拒绝重叠；新增 `?refresh=true` 原子替换 AI 高亮并保留手动高亮/用户删除项与历史；客户端知识点面板新增“重新识别”按钮。服务端候选 `20261221-hlift` 已激活（备份 `release-20261221-hlift`），公网健康 200；新增 2 项测试与 7 项相关测试通过（全文件另有 1 项 Windows safe-delete 环境失败，与改动无关）。
- 课表导出：`WeeklyTimetableExport.kt` Canvas/Bitmap 生成当周图片（5 列或周末有课 7 列，含周次/日期/今天/课程时间地点教师/页脚），`TimetableExportDialog.kt` 预览、系统分享（FileProvider cache）、保存到 `Pictures/Lingxu`（Android 10+ MediaStore）；标准周览 WeekControl 分享图标与剖象课表图标/菜单入口。
- Release **0.4.22 / code32 / arm64**，32,970,484 bytes，SHA-256 `9f51738f5b577d5a01eb2db790b1a0c86a3e7c1cb85d8b6f8d906e77d3854634`，已发布且公网下载一致；旧 code31 备份 `/var/backups/meeting-notes/apk-code31-before-qaexport-20261221`。未实机验证（adb 无设备），待真机 0.4.22 确认对话线程、加粗渲染、重新识别与课表分享/保存。详情见 §29。

## 2026-12-21 多学校教务网页导入（0.4.23，待真实学生测试）

- 新增学校选择弹窗与通用内嵌教务网页：保留原企微入口（湖北商贸学院），新增武汉城市学院（青果 KINGOSOFT）预设及任意青果学校 HTTPS 网址输入；学生自行在内嵌网页登录，应用不保存凭据，关闭后清 Cookie/WebStorage/缓存/历史。新增 `academic_kingosoft.js` 课表网格提取器与 `AcademicKingosoft.kt` 解析器，输出沿用标准 CSV 与原有预览/保存流程。
- 验证：Android JVM 全量 **771 项，770 通过、1 跳过、0 失败、0 错误**；Node+Chromium 合成提取 **9 项通过**；lint **0 errors / 12 warnings**（新文件无告警）；Release **0.4.23/code33/arm64**，33,011,763 bytes，SHA-256 `c5b1b4ac6ec81d68910dc5a943aaabf874b21368a07ebfb778469fa5b5c724f6` 已发布，公网 `latest` 与 `/health` 已核对，旧 code32 备份在 `/var/backups/meeting-notes/apk-code32-before-multischool-20261221`。
- 未验证：无 ADB 设备；未真机安装，未真实登录武汉城市学院，未读取真实学期课表。下一步由用户找学生用 0.4.23 实测“连接学校教务 → 武汉城市学院 → 自行登录 → 学期课表 → 读取当前课表”；若失败，收集脱敏课表 HTML/识别提示（不要密码/验证码/Cookie）补真实 DOM 适配。详情见 `HANDOFF_2026-12-20.md` §30。

## 2026-12-21 邀请码机制升级（0.4.24 / code34）

- 已把原有一次性管理员邀请码升级为“限额邀请码 + 邀请人归属 + 自助邀请”：管理员 CLI 可 `--uses 1..20` 多次、`--count 1..50` 批量、`--note` 备注、`list-invites` 查状态、`revoke-invite --id` 撤销；已配对账号可调用 `GET/POST /api/v1/accounts/invites` 与 `DELETE /api/v1/accounts/invites/{id}`，同时最多 3 个可用码、24 小时最多生成 5 个，单码 7 天有效；每次成功注册写 `account_invite_uses`（含邀请人归属），只存码哈希；旧邀请码和邮箱绑定/认领语义保持兼容。
- 安卓在标准与剖象“账号资料”都加了“邀请同学”入口和弹窗（生成、一次性展示、复制/分享、列表、二次确认撤销），创建结果脱敏；版本 0.4.24/code34 已构建并发布，APK SHA-256 `0fe0f8c1d4beba77b00ea06c988663e864247d7824507d310f796c1c4d472304`（33,026,971 bytes）；服务端候选 `20261221-invites2` 已激活（含原子批量签发修复），备份/回滚路径与验证数字见 `HANDOFF_2026-12-20.md` §31。
- 未完成：无 ADB 真机，未验收“邀请同学”界面交互、真实邀请码注册和撤销；全量服务端测试在 Windows 上有 18 项文件锁/符号链接类既有失败（与本轮无邀请码相关）；下一步先真机走“生成→同学注册→列表已用完→撤销”，并只记录脱敏状态，不记录邀请码/邮箱/密码/验证码。

## 2026-12-22 教务页面超时提示与截图降级（0.4.25）

- 武汉城市学院 `jw.wic.edu.cn` 在手机 WebView 与 ECS 直连均连接超时（119.36.87.8，80/443），非 App 策略问题；`AcademicWebPortalDialog` 区分 DNS/连接/超时提示（提示校园网或 VPN），错误下方新增“用浏览器打开”“改用截图导入”，后者经 `AcademicImportDialog.onUseScreenshot` 直接拉起截图选择器。
- Android JVM 774 项 0 失败 0 错误 7 跳过；Release **0.4.25 / code35 / arm64**，33,030,959 bytes，SHA-256 `d946e7289010a0fe7368e12be4970b93139b404936a207a7b22aaafd0b496f9d`，已发布且公网下载校验一致；旧 code34 备份 `/var/backups/meeting-notes/apk-code34-before-portal-help-20261222`；服务端未改（线上 `20261221-invites2` 已包含高亮刷新接口）。无 ADB 设备未实机验证。详情见 `HANDOFF_2026-12-20.md` §32。

## 2026-12-22 每日新闻简报（0.4.26 / code36）

- 新增“每日简报”：服务端 `server/news_feeds.py` 抓取 11 个公开 RSS 源（中国新闻网 6 个栏目、IT之家、钛媒体、量子位、Solidot、少数派），`server/daily_briefing.py` 每天北京时间 07:00（`MEETING_DAILY_BRIEFING_TIME`）用现有 `responses`/`gpt-6.1-sol` 生成 6 栏目简报（最多 18 条，ID/链接仅来自抓取结果），存入 `daily_briefings`/`daily_briefing_runs`；设备鉴权接口 `GET /api/v1/briefings/latest`、`/api/v1/briefings?limit=`、`/api/v1/briefings/{date}`；CLI `briefing-generate`/`briefing-list`。已真实生成 2026-12-22 简报（13 条、4 类来源、11/11 源成功）。
- 安卓：`data/DailyBriefing.kt`、`DailyBriefingStore`（归属隔离离线缓存）、`DailyBriefingWorker`/`DailyBriefingScheduler`（WorkManager 每日拉取并按日期去重通知）、通知渠道“每日简报”与点击直达 `briefing` 路由；个人主页（标准与剖象）新增“每日简报”入口，`DailyBriefingScreen` 支持历史日期、要点、栏目与原文外链；设置页新增开关与 30 分钟刻度推送时间（默认开、07:30）。
- 验证与发布：服务端新增 12 项 + 相关专项 61 项通过；安卓 JVM 782 项（781 通过、1 原有跳过、0 失败），lint 0 errors/12 warnings；Release 0.4.26/code36 33,069,627 bytes，SHA-256 `749011c16965eb9a117e9aa59b621fd598aff7ba848dfce10c96028bb688ed19` 已发布；服务端候选 `20261222-briefing` 已激活，备份/回滚见 `HANDOFF_2026-12-20.md` §33。
- 未完成：无 ADB 真机，未验收 0.4.26 界面、通知弹出与原文跳转；首次自动定时生成尚未实际发生（当天简报为手动生成，预计 2026-12-23 07:00 首次自动运行）。下一步真机确认“我的 → 每日简报”内容与设置页时间选择，并观察一次 07:00 后 dispatcher 自动生成与 07:30 通知；国产 ROM 若延迟，需引导用户放开后台限制。

## 2026-12-22 UI 重构补记（今日首页）

- 当前源码新增“今日”首页（`ui/TodayScreen.kt` 纸墨 + `ui/cutaway/CutawayTodayContent.kt` 剖象），每日简报与每日一读迁到首屏整卡可点；个人主页改为今日页右上角头像进入，不再占 Tab；标准 Tab 为 今日/笔记/录音/课表/待办。纸墨为默认，剖象为可选；设置页标签改为“纸墨（默认·温和清晰）/剖象（可选·个性强烈）”。
- 修改文件：`AppRoot.kt`、`TodayScreen.kt`（新）、`CutawayTodayContent.kt`（新）、`DailyBriefingScreen.kt`、`AccountProfileScreen.kt`、`SettingsScreen.kt`、`CutawayProfileScreen.kt`、`CutawayRecordContent.kt`、`CutawayIndexNotes.kt`、`CutawayIndexTodo.kt`、`CutawayPrimitives.kt`、`CutawaySemesterView.kt`、`Theme.kt`、`app/webui.py`。
- 验证：JVM **782 项 / 0 failures / 0 errors / 7 skipped**；lint **0 errors / 12 warnings / 12 information**；隔离预览包模拟器走查截图 `tmp/ui-redesign-*.png`（含纸墨/剖象首页、简报页、个人页、设置页、320dp 课表/笔记/首页）。预览包已卸载、模拟器已关闭、未触碰主包数据；未真机、未发版、未提交。
- 注意：用 `Z:/android` 运行 Gradle（`C:/Users/asus/.codex/build-links/...` 路径会触发测试 ClassNotFound 与 Kotlin 增量缓存根路径混用）。


## 2026-12-22 发版补记（0.4.27 / code37）

- UI 重构已提交为 `bce9df0` 并推送 `origin/codex/meeting-ai-cutaway-integration`；版本号升至 0.4.27/code37 后重新构建 Release 并发布到服务器（`publish-apk`），公网 `latest` 返回 code37、完整下载 SHA-256 一致，`/meeting/health` 200。
- 发布 APK：`tmp/meeting-0.4.27-code37-ui.apk`，33,104,319 bytes，SHA-256 `3372392fd35cab2b5cdad68cb2d9534de321ecaca61c4add6e8b59b9fdb7f665`；旧 code36 备份 `/var/backups/meeting-notes/apk-code36-before-ui-20261222`。
- 服务端程序未改，仅发 APK；真机安装与测试待用户反馈。
