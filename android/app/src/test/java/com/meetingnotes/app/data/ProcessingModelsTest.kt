package com.meetingnotes.app.data

import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class ProcessingModelsTest {
    @Test fun unknownExpiredSubmissionRequiresReconciliationAndCannotEnableRetry() {
        val result = ProcessingStatus("r", "j", "failed", listOf(
            ProcessingStage("transcribe", "failed", error = "deadline_or_attempt_limit", retryMode = "reconcile_required"),
        )).presentation()
        assertFalse(result.canRetry)
        assertTrue(result.stages.first().detail.orEmpty().contains("不会重新提交"))
    }

    @Test fun knownExpiredTaskCanResumeQueryingWithoutRequestingNewTranscription() {
        val result = ProcessingStatus("r", "j", "failed", listOf(
            ProcessingStage("transcribe", "failed", error = "deadline_or_attempt_limit", retryMode = "resume_existing"),
        )).presentation()
        assertTrue(result.canRetry)
        assertTrue(result.stages.first().detail.orEmpty().contains("恢复查询已有请求"))
    }

    private fun status(value: String, vararg stages: ProcessingStage, jobId: String? = "synthetic-job") =
        ProcessingStatus("synthetic-recording", jobId, value, stages.toList())

    @Test fun legacyCompletedJobDoesNotInventMissingStageDetailsOrActions() {
        val result = Json.decodeFromString<ProcessingStatus>(
            """{"recording_id":"synthetic-recording","job_id":"synthetic-job","status":"done"}""",
        ).presentation()
        assertEquals("处理完成", result.statusLabel)
        assertEquals(listOf("转写", "总结"), result.stages.map { it.label })
        assertTrue(result.stages.all { it.statusLabel == "暂未提供阶段详情" })
        assertFalse(result.canCancel)
        assertFalse(result.canRetry)
    }

    @Test fun partialSummaryFailureKeepsTranscriptAndOnlyRetriesFailedStage() {
        val result = status(
            "partial",
            ProcessingStage("summarize", "failed", error = "provider_failed"),
            ProcessingStage("transcribe", "succeeded"),
        ).presentation()
        assertEquals("转写已就绪", result.statusLabel)
        assertTrue(result.detail.contains("逐字稿"))
        assertEquals(listOf("已完成", "失败"), result.stages.map { it.statusLabel })
        assertTrue(result.canRetry)
        assertFalse(result.canCancel)
    }

    @Test fun automaticRetryAndUncertainSubmissionNeverEnableAnotherManualSubmission() {
        for (stageStatus in listOf("retry", "uncertain", "reconciling", "blocked")) {
            val result = status("external", ProcessingStage("transcribe", stageStatus)).presentation()
            assertTrue(result.canCancel)
            assertFalse(result.canRetry)
            assertFalse(result.stages.first().failed)
        }
        assertEquals(
            "等待自动重试",
            status("external", ProcessingStage("transcribe", "retry")).presentation().stages.first().statusLabel,
        )
    }

    @Test fun cancelledOrUnknownStateCannotBeRetriedEvenIfAStageStillSaysFailed() {
        for (jobStatus in listOf("cancelled", "future_state", "done")) {
            val result = status(jobStatus, ProcessingStage("transcribe", "failed")).presentation()
            assertFalse(result.canCancel)
            assertFalse(result.canRetry)
        }
        assertFalse(status("failed", ProcessingStage("future_stage", "failed")).presentation().canRetry)
        assertFalse(status("queued", jobId = null).presentation().canCancel)
        assertFalse(status("failed", ProcessingStage("transcribe", "failed"), jobId = " ").presentation().canRetry)
    }

    @Test fun awaitingProviderDoesNotClaimConfigurationIsCertainlyMissing() {
        val result = ProcessingStatus("synthetic-recording", "synthetic-job", "queued", awaitingProvider = true).presentation()
        assertTrue(result.detail.contains("配置或调度"))
        assertTrue(result.canCancel)
        assertFalse(result.canRetry)
    }

    @Test fun nullableWireFieldsAndRawStageErrorStaySafeToDisplay() {
        val result = Json.decodeFromString<ProcessingStatus>(
            """{"recording_id":"synthetic-recording","job_id":"synthetic-job","status":"failed","stages":[{"stage":"transcribe","status":"failed","provider":null,"next_poll_at":null,"deadline":null,"error":"synthetic-private-stack","updated_at":null}]}""",
        ).presentation()
        assertTrue(result.canRetry)
        assertFalse(result.toString().contains("synthetic-private-stack"))
        val limited = status("failed", ProcessingStage("transcribe", "failed", error = "deadline_or_attempt_limit")).presentation()
        assertTrue(limited.stages.first().detail.orEmpty().contains("上限"))
    }

    @Test fun unsupportedServerAndConflictsHaveSpecificSafeRecoveryText() {
        assertTrue(processingRequestError(404).contains("尚不支持此接口"))
        assertTrue(processingRequestError(409).contains("笔记会保留"))
        assertTrue(processingRequestError(0).contains("网络"))
        assertTrue(processingRequestError(401).contains("重新连接"))
        assertTrue(processingRequestError(503).contains("稍后"))
    }
}
