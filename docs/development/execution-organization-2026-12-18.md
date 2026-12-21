# 归类显式类型与课表发布后重算（2026-12-18）

范围：`server/organization.py`、`server/personal_semesters.py`、`server/dispatcher.py` 与 `server/tests/test_organization.py`。保留已有草稿并补全验证；未修改 `db.py`、`schemas.py`，未运行生产任务或读取私人录音。旧 `NEXT_SESSION.md` 在接手前已删除，维持原状态。

## 已实现

- 人工锁优先。未锁录音尊重上传时显式 `meeting` / `course`；显式课程在正文或时刻不足时保留课程类型，课次引用为空，不编造对应课程。自动场景的测试上传明确使用 `content_type=auto`。原完整 cloud_agent HTTP 测试仍断言显式会议类型。
- 每次成功的新不可变学期发布在发布事务内，对该 owner 已有笔记的录音写入持久 `classification_rechecks`。使用发布 sequence 作为代际，重新扫描已完成和待重试项目；冲突、移除课次和新发布可以更新旧的未锁归类。成功请求重放或修订冲突不重置队列；回执失败时发布与队列一起回滚。
- 组织初始化建立重算表；学期模块独立初始化也建立兼容表，保证不经完整 HTTP app 初始化的独立发布路径可用。dispatcher 每轮处理默认最多 8 项，上限 50 项，不依赖外部模型 provider 开启。完成即删除该代际队列项，中断或重启保留其余进度。
- 只在后台读取 `transcript.txt`，缺失时兼容 `transcript.md`。正文读取和两次 SHA 校验均在 SQLite 写事务外，读取前后复核文件身份、大小和时间元数据，大小上限复用结果文件政策。写入前复核 owner、完整 recording / job / note 快照（含目录、manual_revision、updated_at）、录音轨迹、队列代际和文件状态；人工锁在实际保存函数内再次生效。
- 缺失正文、版本或文件变化保留队列项，固定错误码与 60 秒重试时间，不输出原文。失败项目延后，让其他可用项目继续；新发布立即重置其重试资格。

## 已验证

- 接手时组织、学期发布和 cloud_agent 回归：64 passed（47.54 秒）。
- 增加正文 / note manual_revision / 目录 / 录音 SHA / job 版本 / timeline / owner 变化，写事务外读取断言，旧 md 读稿期间出现新 txt，读稿期间人工锁、新发布代际、分批重启恢复、缺失文件无新发布恢复、请求重放 / 冲突 / 事务回滚等测试。追加人工锁优先于显式 meeting/course 两例。
- 最终联合专项 **171 passed（69.48 秒）**：

~~~powershell
& './.venv/Scripts/python.exe' -m pytest server/tests/test_organization.py server/tests/test_personal_semesters.py server/tests/test_cloud_agent.py server/tests/test_processing.py server/tests/test_metadata_revision.py server/tests/test_summary_revision.py server/tests/test_recording_clock.py server/tests/test_provider_registry.py -q --tb=short
~~~

- 本模块路径 `git diff --check` 无错误。整个工作区检查仅有既有 LF/CRLF 提示。

## 待验证与下一步

- 主线运行 Python 全套，并把本模块变更纳入最终部署和 dispatcher 服务验收；本记录不代表已部署或全套通过。
- 正文 SHA 在写锁前复核，事务内只做文件身份 / 元数据检查及 DB 版本检查；遵循现有已发布笔记目录不可变、修订切换目录指针的存储契约，不为外部直接原地篡改文件提供跨 SQLite / 文件系统原子性。
- 内容判定仍为保守中文规则；真实长录音、外部模型、生产授时和双设备体验需主线另行验收。

## 主线最终集成结果（2026-12-18）

以上专项与“等待主线”描述保留为历史；最终结果以 [主执行记录](EXECUTION_2026-12-18.md) 和 [日期版交接](NEXT_SESSION_2026-12-18.md) 为准。本模块末次变更已纳入最终Python全套 **874通过/3平台跳过**；Android JVM708通过/1条件跳过，Release与完整lint通过，隔离模拟器回放通过。

最终65文件包逐字节匹配当前产品源码，已部署至 `20261218-final`；API与dispatcher active/enabled。最新公网合成实际验证运行dispatcher清空本次课表发布持久归类重算、人工锁不变、档案三类引用/跨设备/CAS/删除不删原资料/跨owner拒绝、授时receipt和上传完成。服务重启前后40表指纹一致，220文件/40表备份恢复校验通过，公网合成数据已清理。

真实长录音归类质量、外部provider、真实双设备体验及整机重启仍待验收；生产授时接口合成通过不等于实际手机时钟环境全覆盖。已发布目录不可变契约、保守内容规则、档案最近200项/离线只读缓存与本地人工锁阻塞complete的限制保持，相关阈值和冲突策略待集中审核。
