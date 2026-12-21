# 开发进度与服务器实况核查

核查日期：2026-12-17。主要服务器采样为北京时间 03:39:57–03:41:46（UTC 2026-12-16 19:39:57 起）；随后补查服务和手机安装版本。全部为只读检查，本轮未构建、安装、部署、重启服务或更改配置。文档反映该时段快照，课表修复在其他开发工作中继续推进。

## 1. 开发状态：区分源码、构建、手机与线上

| 层级 | 核查结果 | 证据 |
| --- | --- | --- |
| Git | `main`，HEAD `2f5c0b6`，比 origin/main 领先 17 个提交 | `git status --short --branch`、`git log` |
| 未提交工作 | 0.4.8 原生企微扫码、0.4.9 课表、0.4.10–0.4.12 节次与网页识别修复等仍在工作区 | `git status`；不得 reset 或覆盖 |
| Android 源码 | 0.4.12 / versionCode 22 | `android/app/build.gradle.kts` |
| 0.4.12 测试 | 139 项：138 通过、1 跳过、0 失败/错误；跳过为 opt-in 联网扫码探测 | 现有 JVM XML 报告、`tmp/test-0412.log`；报告约 03:33:51，本轮未重跑 |
| 0.4.12 Release | 构建与 vital lint 成功；APK 32,012,668 字节，两个预览开关均 false | `tmp/build-0412-final.log`，03:38:33；output-metadata、生成的 release BuildConfig |
| 手机实装 | 0.4.11 / versionCode 21，lastUpdateTime 为 03:12:09；交接说明该次为门户调试候选 | ADB 只读 dumpsys package；未读取屏幕/学校会话，未安装或恢复包 |
| 线上 APK | 0.4.3 / versionCode 13，31,855,384 字节 | 服务器 `GET /api/v1/app/latest` 实查 |
| 线上后端 | 与当前本地 30 个非测试 Python 源文件中的 29 个逐字节一致，仅 `routers/agent_chat.py` 不同 | 双端 SHA-256 对照；没有下载数据库或用户文件 |

后端 `/health` 仍返回 `version=0.1.0`。源码 `server/config.py` 的版本默认值和 `server/__init__.py` 也为 0.1.0；它不能用于判断 Android 发布版本或全部后端功能。以文件指纹、接口和服务状态综合判断。历史交接中的“0.4.0 后端部署”是部署批次名称，不代表当前后端所有能力都停留在早期实现。

### 主要功能进度

- **录音/上传/笔记**：现有分片断点上传、持久 queued 任务、PC 预取转写和结果同步已存在；逐字稿就绪、待总结状态、带原稿哈希/基线保护的总结更新接口也已在服务器源码中。
- **网页总结**：当前仍是先转写，再由用户提交网页、导回回答；没有独立云端总结执行器和全自动总结队列。
- **课表界面**：七日等宽节次、连续课程合并、周次/日程/详情、作息编辑与冲突展示已经实现。
- **真实学校页面识别**：最新修复针对学校覆写 Array 的 some/filter/every 导致的 TypeError，生产脚本使用局部显式遍历。JS 测试源码已有 21 个场景，但本轮未取得最新 JS 执行成功日志，不将“用例存在”记为“全部通过”。识别→预览→确认保存→重开的真实完整流程仍待验收。
- **待办**：手机已有离线识别、每会话身份、提醒、改期及小组件；全局/会话身份尚未端云统一，待确认候选仍混入本人列表。
- **仍属方案**：公网普通用户入口、多用户资源隔离、常驻云 ASR、独立自动总结队列、课表云同步、按真实开录时间归课、统一个人档案和行动四类分流。

## 2. 服务器配置与资源

| 项目 | 本轮实测 |
| --- | --- |
| 系统 | Ubuntu 22.04.5 LTS，Linux 5.15.0-191-generic，x86_64，KVM |
| CPU | 2 vCPU，Intel Xeon Platinum；虚拟机呈现 1 core / 2 threads |
| 内存 | 1,821,278,208 字节，约 1.70 GiB / 1737 MiB；采样可用 800,182,272 字节，约 763 MiB |
| Swap | 约 2 GiB；已用约 248 MiB |
| 根盘 | 41,882,943,488 字节，约 39.0 GiB；可用约 25.1 GiB；df 占用 33% |
| CPU 负载 | load average 0.00 / 0.02 / 0.00；短采样较空闲，不能代表转写或浏览器峰值 |
| GPU | 未检测到计算 GPU；lspci 仅虚拟 Cirrus 显示设备，nvidia-smi 不存在 |
| 时钟 | Asia/Shanghai，NTP 开启且 NTPSynchronized=yes |
| 运行时 | Python 3.10.12、Node v22.23.3、Tailscale 1.104.5 |
| 应用依赖 | FastAPI 0.159.1、uvicorn 0.54.0、pydantic 2.14.1、python-multipart 0.0.32 |
| 转写环境 | 应用 venv 内没有 funasr、torch、faster-whisper、transformers；ffmpeg 可用 |
| 公网反向代理 | 未发现 Caddy、Nginx 或 cloudflared 可执行文件；Docker、阿里云 CLI 也不可用 |

历史审计记载为阿里云 2C2G（武汉）；本轮确认了实际 CPU/内存。对云元数据中地域、实例类型、网络类型三个非凭据字段的限时请求不可达，因此没有重新确认地域、实例 SKU、带宽/流量套餐、云安全组。没有请求云凭据元数据。

## 3. 同机运行服务

下表为 systemd MemoryCurrent，不是各服务的容量承诺；不同时间采样可能轻微波动。

| 服务 | 状态 | 当前内存约 | 配置上限 |
| --- | --- | --- | --- |
| meeting-notes | active / enabled，NRestarts=0 | 39.7 MiB | MemoryHigh 240 MiB，MemoryMax 300 MiB |
| meeting-wechat | active / enabled，NRestarts=0 | 197.6 MiB | MemoryHigh 440 MiB，MemoryMax 600 MiB，CPU 0.8 核 |
| meeting-wechat-inbox | active / enabled，NRestarts=0 | 15.0 MiB | 100 MiB |
| tailscaled | active / enabled，NRestarts=0 | 38.6 MiB | 未设置服务内存上限 |
| napcat | active / enabled，NRestarts=0 | 285.8 MiB | MemoryHigh 900 MiB，MemoryMax 1200 MiB |
| yunzai | active / enabled，NRestarts=0 | 274.9 MiB | 900 MiB |
| mihomo | active / enabled，NRestarts=0 | 38.2 MiB | 300 MiB |
| redis-server | active / enabled，NRestarts=0 | 20.3 MiB | 未设置 systemd MemoryMax |

旧记录中的 koishi.service 当前为 not-found/inactive。不能继续按“仅 API + Tailscale”估算服务器余量，也不能把各服务独立 MemoryMax 相加当成机器可提供的内存。微信补采 active 仍不代表已验证登录或通知覆盖；本轮未查看登录内容。

meeting-notes 已从 2026-12-15 10:58:18 持续运行，开机自启。音频清理定时器 active/enabled，最近触发 12-16 04:34:25，下次为 12-17 04:39:23（均北京时间，采样时状态）。

## 4. 网络入口与代理

- API 仍仅监听 `127.0.0.1:8000`。Tailscale Serve 将 tailnet 内的 HTTPS 443 转发到该端口；Tailscale 自身为 Running、Online，health 列表为空。
- UFW active，默认拒绝入站，目前放行 SSH 22/tcp 和 Tailscale 41641/udp（含 IPv6）。没有普通公网 HTTPS 的 80/443 放行规则；本轮未查询云安全组或改变监听。
- 服务器另有 Mihomo 网络代理，7890 与管理口 9090 均监听回环；Redis 6379、NapCat 的 6099/3000 等也在回环。云崽 2536 监听全网卡，但 UFW 没有对应放行规则；仅凭主机监听不能推断公网可达。
- 本机执行显式 `--noproxy '*'` 的 HTTPS `/health` 请求成功，证明本次经过 Tailscale 的 API 请求无需额外 HTTP 代理。它不能证明历史所有连接都不依赖代理，也未检查 Tailscale 控制链路或其他出网服务的依赖。
- “PC 计算代理”“Tailscale 网络”“Mihomo 出网代理”是不同组件。用户所述每次手动启动的具体组件与触发原因，本轮没有定位，不能混为同一问题。

## 5. 存储与任务状态（只看汇总）

| 指标 | 本轮实测 |
| --- | --- |
| 应用代码与 venv | 约 88 MiB |
| 项目数据总量 | 约 410 MiB |
| 音频目录 | 约 328 MiB |
| 笔记目录 | 约 13 MiB |
| 备份目录 | 约 37 MiB |
| 已发布 APK 目录 | 约 30 MiB |
| 录音任务 | done 31，queued 4，leased 0 |
| 录音记录 | done 31，uploaded 4 |
| 笔记 | ready 31 |
| 聊天批次 | done 47，failed 25 |
| 数据库 | user_version=2，15 个表 |

`/health` 为 ok、db=ok。数据库以 mode=ro 连接，仅查询各状态数量，不读录音标题、逐字稿、消息正文、待办内容或设备令牌。25 个失败聊天批次是累计状态，尚未核查发生时间及原因，不将其解释为当前持续故障。

分片 8 MiB、最大上传 2 GiB、音频 5 GiB/30 天、任务租约 900 秒/3 次重试是当前源码默认值；本轮没有读取服务环境文件，所以不将默认值写成已确认的运行时覆盖配置。

## 6. 本机计算代理状态

Windows 已注册三个 MeetingNotes 计划任务：

- ChatAgent：Running。
- NotifyListener：Running。
- CloudAgent：Ready，最近一次在 03:11:09 执行，结果为 0；采样下次为 03:41:08。

所以当前并非完全没有自动启动机制。任务正在运行不等于连接或推理正常；退出码 0 也可能意味着按空闲/电源条件跳过。4 个 queued 任务的等待原因仍需单独诊断，本轮未强制领取、重试或处理任何真实录音。

## 7. 对后续方案的约束

1. 现有机器的 API 控制面工作正常，且已有结果/文件/任务基础，迁移可复用。
2. 这台机器是多服务共用的小内存服务器，当前也没有应用转写依赖或计算 GPU。不能直接承诺把多人 ASR 与常驻浏览器一起搬过来仍满足稳定性和处理时效；需要分开测算控制面、转写算力与总结执行器。
3. 服务端先转写就绪/后更新总结的源码接口已经存在；需要新增的是持续在线的计算执行与独立总结调度，不应将已存在接口重复规划为从零开发。
4. 当前公网用户入口、用户隔离、课表云同步和统一个人档案仍未实现。后续设计继续以本轮实测为基线，不因服务健康就视为具备多用户上线条件。
5. 下一步诊断可分别处理 4 条排队录音的等待原因、所指手动代理组件、免费网页无人值守可行性及云转写成本。当前尚未授权或执行真实材料外发、付费接入或服务器改造。

核查脚本位于忽略目录 `tmp/server-config-readonly-20261217.sh` 与 `tmp/server-config-followup-readonly-20261217.sh`，只运行系统状态、源码哈希与只读汇总。未查看 SSH 目标凭据文件、网页凭据、应用环境文件或其他项目配置内容。
