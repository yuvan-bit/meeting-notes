# 2026-12-18 账号、个人主页、每日卡与 Android 档案实施记录

本记录只记录本次源码、合成测试和本机验证。线上迁移、真实设备交互、公网首装和双设备体验未因此成为已验收结果。完整方案依据是用户提供的日期版交接；既有未提交代码予以保留。

## 已实现的源码

- 复用账号与设备 token 协议，Android 注册补昵称；服务端注册/编辑复用 `account_profile.py` 的 32 Unicode 码点、NFKC、控制符/方向覆盖符和基础违规词校验。默认词表是工程基线，支持 `MEETING_NICKNAME_BLOCKED_TERMS` 逗号追加，不宣称完整内容审核。旧客户端缺少昵称仍可用经同一验证的邮箱前缀，当前客户端始终明确填写。
- 个人主页成为主入口和“我的”标签，展示稳定服务端 UID、昵称、学校与可选年级，并提供本人档案、我的档案、每日卡和设置子模块。主页可离线读取按 owner 缓存的资料。成功同步时记录昵称生效历史，首次观察不倒推历史通知。
- 支持系统图片选择、本地预览、头像上传/替换/移除与缩略图缓存。与笔记照片共用私有 `controlled_images`：JPEG/PNG/WebP、8 MiB/20MP、真正解码并规范化、同 owner 鉴权下载。图片失败不更改旧引用，资料字段编辑不能伪造 `avatar_asset_id`。笔记代理补充 24 小时宽限后的孤立回收：写锁内重查头像/照片引用；仍被引用不删；只清理固定文件名并保留删除记录，崩溃落盘未建行的孤立文件也可恢复回收。生产实际清理尚待主线部署验证。
- `SettingsStore.authenticationState` 供根导航观察。首装无凭据只能登录；成功登录设备允许离线使用。已确认 401 调用 `invalidateAuthentication(expectedToken)` 锁入口，保留 owner、缓存和 outbox；迟到旧 token 不锁新连接。移除了旧“断开连接”按钮中的待办/缓存/采集数据删除。新 token 必须成功加密并持久化后才能激活，不再在 Keystore 失败时明文落盘；旧明文 token 仅成功加密迁移后使用。
- 构建支持 `-PpublicBaseUrl=https://实际入口/普通前缀` 或 `MEETING_PUBLIC_BASE_URL`，严格校验 HTTPS、合法端口和 `[A-Za-z0-9_-]+` 路径段，拒绝凭据、query/fragment、编码字符和相对路径；运行时同样校验。普通界面隐藏服务器地址和 Tailscale 手填指引；debug 的地址/采集节点选项位于开发连接选项。默认 PUBLIC_BASE_URL 仍为空，无入口的安装包显示未配置并禁用登录，尚不等于已验证公网自动连接。已配对旧设备保留原 owner/server，不静默换服务器。Android 源码候选版升为 0.4.16 / 26，最终显式公网构建由主线执行。
- 每日卡内置 14 条有作者、篇目、释义的公版经典，按本地日期离线选择，30 秒检查日切，支持折叠。当前为循环内容池，14 天后重复。
- Android 档案列表、详情、新建、编辑、删除和录音/笔记/待办引用添加/移出接入 owner/CAS 组织接口。离线显示 owner 分区缓存；联网失败保留当前界面输入，409 不覆盖草稿。删除档案/移出引用均不删除原资料。资料选择器显示每类最近 200 项（服务端当前限制）。笔记/待办打开原详情，录音按对应 ID 打开处理详情，支持跨设备读取。
- 录音卡增加本机课程归类、云端分类入口。云端显示归类原因、内容依据、关联课次、人工锁；可人工选择会议/课程/未分类，以及明确解除云端锁。云端结果绝不覆盖本地关联 Store。
- 上传完成前 `LocalClassificationBridge` 先发布既有本地人工锁；仅匹配稳定 semester/lesson ID，不按标题冒认。课次未发布或两端人工锁不同会阻塞 `complete`，保留音频并提示发布课表/明确解锁/核对冲突。创建远端录音后保存 server ID，阻塞时仍可打开云端归类。无本地锁不阻旧上传流程；旧服务分类接口仅在有本地锁时成为依赖。桥接合成测试覆盖稳定 ID、同名不同 ID、两端锁冲突和锁定未分类。
- 根导航已调用新录音时钟 refresh；RecordingService 的首录/继续认证门由主线集成，已消除并行修改产生的重复门。
- 401 统一使用被拒绝请求的 captured token 调用认证撤销；PersonalSync 和显式 ServerClock transport 在确认会话仍相同时回调，旧请求不能锁新凭据。错误正文不会作为同步/授时诊断信息显示。
- 公网代理采用独立 `/meeting/` 前缀以保护同机其他站点。客户端专项审查覆盖账号、头像、档案、录音、上传、笔记、更新下载、个人同步、完整学期发布与两种授时路径；未发现丢此前缀的根路径 resolve。API 返回的 `/api/v1/app/apk?...` 由 `baseUrl + path` 拼接，保留部署前缀。

## 已运行验证

- 基线：`pytest server/tests/test_accounts.py server/tests/test_auth_validation.py -q --tb=short`，16 通过。
- 修改后：同上加 `server/tests/test_account_profile_extended.py`，27 通过（14.49s）。验证注册/修改 Unicode 昵称边界、过滤词和扩展配置、学校与年级留空、双设备 UID 一致、真实合成图上传/解码/同账号下载、跨账号和匿名拒绝、坏图保留旧头像、头像 ID 伪造无效、过期邀请。
- 初次修改后迁移测试曾因共享 schema 已从 4 升至 5 失败，随后更新该实际迁移预期并补 school/avatar_asset_id 存在断言；未削弱原有旧数据保留与外键检查。
- Python 扩展身份/租户回归：`pytest server/tests/test_accounts.py server/tests/test_auth.py server/tests/test_auth_validation.py server/tests/test_account_profile_extended.py server/tests/test_tenant_resources.py server/tests/test_agent_isolation.py -q --tb=short`，40 通过（19.54s）。Android Gradle 测试与 release 由主代理统一执行，最终状态以总执行记录为准，避免多个 Gradle 进程争用。
- 新 JVM 测试包括认证撤销持久化、迟到 401、加密存储失败不落明文、Unicode 昵称、每日卡离线/时区/DST、档案 DTO、人工锁同步策略，已纳入主线最终 JVM 运行。
- 图片孤立回收专项：`./.venv/Scripts/python.exe -m pytest server/tests/test_note_enhancements.py::test_image_housekeeping_preserves_active_note_and_avatar_references -q --tb=short`，1 通过（0.89s），覆盖保留活动头像/照片、清理解除引用文件、崩溃孤立目录。系统默认 Python 无 pytest，改用项目虚拟环境后通过，无需安装新依赖。
- 新增 JVM 回归覆盖 HTTPS 普通前缀/危险 URL 拒绝、个人同步与完整学期发布保留 `/meeting`、显式授时保留前缀、授时 401 只锁当前捕获会话。主线 `tmp/final-jvm-2026-12-18.log` 实际 BUILD SUCCESSFUL（1m32s）；复核该次 XML 共 66 类、685 项、0 失败/错误、1 条件跳过，以上三类 transport/URL 测试均生成于本次运行。合成 JVM 不等于公网或真机通过。
- 只读复核主线随后运行的 `tmp/final-python-2026-12-18.log`：814 通过、9 失败、1 跳过（154.81s）。失败为云端归类旧契约 1 项及摘要处理 8 项，未见账号测试失败；已向主代理报告，不能将本次整体回归称为通过。静态排查发现转写发布后归类更新 `notes.updated_at` 与摘要 `base_note_updated_at` 可能产生 CAS 冲突，属于待主线修复/复测的定位结论。
- 只读复核主线 `tmp/final-release-2026-12-18.log`：`assembleRelease` 已执行，后续 `lintRelease` 失败（3m22s），2 个 error 均为课表两个 `produceState` 检查，6 个 warning。本模块无 lint error；认证撤销使用同步 `commit()` 的 warning 有明确持久化目的，未改为异步写。Release 整体未验证通过。
- 集成后补充头像读取边界：缓存文件读取失败按缺少缓存处理，继续尝试服务端；头像请求复用完整 captured session（server/owner/token/device），请求前、响应前和完整读取后均核验，401 仅在同一会话锁内撤销认证且不读错误正文。新增 `AccountProfileTransportTest` 4 项，包含读取途中换 token、同 token 更换 device、当前/迟到 401 和 `/meeting` 前缀。此批修改仅通过空白检查，尚未由主线统一 JVM/Release 复测，不计入上面 685 项的已验证结果；未启动并发 Gradle。
- 接续静态复核发现档案/归类 transport 仍以 token + owner 判断会话，遗漏同 token 更换 device，并会读取 401 错误正文。`OrganizationTransport` 已统一使用完整 captured session，在请求前、响应前、正文读取后验证；401 仅在同一会话锁内撤销并直接返回固定文案。新增 `OrganizationTransportTest` 5 项，覆盖 `/meeting`、CAS 修订/稳定课次 ID、401 不读正文、迟到 401 和成功/409 读取途中换会话。此批亦仅完成空白检查，等待主线统一编译/JVM/Release，不计入 685 项。没有触及共享 ApiClient/Gradle 构建。
- 只读复核主线 `tmp/cas-fix-2026-12-18.log` 为 228 通过（23.18s）；这是主线针对摘要/CAS 的专项复测，不能替代修复后的全套 Python 结果。
- 已按主代理 `account-home-next-task.md` 明文分派修复两个课表时钟的 `ProduceStateDoesNotAssignValue`：`SemesterScreen.kt` 的日历日期、`SemesterTimetable.kt` 的当前时间改为按时区 `remember` 的状态，由同 key 的 `LaunchedEffect` 每分钟刷新；循环用 `isActive`，离开组合/时区变化时遵循协程取消。未添加 lint suppression，也未修改刷新频率或课表显示规则。两个文件空白检查通过，静态确认不再包含 `produceState`；按分工未运行 Gradle，实际编译与 lint 仍待主线复测，不把旧 Release 失败改记为通过。

## 待集中审核与真实验收

- 32 码点昵称规则、基础过滤词与可扩展配置属于开发默认，需审核误报/漏报；不得宣称用户指定字数或审核完备。
- 个人主页布局、资料/头像文案、经典池和解释、设置层级需真机审阅。相机入口未新增，系统本地图片选择已满足当前要求。
- 生产 PUBLIC_BASE_URL、TLS、公网防火墙与迁移由主线处理。默认空配置是明确未完备的部署条件，不能发布成普通用户首装可自动连接。
- Keystore 损坏、存储写失败、应用重启离线、系统图片选择、真实截图大图/坏图、通知权限、重连补同步和双设备冲突需真机验收。
- 头像/照片孤立回收已用合成资产专项验证；生产 housekeeping 实际启用和磁盘空间变化仍待主线部署验证，不改变原音频/聊天清理政策。
- 档案原资料选择最近 200 项的限制可后续扩展分页；当前可从列表搜索这些项目。档案缓存仅作阅读副本，不是离线修改 outbox。
- 本地归类锁阻塞上传完成的策略需审核：优先保护用户手工更正，允许用户发布原课表或明确解除锁后继续，绝不静默舍弃锁。自动归类质量、时钟授时、已上传旧录音回填由主线验收；不能凭 UI 存在宣称完整归档已通过。

## 主线最终集成结果（2026-12-18）

以上分轮结果和“等待主线”描述保留为历史；最终结果以 [主执行记录](EXECUTION_2026-12-18.md) 和 [日期版交接](NEXT_SESSION_2026-12-18.md) 为准。最新模块修改已纳入最终Python全套874通过/3平台跳过，Android JVM708通过/1条件跳过，Release与完整lint通过，隔离模拟器回放通过。未隐藏早期失败或将专项数字相加。

最终服务器候选 `20261218-final` 已上线，Release 0.4.16/code26已发布且本机公网完整下载SHA/大小一致。默认HTTPS入口已编入；最终公网合成已覆盖邀请码、稳定owner/双设备、学校年级留空、头像上传/移除/坏图保留/越权拒绝、设备及session撤销。API与dispatcher服务重启后40表指纹一致，220文件/40表备份恢复校验通过；图片清理入口已随最终源码部署。

真机首装、离线重启、图片选择、权限、实际双设备体验和主页审核仍待完成；不以接口或模拟器通过代替。昵称规则、经典卡、档案200项/只读缓存与本地人工锁策略仍按上节保留审核/限制。
