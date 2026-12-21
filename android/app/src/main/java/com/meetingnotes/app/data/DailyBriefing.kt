package com.meetingnotes.app.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.time.Instant

@Serializable
data class BriefingItem(
    val title: String = "",
    val summary: String = "",
    val source: String = "",
    val url: String = "",
)

@Serializable
data class BriefingSection(
    val key: String = "",
    val title: String = "",
    val items: List<BriefingItem> = emptyList(),
)

@Serializable
data class DailyBriefing(
    val id: String = "",
    val date: String = "",
    val headline: String = "",
    val overview: String = "",
    @SerialName("key_points") val keyPoints: List<String> = emptyList(),
    val sections: List<BriefingSection> = emptyList(),
    @SerialName("item_count") val itemCount: Int = 0,
    @SerialName("source_count") val sourceCount: Int = 0,
    @SerialName("generated_at") val generatedAt: String = "",
)

@Serializable
data class BriefingSummary(
    val id: String = "",
    val date: String = "",
    val headline: String = "",
    val overview: String = "",
    @SerialName("item_count") val itemCount: Int = 0,
    @SerialName("generated_at") val generatedAt: String = "",
)

@Serializable
data class BriefingResponse(val briefing: DailyBriefing? = null)

@Serializable
data class BriefingListResponse(val briefings: List<BriefingSummary> = emptyList())

/** 2026-12-22 -> 12月22日; unexpected strings are shown as-is. */
fun formatBriefingDateLabel(date: String): String {
    val parts = date.trim().split("-")
    if (parts.size != 3) return date
    val month = parts[1].toIntOrNull() ?: return date
    val day = parts[2].toIntOrNull() ?: return date
    if (month !in 1..12 || day !in 1..31) return date
    return "${month}月${day}日"
}

/** 450 -> "07:30"; out-of-range values fall back to the default 07:30. */
fun formatBriefingTimeLabel(minutesOfDay: Int): String {
    val minutes = if (minutesOfDay in 0 until 24 * 60) minutesOfDay else DEFAULT_BRIEFING_TIME_MINUTES
    return "%02d:%02d".format(minutes / 60, minutes % 60)
}

fun parseBriefingInstant(iso: String?): Instant? =
    runCatching { Instant.parse(iso.orEmpty()) }.getOrNull()

const val DEFAULT_BRIEFING_TIME_MINUTES = 7 * 60 + 30
