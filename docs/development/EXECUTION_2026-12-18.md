# 2026-12-18 持续开发执行记录

当前接续先读[详细交接](HANDOFF_2026-12-18.md)和[日期版入口](NEXT_SESSION_2026-12-18.md)。本文按时间保留历史失败及阶段性“进行中”，不代表后续最终状态；当前Android为0.4.18/code28。

## 范围与保护

用户本次要求执行桌面 `NEXT_SESSION_2026-12-18.md` 的完整 P0–P6 方案，授权项目内修改、构建、测试、调试与必要工具安装；强制人工授权仍保留。文档中的历史试验、建议与已验证结果分别看待，不能当作本次实测。

起始分支 main，比 origin/main 领先 17 个提交；大量既有修改/未跟踪源码保留。旧 `docs/development/NEXT_SESSION.md` 起始已删除，维持原状态。本记录和日期版方案是本次恢复入口。禁止 reset/clean/批量覆盖。记录不含凭据、真实录音标题/逐字稿或私人通知。

## 按依赖执行的清单

| 阶段 | 内容和验收 | 状态/责任 |
| --- | --- | --- |
| P0 | 基线/已有成果清单；豆包长音频和无人值守验证边界；工具可用性 | 基线完成；网页长音频和无人值守受登录/外部服务阻塞 |
| P1 | 邀请/昵称统一校验，稳定UID，学校年级，上传头像；首装认证与离线使用；个人主页 | 源码、合成回归完成；真机体验待验收 |
| P2 | 自动HTTPS连接，实时只读环境检查，迁移/备份恢复和部署回滚说明 | responseslocal2已上线；最新361文件/40表一致备份及终检再校验通过；真机保留数据覆盖安装启动通过，首装/网络切换待验 |
| P3 | 服务端持久处理，长稿/时戳/重试与版本保护，显式服务配置契约 | 本地SenseVoice+Responses；短合成完整链路及长142秒成功轮通过，另有合成长总结uncertain失败轮；最新约99分钟真实录音全覆盖/转写/总结产物与公网读取通过，质量及网关稳定性待验 |
| P4 | 内容+实际时间归档，人工锁/同步，自建档案引用 | 实现与全套回归完成；真实音频归类质量、真机同步待验 |
| P5 | 本人/所有人通知，图片OCR入口，录音作业24h/期限醒目及取消同步 | 实现及模拟器回放通过；两平台真机原图/后台/权限待验；最近真实录音因profile=0跳过提取，旧录音任务回填入口缺失 |
| P6 | 自动高亮/人工增删，绑定高亮答疑，受控照片，每日卡 | 最近真实长录音8AI+1手动高亮、991字符/3逐字引用答疑通过；手机服务端历史回看缺失，真机照片/质量待验 |
| 集成 | 共享模型/迁移/API/DI/Manifest整合，Python全套、Android全套/Release/lint、可行设备验证 | Python全套1103/8早于末次门禁修复，后续206/44专项通过；Linux110、Windows105/5；当前0.4.18 JVM724/1、Release/完整lint通过，真机十次连接正常 |
| 交付 | 已验证/未验证/临时/受阻/待审核分别列出，更新日期版交接 | 已更新交接与发布恢复记录；生产只读审计/本机制品比对通过；真实体验/质量/容量与用户审核仍保留 |

## 分工与共享接口

- 主代理负责 server/db.py、schemas.py、main.py、Android ApiClient.kt、Models.kt、MeetingApp.kt 的共享整合，以及 P2/P3/P4。AppRoot.kt 归 account_home，其他入口由其接线。
- 账号主页、通知提醒、笔记增强按文件划分；各代理在对应 execution-*-2026-12-18.md 记录细节。Gradle由主代理统一执行，避免共享构建目录争用。
- 模块先采用兼容的独立 DTO/transport/增量表；不混用 personal-sync 和完整学期发布修订，不重新生成用户ID，不弱化 owner/会话锁/CAS。

## 早期验证（历史轮次，以下末次结果为准）

- 已读取 AGENTS.md、日期版完整方案和 git status。起始缺失旧交接文件，与方案记载一致。
- Python 初始全套：663 通过、1 跳过、2 失败；两处为 Windows 发布目录临时拒绝访问，已限定原生共享/访问错误加入有限重试。摘要修订专项单跑 8 通过。最终全套待重跑。
- 长稿/轨迹/provider/processing 回归 80 通过；补 CRLF 原字节保真、归并失败持久化和损坏日志保护后长稿专项 7 通过。未调用外部服务。
- Android 经 ASCII junction 构建入口成功编译并运行 JVM：666 项、665 通过、1 条件跳过、0 失败/错误，61 类。中文路径下原先为 Java 工作进程参数文件编码错误导致所有类找不到，未削弱测试。后续新增修复仍需最终重跑。

## 初次环境检查与重要决定（保留历史）

- 用户已在内置浏览器登录阿里云；实读本实例安全组已有 TCP 80/443，无需新增云端暴露。SSH 可用，无需继续等待用户。
- 当前 Ubuntu 22.04、2 vCPU、约 1.70 GiB RAM、磁盘余量约 25 GiB。API 服务活动、dispatcher 尚未安装。生产 DB 为 user_version 2，quick_check=ok；迁移必须先验证真实隔离副本。
- 公网 443 的有效 IP 证书可完成 TLS1.3 握手，但根路径属于同机其他静态站且开启 Basic Auth。不能覆盖其 root/auth 配置。拟为本应用添加独立 `/meeting/` 代理前缀，APK 使用可维护的显式 HTTPS base URL。
- 证书到期时间为 2026-12-24 02:33:49 GMT；实际续期由 `snap.certbot.renew.timer` 活动任务负责（不是 certbot.timer），需 dry-run 检查。主机 UFW 的 Nginx Full 规则已覆盖 80/443。
- 豆包本次页面未登录，录音入口提示下载桌面版；未上传音频，长录音和服务器无人值守仍未验证，不据此宣称网页不支持。API 密钥未提供，各外部 provider 默认关闭。
- 服务端新增长稿持久分块、AssemblyAI 时戳工件、授时签名与内容课表归档、自建档案；账号/通知OCR/高亮照片答疑由分工代理实现。各模块结果参见 execution-*-2026-12-18.md，最终集成和验收仍进行中。

## 初次待审核 / 阻塞（保留历史）

- 待审核：界面、昵称词表默认、每日卡内容、归档保守阈值及范围内技术选择，完成可运行版本后集中说明。
- 待验证：生产域名/TLS/服务器访问、外部网页登录与长样音、无API密钥下真实处理、真机权限和双设备冲突。未验证不能声称上线。

## 接续

先读本记录、日期版方案与 git status；查看各模块记录和下面后续追加的验证结果，再继续清单中未完成项。

## 早期接续检查点（2026-12-18，已被后续修复/验证取代）

- 已修摘要 CAS：用正文目录 + manual_revision 检查基准，保留旧阶段严格时间回退；自动归类时间变化不再误拒摘要。相关处理/provider/摘要/转写/metadata 专项 228 通过（tmp/cas-fix-2026-12-18.log）。
- 上轮 Python 全套 814 通过、9 失败、1 跳过；其中 8 项由 CAS 修复覆盖，另 1 项显式 meeting 类型被弱内容误覆盖待修。不能把此前失败写为全套通过。
- 课表两处 produceState lint 报错对应代码已改 remember + LaunchedEffect，待最终 Gradle。上轮 JVM 685 项 0 失败/错误、1 跳过；后续头像/会话/照片/存储修改需重新验证。
- 新部署工具 deploy/release-server.py 已实现一致停写备份、逐文件 SHA 与数据库全表行恢复校验、候选切换、失败回退和保留新数据的恢复。Windows 合成 3 通过、1 因 Linux symlink 权限跳过；将于 Linux 隔离实测第 4 项。尚未运行生产备份/切换。
- 服务器 SSH 实测 API 活动、磁盘余 25GiB，候选独立 venv 已准备；根站 Basic Auth 必须保留。最终地址为 https://8.148.8.55/meeting，TLS 续期 dry-run 和现有 reload hook 已验证。
- 剩余代码：显式类型/课表发布 durable 重算、日期型醒目期限跨时区一致；其后 Python 全套、JVM/Release/lint、隔离模拟器回放、Linux 迁移/故障回退、生产备份部署、公网检查及 APK 发布。
- 外部 provider 无密钥，默认关闭；豆包长录音及服务器无人值守未获验证。真机原图通知/权限及真实双设备验收尚未完成。保留已确认学校导入验收。

## 无外部密钥阶段集成检查点（历史，2026-12-18）

- 最终 Python：`./.venv/Scripts/python.exe -m pytest server/tests tests -q --tb=short`，**874 passed / 3 skipped，175.14s**，`tmp/final-python-2026-12-18.log`。包含归类代理末次修改；此前863通过为旧轮次。三项跳过有平台条件，未通过删除断言或放宽契约消除失败。
- 最终 Android：JVM **709项，708通过、1条件跳过，0失败/错误，70类**；Release与完整`lintRelease`均BUILD SUCCESSFUL，`tmp/integrated-android-2026-12-18.log`。lint为6 Warning/6 Information/0 Error，保留同步认证落盘等有目的实现，没有为零警告削弱行为。
- 教务DOM 30 fixtures通过；保留用户已验收真实学校导入事实。
- 独立模拟器包`com.meetingnotes.app.replay`回放通过：notification extras、migration、500 events、replay、offline correction。首跑测试runner在Application就绪前访问容器，补`waitForIdleSync()`后通过；没有改产品代码来迎合回放。日志`tmp/replay-device-2026-12-18.log`，未清理原App数据。
- Release **0.4.16 / code26 / arm64**，32633684 bytes，APK签名验证通过，SHA256 `de4d1fd6e0e3e990dd423155879a00a8b5332c43b1d4d44c55a8d2ffe4d8017c`。证书SHA256 `2665753b688608fd885b4aee2b9175e61a564bdad49b8004f72dd183a1487f49`。公网base URL已显式编入；尚未代表真机安装。
- 公网HTTPS合成smoke通过：健康/匿名及坏token、无效/过期/已用邀请、稳定owner与双设备、私有头像和失败保留、待办来源时区与越权写删、笔记导入/高亮/照片/AI关闭、授时/上传完成/持久待处理、设备及session撤销。只用随机example.test合成账号和内容，成功清理2个owner。脚本早期邀请码长度、坏图状态码及清理事务问题已修，失败轮次遗留合成数据已定向清理并验证数据库完整性/外键。
- 最新服务器包65文件逐字节比对本地源码一致，SHA256 `42522468855f0269a25942298be4bfe6527ec58e8ba5bf3c74f991a12985471f`。第一版已上线后发现归类模块又有末次变更，因此使用全新`20261218-final`候选及venv，不覆盖活动目录。
- 最终候选真实隔离副本迁移5→5，40表既有行指纹保持、迁移幂等、备份不变、恢复完整性通过；此前第一版已实际验证生产副本2→5、15表行保持。最终pip check/compileall通过。默认阿里内网镜像超时，停止该候选安装进程后改用可访问官方PyPI安装固定版本，未改正在运行服务。
- 线上首次及最终一致停写备份、最终候选切换均已完成；最终发布、服务重启、公网与APK结果见下节。

## 无外部密钥阶段生产结果（历史，2026-12-18；当前状态见后节）

- 活动程序为 `/opt/meeting-notes-candidates/20261218-final`，由 `/opt/meeting-notes` 指向；数据仍为 `/var/lib/meeting-notes`。独立候选及venv已经验证，未覆盖旧程序或第一次候选。服务以 `meeting` 运行，API只监听 `127.0.0.1:8000`。
- 最终一致停写备份 `/var/backups/meeting-notes/release-final-20261218`：**220文件逐SHA恢复比对、40表全行指纹恢复比对通过**，state verified=true、activated=true。首次schema2→5前备份 `/var/backups/meeting-notes/release-20261218` 同时保留。迁移隔离检查目录为 `/var/backups/meeting-notes/migration-final-20261218`（2→5）和 `/var/backups/meeting-notes/migration-verified-final-20261218`（5→5）。运维和保留新写入的回退步骤见 [服务器发布与恢复](../../deploy/server-release-2026-12-18.md)。
- 主动重启API与dispatcher后，**40表全量指纹保持一致**；`meeting-notes.service`、`meeting-notes-dispatcher.service`、`meeting-notes-cleanup.timer` 均active且enabled，Nginx配置通过，公网health/db正常。原根站仍返回401 Basic Auth；未破坏同机其他站点保护。重启观察窗口错误事件0，日志 `tmp/final-host-2026-12-18.log`。这里是服务重启，**没有做整机OS reboot**。
- NTP synchronized=yes，证书到期 `2026-12-24 02:33:49 GMT`；`snap.certbot.renew.timer` active，既有续期dry-run与reload hook已通过。未来实际续期仍须观察，未把dry-run等同未来续期已经完成。主机余量在最终重启检查时约24.39 GB。
- 最新候选部署、服务重启和APK发布后，最终公网合成smoke **9组全部通过**：TLS/鉴权；邀请码/稳定owner/双设备；私有头像/坏图保留；来源时区待办/越权保护；笔记导入/高亮/照片/AI关闭；取消醒目改期不复活；档案引用/CAS/删除保留原资料/课表发布/人工锁；授时/上传/关闭时持久等待；设备与账号session撤销。运行中的dispatcher实际清空本次合成归类重算，人工锁保持。日志 `tmp/final-production-smoke-2026-12-18.log`；清理两个合成owner及payload后 integrity_check、foreign_key_check通过，无真实私人资料外发。
- 已发布签名 **0.4.16 / versionCode26 / arm64** 到应用更新接口；本机通过真实公网TLS下载完整APK，32633684 bytes、SHA256、版本及摘要响应头均与本地包一致。日志 `tmp/apk-publish-2026-12-18.log`、`tmp/final-public-apk-2026-12-18.log`。本地包 `android/app/build/outputs/apk/release/app-release.apk`，**尚未在用户真机安装**。发布时间为服务器UTC `2026-12-17T21:41:20.588933Z`；记录日期按本次会话2026-12-18保留，未为日期边界改服务器时钟。
- 收尾只读终检再次通过：3个单元active/enabled、最新公开版本26、最终备份verified/activated、最近15分钟服务错误事件0、合成清理状态已移除、NTP/续期timer/回环监听正确。65个产品/部署文件仍与已部署最终包逐字节一致，APK仍与公开元数据匹配。日志 `tmp/final-handoff-2026-12-18.log`、`tmp/final-artifact-2026-12-18.log`。终检未重复部署、重启或全套构建。

## 无外部密钥阶段的未完成边界（历史，当前以日期交接为准）

- **外部服务受阻**：无AssemblyAI、DeepSeek与NoteAI有效密钥，三类provider默认关闭；没有生产mock冒充真实结果。dispatcher/归类重算已验证，不能据此称真实转写、总结、自动高亮或答疑可用。下一步需安全配置最终服务，先审阅积压队列再启用，避免意外提交既有上传。
- **网页试验未通过**：豆包约39分钟历史样音提交后掉登录，无可核对结果；本轮未登录且入口提示桌面版，未新传音频。长音频质量、服务器登录维护及无人值守均未验收，不能推断网页完全不支持。
- **真实设备未验收**：首装/升级、图片选择与选区UI、权限、微信/企业微信原图可读性、通知栏/滑除/厂商后台/重启、离线重连和真实双设备冲突仍待真机。隔离模拟器没有清原App数据；真实学校导入原有用户验收仍保留。
- **真实质量/容量未验收**：无中文长录音专名、数字、遗漏/虚构质量结果，无实际外部队列跨整机重启、多人并发或付费额度结论。未承诺共享服务器承载本地ASR/LLM。
- **当前实现限制**：OCR主要面向正向清晰截图/印刷表格；语义范围门禁与内容归类为保守启发式；NoteAI未知提交持久保持uncertain且不盲重提，无在线对账UI；档案选择器每类最近200项，缓存仅支持离线阅读，无离线修改outbox。照片最长边2560px，解除引用24h后回收。
- **兼容边界**：旧日期任务来源时区未知时保持 `due_timezone=null`，Android沿用查看设备时区，服务端不猜历史来源；归类遵循已发布目录不可变契约，不能承诺外部直接原地改文件时的跨文件系统/SQLite原子性。
- Python3项跳过为Windows上的2项Linux发布恢复分支和SO_PEERCRED；Linux发布工具隔离故障/恢复另已通过。Android1项为条件跳过，lint仍有6 Warning/6 Information，0 Error；没有隐藏失败或弱化断言。
- 临时模拟数据只用于隔离/合成验证，公网合成数据已清理；没有将这些试验计作真实外部服务或真机最终验收。工作区全部既有改动保留，未批量提交、reset或clean。

## 待用户集中审核

- 个人主页布局/入口/资料文案、32码点昵称规则与过滤词、14条每日经典卡和释义。
- 保守归类阈值、OCR置信度0.92默认值；需真实样本校准，不能视为准确率。
- 安静通知滑除视为取消醒目，任务保留；到期或24h结束只去醒目。
- 照片最长2560px规范化和解除引用24h后回收。
- 本地人工归类锁与云端冲突时阻塞上传complete，优先保留手工更正，待明确解除锁或发布原课表再继续。

## 首次responseslocal检查点（历史，末次结果见后节）

- DeepSeek真实ASR短WAV、短M4A上传→转写→总结，以及142.272秒M4A两片/尾部/总结/5高亮/引用答疑已通过；短M4A首次后续答疑uncertain如实保留。回答门禁误拒长解释的代码已修，未取消范围限制和逐字引用校验。
- 修复版Python全套 **931 passed / 3 skipped，210.74s**，`tmp/deepseek2-full-python-2026-12-18.log`；deepseek2候选66文件与包及当时源码逐SHA一致，真实副本迁移、pip check、compileall和服务用户ffmpeg通过。
- deepseek2阶段发布及`/var/backups/meeting-notes/release-deepseek2-20261218`备份已完成并保留，350文件/40表恢复一致；当前已由下述responseslocal版本替代。
- 持久systemd drop-in将API停止宽限设360秒、dispatcher300秒；补充tar已保存于上述备份目录，发布工具不自动恢复此补充tar。没有整机重启或运行期OOM结论。
- 真机保留数据从0.4.15升级安装**0.4.16/code26**并启动成功；最新ADB离线。手机新录音、权限、通知原图/后台、真实双设备仍待用户验收；安装成功不代替体验验收。
- 临时DeepSeek实调返回**HTTP402**，修复版真实复验受阻。旧队列最新2转写failed、3uncertain、5总结blocked，未知外部请求不盲重发；两条无识别语音，其中6176.256秒条接近数字静音。只记录元数据，不抄私人内容。
- 用户授权新限额网关；仅`gpt-6.1-sol`，chat接口关闭，标准ASR404、Responses音频明确不支持。早期总结/高亮失败及`response.failed`已保留，后来两条真实摘要和高亮通过。凭据现仅在安全生产配置；用户说稍后处理外部ASR，继续其他任务。
- 新候选`20261218-responseslocal`独立venv从活动依赖复制2460文件逐SHA、19 distributions一致，再安装`sherpa-onnx==2.0.4`与`sherpa-onnx-core==2.0.4`。官方SenseVoice int8模型已校验SHA并安装。本地provider全局锁/准备中断恢复已冻结，最终专项166通过/5Windows符号链接条件跳过。
- 最新服务器真实模型：短25.728秒1片→8.64秒、RSS451368KiB；长142.272秒5片→28.9秒、RSS466156KiB；重建provider后续跑、勾股/周五关键词及尾部/连续全时长均通过，随后两条真实Responses长摘要成功。日志`tmp/responseslocal-real-offline-2026-12-18.log`。未计作真实用户质量验收或上线后公网整链路。
- 当前69文件包逐SHA、pip check/锁版本/compile、服务用户模型读取、真实DB隔离副本5→5的40表原行/幂等/备份恢复均通过。包SHA256 `83172a084e274a39904b1311e034fc59273aef8ab96f76217cddbe74eaf9452c`。新代码Python全套**1103 passed / 8 skipped，237.61s**；后续JSON兼容/诊断相关**206 passed / 24.12s**。
- 新Responses总结/NoteAI适配器首轮183通过、共享接线85通过为历史结果。JSON输入缺少小写`json`已修；真实高亮已成功，随后详细答疑一次网络unknown。unknown保留，不盲重发。
- **发布成功**：`/opt/meeting-notes`当前指向`/opt/meeting-notes-candidates/20261218-responseslocal`；生产转写`local_sensevoice`、总结/NoteAI为`responses`及`gpt-6.1-sol`。新一致备份`/var/backups/meeting-notes/release-responseslocal-20261218` verified/activated，350文件逐SHA、40表全行恢复一致；API health与dispatcher active。日志`tmp/responseslocal-activation-2026-12-18.log`。补充tar`service-timeouts-and-model-manifest.tar` SHA256 `74008e963b0df6a882f2df18495abe8655b9a4910fb123cf63edafa62f37cf6f`，release工具仍不自动恢复drop-in。
- **公网验收未全部通过**：142.272秒长M4A的五片转写、总结、自动高亮成功；详细问题“请详细解释并举例。”HTTP422，根因正在查。首次长音频约289秒受旧dispatcher `MemoryMax=250M`限制影响，第一次调整`MemoryHigh=640M`/`MemoryMax=768M`，NRestarts=0、oom=0；后续性能复测与属性备份见下。不能将发布成功写成整链路全部通过。
- 640M/768M性能复测：142秒音频转写**56.55秒成功**，后续总结88.82秒`uncertain / provider_uncertain`，整组失败、合成数据已清。峰值采样671014912bytes、swap28635136bytes，high增加846/oom0；计划832M/960M继续复验，最终参数待定。日志`tmp/local-asr-public-performance-2026-12-18.log`。内存属性已规范到`local-asr-memory.conf`，旧50-Memory属性备份移除且未重启；补充tar SHA256 `871201069b24e123c0e8548cc5de12294f41cc1aa3727525712c0da759c911c3`。源码新增可选systemd内存模板，末次源码/包需核对。

以上为首次responseslocal与640M轮历史结果，不能当作当前状态；详细事实见[Responses/本地ASR联调记录](RESPONSES_LOCAL_TEST_2026-12-18.md)，DeepSeek历史见[DeepSeek记录](DEEPSEEK_TEST_2026-12-18.md)。

## 末次完成检查点：responseslocal2、公网链路、真机与只读终检

- **详细提问422修复并上线**：`question_in_scope`固定词表不支持组合连接词“并”，导致“请详细解释并举例。”在外部请求前被误拒。现允许2–4个有边界的学习请求，用“并/并且/然后/同时”连接，各子句仍须全部在词表内且含学习动作；无关提问、注入、owner/修订及逐字引用保护保留。专项**44 passed /22.41s**，compile/diff check通过；`tmp/note-scope-fix-2026-12-18.log`。
- **最新候选**：`/opt/meeting-notes-candidates/20261218-responseslocal2`，活动`/opt/meeting-notes`已指向它。70文件包`tmp/meeting-server-responseslocal2-20261218.tar.gz`，SHA256 `4b9ddf913c9b6a23d02c1055286f81b1987f4a8f0448f2f01bcb32e46f6559b7`；候选依赖隔离复制2499文件/21 distributions逐SHA及版本一致，pip check/compile/服务用户模型读取通过。真实DB副本5→5、40表原行、幂等/备份不变/恢复通过。日志`tmp/responseslocal2-candidate-validation-2026-12-18.log`、`tmp/responseslocal2-migration-2026-12-18.log`。
- **最新一致备份/激活**：`/var/backups/meeting-notes/release-responseslocal2-20261218`，**361文件逐SHA、40表全行恢复一致，verified/activated**；日志`tmp/responseslocal2-activation-2026-12-18.log`。补充`service-timeouts-and-model-manifest.tar` SHA256 `f221113f32010473379b04232273b7352aa00e1b90ce8261e7557608b9b0d8a6`，含停止宽限、最终内存drop-in及模型manifest。发布工具不自动恢复补充包；旧候选/备份均保留。
- **最终本地ASR内存**：持久`/etc/systemd/system/meeting-notes-dispatcher.service.d/local-asr-memory.conf`为**832M/960M**，有效cgroup 872415232/1006632960，发布重启后仍生效。源码可选模板随新版打包；基础unit仍180M/250M，仅启用本地ASR时安装。旧50-Memory属性已备份移除。旧responseslocal备份内832M补充`service-local-asr-memory-832m.tar` SHA256 `0d439286a87bdc6bcf884adf50db8f8e3eb7adb18c2867119ab3fcfbeacdf934`。
- **新版公网长音频**：142.272秒M4A、5片，转写**56.59秒**，转写+总结**80.86秒**，连续全时长、尾部及关键词通过，合成清理通过。cgroup采样峰736776192bytes、swap峰16519168bytes，high/max/oom/oom_kill增量全0；`tmp/local-asr-public-performance-final-2026-12-18.log`。这是单条合成性能结果，未验多人容量。
- **新版公网详细答疑与短音频完整链路**：独立详细问题“请详细解释并举例。”2高亮、回答478字、引用通过；`tmp/responseslocal2-public-detailed-2026-12-18.log`。短25.728秒M4A、1片，转写**16.31秒**，转写+总结**34.52秒**，4自动高亮、详细答疑569字，逐字引用断言和合成owner/payload清理通过；`tmp/responseslocal2-public-short-full-2026-12-18.log`。随后同一新版长记录的补验在总结阶段uncertain，尚未进入高亮+详细答疑，见下面失败记录；不混写为同一长样本全链路通过。
- **Linux专项实际运行**：隔离目录`/tmp/meeting-linux-tests-20261218`独立venv，不加载生产环境、不改生产依赖。首轮**107 passed /3 failed**，原因为旧ffmpeg把0.25秒WAV保留在单packet，无法按0.15秒形成测试预期多片；`tmp/linux-ffmpeg-packet-probe-2026-12-18.log`验证1.5秒/1秒能稳定两片。仅将三个恢复测试改用此音频并新增两片前置断言，保留中断/持久成功不重跑/失败上限全部原断言，未改产品分片算法。最终`test_local_transcription.py + test_note_enhancements.py` **110 passed /34.61s /0 skipped**（含5个Windows跳过的symlink分支）；`tmp/linux-provider-note-tests-final-2026-12-18.log`。同两文件Windows最终**105 passed /5 skipped /40.44s**，`tmp/windows-provider-note-tests-final-2026-12-18.log`。两项依赖弃用warning保留，未为通过压制。
- **真机覆盖安装并启动**：用户重新连接后，`adb install -r` **Success**，0.4.16/code26 MainActivity启动成功；首次安装仍2026-10-23、本次更新2026-12-18 18:09:02，数据保留。`tmp/device-reinstall-2026-12-18.log`及工具启动记录。APK仍32633684bytes，SHA256 `de4d1fd6e0e3e990dd423155879a00a8b5332c43b1d4d44c55a8d2ffe4d8017c`，只改服务端，无需重建同一APK；安装成功不代替真实录音或权限验收。
- **原tail代理与圣诞树休眠**：用户明确授权，`tailscaled.service` inactive/disabled，安装/配置/状态保留。圣诞树是静态站，Nginx根root转`/var/www/meeting-idle`，原`/var/www/galaxy-christmas-tree`20文件逐SHA不变；根Basic Auth401、meeting健康。备份`/var/backups/meeting-notes/host-idle-20261218`与恢复说明保留，未停其他无关服务。`tmp/host-idle-2026-12-18.log`。
- **最终生产只读审计通过**：`tmp/final-responseslocal2-audit-2026-12-18.log`。70源码文件匹配；DB integrity=ok、外键错误0；API/dispatcher/cleanup.timer active/enabled；API回环监听，停止宽限6min/5min，NRestarts均0、内存events全0；备份361文件/40表再次恢复比对，补充SHA/模型manifest/服务可读通过；原圣诞树20文件、Tailscale休眠、休眠root通过；公网health/db、根401、latest26/SHA通过；NTP同步、续期timer活动，近期服务错误事件0。
- **合成清理与旧账本**：终检synthetic owner=0、synthetic state文件=0，本地ASR和Responses总结账本无遗留、无不匹配stage key；原DeepSeek仍2转写failed、3uncertain、5总结blocked，旧转写账本3uncertain/2done保留，未自动迁移或盲重发。
- **本机制品只读核对通过**：`tmp/final-responseslocal2-artifact-2026-12-18.log`，本机70文件与包逐SHA一致、包SHA正确；本机APK与公网元数据SHA/版本/大小一致。未因收尾重复部署或服务重启。
- **最后一轮长音频完整链路补验失败**：为覆盖同一长记录的高亮和详细答疑，额外执行一次142.272秒合成M4A整链路。转写54.50秒成功，70.64秒时总结返回`uncertain / provider_uncertain`，未进入高亮/答疑；没有自动重发。`tmp/responseslocal2-public-long-full-2026-12-18.log`保留失败与合成owner/payload清理成功，网关稳定性不计通过。此前短音频完整链路和长音频性能成功轮次保持各自范围。
- **长音频失败清理后再次只读审计通过**：`tmp/final-responseslocal2-post-long-audit-2026-12-18.log`确认活动70文件、361备份文件/40表恢复比对、数据库完整性及外键、服务和公网健康均正常；合成owner/state为0，旧队列仍2转写failed/3uncertain/5总结blocked，未迁移或重发。近期服务级错误事件0不代表外部网关没有uncertain。

## 最终仍保留的未验证、限制与待审核

- 未验证：真机新录音及图片/选区操作、微信/企业微信原图/权限/通知滑除/厂商后台/重启、网络切换/离线重连、真实双设备冲突；真实长录音专名数字与遗漏/虚构、多人容量、实际队列跨整机OS reboot和未来实际证书续期。原用户真实学校导入验收保留。
- 外部限制：旧DeepSeek402未恢复；网关ASR404/模型拒音频，文字Responses曾502/response.failed/uncertain，成功轮次不消除历史或保证稳定性；用户外部ASR凭据稍后处理，不催。旧unknown不盲重发。
- 本地ASR限制：30秒硬切、每片重载，无重叠/VAD/说话人分离/逐词时戳；segment仅片边界。OCR0.92与归类门禁为开发默认；NoteAI无在线对账UI；档案每类200项、离线只读；照片2560px与解除引用24h回收等边界仍见交接。
- 待集中审核：主页/资料文案、昵称限制和过滤词、14条每日卡；归类/OCR阈值；滑除取消醒目但保留待办；照片策略；人工锁冲突保护；本地ASR质量取舍。临时模拟只用于隔离/合成验证，未冒充真实生产结果。

接续先读[日期版交接](NEXT_SESSION_2026-12-18.md)、本记录和`git status`。不得将临时实现、受阻或未验证项标记为全部真实验收完成。


## 真机连接故障修复（进行中）

- 2026-12-18 用户报告 App 网络未连接；公网 HTTPS health/TLS 正常。真机 USB 调试重新允许后 ADB serial e6e3af68 已恢复，当前 0.4.16/code26。
- 代码确认覆盖升级保留旧 server_url，内置公网入口只覆盖空配置；本机旧 agent 地址为已停用的 Tailscale 入口。尚未直接读取真机持久配置，旧入口为待真机修复结果印证的根因假设。
- 新增 ServerEndpoint 严格映射已知旧 HTTPS origin 至本构建指定的公网 /meeting；各网络 transport 接线，保留持久 server_url、owner scope、token/device 与会话校验。新增安全连接错误分类。版本候选 0.4.17/code27。
- 旧 code26 APK 已保存 tmp/meeting-0.4.16-code26-before-network-fix.apk，SHA256 与原发布一致。新增拦截器回归覆盖 API/配对/账号/头像/档案/笔记图片/个人同步/课表发布/时间测量和 owner 保持。Gradle 全 JVM、Release、lint 正在执行；尚未安装真机或发布。

### 0.4.17结果与间歇故障继续调查

- JVM 72类718项：717 passed /1 skipped /0 failed/error；新增旧入口接线6项与解析3项均通过未跳过。Release/lint成功，6 Warning/6 Information。日志 tmp/network-fix-android-2026-12-18.log。
- 0.4.17/code27 APK 32635072 bytes，SHA256 cc8567ae89d9767b45c386fda5da1f3e213cb72d2092281042b9d7f04ae22f0a，签名校验通过；真机 install -r Success，首次安装时间不变，更新20:16:12。已发布公网且Windows TLS下载逐SHA一致；服务器旧code26备份在/var/backups/meeting-notes/apk-code26-before-network-fix-20261218。
- 安装后公网/me、profile、latest均200；用户手动多次点测试后反馈有时正常、有时通用离线提示。服务端对应时段/me聚合17次均200，不能将故障标记为解决。ADB input tap被系统INJECT_EVENTS权限拒绝，未绕过。
- 代码确认ApiClient成功Response跨出IO后在调用者读取body，SettingsScreen主线程调用时可触发NetworkOnMainThreadException；配对、账号、笔记下载、处理状态、上传close有同类问题。此代码缺陷已证实，但手机实际异常类尚未取得，不能称已实证为本轮唯一根因。
- 尝试同签名只读网络诊断包，不输出账号/凭据/正文；Android以INSTALL_FAILED_USER_RESTRICTED拒绝安装，未重试绕过。临时诊断源码在tmp/connection-probe，未进入产品。
- 当前修复为统一withResponse，在IO内完成请求、状态检查、读取和关闭，仅返回值；候选0.4.18/code28，正在补惰性响应线程回归，尚未构建安装。

### 0.4.18响应线程修复验证（进行中）

- withResponse统一六条API路径，在Dispatchers.IO内完成请求、HTTP状态校验、正文读取和Response.use关闭；正文IOException使用安全错误分类，保留HTTP状态和取消传播。无重试策略更改。
- 73类725项JVM：**724 passed /1 skipped /0 failures/errors**。新增ApiClientResponseThreadTest的7项全部通过：六条读取/关闭路径及读体超时安全分类、资源关闭、配对与偏好保留。旧入口接线6项和解析3项继续通过。唯一条件跳过是AcademicQrLiveProbeTest真实学校二维码探针。
- Release已构建；0.4.18/code28/arm64，32634524 bytes，SHA256 `dbfc6e491d217e047aa3aafd19f291572feb0b4e1600c6f20161948692259dba`；apksigner校验通过，证书SHA256与原包相同。完整lint仍在收尾。日志`tmp/response-thread-fix-android-2026-12-18.log`。
- 真机e6e3af68执行install -r **Success**并打开MainActivity，更新时间2026-12-18 20:55:02，首次安装仍2026-10-23 15:50:53。日志`tmp/device-response-thread-fix-install-2026-12-18.log`。没有清数据、重绑账号或改系统安全设置。
- 已请用户在设置中逐次等待结果连续测试约10次；系统INJECT_EVENTS限制仍存在，未绕过。真实手机异常类型仍无直接证据，新版连接稳定性待用户反馈，不能仅按JVM或服务端200宣布修复。公网暂仍code27，待lint收尾与发布核验。

### 0.4.18最终结果：用户连续10次连接正常

- 用户明确回复“10次均连接正常”；安装后服务端/Nginx从12:55 UTC起聚合/me **18次全部200**，profile 3次200、latest 2次200。服务active，Tailscale仍inactive。日志`tmp/response-thread-fix-server-audit-2026-12-18.log`。此次真机复测通过；不能外推为长期网络切换/厂商后台全通过，也没有直接取得旧版手机异常类型。
- 完整Gradle **BUILD SUCCESSFUL in 11m 1s**，JVM 724 passed /1 skipped，Release与lintRelease成功，lint保留6 Warning/6 Information、0 Error。源码只统一响应的线程/生命周期和安全IOException分类，没有放宽测试或增加静默重试。
- 同一已签名0.4.18/code28 APK已于2026-12-18 12:59:53 UTC公开发布。旧code27的latest.apk/json先保存至`/var/backups/meeting-notes/apk-code27-before-response-fix-20261218`并逐SHA核验；本机code27副本仍保留。未重启后端或旧Tailscale服务。
- Windows正常TLS校验下载公网APK，版本/code、32634524 bytes与SHA256 `dbfc6e491d217e047aa3aafd19f291572feb0b4e1600c6f20161948692259dba`完全一致；health/db正常、根站401保留。日志`tmp/response-thread-fix-publish-2026-12-18.log`与`tmp/response-thread-fix-public-release-2026-12-18.log`。本机留存`tmp/meeting-0.4.18-code28-response-fix.apk`。
- 当前网络故障的本轮修复与复测已完成，未启用临时模拟实现。原方案真实录音/外部网关稳定性/后台与通知/双设备等未验收边界及待审核选择，仍按上述记录保留。

## 最近真实录音全流程核验（2026-12-18 21:35）

- 用户要求确认已部署可用的转写方案，并测试最近真实录音供其体验。活动版本仍responseslocal2，转写local_sensevoice，总结/NoteAI为responses与gpt-6.1-sol。真机仍0.4.18/code28。本次没有重建或重新部署产品。
- 已有真实录音约98分59.8秒，原音频24131205bytes与上传声明SHA/大小一致。198片全部完成，184片非空，累计PCM5939.776秒与ffprobe完全一致，末片非空；逐字稿21630字符与持久outputs和198条JSON segments逐项一致。该结论验证音频覆盖和产物一致性，不代替听录音校字；14片空文字的音频内容尚未人工复听。
- 既有本地转写20:52:33完成、总结20:55:43完成，均succeeded，完整产物目录存在、summary_status=ready、manual_revision=0。总结3208字符；总结持久账本done、original_chunks=3、final_level=1，source_sha256与整份逐字稿匹配，最终result与发布minutes一致。本次不重复推理或重发已完成的总结。
- 公网HTTPS实际API核验：笔记列表可找到目标、详情有正文、4附件逐字节/JSON内容与服务器发布文件一致，processing全成功、timeline存在、音频Range返回206并比对前1024bytes，未认证访问401。4附件为transcript.txt、transcript.json、minutes.md、meta.json；本地方案不生成SRT，JSON明确audio_chunk_bounds_only且无words，未伪造词级时间。
- 新生成自动高亮8处，14.73秒；所有偏移及quote与当前正文一致。真实连续原文选区添加手动高亮1处（82字符），保留供用户测试；未写模拟正文。
- 新执行一次真实限定答疑“请详细解释并举例。”，35.23秒返回succeeded，回答991字符、引用3条。引用全部在当前高亮bounded_context内逐字出现，后续直接检查持久记录仍通过；问答request_id稳定幂等，脚本不盲重提unknown。原总结SHA保持不变。
- 最后再次经公网读取：8处AI、1处手动高亮，照片0，归类unclassified，录音待办0；todos分页接口通过。临时创建的同owner核验设备在finally撤销，无活跃遗留，手机token/账号保持。所有测试输出不含标题正文/完整环境/凭据。
- **已知功能缺口**：当前Android回答只在本机学习草稿内显示；没有服务端问答历史GET/回看UI。本次答案虽然在服务器保存，不会自动出现在手机，用户可点高亮自行输入问题测试当前问答。照片选择/预览未代用户操作，未向真实笔记添加假照片。个人同步profile=0，sync_recording_tasks按保护规则直接返回0，因此无法验证该录音的个人待办识别；不擅自创建身份档案，配置档案后还需补旧录音回填流程。自动归类此次仍未分类，准确性待用户审阅。
- 证据：`tmp/latest-recording-preflight-2026-12-18.log`、`tmp/latest-recording-audit-2026-12-18.log`（修正审计artifact根目录为notes_dir后最终为true）、`tmp/latest-recording-public-test-2026-12-18.log`（outcome=passed）、`tmp/latest-recording-final-read-2026-12-18.log`。对应脚本为专门真实记录核验，不包含合成owner cleanup；不得对真实owner执行旧合成脚本清理。
- 待用户体验：笔记→全部→刷新→最近约99分钟条目；正文为总结，知识点与照片可选高亮/添加/移除/提问/添加照片，资料附件下载完整转写。个人主页→本人档案配置真实身份。30秒分片精度/无说话人分离、识别和总结质量、外部网关长期稳定性及手机照片/后台/双设备仍不计本次完成。

## 详细交接整理（2026-12-18晚，文档工作）

- 用户要求编写详细交接。新增[详细交接](HANDOFF_2026-12-18.md)，含当前事实、授权与原方案区分、P0–P6状态、架构契约、最新真实长录音证据、版本化验证矩阵、制品/备份、SSH/构建/ADB/恢复命令、已知缺口、下一步验收和集中审核。日期版NEXT_SESSION顶部已设入口；未恢复原已删除的NEXT_SESSION.md。
- 更正日期交接和运维手册把code26当当前APK的段落，统一当前0.4.18/code28、JVM724/1；保留旧轮次历史。更新README及路线图的当前状态，原方案顶部标注仅其需求/范围继续有效，旧“无密钥/未部署”等不是当前事实。
- 直接复核本机两份当前APK均32634524bytes、SHA256 dbfc6e491d217e047aa3aafd19f291572feb0b4e1600c6f20161948692259dba；服务包138761bytes、SHA256 4b9ddf913c9b6a23d02c1055286f81b1987f4a8f0448f2f01bcb32e46f6559b7，与已有发布记录相同。
- 直接汇总现有JVM XML：73类725项、724通过/1条件跳过/0失败错误；lint XML：6 Warning/6 Information/0 Error/Fatal。这里只复核已生成报告，没有重跑产品测试。Linux110、Windows105/5、Python1103/8原日志存在；44项日志为当时完成输出的转录。历史206项通过数只在执行记录可见，本次未找到pytest原始输出，现有JSON诊断日志不是206项的直接证据，已在详细交接说明。
- 突出未完成：服务器问答历史GET/Android回看、本人档案为空及旧录音待办回填；照片/归类/质量/后台/双设备/实际续期/整机重启未验。明确发布备份不含后续录音写入，补充tar不自动恢复；unknown不盲重发，真实owner不得套合成cleanup。
- 文档检查：7份涉及文档无密钥模式/私钥块、替换字符、尾空格或未闭合代码块；详细交接39个本地链接目标存在，7项本地命令前提文件存在；限定文档git diff --check通过，旧NEXT_SESSION.md仍删除。检查未输出任何匹配敏感值。
- 本次没有修改产品源码、重新调用线上API/付费AI、构建、安装、部署或重启服务，没有混合提交既有成果。
