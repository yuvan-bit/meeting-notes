package com.meetingnotes.app.course

import com.meetingnotes.app.ui.theme.AdaptiveShape
import com.meetingnotes.app.ui.rememberDialogWindowInsets

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/**
 * Lets the student choose a supported school portal, the existing WeCom entry,
 * or another school's HTTPS portal for the generic KINGOSOFT reader.
 */
@Composable
internal fun AcademicPortalChooserDialog(
    onClose: () -> Unit,
    onOpenLegacy: () -> Unit,
    onOpenSchool: (AcademicSchool) -> Unit,
) {
    var url by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    val colors = MaterialTheme.colorScheme
    fun submitUrl() {
        try {
            val school = customAcademicSchool(url)
            error = ""
            onOpenSchool(school)
        } catch (e: IllegalArgumentException) {
            error = e.message ?: "请输入有效的 HTTPS 学校教务网址。"
        }
    }
    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        val windowInsets = rememberDialogWindowInsets()
        Surface(
            modifier = Modifier.widthIn(max = 600.dp).fillMaxWidth(0.94f).fillMaxHeight(0.9f),
            shape = AdaptiveShape(RoundedCornerShape(24.dp)),
            color = colors.background,
        ) {
            Column(
                Modifier.fillMaxWidth().padding(windowInsets.asPaddingValues())
                    .verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(top = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("连接学校教务", style = MaterialTheme.typography.titleLarge)
                        Text(
                            "学生自行在内嵌网页登录，应用不读取或保存账号密码。",
                            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                        )
                    }
                    TextButton(onClick = onClose) { Text("关闭") }
                }
                Text("已适配学校", style = MaterialTheme.typography.titleSmall, color = colors.onSurfaceVariant)
                PortalChoiceCard(
                    title = "湖北商贸学院",
                    badge = "企微扫码",
                    detail = "原企微扫码教务入口，仍按当前页面读取课表。",
                    onClick = onOpenLegacy,
                )
                AcademicSchoolDirectory.schools.forEach { school ->
                    PortalChoiceCard(
                        title = school.name,
                        badge = school.system.label,
                        detail = "学生自行登录；进入“教学安排 → 学期课表”后读取。",
                        onClick = { onOpenSchool(school) },
                    )
                }
                Surface(
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    color = colors.surfaceVariant, shape = AdaptiveShape(RoundedCornerShape(16.dp)),
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("其他学校教务网址", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "输入学校教务系统的 HTTPS 网址。当前通用网页适配支持青果（KINGOSOFT）教务的整学期课表。",
                            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                        )
                        OutlinedTextField(
                            value = url,
                            onValueChange = { if (it.length <= 2048) { url = it; error = "" } },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            label = { Text("学校教务网址") },
                            placeholder = { Text("https://jw.example.edu.cn/cas/login.action") },
                            isError = error.isNotBlank(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                            keyboardActions = KeyboardActions(onGo = { if (url.isNotBlank()) submitUrl() }),
                        )
                        if (error.isNotBlank()) {
                            Text(error, style = MaterialTheme.typography.bodySmall, color = colors.error)
                        }
                        Button(
                            onClick = ::submitUrl,
                            enabled = url.isNotBlank(),
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        ) { Text("打开网页并自行登录") }
                        Text(
                            "只打开 https 学校域名；登录凭据、验证码和 Cookie 只留在本次网页会话，关闭后清除。",
                            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PortalChoiceCard(title: String, badge: String, detail: String, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = AdaptiveShape(RoundedCornerShape(18.dp)),
        color = colors.surface,
        border = BorderStroke(1.dp, colors.outlineVariant),
    ) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(detail, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
            Surface(color = colors.secondaryContainer, shape = AdaptiveShape(RoundedCornerShape(10.dp))) {
                Text(
                    badge,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.onSecondaryContainer,
                )
            }
        }
    }
}
