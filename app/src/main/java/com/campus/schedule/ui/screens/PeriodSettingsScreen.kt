package com.campus.schedule.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.campus.schedule.data.PeriodSchedule
import com.campus.schedule.data.PeriodSlot
import com.campus.schedule.ui.ScheduleViewModel
import java.time.LocalTime

/**
 * 作息时间设置页（从设置页进入）：
 * - 节数可在 8~14 之间调整，增减即时生效
 * - 每节课可以单独改开始/结束时间（24 小时制）
 * - 任何修改都立刻写入 DataStore，并联动课表网格、选课表单、上课提醒、桌面小组件
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PeriodSettingsScreen(vm: ScheduleViewModel, onBack: () -> Unit) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val slots = settings.periodSlots
    val snackbar = remember { SnackbarHostState() }

    // 正在编辑的时间：(节次下标, 是否在编辑结束时间)
    var editing by remember { mutableStateOf<Pair<Int, Boolean>?>(null) }

    LaunchedEffect(Unit) { vm.messages.collect { snackbar.showSnackbar(it) } }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("作息时间") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbar) }
    ) { padding ->
        Column(
            Modifier.padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // ---- 节数 ----
            Text("每天节数", style = MaterialTheme.typography.titleMedium)
            Text(
                "范围 ${PeriodSchedule.MIN_COUNT}~${PeriodSchedule.MAX_COUNT} 节。增加节数会自动往后续排时间，" +
                    "减少会删掉末尾几节（那几节上的课不会消失，但会显示在可见范围之外，请先挪课）。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                (PeriodSchedule.MIN_COUNT..PeriodSchedule.MAX_COUNT).forEach { n ->
                    FilterChip(
                        selected = slots.size == n,
                        onClick = { vm.resizePeriods(n) },
                        label = { Text("$n 节") }
                    )
                }
            }

            HorizontalDivider()

            // ---- 每节时间 ----
            Text("每节时间", style = MaterialTheme.typography.titleMedium)
            Text(
                "点时间可以直接改。改完立即保存，退出去也不用再点确认。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            slots.forEachIndexed { index, slot ->
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "第${index + 1}节",
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    TimeButton(slot.start) { editing = index to false }
                    Text(" - ", style = MaterialTheme.typography.bodyMedium)
                    TimeButton(slot.end) { editing = index to true }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }

            OutlinedButton(
                onClick = {
                    vm.resetPeriodTimes()
                },
                modifier = Modifier.fillMaxWidth()
            ) { Text("恢复默认作息（11 节）") }

            Text(
                "提示：作息变更后，所有课程的提醒都会按新时间自动重排。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    // ---- 时间选择弹窗 ----
    val editingState = editing
    val editingSlot = editingState?.let { slots.getOrNull(it.first) }
    if (editingState != null && editingSlot != null) {
        val index = editingState.first
        val isEnd = editingState.second
        val slot = editingSlot
        val init = runCatching {
            if (isEnd) LocalTime.parse(slot.end) else LocalTime.parse(slot.start)
        }.getOrDefault(LocalTime.of(8, 0))
        val state = rememberTimePickerState(
            initialHour = init.hour,
            initialMinute = init.minute,
            is24Hour = true
        )
        AlertDialog(
            onDismissRequest = { editing = null },
            title = {
                Text("第${index + 1}节 ${if (isEnd) "下课" else "上课"}时间")
            },
            text = { TimePicker(state) },
            confirmButton = {
                TextButton(onClick = {
                    val picked = LocalTime.of(state.hour, state.minute)
                    val newSlot = if (isEnd) {
                        if (!picked.isAfter(slot.startTime)) {
                            // 下课早于/等于上课：自动顺延 45 分钟，避免存进非法数据
                            PeriodSlot(slot.start, slot.startTime.plusMinutes(45).toString())
                        } else PeriodSlot(slot.start, picked.toString())
                    } else {
                        if (!slot.endTime.isAfter(picked)) {
                            PeriodSlot(picked.toString(), picked.plusMinutes(45).toString())
                        } else PeriodSlot(picked.toString(), slot.end)
                    }
                    val list = slots.toMutableList().also { it[index] = newSlot }
                    vm.setPeriodSlots(list)
                    editing = null
                }) { Text("确定") }
            },
            dismissButton = {
                TextButton(onClick = { editing = null }) { Text("取消") }
            }
        )
    }
}

/** 显示 "08:00" 的点按按钮，等宽字体看着整齐 */
@Composable
private fun TimeButton(text: String, onClick: () -> Unit) {
    TextButton(onClick = onClick) {
        Text(text, fontFamily = FontFamily.Monospace)
    }
}
