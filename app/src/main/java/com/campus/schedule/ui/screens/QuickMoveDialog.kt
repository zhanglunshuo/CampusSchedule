package com.campus.schedule.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.campus.schedule.data.PeriodTimes
import com.campus.schedule.ui.MoveScope

private val DayChars = listOf("一", "二", "三", "四", "五", "六", "日")

/**
 * 统一调课弹窗：先回显原位置，再选改动方式——
 * 调这一次课（可选目标周，支持把这周的课调到下一周）/ 连续几周都改 / 永久改整门课，
 * 目标星期（可多选）、起止节次、教室。
 *
 * @param initialWeek 被调的那节课所在周（作为初始目标周）
 * @param initialScope 初始改动范围
 * @param onConfirm 回调改动范围、目标周（THIS_WEEK 时 first 为目标周）或周范围、目标星期列表、起止节次、教室（空字符串沿用原教室）
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun QuickMoveDialog(
    courseName: String,
    originalLabel: String = "",
    totalWeeks: Int,
    initialWeek: Int,
    initialDay: Int,
    initialStart: Int,
    initialEnd: Int,
    initialLocation: String,
    initialScope: MoveScope = MoveScope.THIS_WEEK,
    onDismiss: () -> Unit,
    onConfirm: (scope: MoveScope, weeks: IntRange, days: List<Int>, start: Int, end: Int, location: String) -> Unit
) {
    val safeTotal = totalWeeks.coerceAtLeast(1)
    val safeInitial = initialWeek.coerceIn(1, safeTotal)
    // 以课程名 + 初始值为 key：每次打开新课程都按初始值重新初始化，避免上次选择残留
    var scope by remember(courseName, initialScope) { mutableStateOf(initialScope) }
    var selectedDays by remember(courseName, initialDay) { mutableStateOf(listOf(initialDay.coerceIn(1, 7))) }
    var startWeek by remember(courseName, safeInitial) { mutableIntStateOf(safeInitial) }
    var endWeek by remember(courseName, safeInitial) { mutableIntStateOf(safeInitial) }
    var start by remember(courseName, initialStart) { mutableIntStateOf(initialStart.coerceIn(1, PeriodTimes.PERIOD_COUNT)) }
    var end by remember(courseName, initialEnd, start) { mutableIntStateOf(initialEnd.coerceIn(start, PeriodTimes.PERIOD_COUNT)) }
    var location by remember(courseName, initialLocation) { mutableStateOf(initialLocation) }

    fun toggleDay(d: Int) {
        selectedDays = if (d in selectedDays) {
            selectedDays - d
        } else {
            (selectedDays + d).sorted()
        }
    }

    val weekText = when (scope) {
        MoveScope.THIS_WEEK -> "第${startWeek}周"
        MoveScope.WEEK_RANGE -> if (startWeek == endWeek) "第${startWeek}周" else "第${startWeek}-${endWeek}周"
        MoveScope.PERMANENT -> "整门课（每周）"
    }
    val dayText = if (selectedDays.isEmpty()) "未选星期"
    else selectedDays.joinToString("、") { "周${DayChars[it - 1]}" }
    // 目标摘要：把"哪一周的课 → 调到哪一周星期几第几节"写成一句人话
    val summary = when (scope) {
        MoveScope.THIS_WEEK ->
            "第${safeInitial}周的这节课 → 第${startWeek}周 · $dayText 第${start}-${end}节 · ${PeriodTimes.rangeLabel(start, end)}"
        MoveScope.WEEK_RANGE ->
            "$weekText 每周的这节课 → $dayText 第${start}-${end}节 · ${PeriodTimes.rangeLabel(start, end)}"
        MoveScope.PERMANENT ->
            "以后每周 → $dayText 第${start}-${end}节 · ${PeriodTimes.rangeLabel(start, end)}"
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("调课") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("「$courseName」", style = MaterialTheme.typography.titleSmall)

                if (originalLabel.isNotBlank()) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            "原位置：$originalLabel",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                        )
                    }
                }

                Text("怎么调？", fontSize = 12.sp)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    FilterChip(
                        selected = scope == MoveScope.THIS_WEEK,
                        onClick = { scope = MoveScope.THIS_WEEK },
                        label = { Text("调这一次课") }
                    )
                    FilterChip(
                        selected = scope == MoveScope.WEEK_RANGE,
                        onClick = { scope = MoveScope.WEEK_RANGE },
                        label = { Text("连续几周都改") }
                    )
                }
                if (scope == MoveScope.PERMANENT) {
                    Text(
                        "永久改这门课的固定时间：以后每周都按新时间上。",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.primary
                    )
                }

                // 调这一次课：选目标周（可以把这周的课调到下一周）
                if (scope == MoveScope.THIS_WEEK) {
                    Text("调到第几周？（默认就在本周换时间）", fontSize = 12.sp)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = {
                            if (startWeek > 1) startWeek--
                            endWeek = startWeek
                        }) { Icon(Icons.Default.Remove, "目标周减一周") }
                        Text("第${startWeek}周")
                        IconButton(onClick = {
                            if (startWeek < safeTotal) startWeek++
                            endWeek = startWeek
                        }) { Icon(Icons.Default.Add, "目标周加一周") }
                    }
                }

                if (scope == MoveScope.WEEK_RANGE) {
                    Text("改哪几周的课？（每周都在周内换时间）", fontSize = 12.sp)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("起始周", fontSize = 12.sp)
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconButton(onClick = {
                                    if (startWeek > 1) startWeek--
                                    if (endWeek < startWeek) endWeek = startWeek
                                }) { Icon(Icons.Default.Remove, "起始周减一周") }
                                Text("第${startWeek}周")
                                IconButton(onClick = {
                                    if (startWeek < safeTotal) startWeek++
                                    if (endWeek < startWeek) endWeek = startWeek
                                }) { Icon(Icons.Default.Add, "起始周加一周") }
                            }
                        }
                        Column(Modifier.weight(1f)) {
                            Text("结束周", fontSize = 12.sp)
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconButton(onClick = { if (endWeek > startWeek) endWeek-- }) {
                                    Icon(Icons.Default.Remove, "结束周减一周")
                                }
                                Text("第${endWeek}周")
                                IconButton(onClick = { if (endWeek < safeTotal) endWeek++ }) {
                                    Icon(Icons.Default.Add, "结束周加一周")
                                }
                            }
                        }
                    }
                }

                Text("调到星期几？（可多选）", fontSize = 12.sp)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    DayChars.forEachIndexed { i, ch ->
                        val d = i + 1
                        FilterChip(
                            selected = d in selectedDays,
                            onClick = { toggleDay(d) },
                            label = { Text(ch) }
                        )
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("从第几节", fontSize = 12.sp)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = { if (start > 1) start-- }) { Icon(Icons.Default.Remove, "减一节") }
                            Text("第${start}节")
                            IconButton(onClick = {
                                if (start < PeriodTimes.PERIOD_COUNT) start++
                                if (end < start) end = start
                            }) { Icon(Icons.Default.Add, "加一节") }
                        }
                    }
                    Column(Modifier.weight(1f)) {
                        Text("到第几节", fontSize = 12.sp)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = { if (end > start) end-- }) { Icon(Icons.Default.Remove, "减一节") }
                            Text("第${end}节")
                            IconButton(onClick = { if (end < PeriodTimes.PERIOD_COUNT) end++ }) {
                                Icon(Icons.Default.Add, "加一节")
                            }
                        }
                    }
                }

                Text(
                    summary,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.primary
                )

                OutlinedTextField(
                    value = location,
                    onValueChange = { location = it },
                    label = { Text("教室（留空沿用原教室）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                // 永久改课收进次级入口，避免和临时调课混淆
                if (scope != MoveScope.PERMANENT) {
                    TextButton(onClick = { scope = MoveScope.PERMANENT }) {
                        Text("永久修改这门课的固定时间", fontSize = 12.sp)
                    }
                } else {
                    TextButton(onClick = { scope = MoveScope.THIS_WEEK }) {
                        Text("改回只调这一次课", fontSize = 12.sp)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = selectedDays.isNotEmpty(),
                onClick = { onConfirm(scope, startWeek..endWeek, selectedDays, start, end, location) }
            ) { Text("确定调课") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}
