package com.meetingnotes.app.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class ProcessingStatus(
    @SerialName("recording_id") val recordingId: String,
    @SerialName("job_id") val jobId: String? = null,
    val status: String,
    val stages: List<ProcessingStage> = emptyList(),
    @SerialName("awaiting_provider") val awaitingProvider: Boolean = false,
)

@Serializable
data class ProcessingStage(
    val stage: String,
    val status: String,
    val attempts: Int = 0,
    val provider: String? = null,
    @SerialName("next_poll_at") val nextPollAt: String? = null,
    val deadline: String? = null,
    val error: String? = null,
    @SerialName("retry_mode") val retryMode: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
)

data class ProcessingStagePresentation(
    val label: String,
    val statusLabel: String,
    val detail: String?,
    val failed: Boolean = false,
)

data class ProcessingPresentation(
    val statusLabel: String,
    val detail: String,
    val stages: List<ProcessingStagePresentation>,
    val canCancel: Boolean,
    val canRetry: Boolean,
)

/** Unknown or legacy states stay readable and never enable a destructive action. */
fun ProcessingStatus.presentation(): ProcessingPresentation {
    val hasJob = !jobId.isNullOrBlank()
    val (label, detail) = when (status) {
        "queued" -> "等待处理" to if (awaitingProvider) {
            "等待处理服务配置或调度。若长时间没有变化，请联系管理员核对转写和总结服务。"
        } else {
            "录音已进入处理队列，请稍后手动刷新。"
        }
        "leased", "external", "processing" -> "处理中" to "正在转写或整理内容，完成后可在“笔记”中查看。"
        "partial", "transcript_ready" -> "转写已就绪" to "可先在“笔记”中查看逐字稿，总结尚未完成。"
        "failed" -> "处理失败" to "处理未完成。若有可重试的失败阶段，可以重新安排；已有笔记会保留。"
        "done" -> "处理完成" to "内容已整理完成，可在“笔记”中查看。"
        "cancelled" -> "已取消处理" to "不会继续安排后续处理。此操作不删除音频或已有笔记；外部服务已接收的请求可能仍在运行。"
        else -> "状态待核对" to "服务器未提供可识别的处理状态，请稍后刷新或联系管理员核对版本。"
    }
    val stageViews = listOf("transcribe" to "转写", "summarize" to "总结").map { (key, title) ->
        val value = stages.firstOrNull { it.stage == key }
        val stageLabel = when (value?.status) {
            "blocked" -> if (key == "summarize") "等待转写完成" else "等待前序处理"
            "queued" -> "等待调度"
            "submitting" -> "正在提交"
            "waiting", "polling" -> "外部服务处理中"
            "retry" -> "等待自动重试"
            "uncertain", "reconciling" -> "正在核对处理结果"
            "succeeded" -> "已完成"
            "failed" -> "失败"
            "cancelled" -> "已取消"
            else -> "暂未提供阶段详情"
        }
        val stageDetail = when (value?.status) {
            "uncertain", "reconciling" -> "正在确认外部服务是否已接收请求，避免重复提交。"
            "retry" -> "服务器会按计划重试，无需重复提交。"
            "failed" -> if (value.retryMode == "reconcile_required") {
                "外部请求结果未知，需先核对服务记录；不会重新提交。"
            } else if (value.retryMode == "resume_existing") {
                "等待已达上限，可恢复查询已有请求，不重新转写。"
            } else if (value.error == "deadline_or_attempt_limit") {
                "等待时间或尝试次数已达上限。"
            } else {
                "此阶段未完成，请刷新核对后再安排重试。"
            }
            else -> null
        }
        ProcessingStagePresentation(title, stageLabel, stageDetail, value?.status == "failed")
    }
    return ProcessingPresentation(
        statusLabel = label,
        detail = detail,
        stages = stageViews,
        canCancel = hasJob && status in setOf("queued", "leased", "external", "processing"),
        canRetry = hasJob && status in setOf("partial", "failed") &&
            stages.any { it.stage in setOf("transcribe", "summarize") && it.status == "failed" &&
                it.retryMode != "reconcile_required" },
    )
}

/** Do not put raw server responses, URLs, credentials or network stack details in UI. */
fun processingRequestError(statusCode: Int): String = when (statusCode) {
    401 -> "连接凭据已失效，请重新连接服务器后再试。"
    403 -> "当前设备没有查看或操作此录音的权限。"
    404 -> "服务器尚未提供此录音的处理详情，可能尚不支持此接口，或该录音已不可用。"
    409 -> "处理状态已变化，或笔记已被修改。请刷新后核对；已有笔记会保留。"
    429 -> "请求较频繁，请稍后再刷新。"
    in 500..599 -> "服务器暂时无法处理请求，请稍后再试。"
    else -> "暂时无法取得处理状态，请检查网络连接后重试。"
}
