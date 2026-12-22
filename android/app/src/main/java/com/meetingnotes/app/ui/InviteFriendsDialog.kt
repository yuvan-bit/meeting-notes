package com.meetingnotes.app.ui

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.meetingnotes.app.data.AccountInvite
import com.meetingnotes.app.data.AccountInviteList
import com.meetingnotes.app.data.ApiClient
import com.meetingnotes.app.data.CreatedAccountInvite
import com.meetingnotes.app.data.formatInviteExpiry
import com.meetingnotes.app.data.inviteStatusLabel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * Per-account invite codes. Raw codes are shown once right after creation and
 * kept only in this dialog's memory; the server stores hashes only.
 */
@Composable
fun InviteFriendsDialog(api: ApiClient, onClose: () -> Unit) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    var summary by remember { mutableStateOf<AccountInviteList?>(null) }
    var created by remember { mutableStateOf<CreatedAccountInvite?>(null) }
    var loading by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var copied by remember { mutableStateOf(false) }
    var confirmRevokeId by remember { mutableStateOf<String?>(null) }

    fun load() {
        scope.launch {
            loading = true
            try {
                summary = api.listAccountInvites()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error = failure.message ?: "暂时无法读取邀请码，请稍后再试"
            } finally {
                loading = false
            }
        }
    }

    LaunchedEffect(Unit) { load() }

    fun createInvite() {
        if (busy) return
        busy = true
        error = null
        copied = false
        confirmRevokeId = null
        scope.launch {
            try {
                val invite = api.createAccountInvite().invite
                created = invite
                copied = false
                val refreshed = try {
                    api.listAccountInvites()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
                if (refreshed != null) summary = refreshed
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error = failure.message ?: "生成失败，请稍后再试"
            } finally {
                busy = false
            }
        }
    }

    fun revokeInvite(invite: AccountInvite) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                api.revokeAccountInvite(invite.id)
                if (created?.id == invite.id) created = null
                summary = api.listAccountInvites()
                confirmRevokeId = null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error = failure.message ?: "撤销失败，请稍后再试"
                confirmRevokeId = null
                val refreshed = try {
                    api.listAccountInvites()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
                if (refreshed != null) summary = refreshed
            } finally {
                busy = false
            }
        }
    }

    fun copyCode(code: String) {
        clipboard.setText(AnnotatedString(code))
        copied = true
        error = null
    }

    fun shareCode(invite: CreatedAccountInvite) {
        val text = buildString {
            append("我在用语聆序记录课堂和会议，注册时填写邀请码：")
            append(invite.code)
            if (invite.expiresAt.isNotBlank()) {
                append("（")
                append(formatInviteExpiry(invite.expiresAt))
                append(" 前有效）")
            }
        }
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }
        runCatching { context.startActivity(Intent.createChooser(send, "分享邀请码")) }
            .onFailure { error = "无法打开系统分享，请复制邀请码后发送" }
    }

    val remainingActive = summary?.remainingActive ?: 0
    val remainingDaily = summary?.remainingDaily ?: 0
    val canCreate = summary != null && !loading && !busy && remainingActive > 0 && remainingDaily > 0

    Dialog(
        onDismissRequest = { if (!busy) onClose() },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
            dismissOnBackPress = !busy,
            dismissOnClickOutside = false,
        ),
    ) {
        val windowInsets = rememberDialogWindowInsets()
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background,
        ) {
            Column(Modifier.fillMaxSize().padding(windowInsets.asPaddingValues())) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(start = 8.dp, end = 16.dp, top = 6.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onClose, enabled = !busy) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回账号资料")
                    }
                    Column(Modifier.weight(1f)) {
                        Text(
                            "账号资料",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            "邀请同学",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
                Column(
                    modifier = Modifier.widthIn(max = 720.dp).fillMaxWidth().weight(1f)
                        .align(Alignment.CenterHorizontally).verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Card(
                        shape = RoundedCornerShape(24.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    ) {
                        Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("邀请同学一起用语聆序", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            Text(
                                "生成邀请码发给同学，对方用这个邀请码加自己的邮箱验证码完成注册。每台手机绑定一个账号，邀请码只对未注册的新邮箱生效。",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (summary != null) {
                                Text(
                                    "今日还可生成 ${summary?.remainingDaily} 个 · 同时可保留 ${summary?.remainingActive} 个可用邀请码",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }

                    if (error != null) {
                        Surface(
                            color = MaterialTheme.colorScheme.errorContainer,
                            shape = RoundedCornerShape(16.dp),
                        ) {
                            Text(
                                error.orEmpty(),
                                modifier = Modifier.fillMaxWidth().padding(14.dp),
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }

                    created?.let { invite ->
                        Card(
                            shape = RoundedCornerShape(24.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                        ) {
                            Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text(
                                    "新邀请码（只显示这一次）",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                )
                                Surface(
                                    shape = RoundedCornerShape(14.dp),
                                    color = MaterialTheme.colorScheme.surface,
                                ) {
                                    SelectionContainer {
                                        Text(
                                            invite.code,
                                            modifier = Modifier.fillMaxWidth().padding(14.dp),
                                            fontFamily = FontFamily.Monospace,
                                            style = MaterialTheme.typography.titleSmall,
                                            color = MaterialTheme.colorScheme.onSurface,
                                        )
                                    }
                                }
                                Text(
                                    "有效期至 ${formatInviteExpiry(invite.expiresAt)}。关闭后无法再次查看，丢失请撤销后重新生成。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                )
                                Button(
                                    onClick = { copyCode(invite.code) },
                                    enabled = !busy,
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                ) {
                                    Text(if (copied) "已复制，去发给同学吧" else "复制邀请码")
                                }
                                OutlinedButton(
                                    onClick = { shareCode(invite) },
                                    enabled = !busy,
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                ) {
                                    Text("分享给同学")
                                }
                            }
                        }
                    }

                    Button(
                        onClick = { createInvite() },
                        enabled = canCreate,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                    ) {
                        if (busy) {
                            CircularProgressIndicator(
                                Modifier.size(20.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary,
                            )
                        } else {
                            Text("生成邀请码")
                        }
                    }
                    if (summary != null && !canCreate && !busy) {
                        Text(
                            when {
                                remainingDaily <= 0 -> "今天的生成额度已用完，明天再试。"
                                remainingActive <= 0 -> "可用邀请码已达同时保留上限，请使用或撤销后再生成。"
                                else -> ""
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    Card(
                        shape = RoundedCornerShape(24.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    ) {
                        Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("我的邀请码", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            if (loading && summary == null) {
                                Box(Modifier.fillMaxWidth().padding(vertical = 12.dp), contentAlignment = Alignment.Center) {
                                    CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                                }
                            } else if (summary?.invites.isNullOrEmpty()) {
                                Text(
                                    "还没有邀请码。生成后发给同学，对方注册时填写即可。",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            } else {
                                summary?.invites?.forEachIndexed { index, invite ->
                                    if (index > 0) HorizontalDivider()
                                    InviteRow(
                                        invite = invite,
                                        busy = busy,
                                        confirming = confirmRevokeId == invite.id,
                                        onAskRevoke = { confirmRevokeId = invite.id; error = null },
                                        onCancelRevoke = { if (!busy) confirmRevokeId = null },
                                        onConfirmRevoke = { revokeInvite(invite) },
                                    )
                                }
                            }
                            TextButton(
                                onClick = { load() },
                                enabled = !loading && !busy,
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text(if (loading) "刷新中…" else "刷新状态")
                            }
                        }
                    }
                    Text(
                        "服务器只保存邀请码的哈希，不保存可再次显示的明文；邀请码用于注册新账号，不会获得他人的密码或邮箱。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 12.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun InviteRow(
    invite: AccountInvite,
    busy: Boolean,
    confirming: Boolean,
    onAskRevoke: () -> Unit,
    onCancelRevoke: () -> Unit,
    onConfirmRevoke: () -> Unit,
) {
    val active = invite.status == "active"
    Column(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    inviteStatusLabel(invite.status),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    "有效期至 ${formatInviteExpiry(invite.expiresAt)} · 已使用 ${invite.usedCount}/${invite.maxUses}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (active && !confirming) {
                TextButton(onClick = onAskRevoke, enabled = !busy, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text("撤销")
                }
            }
        }
        if (active && confirming) {
            Text(
                "撤销后该邀请码立即失效，已注册的账号不受影响。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = onCancelRevoke, enabled = !busy, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text("取消")
                }
                OutlinedButton(onClick = onConfirmRevoke, enabled = !busy, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text("确认撤销")
                }
            }
        }
    }
}
