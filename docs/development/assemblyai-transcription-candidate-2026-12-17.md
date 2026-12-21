# AssemblyAI 转写候选切片（2026-12-17）

本切片新增公开 HTTP 协议候选适配器，后续已接入显式配置和 dispatcher registry，默认关闭。没有读取真实密钥、调用真实外部 API、上传用户材料、部署或安装手机。这里只验证合成材料和本机假 HTTP 服务，不宣称整套长录音生产链已经贯通。

## 接口与范围

新增类为 server/providers/assemblyai_transcription.py 中的 AssemblyAITranscriptionProvider(api_key, request_timeout=120)，name 为 assemblyai-transcribe-v1。实现现有 submit / poll / lookup 协议，submit 仅接受 transcribe 阶段。不读环境变量、账号文件、聊天、本人档案或其他笔记；构造对象不联网。

`Settings` 已有 `transcription_provider`、`transcription_api_key`（repr隐藏）、`transcription_timeout_seconds`。仅明确 `MEETING_TRANSCRIPTION_PROVIDER=assemblyai` 才读取 `MEETING_TRANSCRIPTION_API_KEY` 与 `MEETING_TRANSCRIPTION_TIMEOUT_SECONDS`（默认120）；provider关闭时不读可选值、不构造adapter，只有key存在不会启用。无效配置固定脱敏 fail fast。`build_providers` 可独立开启转写、总结或两者，构造零联网；未改变部署 unit 或生产环境。

registry合成往返已覆盖双服务：上传→创建ID→重建dispatcher/provider→按持久ID查询→逐字稿先可读→总结→同笔记更新，只有一次上传、一次创建和一次总结。不是实网验证。

使用官方美国 API 的固定主机 api.assemblyai.com：

1. POST /v2/upload：Content-Type: application/octet-stream，以已知 Content-Length 直接发送音频字节。每次最多读入 64 KiB，不把整段音频加载进内存，也不传文件名、用户信息或内部幂等键。
2. 校验返回 upload_url 后，POST /v2/transcript：只发送 audio_url、speech_models: [assemblyai-stt-3-7]、language_code: zh、language_detection: false。不请求额外总结、情感分析或其他附加 AI 功能。
3. 取得合法转写 ID 后，先返回 waiting(task_id=...)，由现有事务持久化该 ID。完成内容也不直接从创建响应发布，统一留给下一次 GET /v2/transcript/{id} 读取。

Authorization 值为显式提供的裸 API key。TLS 使用 Python 默认验证，禁用 HTTPConnection 自动重新连接，不读取代理环境变量，不跟随重定向，不使用非公开端点、SDK 或自动 POST 重试。

本候选严格接受 https://cdn.assemblyai.com/upload/ 后接 8–256 位字母、数字、下划线或短横线的上传 URL，无端口、账号、查询、片段或空白；这对应当前官方示例。该 URL 只作为 JSON 送回固定官方 API，本机从不访问它。若供应商以后返回其他合法形状，本候选会停在 uncertain，必须核实后再扩展，不能直接放开任意 URL。

转写 ID 仅接受 8–128 位路径安全 ASCII 字母、数字、下划线或短横线，首位必须为字母或数字。每次 GET 返回的 JSON id 必须与请求一致。这个限制基于当前公开 ID 示例，是候选的保守限制，不声称供应商将来永不改变形状。

## 持久化与计费边界

现有框架只能保存一个 provider_task_id，不能在上传后、创建前保存 upload_url 和上传回执。处理方式为保守停住，而非伪造幂等保证：

- 上传或创建超时、断连、5xx、429、异常 JSON、无合法 URL/ID、响应过大或文件在上传中改变，都返回 uncertain，不再次上传或创建。429 也不映射为整体 retry，避免已完成上传后自动重走整条链。
- lookup(内部幂等键) 只返回 None，不请求网络。重启后未知创建结果仍为 uncertain，不以音频哈希或内部键猜测供应商幂等能力。
- 若上传已受理但进程崩溃，远端可能留下本机无法列举或清理的上传资源。若创建已受理、ID 还未持久化就崩溃，远端可能已运行或计费，本机仍停 uncertain。这两个窗口没有自动恢复能力。
- 已持久化有效 ID 后，queued / processing 返回 waiting；临时网络失败、429、401/403/404、重定向、坏响应或不一致结果也保 waiting 同一 ID，后续仅 GET。供应商明确 JSON status=error 才返回固定失败；不保存原始 error 文本。完成时必须 status=completed、ID 一致、text 为非空 UTF-8 文本且无矛盾 error，才发布逐字稿。
- 七天 deadline 最终会将持续 waiting / uncertain 标为失败。后续已修复两个已接入供应商的重试：到期且有持久任务ID时恢复waiting查询，保留ID、幂等键、attempt和次数；到期但无ID时返回409要求对账，不再创建。状态仅返回 retry_mode，不暴露远端ID。明确失败后的新请求仍可能计费，Android增加二次确认。没有人工补录ID或供应商查询后台，不得把uncertain改成queued/retry。
- 本地取消仍只阻止本地发布，没有远端取消或删除请求；供应商任务可能继续运行。供应商远端音频/结果的保留、删除和费用政策需要账号接入阶段另行核对，不能等同于本服务器现有存储策略。

创建请求明确被 400/401/402/403/404/405/413/415/422 或重定向拒绝时，返回固定失败，不读错误正文。GET 的 HTTP 拒绝不会冒充远端任务终态：现有手工重试会清 ID，因此保留 ID 等待修复配置或对账更安全。API key、供应商响应正文、URL、逐字稿和异常文字均不进入日志或固定 error_code。

## 大小、期限与待验证项

候选输入上限 512 MiB，上传分块 64 KiB；上传与创建回执各限 64 KiB；GET JSON 上限 16 MiB，最终转写文本上限 2 MiB。超限不会截断或发布部分内容。这些只是适配器接入限制，不改变项目音频上传总政策、容量、备份和保留期。

一个 submit 的上传和创建共用总预算，默认 120 秒，可设为 (0, 180] 秒，低于现有 5 分钟租约。poll 也有同样总预算。连接阶段最多 20 秒，并额外以总期限守卫关闭 socket，包含 Connection: close 转交给响应的 socket；慢速滴流不会无限延长等待。DNS 连接若晚到，守卫会在发送前阻止请求，禁止到时关连接后 auto_open 重新连接。已经送达供应商的请求仍可能执行，关闭本机连接不代表撤销。

源文件必须是非空普通文件；打开及上传完成后复核 inode、设备、大小和修改时间。它沿用现有调度层对服务器录音文件的信任，未新增对录音的哈希重算或音频转码。不是录音格式、中文质量或大音频吞吐已经验证的证明。

尚未验证真实账号/API 权限、额度、地区访问、中文实际质量、音频容器支持、1–3 小时耗时、共用峰值、512 MiB 以内上传是否能在总期限内完成、供应商保留/清理、异常对账和成本。转写候选的 2 MiB 文本上限也大于现有总结适配器 256 KiB 输入上限，长稿可能只完成转写；没有静默分块或放宽总结限制。

## 官方只读依据

以下官方页面于 2026-12-17 重新核对，未向 API 发认证请求：

- [Upload a media file](https://www.assemblyai.com/docs/api-reference/files/upload)：POST /v2/upload、application/octet-stream、upload_url、裸 Authorization。
- [Submit a transcript](https://www.assemblyai.com/docs/api-reference/transcripts/submit)：audio_url、speech_models、assemblyai-stt-3-7、language_code、language_detection。
- [Get a transcript](https://www.assemblyai.com/docs/api-reference/transcripts/get)：按 ID GET，completed 后读取结果；官方按 API key 与任务组合限制为每分钟 60 次，本候选正常间隔 15 秒。
- [Supported languages](https://www.assemblyai.com/docs/pre-recorded-audio/supported-languages)：Mandarin / Chinese 的语言代码为 zh。

## 本机核验

专项使用绑定 127.0.0.1 的假 HTTP 服务与合成字节，覆盖流式读取、公开请求映射、URL/ID 校验、错误脱敏、零自动重提、两步总期限、慢速响应关闭、晚到连接、禁止重连、上传中源文件改变、重启后 GET 与丢失 ID 后 uncertain；不包含真实供应商验收。命令为 .venv/Scripts/python.exe -m pytest server/tests/test_assemblyai_transcription.py -q --tb=short，最终 **114 passed，5.18 秒**。未运行完整项目回归。
