package com.meetingnotes.app.course

import com.meetingnotes.app.ui.theme.AdaptiveShape

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

@Composable
internal fun AcademicQrLoginPanel(
    image: ImageBitmap?,
    flow: AcademicQrFlow,
    onRefresh: () -> Unit,
    onSchoolPage: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
            .verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Outlined.QrCodeScanner, null, tint = MaterialTheme.colorScheme.secondary)
            Text("连接校园", color = MaterialTheme.colorScheme.secondary, style = MaterialTheme.typography.labelLarge)
        }
        Text("企微扫码登录", style = MaterialTheme.typography.headlineMedium)
        Text(
            "使用企业微信扫一扫，在手机上确认登录",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
        )
        Surface(
            modifier = Modifier.widthIn(max = 320.dp).fillMaxWidth(),
            shape = AdaptiveShape(RoundedCornerShape(26.dp)), color = Color.White,
            shadowElevation = 2.dp,
        ) {
            val cardSize = if (image != null) Modifier.aspectRatio(1f) else Modifier.heightIn(min = 180.dp)
            Box(Modifier.padding(24.dp).then(cardSize), contentAlignment = Alignment.Center) {
                when {
                    image != null -> Image(
                        image, contentDescription = "学校企业微信登录二维码",
                        modifier = Modifier.fillMaxSize(), filterQuality = FilterQuality.None,
                    )
                    flow.phase == AcademicQrPhase.SCANNED -> Icon(
                        Icons.Outlined.PhoneAndroid, null, Modifier.size(64.dp),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                    flow.busy -> CircularProgressIndicator(Modifier.size(36.dp))
                    else -> Icon(Icons.Outlined.Refresh, null, Modifier.size(48.dp), tint = Color(0xFF5F675F))
                }
            }
        }
        Surface(
            modifier = Modifier.widthIn(max = 360.dp).fillMaxWidth(),
            shape = AdaptiveShape(RoundedCornerShape(16.dp)),
            color = if (flow.phase == AcademicQrPhase.FAILED) {
                MaterialTheme.colorScheme.errorContainer
            } else if (flow.phase == AcademicQrPhase.SCANNED || flow.phase == AcademicQrPhase.COMPLETING) {
                MaterialTheme.colorScheme.tertiaryContainer
            } else {
                MaterialTheme.colorScheme.primaryContainer
            },
            contentColor = if (flow.phase == AcademicQrPhase.FAILED) {
                MaterialTheme.colorScheme.onErrorContainer
            } else if (flow.phase == AcademicQrPhase.SCANNED || flow.phase == AcademicQrPhase.COMPLETING) {
                MaterialTheme.colorScheme.onTertiaryContainer
            } else {
                MaterialTheme.colorScheme.onPrimaryContainer
            },
        ) {
            Text(
                flow.status,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 13.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                textAlign = TextAlign.Center,
            )
        }
        if (flow.phase != AcademicQrPhase.COMPLETING) {
            Button(enabled = !flow.busy, onClick = onRefresh,
                modifier = Modifier.widthIn(max = 320.dp).fillMaxWidth().heightIn(min = 48.dp)) {
                Text(if (flow.busy) "正在获取二维码…" else "刷新二维码")
            }
        }
        TextButton(onClick = onSchoolPage) { Text("使用学校网页登录") }
        Spacer(Modifier.height(4.dp))
        Text(
            "登录由学校与企业微信完成。登录成功后将自动进入课表查询。",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}
