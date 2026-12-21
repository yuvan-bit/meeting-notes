# 本地 SenseVoice ASR 执行记录（2026-12-18）

## 当前进度

- 本代理仅负责 `server/providers/local_transcription.py`、`server/tests/test_local_transcription.py` 和本文；Settings、dispatcher、依赖锁、服务器安装、发布及真实模型验证由主代理负责。未接触凭据、生产数据或付费 API。
- 已实现 `LocalTranscriptionProvider(settings, model_dir=Path(...), request_timeout=120)`，名称 `local-sensevoice-chunks-v1`；持久目录为 `data_dir/processing-local-transcription/<SHA256(operation)>/state.json`，与旧 DeepSeek 队列隔离。
- 使用 ffmpeg 完整解码为 16kHz、单声道 PCM16，每片约 30 秒；输入上限 512MiB、六小时，超限明确失败而非截断计为完成。解码单独执行（180 秒超时），之后每轮最多识别一片。
- 识别使用固定 Python 子进程，CPU 单线程，环境线程上限均为 1，默认 120 秒超时（配置上限 210 秒），进程结束释放模型内存；没有线程超时后仍继续后台计算的问题。跨任务/dispatcher 进程共享操作系统识别锁，同时最多一个本地模型子进程。Linux worker 设置父进程死亡信号，检查 PPID，避免 dispatcher 被杀后遗留模型进程。
- 原音频身份与 SHA256、模型及 tokens SHA256、各片 SHA256、operation SHA256 绑定任务；禁止来源、状态、派生片、模型路径的符号链接及越界。识别前后均检查变化，包含最终一片。完成片正文原子 fsync 后才删除派生片；当前片中断可安全重算，已保存片不会重复识别。
- 准备前持久写入 `preparing`，解码途中中断可恢复并完整重做本地解码；若在首份日记落盘前中断，lookup 返回本地 `retry`，由 dispatcher 重新进入 submit，不陷入外部计费式 uncertain。缺失已有 task 对应日记或损坏日记明确失败。
- 近数字静音（PCM16 峰值不超过 2）跳过模型；全程空结果、仅事件标签或标点返回 `transcription_no_speech`，不形成成功笔记。此阈值不是对一般低音量/噪声录音的语音活动检测。
- 输出仅有明确的音频片段范围 `audio_chunk_bounds_only`，`words=[]`、`timing_status=not_provided`；不伪造逐词时间或说话人。

## 官方安装与 API 核对

- PyPI 官方元数据实查：`sherpa-onnx==2.0.4`（2026-12-09 发布），依赖 `sherpa-onnx-core==2.0.4`；Linux x86_64 CPython 3.11 有 manylinux wheel。无需 PyTorch、soundfile 或 NumPy，本实现使用标准库 `wave`、`array`。
- 官方模型压缩包：`https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2024-07-17.tar.bz2`。解压后使用 `model.int8.onnx` 与 `tokens.txt`。
- 构造：`sherpa_onnx.OfflineRecognizer.from_sense_voice(model=..., tokens=..., num_threads=1, sample_rate=16000, provider="cpu", language="auto", use_itn=True, debug=False)`。
- 识别：`stream=recognizer.create_stream()`；`stream.accept_waveform(16000, normalized_float_array)`；`recognizer.decode_stream(stream)`；读取 `stream.result.text`。PCM16 除以 32768 转换为标准库 `array('f')`，官方 C++ 绑定接受 `std::vector<float>`。
- 官方源码依据：`https://raw.githubusercontent.com/k2-fsa/sherpa-onnx/master/python-api-examples/offline-sense-voice-ctc-decode-files.py`、`https://raw.githubusercontent.com/k2-fsa/sherpa-onnx/master/sherpa-onnx/python/sherpa_onnx/offline_recognizer.py`、`https://raw.githubusercontent.com/k2-fsa/sherpa-onnx/master/sherpa-onnx/python/csrc/offline-stream.cc`。

## 已执行的验证

最终专项及 processing/时间信息回归：**166 passed、5 skipped，37.22 秒**。运行：

```powershell
./.venv/Scripts/python.exe -m pytest server/tests/test_local_transcription.py server/tests/test_processing.py server/tests/test_transcript_timing.py -q --tb=short
```

日志：`tmp/local-asr-regression-2026-12-18.log`。五项跳过为 Windows 当前未授权创建符号链接，测试保留且在支持的平台执行。测试不下载模型，识别结果均由明确合成夹具生成；真实 ffmpeg 处理 142.24 秒 AAC/M4A，五片跨重启继续，尾片及所有帧持续时间保留。首轮 49/5 和中间轮 56/5 为历史阶段结果，不代替最终回归。

覆盖准备与识别分离、准备阶段中断清理并恢复、当前片中断安全重算、成功落盘后崩溃不重算、三次本地失败与显式恢复、跨任务识别锁不消耗重试、空声不成功、空片时序保留、识别前后来源/模型/派生片变化、损坏状态及 task 绑定、时长超限不截断、固定子进程调用及官方 CPU 构造接口。实际上传→首次日记前中断恢复→本地转写→解锁总结→同一篇笔记发布集成通过；总结使用合成 provider，无付费 API 调用。

## 待完成与验证边界

- 本代理负责的三个文件已冻结，可供主代理整合和完整回归。只修改本文件及所列 provider/test 文件，未改共享接线或原 DeepSeek 适配器。
- 本代理未下载大模型或验证真实模型文字质量。主代理已报告早期服务器官方 int8 worker 实测：25.728 秒合成中文音频识别用时 5.1 秒，最大 RSS 448840KiB，指定合成关键词通过；这是主代理对早期 worker 的实测，不能代替最新冻结候选、完整链路及多小时录音的验证。
- 最新冻结候选在服务器 2vCPU/约 1.7GiB 内存下的完整链路、真实峰值内存/耗时、中文正确率与长录音整体质量仍由主代理继续实测并记录。
- 30 秒硬切分可能切到词语；无重叠推理、语音活动检测或声纹分离。每片新进程会重复加载模型，优先保证内存释放、可终止和可恢复，吞吐需实测。
- 单次本地失败最多自动尝试三次后 failed，显式重试可保留原 task/key 与成功片；源/模型/坏片等永久错误应先核对，不作为无限自动重试。主代理负责与 processing 重试路由集成。
