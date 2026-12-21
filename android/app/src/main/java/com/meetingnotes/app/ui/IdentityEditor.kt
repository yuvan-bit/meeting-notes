package com.meetingnotes.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.meetingnotes.app.personal.PersonalActions

@Composable
fun IdentityEditor(app: String, title: String) {
    val context = LocalContext.current
    var profile by remember(app, title) { mutableStateOf(PersonalActions.read(context, app, title)) }
    var show by remember(app, title) { mutableStateOf(false) }
    TextButton(onClick = { show = true }) {
        Text(if (profile.direct) "私聊 · 编辑身份" else if (profile.names.isEmpty() && profile.groups.isEmpty())
            "设置我在这里的身份" else "群聊 · 编辑身份")
    }
    if (!show) return
    var names by remember(profile) { mutableStateOf(profile.names.joinToString("，")) }
    var groups by remember(profile) { mutableStateOf(profile.groups.joinToString("，")) }
    var direct by remember(profile) { mutableStateOf(profile.direct) }
    var all by remember(profile) { mutableStateOf(profile.everyone) }
    AlertDialog(onDismissRequest = { show = false }, title = {
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text("设置消息身份")
            Text(title, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
    }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("仅在本机生效。设置后，应用会用这些信息判断消息是否属于你。")
            Text("只有明确提到本人、所属组别或已开启的全员任务才会整理为待办；群聊中未点名的“你”不会单独进入待确认。",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .toggleable(value = direct, role = Role.Switch, onValueChange = { direct = it }),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("一对一私聊", Modifier.weight(1f))
                Switch(checked = direct, onCheckedChange = null)
            }
            OutlinedTextField(names, { names = it.take(160) }, label = { Text("我的昵称或姓名") }, singleLine = true)
            if (!direct) {
                OutlinedTextField(groups, { groups = it.take(160) }, label = { Text("组别或角色，如第二组、班长") }, singleLine = true)
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .toggleable(value = all, role = Role.Switch, onValueChange = { all = it }),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("接收本群全员任务", Modifier.weight(1f))
                    Switch(checked = all, onCheckedChange = null)
                }
            }
        }
    }, confirmButton = {
        TextButton(onClick = {
            PersonalActions.save(context, app, title, names, if (direct) "" else groups, direct, all)
            profile = PersonalActions.read(context, app, title)
            show = false
        }) { Text("保存") }
    }, dismissButton = { TextButton(onClick = { show = false }) { Text("取消") } })
}
