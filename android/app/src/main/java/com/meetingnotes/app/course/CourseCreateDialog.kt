package com.meetingnotes.app.course

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.ZoneId

private val weekdayLabels = listOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")

/** Manual course entry: expands one weekly slot across its teaching weeks. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CourseCreateDialog(
    existing: Semester?,
    timezone: String,
    onClose: () -> Unit,
    onSave: (Semester) -> Unit,
) {
    val zone = remember(timezone) { runCatching { ZoneId.of(timezone) }.getOrDefault(ZoneId.systemDefault()) }
    val today = remember(zone) { LocalDate.now(zone) }
    val defaultWeeks = existing?.weeks ?: 20
    var title by remember { mutableStateOf("") }
    var weekday by remember { mutableIntStateOf(today.dayOfWeek.value) }
    var start by remember { mutableStateOf("08:00") }
    var end by remember { mutableStateOf("09:40") }
    var firstWeek by remember { mutableStateOf("1") }
    var lastWeek by remember { mutableStateOf(defaultWeeks.toString()) }
    var location by remember { mutableStateOf("") }
    var teacher by remember { mutableStateOf("") }
    var monday by remember { mutableStateOf(CourseDraft.defaultMonday(today)) }
    var weeks by remember { mutableStateOf("20") }
    var error by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("新建课程") },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (existing == null) {
                    Text(
                        "当前还没有课表，将按下面的开学日期和教学周数新建学期。保存后仍可在菜单“学期信息”中调整名称和时区。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = monday,
                            onValueChange = { monday = it.take(10); error = "" },
                            label = { Text("第一周周一") },
                            placeholder = { Text("2026-09-07") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedTextField(
                            value = weeks,
                            onValueChange = { weeks = it.filter(Char::isDigit).take(2); error = "" },
                            label = { Text("教学周数") },
                            singleLine = true,
                            modifier = Modifier.width(104.dp),
                        )
                    }
                }
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it.take(80); error = "" },
                    label = { Text("课程名称") },
                    placeholder = { Text("例如：高等数学") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text("上课星期", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    weekdayLabels.forEachIndexed { index, label ->
                        FilterChip(
                            selected = weekday == index + 1,
                            onClick = { weekday = index + 1; error = "" },
                            label = { Text(label) },
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = start,
                        onValueChange = { start = it.take(5); error = "" },
                        label = { Text("开始时间") },
                        placeholder = { Text("08:00") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = end,
                        onValueChange = { end = it.take(5); error = "" },
                        label = { Text("结束时间") },
                        placeholder = { Text("09:40") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = firstWeek,
                        onValueChange = { firstWeek = it.filter(Char::isDigit).take(2); error = "" },
                        label = { Text("起始周") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = lastWeek,
                        onValueChange = { lastWeek = it.filter(Char::isDigit).take(2); error = "" },
                        label = { Text("结束周") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                }
                Text(
                    "共 ${existing?.weeks ?: weeks.toIntOrNull() ?: 0} 个教学周；每周所选星期都会生成一次课程，重复添加相同课程会自动去重。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = location,
                    onValueChange = { location = it.take(80); error = "" },
                    label = { Text("上课地点（选填）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = teacher,
                    onValueChange = { teacher = it.take(60); error = "" },
                    label = { Text("任课教师（选填）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (error.isNotBlank()) {
                    Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                try {
                    onSave(CourseDraft.addCourse(existing, NewCourseInput(
                        title = title, weekday = weekday, start = start, end = end,
                        firstWeek = firstWeek, lastWeek = lastWeek,
                        location = location, teacher = teacher,
                        monday = monday, weeks = weeks,
                    )))
                } catch (failure: IllegalArgumentException) {
                    error = failure.message ?: "请核对课程信息"
                }
            }) { Text("添加到课表") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("取消") } },
    )
}
