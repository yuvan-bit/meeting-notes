package com.meetingnotes.app.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

@Serializable
data class TodoItem(
    val id: String,
    @SerialName("source_id") val sourceId: String? = null,
    @SerialName("source_title") val sourceTitle: String? = null,
    val app: String? = null,
    val title: String,
    val detail: String = "",
    val assignee: String = "me",
    @SerialName("assignee_name") val assigneeName: String? = null,
    @SerialName("for_me") val forMe: Boolean = true,
    @SerialName("owner_confidence") val ownerConfidence: Double = 1.0,
    @SerialName("due_at") val dueAt: String? = null,
    @SerialName("due_date") val dueDate: String? = null,
    @SerialName("due_timezone") val dueTimezone: String? = null,
    @SerialName("due_text") val dueText: String = "",
    @SerialName("due_precision") val duePrecision: String = "none",
    @SerialName("due_inferred") val dueInferred: Boolean = false,
    val recurrence: String? = null,
    val priority: String = "normal",
    val status: String = "open",
    @SerialName("suggested_done") val suggestedDone: Boolean = false,
    val confidence: Double = 1.0,
    val evidence: String = "",
    @SerialName("created_at") val createdAt: String = "",
    @SerialName("updated_at") val updatedAt: String = "",
    @SerialName("completed_at") val completedAt: String? = null,
    @SerialName("deleted_at") val deletedAt: String? = null,
    @SerialName("source_client_msg_ids") val sourceClientMsgIds: List<String> = emptyList(),
    val localSenderHash: String? = null,
    val manuallyEdited: Boolean = false,
    val localOwnershipEvidence: String? = null,
    val originalPostedAt: String? = null,
    val latestCorrection: String? = null,
    val lastCorrectionAt: String? = null,
    val reminderKey: String = id,
    @SerialName("source_note_id") val sourceNoteId: String? = null,
    @SerialName("prominence_started_at") val prominenceStartedAt: String? = null,
    @SerialName("prominence_cancelled_at") val prominenceCancelledAt: String? = null,
)

/** Unknown suggestions need a recorded personal link before entering the personal view. */
fun TodoItem.belongsInMyList(): Boolean = forMe ||
    (status == "suggested" && assignee == "unknown" &&
        (!localOwnershipEvidence.isNullOrBlank() || (sourceNoteId != null && ownerConfidence > 0)))

@Serializable
data class TodoNotificationResponse(
    val version: Long = 0,
    val changed: Boolean = false,
)

@Serializable
data class TodoPage(
    @SerialName("supports_phone_actions") val supportsPhoneActions: Boolean = false,
    val items: List<TodoItem> = emptyList(),
    @SerialName("deleted_ids") val deletedIds: List<String> = emptyList(),
    @SerialName("server_time") val serverTime: String = "",
    @SerialName("next_cursor") val nextCursor: String? = null,
)

@Serializable
data class TodoCreateRequest(
    @SerialName("client_todo_id") val clientTodoId: String? = null,
    @SerialName("source_client_msg_id") val sourceClientMsgId: String? = null,
    val status: String = "open",
    val title: String,
    val detail: String = "",
    val assignee: String = "me",
    @SerialName("assignee_name") val assigneeName: String? = null,
    @SerialName("for_me") val forMe: Boolean = true,
    @SerialName("owner_confidence") val ownerConfidence: Double = 1.0,
    @SerialName("due_at") val dueAt: String? = null,
    @SerialName("due_date") val dueDate: String? = null,
    @SerialName("due_timezone") val dueTimezone: String? = null,
    @SerialName("due_text") val dueText: String = "",
    @SerialName("due_precision") val duePrecision: String = "none",
    @SerialName("due_inferred") val dueInferred: Boolean = false,
    val priority: String = "normal",
    val evidence: String = "",
    @SerialName("source_note_id") val sourceNoteId: String? = null,
    @SerialName("prominence_started_at") val prominenceStartedAt: String? = null,
)

@Serializable
data class TodoUpdateRequest(
    val title: String? = null,
    val detail: String? = null,
    val assignee: String? = null,
    @SerialName("assignee_name") val assigneeName: String? = null,
    @SerialName("for_me") val forMe: Boolean? = null,
    @SerialName("owner_confidence") val ownerConfidence: Double? = null,
    @SerialName("due_at") val dueAt: String? = null,
    @SerialName("due_date") val dueDate: String? = null,
    @SerialName("due_timezone") val dueTimezone: String? = null,
    @SerialName("due_text") val dueText: String? = null,
    @SerialName("due_precision") val duePrecision: String? = null,
    @SerialName("due_inferred") val dueInferred: Boolean? = null,
    val priority: String? = null,
    val status: String? = null,
    val evidence: String? = null,
    @SerialName("client_updated_at") val clientUpdatedAt: String? = null,
    @SerialName("prominence_cancelled_at") val prominenceCancelledAt: String? = null,
)

@Serializable
data class TodoPendingOp(
    val type: String,
    @SerialName("todo_id") val todoId: String? = null,
    val body: JsonObject? = null,
    @SerialName("queued_at") val queuedAt: String = "",
)

@Serializable
data class TodoStoreState(
    val supportsPhoneActions: Boolean? = null,
    val version: Int = 1,
    @SerialName("last_sync_at") val lastSyncAt: String? = null,
    val items: List<TodoItem> = emptyList(),
    @SerialName("pending_ops") val pendingOps: List<TodoPendingOp> = emptyList(),
    @SerialName("deleted_ids") val deletedIds: List<String> = emptyList(),
)
