package com.meetingnotes.app.ui.cutaway

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.meetingnotes.app.data.AccountProfile
import com.meetingnotes.app.personal.DailyReadings
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import java.time.LocalDate

/** A cover and an index, rather than a dashboard of account cards. */
@Composable
internal fun CutawayProfileScreen(
    profile: AccountProfile?,
    userId: String,
    avatar: ByteArray?,
    loading: Boolean,
    busy: Boolean,
    error: String?,
    onBack: (() -> Unit)?,
    onSettings: () -> Unit,
    onEdit: () -> Unit,
    onRefresh: () -> Unit,
    onIdentity: () -> Unit,
    onArchives: () -> Unit,
    onInvite: () -> Unit,
    onBriefing: () -> Unit,
) {
    val ink = MaterialTheme.colorScheme.onBackground
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val largeText = LocalDensity.current.fontScale >= 1.3f
    Column(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
            .verticalScroll(rememberScrollState()).padding(horizontal = 22.dp).padding(bottom = 28.dp),
    ) {
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (onBack != null) IconButton(onClick = onBack, enabled = !busy) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回")
            }
            CutawayCaption("01 / 自我", Modifier.weight(1f))
            IconButton(onClick = onRefresh, enabled = !loading && !busy) {
                Icon(Icons.Filled.Refresh, "刷新资料", Modifier.size(20.dp))
            }
            IconButton(onClick = onSettings, enabled = !busy) {
                Icon(Icons.Filled.Settings, "设置", Modifier.size(21.dp))
            }
        }
        CutawayRule()
        if (largeText) {
            Column(Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 12.dp)) {
                CutawayPlateArt(
                    modifier = Modifier.fillMaxWidth().height(220.dp),
                    variant = 2,
                )
                Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.Bottom) {
                    CutawayCaption("图版 01", Modifier.weight(1f))
                    Text("自我", fontSize = 56.sp, lineHeight = 64.sp, fontWeight = FontWeight.Black,
                        color = ink, fontFamily = FontFamily.SansSerif)
                }
            }
        } else {
            BoxWithConstraints(Modifier.fillMaxWidth().height(270.dp)) {
                CutawayPlateArt(
                    modifier = Modifier.width(maxWidth * .86f).height(250.dp)
                        .align(Alignment.CenterStart).offset(x = (-18).dp, y = 4.dp),
                    variant = 2,
                )
                Column(
                    Modifier.align(Alignment.TopEnd).padding(top = 18.dp),
                    horizontalAlignment = Alignment.End,
                ) {
                    Text("自", fontSize = 76.sp, lineHeight = 78.sp, fontWeight = FontWeight.Black,
                        color = ink, fontFamily = FontFamily.SansSerif)
                    Text("我", fontSize = 76.sp, lineHeight = 78.sp, fontWeight = FontWeight.Black,
                        color = ink, fontFamily = FontFamily.SansSerif)
                }
                CutawayCaption("图版 01", Modifier.align(Alignment.BottomStart).padding(bottom = 14.dp))
            }
        }
        CutawayRule()
        Row(
            Modifier.fillMaxWidth().padding(vertical = 18.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CutawayProfileAvatar(avatar)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(profile?.nickname?.ifBlank { null } ?: "聆序用户", style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis, color = ink)
                val affiliation = listOfNotNull(profile?.school?.takeIf(String::isNotBlank),
                    profile?.grade?.takeIf(String::isNotBlank)).joinToString(" · ")
                if (affiliation.isNotBlank()) Text(affiliation, style = MaterialTheme.typography.bodySmall, color = muted)
                Text("ID ${profile?.userId ?: userId}", fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.labelSmall, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, color = muted)
            }
        }
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (error != null) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.width(2.dp).height(27.dp).background(MaterialTheme.colorScheme.error))
                Text(
                    "离线 · 本机资料可用",
                    Modifier.weight(1f).padding(start = 10.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                TextButton(onClick = onRefresh, enabled = !loading && !busy) { Text("重试") }
            }
        }
        CutawayProfileIndex("01", "编辑资料", !busy, onEdit)
        CutawayProfileIndex("02", "任务识别身份", !busy, onIdentity)
        CutawayProfileIndex("03", "我的档案", !busy, onArchives)
        CutawayProfileIndex("04", "每日简报", !busy, onBriefing)
        CutawayProfileIndex("05", "邀请同学", !busy, onInvite)
        CutawayReadingIndex()
    }
}

@Composable
private fun CutawayProfileAvatar(bytes: ByteArray?) {
    val bitmap = remember(bytes) {
        bytes?.let {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(it, 0, it.size, bounds)
            var sample = 1
            while (bounds.outWidth / sample > 128 || bounds.outHeight / sample > 128) sample *= 2
            BitmapFactory.decodeByteArray(it, 0, it.size, BitmapFactory.Options().apply { inSampleSize = sample })
        }
    }
    Box(Modifier.size(58.dp).background(MaterialTheme.colorScheme.onBackground), contentAlignment = Alignment.Center) {
        if (bitmap != null) Image(bitmap.asImageBitmap(), "账号头像", Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Text("我", color = MaterialTheme.colorScheme.background, fontWeight = FontWeight.Black, fontSize = 30.sp)
    }
}

@Composable
private fun CutawayProfileIndex(number: String, title: String, enabled: Boolean, onClick: () -> Unit) {
    CutawayRule()
    Row(
        modifier = Modifier.fillMaxWidth().clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = 60.dp).padding(vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        CutawayCaption(number)
        Text(title, modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onBackground.copy(alpha = if (enabled) 1f else .45f))
        Icon(Icons.AutoMirrored.Filled.ArrowForward, null, Modifier.size(19.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun CutawayReadingIndex() {
    var day by remember { mutableStateOf(LocalDate.now()) }
    var expanded by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        while (isActive) {
            day = LocalDate.now()
            delay(30_000)
        }
    }
    val reading = DailyReadings.forDate(day)
    CutawayRule()
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = { expanded = !expanded })
            .heightIn(min = 60.dp).padding(vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(18.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        CutawayCaption("06")
        Text("每日一读", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        Icon(if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
            if (expanded) "收起每日一读" else "展开每日一读", Modifier.size(22.dp))
    }
    Column(Modifier.padding(start = 36.dp, bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(reading.text, style = MaterialTheme.typography.bodyMedium,
            maxLines = if (expanded) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis)
        if (expanded) {
            CutawayCaption("${reading.author} · ${reading.source}")
            Text(reading.meaning, style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
