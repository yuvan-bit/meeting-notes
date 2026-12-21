# 课表与本人档案同步：Android 接续说明

核对日期：2026-12-17。Android 独立同步基础、稳定 ID repository、课表双向投影与独立整学期发布传输已在本机实现；课表管理新增显式发布、远端列表、完整预览、确认采用及冲突入口。本人档案也已接入 canonical ID、profile-only 手动 outbox、完整历史预览合并和逐组冲突处理。**客户端与服务端实现只在本机源码，未部署、未安装到手机，也未迁移真实资料；真实双设备冲突尚未验收**。本轮核验详情见 [NEXT_SESSION.md](NEXT_SESSION.md) 顶部“2026-12-17 接续：本人档案手动同步”。逐对象协议见 [已确认课表与本人档案同步协议](personal-sync-protocol.md)，整学期协议见 [独立发布边界](personal-semester-publish.md)。不要把本机实现误写成双向同步上线。

## 本轮档案同步增补

- 设置页手动同步入口打开时不联网，只有明确点击读取/确认才操作网络。同步状态单独保存到本人档案 outbox。
- 拉取限定 `kind=profile`，要求服务端响应回显 `kind_scope=profile`。服务端代码支持 profile 过滤并把游标绑定过滤类型，空结果页可推进 checkpoint。未支持范围标记的旧服务器会被客户端拒绝，不会退回拉取其他个人对象。线上服务尚未升级。
- 完整历史 merge preview 先验证 32 KiB wire 限制，再保存本机和 outbox。旧式单版本对象读取兼容；服务器现有档案或唯一墓碑 ID 优先，歧义会明确停止。拒绝请求和冲突只能在重新读取全历史后人工确认，成功后禁止重复提交。
- Android 全量 640 项为 639 通过、1 条件跳过；Release 与 vital lint 通过。Python 全量 662 通过、1 跳过。没有真实账号、双设备、手机安装或线上服务器验收。

## 本机已实现的独立基础

- `PersonalSyncModels.kt` / `PersonalSyncTransport.kt`：白名单 DTO 和结构校验、结构化 409、捕获服务器/owner/设备凭据的专用传输，禁止重定向和自动重试；非 409 错误不读取/展示被拒绝原文。凭据仅内存。每次应用响应通过 `withCurrentSession` 与配对、解绑、改服务器共享锁，原子校验会话并提交。
- `PersonalSyncStore.kt` / `PersonalSync.kt`：一个完整原子状态保存 owner、shadow、草稿代次、不可变 pending、冲突双方、永久拒绝和固定水位分页。新草稿等待旧请求确认，旧回执不能覆盖新草稿/降 shadow/推进 checkpoint。409 保留待明确处理；400/403/422 写入拒绝状态，不无限重试；401 持久暂停；失效分页范围暂停基线，保留原 round。磁盘失败不替换内存状态，损坏/异主文件不回落空队列。
- `SemesterRepository.kt`：单个 `semester-state.json` envelope 包含 owner、generation、可空快照、legacy 已消费标记，以及稳定学期/逐行课程/课次 ID；显式迁移并读回成功后才返回身份，保留原 `semester.json`。清空留下持久空状态，不复活旧文件；确认保存/清空/采用远端核对 owner 与 expectedGeneration。旧扁平课次各有独立课程身份，不按同名并组；确认保存只对完全相同课次复用身份，采用远端完整保留其 ID。
- `SemesterLocalStore.kt`：AppContainer 单实例，在共享 SettingsStore 锁内核对已配对和 bound owner 后进入 repository 锁。课表页进入时显式迁移；保存沿用显示时 view 的 owner/generation，失败保留内容并禁写至重新读取。旧文件不再写入，缺文件首次确认保存可从 generation 0 创建。只有本机 UI 接入，没有网络调用。
- `SemesterSyncProjection.kt`：纯函数先校验整份快照，再给按父子顺序排列的结构候选；任何问题只返回字段/行号/错误码，不给部分可提交集合。明确钟点只用快照时区换算，DST 缺失/歧义拒绝猜测；原始无钟点课次保持仅节次。超限不截断，原值仍在本机快照。
- `SemesterPublicationModels.kt` / `SemesterPublicationTransport.kt`：独立 `semester-publications` 命名空间、整份确认请求和完整 manifest，保留结构化 409。共享捕获会话和提交锁；仅允许固定同源路由，禁止重定向，请求最多 2 MiB、响应最多 4 MiB。发布修订属于本学期，不能填入 personal-sync 的对象修订或 checkpoint。
- `SemesterSyncImport.kt` / `SemesterPublicationBridge.kt`：先验证整份发布及 manifest，再反向投影成只读候选。重复身份、缺父、孤立课程、一个课程包含多个课次、跨日、秒精度或 DST 歧义均报告不支持，不截断或拆分；无钟点仍只保留节次。预览不会保存、迁移或上传。

持久层依赖**同进程单个 Store / 共享 SettingsStore 实例**；没有跨进程写入协议。本机课表由 AppContainer 统一持有，整学期发布使用按需初始化的单个 SemesterPublicationStore，所有窗口共享该 Store 和 engine Mutex；今后 Worker 也须复用，不能临时为同一文件另建 Store。会话变化后须重新捕获 transport，不能拿绑定旧 token 的 engine 恢复。队列写入不确定时保留停用实例，须重启应用核对，不靠关闭窗口自动重建。当前 UI 只在明确操作后发网，不自动上传课表或修改本人规则。验证结果以 NEXT_SESSION 的当轮阶段记录为准。

## 已具备的服务端边界

`server/personal_sync.py`、`server/routers/personal_sync.py` 已提供 `semester/course/lesson/profile/source_profile`，由设备 Bearer 鉴权得出的账号决定所有者；具有单对象 CAS、持久幂等回执、结构化 409、墓碑、显式恢复和固定水位分页。`semester.periods` 可保留最多 30 节学校作息，旧 payload 可继续读写。作息只是解释信息，不补 UTC，也不自动重算课次。

逐对象路径仍没有跨对象事务；中断后可能只有部分课表，不能把它覆盖本机完整课表。新增 `/api/v1/personal-semesters` 在**另一命名空间**一次发布完整图，提供不可变修订、完整 manifest、按学期 CAS、持久幂等回执及固定发布序列边界的标题分页。它不创建、更新或删除 `personal_objects`，响应明确 `personal_sync_linked=false`；发布中的 course ID 不能直接被现有 `profile.course_ids` 引用。两个路径之间尚无关联/迁移协议，禁止静默双写或合并。

原始请求在 JSON 解析前限 2 MiB，规范化结构再次限 2 MiB；最多各 5,000 个课程与课次。此边界只针对新结构接口，不改变录音、磁盘容量、保留或备份政策。校验及大 JSON 准备发生于写锁前，完整发布和成功/409回执在短事务中一起提交。服务端沿用 ConfirmedData 的首尾空白和 UTC 格式规范化，不能把往返说成原始字节无损。

## 传输、存储与账号隔离

现有 `android/app/src/main/java/com/meetingnotes/app/data/ApiClient.kt` 的通用 `executeRaw` 在非 2xx 时只抛消息/状态，`data/TodoSync.kt` 的 409 分支会完成并清除待同步操作。新个人同步通过 `ApiClient.personalSyncTransport()` 独立路径处理，未复用或改变它们。

逐对象个人同步保留以下职责划分；其 Worker、档案网络入口与冲突预览仍待接入。课表 UI 使用独立整学期发布控制器，不把部分个人对象集合当作完整课表：

| 文件 | 最小职责 |
| --- | --- |
| `data/PersonalSyncModels.kt` | 请求、对象、分页、冲突 DTO；缺省作息兼容；可识别的校验错误 |
| `data/PersonalSyncStore.kt` | owner 隔离的持久 shadow、对象修订/墓碑、本机编辑 generation、不可变 outbox、双方冲突快照、分页水位和迁移标记 |
| `data/PersonalSync.kt` | 独立同步引擎；原子落盘、幂等重试、CAS 冲突保留、分页应用与响应归属检查 |
| `sync/PersonalSyncWorker.kt` | 可恢复调度、重试和暂停；不得因后台重试自动确认资料 |
| `data/ApiClient.kt` | 专用接口及结构化 409，不仅返回异常消息 |
| `MeetingApp.kt`、`MainActivity.kt`、配对成功路径 | 在持久状态与 owner 检查完备后接调度入口 |

`data/SettingsStore.kt` 已有 `localDataOwnerScope/deviceUserId/isPaired`，`data/LocalDataScope.kt` 使用 `[normalize(serverUrl), userId]` 的 JSON 表示 owner。解绑保留原 owner，并拒绝其他账号直接接管本机资料；新存储和队列必须遵守同一边界，不能解绑后让新账号上传旧资料。每轮请求捕获 owner 与服务器，响应落盘前再核对，避免切换后应用到另一个账号。

逐对象个人同步的本机编辑和对应 outbox 必须原子持久化；重试使用同一 `operation_id` 和相同内容，解决冲突创建新操作。旧回执不能覆盖更新的本机编辑；401 暂停，409 保留本机和远端双方内容。页内按修订顺序应用，只有完整应用最后页后才推进 checkpoint；失败不跳过页面。墓碑要持久保留，普通 upsert 不得复活对象；恢复须用户明确确认、最新墓碑修订和 `restore`。删除父项前处理子项和档案引用，不做隐含级联删除。独立整学期发布只暂存已经确认保存的 view，是另一份明确确认请求，不承诺本机编辑/outbox 跨文件事务。

## 课表稳定 ID 与保存迁移

`course/Semester.kt` 的 `Lesson` 目前只有课程内容、日期、钟点和可选节次，没有稳定 ID；`Semester` 也没有学期 ID、标题和持久时区。这些元信息保存在 repository envelope，现有业务 JSON 版本 1/2 保持兼容，限制 5,000 课次和 2 MiB，未知钟点使用空字符串。`course/SemesterScreen.kt` 已移除私有 `SemesterFiles`，统一使用 `SemesterLocalStore`；原 `filesDir/semester.json` 仅在首次进入时作为显式迁移输入保留。导入预览和确认保存仍分开，确认前不替换课表。旧版本真实导入保存重开的验收继续有效，新本机存储接入尚未安装或真机验收。

稳定 ID 不得按课程名称、列表位置或本次导入序号生成；同名不证明同一课程。新导入可以在源记录展开教学周前生成课程 UUID，并为各课次分配独立 UUID，一次保存后持续复用。旧扁平 rows 无法证明课程归组，迁移应保守保留独立身份或等待显式关联，不自动合并同名课。不得在模型默认值或每次反序列化时重新生成 ID。

迁移须一次持久化、可恢复并保留旧数据。repository 已把身份、业务、owner 与代次统一在一个 envelope，本机 UI 源码已切换至这一唯一权威，不双写 legacy。现有业务 JSON 对未知字段严格，不能直接塞入同步字段并假设旧读取器可兼容。“清空本机课表”只提交本机空状态，不得未经明确选择变成远端删除全部课次。新版 envelope 拒绝之前未发布的裸快照格式，不能自动推断其 owner；此类文件未安装到手机。

## 时间和字符范围的投影

`Lesson.resolvedFor(periods)` 仅在原始起止钟点都空时解析学校作息，课程明确钟点优先。仅有节次时同步 `period_start/end`，UTC 端点保持空；不能填 00:00，也不能取设备默认时区。已知钟点须使用明确学校 IANA 时区转换 UTC；当前课表界面使用 Asia/Shanghai，但学期模型尚无持久时区，迁移需要显式保存。作息变更若要重算课次，须另行确认和提交，不能在拉取或渲染时隐式改远端时间。

服务端允许最长 24 小时且可跨本地日的课次，现有 Android 要求同日 `start < end`；远端投影须明确报告不支持的数据，保留现有课表，不能转换失败后仍覆盖已保存快照。字符限制也不一致：Android 的标题、教师和地点上限为 512，服务端课程标题 200、教师 100、课次地点 200；须保留本机完整值并提示超限，不能静默截断上传。

## 本机档案与来源映射

`personal/PersonalActions.kt` 目前在 SharedPreferences `personal_rules` 中按 `app/title` 的 hash 保存 `names/groups/direct/everyone`；`PersonalRules.Identity` 也只有这四项，没有全局档案、角色、班级、课程 ID 或有效期。`ui/IdentityEditor.kt` 仅接收 `(app, title)`；`ui/CaptureSettingsScreen.kt` 的调用没有传 `ChatSourceItem.id`。

`data/chat/ChatSourceStore.kt` 同时存在服务器稳定来源 ID 和 `local_...` 临时 ID，并会按 app/title 匹配本机与远端来源；采集和上传路径也主要携带 app/title。这种匹配不能证明个人档案来源相同。来源覆盖必须由用户明确关联已有稳定 `source_id`，本机临时来源不可直接引用。

设置里的本人档案现已提供“明确关联并编辑服务器来源”本机入口：用户主动读取服务器现有来源列表，手工选一个稳定 ID 后编辑三态覆盖；提交前预览整份全局及来源历史，并用 `PersonalProfileStore` 的 owner/generation CAS 保存。纯函数拒绝无当前全局版本、来源历史重叠、未来有效期重叠和相互矛盾的 direct/everyone。该 UI 不自动关联、不改变通知白名单、不上传资料；责任判断目前仍收不到已证明的稳定来源 ID，因此这些覆盖尚未产生规则效果。

不得把各来源旧 names/groups 自动合并成全局集合，也不能按关键词把旧“组别或角色”字段猜为 roles。须保留 `null=继承`、`[]=明确清空`，且 direct/everyone 不能同时为 true。同步不能扩大通知白名单，也不能默认开启私聊或全员接收。档案有效期应按消息发生时间选择；责任规则已有时间投影，但真实来源仍为空，不能应用来源覆盖。

## 下一轮可独立完成的切片与上线缺口

1. 整学期发布、不可变单槽请求、进度和冲突界面均已有源码入口；下一步须隔离部署及真实双设备冲突验收。逐对象个人同步若另行使用，仍须本机批量入队（避免数千课次逐个全量写盘）及依赖阻塞；不能将其部分集合当完整发布。
2. 本机保存/清空已接入 repository，学期信息新增名称与 IANA 时区编辑，二次确认后保留全部课程内容和稳定身份，仅保存元信息并递增代次。repository 和 localStore 的合成测试不能代替新界面的预览取消/确认保存/重开验收。默认迁移时区 Asia/Shanghai 沿用当前学校界面，发布前展示并要求核对，不能视为用户已校准；编辑时区也不修正历史录音或修改既有待发请求。调用方统一 settings→repository 锁顺序；网络期间不持锁，响应提交使用原捕获会话。
3. 显式上传确认、分页列表、指定不可变版本的完整预览及确认采用已接入。Worker 未启用；远端部分学期不得覆盖本机完整快照。课表/会话变化及本机采用结果不确定时上报父课表页并禁写，须重新进入核对；队列写入不确定须重启应用。
4. 档案 canonical `profile_id`、profile-only 手动 outbox 和完整历史冲突预览已有本机实现；服务端过滤未部署，双设备往返与本机真实数据迁移未验收。来源覆盖本机入口已接，后续把可证明的稳定来源 ID 接入消息链路，再同步完整归课关联；保留用户修改与现有通知白名单。

有真实双设备冲突验收前，不得声称 P4 双向同步已上线。跨日课次支持、字段超限的逐项指引、录音与课次自动关联、手工归类锁定尚未实现。采用远端预览时由原 captured transport 的 `withCurrentSession` 包住 repository 提交，并核对 owner、本机 generation、内容及私有 controller 标记。采用不清发布队列，不关联档案 course ID。现服务器未部署新端点，列表/指定版本 GET 的 404 显示不可用并保留本机；发布前 latest 404 仅允许尝试新学期 base 0，若 POST 也 404 则持久拒绝，不能解释为空课表或自动回退逐对象写入。本文没有要求用户重新验收已通过的课表保存重开，也没有新增账号绑定选择或扩大通知采集范围。
