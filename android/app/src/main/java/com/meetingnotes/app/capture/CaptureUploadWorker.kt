package com.meetingnotes.app.capture

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.meetingnotes.app.MeetingApp
import com.meetingnotes.app.data.ApiException
import com.meetingnotes.app.data.chat.CapturedMessage
import com.meetingnotes.app.data.chat.ChatBatchRequest
import com.meetingnotes.app.data.chat.ChatMessageSource
import com.meetingnotes.app.data.chat.ChatMessageUpload
import com.meetingnotes.app.data.chat.ChatText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.IOException
import java.util.UUID

class CaptureUploadWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    private val container get() = (applicationContext as MeetingApp).container
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    override suspend fun doWork(): Result {
        val settings = container.settings
        if (!settings.isPaired) return Result.success()
        // 采集开关只控制“是否继续接收新通知”；已缓冲的消息必须继续上传，
        // 否则用户关闭开关后旧消息会永久卡在本机。
        return try {
            withContext(Dispatchers.IO) {
                val groups = container.captureBuffer.readyForUpload().groupBy {
                    Triple(it.app, ChatText.key(it.title), it.captureMethod)
                }
                if (groups.isEmpty()) return@withContext Result.success()
                var rejected: ApiException? = null
                groups.values.forEach { group ->
                    try {
                        uploadGroup(group)
                    } catch (e: ApiException) {
                        if (e.statusCode !in setOf(400, 413, 422)) throw e
                        // One malformed source must not block unrelated conversations.
                        rejected = e
                    }
                }
                rejected?.let { throw it }
                settings.lastChatUploadError = ""
                settings.lastChatUploadAt = System.currentTimeMillis()
                ChatHealthReporter.reportNow(applicationContext)
                Result.success()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiException) {
            settings.lastChatUploadError =
                "HTTP ${e.statusCode}：${e.message ?: "上传失败"}"
            settings.lastChatUploadAt = System.currentTimeMillis()
            when {
                e.statusCode == 408 || e.statusCode == 429 || e.statusCode >= 500 ||
                    e.statusCode == 0 -> Result.retry()
                else -> Result.failure()
            }
        } catch (e: IOException) {
            settings.lastChatUploadError = "网络异常：${e.message ?: "无法连接服务器"}"
            settings.lastChatUploadAt = System.currentTimeMillis()
            Result.retry()
        } catch (e: Exception) {
            settings.lastChatUploadError = "上传异常：${e.message ?: "未知错误"}"
            settings.lastChatUploadAt = System.currentTimeMillis()
            Result.failure()
        }
    }

    private suspend fun uploadGroup(messages: List<CapturedMessage>) {
        var index = 0
        while (index < messages.size) {
            val batch = mutableListOf<CapturedMessage>()
            var bytes = 0
            while (index < messages.size && batch.size < MAX_BATCH_MESSAGES) {
                val candidate = messages[index]
                val size = json.encodeToString(toUpload(candidate)).toByteArray().size
                if (batch.isNotEmpty() && bytes + size > MAX_BATCH_BYTES) break
                batch += candidate
                bytes += size
                index += 1
            }
            if (batch.isEmpty()) break
            val request = ChatBatchRequest(
                clientBatchId = UUID.nameUUIDFromBytes(
                    batch.joinToString("|") { it.clientMsgId }.toByteArray()
                ).toString(),
                provider = if (batch.all { it.captureMethod == "manual" }) {
                    "manual"
                } else {
                    "android_notifications"
                },
                capturedFrom = batch.minOfOrNull { it.capturedAt },
                capturedTo = batch.maxOfOrNull { it.capturedAt },
                messages = batch.map(::toUpload),
            )
            container.api.uploadChatBatch(request)
            container.captureBuffer.remove(batch.map { it.clientMsgId })
        }
    }

    private fun toUpload(message: CapturedMessage): ChatMessageUpload = ChatMessageUpload(
        clientMsgId = message.clientMsgId,
        source = ChatMessageSource(message.app, message.title, message.aliases),
        sender = message.sender,
        text = message.text,
        postedAt = message.postedAt,
        postedAtSource = message.postedAtSource,
        capturedAt = message.capturedAt,
        captureMethod = message.captureMethod,
        fidelity = message.fidelity,
        possiblyTruncated = message.possiblyTruncated,
    )

    companion object {
        private const val MAX_BATCH_MESSAGES = 20
        private const val MAX_BATCH_BYTES = 60 * 1024
    }
}
