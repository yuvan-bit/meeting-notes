package com.meetingnotes.app.ui

import com.meetingnotes.app.ui.theme.AdaptiveShape

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.automirrored.filled.Article
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.PersonOutline
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.meetingnotes.app.MeetingApp
import com.meetingnotes.app.data.AccountAvatarCache
import com.meetingnotes.app.data.AccountProfile
import com.meetingnotes.app.data.AccountProfileOptions
import com.meetingnotes.app.data.AccountProfileTransport
import com.meetingnotes.app.personal.DailyReadings
import com.meetingnotes.app.personal.PersonalProfileDialog
import com.meetingnotes.app.ui.cutaway.CutawayProfileScreen
import com.meetingnotes.app.ui.theme.LocalCutawayUi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.LocalDate

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AccountProfileScreen(
    onBack: (() -> Unit)? = null,
    onOpenSettings: () -> Unit = {},
    onOpenArchives: () -> Unit = {},
) {
    val context = LocalContext.current
    val container = (context.applicationContext as MeetingApp).container
    val settings = container.settings
    val transport = remember(settings) { AccountProfileTransport(settings) }
    val scope = rememberCoroutineScope()
    val avatarDraftFile = remember(settings.localDataOwnerScope) {
        AccountAvatarCache.draftFile(context.cacheDir, settings.localDataOwnerScope)
    }
    var profile by remember { mutableStateOf(settings.cachedAccountProfile()) }
    var busy by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var editing by rememberSaveable { mutableStateOf(false) }
    var confirmDiscard by rememberSaveable { mutableStateOf(false) }
    var nickname by rememberSaveable { mutableStateOf("") }
    var school by rememberSaveable { mutableStateOf("") }
    var grade by rememberSaveable { mutableStateOf<String?>(null) }
    var originalNickname by rememberSaveable { mutableStateOf("") }
    var originalSchool by rememberSaveable { mutableStateOf("") }
    var originalGrade by rememberSaveable { mutableStateOf<String?>(null) }
    var showGrades by rememberSaveable { mutableStateOf(false) }
    var showPersonal by remember { mutableStateOf(false) }
    var showInvites by remember { mutableStateOf(false) }
    var pendingAvatarPath by rememberSaveable { mutableStateOf("") }
    var pendingAvatarPreview by remember { mutableStateOf<ByteArray?>(null) }
    var cropBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var cropError by remember { mutableStateOf<String?>(null) }
    var removeAvatar by rememberSaveable { mutableStateOf(false) }
    var avatar by remember { mutableStateOf<ByteArray?>(null) }
    var reload by remember { mutableIntStateOf(0) }

    LaunchedEffect(avatarDraftFile, pendingAvatarPath) {
        pendingAvatarPreview = if (pendingAvatarPath == avatarDraftFile.absolutePath) {
            withContext(Dispatchers.IO) {
                runCatching {
                    avatarDraftFile.takeIf { it.isFile && it.length() <= AccountProfileTransport.MAX_IMAGE_BYTES }
                        ?.readBytes()
                }.getOrNull()
            }
        } else null
    }

    fun accept(value: AccountProfile) {
        settings.cacheAccountProfile(value)
        profile = value
        runCatching { container.accountIdentity.recordNickname(value.nickname.orEmpty(), value.updatedAt.orEmpty()) }
            .onFailure { error = "资料已同步，但本机昵称身份历史暂时无法更新。通知整理会保守处理，请重启后核对。" }
    }

    LaunchedEffect(reload) {
        loading = true
        error = null
        try { accept(container.api.getAccountProfile()) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) {
            error = if (profile != null) "当前显示本机缓存，联网后可刷新资料。" else "个人资料暂时无法同步，录音、缓存笔记和本地待办仍可离线使用。"
        } finally { loading = false }
    }

    LaunchedEffect(profile?.avatarAssetId) {
        val id = profile?.avatarAssetId
        avatar = null
        if (AccountAvatarCache.isValidAssetId(id)) {
            val assetId = id.orEmpty()
            val ownerScope = settings.localDataOwnerScope
            avatar = withContext(Dispatchers.IO) {
                AccountAvatarCache.readCached(context.cacheDir, ownerScope, assetId)
            }
            try {
                val bytes = transport.image(assetId)
                avatar = bytes
                withContext(Dispatchers.IO) { AccountAvatarCache.writeCached(context.cacheDir, ownerScope, assetId, bytes) }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* An offline avatar keeps the last validated local image. */ }
        }
    }

    val choosePhoto = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) scope.launch {
            busy = true
            error = null
            try {
                val bytes = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.use { stream ->
                        val out = ByteArrayOutputStream()
                        val buffer = ByteArray(32 * 1024)
                        while (true) {
                            val read = stream.read(buffer)
                            if (read < 0) break
                            require(out.size() + read <= AccountProfileTransport.MAX_IMAGE_BYTES) { "请选择 8 MiB 以内的图片" }
                            out.write(buffer, 0, read)
                        }
                        out.toByteArray()
                    } ?: throw IllegalArgumentException("暂时无法读取所选图片")
                }
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                require(bounds.outWidth > 0 && bounds.outHeight > 0 && bounds.outWidth.toLong() * bounds.outHeight <= 20_000_000) { "图片无法读取或像素过大，请换一张图片" }
                val prepared = withContext(Dispatchers.IO) { AvatarImageProcessing.loadForCrop(bytes) }
                cropError = null
                cropBitmap = prepared
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { error = failure.message ?: "图片读取失败，原头像已保留" }
            finally { busy = false }
        }
    }

    fun beginEdit() {
        nickname = profile?.nickname.orEmpty()
        school = profile?.school.orEmpty()
        grade = profile?.grade
        originalNickname = nickname
        originalSchool = school
        originalGrade = grade
        pendingAvatarPath = ""
        pendingAvatarPreview = null
        cropBitmap = null
        cropError = null
        removeAvatar = false
        error = null
        editing = true
    }

    val hasUnsavedChanges = nickname != originalNickname || school != originalSchool ||
        grade != originalGrade || pendingAvatarPath.isNotBlank() || removeAvatar

    fun requestLeaveEdit() {
        if (busy) return
        if (hasUnsavedChanges) confirmDiscard = true else editing = false
    }

    fun discardEdit() {
        confirmDiscard = false
        editing = false
        if (pendingAvatarPath == avatarDraftFile.absolutePath) runCatching { avatarDraftFile.delete() }
        pendingAvatarPath = ""
        pendingAvatarPreview = null
        cropBitmap = null
        cropError = null
        removeAvatar = false
        showGrades = false
    }

    fun removeDraftPhoto() {
        if (pendingAvatarPath == avatarDraftFile.absolutePath) runCatching { avatarDraftFile.delete() }
        pendingAvatarPath = ""
        pendingAvatarPreview = null
        removeAvatar = !profile?.avatarAssetId.isNullOrBlank()
    }

    fun confirmCrop(rect: AvatarCropRect) {
        val source = cropBitmap ?: return
        if (busy) return
        busy = true
        cropError = null
        scope.launch {
            try {
                val bytes = withContext(Dispatchers.IO) { AvatarImageProcessing.encodeCroppedAvatar(source, rect) }
                require(bytes.isNotEmpty() && bytes.size <= AccountProfileTransport.MAX_IMAGE_BYTES) {
                    "裁切后的头像过大，请重新选择图片"
                }
                withContext(Dispatchers.IO) {
                    avatarDraftFile.parentFile?.mkdirs()
                    avatarDraftFile.writeBytes(bytes)
                }
                pendingAvatarPreview = bytes
                pendingAvatarPath = avatarDraftFile.absolutePath
                removeAvatar = false
                cropError = null
                cropBitmap = null
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { cropError = failure.message ?: "头像裁切失败，请重试" }
            finally { busy = false }
        }
    }

    fun save() {
        val candidate = try {
            AccountProfileOptions.validate((profile ?: AccountProfile()).copy(nickname = nickname, school = school, grade = grade))
        } catch (failure: IllegalArgumentException) { error = failure.message; return }
        val avatarPath = pendingAvatarPath.takeIf { it == avatarDraftFile.absolutePath }
        busy = true
        error = null
        scope.launch {
            try {
                avatarPath?.let { path ->
                    val bytes = withContext(Dispatchers.IO) {
                        val file = File(path)
                        require(path == avatarDraftFile.absolutePath && file.isFile &&
                            file.length() in 1..AccountProfileTransport.MAX_IMAGE_BYTES) { "待上传照片不可用，请重新选择" }
                        file.readBytes()
                    }
                    val uploaded = transport.uploadAvatar(bytes)
                    uploaded.avatarAssetId?.takeIf(AccountAvatarCache::isValidAssetId)?.let { assetId ->
                        withContext(Dispatchers.IO) {
                            AccountAvatarCache.writeCached(context.cacheDir, settings.localDataOwnerScope, assetId, bytes)
                        }
                    }
                    accept(uploaded)
                    runCatching { avatarDraftFile.delete() }
                    pendingAvatarPath = ""
                    pendingAvatarPreview = null
                }
                if (removeAvatar) { accept(transport.removeAvatar()); removeAvatar = false }
                accept(container.api.updateAccountProfile(candidate))
                editing = false
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { error = failure.message ?: "保存失败，请联网后重试；已保存的资料仍保留" }
            finally { busy = false }
        }
    }

    Scaffold(
        topBar = {
            if (!LocalCutawayUi.current) {
                Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (onBack != null) IconButton(onClick = onBack, enabled = !busy) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") }
                    Text("账号资料", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    IconButton(onClick = onOpenSettings, enabled = !busy) { Icon(Icons.Filled.Settings, "设置") }
                }
            }
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { insets ->
        Box(
            modifier = Modifier.fillMaxSize().padding(insets),
            contentAlignment = Alignment.TopCenter,
        ) {
            if (LocalCutawayUi.current) {
                CutawayProfileScreen(
                    profile = profile,
                    userId = settings.deviceUserId,
                    avatar = if (editing && removeAvatar) null else avatar,
                    loading = loading,
                    busy = busy,
                    error = error,
                    onBack = onBack,
                    onSettings = onOpenSettings,
                    onEdit = ::beginEdit,
                    onRefresh = { reload++ },
                    onIdentity = { showPersonal = true },
                    onArchives = onOpenArchives,
                    onInvite = { showInvites = true },
                )
            } else {
            Column(
                Modifier.widthIn(max = 720.dp).fillMaxWidth().fillMaxHeight().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
            Card(shape = AdaptiveShape(RoundedCornerShape(26.dp)), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                Row(Modifier.fillMaxWidth().padding(20.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    AccountAvatar(if (editing && removeAvatar) null else avatar)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text(profile?.nickname?.ifBlank { null } ?: "聆序用户", style = MaterialTheme.typography.headlineSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(listOfNotNull(profile?.school, profile?.grade).joinToString(" · ").ifBlank { "学校与年级可稍后填写" }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(
                            "账号 ID · ${profile?.userId ?: settings.deviceUserId}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            error?.let {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = AdaptiveShape(RoundedCornerShape(16.dp)),
                ) {
                    Text(
                        it,
                        modifier = Modifier.fillMaxWidth().padding(14.dp),
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            if (!editing) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(onClick = ::beginEdit, enabled = !busy, modifier = Modifier.weight(1f)) { Text("编辑资料") }
                    OutlinedButton(onClick = { reload++ }, enabled = !loading, modifier = Modifier.weight(1f)) { Text("刷新") }
                }
            }
            ProfileLinkButton(
                icon = { Icon(Icons.Filled.PersonOutline, contentDescription = null) },
                title = "任务识别身份",
                description = "姓名、别名与角色，用于判断消息任务是否分配给你",
                enabled = !busy,
                onClick = { showPersonal = true },
            )
            ProfileLinkButton(
                icon = { Icon(Icons.Filled.FolderOpen, contentDescription = null) },
                title = "我的档案",
                description = "按项目整理录音、笔记与待办",
                enabled = !busy,
                onClick = onOpenArchives,
            )
            ProfileLinkButton(
                icon = { Icon(Icons.Filled.Share, contentDescription = null) },
                title = "邀请同学",
                description = "生成邀请码，邀请同学注册聆序",
                enabled = !busy,
                onClick = { showInvites = true },
            )
            }
            }
        }
    }
    if (editing) {
        Dialog(
            onDismissRequest = {
                if (cropBitmap != null) {
                    if (!busy) {
                        cropBitmap = null
                        cropError = null
                    }
                } else {
                    requestLeaveEdit()
                }
            },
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
                if (cropBitmap != null) {
                    Box(Modifier.fillMaxSize().padding(windowInsets.asPaddingValues())) {
                        AvatarCropPanel(
                            bitmap = cropBitmap!!,
                            busy = busy,
                            error = cropError,
                            onCancel = {
                                if (!busy) {
                                    cropBitmap = null
                                    cropError = null
                                }
                            },
                            onConfirm = ::confirmCrop,
                        )
                    }
                } else Column(Modifier.fillMaxSize().padding(windowInsets.asPaddingValues())) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(start = 8.dp, end = 20.dp, top = 6.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(onClick = ::requestLeaveEdit, enabled = !busy) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回账号资料")
                        }
                        Column(Modifier.weight(1f)) {
                            Text("账号资料", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                            Text("编辑资料", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                        }
                    }
                    Column(
                        modifier = Modifier.widthIn(max = 720.dp).fillMaxWidth().weight(1f)
                            .align(Alignment.CenterHorizontally).verticalScroll(rememberScrollState())
                            .padding(horizontal = 20.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Card(shape = AdaptiveShape(RoundedCornerShape(24.dp)), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                            Row(
                                Modifier.fillMaxWidth().padding(18.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                            ) {
                                AccountAvatar(if (removeAvatar) null else pendingAvatarPreview ?: avatar)
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(nickname.ifBlank { "聆序用户" }, style = MaterialTheme.typography.titleLarge,
                                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    Text(listOfNotNull(school.takeIf(String::isNotBlank), grade).joinToString(" · ").ifBlank { "学校与年级可稍后填写" },
                                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                Text("头像", style = MaterialTheme.typography.titleMedium)
                                FlowRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    OutlinedButton(onClick = { choosePhoto.launch("image/*") }, enabled = !busy) { Text("选择本地照片") }
                                    TextButton(onClick = ::removeDraftPhoto, enabled = !busy) { Text("移除照片") }
                                }
                                Text(
                                    "支持 JPEG、PNG、WebP，最多 8 MiB；选好后可拖动、缩放自由裁切。保存后头像会上传至你的账号并显示在今日页右上角。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                OutlinedTextField(
                                    nickname, { nickname = it.take(128) }, label = { Text("昵称") },
                                    supportingText = { Text("最多 32 个字符，无需真实姓名") },
                                    enabled = !busy, singleLine = true, modifier = Modifier.fillMaxWidth(),
                                )
                                OutlinedTextField(
                                    school, { school = it.take(200) }, label = { Text("学校（选填）") },
                                    enabled = !busy, singleLine = true, modifier = Modifier.fillMaxWidth(),
                                )
                                Box {
                                    OutlinedButton(onClick = { showGrades = true }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                                        Text(grade ?: "年级（选填）")
                                    }
                                    DropdownMenu(expanded = showGrades, onDismissRequest = { showGrades = false }) {
                                        DropdownMenuItem(text = { Text("暂不填写") }, onClick = { grade = null; showGrades = false })
                                        AccountProfileOptions.grades.forEach { option ->
                                            DropdownMenuItem(text = { Text(option) }, onClick = { grade = option; showGrades = false })
                                        }
                                    }
                                }
                                error?.let { message ->
                                    Surface(color = MaterialTheme.colorScheme.errorContainer, shape = AdaptiveShape(RoundedCornerShape(14.dp))) {
                                        Text(message, Modifier.fillMaxWidth().padding(12.dp),
                                            color = MaterialTheme.colorScheme.onErrorContainer,
                                            style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                            }
                        }
                    }
                    Row(
                        modifier = Modifier.widthIn(max = 720.dp).fillMaxWidth().align(Alignment.CenterHorizontally)
                            .padding(horizontal = 20.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        OutlinedButton(onClick = ::requestLeaveEdit, enabled = !busy,
                            modifier = Modifier.weight(1f).heightIn(min = 52.dp)) { Text("取消") }
                        Button(onClick = ::save, enabled = !busy,
                            modifier = Modifier.weight(1f).heightIn(min = 52.dp)) {
                            if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                            else Text("保存")
                        }
                    }
                }
            }
        }
    }
    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Text("放弃未保存的资料？") },
            text = { Text("你修改的昵称、学校、年级或头像将不会保存。") },
            confirmButton = {
                TextButton(onClick = ::discardEdit) { Text("放弃更改", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmDiscard = false }) { Text("继续编辑") } },
        )
    }
    if (showPersonal) PersonalProfileDialog(store = container.personalProfiles, api = container.api, syncController = { container.personalProfileSyncController() }, onClose = { showPersonal = false })
    if (showInvites) InviteFriendsDialog(api = container.api, onClose = { showInvites = false })
}

@Composable
private fun ProfileLinkButton(
    icon: @Composable () -> Unit,
    title: String,
    description: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth().heightIn(min = 72.dp),
        shape = AdaptiveShape(RoundedCornerShape(18.dp)),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            icon()
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(
                    description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null)
        }
    }
}

@Composable
private fun AccountAvatar(raw: ByteArray?) {
    val bitmap = remember(raw) { raw?.let { bytes ->
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (bounds.outWidth / sample > 512 || bounds.outHeight / sample > 512) sample *= 2
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    } }
    Box(Modifier.size(76.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer), contentAlignment = Alignment.Center) {
        if (bitmap != null) Image(bitmap.asImageBitmap(), "账号头像", Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Icon(Icons.Filled.AccountCircle, "账号头像", Modifier.size(50.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer)
    }
}
