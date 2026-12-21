package com.meetingnotes.app.ui

import com.meetingnotes.app.ui.theme.AdaptiveShape

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.meetingnotes.app.data.ApiClient
import com.meetingnotes.app.data.AccountEmailValidation
import com.meetingnotes.app.data.AccountNicknameValidation
import com.meetingnotes.app.data.NetworkPolicy
import com.meetingnotes.app.data.LocalDataOwnerMismatch
import com.meetingnotes.app.data.PairResponse
import com.meetingnotes.app.data.SettingsStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** A short account session grants this phone its own device credential, then ends. */
@Composable
fun AccountScreen(
    api: ApiClient,
    serverUrl: String,
    deviceName: String,
    captureMode: Boolean,
    busy: Boolean,
    onBusyChange: (Boolean) -> Unit,
    verifyOwner: (String, String) -> Unit,
    onPaired: (PairResponse) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var registering by remember(serverUrl) { mutableStateOf(false) }
    var email by remember(serverUrl) { mutableStateOf("") }
    var inviteCode by remember(serverUrl) { mutableStateOf("") }
    var verificationCode by remember(serverUrl) { mutableStateOf("") }
    var verificationSentFor by remember(serverUrl) { mutableStateOf<Pair<String, String>?>(null) }
    var verificationNotice by remember(serverUrl) { mutableStateOf<String?>(null) }
    var resendCooldown by remember(serverUrl) { mutableStateOf(0) }
    var requestingCode by remember(serverUrl) { mutableStateOf(false) }
    var nickname by remember(serverUrl) { mutableStateOf("") }
    // Credentials intentionally never enter saved instance state or preferences.
    var password by remember(serverUrl) { mutableStateOf("") }
    var confirmPassword by remember(serverUrl) { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    var error by remember(serverUrl) { mutableStateOf<String?>(null) }
    var progress by remember { mutableStateOf<String?>(null) }

    fun registrationIdentity(emailValue: String = email, inviteValue: String = inviteCode): Pair<String, String> =
        emailValue.trim().lowercase() to inviteValue.trim()

    fun invalidateVerification() {
        verificationCode = ""
        verificationSentFor = null
        verificationNotice = null
        resendCooldown = 0
    }

    LaunchedEffect(resendCooldown) {
        if (resendCooldown > 0) {
            delay(1_000L)
            resendCooldown -= 1
        }
    }

    fun sendVerificationCode() {
        if (busy || requestingCode) return
        val normalizedServer = SettingsStore.normalizeUrl(serverUrl)
        val cleanEmail = email.trim()
        val cleanInvite = inviteCode.trim()
        error = when {
            normalizedServer.isBlank() -> "连接服务暂未配置，请联系管理员获取更新"
            NetworkPolicy.validate(normalizedServer) != null -> NetworkPolicy.validate(normalizedServer)
            !AccountEmailValidation.isValid(cleanEmail) -> "请输入有效的邮箱地址"
            cleanInvite.length < 16 -> "请填写管理员提供的完整邀请"
            else -> null
        }
        if (error != null) return
        requestingCode = true
        onBusyChange(true)
        progress = "正在申请验证码…"
        scope.launch {
            try {
                api.requestRegistrationCode(normalizedServer, cleanInvite, cleanEmail)
                verificationSentFor = registrationIdentity(cleanEmail, cleanInvite)
                verificationCode = ""
                verificationNotice = "如果邀请码有效，请查收验证码。"
                resendCooldown = 60
                error = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: "无法申请验证码，请稍后再试"
            } finally {
                progress = null
                requestingCode = false
                onBusyChange(false)
            }
        }
    }

    fun submit() {
        if (busy || requestingCode) return
        val normalizedServer = SettingsStore.normalizeUrl(serverUrl)
        val cleanEmail = email.trim()
        error = when {
            normalizedServer.isBlank() -> "连接服务暂未配置，请联系管理员获取更新"
            deviceName.isBlank() -> "请填写设备名称"
            NetworkPolicy.validate(normalizedServer) != null -> NetworkPolicy.validate(normalizedServer)
            !AccountEmailValidation.isValid(cleanEmail) -> "请输入有效的邮箱地址"
            password.isEmpty() -> "请输入密码"
            registering && password.length < 15 -> "密码至少需要 15 位"
            registering && password != confirmPassword -> "两次输入的密码不一致"
            registering && inviteCode.trim().length < 16 -> "请填写管理员提供的完整邀请"
            registering && verificationSentFor != registrationIdentity() -> "请先申请验证码；如果邀请码有效，请查收邮件"
            registering && !verificationCode.matches(Regex("[0-9]{6}")) -> "请输入邮件中的 6 位验证码"
            else -> null
        }
        if (error != null) return
        val submittedNickname = if (registering) {
            try { AccountNicknameValidation.validate(nickname) }
            catch (failure: IllegalArgumentException) { error = failure.message; return }
        } else null
        val submittedPassword = password
        val submittedInvite = inviteCode.trim()
        val submittedVerificationCode = verificationCode
        val submittedDevice = deviceName.trim()
        val submittedKind = if (captureMode) "capture" else "main"
        val createAccount = registering
        onBusyChange(true)
        progress = if (createAccount) "正在创建账号…" else "正在登录…"
        scope.launch {
            var sessionToken: String? = null
            var paired: PairResponse? = null
            try {
                val session = if (createAccount) {
                    api.registerAccount(
                        normalizedServer, submittedInvite, cleanEmail, submittedPassword,
                        submittedVerificationCode, submittedNickname,
                    )
                } else {
                    api.loginAccount(normalizedServer, cleanEmail, submittedPassword)
                }
                sessionToken = session.token
                verifyOwner(normalizedServer, session.user.id)
                password = ""
                confirmPassword = ""
                progress = "正在连接这台手机…"
                val code = api.accountPhonePairingCode(normalizedServer, session.token)
                val result = api.pair(normalizedServer, code, submittedDevice, submittedKind)
                check(result.userId == session.user.id) { "服务器返回的账号身份不一致，请重新连接" }
                verifyOwner(normalizedServer, result.userId)
                paired = result
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: "连接失败，请稍后再试"
                if (createAccount && sessionToken != null) {
                    registering = false
                    if (e !is LocalDataOwnerMismatch) {
                        error = "账号已创建，请登录后重试连接。${error.orEmpty()}"
                    }
                }
            } finally {
                password = ""
                confirmPassword = ""
                // No account token survives this connection attempt, even if pairing fails.
                val tokenToRevoke = sessionToken
                if (tokenToRevoke != null) {
                    withContext(NonCancellable) {
                        withTimeoutOrNull(3_000L) {
                            runCatching { api.logoutAccount(normalizedServer, tokenToRevoke) }
                        }
                    }
                }
                sessionToken = null
                progress = null
                onBusyChange(false)
            }
            paired?.let { result ->
                if (createAccount) {
                    inviteCode = ""
                    invalidateVerification()
                }
                try {
                    onPaired(result)
                } catch (e: Exception) {
                    error = e.message ?: "无法保存连接，请稍后再试"
                    if (createAccount) registering = false
                }
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            listOf(false to "登录", true to "邀请注册").forEach { (isRegistering, label) ->
                val selected = registering == isRegistering
                Surface(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .selectable(
                            selected = selected,
                            enabled = !busy && !requestingCode,
                            role = Role.Tab,
                            onClick = {
                                registering = isRegistering
                                error = null
                                password = ""
                                confirmPassword = ""
                            },
                        ),
                    shape = AdaptiveShape(RoundedCornerShape(14.dp)),
                    color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                ) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            label,
                            style = MaterialTheme.typography.labelLarge,
                            color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
        if (registering) {
            OutlinedTextField(
                value = nickname, onValueChange = { nickname = it.take(128); error = null },
                label = { Text("昵称") }, placeholder = { Text("你希望显示的名字") },
                supportingText = { Text("最多 32 个字符，无需真实姓名") },
                singleLine = true, enabled = !busy && !requestingCode, modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = inviteCode, onValueChange = {
                    if (inviteCode != it) invalidateVerification()
                    inviteCode = it.take(128)
                    error = null
                },
                label = { Text("邀请码") }, placeholder = { Text("请输入管理员提供的邀请码") },
                supportingText = { Text("如果邀请绑定了邮箱，这里填写的邮箱必须与邀请一致") },
                singleLine = true, enabled = !busy && !requestingCode,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        OutlinedTextField(
            value = email, onValueChange = {
                if (email != it) invalidateVerification()
                email = it.take(254)
                error = null
            },
            label = { Text("邮箱") }, placeholder = { Text("name@example.com") },
            singleLine = true, enabled = !busy && !requestingCode,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next),
            modifier = Modifier.fillMaxWidth(),
        )
        if (registering) {
            Button(
                onClick = { sendVerificationCode() },
                enabled = !busy && !requestingCode && resendCooldown == 0,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) {
                if (requestingCode) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                } else {
                    Text(if (resendCooldown > 0) "${resendCooldown} 秒后可重新申请" else "申请邮箱验证码")
                }
            }
            OutlinedTextField(
                value = verificationCode,
                onValueChange = { verificationCode = it.filter { char -> char in '0'..'9' }.take(6); error = null },
                label = { Text("邮箱验证码") },
                placeholder = { Text("6 位数字") },
                supportingText = { Text(verificationNotice ?: "仅当邀请码有效时，系统才会发送验证码") },
                singleLine = true,
                enabled = !busy && !requestingCode,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Next),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        OutlinedTextField(
            value = password, onValueChange = { password = it.take(256) },
            label = { Text(if (registering) "密码（至少 15 位）" else "密码") },
            singleLine = true, enabled = !busy && !requestingCode,
            visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = { TextButton(onClick = { showPassword = !showPassword }) { Text(if (showPassword) "隐藏" else "显示") } },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password,
                imeAction = if (registering) ImeAction.Next else ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { submit() }),
            modifier = Modifier.fillMaxWidth(),
        )
        if (registering) {
            OutlinedTextField(
                value = confirmPassword, onValueChange = { confirmPassword = it.take(256) },
                label = { Text("再次输入密码") }, singleLine = true, enabled = !busy && !requestingCode,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { submit() }), modifier = Modifier.fillMaxWidth(),
            )
        }
        if (error != null) {
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                shape = AdaptiveShape(RoundedCornerShape(14.dp)),
            ) {
                Text(
                    error.orEmpty(),
                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        Button(onClick = { submit() }, enabled = !busy && !requestingCode && serverUrl.isNotBlank(), modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
            if (busy) {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
            } else {
                Text(if (registering) "注册并连接" else "登录并连接")
            }
        }
        Text(
            progress ?: "一台手机绑定一个账号。密码仅用于本次登录，不会保存在手机上。",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
