package com.meetingnotes.app.data.chat

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class ChatSourceItem(
    val id: String = "",
    val provider: String = "android_notifications",
    val app: String,
    val title: String,
    val aliases: List<String> = emptyList(),
    val enabled: Boolean = true,
    @SerialName("updated_at") val updatedAt: String = "",
)

@Serializable
data class ChatSourceList(val items: List<ChatSourceItem> = emptyList())

@Serializable
data class ChatSourceCreate(
    val provider: String = "android_notifications",
    val app: String,
    val title: String,
    val aliases: List<String> = emptyList(),
    val enabled: Boolean = true,
)

@Serializable
data class ChatMessageSource(
    val app: String,
    val title: String,
    val aliases: List<String> = emptyList(),
)

@Serializable
data class ChatMessageUpload(
    @SerialName("client_msg_id") val clientMsgId: String,
    val source: ChatMessageSource,
    val sender: String? = null,
    val text: String,
    @SerialName("posted_at") val postedAt: String? = null,
    @SerialName("posted_at_source") val postedAtSource: String = "notification",
    @SerialName("captured_at") val capturedAt: String,
    @SerialName("capture_method") val captureMethod: String = "notification",
    val fidelity: String = "medium",
    @SerialName("possibly_truncated") val possiblyTruncated: Boolean = false,
)

@Serializable
data class ChatBatchRequest(
    @SerialName("client_batch_id") val clientBatchId: String,
    val provider: String = "android_notifications",
    @SerialName("captured_from") val capturedFrom: String? = null,
    @SerialName("captured_to") val capturedTo: String? = null,
    val messages: List<ChatMessageUpload>,
)

@Serializable
data class ChatBatchResponse(
    @SerialName("batch_id") val batchId: String,
    val status: String,
    val duplicate: Boolean = false,
    val deduplicated: Boolean = false,
)

@Serializable
data class ChatBatchStatus(
    @SerialName("batch_id") val batchId: String,
    val status: String,
    val error: String? = null,
    @SerialName("todos_created") val todosCreated: Int = 0,
    @SerialName("message_count") val messageCount: Int = 0,
    @SerialName("created_at") val createdAt: String = "",
    @SerialName("finished_at") val finishedAt: String? = null,
)

@Serializable
data class CapturedMessage(
    @SerialName("client_msg_id") val clientMsgId: String,
    val app: String,
    val title: String,
    val aliases: List<String> = emptyList(),
    val sender: String? = null,
    val text: String,
    @SerialName("posted_at") val postedAt: String? = null,
    @SerialName("posted_at_source") val postedAtSource: String = "notification",
    @SerialName("captured_at") val capturedAt: String,
    @SerialName("capture_method") val captureMethod: String = "notification",
    val fidelity: String = "medium",
    @SerialName("possibly_truncated") val possiblyTruncated: Boolean = false,
    @SerialName("content_hash") val contentHash: String = "",
    @SerialName("package_name") val packageName: String = "",
)

@Serializable
data class CaptureBufferState(
    val version: Int = 1,
    val items: List<CapturedMessage> = emptyList(),
    @SerialName("hidden_content") val hiddenContent: Int = 0,
    @SerialName("last_capture_at") val lastCaptureAt: String? = null,
)

@Serializable
data class DeviceHealthReport(
    @SerialName("notification_access") val notificationAccess: Boolean? = null,
    @SerialName("accessibility_enabled") val accessibilityEnabled: Boolean? = null,
    @SerialName("battery_optimized") val batteryOptimized: Boolean? = null,
    @SerialName("tailscale_connected") val tailscaleConnected: Boolean? = null,
    @SerialName("pending_uploads") val pendingUploads: Int = 0,
    @SerialName("last_capture_at") val lastCaptureAt: String? = null,
    val note: String = "",
)

@Serializable
data class DeviceHealthInfo(
    @SerialName("notification_access") val notificationAccess: Boolean? = null,
    @SerialName("accessibility_enabled") val accessibilityEnabled: Boolean? = null,
    @SerialName("battery_optimized") val batteryOptimized: Boolean? = null,
    @SerialName("tailscale_connected") val tailscaleConnected: Boolean? = null,
    @SerialName("pending_uploads") val pendingUploads: Int = 0,
    @SerialName("last_capture_at") val lastCaptureAt: String? = null,
    @SerialName("pc_online") val pcOnline: Boolean? = null,
    @SerialName("ollama_ok") val ollamaOk: Boolean? = null,
    val model: String? = null,
    @SerialName("queue_depth") val queueDepth: Int? = null,
    val note: String? = null,
)

@Serializable
data class DeviceHealthEntry(
    @SerialName("device_id") val deviceId: String,
    val name: String,
    val role: String,
    val kind: String = "main",
    @SerialName("digest_enabled") val digestEnabled: Boolean = true,
    @SerialName("capture_enabled") val captureEnabled: Boolean = true,
    @SerialName("last_seen_at") val lastSeenAt: String? = null,
    @SerialName("age_seconds") val ageSeconds: Int? = null,
    val online: Boolean = false,
    val health: DeviceHealthInfo = DeviceHealthInfo(),
)

@Serializable
data class DeviceHealthList(
    val items: List<DeviceHealthEntry> = emptyList(),
    @SerialName("server_time") val serverTime: String = "",
)
