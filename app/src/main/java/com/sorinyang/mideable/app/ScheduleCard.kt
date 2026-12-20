package com.sorinyang.mideable.app

import android.app.TimePickerDialog
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlin.math.roundToInt

data class TimerSettings(val clock: Boolean, val on: Int, val off: Int) {
    fun matches(actual: TimerSettings?): Boolean =
        actual != null && on == actual.on && off == actual.off &&
            (clock == actual.clock || (on == -1 && off == -1))

    fun summary(): String {
        fun format(value: Int) = if (clock) clockText(value) else "${value} 分钟后"
        return listOfNotNull(
            if (on >= 0) "${format(on)}开机" else null,
            if (off >= 0) "${format(off)}关机" else null,
        ).joinToString(" · ").ifEmpty { "未设置" }
    }
}

private fun clockText(value: Int) = String.format(Locale.ROOT, "%02d:%02d", value / 60, value % 60)

@Composable
fun ScheduleCard(
    state: DemoUiState,
    onTimer: (TimerSettings) -> Unit,
    onCurve: (String) -> Unit,
    onRefresh: () -> Unit,
) {
    var editor by rememberSaveable { mutableStateOf("") }
    var lastCurve by rememberSaveable { mutableStateOf("") }
    val enabled = !state.scheduleBusy && !state.pendingAction
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val device = state.selected
                val serial = device?.serialNumber?.ifBlank { device.serialPrefix }
                val title = if (!serial.isNullOrBlank()) "空调 · 尾号 ${serial.takeLast(4)}"
                    else device?.name?.takeIf { it.isNotBlank() } ?: "已连接空调"
                Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                TextButton(onClick = onRefresh, enabled = enabled) { Text("刷新状态") }
            }
            if (state.scheduleBusy) LinearProgressIndicator(Modifier.fillMaxWidth())
            ScheduleRow("定时开关机", state.timer?.summary() ?: "待读取", enabled) { editor = "timer" }
            HorizontalDivider()
            ScheduleRow("睡眠曲线", when (state.sleep) {
                true -> "睡眠已开启"
                false -> "睡眠已关闭"
                null -> "待读取"
            }, enabled) { editor = "sleep" }
            val message = state.scheduleError ?: state.scheduleMessage
            if (message != null) {
                Text(message, style = MaterialTheme.typography.bodySmall,
                    color = if (state.scheduleError != null) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    when (editor) {
        "timer" -> TimerEditor(state.timer, { editor = "" }) {
            editor = ""
            onTimer(it)
        }
        "sleep" -> CurveEditor(lastCurve, { editor = "" }) {
            editor = ""
            if (it != "off") lastCurve = it
            onCurve(it)
        }
    }
}

@Composable
private fun ScheduleRow(title: String, summary: String, enabled: Boolean, edit: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = edit).padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(summary, style = MaterialTheme.typography.bodyMedium)
        }
        TextButton(onClick = edit, enabled = enabled) { Text("设置") }
    }
}

@Composable
private fun TimerEditor(value: TimerSettings?, dismiss: () -> Unit, apply: (TimerSettings) -> Unit) {
    var clock by rememberSaveable { mutableStateOf(value?.clock == true) }
    var on by rememberSaveable { mutableStateOf(value?.on ?: -1) }
    var off by rememberSaveable { mutableStateOf(value?.off ?: -1) }
    val valid = listOf(on, off).all { it == -1 || it in (if (clock) 0..1439 else 1..1440) }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("定时开关机") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(false, true).forEach { mode ->
                        FilterChip(selected = clock == mode, onClick = {
                            if (clock != mode) {
                                clock = mode
                                on = -1
                                off = -1
                            }
                        }, label = { Text(if (mode) "指定时刻" else "倒计时") })
                    }
                }
                Text(if (clock) "按空调时钟执行" else "输入 1 至 1440 分钟", style = MaterialTheme.typography.bodySmall)
                TimerField("开机", clock, on, 7 * 60) { on = it }
                TimerField("关机", clock, off, 23 * 60) { off = it }
                Text("保存会同时替换两项定时。关闭的项目将被取消。", style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            Button(enabled = valid, onClick = { apply(TimerSettings(clock, on, off)) }) {
                Text(if (on == -1 && off == -1) "清除定时" else "保存")
            }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("返回") } },
    )
}

@Composable
private fun TimerField(label: String, clock: Boolean, value: Int, defaultTime: Int, change: (Int) -> Unit) {
    val context = LocalContext.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("定时$label", Modifier.weight(1f))
        Switch(checked = value != -1, onCheckedChange = {
            change(if (!it) -1 else if (clock) defaultTime else 60)
        })
    }
    if (value == -1) return
    if (clock) {
        OutlinedButton(modifier = Modifier.fillMaxWidth(), onClick = {
            TimePickerDialog(context, { _, h, m -> change(h * 60 + m) }, value / 60, value % 60, true).show()
        }) { Text(clockText(value)) }
    } else {
        OutlinedTextField(
            value = if (value == 0) "" else value.toString(),
            onValueChange = { text ->
                if (text.length <= 4 && text.all { it in '0'..'9' }) change(text.toIntOrNull() ?: 0)
            },
            label = { Text("分钟后$label") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            singleLine = true,
            isError = value !in 1..1440,
        )
    }
}

@Composable
private fun CurveEditor(last: String, dismiss: () -> Unit, apply: (String) -> Unit) {
    val initial = remember { last.split(",").mapNotNull { it.toDoubleOrNull() } }
    var hours by rememberSaveable { mutableIntStateOf(initial.size.takeIf { it > 0 } ?: 8) }
    var points by rememberSaveable {
        mutableStateOf(DoubleArray(10) { initial.getOrNull(it) ?: 26.0 })
    }
    val color = MaterialTheme.colorScheme.primary
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("睡眠曲线") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("本地草稿 · 空调只回报睡眠开关", style = MaterialTheme.typography.bodySmall)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("时长", Modifier.weight(1f))
                    TextButton(enabled = hours > 1, onClick = { hours-- }) { Text("−") }
                    Text("$hours 小时")
                    TextButton(enabled = hours < 10, onClick = { hours++ }) { Text("＋") }
                }
                Canvas(Modifier.fillMaxWidth().height(60.dp).padding(6.dp)) {
                    fun point(i: Int) = Offset(
                        if (hours == 1) size.width / 2 else size.width * i / (hours - 1),
                        size.height * (30 - points[i]).toFloat() / 13,
                    )
                    repeat(hours) { i ->
                        if (i > 0) drawLine(color, point(i - 1), point(i), 2.dp.toPx())
                        drawCircle(color, 4.dp.toPx(), point(i))
                    }
                }
                Column {
                    repeat(hours) { i ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("第${i + 1}小时", style = MaterialTheme.typography.labelMedium)
                            Slider(value = points[i].toFloat(), onValueChange = { v ->
                                points = points.copyOf().also { it[i] = (v * 2).roundToInt() / 2.0 }
                            }, modifier = Modifier.weight(1f), valueRange = 17f..30f, steps = 25)
                            Text("${points[i]}℃", style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
                TextButton(onClick = { apply("off") }) { Text("关闭睡眠") }
            }
        },
        confirmButton = { Button(onClick = { apply(points.take(hours).joinToString(",")) }) { Text("启用曲线") } },
        dismissButton = { TextButton(onClick = dismiss) { Text("返回") } },
    )
}
