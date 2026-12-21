# 整学期原子发布协议

本协议为已确认的完整学期提供一次提交和不可变读取边界。它与 `/api/v1/personal-sync` 的单对象协议独立，命名空间为 `semester-publications`。发布不创建、修改或删除 `personal_objects`，也不推进单对象同步游标。**这里的 course ID 不能直接用于旧 `profile.course_ids`**；未来关联需要单独设计，当前不双写或推测关联。

所有接口通过现有 device Bearer 认证确定 owner，手机与同账号 PC 可访问；账号会话、独立 worker 凭据及其他账号设备不能借 ID 访问。服务器、owner、semester ID、publication revision 共同标识一个快照。

## 发布完整快照

`POST /api/v1/personal-semesters/{semester_id}/publications`

```json
{
  "operation_id": "publish-unique-operation",
  "expected_revision": 0,
  "confirmed": true,
  "semester": {
    "title": "已确认学期",
    "monday": "2026-12-14",
    "weeks": 16,
    "timezone": "Asia/Shanghai",
    "periods": []
  },
  "courses": [
    {"object_id": "course-1", "data": {"semester_id": "term-1", "title": "已确认课程", "teacher": ""}}
  ],
  "lessons": [
    {"object_id": "lesson-1", "data": {"semester_id": "term-1", "course_id": "course-1", "date": "2026-12-17", "week": 1, "period_start": 1, "period_end": 2}}
  ]
}
```

示例路径的 semester ID 为 `term-1`。ID 与 operation ID 沿用 1–100 字符 ASCII `[A-Za-z0-9][A-Za-z0-9._:-]*`。`expected_revision` 是该 owner、该学期的最新**发布修订**，首次为 0；它不是单对象修订，也不是账号同步水位。修订最大值为 JavaScript 安全整数 `2^53-1`。

原始 HTTP body 在 JSON 解析前按实际流累计限制为 **2 MiB UTF-8 字节**，同时检查 Content-Length；规范化后的请求也不得超过 2 MiB。courses、lessons 各最多 5000 条，字节限制可能先达到；允许空集合明确表达空学期。此边界仅适用于新接口，不改变录音上传、容量、保留期或备份配置。

复用现有 `SemesterData`、`CourseData`、`LessonData` 的严格字段、日期、周次、UTC/节次及 IANA 时区校验：只接收已确认结构，不接收学校 cookie、会话或未知字段。每类集合内 ID 必须唯一；所有成员的 semester_id 必须等于路径 ID，lesson 必须引用当前快照内的 course，日期和周次须落在当前学期。无作息的节次课仍可发布，不伪造钟点。

这不是字节无损存档：文本首尾空白会被现有 ConfirmedData 规则去掉，默认字段会补齐，UTC 表达会规范化，列表顺序保留。标题长度按 Unicode code point 计算，最多 200 个；200 个非 BMP emoji 合法。

成功为 `200 {"applied":true,"snapshot": ...}`。成功修订严格等于原请求的 `expected_revision + 1`，持久回执重放也保留原值；不是大于预期值即可。snapshot 字段：

- `namespace: "semester-publications"`、`personal_sync_linked: false`。
- `semester_id`、`revision`、`created_at`、`operation_id`、`etag`。
- `semester`、`courses`、`lessons`，结构与请求相同，已规范化。
- `manifest: {revision_scope:"publication",course_count,lesson_count,members:[{kind,object_id,revision}]}`。members 包含 semester 成员及全部 course/lesson 成员，每个 revision 都等于本次发布 revision，不能当作 personal-sync item revision。

etag 是移除 etag 字段后整个 snapshot 的 canonical JSON（UTF-8、sort_keys、ensure_ascii=False、紧凑分隔符）的 SHA-256 小写 64 位十六进制。HTTP `ETag` 头为加双引号后的该值；当前没有条件 GET/304 协议。规范化请求至多 2 MiB，加上 manifest 的完整响应小于 4 MiB，客户端仍应限制读取大小并校验结构。

## CAS、幂等和事务

operation ID 在 publication 命名空间内按 owner 唯一，路径 semester ID 与全部规范化请求字段均进入 request hash。相同 ID、相同请求永久返回原来的成功快照或原来的显式 409；同 ID 不同内容返回 `409 {error:"operation_id_reused",message:固定提示}`，不会替换已有回执。超时后使用原 ID 和不可变请求重试。

CAS 失败返回 `409 {error:"revision_conflict",current:Header或null,server_revision:该学期最新发布修订}`，并持久保存该结果；有 Header 时 server_revision 必须与其 revision 相等，没有发布时为 null/0。修订耗尽返回同结构的 `revision_exhausted`，Header 和修订必须为最大值。此处不是个人对象协议的全局水位。冲突解决后需新 operation ID，不能修改旧请求后重用。

请求校验、大 JSON 序列化、manifest 和 hash 在写事务外准备。短 `BEGIN IMMEDIATE` 内重新检查回执和学期修订，原子插入完整 snapshot 与回执；并发相同期望修订只允许一个新发布，同操作并发重试读取同一个已提交快照。失败事务不会留下可读取的半份学期。该保证针对 SQLite 进程/事务一致性；沿用当前 WAL/synchronous 配置，不扩大为突然断电耐久性承诺。

## 读取与跨设备发现

`GET /api/v1/personal-semesters/{semester_id}` 返回最新已提交 snapshot 本体。`GET /api/v1/personal-semesters/{semester_id}/publications/{revision}` 返回指定不可变历史，未知或其他 owner 的 ID 一律 404。

快照本身是完整、独立的已发布版本；后续旧 personal-sync 单对象变化不会使它变成所谓“完整最新对象图”。返回中的 namespace 和 `personal_sync_linked:false` 明确这一边界，不计算两套独立数据之间的 stale，也不从单对象数据拼接新快照。较新的 publication 会替换 latest 指向，但旧 publication、过时成员和原 ID 均保留；本轮不做清理。

`GET /api/v1/personal-semesters?limit=100&cursor=...` 返回：

```json
{"items":[{"semester_id":"term-1","revision":1,"title":"已确认学期","updated_at":"...","course_count":1,"lesson_count":1}],"next_cursor":null,"complete":true}
```

limit 为 1–100，未提供默认 100。首个请求固定当前 owner 的 publication sequence 上界；后页仍读取该上界当时每学期的最后一次发布，按 publication sequence 排序。同一轮中途新增的学期或更新不混入，重新从无 cursor 开始的新一轮可发现。`updated_at` 即该发布的 created_at。列表 revision 仍为各学期自己的 revision，不暴露账号水位，也没有 checkpoint 字段。

完整读取必须继续到 `next_cursor:null/complete:true`，不能静默截取第一页。opaque cursor 绑定 owner 与固定范围，非法、跨 owner、超出当前库范围返回固定 400；它不是认证凭据或签名令牌，认证和所有 SQL 仍独立限定当前 owner。列表得到某版 Header 后需要同版预览时，应 GET 指定 revision；直接 GET latest 可能已是后来的完整发布。

请求 body、路径和 query 校验失败均返回固定安全文本，不回显输入或 Pydantic context。401 不清空本机待办；400/422 应保留原稿并要求修复/核对，不无限生成新操作 ID。

## 本轮验证边界

`server/tests/test_personal_semesters.py` 使用隔离临时 SQLite 与合成课表，覆盖 CAS/同操作并发、持久成功与 409 回执、事务回滚、未提交读取隔离、owner 和游标隔离、固定边界分页、成员引用/数量、原始流和规范化大小、emoji 标题、错误脱敏及旧协议不双写。具体运行结果以本轮开发交接为准。未部署、未接触真实数据，Android 真实跨设备发布与导入仍需另行验收。
