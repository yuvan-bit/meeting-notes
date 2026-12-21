# 本人档案本机基础

本切片新增独立模型、按消息发生时间选择的投影、本机原子存储、全局档案独立编辑对话框和合成 JVM 测试，随后已接入 AppContainer 进程单例、设置页“本人档案”及 PersonalActions 责任判断。2026-12-17 又接入了只在用户明确选择稳定服务器来源后才可编辑的本机来源覆盖入口。没有迁移手机真实资料或接档案网络同步；本文件不构成已验证上线声明。

历史基础切片 67 项合成 JVM 测试通过，包含模型、Store、全局编辑与消息时间桥接。2026-12-17 来源覆盖切片新增 4 项纯函数测试；同期 Android 全部 618 项中 617 通过、1 条件跳过、0 失败/错误，Release/vital lint 通过（Gradle 单 worker；测试 1 GiB、最终 Release 1.2 GiB 堆）。Python 全回归 661 passed、1 skipped，日志 `tmp/regression-profile-history-final.log`。未安装手机或部署。

## 模型和选择

`PersonalProfileHistory` 用一个稳定 `profileId` 保留全局 `versions` 和来源 `sourceVersions`，每份有独立 `versionId`、显式 UTC 的可空有效期；开始包含、结束不包含。历史可保留重叠区间供用户明确修复，保存不自动关闭或改写旧区间。按消息发生时间选择时，全局无命中返回缺失，多命中返回歧义；所选稳定来源的覆盖多命中也返回歧义。不用当前时间补未知消息时间，不按列表顺序选最新。

全局包含 names、classNames、courseIds、groups、roles。来源每项列表 null 表示继承、空列表表示明确清空；不把角色或班级转换成旧 groups。direct/everyone 仅来源层有，null 均解析为 false，不能同时 true。没有明确来源 ID 时仅使用全局档案，来源开关保持关闭。

`resolvePersonalProfile(history, sourceId, occurredAt)` 是只读纯函数，返回 `PersonalProfileSelection`。它先校验完整历史，任一无效数据都拒绝，不返回可被部分采用的候选。各列表限制与服务端 profile 协议相近，拒绝超限、重复、无效 Unicode、控制字符或首尾空白，不静默裁剪或规范化；历史最多 2,000 份版本，本机文件最多 4 MiB。这些为新增档案模型边界，不改变录音存储或保留政策。

## 本机 authority

`PersonalProfileStore` 构造不读盘；`load()` 返回 `PersonalProfileView(ownerScope, generation, history)`。显示预览时应保存完整 view，确认后调用 `replaceConfirmed(view, completeHistory, confirmed=true)` 或 `clearConfirmed(view, confirmed=true)`。保存比较完整已显示内容、owner 和 generation，不在提交前刷新代次；这样晚到工作无法覆盖人工已保存内容。候选历史本身须完整预览，尤其应显示被修改或移除的旧版本。

`SettingsPersonalProfileOwnerAccess` 与配对、解绑共享 SettingsStore 锁，随后取得 storage 锁。`AtomicPersonalProfileStorage(filesDir)` 写 app 私有 `personal-profile-state.json`，同文件进程锁、严格 UTF-8、AtomicFile 写入、fd sync 和读回检查。owner 不符、损坏或普通读盘 I/O 错误均不会回落成空档案。清空留下递增代次的持久空 envelope，不存在旧偏好迁移或身份重建。此文件为 app 私有明文，不声称磁盘加密。

写入尝试后的任一异常或读回不一致都可能已提交，Store 会停用本实例并提示重启应用核对，不能声称旧资料必定保留。AppContainer 已按进程持有一个 Store，不通过关窗重建来绕过停用。读取失败后未发生写入的实例可以在条件恢复后重试。

## 明确未连接的边界

来源 ID 只有格式校验且拒绝 local_ 临时值；设置里的新来源编辑入口会从服务器现有来源列表展示候选，用户必须明确选择一个稳定 ID，不能用相同 app/title/hash、同名群或旧 names/groups 自动关联或合并。该选择只建立本机来源覆盖，不改变聊天通知白名单，也不把来源/消息内容上传。`courseIds` 只为 personal-sync course 引用预留；独立 semester-publications 的课程 ID 不得填入，当前无跨命名空间引用协议。

本机完整版本历史不等同于启用档案网络同步。Android 已有 `PersonalProfileSyncCodec` 完整历史编解码及严格 32 KiB 有界校验，服务端 `profile.history` 可往返完整全局/来源历史；尚未有档案 outbox、同步 Worker 或网络应用流程。多个设备各自新建档案时会产生不同随机 `profileId`，而服务器每账号只允许一个存活全局档案；canonical ID 和完整历史冲突合并须先设计并显式预览，不能直接按 ID 推送或静默替换。PersonalActions 现已在同一 settings 锁内完成读取、按消息时间选择、规则评估和待办写入；仅 notification 来源且可解析的消息时刻参与版本选择，近似采集时间不替代。当前传入责任规则的来源仍为空，因此来源覆盖编辑不会自动改变规则结果；绝不以标题或哈希推断来源。只有 LegacyNotCreated 才回退旧每会话身份；已清空、损坏、异主、未知时间、无命中或重叠均跳过，不复活旧身份。names 映射旧 Identity.names，classNames/groups/roles 合并映射其 groups，courseIds 不参与责任判断。不扩大通知白名单或私人聊天外发范围。

## 独立全局编辑入口

`PersonalProfileDialog(store, api, onClose, onSaved, onUnavailable)` 初次读盘固定显示时 view；主代理须传 AppContainer 单例 Store 和 ApiClient。可创建第一份档案或编辑当前唯一全局版本，缺失/重叠的已有历史仅展示而不猜最新。names/classNames/groups/roles 每行一项，courseIds 和来源历史只读保留。界面先给完整候选历史与明确的 UTC 生效时刻，确认后才保存；清空另有完整预览确认。失效或无法确认保存时禁写，存储不确定需重启应用核对。

`previewPersonalProfileChange` 只准备预览，不写盘。它把当前唯一全局版本在明确显示的 UTC 时刻闭合，新版本沿用其原结束时刻，保留其他全局与来源版本。确认前完整显示闭合变化和所有字段；若起点相同、此时无唯一版本或后续区间有重叠，拒绝自动修复。确认阶段不重取当前代次或改生效起点。若开窗后计划版本已切换，需关闭重进核对。全局入口仍不支持手工改历史或录入课程 ID。

## 明确来源覆盖编辑（仅本机）

设置里的“明确关联并编辑服务器来源”由用户主动触发服务器来源列表请求。只列出现有、格式有效、非 `local_` 的稳定 ID；没有候选时不会以标题相似度补选。列表项显示应用、标题、provider 和来源 ID，用户点击才确定关联。选择后读取与本机 view 对应的完整历史；owner、generation 和完整内容沿用 `PersonalProfileStore.replaceConfirmed` CAS。

`previewPersonalSourceProfileChange` 要求所选时刻存在唯一全局版本和最多一个对应来源版本；会保留完整历史、关闭所选的旧来源版本、添加新有效期版本，并拒绝未来区间重叠、重复 ID、无效字段及 `direct=true && everyone=true`。每项来源字段使用显式三态：null 继承全局、空列表明确清空、非空列表明确覆盖；课程引用只读保留。可以新建一个“清除可编辑覆盖”版本来停止姓名、班级、组别、角色、私聊/全员的当前覆盖，已有课程引用保留；历史版本不物理删除。保存前完整展示全局及所有来源历史；跨设备网络 outbox 尚未连上，这次操作绝不上传档案或聊天正文。

合成测试覆盖 null/空列表、不同来源、半开有效期、未知时间、全局及来源重叠、字段/UTC/ID 验证、owner/代次/完整 view、清空重开、损坏及异主、深拷贝、写前和写后失败、读回不确定及代次上限。统一执行结果以主代理 NEXT_SESSION 阶段记录为准。
