# P4 授时与组织场景验证补充（2026-12-18）

主代理负责授时采集、归类和档案主实现；本记录为 notes_features 补充的服务端场景测试、修复与实测，不代表手机、生产 NTP 或外部模型通过。

已验证：

- `test_recording_clock.py` 合成签名证明覆盖设备快 5 分钟、真实暂停区间、次日上传不改历史、签名篡改、owner/device 越权、空签名密钥、回执过期、设备重启、设备时钟跳变、音频和墙钟时长不一致。授时端点仅手机可用；NTP 未确认明确 503，未认证 401，其他设备 403。
- 回执消费增加 Timeline schema 复核、精确整数负载和 boot_id 绑定。Android 需把同次回执 boot_id 写入 clock_anchor，旧缺 boot 的轨迹保留但不提升为可信自动归类。误差是服务端 NTP 状态与 RTT/漂移政策上界，不等同精密 UTC 验证。
- `test_organization.py` 覆盖唯一课程、会议优先、内容未知、无课表、冲突课次、跨课覆盖不足、暂停内课程不误算、未知时间、UTC 与本地日跨日、课次独立时区、DST 歧义/缺失、最新完整发布胜出、正文课程名冲突、人工锁不被内容和课表更新覆盖、CAS 和账号隔离。
- 自建档案测试覆盖创建幂等、编辑、三类资料引用与移除、列表、修订冲突、跨 owner 读写与引用、删除档案不删除原录音/笔记/待办。

测试暴露并已修复：

- 档案编辑共享创建时的文本校验，空白和控制字符输入在请求校验阶段返回 422，保持原修订；此前路由内部构造模型导致未捕获异常。
- 未知时间课次按该课次本地日与全部录音实际区间判断，UTC 跨日不漏报冲突；按课次显式时区解析节次，否则使用学期时区。
- 直接引用、假设、否定语句和泛指“会议议程”不单独构成实际会议证据。仍使用保守中文启发式，无法识别所有语言或隐含场景；未知归未分类，可人工锁定。
- 归类变更同步更新笔记类型和 updated_at；引用删除类型受 Literal 约束。

实际运行：授时+轨迹先 22 passed；组织+授时+轨迹修复后 42 passed；追加独立时区与内容冲突后，与 P6/导入/正文修订联合专项 **84 passed**。命令：

~~~powershell
& './.venv/Scripts/python.exe' -m pytest server/tests/test_organization.py server/tests/test_recording_clock.py server/tests/test_timeline_sync.py server/tests/test_note_enhancements.py server/tests/test_note_import.py server/tests/test_metadata_revision.py server/tests/test_summary_revision.py -q --tb=short
~~~

待主代理：统一 Android 构建与 JVM/设备验证；核对生产 NTP 策略；真实课表/录音、改时/重启/延迟上传和双设备修改需另行验收。未对私人资料或外部 AI 发请求。

已提醒的后续边界：当前课表发布路由尚未主动重算已有未锁录音；首次结果发布有课表时会自动归类。补发/更新课表后已有未分类的安全重算，应由主线提供显式入口或异步队列，不能把未实现的触发计为完成。人工锁已测不会受重算覆盖。
