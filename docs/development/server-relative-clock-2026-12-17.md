# 设备与服务器相对时间测量

2026-12-17。本阶段提供显式测量的服务端协议、纯 Kotlin 模型、独立传输及设置对话框；服务端 main 已注册 /api/v1/clock，设置页已接入显式测量入口。没有修改系统时间、历史录音、旧课表解释或提醒计划，没有部署或真实设备验收。

统一验证：Android clock 模型与传输共 32 项 JVM、服务端 clock 17 项均通过。Python 全套 658 passed、1 skipped，日志 tmp/regression-profile-clock-course-api-final.log；Android 首轮全套 601 项中 600 通过、1 跳过，Release/vital lint 通过，日志 tmp/build-profile-clock-course-api-final.log。随后后台发布切片的全套结果以 NEXT_SESSION 为准。

## 协议与可信边界

`GET /api/v1/clock?probe_id=<随机标识>` 要求有效设备凭据。probe 是每次新生成的 16–64 位 ASCII `[A-Za-z0-9_-]`，不能使用个人资料或录音 ID。服务端在认证及格式检查后读取一次系统墙钟毫秒，并原样返回 probe、协议版本 1、`clock_source=server_system_wall`、`utc_verified=false`。响应及认证/格式拒绝均带 `Cache-Control: no-store`、`Pragma: no-cache`、`Vary: Authorization`；错误不回显非法 probe。nonce 仍须客户端逐次核对，缓存头本身不构成新鲜度证明。

服务器系统时间的外部授时状态没有被验证。offset 上下界和 uncertainty 只描述相对这个时钟的工程估计，**不是实际 UTC 的误差界**；服务器自身跳时、失准或被篡改均不在此测量能够证明的范围。HTTPS/现有可信连接配置由传输层负责。

## 算法与拒用条件

请求发出和响应接收时分别捕获设备墙钟、`elapsedRealtime` 与本次启动身份。RTT 使用单调时间，包含网络、认证和服务器处理延迟。只知道服务端采样位于请求与响应之间，故接收瞬间的服务器区间为 `[sample, sample + RTT]`，两端再扩展 1 ms 截断余量及已观察到的设备墙钟/单调计时差；不假定上下行对称。

RTT 大于 3 秒、设备墙钟与单调计时差大于 100 ms、启动身份变化、单调倒退、协议/来源不符、nonce 不符及算术溢出均拒用。相对时间估计只可从接收时刻向后推算，最多保留 5 分钟，投影随单调年龄增加每秒 1 ms 的工程漂移余量。5 分钟和漂移余量属于保守使用策略，不代表硬件授时精度承诺。估计时再次核对账号/服务器 scope、启动身份、单调年龄及墙钟变化。所有值保留测量时刻、RTT、年龄和不确定度。

样本仅保存在内存，重启应用后应重新测量；启动身份必须每次系统重启后变化，无法取得可靠身份时应拒绝测量。会话变化后不得应用旧响应。此 API 没有接受任意历史时间转换的入口；录音时间线原始读数与已保存时间保持原样。不能把一次新的偏差套用到旧录音。

当前 Android 对话框每次捕获独立传输时生成一个随机内存实例身份；进程死亡或系统重启后原样本不可能存活。窗口关闭即清样本并取消请求。开窗只捕获本机连接资料，每次点击“开始测量”或“重新测量”发送一个新 UUID probe，不自动重试、跟随重定向或使用 HTTP 缓存；最多读取 4 KiB 回执，非 200 和解码错误只显示固定文案。请求前、网络写入前、接收后及发布结果时均核对捕获的服务器、owner、设备和凭据；结果提交与配对变更共用 settings 锁。界面每秒仅本机检查当前会话和读数年龄，不进行轮询请求。

## 文件与验证安排

- `server/routers/clock.py`：隔离路由，已在 main 注册到 `/api/v1`。
- `android/.../data/ServerClockCalibration.kt`：纯计算、DTO 与固定拒用原因，无 Android 依赖、自动联网或落盘。
- `android/.../data/ServerClockTransport.kt`：独立捕获会话、显式单次 HTTP 请求和可取消传输，不借用录音或个人同步请求。
- `android/.../ui/ServerClockDialog.kt`：显式测量入口、RTT、偏差上下界、相对余量、设备测量时刻与 5 分钟新鲜度。
- `server/tests/test_clock.py`：认证撤销/账号禁用/403、脱敏格式拒绝、nonce 边界、时刻和缓存头。
- `android/.../data/ServerClockCalibrationTest.kt`：区间覆盖、RTT、墙钟前后跳、单调倒退、重启、owner、过期、历史拒用及溢出。
- `android/.../data/ServerClockTransportTest.kt`：合成 HTTP/计时、会话变化前中后拒用、nonce 新鲜度、固定错误、回执边界、取消和原子会话锁；无真实网络。

本文件初建时以上为待执行安排；现已完成上述本机统一验证。实际服务器授时状态、手机网络测量和对话框操作仍未验收，当前结果不等于可信 UTC 证据。
