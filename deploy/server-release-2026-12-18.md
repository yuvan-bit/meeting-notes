# 2026-12-18 服务器发布与恢复

本文件是当前安装的运维步骤；当前状态及验证边界见[详细交接](../docs/development/HANDOFF_2026-12-18.md)，按时间的证据见[执行记录](../docs/development/EXECUTION_2026-12-18.md)。操作不需要把凭据写进脚本、仓库或交接。下文合成测试与latest26终检是历史时点，不能代替最新真实长录音和code28证据。

## 布局

- 域名目标入口：`https://lingxuapp.asia/meeting`。根域名 A 记录已添加为 `8.148.8.55`，权威 DNS 与公共解析器均已确认；当前 IP HTTPS 健康路径可严格校验并返回 200，但带 `lingxuapp.asia` SNI 的 TLS 握手被服务器重置。完成域名 Nginx/证书配置并通过严格 TLS 健康检查前，不要把此目标作为可用入口发布。
- API：`127.0.0.1:8000`，Nginx 现有 HTTPS server 中引入 `deploy/nginx-meeting-location.conf`。保留根站 Basic Auth 和原站文件；仅应用前缀关闭站点 Basic Auth，业务仍使用设备/账号鉴权。
- 当前程序：`/opt/meeting-notes` 指向 `/opt/meeting-notes-candidates/20261218-responseslocal2`；程序 root 管理、服务以 `meeting` 运行。旧候选均保留。
- 数据：`/var/lib/meeting-notes`；配置：`/etc/meeting-notes.env`，权限按现有安装保持，不能输出其内容。
- 常驻单元：`meeting-notes.service`、`meeting-notes-dispatcher.service`；保留 `meeting-notes-cleanup.timer`。API 每小时独立执行私有图片孤立回收，即使聊天关闭也运行。
- 当前证书对应历史入口，不覆盖新域名；`snap.certbot.renew.timer` 和旧续期 hook 的历史状态不代表新域名证书已签发。新域名需单独签发并用严格 TLS 验证。

## 新版本准备

1. 本机完成 Python/Android 回归；只打包 `server/` 产品源码与 `deploy/` 所需文件，不包含本地数据、密钥、测试输出或 venv。保存包 SHA256，并逐文件比对打包内容与最终源码。
2. 上传至服务器临时目录；建立全新 `/opt/meeting-notes-candidates/<release>` 和独立 venv，不修改活动候选。按 `deploy/server-requirements.lock.txt` 安装；本地ASR候选还需`deploy/local-asr-requirements.lock.txt`。已验证相同依赖可从活动venv隔离复制，但须逐文件SHA、distribution版本与`pip check`一致。网络失败时仅对本次命令指定可访问源，不改全机镜像配置。
3. 在候选目录运行 `PYTHONPATH=$PWD .venv/bin/python deploy/verify-migration-copy.py /var/lib/meeting-notes/meeting.db /var/backups/meeting-notes/<new-migration-check>`。该目录必须全新；脚本仅用 SQLite backup 获取真实隔离副本，验证原列行指纹、幂等迁移、备份不变和恢复。再运行 `pip check`、`compileall`，确认服务用户可读。
4. Linux 上发布工具隔离故障测试已通过；Windows 因权限/路径条件跳过的恢复分支不能代替 Linux 结果。

## 一致备份与切换

使用候选目录的 Python 和发布脚本，以 root 执行：

```bash
cd /opt/meeting-notes-candidates/<release>
.venv/bin/python deploy/release-server.py backup /var/backups/meeting-notes/<new-release-backup>
.venv/bin/python deploy/release-server.py activate /var/backups/meeting-notes/<new-release-backup> /opt/meeting-notes-candidates/<release>
```

`backup` 停止 API、dispatcher、清理任务，checkpoint 后备份数据/程序/配置；恢复副本逐文件 SHA 和全表行指纹均一致才置 verified。成功后保持写入者停止，应紧接 `activate`，不能把服务长期留停。持久drop-in`/etc/systemd/system/<unit>.d/meeting-request-drain.conf`已将API停止宽限设360秒、dispatcher300秒，允许最长300秒通知长轮询及当前分片收尾。不要为加快计划发布而杀死仍在提交的请求。失败备份会恢复原活动服务。

`activate` 复核数据未在备份后变化，保存旧程序位置，切换 symlink，以服务用户迁移、检查 Nginx、启动服务与健康检查；失败自动回退代码和配置，不抹掉新数据。最新一致备份为 `/var/backups/meeting-notes/release-responseslocal2-20261218`，verified/activated，**361文件逐SHA与40表全行恢复一致**；首次schema2→5前备份`/var/backups/meeting-notes/release-20261218`及全部中间备份均保留。日志`tmp/responseslocal2-activation-2026-12-18.log`。

responseslocal2备份另有补充归档`service-timeouts-and-model-manifest.tar`，SHA256 `f221113f32010473379b04232273b7352aa00e1b90ce8261e7557608b9b0d8a6`，含停止宽限、最终本地ASR内存drop-in及模型manifest。**发布工具不会自动恢复补充包**；恢复后须单独核对、按需要恢复并`daemon-reload`，再检查有效`TimeoutStopUSec`、`MemoryHigh`、`MemoryMax`、模型目录与依赖。旧responseslocal补充包SHA256 `74008e963b0df6a882f2df18495abe8655b9a4910fb123cf63edafa62f37cf6f`、deepseek2停止宽限补充包也保留，不混用版本。

此一致备份是发布时点快照，不含之后最新真实录音、高亮和问答等写入。新部署或完整恢复前须重新保护当前数据；恢复旧备份不会自动合并之后记录。

## 恢复

```bash
.venv/bin/python deploy/release-server.py rollback-code /var/backups/meeting-notes/<verified-backup>
# 仅在明确需要恢复数据时；会先保留被替换的当前数据目录
.venv/bin/python deploy/release-server.py restore-all /var/backups/meeting-notes/<verified-backup>
```

代码回退保留数据库；完整恢复将当前数据移动到带唯一时间后缀的 displaced 目录，再恢复备份，不删除发布后的写入。回退后核验服务、公网健康、owner 隔离和版本。跨 schema 回退仍须检查旧代码兼容性；不要执行数据库降列或复制旧库覆盖新库。

## 外部处理配置边界

当前生产为`local_sensevoice`本地转写、Responses总结/NoteAI和`gpt-6.1-sol`，凭据只在受保护配置。旧DeepSeek临时密钥402、原provider账本保留，不存在用mock替代真实结果的生产回退。

当前本地转写使用`MEETING_TRANSCRIPTION_PROVIDER=local_sensevoice`与绝对`MEETING_TRANSCRIPTION_MODEL_DIR`，不要求ASR密钥；总结使用`MEETING_SUMMARY_PROVIDER=responses`、显式HTTPS `MEETING_SUMMARY_BASE_URL`、`MEETING_SUMMARY_MODEL`与`MEETING_SUMMARY_API_KEY`；NoteAI使用对应`MEETING_NOTE_AI_PROVIDER=responses`、base URL/model/key。不要打印配置内容。DeepSeek和AssemblyAI保留为可选适配器。

网关`https://sub.omniai.cc/v1`只开放`gpt-6.1-sol`，ASR404、模型拒音频，音频由本地模型识别。末次详细提问HTTP422已限定修复（组合学习请求连接词“并”此前误拒），44项专项及真实公网详细答疑478字/逐字引用通过。新版短25.728秒M4A完整链路通过：转写16.31秒、转写+总结34.52秒、4高亮、详细答疑569字/引用通过；新版长142.272秒五片/尾部/全时长、转写56.59秒、转写+总结80.86秒成功轮次通过。随后同一新版长样本整链路补验在总结阶段uncertain，未到高亮与详细答疑，见下面失败记录。用户表示外部ASR稍后处理，不继续催凭据。

当前包`tmp/meeting-server-responseslocal2-20261218.tar.gz`为**70文件**，SHA256 `4b9ddf913c9b6a23d02c1055286f81b1987f4a8f0448f2f01bcb32e46f6559b7`；逐文件SHA、pip check/锁版本/compile/服务用户模型读取、真实DB副本5→5的40表保留/幂等/备份恢复通过。候选隔离复制2499依赖文件/21 distributions逐SHA和版本一致。Python全套1103通过/8跳过早于最后范围修复，其后JSON/诊断206项与范围44项专项通过，不说成最新版又跑过全套。最终Linux provider/笔记**110通过/0跳过**，Windows同专项**105通过/5跳过**；Linux首轮3个packet相关测试fixture已修正并保留恢复断言。见[联调记录](../docs/development/RESPONSES_LOCAL_TEST_2026-12-18.md)。

最终只读审计`tmp/final-responseslocal2-audit-2026-12-18.log`和`tmp/final-responseslocal2-artifact-2026-12-18.log`均通过：活动70文件/本机源码/包一致，361备份文件/40表再恢复比对通过；补充SHA/模型及权限/3服务active/enabled/停止宽限/832M960M/NRestarts和内存events为0、公网health/db/根401/latest26/SHA/回环监听/NTP/续期timer通过；合成owner/state均0，新provider账本无遗留，原DeepSeek旧队列保留，近期服务错误0。该审计未重复部署、重启或外部计费请求；未来实际续期和整机OS reboot仍未验证。

末轮为补齐同一长记录高亮/详细答疑再次执行一次142.272秒合成M4A：转写54.50秒成功，70.64秒时总结`uncertain / provider_uncertain`，整组失败且未进入高亮/答疑。未自动重发，合成数据清理通过；`tmp/responseslocal2-public-long-full-2026-12-18.log`。此前成功结果不变，网关稳定性仍未通过。

失败清理后`tmp/final-responseslocal2-post-long-audit-2026-12-18.log`再次通过生产只读审计，活动版本/70文件、361备份文件/40表恢复比对、数据库、服务及公网正常，合成owner/state为0，旧队列保持。近期服务级错误事件0与外部网关uncertain分别记录，不能据此称网关稳定性通过。

首次公网长音频因旧dispatcher `MemoryMax=250M`耗时约289秒；第一次调整`MemoryHigh=640M`、`MemoryMax=768M`，NRestarts=0、oom=0。后续复测与属性备份见下；不要把未完成的性能复验写成容量验收。

640M/768M历史复测转写142秒音频用56.55秒成功，随后总结88.82秒uncertain；high增加846、oom0，该轮仍按失败保留。最终内存已规范到`/etc/systemd/system/meeting-notes-dispatcher.service.d/local-asr-memory.conf`：**MemoryHigh=832M / MemoryMax=960M**，重启后仍生效；最终公网长音频采样峰736776192bytes、swap峰16519168bytes，high/max/oom/oom_kill增量全0。可选源码模板`deploy/systemd/meeting-notes-dispatcher-local-asr.conf`随70文件包发布，基础unit仍180M/250M，只有启用本地ASR时安装drop-in。

旧`50-Memory*`已备份移除。旧responseslocal备份内640M补充`service-local-asr-memory.tar` SHA256 `871201069b24e123c0e8548cc5de12294f41cc1aa3727525712c0da759c911c3`；最终832M补充`service-local-asr-memory-832m.tar` SHA256 `0d439286a87bdc6bcf884adf50db8f8e3eb7adb18c2867119ab3fcfbeacdf934`。二者仍不由发布工具自动恢复，恢复后必须核对实际参数；最新备份的组合补充包已包含最终版。

本地模型目录`/opt/meeting-notes-models/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2024-07-17`，模型与tokens SHA见联调记录。30秒硬切、每片重载，无重叠/VAD/说话人分离，segment仅片边界、无逐词时戳；合成性能采样未替代真实录音质量、并发容量或整机重启验收。

启用或切换前先审阅积压队列：启用转写可能开始处理既有上传，不能把检查配置当成不会发生外部提交。任务provider持久绑定；旧unknown请求不盲重发，不能为迁移provider清除账本或重复计费。NoteAI未配置时手动高亮和照片仍可用；已发送但结果未知时持久uncertain。

## APK

当前Release为 **0.4.18 / code28 / arm64**，固定副本`tmp/meeting-0.4.18-code28-response-fix.apk`，构建输出`android/app/build/outputs/apk/release/app-release.apk`当前相同；32634524bytes，SHA256 `dbfc6e491d217e047aa3aafd19f291572feb0b4e1600c6f20161948692259dba`。正常公网TLS下载逐版本/大小/SHA通过；真机`adb install -r` Success并启动，首次安装仍2026-10-23，最后更新2026-12-18 20:55:02，数据保留。用户明确连续10次连接正常，最新JVM724/1、Release/完整lint通过。旧code27发布前备份在`/var/backups/meeting-notes/apk-code27-before-response-fix-20261218`。安装和连接通过不代表照片/通知/后台/双设备全部验收；无新改动时不重复构建安装。

后续APK发布仍以服务用户执行`python -m server.cli publish-apk`；先核版本、签名、大小和SHA256，再从公网下载`/meeting/api/v1/app/apk?v=<code>`逐SHA比对，并核`/meeting/api/v1/app/latest`。

## 原tail代理和圣诞树休眠与恢复

用户授权停止二者并保留硬盘文件。已确认tail为`tailscaled.service`，本次SSH不依赖Tailscale，已停止并disable；安装、配置与状态均保留。圣诞树为Nginx静态站，无独立后台程序；根站root由`/var/www/galaxy-christmas-tree`改至`/var/www/meeting-idle`休眠页，原20文件逐SHA不变。Nginx继续提供meeting与证书服务，根站Basic Auth仍401；未停其他无关服务。日志`tmp/host-idle-2026-12-18.log`。

备份目录`/var/backups/meeting-notes/host-idle-20261218`含`nginx-site.before`、`christmas-sha256.json`和`state.json`。需要恢复时先从state核对原Nginx配置目标，再恢复`nginx-site.before`，执行`nginx -t`并reload；按实际需要`systemctl enable --now tailscaled.service`。不要输出原站配置或用恢复整个旧站目录覆盖当前应用代理。
