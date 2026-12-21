# 录音课程候选与人工归类锁

2026-12-17，本机源码阶段，已统一构建，未安装或生产验收。RecordingCourseAssociation 源码及测试已接入 AppContainer 进程单例与 RecordScreen 每张录音卡“课程归类”入口，不改原音频、录音轨迹或现有存储政策。

验证：引擎 22 项、Store 22 项，共 44 项合成 JVM 全通过。首轮 Android 全套 601 项中 600 通过、1 条件跳过，Release/vital lint 通过，日志 tmp/build-profile-clock-course-api-final.log；后续后台发布切片的最终总数以 NEXT_SESSION 为准。手机仍为原 0.4.15/25 候选，没有本功能实机操作验收。

## 已实现

- 纯匹配使用 `RecordingTimeline.segments` 的现实有效区间，不用录音开始加音频时长，不把暂停区间匹配成课堂。每个重叠保留原段序号和整段单调音频偏移，不插值或伪造切割位置。
- 复用 `SemesterSyncProjection` 的严格完整课表校验、稳定 semester/course/lesson ID、IANA 时区和 DST 拒绝规则。节次课不从学校作息补造 UTC。同名课程保持独立。未知终点只提供已闭合区间候选。
- 默认设备时间只提供候选。未来只有独立证明 UTC 的 `RecordingCourseUtcEvidence`（绑定完整轨迹 SHA-256，含全程误差上界）才可走自动分支；当前相对服务器测量不能产生该证据。自动要求所有有效区间及误差包络完全处在唯一课次，且无撞课或当天未知钟点课次。当前 App 未配置此证据，不会自动确认。
- 独立本机 owner/generation/完整内容 CAS Store。人工多课关联和明确未分类均持久锁定；课表改版及自动结果不能覆盖。解除锁需明确确认，并移除原手动关联，允许后续重新建议。历史引用保留当时标题、日期、钟点/节次与稳定 ID，不按同名并组或迁移旧身份。
- Dialog 只读本机权威课表，不隐式迁移 `semester.json`，不联网。候选不自动勾选，支持筛选全部课次、完整预览、确认锁定/未分类及解除锁。陈旧课次显示保留状态，重新保存前须清空失效选择；文件或会话不确定后禁用本次窗口。
- AtomicFile + fsync + 读回验证；任一写入结果不确定停用单 Store 直到应用进程重启。读盘失败和坏 JSON 不当成空档案，错误不回显私密内容。

## 接线

AppContainer 进程唯一实例：

```kotlin
internal val recordingCourseAssociations = RecordingCourseAssociationStore(
    AtomicRecordingCourseAssociationStorage(context.filesDir),
    SettingsSemesterOwnerAccess(settings),
    semesterLocalStore,
)
```

录音卡显式入口：

```kotlin
RecordingCourseAssociationDialog(
    recording, container.semesterLocalStore, container.recordingCourseAssociations,
    onClose = { /* close */ }, onSaved = { /* optional UI refresh */ },
)
```

所有 Store 操作应在 IO dispatcher。锁序为 Settings/owner → 课表权威存储 → 归类存储。Dialog 提交时核对显示时完整课表及归类 view。构造零 IO，不后台建档或迁移。

## 验证边界与下一步

新增引擎 22 项、Store 22 项 JVM 测试已由主代理统一执行并通过。覆盖暂停跨课、同名/撞课、未知/中断轨迹、误差包络、DST、UTC 证据绑定、owner/代次/完整内容冲突、手动锁优先及写盘不确定。测试仅用虚构数据和内存存储。

这是一份音频的逻辑关联，不复制或物理切割音频；尚无服务器归类同步、归类后台 Worker、历史时间校正或可信 UTC 证据生产者。后续可将服务器协议加入独立归类对象，并在明确证据链可用后接录音完成事件；不能拿今天的服务器偏差追认旧录音。
