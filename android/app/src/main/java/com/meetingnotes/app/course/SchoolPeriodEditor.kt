package com.meetingnotes.app.course

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
internal fun SchoolPeriodEditor(
    periods: List<SchoolPeriod>,
    onClose: () -> Unit,
    onSave: (List<SchoolPeriod>) -> Unit,
) {
    var text by remember { mutableStateOf(periods.joinToString("\n") { "${it.start}-${it.end}" }) }
    var error by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("调整学校作息") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("课表已按识别到的节次和时间自动适配。需要补充钟点时，可从第 1 节起，每行填写一节。")
                OutlinedTextField(
                    value = text, onValueChange = { text = it.take(4096); error = "" },
                    label = { Text("每节课的起止时间") },
                    placeholder = { Text("08:10-08:55\n09:05-09:50") },
                    modifier = Modifier.fillMaxWidth(), minLines = 4, maxLines = 10,
                    isError = error.isNotBlank(),
                )
                Text("留空可恢复自动适配。补充的作息用于缺少钟点的课程，课程自带的时间优先显示。",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            TextButton(onClick = {
                try {
                    onSave(readSchoolPeriods(text))
                } catch (failure: IllegalArgumentException) {
                    error = failure.message ?: "请检查每节课的起止时间。"
                }
            }) { Text("保存作息") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("取消") } },
    )
}
