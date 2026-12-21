# 外部 API 总结适配器准备（2026-12-17）

这是免费网页音频试用失败后的 API 兜底，dispatcher 已接入显式配置工厂，默认关闭。未配置生产开关或凭据，没有读取真实密钥、调用真实 API、外发私人材料或部署。仅安装文件、导入类或构造 registry 不会发起网络请求。

## 已实现与启用边界

`server/providers/deepseek_summary.py` 的 `DeepSeekSummaryProvider` 实现现有 Provider 协议，仅接受 summarize 阶段的 `transcript.txt`。调用方必须显式提供密钥；适配器不读取环境、账号文件、私人聊天、本人档案或其他笔记。请求只含固定笔记提示与本次逐字稿，不外发本机路径、用户 ID、任务 ID 或内部幂等键。

固定请求为 `POST https://api.deepseek.com/chat/completions`，只用 Python 标准库 HTTPSConnection，不使用代理环境变量、重定向、SDK 自动重试或非公开接口。本切片只允许模型 `deepseek-flash`；当前官方 pricing HTML 明确映射 DeepSeek V4.1-Flash-1214。其他模型尚未纳入此切片，不根据历史示例推断兼容性。请求设置 `thinking: {type: disabled}`、`stream: false`、`max_tokens: 8192`。

输入限制是本适配器的 256 KiB 严格 UTF-8 文本限制，不改变项目音频、总存储和保留政策。不会截断输入；超过限制直接失败并保留逐字稿。响应原文限 512 KiB，输出限 128 KiB；只发布唯一 assistant choice 且 `finish_reason=stop` 的完整文本。输出因 length 截断、内容过滤、工具调用、空结果、坏 JSON、断连、超时、5xx 等均保留为 uncertain，不发布半份结果。此切片未实现长逐字稿分块、课程/会议类型路由或质量验收，不应据此宣布 1–3 小时录音总结已经通过。

默认总等待 120 秒，可设置范围 `(0, 180]` 秒，低于现有 5 分钟处理租约。连接阶段最多等待 20 秒，所有请求与接收均受总期限约束。同步调用到时关闭活动连接并返回 uncertain；若系统 DNS 解析晚到，后台守卫在发送前再次检查期限，阻止晚发 POST。显式连接一次后关闭 HTTPConnection.auto_open，防止到时关连接与发送之间的竞态重新连接。另持有 Connection: close 响应接管后的 socket，在慢速滴流时也能到时 shutdown。适配器本身只请求一次。未完成请求关闭后，供应商仍可能已受理或计费，因此不会自动重发。

400/401/402/403/404/405/413/422 返回固定 failed，重定向固定 failed，不暴露供应商响应。只有明确的 429 限流返回 retry，按 Retry-After 秒数或日期等待（1–3600 秒，缺省 60 秒）；现有调度器最多尝试三次。其他不明确状态均 uncertain。

## 显式配置与注册

`server.dispatcher.build_providers(settings)` 已接入 main，默认返回空字典。Settings 新增以下独立配置；只有显式开启 provider 才读取后三项环境值并构造 adapter，不通过“环境里恰有密钥”隐式启用：

| Settings 字段 | 环境变量 | 默认值与限制 |
|---|---|---|
| summary_provider | MEETING_SUMMARY_PROVIDER | 空关闭；启用值 deepseek |
| summary_api_key | MEETING_SUMMARY_API_KEY | 空；启用时必须非空且为无空白 ASCII，repr 隐藏 |
| summary_model | MEETING_SUMMARY_MODEL | deepseek-flash；本切片仅支持此值 |
| summary_timeout_seconds | MEETING_SUMMARY_TIMEOUT_SECONDS | 120；启用时必须为 `(0, 180]` 的有限秒数 |

provider 环境值去除前后空白并转为小写。空 provider 时不读取 key、model、timeout，即使这些环境值存在或错误也不启用服务。未知 provider、启用却无合法 key、非法 model/timeout 均以固定脱敏 ValueError 启动失败，不把配置原文写进异常。Settings 的直接构造同样校验已启用配置。启动日志只列出已启用阶段 none/summarize，处理异常日志不输出异常正文、请求或凭据。

程序内对应接线为：

```python
from server.dispatcher import build_providers

providers = build_providers(settings)
```

工厂只在显式启用时构造 DeepSeek 总结和 AssemblyAI 转写适配器。两阶段都已接入 config.py、dispatcher.py 与 main。只有明确 provider 开关才读取相应密钥与超时项，key 使用 repr=False 且不进入日志。真实凭据仍未提供，故生产环境没有启用。

官方没有提供 DeepSeek 总结按项目内部键查询提交结果的契约，因此 lookup(key) 返回空、poll(id) 不发请求。AssemblyAI 上传或创建请求结果未知时也不重复 POST。最近增加了外部未知结果的手动重试保护：到期但已有 provider task ID 时只恢复同一 ID 的 GET 轮询，到期仍无 ID 时返回 409 要求先对账；明确失败后重新提交仍需用户确认。提交时间窗仍可能产生供应商侧费用。适配器详见同目录 AssemblyAI 阶段记录。

## AssemblyAI 转写接入与未完成项

AssemblyAI 官方支持 `POST /v2/upload` 以 `application/octet-stream` 上传原始音频字节，返回 upload_url；再以 `POST /v2/transcript` 提交，并用 `GET /v2/transcript/{id}` 查询。这条链路不要求本服务器向公网公开音频。当前官方 submit schema 模型包括 assemblyai-stt-3-7 / universal-2，支持语言代码 zh。现阶段仅确认接口能力，没有账号、密钥、额度、中文质量、耗时或长音频真实验证。

当前实现分两个接口步骤。上传文件后将 upload_url 发给创建请求，取得 task ID 后先将该 ID 放回现有持久任务状态；其后只按 ID 查询。由于现有任务存储没有 upload URL 的独立持久字段，进程若在上传完成或创建 ID 保存前退出，可能产生无法在本地查询或清理的远端上传孤儿或未知计费。未知 ID 状态会停住，需要外部对账后人工处理。

DeepSeek 官方也有 `/v1/tools/asr`，但当前仅收 PCM WAV 或 Ogg Opus，单文件 8 MiB、120 秒；不适合作为当前 1–3 小时录音直接上传候选。没有为它擅自增加音频转换、切片、外发或原文合并流程。

双阶段通过本机假 HTTP 注册测试验证了上传、创建 ID、重建 provider、读取转写、同笔记总结。专项、设备全回归与真实试用之间仍有差距。当前生产尚未配置 provider key，未部署后台常驻服务，不能承诺个人电脑关闭后已经处理。

## 本轮已验证

Python test_provider_registry.py 最新专项 48 passed；DeepSeek adapter 57 passed；AssemblyAI adapter 114 passed；完整 tests 与 server/tests 回归 658 passed、1 skipped，耗时 128.48 秒。完整回归日志 tmp/regression-profile-clock-course-api-final.log。所有适配器请求只在绑定 127.0.0.1 的合成 HTTP 服务验证，没有向供应商发出认证请求。

## 公开官方依据

以下均于 2026-12-17 只读核实，没有调用计费 API：

- [DeepSeek Chat Completion schema](https://api-docs.deepseek.com/api/create-chat-completion/)
- [DeepSeek 当前模型与兼容性说明](https://api-docs.deepseek.com/quick_start/pricing/)
- [DeepSeek 官方错误码](https://api-docs.deepseek.com/quick_start/error_codes/)
- [DeepSeek ASR 限制](https://api-docs.deepseek.com/guides/asr/)
- [AssemblyAI 上传接口](https://www.assemblyai.com/docs/api-reference/files/upload)
- [AssemblyAI 转写提交 schema](https://www.assemblyai.com/docs/pre-recorded-audio/api-reference/transcripts/submit)
- [AssemblyAI 支持语言](https://www.assemblyai.com/docs/pre-recorded-audio/supported-languages)

验证仅使用合成文本与绑定 127.0.0.1 的假 HTTP 服务，覆盖请求范围、限长、HTTP 错误、限流、重定向、断连、接收截止、坏/截断结果、晚到连接、慢速滴流 socket 关闭、禁止自动重连、重启后不重提，以及现有 immutable transcript 发布链。原适配器专项 **57 passed，2.49 秒**。

新增 registry 专项覆盖默认关闭、仅有 key 不启用、不读取关闭项、构造零联网、固定脱敏校验、summary-only 不领取音频、工厂实际调度与启动脱敏日志。合并专项命令 `.venv/Scripts/python.exe -m pytest server/tests/test_provider_registry.py server/tests/test_deepseek_summary.py -q --tb=short` 最终 **84 passed，3.05 秒**（registry 27、adapter 57）。未运行项目全套。没有真实外部服务验收、生产发布或手机覆盖安装。
