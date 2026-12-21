# 已确认课表发布恢复

核对日期：2026-12-17。跨设备课表入口原本只在用户打开课表管理窗口时尝试发送，进程退出后虽然保留 outbox，缺少自动续跑。这一阶段增加 Android 后台恢复，继续发送此前已经明确确认并耐久保存的同一个完整学期请求。

## 调度行为

- AppContainer 只在联网工作被调用时构造发布 Store。应用启动、主页面恢复、用户确认发布后入队、以及用户确认恢复已暂停身份时排唯一联网任务。
- 启动时同时确保一条 15 分钟周期恢复工作，补偿队列提交与 WorkManager 调度之间的进程退出窗口，也检查 KEEP 唯一工作正要结束的竞态。任务使用联网约束和 WorkManager 指数退避。Android 系统可能推迟任务运行。
- 工作进程重新捕获当前配对会话，按 owner 检查同一个持久 Store，并调用现有同步引擎的 retry。Store 与 Mutex 由同进程 AppContainer 单实例共享。只有同一个冻结 outbox 操作和 operation_id 会继续提交；空队列、异主、存储损坏、登录失效、持久冲突和服务器拒绝不会生成新课表或自动采用远端课表。
- 网络暂时失败返回 WorkManager retry。401 保留身份暂停，须在 UI 明确确认恢复。409 冲突保留双方等待用户核对。存储写入结果不确定时当前进程中的 Store 停用，任务停止。
- 前台尝试与后台 Worker 可能同时启动；共用的同步 Mutex 负责串行。成功之后 outbox 为空，随后工作零网络结束。重复发送同一 operation_id 由服务端耐久操作回执处理。
- 调度器不可用或排程抛异常时，已写入的 durable outbox 仍保留；前台本次继续尝试。后续进程启动与周期恢复再次检查。

该恢复只覆盖“用户已确认的完整学期发布”，不后台拉取、预览或替换本机课表。服务器与手机的课程真实内容尚未迁移或试用。

## 测试与边界

新增恢复路径测试覆盖重启后同一冻结操作继续提交、较新的本机课表不被旧回执覆盖、空队列与未配对时不联网、临时错误的退避决定、登录变化、冲突和拒绝停用、写后结果不确定、排程失败及取消传播。

对应代码为 android/app/src/main/java/com/meetingnotes/app/sync/SemesterPublicationWorker.kt、SemesterPublicationRecovery.kt 及 SemesterPublicationController.kt。Controller 合成测试共 39 项全通过。本轮 Android 全集 610 项中 609 项通过、1 项 opt-in 网络探测跳过，Release/vital lint 通过；日志 tmp/build-publication-recovery-final.log。Python 完整回归另见 NEXT_SESSION。本轮没有更新版本号、安装手机或部署服务。

WorkManager 适用于延迟补偿，不承诺准时执行。周期恢复只会在 App 启动并确保该工作已排程后运行。断网、系统省电与系统调度会增加队列等待时间。
