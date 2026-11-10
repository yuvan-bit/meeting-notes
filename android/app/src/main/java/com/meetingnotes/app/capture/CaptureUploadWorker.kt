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
        if (!settings.isPaired || !settings.chatCaptureEnabled) return Result.success()
        val pending = container.captureBuffer.pending()
        if (pending.isEmpty()) return Result.success()

        val groups = pending.groupBy {
            ChatText.key(it.app + "\u0000" + it.title)
        }
        return try {
            withContext(Dispatchers.IO) {
                groups.values.forEach { group ->
                    uploadGroup(group)
                }
            }
            ChatHealthReporter.reportNow(applicationContext)
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiException) {
            when {
                e.statusCode == 408 || e.statusCode == 429 || e.statusCode >= 500 ||
                    e.statusCode == 0 -> Result.retry()
                else -> Result.failure()
            }
        } catch (e: IOException) {
            Result.retry()
        } catch (e: Exception) {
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
                clientBatchId = UUID.randomUUID().toString(),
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
