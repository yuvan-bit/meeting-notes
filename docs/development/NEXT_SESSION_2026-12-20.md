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
- 当前 ADB 只有 `emulator-5554`，真机 `e6e3af68` 未连接，最新整合 APK 尚未安装到真机。真机恢复连接后先核验设备和签名，再以 `adb install -r` 安装、保留 app data，并拉回 APK 核对哈希。不要清数据或卸载。
