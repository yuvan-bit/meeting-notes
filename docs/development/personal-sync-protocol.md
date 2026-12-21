# 已确认课表与本人档案同步协议

本协议实现服务端存储、账号隔离和冲突处理。Android 已有独立稳定 ID repository、离线操作队列、课表投影和显式整学期发布 UI；本人档案仍未连接该网络协议，现有真实课表导入验收也不等同云端双向同步或全部 P4 完成。

实现：`server/personal_sync.py`、`server/routers/personal_sync.py`。主应用启动在核心数据库迁移后调用 `init_personal_sync(settings.db_path)`，将 router 挂至 `/api/v1`。建表可重复执行，不改现有课表文件、账号数据和数据库 `user_version`。

## 认证、身份与对象范围

接口使用已配对手机或 PC 的设备 Bearer 令牌，由服务器认证的 `user_id` 确定所有者。请求不能自行指定所有者；账号登录会话和独立 worker 令牌不等于设备令牌。停用账号或撤销设备后，原令牌无法使用接口。

客户端分配稳定 `object_id`，对象键为 `(user_id, kind, object_id)`；不得用标题、列表位置或本次导入序号临时生成替代 ID。ID 与 `operation_id` 长度为 1–100，只能含 ASCII 字母、数字、`.`、`_`、`:`、`-`，首字符须为字母或数字。不同账号可使用相同 ID，彼此不可读取、修改或引用。

| kind | 白名单结构 | 关系与限制 |
| --- | --- | --- |
| `semester` | `title`、`monday`、`weeks`、`timezone`、可选 `periods` | 周一首周日期，1–53 周，明确 IANA 时区；作息规则见下文 |
| `course` | `semester_id`、`title`、可选 `teacher` | 引用本账号存活学期；课程名相同不表示同一课程 |
| `lesson` | `semester_id`、`course_id`、`date`、`week`、可选 `location`、`period_start/end`、`timezone`、`started_at/ended_at` | 课程须属于指定学期，日期和周次须一致；时间规则见下文 |
| `profile` | 旧版单值字段，或完整 `history` | 每账号一个存活全局本人档案；课程 ID 须属于本账号；完整历史结构见下文 |
| `source_profile` | `profile_id`、`source_id`、可选身份覆盖和有效期、`direct`、`everyone` | 引用本账号存活全局档案和已有 `chat_sources.id`，每来源一个存活覆盖 |

来源覆盖可覆盖 `names/class_names/course_ids/groups/roles`。`null` 表示继承全局值，`[]` 表示明确清空该项；`direct/everyone` 为可空布尔值，不能同时为 `true`。来源须由用户明确关联已有稳定来源 ID；接口不会按群标题合并，不创建学校登录会话，也没有自动推断同名群关系的能力。

档案有效期字段为 `effective_from`、`effective_until`，使用明确 UTC 时间；同时存在时结束须晚于开始。服务器存储这些数据并同步全部修订，不自动执行身份推断或按有效期生成任务。后续规则调用方仍须按消息发生时间选择适用版本与有效期。

Android 完整历史编码为单一 `profile` 对象：`data` 只含 `history`，其中 `profile_id` 必须等于该对象的 `object_id`，并含完整 `versions` 与 `source_versions`。全局和来源版本使用稳定 `version_id`；来源项必须引用本账号已有 `chat_sources.id`。客户端拒绝未知字段、ID 不一致或超出 32 KiB 的完整对象，不截断历史。全局和来源版本仍是一个完整替换对象，CAS 与操作回执保护的是整个历史，不是单个版本。

本机新建档案的 `profile_id` 当前为随机稳定 ID。服务器每账号只允许一个存活全局档案，因此两台设备在首次同步前各自创建的不同 ID 不能直接合并或依次上传。客户端必须先提供 canonical ID 选择、两份完整历史预览和显式冲突处理；截至 2026-12-17 该流程未实现，档案网络同步保持关闭。

字段外的数据一律拒绝，包括 cookie、密码、授权头、学校登录状态、网页原文及任意附加 JSON。`confirmed=true` 是客户端对“用户已确认结构数据”的明确声明，服务器不会将这个声明当作学校数据真实性证明。单个规范化结构数据上限为 32 KiB；姓名和成员关系有条数及字符长度限制，详见模型。

## 学校作息

学期可以携带 `periods` 数组，按第 1 节起的顺序记录学校作息。每项只允许 `start`、`end`，使用有效的 24 小时制 ASCII `HH:mm`，例如：

```json
"periods": [
  {"start": "08:10", "end": "08:55"},
  {"start": "09:05", "end": "09:50"}
]
```

最多 30 节，允许空数组；每节结束须晚于开始，数组须按时间顺序且不重叠，相邻两节首尾相接允许。`null`、无效钟点和嵌套的额外字段均拒绝。省略 `periods` 的旧 payload 仍可读写；客户端应将省略和空数组都解释为没有已确认的学校作息。为兼容旧幂等回执，省略字段的规范化内容仍省略该字段，显式 `[]` 则保留；同一 `operation_id` 的重试必须保持原规范化内容。

作息只记录解释节次所需的信息。修改、清空作息不会为课次补 UTC、重算起止时间或修改任何 `lesson` 的修订。后续若要将节次转换成明确钟点，须使用明确学校时区，经过用户确认，再分别提交相关课次；已有课次明确钟点也不会被作息覆盖。

## 课次时间

已知钟点的课次必须同时提交 `started_at`、`ended_at` 和明确的 IANA `timezone`。UTC 字符串只接受 `Z` 或 `+00:00`，拒绝缺偏移、`-00:00` 及本地时间偏移。结束须晚于开始，区间不超过 24 小时；开始在指定时区的本地日期必须等于 `date`。服务器拒绝 `localtime`、固定偏移字符串等依赖机器默认时区的写法。

只有节次、没有学校作息时，允许 `period_start/period_end`（1–30）而没有 UTC 端点；`timezone` 也可以暂缺。服务器保留未知值，**不会补成午夜或用设备默认时区猜测钟点**。双端点和双节次字段都须成对出现。

普通课次调时间、地点可独立更新。本命名空间每次只提交一个对象，没有跨对象批事务。会使已有课次日期、周次失效的学期修改，以及仍有旧学期课次的课程跨学期移动，返回 `relationship_conflict`。这类结构修改须先明确处理相关课次，不能靠忽略冲突实现。另有[独立整学期发布协议](personal-semester-publish.md)，它不改本命名空间、不能作为此处课程/档案引用的事务替代；两者尚无自动关联或迁移。

## 写入、CAS 与幂等

`POST /api/v1/personal-sync/operations`：

```json
{
  "operation_id": "synthetic-op-1",
  "object_id": "synthetic-term-1",
  "kind": "semester",
  "action": "upsert",
  "base_revision": 0,
  "confirmed": true,
  "data": {
    "title": "合成学期",
    "monday": "2026-12-14",
    "weeks": 16,
    "timezone": "Asia/Shanghai"
  }
}
```

`action` 为 `upsert`、`delete` 或 `restore`。新对象 `base_revision=0`，更新或删除须使用**该对象**最新修订号，不是整个账号的最新水位。`upsert/restore` 必须提供布尔值 `confirmed=true` 和合法结构数据；`delete` 不携带替换数据。

`upsert/restore` 的 `data` 是完整对象替换，不是局部 PATCH。更新学期时省略 `periods` 不表示保留服务器原作息；客户端须提交本次确认后的完整对象。

成功返回 HTTP 200，包含 `applied=true`、当前 `item` 和账号 `server_revision`。对象字段为 `kind/object_id/revision/data/created_at/updated_at/deleted_at`。修订号由服务器在同一账号内严格递增，最大为 JavaScript 可精确表示的 `2^53-1`。

同账号重复提交相同 `operation_id` 和规范化内容，返回原结果，不重复写修订；同 ID 改内容返回 HTTP 409 `operation_id_reused`。对象状态、增量记录和操作回执在同一数据库事务中持久化。CAS 失败等明确冲突也保留回执，重试不会在后台条件变化后突然执行。用户解决冲突后应创建新 `operation_id`。

主要 HTTP 409 结果：

| error | 含义 |
| --- | --- |
| `revision_conflict` | 本机基线过旧；返回本账号当前对象，保留本机编辑等待明确处理 |
| `relationship_conflict` | 关联对象不可用、跨账号、重复全局/来源档案、父子关系会失效或仍被引用 |
| `object_deleted` | 普通 upsert 不能复活墓碑 |
| `not_deleted` | restore 只能用于已删除对象 |
| `operation_id_reused` | 幂等编号已用于另一项内容 |

引用只允许本账号存活对象，删除不级联；父对象仍有活引用时须先处理子对象或档案成员关系。删除从未上传过的对象也可以形成墓碑，阻止晚到的 `base_revision=0` 创建。恢复必须显式 `restore`、最新墓碑修订和重新确认的数据；不会自动恢复子项。

回执会重放原时刻的对象快照，所以客户端只能应用比本机已知修订更新的结果。收到旧回执不代表应覆盖较新手工修改；必要时重新读取当前对象。

`GET /api/v1/personal-sync/objects/{kind}/{object_id}` 读取本账号当前对象，包含墓碑；不存在或其他账号对象返回 404。

## 分页增量与墓碑

`GET /api/v1/personal-sync?since=0&limit=200` 返回 `items/server_revision/next_cursor/checkpoint_revision`。`since` 是客户端已经完整应用的账号水位；`limit` 为 1–200。

首个页面固定本轮 `server_revision`，后续带相同 `since` 和返回的 `cursor` 取完所有页面。页面内对象修订严格递增，可能包含同一对象的多个历史修订和删除墓碑，按修订顺序应用。分页期间产生的新变更不混入本轮，下一轮会取得。游标绑定所有者和本轮范围，跨账号游标或损坏范围返回 400。`since` 超过账号当前水位返回 409 `cursor_ahead`，需明确重置同步基线。

**只有 `next_cursor=null` 时，`checkpoint_revision` 才有值；持久应用全部页面后才能将它设为下一轮 `since`。** 中途断线可以重取页面，客户端按对象修订去重，不能先保存最终水位而丢弃未应用页面。

`deleted_at` 非空的项是墓碑，`data=null`。初版不清理同步墓碑、变更记录或幂等回执；删除表示同步删除状态，历史确认值仍可能存在于变更和回执中，不宣称物理擦除。任何后续压缩或清理须同时设计客户端基线重置，避免旧离线设备复活被删除对象。

## 验证范围与未完成项

隔离数据库与虚构对象测试覆盖账号隔离、同 ID/幂等号隔离、CAS 竞争、重复操作竞争、事务失败回滚和重开恢复、固定水位分页、墓碑、父子约束、有效结构校验、未知钟点保持、登录材料字段拒绝；作息专用回归另覆盖旧 payload/旧回执重放、空数组与 30 节边界、顺序和不重叠、嵌套白名单、持久化与增量快照、作息变更不改课次以及墓碑恢复。测试入口：

```text
.venv/Scripts/python.exe -B -m pytest -q -p no:cacheprovider server/tests/test_personal_sync.py server/tests/test_personal_sync_periods.py --tb=short
```

截至 2026-12-17，`test_personal_sync.py` 的 profile 历史协议专项为 36 项通过；此前基础协议与作息套件共 58 项通过。最近 Python 全回归为 661 passed、1 skipped。以上使用隔离测试库和虚构资料，不代表已部署或已完成真实设备双向同步验收。

Android `PersonalProfileSyncCodec` 已对完整 history 做严格编解码和 32 KiB 限界；来源覆盖也有本机显式稳定来源选择、完整历史预览和 owner/generation CAS 保存。但档案 outbox、档案同步/采用 UI、Worker、canonical ID 冲突流程和真实设备冲突验收尚未实现；来源覆盖尚未接入责任判断。服务器端点或客户端编解码器不代表档案双向同步已完成。

Android 接续实现的文件划分、迁移不变量和上线缺口见 [前端接续说明](personal-sync-android-next.md)。
